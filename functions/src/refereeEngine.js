"use strict";

const { sha256Hex } = require("./attestationSigner");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;
const PRIVATE_ARTIFACT_PATH_REGEX = /^private_artifacts\/([a-zA-Z0-9_-]{1,128})\/[a-zA-Z0-9._/-]{1,256}$/;
const MAX_INLINE_MANUSCRIPT_BYTES = 65_536;
const MAX_INLINE_CODE_BYTES = 32_768;
const MAX_OBJECT_MANUSCRIPT_BYTES = 20 * 1024 * 1024;
const MAX_OBJECT_CODE_BYTES = 5 * 1024 * 1024;

const EVIDENCE_STATES = Object.freeze({
  SOURCE_LOCATED: "SOURCE_LOCATED",
  ARITHMETIC_RECONSTRUCTED: "ARITHMETIC_RECONSTRUCTED",
  RULE_SCREENED: "RULE_SCREENED",
  EXPERT_VERIFIED: "EXPERT_VERIFIED",
  UNVERIFIED: "UNVERIFIED",
});

const VISION_VERIFICATION_STATES = Object.freeze({
  NOT_SUPPLIED: "NOT_SUPPLIED",
  SUPPLIED_AND_VERIFIED: "SUPPLIED_AND_VERIFIED",
  FAILED: "FAILED",
});

const SECTION_HEADER_REGEX =
  /^\s*(?:\[\s*PAGE\s+\d+\s*\]\s*)?(?:\d+(?:\.\d+)*\.?\s+)?(abstract|introduction|background|methods?|materials?\s+and\s+methods?|methodology|study\s+design|patients?\s+and\s+methods?|results?|findings?|outcomes?|discussion|conclusions?|references|bibliography)\b(?:\s*[:.\-\u2014]+.*|\s*)$/gim;
const STUB_BODY_REGEX =
  /^\s*(?:none|n\/?a|absent|not\s+applicable|not\s+reported|missing|tbd|placeholder|pending|see\s+supplement|omitted)[.\s]*$/i;
const METHODS_SUBSTANTIVE_REGEX =
  /\b(?:randomiz\w*|randomis\w*|cohort|case[\s-]?control|meta[\s-]?analys\w*|regression|cox|kaplan|anova|t[\s-]?test|chi[\s-]?square|fisher|bayesian|model|sample|participants?|patients?|subjects?|enrolled|recruited|intervention|exposure|control|placebo|comparator|blinded|protocol|eligibility|dataset|benchmark|training|validation|theorem|proof|lemma)\b/i;
const RESULTS_SUBSTANTIVE_REGEX =
  /(?:\b\d+(?:\.\d+)?\s*%|\bp\s*[<=>≤≥]\s*0?\.\d+|\b(?:95%|90%|99%)\s*(?:ci|cri|confidence\s+interval)|\b(?:hr|or|rr|irr|smd|md|auc|beta)\s*[=:]?\s*-?\d+(?:\.\d+)?|\bn\s*=\s*\d+|\b(?:mortality|survival|incidence|rate|mean|median|effect|reduction|increase|table\s+\d+|figure\s+\d+|accuracy|f1|bound|convergence|theorem)\b)/i;

function makeCodedError(code, detail) {
  const err = new Error(detail ? `${code}: ${detail}` : code);
  err.code = code;
  return err;
}

function toMillis(ts) {
  if (ts == null) return 0;
  if (typeof ts === "number") return ts;
  if (typeof ts.toMillis === "function") return ts.toMillis();
  if (ts instanceof Date) return ts.getTime();
  if (typeof ts === "string") {
    const parsed = Date.parse(ts);
    return Number.isNaN(parsed) ? 0 : parsed;
  }
  return 0;
}

/**
 * Recomputes deterministic PDF vision manifest digest from page records, matching
 * Kotlin `PdfVisionHasher.computeManifest` canonical page-record commitment rules.
 * Returns structured vision state distinguishing NOT_SUPPLIED vs SUPPLIED_AND_VERIFIED.
 */
function inspectPdfVisionManifest(manifestJson) {
  if (!manifestJson || !String(manifestJson).trim()) {
    return {
      state: VISION_VERIFICATION_STATES.NOT_SUPPLIED,
      digest: "",
      pageCount: 0,
      verifiedPageNumbers: [],
    };
  }
  let parsed;
  try {
    parsed = JSON.parse(manifestJson);
  } catch {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Malformed pdfVisionManifestJson");
  }
  const pageRecords = Array.isArray(parsed.pageRecords) ? parsed.pageRecords : [];
  if (pageRecords.length === 0) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "pdfVisionManifestJson supplied with zero pageRecords");
  }
  const lines = ["pdf_vision_manifest_v1", `count=${pageRecords.length}`];
  const verifiedPageNumbers = [];
  for (let i = 0; i < pageRecords.length; i++) {
    const rec = pageRecords[i];
    if (
      !rec ||
      !Number.isInteger(rec.pageNumber) ||
      rec.pageNumber <= 0 ||
      !Number.isInteger(rec.width) ||
      rec.width <= 0 ||
      !Number.isInteger(rec.height) ||
      rec.height <= 0 ||
      !HEX64_REGEX.test(String(rec.sha256Hex || ""))
    ) {
      throw makeCodedError("CONTENT_DIGEST_MISMATCH", `Invalid PDF vision page record at index ${i}`);
    }
    verifiedPageNumbers.push(rec.pageNumber);
    lines.push(
      `page=${rec.pageNumber}|w=${rec.width}|h=${rec.height}|sha256=${String(rec.sha256Hex).toLowerCase()}`
    );
  }
  const recomputed = sha256Hex(lines.join("\n"));
  if (parsed.sha256Hex && String(parsed.sha256Hex).toLowerCase() !== recomputed) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "PDF vision manifest root hash mismatch");
  }
  return {
    state: VISION_VERIFICATION_STATES.SUPPLIED_AND_VERIFIED,
    digest: recomputed,
    pageCount: pageRecords.length,
    verifiedPageNumbers,
  };
}

function recomputePdfVisionManifestDigest(manifestJson) {
  return inspectPdfVisionManifest(manifestJson).digest;
}

function validatePrivateObjectPath(userId, objectPath) {
  const p = String(objectPath || "").trim();
  const match = PRIVATE_ARTIFACT_PATH_REGEX.exec(p);
  if (!match || match[1] !== userId || p.includes("..")) {
    throw makeCodedError("INVALID_OWNER", "Private artifact storage path fails owner confinement check");
  }
  return p;
}

/**
 * Retrieves the authenticated manuscript upload referenced by `job.manuscriptUploadPath`,
 * supporting both private object-storage references (`PRIVATE_OBJECT_STORE`) and strictly
 * bounded inline payloads (`INLINE_BOUNDED` <= 64KB). Verifies strict owner isolation,
 * enforces size caps, recomputes all SHA-256 digests server-side, and fails closed on
 * missing content or any hash mismatch.
 */
async function retrieveAndVerifyManuscriptUpload({ store, objectStore = null, userId, job }) {
  const uploadPath = String(job.manuscriptUploadPath || "").trim();
  const expectedPrefix = `users/${userId}/manuscript_uploads/`;
  if (!uploadPath || !uploadPath.startsWith(expectedPrefix) || uploadPath.includes("..")) {
    throw makeCodedError("CONTENT_UNAVAILABLE", "Missing or unauthorized manuscriptUploadPath");
  }

  const uploadDoc = await store.runTransaction(async (tx) => tx.get(uploadPath));
  if (!uploadDoc || typeof uploadDoc !== "object") {
    throw makeCodedError("CONTENT_UNAVAILABLE", "Referenced manuscript upload does not exist");
  }
  if (uploadDoc.userId !== userId) {
    throw makeCodedError("INVALID_OWNER", "Manuscript upload ownership mismatch");
  }
  const uploadId = uploadPath.slice(expectedPrefix.length);
  if (uploadDoc.uploadId && uploadDoc.uploadId !== uploadId) {
    throw makeCodedError("INVALID_OWNER", "Manuscript uploadId disagrees with document path");
  }

  const storageMode =
    uploadDoc.storageMode === "PRIVATE_OBJECT_STORE" || Boolean(uploadDoc.artifactStoragePath)
      ? "PRIVATE_OBJECT_STORE"
      : "INLINE_BOUNDED";

  let manuscriptText = "";
  let replicationCodeText = "";

  if (storageMode === "PRIVATE_OBJECT_STORE") {
    const safeManuscriptObjPath = validatePrivateObjectPath(userId, uploadDoc.artifactStoragePath);
    if (!objectStore || typeof objectStore.readUtf8 !== "function") {
      throw makeCodedError("TRANSIENT_STORAGE_ERROR", "Private object store reader is unavailable");
    }
    try {
      manuscriptText = String(
        await objectStore.readUtf8(safeManuscriptObjPath, String(uploadDoc.artifactStorageBucket || ""))
      );
    } catch (err) {
      if (err && err.code === "OBJECT_NOT_FOUND") {
        throw makeCodedError("CONTENT_UNAVAILABLE", "Private storage manuscript object not found");
      }
      throw makeCodedError("TRANSIENT_STORAGE_ERROR", err?.message || "Failed to read private manuscript object");
    }
    const byteLen = Buffer.byteLength(manuscriptText, "utf8");
    if (byteLen < 20) {
      throw makeCodedError("CONTENT_UNAVAILABLE", "Private manuscript object is empty or too short");
    }
    if (byteLen > MAX_OBJECT_MANUSCRIPT_BYTES) {
      throw makeCodedError("PAYLOAD_TOO_LARGE", "Manuscript object exceeds 20MB safety cap");
    }
    if (uploadDoc.manuscriptByteSize !== undefined && Number(uploadDoc.manuscriptByteSize) !== byteLen) {
      throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Manuscript object byte size mismatch");
    }

    if (uploadDoc.codeStoragePath) {
      const safeCodeObjPath = validatePrivateObjectPath(userId, uploadDoc.codeStoragePath);
      try {
        replicationCodeText = String(
          await objectStore.readUtf8(safeCodeObjPath, String(uploadDoc.artifactStorageBucket || ""))
        );
      } catch (err) {
        if (err && err.code === "OBJECT_NOT_FOUND") {
          throw makeCodedError("CONTENT_UNAVAILABLE", "Private storage code object not found");
        }
        throw makeCodedError("TRANSIENT_STORAGE_ERROR", err?.message || "Failed to read private code object");
      }
      const codeBytes = Buffer.byteLength(replicationCodeText, "utf8");
      if (codeBytes > MAX_OBJECT_CODE_BYTES) {
        throw makeCodedError("PAYLOAD_TOO_LARGE", "Replication code object exceeds 5MB safety cap");
      }
    }
  } else {
    manuscriptText = String(uploadDoc.manuscriptText || "");
    const inlineBytes = Buffer.byteLength(manuscriptText, "utf8");
    if (inlineBytes > MAX_INLINE_MANUSCRIPT_BYTES) {
      throw makeCodedError(
        "PAYLOAD_TOO_LARGE",
        "Inline Firestore manuscript exceeds 64KB cap; store large artifacts in PRIVATE_OBJECT_STORE"
      );
    }
    if (manuscriptText.trim().length < 20) {
      throw makeCodedError("CONTENT_UNAVAILABLE", "Manuscript text is empty or too short");
    }
    replicationCodeText = String(uploadDoc.replicationCodeText || "");
    if (Buffer.byteLength(replicationCodeText, "utf8") > MAX_INLINE_CODE_BYTES) {
      throw makeCodedError(
        "PAYLOAD_TOO_LARGE",
        "Inline Firestore replication code exceeds 32KB cap; store large code in PRIVATE_OBJECT_STORE"
      );
    }
  }

  const pdfVisionManifestJson = String(uploadDoc.pdfVisionManifestJson || "");

  const recomputedManuscriptSha256 = sha256Hex(manuscriptText);
  if (recomputedManuscriptSha256 !== String(job.manuscriptSha256 || "").toLowerCase()) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Recomputed manuscript SHA-256 does not match job.manuscriptSha256");
  }
  if (
    uploadDoc.declaredManuscriptSha256 &&
    String(uploadDoc.declaredManuscriptSha256).toLowerCase() !== recomputedManuscriptSha256
  ) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Upload declaredManuscriptSha256 mismatch");
  }

  const recomputedReplicationCodeSha256 = sha256Hex(replicationCodeText);
  if (
    job.replicationCodeSha256 &&
    String(job.replicationCodeSha256).toLowerCase() !== recomputedReplicationCodeSha256
  ) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Recomputed replication code SHA-256 mismatch");
  }

  const pdfVisionState = inspectPdfVisionManifest(pdfVisionManifestJson);
  const recomputedPdfVisionDigestSha256 = pdfVisionState.digest;
  if (job.pdfVisionDigestSha256) {
    if (
      pdfVisionState.state !== VISION_VERIFICATION_STATES.SUPPLIED_AND_VERIFIED ||
      recomputedPdfVisionDigestSha256 !== String(job.pdfVisionDigestSha256).toLowerCase()
    ) {
      throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Recomputed PDF vision digest mismatch");
    }
  }

  return {
    uploadId,
    storageMode,
    uploadDoc,
    manuscriptText,
    replicationCodeText,
    pdfVisionManifestJson,
    pdfVisionState,
    recomputedManuscriptSha256,
    recomputedReplicationCodeSha256,
    recomputedPdfVisionDigestSha256,
  };
}

function resolvePageForOffset(text, offset) {
  const prefix = text.slice(0, Math.max(0, offset));
  const matches = [...prefix.matchAll(/\[\s*PAGE\s+(\d+)\s*\]/gi)];
  if (matches.length === 0) return 1;
  return Number(matches[matches.length - 1][1]) || 1;
}

function detectSections(text) {
  const matches = [...text.matchAll(SECTION_HEADER_REGEX)];
  const sections = [];
  for (let i = 0; i < matches.length; i++) {
    const m = matches[i];
    const startOffset = m.index;
    const endOffset = i + 1 < matches.length ? matches[i + 1].index : text.length;
    const rawHeader = m[1].toLowerCase().trim();
    let canonical = rawHeader.toUpperCase();
    if (/^(?:methods?|materials?\s+and\s+methods?|methodology|study\s+design|patients?\s+and\s+methods?)$/.test(rawHeader)) {
      canonical = "METHODS";
    } else if (/^(?:results?|findings?|outcomes?)$/.test(rawHeader)) {
      canonical = "RESULTS";
    } else if (/^(?:references|bibliography)$/.test(rawHeader)) {
      canonical = "REFERENCES";
    } else if (/^conclusions?$/.test(rawHeader)) {
      canonical = "CONCLUSION";
    } else if (rawHeader === "background" || rawHeader === "introduction") {
      canonical = "INTRODUCTION";
    } else if (rawHeader === "abstract") {
      canonical = "ABSTRACT";
    } else if (rawHeader === "discussion") {
      canonical = "DISCUSSION";
    }
    const colonIdx = m[0].indexOf(":");
    const bodyStart = colonIdx >= 0 ? startOffset + colonIdx + 1 : startOffset + m[0].length;
    const body = text.slice(Math.min(bodyStart, endOffset), endOffset).replace(/\[\s*PAGE\s+\d+\s*\]/gi, " ").trim();
    const wordCount = body ? body.split(/\s+/).length : 0;
    sections.push({ sectionName: canonical, startOffset, endOffset, body, wordCount });
  }
  return sections;
}

function resolveSectionForOffset(sections, offset) {
  for (let i = sections.length - 1; i >= 0; i--) {
    if (offset >= sections[i].startOffset) return sections[i].sectionName;
  }
  return "BODY";
}

function computeCanonicalAnchorId(manuscriptSha256, pageNumber, section, startOffset, endOffset, exactQuoteSha256) {
  return `ANC-${sha256Hex(`${String(manuscriptSha256).toLowerCase()}|${pageNumber}|${section}|${startOffset}|${endOffset}|${String(exactQuoteSha256).toLowerCase()}`).slice(0, 16)}`;
}

function buildAnchor(manuscriptText, manuscriptSha256, sections, startOffset, endOffset) {
  const exactQuote = manuscriptText.slice(startOffset, endOffset).trim();
  const trimmedStart = manuscriptText.indexOf(exactQuote, Math.max(0, startOffset - 2));
  const actualStart = trimmedStart >= 0 ? trimmedStart : startOffset;
  const actualEnd = actualStart + exactQuote.length;
  const pageNumber = resolvePageForOffset(manuscriptText, actualStart);
  const section = resolveSectionForOffset(sections, actualStart);
  const exactQuoteSha256 = sha256Hex(exactQuote);
  const anchorId = computeCanonicalAnchorId(
    manuscriptSha256,
    pageNumber,
    section,
    actualStart,
    actualEnd,
    exactQuoteSha256
  );
  return {
    anchorId,
    pageNumber,
    section,
    startOffset: actualStart,
    endOffset: actualEnd,
    exactQuote,
    exactQuoteSha256,
    documentSha256: String(manuscriptSha256).toLowerCase(),
    sourceChecksum: exactQuoteSha256,
    extractionMethod: "AutomatedScreeningAnchorV3",
  };
}

/**
 * Extracts title, authors, and publicationYear with explicit provenance and confidence.
 * Prefers structured upload metadata and explicit labeled headers; never elevates fragile
 * prose 4-digit regex hits to high-confidence publicationYear.
 */
function extractMetadataWithConfidence(manuscriptText, uploadDoc = {}) {
  const lines = manuscriptText
    .split(/\r?\n/)
    .map((l) => l.replace(/\[\s*PAGE\s+\d+\s*\]/gi, "").trim())
    .filter((l) => l.length > 0);

  // Title
  let titleMeta;
  const structuredTitle = String(uploadDoc.title || "").trim();
  const titleLine = lines.find((l) => /^title\s*:/i.test(l));
  const fallbackTitle = lines.find((l) => l.length >= 12 && !/^(abstract|methods|results|introduction|year|date|authors?)\b/i.test(l));
  if (structuredTitle) {
    titleMeta = {
      value: structuredTitle.slice(0, 480),
      sourceField: "UPLOAD_STRUCTURED_METADATA",
      confidence: 0.95,
      alternatives: titleLine ? [titleLine.replace(/^title\s*:/i, "").trim().slice(0, 480)] : [],
    };
  } else if (titleLine) {
    titleMeta = {
      value: titleLine.replace(/^title\s*:/i, "").trim().slice(0, 480),
      sourceField: "LABELED_HEADER",
      confidence: 0.85,
      alternatives: [],
    };
  } else if (fallbackTitle) {
    titleMeta = {
      value: fallbackTitle.slice(0, 480),
      sourceField: "HEURISTIC_FIRST_LINE",
      confidence: 0.45,
      alternatives: [],
    };
  } else {
    titleMeta = {
      value: "Untitled Manuscript (Metadata Unconfirmed)",
      sourceField: "UNRESOLVED",
      confidence: 0.0,
      alternatives: [],
    };
  }

  // Authors
  let authorsMeta;
  const structuredAuthors = String(uploadDoc.authors || "").trim();
  const authorLine = lines.find((l) => /^authors?\s*:/i.test(l));
  if (structuredAuthors) {
    authorsMeta = {
      value: structuredAuthors.slice(0, 480),
      sourceField: "UPLOAD_STRUCTURED_METADATA",
      confidence: 0.95,
      alternatives: authorLine ? [authorLine.replace(/^authors?\s*:/i, "").trim().slice(0, 480)] : [],
    };
  } else if (authorLine) {
    authorsMeta = {
      value: authorLine.replace(/^authors?\s*:/i, "").trim().slice(0, 480),
      sourceField: "LABELED_HEADER",
      confidence: 0.85,
      alternatives: [],
    };
  } else if (
    lines.length >= 2 &&
    lines[1].length <= 180 &&
    !/^(abstract|methods|results|introduction|published|year|date|doi)\b/i.test(lines[1])
  ) {
    authorsMeta = {
      value: lines[1].slice(0, 480),
      sourceField: "HEURISTIC_SECOND_LINE",
      confidence: 0.4,
      alternatives: [],
    };
  } else {
    authorsMeta = {
      value: "Authors Not Explicitly Disclosed in Header",
      sourceField: "UNRESOLVED",
      confidence: 0.0,
      alternatives: [],
    };
  }

  // Publication Year — NEVER treat arbitrary 4-digit numbers in prose (e.g., cohort size or historical year) as exact publication year
  const structuredYear = String(uploadDoc.publicationYear || "").trim();
  const headerSlice = lines.slice(0, 8).join("\n");
  const explicitYearMatch = headerSlice.match(
    /(?:^(?:publication\s*)?year\s*[:=]\s*|\bpublished\s*[:=]?\s*(?:[a-z]+\s+\d{1,2},?\s*)?|\bdate\s*[:=]\s*(?:[a-z]+\s+\d{1,2},?\s*)?|©\s*|copyright\s*)(19\d{2}|20[0-3]\d)\b/im
  );
  const proseYearCandidates = [
    ...new Set([...manuscriptText.slice(0, 1200).matchAll(/\b(19\d{2}|20[0-3]\d)\b/g)].map((m) => m[1])),
  ];

  let yearMeta;
  if (/^(19\d{2}|20[0-3]\d)$/.test(structuredYear)) {
    yearMeta = {
      value: structuredYear,
      sourceField: "UPLOAD_STRUCTURED_METADATA",
      confidence: 0.95,
      alternatives: proseYearCandidates.filter((y) => y !== structuredYear),
    };
  } else if (explicitYearMatch) {
    yearMeta = {
      value: explicitYearMatch[1],
      sourceField: "LABELED_HEADER",
      confidence: 0.85,
      alternatives: proseYearCandidates.filter((y) => y !== explicitYearMatch[1]),
    };
  } else {
    yearMeta = {
      value: "",
      sourceField: "UNRESOLVED_LOW_CONFIDENCE",
      confidence: 0.0,
      alternatives: proseYearCandidates,
    };
  }

  return {
    title: titleMeta.value,
    authors: authorsMeta.value,
    publicationYear: yearMeta.value,
    metadataExtraction: {
      title: titleMeta,
      authors: authorsMeta,
      publicationYear: yearMeta,
    },
  };
}

function detectStudyDesign(bodyText) {
  if (/\b(?:meta[\s-]?analys\w*|systematic\s+review|forest\s+plot|heterogeneity|i2\s*=|prisma)\b/i.test(bodyText)) {
    return "META_ANALYSIS";
  }
  if (/\b(?:randomiz\w*|randomis\w*|double[\s-]?blind|placebo[\s-]?controlled|consort|intention[\s-]?to[\s-]?treat)\b/i.test(bodyText)) {
    return "RCT";
  }
  if (/\b(?:sensitivity|specificity|auroc|roc\s+curve|diagnostic\s+accuracy|stard)\b/i.test(bodyText)) {
    return "DIAGNOSTIC_ACCURACY";
  }
  if (/\b(?:prospective\s+cohort|retrospective\s+cohort|case[\s-]?control|propensity\s+score|cox\s+proportional|strobe)\b/i.test(bodyText)) {
    return "OBSERVATIONAL_COHORT";
  }
  if (/\b(?:machine\s+learning|neural\s+network|cross[\s-]?validation|test\s+set|training\s+set|benchmark|f1[\s-]?score)\b/i.test(bodyText)) {
    return "ML_BENCHMARK";
  }
  if (/\b(?:theorem|lemma|corollary|proof|asymptotic|convergence\s+bound)\b/i.test(bodyText)) {
    return "THEORETICAL_PROOF";
  }
  return "GENERAL_EMPIRICAL";
}

function findSentenceRangeAround(text, matchIndex, matchLength) {
  let start = matchIndex;
  while (start > 0 && text[start - 1] !== "\n" && !(text[start - 1] === "." && /\s/.test(text[start] || " "))) {
    start--;
  }
  let end = matchIndex + matchLength;
  while (end < text.length && text[end] !== "\n" && !(text[end] === "." && (end + 1 === text.length || /\s/.test(text[end + 1])))) {
    end++;
  }
  if (end < text.length && text[end] === ".") end++;
  return [start, Math.min(text.length, end)];
}

function mapModeVerdict(reviewMode, refereeDecision) {
  if (refereeDecision === "INSUFFICIENT_EVIDENCE" || refereeDecision === "OUT_OF_SCOPE") {
    return "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT";
  }
  if (refereeDecision === "PROVISIONAL_APPRAISAL") {
    return "PROVISIONAL_APPRAISAL";
  }
  if (refereeDecision === "VERIFIED_NO_MAJOR_CONCERNS") {
    if (reviewMode === "JOURNAL_REFEREE") return "ACCEPT";
    if (reviewMode === "CLINICAL_EVIDENCE_APPRAISAL") return "HIGH_CERTAINTY";
    return "HIGH_CREDIBILITY";
  }
  if (refereeDecision === "VERIFIED_WITH_MINOR_CONCERNS") {
    if (reviewMode === "JOURNAL_REFEREE") return "MINOR_REVISION";
    if (reviewMode === "CLINICAL_EVIDENCE_APPRAISAL") return "MODERATE_CERTAINTY";
    return "SOUND_WITH_CAVEATS";
  }
  if (refereeDecision === "MATERIAL_CONCERNS") {
    if (reviewMode === "JOURNAL_REFEREE") return "MAJOR_REVISION";
    if (reviewMode === "CLINICAL_EVIDENCE_APPRAISAL") return "LOW_CERTAINTY";
    return "REQUIRES_CORRECTION";
  }
  if (reviewMode === "JOURNAL_REFEREE") return "REJECT";
  if (reviewMode === "CLINICAL_EVIDENCE_APPRAISAL") return "VERY_LOW_CERTAINTY";
  return "LOW_CREDIBILITY";
}

/**
 * Manuscript-bound automated screening and audit assistant with cryptographic provenance.
 * Produces ONLY automated evidence states (SOURCE_LOCATED, ARITHMETIC_RECONSTRUCTED,
 * RULE_SCREENED, UNVERIFIED) and NEVER mints EXPERT_VERIFIED findings, VERIFIED validationStatus,
 * or human-adjudicated accept/high-certainty decisions without an external blinded benchmark
 * and explicit human scientific adjudication gate.
 */
async function runServerRefereeAdjudication({
  job,
  uploadDoc,
  manuscriptText,
  replicationCodeText,
  pdfVisionState = {
    state: VISION_VERIFICATION_STATES.NOT_SUPPLIED,
    digest: "",
    pageCount: 0,
    verifiedPageNumbers: [],
  },
  recomputedManuscriptSha256,
  recomputedReplicationCodeSha256,
  recomputedPdfVisionDigestSha256,
}) {
  const { title, authors, publicationYear, metadataExtraction } = extractMetadataWithConfidence(
    manuscriptText,
    uploadDoc
  );
  const sections = detectSections(manuscriptText);
  const refSection = [...sections].reverse().find((s) => s.sectionName === "REFERENCES");
  const refOffset = refSection ? refSection.startOffset : manuscriptText.length;
  const bodyText = manuscriptText.slice(0, refOffset);

  const methodsPresent = sections.some(
    (s) =>
      s.sectionName === "METHODS" &&
      s.startOffset < refOffset &&
      s.wordCount >= 8 &&
      !STUB_BODY_REGEX.test(s.body) &&
      METHODS_SUBSTANTIVE_REGEX.test(s.body)
  );
  const resultsPresent = sections.some(
    (s) =>
      s.sectionName === "RESULTS" &&
      s.startOffset < refOffset &&
      s.wordCount >= 8 &&
      !STUB_BODY_REGEX.test(s.body) &&
      RESULTS_SUBSTANTIVE_REGEX.test(s.body)
  );
  const tablesAndFiguresDetectable = /\b(?:table\s+\d+|figure\s+\d+|fig\.\s*\d+)\b/i.test(bodyText);
  const supplementReferenced = /\b(?:supplement(?:ary)?|appendix|eTable|Table\s+S\d+)\b/i.test(bodyText);
  const supplementInline = /^\s*(?:supplementary\s+(?:material|appendix|methods|tables?|results)|appendix\s+[a-z0-9])\b/im.test(manuscriptText);
  const supplementStatus = supplementInline ? "PRESENT" : supplementReferenced ? "ABSENT" : "UNKNOWN";

  const replacementRatio =
    manuscriptText.length > 0
      ? ([...manuscriptText].filter((ch) => ch === "\uFFFD").length) / manuscriptText.length
      : 1;
  const extractionQualityAcceptable = replacementRatio <= 0.02 && manuscriptText.trim().split(/\s+/).length >= 25;

  const pageMatches = [...manuscriptText.matchAll(/\[\s*PAGE\s+(\d+)\s*\]/gi)];
  const textPageMarkersDetected = pageMatches.length;
  const totalTextPages = Math.max(1, ...pageMatches.map((m) => Number(m[1]) || 1));
  const visionVerified = pdfVisionState.state === VISION_VERIFICATION_STATES.SUPPLIED_AND_VERIFIED;
  const pdfPagesAnalyzed = visionVerified ? pdfVisionState.pageCount : null;

  const readinessCode = !extractionQualityAcceptable
    ? "EXTRACTION_FAILURE"
    : !methodsPresent || !resultsPresent
      ? "INCOMPLETE"
      : supplementStatus === "ABSENT" || !tablesAndFiguresDetectable || !visionVerified
        ? "READY_WITH_LIMITATIONS"
        : "READY";

  const design = detectStudyDesign(bodyText);
  const findings = [];
  let findingCounter = 1;
  let claimsDiscovered = 0;
  let claimsReconstructed = 0;
  let majorStatisticalDiscrepancies = 0;
  let consistentArithmeticChecks = 0;

  // 1. Quantitative Effect-Size & CI Consistency Audit (HR/OR/RR/IRR + 95% CI + p-value)
  const ratioCiRegex =
    /\b(HR|OR|RR|IRR|hazard\s+ratio|odds\s+ratio|risk\s+ratio|relative\s+risk)\s*(?:=|:|of)?\s*(\d+(?:\.\d+)?)\s*\(\s*(?:(\d{2})\s*%\s*CI\s*[:=]?\s*)?(\d+(?:\.\d+)?)\s*(?:to|–|—|-|,)\s*(\d+(?:\.\d+)?)(?:\s*[,;]\s*p\s*([<=>≤≥])\s*(0?\.\d+))?\s*\)/gi;

  for (const m of bodyText.matchAll(ratioCiRegex)) {
    claimsDiscovered++;
    claimsReconstructed++;
    const measure = m[1].toUpperCase();
    const est = Number(m[2]);
    const lo = Number(m[4]);
    const hi = Number(m[5]);
    const pOp = m[6] || "";
    const pVal = m[7] ? Number(m[7]) : null;
    const [sStart, sEnd] = findSentenceRangeAround(bodyText, m.index, m[0].length);
    const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, sStart, sEnd);

    const boundsImpossible = lo > hi || est < lo - 0.01 || est > hi + 0.01;
    const ciCrossesNull = lo <= 1.0 && hi >= 1.0;
    const pSignificant = pVal !== null && ((pOp === "<" && pVal <= 0.05) || (pOp !== ">" && pVal < 0.05));
    const pNonSignificant = pVal !== null && ((pOp === ">" && pVal >= 0.05) || (pOp !== "<" && pVal > 0.06));
    const ciPContradiction = (ciCrossesNull && pSignificant) || (!ciCrossesNull && pNonSignificant);

    if (boundsImpossible) {
      majorStatisticalDiscrepancies++;
      findings.push({
        id: `SRV-STAT-${String(findingCounter++).padStart(2, "0")}`,
        title: `Impossible Confidence Interval Bounds for ${measure} ${est}`,
        allegation: `Reported ${measure} = ${est} lies outside or reverses its reported confidence interval [${lo}, ${hi}], indicating an arithmetic or transcription discrepancy requiring source reconciliation.`,
        severity: "CRITICAL",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        supportingEvidence: [anchor],
      });
    } else if (ciPContradiction) {
      majorStatisticalDiscrepancies++;
      findings.push({
        id: `SRV-STAT-${String(findingCounter++).padStart(2, "0")}`,
        title: `Confidence Interval and P-Value Contradiction (${measure} ${est})`,
        allegation: `Reported ${measure} = ${est} (CI ${lo} to ${hi}) conflicts with reported p ${pOp} ${pVal} relative to the null value 1.0.`,
        severity: "MAJOR",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        supportingEvidence: [anchor],
      });
    } else {
      consistentArithmeticChecks++;
      findings.push({
        id: `SRV-ARITH-${String(findingCounter++).padStart(2, "0")}`,
        title: `Arithmetic Interval Ordering Consistent (${measure} ${est})`,
        allegation: `Automated arithmetic check confirmed interval ordering (${lo} <= ${est} <= ${hi})${pVal !== null ? ` and null-consistency with p ${pOp} ${pVal}` : ""} in the verbatim source passage (human statistical adjudication still required).`,
        severity: "MINOR",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        supportingEvidence: [anchor],
      });
    }
  }

  // 2. Impossible Percentage Check (>100%)
  const pctRegex = /\b(\d+(?:\.\d+)?)\s*%(?!\s*(?:ci\b|cri\b|confidence\b|credible\b))/gi;
  for (const m of bodyText.matchAll(pctRegex)) {
    const val = Number(m[1]);
    if (
      val > 100.0 &&
      !/\b(?:increase|relative|change|growth|fold|higher|surge)\b/i.test(
        bodyText.slice(Math.max(0, m.index - 40), m.index + 40)
      )
    ) {
      claimsDiscovered++;
      claimsReconstructed++;
      majorStatisticalDiscrepancies++;
      const [sStart, sEnd] = findSentenceRangeAround(bodyText, m.index, m[0].length);
      const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, sStart, sEnd);
      findings.push({
        id: `SRV-PCT-${String(findingCounter++).padStart(2, "0")}`,
        title: `Impossible Proportion Value (${val}%)`,
        allegation: `Reported proportion ${val}% exceeds 100% without relative-change framing.`,
        severity: "CRITICAL",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        supportingEvidence: [anchor],
      });
    }
  }

  // 3. 2x2 Event Rate Reconstruction (`a/n1 vs c/n2` paired with reported OR/RR)
  const twoByTwoRegex = /\b(\d+)\s*\/\s*(\d+)\s+(?:vs\.?|versus)\s+(\d+)\s*\/\s*(\d+)\b/gi;
  for (const m of bodyText.matchAll(twoByTwoRegex)) {
    const a = Number(m[1]);
    const n1 = Number(m[2]);
    const c = Number(m[3]);
    const n2 = Number(m[4]);
    if (n1 > 0 && n2 > 0 && a <= n1 && c <= n2 && a > 0 && c > 0 && a < n1 && c < n2) {
      claimsDiscovered++;
      claimsReconstructed++;
      const b = n1 - a;
      const d = n2 - c;
      const calcOr = (a * d) / (b * c);
      const calcRr = (a / n1) / (c / n2);
      const [sStart, sEnd] = findSentenceRangeAround(bodyText, m.index, m[0].length);
      const sentence = bodyText.slice(sStart, sEnd);
      const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, sStart, sEnd);
      const repOr = sentence.match(/\bOR\s*(?:=|:|of)?\s*(\d+(?:\.\d+)?)/i);
      const repRr = sentence.match(/\bRR\s*(?:=|:|of)?\s*(\d+(?:\.\d+)?)/i);
      if (repOr) {
        const reported = Number(repOr[1]);
        const relErr = Math.abs(reported - calcOr) / Math.max(calcOr, 0.001);
        if (relErr > 0.15) {
          majorStatisticalDiscrepancies++;
          findings.push({
            id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
            title: `2x2 Odds Ratio Reconstruction Mismatch (Reported ${reported} vs Recomputed ${calcOr.toFixed(2)})`,
            allegation: `From verbatim counts ${a}/${n1} vs ${c}/${n2}, the exact crude OR is ${calcOr.toFixed(2)}, which diverges from reported OR ${reported} by ${(relErr * 100).toFixed(1)}%.`,
            severity: "MAJOR",
            category: "STATISTICAL_RECONSTRUCTION",
            status: "PARTIALLY_SUPPORTED",
            evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
            supportingEvidence: [anchor],
          });
        } else {
          consistentArithmeticChecks++;
          findings.push({
            id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
            title: `2x2 Odds Ratio Arithmetically Reconstructed (${reported} vs ${calcOr.toFixed(2)})`,
            allegation: `Reconstructed crude OR ${calcOr.toFixed(2)} from ${a}/${n1} vs ${c}/${n2} agrees with reported OR ${reported} within tolerance.`,
            severity: "MINOR",
            category: "STATISTICAL_RECONSTRUCTION",
            status: "PARTIALLY_SUPPORTED",
            evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
            supportingEvidence: [anchor],
          });
        }
      } else if (repRr) {
        const reported = Number(repRr[1]);
        const relErr = Math.abs(reported - calcRr) / Math.max(calcRr, 0.001);
        if (relErr > 0.15) {
          majorStatisticalDiscrepancies++;
          findings.push({
            id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
            title: `2x2 Risk Ratio Reconstruction Mismatch (Reported ${reported} vs Recomputed ${calcRr.toFixed(2)})`,
            allegation: `From verbatim counts ${a}/${n1} vs ${c}/${n2}, the exact crude RR is ${calcRr.toFixed(2)}, diverging from reported RR ${reported} by ${(relErr * 100).toFixed(1)}%.`,
            severity: "MAJOR",
            category: "STATISTICAL_RECONSTRUCTION",
            status: "PARTIALLY_SUPPORTED",
            evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
            supportingEvidence: [anchor],
          });
        }
      }
    }
  }

  // 4. Sample Flow Accounting Check (`enrolled X ... lost Y ... analyzed Z`)
  const flowMatch = bodyText.match(
    /\benrolled\s+(\d{2,6})\b[^.\n]{0,120}\b(?:lost\s+to\s+follow[\s-]?up|excluded|withdrew)\s+(\d{1,5})\b[^.\n]{0,120}\banalyzed\s+(\d{2,6})\b/i
  );
  if (flowMatch) {
    claimsDiscovered++;
    claimsReconstructed++;
    const enrolled = Number(flowMatch[1]);
    const lost = Number(flowMatch[2]);
    const analyzed = Number(flowMatch[3]);
    const [sStart, sEnd] = findSentenceRangeAround(bodyText, flowMatch.index, flowMatch[0].length);
    const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, sStart, sEnd);
    if (enrolled - lost !== analyzed) {
      majorStatisticalDiscrepancies++;
      findings.push({
        id: `SRV-FLOW-${String(findingCounter++).padStart(2, "0")}`,
        title: `Participant Flow Accounting Discrepancy (${enrolled} - ${lost} != ${analyzed})`,
        allegation: `Enrolled count (${enrolled}) minus attrition/exclusions (${lost}) equals ${enrolled - lost}, which does not reconcile with analyzed N = ${analyzed}.`,
        severity: "MAJOR",
        category: "SAMPLE_FLOW",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        supportingEvidence: [anchor],
      });
    } else {
      consistentArithmeticChecks++;
    }
  }

  // 5. Explicit Code Artifact Binding vs. Code Auditing Separation (ZERO credit for unexecuted code)
  const codeTrimmed = String(replicationCodeText || "").trim();
  const codeAuditState = {
    codeBound: codeTrimmed.length > 0,
    codeSha256: codeTrimmed.length > 0 ? recomputedReplicationCodeSha256 : "",
    codeByteSize: Buffer.byteLength(String(replicationCodeText || ""), "utf8"),
    codeParsed: false,
    codeStaticChecksPassed: false,
    codeExecuted: false,
    codeReproductionResult: "NOT_EXECUTED",
    repositoryUrlMentioned: /\b(?:github\.com|osf\.io|zenodo)\b/i.test(manuscriptText),
    label:
      codeTrimmed.length > 0
        ? "Code artifact cryptographically bound (SHA-256 verified) but not parsed, statically audited, or executed."
        : "No replication code artifact supplied.",
  };

  // 6. Rule-Screened Methodological Signals (Explicitly labeled RULE_SCREENED, never EXPERT_VERIFIED)
  const hasPrereg = /\b(?:NCT\d{6,8}|ISRCTN\d+|PROSPERO|CRD\d+|pre[\s-]?registered|registered\s+protocol)\b/i.test(bodyText);
  const hasBlinding = /\b(?:double[\s-]?blind|triple[\s-]?blind|blinded\s+outcome|masked)\b/i.test(bodyText);
  const hasConfoundingAdj = /\b(?:multivariable|multivariate|adjusted\s+for|propensity\s+score|instrumental\s+variable|directed\s+acyclic)\b/i.test(bodyText);
  const hasLeakageRisk = /\b(?:normalized\s+before\s+splitting|feature\s+selection\s+on\s+the\s+full\s+dataset|tuned\s+on\s+the\s+test\s+set|without\s+external\s+validation)\b/i.test(bodyText);

  const methodsSection = sections.find((s) => s.sectionName === "METHODS" && s.startOffset < refOffset);
  const resultsSection = sections.find((s) => s.sectionName === "RESULTS" && s.startOffset < refOffset);

  if (hasLeakageRisk) {
    const leakMatch = bodyText.match(
      /\b(?:normalized\s+before\s+splitting|feature\s+selection\s+on\s+the\s+full\s+dataset|tuned\s+on\s+the\s+test\s+set|without\s+external\s+validation)\b/i
    );
    if (leakMatch) {
      const [sStart, sEnd] = findSentenceRangeAround(bodyText, leakMatch.index, leakMatch[0].length);
      const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, sStart, sEnd);
      majorStatisticalDiscrepancies++;
      findings.push({
        id: `SRV-METH-${String(findingCounter++).padStart(2, "0")}`,
        title: "Rule-Screened Data Leakage or Validation Split Risk",
        allegation: "Source passage indicates preprocessing, feature selection, or tuning across the full/test dataset or absence of external validation; requires human methodological review.",
        severity: "CRITICAL",
        category: "METHODOLOGICAL_SCREENING",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.RULE_SCREENED,
        supportingEvidence: [anchor],
      });
    }
  }

  if (methodsSection && methodsSection.body.length >= 20) {
    const firstSentenceEnd = methodsSection.body.search(/[.!?](?:\s|$)/);
    const quoteLen = firstSentenceEnd >= 15 ? firstSentenceEnd + 1 : Math.min(methodsSection.body.length, 180);
    const bodyAbsStart = manuscriptText.indexOf(
      methodsSection.body.slice(0, Math.min(40, methodsSection.body.length)),
      methodsSection.startOffset
    );
    if (bodyAbsStart >= 0 && quoteLen >= 15) {
      const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, bodyAbsStart, bodyAbsStart + quoteLen);
      const concerns = [];
      if (design === "RCT" && !hasPrereg) concerns.push("no trial registration identifier located");
      if (design === "RCT" && !hasBlinding) concerns.push("blinding/masking protocol text not located");
      if (design === "OBSERVATIONAL_COHORT" && !hasConfoundingAdj) concerns.push("no confounding-adjustment text located");
      findings.push({
        id: `SRV-METH-${String(findingCounter++).padStart(2, "0")}`,
        title:
          concerns.length > 0
            ? `Rule-Screened Methodological Reporting Gaps (${design})`
            : `Methods Section Source-Located (${design})`,
        allegation:
          concerns.length > 0
            ? `Automated rule screening of the Methods section (${design}) flagged reporting gaps: ${concerns.join("; ")}. Human methodological adjudication required.`
            : `Methods section text was source-located for ${design} design; automated screening cannot confirm substantive validity without human expert adjudication.`,
        severity: concerns.length >= 2 ? "MAJOR" : "MINOR",
        category: "METHODOLOGICAL_SCREENING",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: concerns.length > 0 ? EVIDENCE_STATES.RULE_SCREENED : EVIDENCE_STATES.SOURCE_LOCATED,
        supportingEvidence: [anchor],
      });
    }
  }

  if (findings.length === 0 && resultsSection && resultsSection.body.length >= 20) {
    const bodyAbsStart = manuscriptText.indexOf(
      resultsSection.body.slice(0, Math.min(40, resultsSection.body.length)),
      resultsSection.startOffset
    );
    const quoteLen = Math.min(resultsSection.body.length, 180);
    if (bodyAbsStart >= 0 && quoteLen >= 15) {
      const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, bodyAbsStart, bodyAbsStart + quoteLen);
      findings.push({
        id: `SRV-RES-${String(findingCounter++).padStart(2, "0")}`,
        title: "Primary Results Narrative Source-Located",
        allegation: "Results section passage was source-located; limited machine-reconstructible ratio or 2x2 expressions were detected.",
        severity: "MINOR",
        category: "RESULTS_COVERAGE",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.SOURCE_LOCATED,
        supportingEvidence: [anchor],
      });
    }
  }

  if (findings.length === 0) {
    const trimmedStart = manuscriptText.search(/\S/);
    const snippetEnd = Math.min(manuscriptText.length, trimmedStart + Math.min(160, manuscriptText.trim().length));
    const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, Math.max(0, trimmedStart), snippetEnd);
    findings.push({
      id: "SRV-GATE-01",
      title: "Document Readiness Gate Blocked Full Automated Screening",
      allegation: `Manuscript failed readiness checks (readiness=${readinessCode}, methodsPresent=${methodsPresent}, resultsPresent=${resultsPresent}).`,
      severity: "MAJOR",
      category: "DOCUMENT_READINESS",
      status: "UNVERIFIED",
      evidenceState: EVIDENCE_STATES.UNVERIFIED,
      supportingEvidence: [anchor],
    });
  }

  // 7. Honest Automated-Screening Decision & Constrained ValidationStatus
  // Automated server screening NEVER emits validationStatus="VERIFIED" or VERIFIED_NO_MAJOR_CONCERNS
  // without blinded external expert benchmark validation AND human adjudication sign-off.
  const criticalCount = findings.filter((f) => f.severity === "CRITICAL" && f.evidenceState !== EVIDENCE_STATES.UNVERIFIED).length;
  const majorCount = findings.filter((f) => f.severity === "MAJOR" && f.evidenceState !== EVIDENCE_STATES.UNVERIFIED).length;
  const shouldAbstain = readinessCode === "INCOMPLETE" || readinessCode === "EXTRACTION_FAILURE";

  let refereeDecision;
  const validationStatus = "ADJUDICATED_WITH_CAVEATS";
  if (shouldAbstain) {
    refereeDecision = "INSUFFICIENT_EVIDENCE";
  } else if (criticalCount > 0 || majorStatisticalDiscrepancies >= 2) {
    refereeDecision = "MAJOR_UNRESOLVED_CONCERNS";
  } else if (majorCount > 0 || majorStatisticalDiscrepancies === 1) {
    refereeDecision = "MATERIAL_CONCERNS";
  } else {
    // Clean automated screening pass -> explicitly PROVISIONAL_APPRAISAL requiring human adjudication
    refereeDecision = "PROVISIONAL_APPRAISAL";
  }

  const verdict = mapModeVerdict(job.reviewMode, refereeDecision);
  const clamp = (n) => Math.max(1, Math.min(10, Math.round(n)));

  const isUnassessed = verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT";
  // Notice: Reproducibility awards ZERO bonus for unexecuted/unaudited code artifacts.
  const scores = isUnassessed
    ? {
        methodologyScore: 0,
        significanceScore: 0,
        clarityScore: 0,
        originalityScore: 0,
        mathRigorScore: 0,
        reproducibilityScore: 0,
      }
    : {
        methodologyScore: clamp(
          (methodsPresent ? 7 : 3) +
            (hasPrereg ? 1 : 0) +
            (hasBlinding || hasConfoundingAdj ? 1 : 0) -
            criticalCount * 2 -
            majorCount
        ),
        significanceScore: clamp(7 + (consistentArithmeticChecks > 0 ? 1 : 0) - criticalCount * 2 - Math.min(2, majorCount)),
        clarityScore: clamp(
          (sections.length >= 4 ? 8 : 6) + (tablesAndFiguresDetectable ? 1 : 0) - (readinessCode === "READY_WITH_LIMITATIONS" ? 1 : 0)
        ),
        originalityScore: clamp(6 + (design !== "GENERAL_EMPIRICAL" ? 1 : 0) + (hasPrereg ? 1 : 0) - criticalCount),
        mathRigorScore: clamp(
          (consistentArithmeticChecks > 0 ? 8 : 6) +
            (claimsReconstructed >= 2 && majorStatisticalDiscrepancies === 0 ? 1 : 0) -
            criticalCount * 3 -
            majorStatisticalDiscrepancies * 2
        ),
        reproducibilityScore: clamp(
          5 +
            (codeAuditState.codeExecuted && codeAuditState.codeStaticChecksPassed ? 3 : 0) +
            (hasPrereg ? 1 : 0) +
            (supplementStatus === "PRESENT" ? 1 : 0) -
            (supplementStatus === "ABSENT" ? 1 : 0) -
            criticalCount
        ),
      };

  const abstentionSummaryJson = JSON.stringify({
    shouldAbstainFromVerifiedVerdict: true,
    hardBlockAllVerdicts: shouldAbstain,
    humanAdjudicationRequired: true,
    externallyValidated: false,
    primaryWhatIsMissing: shouldAbstain
      ? "Substantive Methods and/or Results sections required for scientific screening."
      : "Independent human scientific adjudication and blinded external benchmark validation.",
    primaryWhyItMatters: shouldAbstain
      ? "Without complete Methods and Results, quantitative and methodological claims cannot be audited."
      : "Automated text screening and arithmetic checks cannot establish overall scientific validity on their own.",
    primaryBlockedConclusion: shouldAbstain
      ? "Automated screening verdict withheld due to incomplete manuscript."
      : "EXPERT_VERIFIED / final publication or clinical acceptance verdict withheld pending human adjudication.",
    combinedNextSteps: shouldAbstain
      ? ["Upload the complete manuscript containing Methods, Results, and primary tables."]
      : ["Review all anchored arithmetic and rule-screened findings with a qualified domain referee."],
    triggeredReasons: shouldAbstain
      ? [
          {
            trigger: "MISSING_METHODS_OR_RESULTS",
            whatIsMissing: `readiness=${readinessCode}, methodsPresent=${methodsPresent}, resultsPresent=${resultsPresent}`,
            whyItMatters: "Incomplete manuscripts cannot support automated or human adjudication.",
            blockedConclusion: "Automated screening verdict withheld.",
            nextStepsForUser: ["Upload complete manuscript with Methods and Results."],
          },
        ]
      : [
          {
            trigger: "HUMAN_ADJUDICATION_REQUIRED",
            whatIsMissing: "Human domain-expert adjudication and blinded external corpus validation.",
            whyItMatters: "Automated screening is bounded to source location, arithmetic reconstruction, and rule checks.",
            blockedConclusion: "EXPERT_VERIFIED status withheld.",
            nextStepsForUser: ["Perform human peer review using the source-anchored evidence ledger."],
          },
        ],
  });

  const readinessSummaryJson = JSON.stringify({
    readiness: readinessCode,
    searchableTextExists: extractionQualityAcceptable,
    pageCountPlausible: true,
    methodsPresent,
    resultsPresent,
    tablesAndFiguresDetectable,
    referencesSeparated: Boolean(refSection),
    extractionQualityAcceptable,
    visionVerificationState: pdfVisionState.state,
    visionPagesBound: visionVerified,
    visionDigestVerified: visionVerified,
    pdfPagesVerifiedCount: pdfVisionState.pageCount,
    textPageMarkersDetected,
    supplementStatus,
    reasons: [
      ...(shouldAbstain ? ["Substantive Methods or Results missing."] : []),
      ...(!visionVerified ? ["PDF page vision manifest was not supplied (text-only screening)."] : []),
    ],
    requestedActions: [
      ...(shouldAbstain ? ["Upload complete manuscript."] : []),
      ...(!visionVerified ? ["Attach verified PDF page-vision manifest if figure/table visual audit is required."] : []),
    ],
  });

  const coverageLabel = shouldAbstain
    ? "Evidence insufficient"
    : visionVerified
      ? "Automated screening with verified PDF vision manifest (human adjudication required)"
      : "Automated text-only screening (PDF vision not supplied; human adjudication required)";

  const refereeCoverageJson = JSON.stringify({
    pagesExtracted: totalTextPages,
    totalPages: totalTextPages,
    textPagesAnalyzed: totalTextPages,
    textPageMarkersDetected,
    pdfPagesAnalyzed,
    pdfVisionState: pdfVisionState.state,
    pagesAnalyzed: visionVerified ? pdfVisionState.pageCount : 0,
    pagesOmitted: 0,
    claimsDiscovered,
    claimsRetained: findings.length,
    claimsReconstructed,
    claimsSkipped: 0,
    unsupportedClaims: findings.filter((f) => f.evidenceState === EVIDENCE_STATES.UNVERIFIED).length,
    unresolvedClaims: shouldAbstain ? 1 : 0,
    sourceAnchorsVerified: findings.filter((f) => f.evidenceState !== EVIDENCE_STATES.UNVERIFIED).length,
    interPassDisagreements: 0,
    extractionCapApplied: false,
    claimCapApplied: false,
    humanAdjudicationRequired: true,
    externallyValidated: false,
    codeAuditState,
    metadataExtraction,
    standardizedLabel: coverageLabel,
  });

  const abstractSummary = `Automated server screening of "${title}" (${design}, ${totalTextPages} text page(s), PDF vision=${pdfVisionState.state}, SHA-256 ${recomputedManuscriptSha256.slice(0, 12)}): reconstructed ${claimsReconstructed} quantitative expression(s), recorded ${consistentArithmeticChecks} consistent arithmetic check(s), and flagged ${majorStatisticalDiscrepancies} discrepancy/risk item(s). Human scientific adjudication required.`;
  const blueTeamVerification = `Anchored ${findings.filter((f) => f.evidenceState !== EVIDENCE_STATES.UNVERIFIED).length} verbatim source finding(s) against manuscript digest ${recomputedManuscriptSha256.slice(0, 12)}; readiness=${readinessCode}, visionState=${pdfVisionState.state}, methodsPresent=${methodsPresent}, resultsPresent=${resultsPresent}. No finding is labeled EXPERT_VERIFIED.`;
  const redTeamCritique =
    majorStatisticalDiscrepancies > 0
      ? `Automated screening flagged ${majorStatisticalDiscrepancies} source-anchored discrepancy/risk item(s) (${criticalCount} critical, ${majorCount} major): ${findings.filter((f) => f.severity === "CRITICAL" || f.severity === "MAJOR").map((f) => f.title).join("; ")}.`
      : `Automated screening found no arithmetic interval/2x2 contradictions across ${claimsReconstructed} reconstructed expression(s) in "${title}"; substantive scientific validity still requires human referee adjudication.`;
  const mathAuditReport = `Automated arithmetic reconstruction: discovered=${claimsDiscovered}, reconstructed=${claimsReconstructed}, consistentChecks=${consistentArithmeticChecks}, discrepancies=${majorStatisticalDiscrepancies}.`;
  const codeAuditReport = codeAuditState.label;
  const editorNote = `Decision=${refereeDecision}, Verdict=${verdict} (${job.reviewMode}), ValidationStatus=${validationStatus}. Engine role: manuscript-bound automated screening and audit assistant with cryptographic provenance; human scientific adjudication required (externallyValidated=false).`;
  const formattedDossier = [
    `# Automated Scientific Screening Dossier (Cryptographic Provenance): ${title}`,
    `Authors: ${authors} (confidence=${metadataExtraction.authors.confidence}) | Year: ${publicationYear || "Unconfirmed"} (confidence=${metadataExtraction.publicationYear.confidence})`,
    `Study Design: ${design} | Readiness: ${readinessCode} | Vision: ${pdfVisionState.state} | Decision: ${refereeDecision} | Verdict: ${verdict}`,
    `Manuscript SHA-256: ${recomputedManuscriptSha256}`,
    `Notice: Manuscript-bound automated screening output only. No finding is EXPERT_VERIFIED; human scientific adjudication is required.`,
    "",
    "## Executive Summary",
    abstractSummary,
    "",
    "## Arithmetic & Quantitative Screening",
    mathAuditReport,
    "",
    "## Code Artifact Binding & Audit Status",
    codeAuditReport,
    "",
    "## Source-Anchored Findings",
    ...findings.map((f) => `- [${f.severity}/${f.evidenceState}] ${f.id} ${f.title}: ${f.allegation}`),
    "",
    "## Determination & Human Adjudication Gate",
    editorNote,
  ].join("\n");

  return {
    analysisId: `srv-${job.jobId}`,
    title,
    authors,
    publicationYear,
    venueOrCitation: String(uploadDoc.venueOrCitation || ""),
    isEmpirical: design !== "THEORETICAL_PROOF",
    refereeDecision,
    verdict,
    validationStatus,
    schemaVersion: 5,
    scores,
    reproducibilityJustification: `${codeAuditState.label} Unexecuted artifacts receive zero reproducibility execution credit.`,
    refereeConfidence: shouldAbstain ? 1 : majorStatisticalDiscrepancies > 0 ? 3 : 3,
    extractionConfidence: extractionQualityAcceptable ? (visionVerified ? 5 : 4) : 2,
    coverageDisclosure: `${coverageLabel} (textPages=${totalTextPages}; pdfPagesAnalyzed=${pdfPagesAnalyzed === null ? "null (not supplied)" : pdfPagesAnalyzed}; ${claimsReconstructed} arithmetic checks; design=${design}).`,
    structuredFindingsJson: JSON.stringify(findings),
    abstentionSummaryJson,
    readinessSummaryJson,
    refereeCoverageJson,
    abstractSummary,
    researchQuestion: `Automated screening of quantitative consistency and reporting structure in "${title}" (${design}).`,
    keyMethodology: `${design} automated screening (methodsPresent=${methodsPresent}, resultsPresent=${resultsPresent}, visionState=${pdfVisionState.state}, codeBound=${codeAuditState.codeBound}, codeExecuted=false).`,
    coreContributions: `Cryptographically bound automated screening of ${claimsReconstructed} quantitative expression(s) across ${totalTextPages} text page(s).`,
    redTeamCritique,
    blueTeamVerification,
    mathAuditReport,
    codeAuditReport,
    editorNote,
    formattedDossier,
    replicationCodeSha256: recomputedReplicationCodeSha256,
    pdfVisionDigestSha256: recomputedPdfVisionDigestSha256,
    pdfVisionState,
    codeAuditState,
    metadataExtraction,
    humanAdjudicationRequired: true,
    externallyValidated: false,
    providerRoute: "PaperCriticAutomatedScreeningV3",
    modelId: "automated-screening-engine-v3",
    engineRole: "manuscript-bound automated screening and audit assistant with cryptographic provenance; human scientific adjudication required",
  };
}

/**
 * Server-side retention purge worker: deletes expired `manuscript_uploads` past `retentionDeleteAfter`,
 * removes backing private object-store artifacts if present, and writes an immutable
 * `users/{userId}/deletion_audit_logs/{auditId}` record for every purged artifact.
 */
async function purgeExpiredManuscriptUploads({
  store,
  objectStore = null,
  candidateUploadPaths = [],
  purgerId = "paper-critic-retention-purger-v1",
  nowMs = Date.now(),
}) {
  const summary = { inspected: 0, purged: 0, skippedNotExpired: 0, errors: 0 };
  for (const uploadPath of candidateUploadPaths) {
    summary.inspected++;
    try {
      const match = /^users\/([a-zA-Z0-9_-]{1,128})\/manuscript_uploads\/([a-zA-Z0-9_-]{1,128})$/.exec(uploadPath);
      if (!match) {
        summary.errors++;
        continue;
      }
      const [, userId, uploadId] = match;
      const uploadDoc = await store.runTransaction(async (tx) => tx.get(uploadPath));
      if (!uploadDoc) continue;
      const deleteAfterMs = toMillis(uploadDoc.retentionDeleteAfter);
      if (!(deleteAfterMs > 0) || deleteAfterMs > nowMs) {
        summary.skippedNotExpired++;
        continue;
      }

      if (uploadDoc.artifactStoragePath && objectStore && typeof objectStore.deleteObject === "function") {
        const safePath = validatePrivateObjectPath(userId, uploadDoc.artifactStoragePath);
        await objectStore.deleteObject(safePath, String(uploadDoc.artifactStorageBucket || ""));
      }
      if (uploadDoc.codeStoragePath && objectStore && typeof objectStore.deleteObject === "function") {
        const safeCodePath = validatePrivateObjectPath(userId, uploadDoc.codeStoragePath);
        await objectStore.deleteObject(safeCodePath, String(uploadDoc.artifactStorageBucket || ""));
      }

      const auditId = `del_${uploadId}_${nowMs}`;
      const auditPath = `users/${userId}/deletion_audit_logs/${auditId}`;
      await store.runTransaction(async (tx) => {
        const fresh = await tx.get(uploadPath);
        if (!fresh) return;
        if (typeof tx.delete === "function") {
          tx.delete(uploadPath);
        }
        tx.set(auditPath, {
          userId,
          auditId,
          uploadId,
          uploadPath,
          artifactStoragePath: String(fresh.artifactStoragePath || ""),
          codeStoragePath: String(fresh.codeStoragePath || ""),
          manuscriptSha256: String(fresh.declaredManuscriptSha256 || ""),
          purgerId,
          deletedAt: new Date(nowMs),
          reason: "RETENTION_WINDOW_EXPIRED",
        });
      });
      summary.purged++;
    } catch {
      summary.errors++;
    }
  }
  return summary;
}

module.exports = {
  EVIDENCE_STATES,
  VISION_VERIFICATION_STATES,
  MAX_INLINE_MANUSCRIPT_BYTES,
  MAX_INLINE_CODE_BYTES,
  retrieveAndVerifyManuscriptUpload,
  inspectPdfVisionManifest,
  recomputePdfVisionManifestDigest,
  extractMetadataWithConfidence,
  resolvePageForOffset,
  detectSections,
  resolveSectionForOffset,
  computeCanonicalAnchorId,
  buildAnchor,
  runServerRefereeAdjudication,
  purgeExpiredManuscriptUploads,
};
