"use strict";

const { sha256Hex } = require("./attestationSigner");
const {
  ALLOWED_CODE_REPRO_STATES,
  ALLOWED_SCORE_STATUSES,
  buildBoundedMedicalAuditDossierServer,
} = require("./medicalPsychiatryEngine");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;
const UPLOAD_PATH_REGEX = /^users\/([a-zA-Z0-9_-]{1,128})\/manuscript_uploads\/([a-zA-Z0-9_-]{1,128})$/;
const MAX_INLINE_MANUSCRIPT_BYTES = 65_536; // 64KB strict inline Firestore bound
const MAX_INLINE_CODE_BYTES = 32_768; // 32KB strict inline code bound
const MAX_OBJECT_MANUSCRIPT_BYTES = 20 * 1024 * 1024; // 20MB object-storage manuscript bound
const MAX_OBJECT_SUPPLEMENT_BYTES = 10 * 1024 * 1024; // 10MB object-storage supplement bound
const MAX_OBJECT_CODE_BYTES = 5 * 1024 * 1024; // 5MB object-storage code bound
const ALLOWED_STORAGE_PROFILE_ID = "DEFAULT_PRIVATE_ARTIFACTS";

/**
 * Explicit finding evidence states.
 * Automated server execution can ONLY produce `SOURCE_LOCATED`, `DATA_EXTRACTED`,
 * `ARITHMETIC_RECONSTRUCTED`, `STATISTICALLY_CONSISTENT`, `RULE_SCREENED`, `POTENTIAL_BIAS`,
 * `CLINICALLY_RELEVANT_CONCERN`, `INDETERMINATE`, or `UNVERIFIED`.
 * `HUMAN_CONFIRMED` and `EXPERT_VERIFIED` are reserved exclusively for human-adjudicated / externally validated outputs.
 */
const EVIDENCE_STATES = Object.freeze({
  SOURCE_LOCATED: "SOURCE_LOCATED",
  DATA_EXTRACTED: "DATA_EXTRACTED",
  ARITHMETIC_RECONSTRUCTED: "ARITHMETIC_RECONSTRUCTED",
  STATISTICALLY_CONSISTENT: "STATISTICALLY_CONSISTENT",
  RULE_SCREENED: "RULE_SCREENED",
  POTENTIAL_BIAS: "POTENTIAL_BIAS",
  CLINICALLY_RELEVANT_CONCERN: "CLINICALLY_RELEVANT_CONCERN",
  INDETERMINATE: "INDETERMINATE",
  HUMAN_CONFIRMED: "HUMAN_CONFIRMED",
  EXPERT_VERIFIED: "EXPERT_VERIFIED",
  UNVERIFIED: "UNVERIFIED",
});

const STATS_VERIFICATION_STATES = Object.freeze({
  CLAIM_LOCATED: "CLAIM_LOCATED",
  RESULT_RECONSTRUCTED: "RESULT_RECONSTRUCTED",
  EXECUTION_VERIFIED: "EXECUTION_VERIFIED",
});

const VISION_VERIFICATION_STATES = Object.freeze({
  NOT_SUPPLIED: "NOT_SUPPLIED",
  SUPPLIED_UNVERIFIED: "SUPPLIED_UNVERIFIED",
  SUPPLIED_AND_VERIFIED: "SUPPLIED_AND_VERIFIED",
});

const SECTION_HEADER_REGEX =
  /^\s*(?:#+\s*|\d+(?:\.\d+)*\.?\s+)?(abstract|introduction|background|methods?|materials?\s+and\s+methods?|methodology|study\s+design|patients?\s+and\s+methods?|results?|findings?|outcomes?|discussion|limitations?|conclusions?|supplementary\s+material|appendix|references|bibliography)\b\s*[:.\-—]?/gim;

const STUB_BODY_REGEX =
  /^(?:tbd|todo|n\/a|none|pending|not\s+applicable|see\s+supplement(?:ary)?|omitted|placeholder|coming\s+soon)[\s.!?;,-]*$/i;

const METHODS_SUBSTANTIVE_REGEX =
  /\b(?:randomi[sz]\w*|cohort|participants?|patients?|subjects?|sample|dataset|model|regression|anova|t-test|chi-square|hazard|odds|cox|mann-whitney|wilcoxon|bootstrap|cross-validation|protocol|enrolled|assigned|measured|analyzed|analysed|assay|architecture|training|evaluation|algorithm|theorem|proof|simulation|survey|inclusion|exclusion|blinding|placebo|exposure|outcome|covariates?)\b/i;

const RESULTS_SUBSTANTIVE_REGEX =
  /(?:\b(?:p\s*[<=>≤≥]\s*0?\.\d+|95%\s*ci|confidence\s+interval|hazard\s+ratio|odds\s+ratio|risk\s+ratio|mean|median|sd|iqr|accuracy|auroc|auc|f1|precision|recall|sensitivity|specificity|table\s+\d+|figure\s+\d+|fig\.\s*\d+|significant\w*|increased|decreased|associated|compared|observed|achieved|outperformed|baseline)\b|\d+(?:\.\d+)?\s*%)/i;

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
 * Inspects and recomputes the canonical SHA-256 digest of a structured PDF page-vision manifest,
 * and validates immutable page/cell/region anchors for any extracted table or figure values.
 */
function inspectPdfVisionManifest(pdfVisionManifestJson) {
  const emptyVisualSummary = {
    anchoredTablesCount: 0,
    anchoredTableCellsCount: 0,
    anchoredFiguresCount: 0,
    anchoredFigureValuesCount: 0,
    anchoredEquationsCount: 0,
    anchoredSupplementsCount: 0,
    anchoredAppendicesCount: 0,
    omittedPagesCount: 0,
    totalDocumentPages: 0,
  };
  if (typeof pdfVisionManifestJson !== "string" || !pdfVisionManifestJson.trim()) {
    return {
      state: VISION_VERIFICATION_STATES.NOT_SUPPLIED,
      digest: "",
      pageCount: 0,
      verifiedPageNumbers: [],
      visualExtractionSummary: emptyVisualSummary,
    };
  }
  let parsed;
  try {
    parsed = JSON.parse(pdfVisionManifestJson);
  } catch {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "pdfVisionManifestJson is not valid JSON");
  }
  const pages = Array.isArray(parsed)
    ? parsed
    : Array.isArray(parsed?.pages)
      ? parsed.pages
      : Array.isArray(parsed?.pageRecords)
        ? parsed.pageRecords
        : null;
  if (!pages || pages.length === 0) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "pdfVisionManifestJson must contain a non-empty pages array");
  }
  const pageShaMap = new Map();
  const canonicalRows = pages.map((p, idx) => {
    const pageNum = Number(p?.pageNumber ?? idx + 1);
    const sha = String(p?.imageSha256 || p?.pageSha256 || p?.sha256Hex || "").trim().toLowerCase();
    const width = Number(p?.width || 0);
    const height = Number(p?.height || 0);
    if (!Number.isInteger(pageNum) || pageNum < 1 || !HEX64_REGEX.test(sha)) {
      throw makeCodedError("CONTENT_DIGEST_MISMATCH", `Invalid PDF vision page entry at index ${idx}`);
    }
    pageShaMap.set(pageNum, sha);
    return `${pageNum}:${sha}:${width}x${height}`;
  });

  function validateBoundingBox(box, label) {
    if (
      !box ||
      typeof box !== "object" ||
      !Number.isFinite(Number(box.x)) ||
      !Number.isFinite(Number(box.y)) ||
      !Number.isFinite(Number(box.width)) ||
      !Number.isFinite(Number(box.height)) ||
      Number(box.width) <= 0 ||
      Number(box.height) <= 0
    ) {
      throw makeCodedError("INVALID_VISUAL_ANCHOR", `${label} requires a valid numeric boundingBox {x, y, width, height}`);
    }
  }

  const tableExtractions = Array.isArray(parsed?.tableExtractions)
    ? parsed.tableExtractions
    : Array.isArray(parsed?.tables)
      ? parsed.tables
      : [];
  const anchoredTableIds = new Set();
  let anchoredTableCellsCount = 0;
  for (let i = 0; i < tableExtractions.length; i++) {
    const entry = tableExtractions[i];
    const tableId = String(entry?.tableId || "").trim();
    const pageNum = Number(entry?.pageNumber);
    const entrySha = String(entry?.pageImageSha256 || entry?.imageSha256 || "").trim().toLowerCase();
    if (!tableId || !pageShaMap.has(pageNum) || entrySha !== pageShaMap.get(pageNum)) {
      throw makeCodedError(
        "INVALID_VISUAL_ANCHOR",
        `Table extraction[${i}] must include a valid tableId, verified pageNumber, and matching pageImageSha256`
      );
    }
    const cells = Array.isArray(entry?.cells) ? entry.cells : [entry];
    if (cells.length === 0) {
      throw makeCodedError("INVALID_VISUAL_ANCHOR", `Table '${tableId}' extraction has no anchored cells`);
    }
    for (let cIdx = 0; cIdx < cells.length; cIdx++) {
      const cell = cells[cIdx];
      const hasRow = Number.isInteger(cell?.rowIndex) && cell.rowIndex >= 0 || Boolean(String(cell?.rowLabel || "").trim());
      const hasCol = Number.isInteger(cell?.colIndex) && cell.colIndex >= 0 || Boolean(String(cell?.colLabel || "").trim());
      if (!hasRow || !hasCol || cell?.value === undefined || cell?.value === null || String(cell.value).trim() === "") {
        throw makeCodedError(
          "INVALID_VISUAL_ANCHOR",
          `Table '${tableId}' cell[${cIdx}] requires row/column coordinates and a non-empty extracted value`
        );
      }
      validateBoundingBox(cell?.boundingBox || entry?.boundingBox, `Table '${tableId}' cell[${cIdx}]`);
      anchoredTableCellsCount++;
    }
    anchoredTableIds.add(tableId.toLowerCase());
  }

  const figureExtractions = Array.isArray(parsed?.figureExtractions)
    ? parsed.figureExtractions
    : Array.isArray(parsed?.figures)
      ? parsed.figures
      : [];
  const anchoredFigureIds = new Set();
  let anchoredFigureValuesCount = 0;
  for (let i = 0; i < figureExtractions.length; i++) {
    const entry = figureExtractions[i];
    const figureId = String(entry?.figureId || "").trim();
    const pageNum = Number(entry?.pageNumber);
    const entrySha = String(entry?.pageImageSha256 || entry?.imageSha256 || "").trim().toLowerCase();
    if (!figureId || !pageShaMap.has(pageNum) || entrySha !== pageShaMap.get(pageNum)) {
      throw makeCodedError(
        "INVALID_VISUAL_ANCHOR",
        `Figure extraction[${i}] must include a valid figureId, verified pageNumber, and matching pageImageSha256`
      );
    }
    const values = Array.isArray(entry?.values) ? entry.values : [entry];
    for (let vIdx = 0; vIdx < values.length; vIdx++) {
      const val = values[vIdx];
      validateBoundingBox(val?.regionBox || val?.boundingBox || entry?.boundingBox, `Figure '${figureId}' value[${vIdx}]`);
      anchoredFigureValuesCount++;
    }
    anchoredFigureIds.add(figureId.toLowerCase());
  }

  const equationExtractions = Array.isArray(parsed?.equationExtractions) ? parsed.equationExtractions : [];
  const supplementExtractions = Array.isArray(parsed?.supplementExtractions) ? parsed.supplementExtractions : [];
  const appendixExtractions = Array.isArray(parsed?.appendixExtractions) ? parsed.appendixExtractions : [];
  const totalDocPages = Math.max(pages.length, Number(parsed?.totalDocumentPages || pages.length));
  const explicitOmittedPages = Array.isArray(parsed?.omittedPageNumbers) ? parsed.omittedPageNumbers.length : 0;
  const omittedPagesCount = Math.max(explicitOmittedPages, Math.max(0, totalDocPages - pages.length));

  return {
    state: VISION_VERIFICATION_STATES.SUPPLIED_AND_VERIFIED,
    digest: sha256Hex(`pdf_vision_manifest_v1\n${canonicalRows.join("\n")}`),
    pageCount: pages.length,
    verifiedPageNumbers: pages.map((p, idx) => Number(p?.pageNumber ?? idx + 1)),
    visualExtractionSummary: {
      anchoredTablesCount: anchoredTableIds.size,
      anchoredTableCellsCount,
      anchoredFiguresCount: anchoredFigureIds.size,
      anchoredFigureValuesCount,
      anchoredEquationsCount: equationExtractions.length,
      anchoredSupplementsCount: supplementExtractions.length,
      anchoredAppendicesCount: appendixExtractions.length,
      omittedPagesCount,
      totalDocumentPages: totalDocPages,
    },
  };
}

function recomputePdfVisionManifestDigest(pdfVisionManifestJson) {
  return inspectPdfVisionManifest(pdfVisionManifestJson).digest;
}

function validatePrivateObjectPath(userId, objectPath) {
  const normalized = String(objectPath || "").trim();
  const expectedPrefix = `private_artifacts/${userId}/`;
  if (
    !normalized.startsWith(expectedPrefix) ||
    normalized.includes("..") ||
    normalized.length <= expectedPrefix.length ||
    normalized.length > 320
  ) {
    throw makeCodedError("CONTENT_UNAVAILABLE", "Invalid or unauthorized artifactStoragePath");
  }
  return normalized;
}

/**
 * Reassembles a private object from owner-scoped streamed chunks (`users/{userId}/private_object_blobs`)
 * when an external Cloud Storage adapter does not hold the object directly.
 */
async function readStreamedObjectFromFirestoreBlobs({
  store,
  userId,
  sessionId,
  uploadId,
  artifactStoragePath,
  expectedChunkCount,
  expectedObjectGeneration,
}) {
  if (!store || !sessionId || !(expectedChunkCount >= 1)) return null;
  const chunks = [];
  for (let i = 0; i < expectedChunkCount; i++) {
    const blobId = `${sessionId}_chunk_${i}`;
    const blobPath = `users/${userId}/private_object_blobs/${blobId}`;
    const blob = await store.runTransaction(async (tx) => tx.get(blobPath));
    if (!blob || typeof blob !== "object") {
      return null;
    }
    const blobObjectPath = String(blob.artifactStoragePath || blob.objectPath || "");
    if (
      blob.userId !== userId ||
      blob.sessionId !== sessionId ||
      blob.uploadId !== uploadId ||
      blobObjectPath !== artifactStoragePath ||
      Number(blob.objectGeneration) !== Number(expectedObjectGeneration) ||
      Number(blob.chunkIndex) !== i
    ) {
      throw makeCodedError("OBJECT_GENERATION_MISMATCH", `Streamed blob chunk ${i} metadata or generation mismatch`);
    }
    const chunkText = String(blob.payloadUtf8 ?? blob.chunkUtf8 ?? "");
    const recomputedChunkSha = sha256Hex(chunkText);
    if (recomputedChunkSha !== String(blob.chunkSha256Hex || "").toLowerCase()) {
      throw makeCodedError("CONTENT_DIGEST_MISMATCH", `Streamed blob chunk ${i} SHA-256 mismatch`);
    }
    chunks.push(chunkText);
  }
  const fullContent = chunks.join("");
  const sha = sha256Hex(fullContent);
  const byteSize = Buffer.byteLength(fullContent, "utf8");
  return {
    content: fullContent,
    generation: Number(expectedObjectGeneration),
    etag: `etag_${expectedObjectGeneration}_${sha.slice(0, 32)}`,
    byteSize,
    sha256Hex: sha,
  };
}

/**
 * Reads an object and its generation/ETag metadata from either the configured private `objectStore`
 * (using ONLY the server-configured bucket) or the owner-scoped streamed blob collection.
 */
async function readVerifiedPrivateObject({
  store,
  objectStore,
  userId,
  uploadId,
  sessionId,
  safePath,
  expectedGeneration,
  expectedEtag,
  expectedByteSize,
  expectedChunkCount = 0,
  serverBucketName = "",
}) {
  let objMeta = null;
  if (objectStore) {
    if (typeof objectStore.readObjectWithMetadata === "function") {
      try {
        const res = await objectStore.readObjectWithMetadata(safePath, { serverBucketName });
        if (res && typeof res === "object") {
          const contentStr = typeof res.content === "string" ? res.content : typeof res.text === "string" ? res.text : null;
          if (contentStr !== null) {
            const sha = sha256Hex(contentStr);
            objMeta = {
              content: contentStr,
              generation: Number(res.generation ?? expectedGeneration),
              etag: String(res.etag ?? (expectedEtag || `etag_${expectedGeneration}_${sha.slice(0, 32)}`)),
              byteSize: Buffer.byteLength(contentStr, "utf8"),
              sha256Hex: sha,
            };
          }
        }
      } catch (err) {
        if (err && err.code !== "OBJECT_NOT_FOUND") throw err;
      }
    } else if (typeof objectStore.readUtf8 === "function") {
      try {
        const raw = await objectStore.readUtf8(safePath, serverBucketName);
        if (typeof raw === "string") {
          const sha = sha256Hex(raw);
          const customMeta =
            typeof objectStore.getObjectMetadata === "function"
              ? await objectStore.getObjectMetadata(safePath, serverBucketName)
              : null;
          objMeta = {
            content: raw,
            generation: Number(customMeta?.generation ?? expectedGeneration),
            etag: String(customMeta?.etag ?? (expectedEtag || `etag_${expectedGeneration}_${sha.slice(0, 32)}`)),
            byteSize: Buffer.byteLength(raw, "utf8"),
            sha256Hex: sha,
          };
        } else if (raw && typeof raw === "object") {
          const contentStr = typeof raw.content === "string" ? raw.content : typeof raw.text === "string" ? raw.text : "";
          objMeta = { ...raw, content: contentStr };
        }
      } catch (err) {
        if (err && err.code !== "OBJECT_NOT_FOUND") throw err;
      }
    }
  }

  if (!objMeta && store && sessionId) {
    objMeta = await readStreamedObjectFromFirestoreBlobs({
      store,
      userId,
      sessionId,
      uploadId,
      artifactStoragePath: safePath,
      expectedChunkCount: expectedChunkCount || 1,
      expectedObjectGeneration: expectedGeneration,
    });
  }

  if (!objMeta || typeof objMeta.content !== "string") {
    throw makeCodedError("CONTENT_UNAVAILABLE", `Private object not found at ${safePath}`);
  }

  if (Number(expectedGeneration) >= 1 && Number(objMeta.generation) !== Number(expectedGeneration)) {
    throw makeCodedError(
      "OBJECT_GENERATION_MISMATCH",
      `Private object generation (${objMeta.generation}) disagrees with committed generation (${expectedGeneration})`
    );
  }
  if (expectedEtag && String(objMeta.etag || "") !== String(expectedEtag)) {
    throw makeCodedError(
      "OBJECT_GENERATION_MISMATCH",
      `Private object ETag ('${objMeta.etag}') disagrees with committed ETag ('${expectedEtag}')`
    );
  }
  const actualBytes = Buffer.byteLength(objMeta.content, "utf8");
  if (expectedByteSize > 0 && actualBytes !== Number(expectedByteSize)) {
    throw makeCodedError(
      "CONTENT_DIGEST_MISMATCH",
      `Private object byteSize (${actualBytes}) disagrees with committed byteSize (${expectedByteSize})`
    );
  }

  return objMeta;
}

/**
 * Retrieves the owner-scoped manuscript upload artifact from either:
 * 1. `PRIVATE_OBJECT_STORE` (primary path for full manuscripts/PDFs/code up to 20MB stored in the
 *    server-configured private object store, bound to an immutable upload completion receipt with
 *    `objectGeneration` + `etag` + `byteSize` + `sha256Hex`), or
 * 2. `INLINE_BOUNDED` (strictly capped at <= 64KB manuscript UTF-8 and <= 32KB code UTF-8).
 *
 * Server-side bucket isolation: rejects any upload document that attempts to specify a client-controlled
 * `artifactStorageBucket` or unknown `storageProfileId` (`INVALID_STORAGE_BUCKET`).
 */
async function retrieveAndVerifyManuscriptUpload({
  store,
  objectStore = null,
  userId,
  job,
  nowMs = Date.now(),
  serverBucketName = process.env.PAPER_CRITIC_PRIVATE_BUCKET || "",
}) {
  const uploadPath = String(job.manuscriptUploadPath || "");
  const match = UPLOAD_PATH_REGEX.exec(uploadPath);
  if (!match || match[1] !== userId || uploadPath.includes("..")) {
    throw makeCodedError("CONTENT_UNAVAILABLE", "Invalid or cross-user manuscriptUploadPath");
  }
  const uploadId = match[2];

  const uploadDoc = await store.runTransaction(async (tx) => tx.get(uploadPath));
  if (!uploadDoc || typeof uploadDoc !== "object") {
    throw makeCodedError("CONTENT_UNAVAILABLE", "Referenced manuscript upload does not exist");
  }
  if (uploadDoc.userId !== userId || uploadDoc.uploadId !== uploadId) {
    throw makeCodedError("INVALID_OWNER", "Manuscript upload owner or uploadId mismatch");
  }

  const retentionDeleteAfterMs = toMillis(uploadDoc.retentionDeleteAfter);
  if (retentionDeleteAfterMs > 0 && retentionDeleteAfterMs <= nowMs) {
    throw makeCodedError("CONTENT_UNAVAILABLE", "Manuscript upload has passed its retention expiry window");
  }

  // Server-only bucket isolation: reject any client-supplied bucket name
  if (uploadDoc.artifactStorageBucket !== undefined && String(uploadDoc.artifactStorageBucket || "").trim() !== "") {
    throw makeCodedError(
      "INVALID_STORAGE_BUCKET",
      "Client-controlled artifactStorageBucket is prohibited; bucket resolution is strictly server-configured"
    );
  }

  const storageMode = String(
    uploadDoc.storageMode || (uploadDoc.artifactStoragePath ? "PRIVATE_OBJECT_STORE" : "INLINE_BOUNDED")
  );
  let manuscriptText = "";
  let supplementText = "";
  let replicationCodeText = "";
  let verifiedManuscriptObjectGeneration = 0;
  let verifiedManuscriptObjectEtag = "";

  if (storageMode === "PRIVATE_OBJECT_STORE") {
    const profileId = String(uploadDoc.storageProfileId || "");
    if (profileId !== ALLOWED_STORAGE_PROFILE_ID) {
      throw makeCodedError(
        "INVALID_STORAGE_BUCKET",
        `Unsupported or missing storageProfileId '${profileId}'; expected '${ALLOWED_STORAGE_PROFILE_ID}'`
      );
    }
    const uploadSessionId = String(uploadDoc.uploadSessionId || "").trim();
    const expectedGeneration = Number(uploadDoc.manuscriptObjectGeneration || 0);
    const expectedEtag = String(uploadDoc.manuscriptObjectEtag || "").trim();
    const expectedByteSize = Number(uploadDoc.manuscriptByteSize || 0);
    if (!uploadSessionId || !Number.isInteger(expectedGeneration) || expectedGeneration < 1 || !expectedEtag) {
      throw makeCodedError(
        "CONTENT_UNAVAILABLE",
        "PRIVATE_OBJECT_STORE upload requires uploadSessionId, manuscriptObjectGeneration >= 1, and manuscriptObjectEtag"
      );
    }
    const safePath = validatePrivateObjectPath(userId, uploadDoc.artifactStoragePath);

    // Verify immutable upload session completion receipt if present in store
    const sessionPath = `users/${userId}/upload_sessions/${uploadSessionId}`;
    const sessionDoc = await store.runTransaction(async (tx) => tx.get(sessionPath));
    if (!sessionDoc || typeof sessionDoc !== "object") {
      throw makeCodedError(
        "CONTENT_UNAVAILABLE",
        `Missing verified upload session receipt at ${sessionPath}`
      );
    }
    const sessionArtifactPath = String(sessionDoc.artifactStoragePath || sessionDoc.objectPath || "");
    if (
      sessionDoc.userId !== userId ||
      sessionDoc.sessionId !== uploadSessionId ||
      sessionDoc.uploadId !== uploadId ||
      sessionDoc.storageProfileId !== ALLOWED_STORAGE_PROFILE_ID ||
      sessionArtifactPath !== safePath ||
      sessionDoc.status !== "COMPLETED"
    ) {
      throw makeCodedError("CONTENT_UNAVAILABLE", "Upload session receipt identity or status mismatch");
    }
    if (
      Number(sessionDoc.objectGeneration) !== expectedGeneration ||
      String(sessionDoc.etag || "") !== expectedEtag
    ) {
      throw makeCodedError(
        "OBJECT_GENERATION_MISMATCH",
        "Upload session receipt objectGeneration or ETag disagrees with manuscript_uploads metadata"
      );
    }
    if (
      Number(sessionDoc.byteSize) !== expectedByteSize ||
      String(sessionDoc.sha256Hex || "").toLowerCase() !== String(uploadDoc.declaredManuscriptSha256 || "").toLowerCase()
    ) {
      throw makeCodedError(
        "CONTENT_DIGEST_MISMATCH",
        "Upload session receipt byteSize or SHA-256 disagrees with manuscript_uploads metadata"
      );
    }
    if (
      job.manuscriptObjectGeneration !== undefined &&
      Number(job.manuscriptObjectGeneration || 0) > 0 &&
      Number(job.manuscriptObjectGeneration) !== expectedGeneration
    ) {
      throw makeCodedError(
        "OBJECT_GENERATION_MISMATCH",
        "Job manuscriptObjectGeneration disagrees with upload manuscriptObjectGeneration"
      );
    }

    const manuscriptObj = await readVerifiedPrivateObject({
      store,
      objectStore,
      userId,
      uploadId,
      sessionId: uploadSessionId,
      safePath,
      expectedGeneration,
      expectedEtag,
      expectedByteSize,
      expectedChunkCount: Number(sessionDoc.chunkCount || 1),
      serverBucketName,
    });
    manuscriptText = manuscriptObj.content;
    verifiedManuscriptObjectGeneration = Number(manuscriptObj.generation);
    verifiedManuscriptObjectEtag = String(manuscriptObj.etag);

    if (uploadDoc.codeStoragePath) {
      const safeCodePath = validatePrivateObjectPath(userId, uploadDoc.codeStoragePath);
      const codeObj = await readVerifiedPrivateObject({
        store,
        objectStore,
        userId,
        uploadId,
        sessionId: `${uploadSessionId}_code`,
        safePath: safeCodePath,
        expectedGeneration: Number(uploadDoc.codeObjectGeneration || sessionDoc.codeObjectGeneration || 1),
        expectedEtag: String(uploadDoc.codeObjectEtag || sessionDoc.codeObjectEtag || ""),
        expectedByteSize: Number(uploadDoc.codeByteSize || sessionDoc.codeByteSize || 0),
        expectedChunkCount: Number(sessionDoc.codeChunkCount || 1),
        serverBucketName,
      });
      replicationCodeText = codeObj.content;
    }

    if (uploadDoc.supplementStoragePath) {
      const safeSuppPath = validatePrivateObjectPath(userId, uploadDoc.supplementStoragePath);
      const suppObj = await readVerifiedPrivateObject({
        store,
        objectStore,
        userId,
        uploadId,
        sessionId: `${uploadSessionId}_supp`,
        safePath: safeSuppPath,
        expectedGeneration: Number(uploadDoc.supplementObjectGeneration || sessionDoc.supplementObjectGeneration || 1),
        expectedEtag: String(uploadDoc.supplementObjectEtag || sessionDoc.supplementObjectEtag || ""),
        expectedByteSize: Number(uploadDoc.supplementByteSize || sessionDoc.supplementByteSize || 0),
        expectedChunkCount: Number(sessionDoc.supplementChunkCount || 1),
        serverBucketName,
      });
      supplementText = suppObj.content;
    } else if (typeof uploadDoc.supplementText === "string" && uploadDoc.supplementText.trim()) {
      supplementText = uploadDoc.supplementText;
    }
  } else if (storageMode === "INLINE_BOUNDED") {
    if (uploadDoc.artifactStoragePath || uploadDoc.codeStoragePath || uploadDoc.supplementStoragePath) {
      throw makeCodedError("CONTENT_UNAVAILABLE", "INLINE_BOUNDED mode cannot reference object storage paths");
    }
    manuscriptText = typeof uploadDoc.manuscriptText === "string" ? uploadDoc.manuscriptText : "";
    supplementText = typeof uploadDoc.supplementText === "string" ? uploadDoc.supplementText : "";
    replicationCodeText = typeof uploadDoc.replicationCodeText === "string" ? uploadDoc.replicationCodeText : "";
    const inlineManuscriptBytes = Buffer.byteLength(manuscriptText, "utf8");
    const inlineSuppBytes = Buffer.byteLength(supplementText, "utf8");
    const inlineCodeBytes = Buffer.byteLength(replicationCodeText, "utf8");
    if (
      inlineManuscriptBytes > MAX_INLINE_MANUSCRIPT_BYTES ||
      inlineSuppBytes > MAX_INLINE_MANUSCRIPT_BYTES ||
      inlineCodeBytes > MAX_INLINE_CODE_BYTES
    ) {
      throw makeCodedError(
        "PAYLOAD_TOO_LARGE",
        `Inline upload exceeds Firestore inline cap (${inlineManuscriptBytes} > ${MAX_INLINE_MANUSCRIPT_BYTES}); use PRIVATE_OBJECT_STORE`
      );
    }
  } else {
    throw makeCodedError("CONTENT_UNAVAILABLE", `Unsupported upload storageMode '${storageMode}'`);
  }

  const manuscriptBytes = Buffer.byteLength(manuscriptText, "utf8");
  const suppBytes = Buffer.byteLength(supplementText, "utf8");
  const codeBytes = Buffer.byteLength(replicationCodeText, "utf8");
  if (manuscriptText.trim().length < 20) {
    throw makeCodedError("CONTENT_UNAVAILABLE", "Manuscript text is empty or below minimum length");
  }
  if (
    manuscriptBytes > MAX_OBJECT_MANUSCRIPT_BYTES ||
    suppBytes > MAX_OBJECT_SUPPLEMENT_BYTES ||
    codeBytes > MAX_OBJECT_CODE_BYTES
  ) {
    throw makeCodedError("PAYLOAD_TOO_LARGE", "Manuscript, supplement, or replication code exceeds maximum size limit");
  }

  const recomputedManuscriptSha256 = sha256Hex(manuscriptText);
  const jobManuscriptSha = String(job.manuscriptSha256 || "").trim().toLowerCase();
  const uploadDeclaredSha = String(uploadDoc.declaredManuscriptSha256 || "").trim().toLowerCase();
  if (recomputedManuscriptSha256 !== jobManuscriptSha || recomputedManuscriptSha256 !== uploadDeclaredSha) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Manuscript SHA-256 mismatch on server recomputation");
  }

  const recomputedSupplementSha256 = supplementText ? sha256Hex(supplementText) : "";
  const jobSuppSha = String(job.supplementSha256 || "").trim().toLowerCase();
  const uploadSuppSha = String(uploadDoc.declaredSupplementSha256 || "").trim().toLowerCase();
  if (jobSuppSha && recomputedSupplementSha256 !== jobSuppSha) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Supplement SHA-256 disagrees with job commitment");
  }
  if (uploadSuppSha && recomputedSupplementSha256 !== uploadSuppSha) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Supplement SHA-256 disagrees with upload commitment");
  }

  const recomputedReplicationCodeSha256 = replicationCodeText ? sha256Hex(replicationCodeText) : "";
  const jobCodeSha = String(job.replicationCodeSha256 || "").trim().toLowerCase();
  const uploadCodeSha = String(uploadDoc.declaredReplicationCodeSha256 || "").trim().toLowerCase();
  if (jobCodeSha && recomputedReplicationCodeSha256 !== jobCodeSha) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Replication code SHA-256 disagrees with job commitment");
  }
  if (uploadCodeSha && recomputedReplicationCodeSha256 !== uploadCodeSha) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "Replication code SHA-256 disagrees with upload commitment");
  }

  const pdfVisionManifestJson =
    typeof uploadDoc.pdfVisionManifestJson === "string" ? uploadDoc.pdfVisionManifestJson : "";
  const pdfVisionState = inspectPdfVisionManifest(pdfVisionManifestJson);
  const recomputedPdfVisionDigestSha256 = pdfVisionState.digest;
  const jobVisionSha = String(job.pdfVisionDigestSha256 || "").trim().toLowerCase();
  const uploadVisionSha = String(uploadDoc.declaredPdfVisionDigestSha256 || "").trim().toLowerCase();
  if (jobVisionSha && recomputedPdfVisionDigestSha256 !== jobVisionSha) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "PDF vision digest disagrees with job commitment");
  }
  if (uploadVisionSha && recomputedPdfVisionDigestSha256 !== uploadVisionSha) {
    throw makeCodedError("CONTENT_DIGEST_MISMATCH", "PDF vision digest disagrees with upload commitment");
  }

  return {
    uploadId,
    uploadPath,
    storageMode,
    uploadDoc,
    manuscriptText,
    supplementText,
    replicationCodeText,
    pdfVisionManifestJson,
    pdfVisionState,
    recomputedManuscriptSha256,
    recomputedSupplementSha256,
    recomputedReplicationCodeSha256,
    recomputedPdfVisionDigestSha256,
    verifiedManuscriptObjectGeneration,
    verifiedManuscriptObjectEtag,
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
 * - Produces ONLY automated evidence states (SOURCE_LOCATED, ARITHMETIC_RECONSTRUCTED,
 *   RULE_SCREENED, UNVERIFIED) and NEVER mints EXPERT_VERIFIED findings or VERIFIED validationStatus.
 * - Does NOT emit calibrated 1..10 academic rubric scores or a composite `credibilityScore`
 *   (all numeric scores are set to `0` with `scoringStatus = "SCREENING_SIGNALS_ONLY"` and
 *   qualitative `screeningSignals`).
 * - Labels quantitative checks as `ARITHMETIC_CONSISTENCY_SCREEN` with explicit `assumptions`,
 *   `roundingTolerance`, `modelContext`, `multiplicityContext`, `INDETERMINATE` boundary states,
 *   and `humanReviewRequired` flags.
 */
async function runServerRefereeAdjudication({
  job,
  uploadDoc,
  manuscriptText,
  supplementText = "",
  replicationCodeText,
  pdfVisionState = null,
  recomputedManuscriptSha256,
  recomputedSupplementSha256 = "",
  recomputedReplicationCodeSha256,
  recomputedPdfVisionDigestSha256,
  executionContext = null,
}) {
  if (executionContext && typeof executionContext.assertLeaseHealthy === "function") {
    executionContext.assertLeaseHealthy();
  }
  const resolvedPdfVisionState =
    pdfVisionState ||
    inspectPdfVisionManifest(
      typeof uploadDoc?.pdfVisionManifestJson === "string" ? uploadDoc.pdfVisionManifestJson : ""
    );
  pdfVisionState = resolvedPdfVisionState;

  const { title, authors, publicationYear, metadataExtraction } = extractMetadataWithConfidence(
    manuscriptText,
    uploadDoc
  );
  const sections = detectSections(manuscriptText);
  const refSection = [...sections].reverse().find((s) => s.sectionName === "REFERENCES");
  const refOffset = refSection ? refSection.startOffset : manuscriptText.length;
  const bodyText = manuscriptText.slice(0, refOffset);
  const supplementTrimmed = String(supplementText || "").trim();
  const supplementAttached = supplementTrimmed.length > 0;
  const combinedProtocolText = supplementAttached ? `${bodyText}\n${supplementTrimmed}` : bodyText;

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
  const supplementStatus = supplementAttached || supplementInline
    ? "PRESENT"
    : supplementReferenced
      ? "ABSENT"
      : "UNKNOWN";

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
  const hasMultiplicityAdjustment =
    /\b(?:bonferroni|holm|benjamini|hochberg|fdr|false\s+discovery\s+rate|multiple\s+testing|family[\s-]?wise|dunnett|tukey)\b/i.test(
      bodyText
    );
  const findings = [];
  let findingCounter = 1;
  let claimsDiscovered = 0;
  let claimsReconstructed = 0;
  let majorStatisticalDiscrepancies = 0;
  let consistentArithmeticChecks = 0;
  let indeterminateStatisticalChecks = 0;

  const ROUNDING_NULL_TOLERANCE = 0.02;
  const P_BOUNDARY_LO = 0.045;
  const P_BOUNDARY_HI = 0.065;
  const defaultRoundingTolerance = {
    nullBoundaryDelta: ROUNDING_NULL_TOLERANCE,
    pValueBoundaryWindow: [P_BOUNDARY_LO, P_BOUNDARY_HI],
    relative2x2Tolerance: 0.15,
  };

  // 1. Narrow Arithmetic Consistency Screen: Ratio Effect-Size, CI & P-Value
  const ratioCiRegex =
    /\b(HR|OR|RR|IRR|hazard\s+ratio|odds\s+ratio|risk\s+ratio|relative\s+risk)\s*(?:=|:|of)?\s*(\d+(?:\.\d+)?)(?:(?:\s*\(\s*)|(?:\s*[,;]\s*))(?:(\d{2})\s*%\s*CI\s*[:=]?\s*)?(\d+(?:\.\d+)?)\s*(?:to|–|—|-|,)\s*(\d+(?:\.\d+)?)(?:\s*[,;]\s*p\s*([<=>≤≥])\s*(0?\.\d+))?\s*\)?/gi;

  for (const m of bodyText.matchAll(ratioCiRegex)) {
    claimsDiscovered++;
    claimsReconstructed++;
    const measure = m[1].toUpperCase();
    const est = Number(m[2]);
    const ciLevel = Number(m[3] || 95);
    const lo = Number(m[4]);
    const hi = Number(m[5]);
    const pOp = m[6] || "";
    const pVal = m[7] ? Number(m[7]) : null;
    const [sStart, sEnd] = findSentenceRangeAround(bodyText, m.index, m[0].length);
    const sentence = bodyText.slice(sStart, sEnd);
    const anchor = buildAnchor(manuscriptText, recomputedManuscriptSha256, sections, sStart, sEnd);

    const isOneSided = /\b(?:one[\s-]?sided|one[\s-]?tailed)\b/i.test(sentence);
    const isNonInferiority = /\b(?:non[\s-]?inferior\w*|equivalence\s+margin)\b/i.test(sentence);
    const isAdjustedModel = /\b(?:adjusted|multivariable|multivariate|cox|propensity|stratified)\b/i.test(sentence);

    const modelContext = {
      ciConfidenceLevelPct: ciLevel,
      isAdjustedOrStratified: isAdjustedModel,
      isOneSided,
      isNonInferiority,
      nullReferenceValue: 1.0,
    };
    const multiplicityContext = {
      multiplicityAdjustmentDetectedInManuscript: hasMultiplicityAdjustment,
      note: hasMultiplicityAdjustment
        ? "Multiplicity correction terminology detected in manuscript; p-value threshold may reflect adjusted alpha."
        : "No explicit multiplicity correction detected in prose; nominal alpha=0.05 assumed for screening.",
    };
    const assumptions = [
      `Two-sided ${ciLevel}% confidence interval tested against multiplicative null = 1.0`,
      "Published point estimate and CI bounds rounded to reported decimal places",
      "Nominal alpha = 0.05 unless one-sided, non-inferiority, or multiplicity-adjusted context applies",
    ];

    const boundsImpossible = lo > hi || est < lo - 0.01 || est > hi + 0.01;
    const ciCrossesNull = lo <= 1.0 && hi >= 1.0;
    const pSignificant = pVal !== null && ((pOp === "<" && pVal <= 0.05) || (pOp !== ">" && pVal < 0.05));
    const pNonSignificant = pVal !== null && ((pOp === ">" && pVal >= 0.05) || (pOp !== "<" && pVal > 0.06));
    const ciPContradiction = (ciCrossesNull && pSignificant) || (!ciCrossesNull && pNonSignificant);

    const nearNullBoundary =
      Math.abs(lo - 1.0) <= ROUNDING_NULL_TOLERANCE || Math.abs(hi - 1.0) <= ROUNDING_NULL_TOLERANCE;
    const nearPThreshold = pVal !== null && pVal >= P_BOUNDARY_LO && pVal <= P_BOUNDARY_HI;
    const isBoundaryCase =
      (nearNullBoundary && (pVal === null || pVal <= P_BOUNDARY_HI)) ||
      (nearPThreshold && (ciCrossesNull || nearNullBoundary));
    const hasContextualAmbiguity =
      nearNullBoundary || nearPThreshold || isOneSided || isNonInferiority || hasMultiplicityAdjustment || ciLevel !== 95;

    if (boundsImpossible) {
      majorStatisticalDiscrepancies++;
      findings.push({
        id: `SRV-STAT-${String(findingCounter++).padStart(2, "0")}`,
        title: `Impossible Confidence Interval Bounds for ${measure} ${est}`,
        allegation: `Narrow arithmetic consistency screen: reported ${measure} = ${est} lies outside or reverses its reported confidence interval [${lo}, ${hi}], indicating an arithmetic or transcription discrepancy requiring human statistical review.`,
        severity: "CRITICAL",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
        outcome: "INCONSISTENT",
        humanReviewRequired: true,
        assumptions,
        roundingTolerance: defaultRoundingTolerance,
        modelContext,
        multiplicityContext,
        supportingEvidence: [anchor],
      });
    } else if (isBoundaryCase || (ciPContradiction && hasContextualAmbiguity)) {
      indeterminateStatisticalChecks++;
      findings.push({
        id: `SRV-STAT-${String(findingCounter++).padStart(2, "0")}`,
        title: `Indeterminate CI/P-Value Boundary or Model Context (${measure} ${est})`,
        allegation: `Narrow arithmetic consistency screen yielded INDETERMINATE for ${measure} = ${est} (CI ${lo} to ${hi}, p ${pOp} ${pVal}): apparent null/p-value tension lies within published rounding tolerance (±${ROUNDING_NULL_TOLERANCE}) or reflects one-sided, non-inferiority, or multiplicity-adjusted context. Human statistical review required.`,
        severity: "MINOR",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
        outcome: "INDETERMINATE",
        humanReviewRequired: true,
        assumptions,
        roundingTolerance: defaultRoundingTolerance,
        modelContext,
        multiplicityContext,
        supportingEvidence: [anchor],
      });
    } else if (ciPContradiction) {
      majorStatisticalDiscrepancies++;
      findings.push({
        id: `SRV-STAT-${String(findingCounter++).padStart(2, "0")}`,
        title: `Confidence Interval and P-Value Contradiction (${measure} ${est})`,
        allegation: `Narrow arithmetic consistency screen: reported ${measure} = ${est} (CI ${lo} to ${hi}) conflicts with reported p ${pOp} ${pVal} relative to null = 1.0 outside rounding tolerance. Human statistical adjudication required.`,
        severity: "MAJOR",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
        outcome: "INCONSISTENT",
        humanReviewRequired: true,
        assumptions,
        roundingTolerance: defaultRoundingTolerance,
        modelContext,
        multiplicityContext,
        supportingEvidence: [anchor],
      });
    } else {
      consistentArithmeticChecks++;
      findings.push({
        id: `SRV-ARITH-${String(findingCounter++).padStart(2, "0")}`,
        title: `Arithmetic Interval Ordering Consistent (${measure} ${est})`,
        allegation: `Narrow arithmetic consistency screen confirmed interval ordering (${lo} <= ${est} <= ${hi})${pVal !== null ? ` and null-consistency with p ${pOp} ${pVal}` : ""} in the verbatim source passage (human statistical adjudication still required).`,
        severity: "MINOR",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
        outcome: "CONSISTENT",
        humanReviewRequired: false,
        assumptions,
        roundingTolerance: defaultRoundingTolerance,
        modelContext,
        multiplicityContext,
        supportingEvidence: [anchor],
      });
    }
  }

  // 2. Narrow Arithmetic Consistency Screen: Impossible Percentage Check (>100%)
  const pctRegex = /\b(\d+(?:\.\d+)?)\s*%(?!\s*(?:ci\b|cri\b|confidence\b|credible\b))/gi;
  for (const m of bodyText.matchAll(pctRegex)) {
    const val = Number(m[1]);
    if (
      val > 100.0 &&
      !/\b(?:increase|relative|change|growth|fold|higher|surge|reduction|ratio)\b/i.test(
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
        allegation: `Narrow arithmetic consistency screen: reported bounded proportion ${val}% exceeds 100% without relative-change framing. Human review required.`,
        severity: "CRITICAL",
        category: "STATISTICAL_RECONSTRUCTION",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
        outcome: "INCONSISTENT",
        humanReviewRequired: true,
        assumptions: ["Percentage expression represents a bounded [0%, 100%] proportion rather than a relative change"],
        roundingTolerance: defaultRoundingTolerance,
        modelContext: { isAdjustedOrStratified: false, isOneSided: false, isNonInferiority: false },
        multiplicityContext: { multiplicityAdjustmentDetectedInManuscript: hasMultiplicityAdjustment },
        supportingEvidence: [anchor],
      });
    }
  }

  // 3. Narrow Arithmetic Consistency Screen: 2x2 Event Rate Reconstruction (`a/n1 vs c/n2`)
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
      const isAdjustedModel = /\b(?:adjusted|aOR|aRR|multivariable|multivariate|stratified|mantel[\s-]?haenszel|propensity)\b/i.test(
        sentence
      );
      const repOr = sentence.match(/\b(?:a?OR)\s*(?:=|:|of)?\s*(\d+(?:\.\d+)?)/i);
      const repRr = sentence.match(/\b(?:a?RR)\s*(?:=|:|of)?\s*(\d+(?:\.\d+)?)/i);
      const twoByTwoAssumptions = [
        "Unadjusted 2x2 contingency table reconstruction from raw event/denominator counts",
        "15% relative and 0.05 absolute rounding tolerance applied to published effect size",
      ];
      const modelContext = {
        isAdjustedOrStratified: isAdjustedModel,
        isOneSided: false,
        isNonInferiority: false,
      };
      const multiplicityContext = {
        multiplicityAdjustmentDetectedInManuscript: hasMultiplicityAdjustment,
      };

      if (repOr) {
        const reported = Number(repOr[1]);
        const absErr = Math.abs(reported - calcOr);
        const relErr = absErr / Math.max(calcOr, 0.001);
        if (relErr > 0.15 && absErr > 0.05) {
          if (isAdjustedModel) {
            indeterminateStatisticalChecks++;
            findings.push({
              id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
              title: `Indeterminate 2x2 Crude vs. Adjusted Odds Ratio Comparison (Reported ${reported} vs Crude ${calcOr.toFixed(2)})`,
              allegation: `Narrow arithmetic consistency screen yielded INDETERMINATE: raw counts ${a}/${n1} vs ${c}/${n2} yield crude OR ${calcOr.toFixed(2)}, whereas the passage reports an adjusted/stratified OR (${reported}). Crude 2x2 arithmetic cannot refute a covariate-adjusted estimate without full model data; human review required.`,
              severity: "MINOR",
              category: "STATISTICAL_RECONSTRUCTION",
              status: "PARTIALLY_SUPPORTED",
              evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
              screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
              outcome: "INDETERMINATE",
              humanReviewRequired: true,
              assumptions: twoByTwoAssumptions,
              roundingTolerance: defaultRoundingTolerance,
              modelContext,
              multiplicityContext,
              supportingEvidence: [anchor],
            });
          } else {
            majorStatisticalDiscrepancies++;
            findings.push({
              id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
              title: `2x2 Odds Ratio Reconstruction Mismatch (Reported ${reported} vs Recomputed ${calcOr.toFixed(2)})`,
              allegation: `Narrow arithmetic consistency screen: from verbatim counts ${a}/${n1} vs ${c}/${n2}, the unadjusted crude OR is ${calcOr.toFixed(2)}, which diverges from reported OR ${reported} by ${(relErr * 100).toFixed(1)}%. Human statistical review required.`,
              severity: "MAJOR",
              category: "STATISTICAL_RECONSTRUCTION",
              status: "PARTIALLY_SUPPORTED",
              evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
              screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
              outcome: "INCONSISTENT",
              humanReviewRequired: true,
              assumptions: twoByTwoAssumptions,
              roundingTolerance: defaultRoundingTolerance,
              modelContext,
              multiplicityContext,
              supportingEvidence: [anchor],
            });
          }
        } else {
          consistentArithmeticChecks++;
          findings.push({
            id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
            title: `2x2 Odds Ratio Arithmetically Reconstructed (${reported} vs ${calcOr.toFixed(2)})`,
            allegation: `Narrow arithmetic consistency screen: reconstructed crude OR ${calcOr.toFixed(2)} from ${a}/${n1} vs ${c}/${n2} agrees with reported OR ${reported} within rounding tolerance.`,
            severity: "MINOR",
            category: "STATISTICAL_RECONSTRUCTION",
            status: "PARTIALLY_SUPPORTED",
            evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
            screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
            outcome: "CONSISTENT",
            humanReviewRequired: false,
            assumptions: twoByTwoAssumptions,
            roundingTolerance: defaultRoundingTolerance,
            modelContext,
            multiplicityContext,
            supportingEvidence: [anchor],
          });
        }
      } else if (repRr) {
        const reported = Number(repRr[1]);
        const absErr = Math.abs(reported - calcRr);
        const relErr = absErr / Math.max(calcRr, 0.001);
        if (relErr > 0.15 && absErr > 0.05) {
          if (isAdjustedModel) {
            indeterminateStatisticalChecks++;
            findings.push({
              id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
              title: `Indeterminate 2x2 Crude vs. Adjusted Risk Ratio Comparison (Reported ${reported} vs Crude ${calcRr.toFixed(2)})`,
              allegation: `Narrow arithmetic consistency screen yielded INDETERMINATE: raw counts ${a}/${n1} vs ${c}/${n2} yield crude RR ${calcRr.toFixed(2)}, whereas the passage reports an adjusted/stratified RR (${reported}). Human statistical review required.`,
              severity: "MINOR",
              category: "STATISTICAL_RECONSTRUCTION",
              status: "PARTIALLY_SUPPORTED",
              evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
              screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
              outcome: "INDETERMINATE",
              humanReviewRequired: true,
              assumptions: twoByTwoAssumptions,
              roundingTolerance: defaultRoundingTolerance,
              modelContext,
              multiplicityContext,
              supportingEvidence: [anchor],
            });
          } else {
            majorStatisticalDiscrepancies++;
            findings.push({
              id: `SRV-2X2-${String(findingCounter++).padStart(2, "0")}`,
              title: `2x2 Risk Ratio Reconstruction Mismatch (Reported ${reported} vs Recomputed ${calcRr.toFixed(2)})`,
              allegation: `Narrow arithmetic consistency screen: from verbatim counts ${a}/${n1} vs ${c}/${n2}, the unadjusted crude RR is ${calcRr.toFixed(2)}, diverging from reported RR ${reported} by ${(relErr * 100).toFixed(1)}%. Human statistical review required.`,
              severity: "MAJOR",
              category: "STATISTICAL_RECONSTRUCTION",
              status: "PARTIALLY_SUPPORTED",
              evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
              screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
              outcome: "INCONSISTENT",
              humanReviewRequired: true,
              assumptions: twoByTwoAssumptions,
              roundingTolerance: defaultRoundingTolerance,
              modelContext,
              multiplicityContext,
              supportingEvidence: [anchor],
            });
          }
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
        allegation: `Narrow arithmetic consistency screen: enrolled count (${enrolled}) minus attrition/exclusions (${lost}) equals ${enrolled - lost}, which does not reconcile with analyzed N = ${analyzed}. Human review required.`,
        severity: "MAJOR",
        category: "SAMPLE_FLOW",
        status: "PARTIALLY_SUPPORTED",
        evidenceState: EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
        screenType: "ARITHMETIC_CONSISTENCY_SCREEN",
        outcome: "INCONSISTENT",
        humanReviewRequired: true,
        assumptions: ["Single-stage additive attrition between enrolled and primary analyzed cohort"],
        roundingTolerance: defaultRoundingTolerance,
        modelContext: { isAdjustedOrStratified: false, isOneSided: false, isNonInferiority: false },
        multiplicityContext: { multiplicityAdjustmentDetectedInManuscript: hasMultiplicityAdjustment },
        supportingEvidence: [anchor],
      });
    } else {
      consistentArithmeticChecks++;
    }
  }

  // 5. Explicit Code Artifact Binding vs. Code Auditing Separation (ZERO credit for unexecuted code)
  const codeTrimmed = String(replicationCodeText || "").trim();
  const codeReproducibilityState = codeTrimmed.length > 0
    ? ALLOWED_CODE_REPRO_STATES.CODE_BOUND_NOT_EXECUTED
    : ALLOWED_CODE_REPRO_STATES.CODE_NOT_SUPPLIED;
  const codeAuditState = {
    codeReproducibilityState,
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

  // Extract continuous effect estimates (MD/SMD/Hedges' g) when explicitly anchored with 95% CI
  const extractedContinuousEffects = [];
  const contEffectRe =
    /\b(?:mean\s+difference|md|smd|hedges['’]?\s*g|cohen['’]?\s*d)\b[^.\n]{0,45}?(?:=|is|of|was|:)?\s*(-?\d+(?:\.\d+)?)\s*(?:\(|,\s*)95%\s*CI\s*[:\[]?\s*(-?\d+(?:\.\d+)?)\s*(?:to|,|[-–])\s*(-?\d+(?:\.\d+)?)/gi;
  for (const m of bodyText.matchAll(contEffectRe)) {
    const estimate = Number(m[1]);
    const lo = Number(m[2]);
    const hi = Number(m[3]);
    if (Number.isFinite(estimate) && Number.isFinite(lo) && Number.isFinite(hi)) {
      extractedContinuousEffects.push({
        label: m[0].slice(0, 60),
        estimate,
        lo: Math.min(lo, hi),
        hi: Math.max(lo, hi),
        isRatioScale: false,
      });
    }
  }

  // Statistical Method & Claim Coverage Inventory (Ontology V2: distinct method tracking, no collapsed arithmetic bucket)
  const supportedCheckedCount =
    consistentArithmeticChecks + majorStatisticalDiscrepancies + indeterminateStatisticalChecks;
  const ratioChecksCount = [...bodyText.matchAll(ratioCiRegex)].length;
  const twoByTwoChecksCount = [...bodyText.matchAll(twoByTwoRegex)].length;
  const sampleFlowChecksCount = flowMatch ? 1 : 0;
  const percentageChecksCount = findings.filter((f) => String(f.id || "").startsWith("SRV-PCT-")).length;
  const continuousEffectChecksCount = extractedContinuousEffects.length;

  const supportedMethodCatalog = [
    {
      methodId: "METH_RATIO_CI_GEOMETRY",
      method: "Ratio Effect-Size & Confidence Interval Null Geometry",
      checksCount: ratioChecksCount,
    },
    {
      methodId: "METH_2X2_CONTINGENCY_OR_RR",
      method: "2x2 Contingency Table Odds/Risk Ratio Reconstruction",
      checksCount: twoByTwoChecksCount,
    },
    {
      methodId: "METH_SAMPLE_FLOW_ACCOUNTING",
      method: "Participant Flow & Attrition Accounting",
      checksCount: sampleFlowChecksCount,
    },
    {
      methodId: "METH_BOUNDED_PROPORTION_CHECK",
      method: "Bounded Proportion & Percentage Arithmetic",
      checksCount: percentageChecksCount,
    },
    {
      methodId: "METH_CONTINUOUS_MD_SMD_CI",
      method: "Continuous Mean Difference / Hedges' g Interval Extraction",
      checksCount: continuousEffectChecksCount,
    },
  ];

  const unsupportedSpecs = [
    { methodId: "METH_COX_PH", method: "Cox Proportional Hazards", pattern: /\b(?:cox\s+proportional|coxph|cox\s+regression|kaplan[\s-]?meier)\b/gi },
    { methodId: "METH_MMRM_LME", method: "MMRM / Mixed-Effects Model", pattern: /\b(?:mmrm|mixed[\s-]?effects?|linear\s+mixed\s+model|lmer|hierarchical\s+linear)\b/gi },
    { methodId: "METH_GEE", method: "Generalized Estimating Equations (GEE)", pattern: /\b(?:generalized\s+estimating\s+equations?|\bgee\b)\b/gi },
    { methodId: "METH_BAYESIAN_MCMC", method: "Bayesian / MCMC Modeling", pattern: /\b(?:bayesian|mcmc|stan|brms|credible\s+interval|posterior\s+probability)\b/gi },
    { methodId: "METH_NMA", method: "Network Meta-Analysis", pattern: /\b(?:network\s+meta[\s-]?analysis|sucra)\b/gi },
    { methodId: "METH_SEM_CFA", method: "Structural Equation / CFA Modeling", pattern: /\b(?:structural\s+equation|\bsem\b|confirmatory\s+factor\s+analysis|\bcfa\b)\b/gi },
    { methodId: "METH_IRT", method: "Item Response Theory (IRT)", pattern: /\b(?:item\s+response\s+theory|\birt\b|rasch\s+model)\b/gi },
    { methodId: "METH_GLM", method: "Generalized Linear Model (GLM / Logistic / Poisson / Negative Binomial)", pattern: /\b(?:generalized\s+linear\s+models?|\bglm\b|logistic\s+regression|poisson\s+regression|negative\s+binomial\s+regression|log[\s-]?binomial)\b/gi },
    { methodId: "METH_FRAILTY_SURVIVAL", method: "Frailty Survival Model", pattern: /\b(?:frailty\s+model|shared\s+frailty|gamma\s+frailty)\b/gi },
    { methodId: "METH_COMPETING_RISKS", method: "Competing-Risk Estimator (Fine-Gray / Cause-Specific Hazard)", pattern: /\b(?:fine[\s-]?gray|competing[\s-]?risks?|subdistribution\s+hazard|cumulative\s+incidence\s+function)\b/gi },
    { methodId: "METH_MSM_IPTW", method: "Marginal Structural Model / IPTW", pattern: /\b(?:marginal\s+structural\s+models?|\bmsm\b|inverse\s+probability\s+of\s+treatment\s+weight\w*|\biptw\b)\b/gi },
    { methodId: "METH_CAUSAL_MEDIATION", method: "Causal Mediation Analysis", pattern: /\b(?:causal\s+mediation|natural\s+indirect\s+effect|natural\s+direct\s+effect|baron[\s-]?kenny|sobel\s+test)\b/gi },
    { methodId: "METH_INSTRUMENTAL_VARIABLE", method: "Instrumental Variables / Two-Stage Least Squares (2SLS)", pattern: /\b(?:instrumental\s+variables?|\b2sls\b|two[\s-]?stage\s+least\s+squares|mendelian\s+randomi[sz]ation)\b/gi },
    { methodId: "METH_CLUSTER_TRIAL", method: "Cluster-Randomized Trial Mixed / Design-Effect Estimator", pattern: /\b(?:cluster[\s-]?randomi[sz]ed|intracluster\s+correlation|\bicc\b|design\s+effect)\b/gi },
    { methodId: "METH_ITS_ARIMA", method: "Interrupted Time Series / Segmented ARIMA", pattern: /\b(?:interrupted\s+time\s+series|\barima\b|segmented\s+regression|autoregressive)\b/gi },
    { methodId: "METH_ORDINAL_PROPORTIONAL_ODDS", method: "Ordinal Proportional Odds / Cumulative Link Model", pattern: /\b(?:proportional\s+odds|ordinal\s+logistic|cumulative\s+link\s+model|brant\s+test)\b/gi },
    { methodId: "METH_PSYCHOMETRICS_OMEGA", method: "Item-Level Psychometrics (McDonald's Omega / Bifactor / Measurement Invariance)", pattern: /\b(?:mcdonald['’]?s\s+omega|cronbach['’]?s\s+alpha|measurement\s+invariance|bifactor\s+model|polychoric)\b/gi },
    { methodId: "METH_SMALL_SAMPLE_CORRECTION", method: "Small-Sample Exact / Firth / Kenward-Roger Correction", pattern: /\b(?:kenward[\s-]?roger|satterthwaite|firth['’]?s?\s+penali[sz]ed|exact\s+logistic|clopper[\s-]?pearson)\b/gi },
    { methodId: "METH_META_REGRESSION", method: "Random-Effects Meta-Analysis / Meta-Regression", pattern: /\b(?:dersimonian[\s-]?laird|restricted\s+maximum\s+likelihood|\breml\b|meta[\s-]?regression|hartung[\s-]?knapp|paule[\s-]?mandel)\b/gi },
  ];

  function computeWilsonLowerBound95(successes, total) {
    if (!Number.isFinite(total) || total <= 0 || successes <= 0) return 0.0;
    const n = Number(total);
    const p = Math.min(1.0, Math.max(0.0, Number(successes) / n));
    const z = 1.959963984540054;
    const z2 = z * z;
    const denom = 1.0 + z2 / n;
    const center = p + z2 / (2.0 * n);
    const margin = z * Math.sqrt((p * (1.0 - p)) / n + z2 / (4.0 * n * n));
    return Number(Math.max(0.0, (center - margin) / denom).toFixed(3));
  }

  const perMethodStatus = [];
  let reconstructedMethodsCount = 0;
  const executionVerifiedMethodsCount = 0; // Reserved exclusively for code-sandbox reproduction or human-confirmed audit
  for (const item of supportedMethodCatalog) {
    if (item.checksCount > 0) {
      reconstructedMethodsCount++;
      perMethodStatus.push({
        methodId: item.methodId,
        method: item.method,
        status: "ASSESSED",
        methodUseState: "METHOD_RESULT_RECONSTRUCTED",
        statVerificationState: STATS_VERIFICATION_STATES.RESULT_RECONSTRUCTED,
        textLocated: true,
        numericReconstructionPassed: true,
        modelSpecificationVerified: false,
        executionReproduced: false,
        checksCount: item.checksCount,
      });
    }
  }

  let unsupportedNotAssessedCount = 0;
  let mentionOnlyMethodsCount = 0;
  let plannedOnlyMethodsCount = 0;
  let resultLinkedMethodsCount = 0;
  let unknownNotAssessedCount = 0;
  const matchedMethodSpans = [];
  const hasSubstantiveResultsSection = Boolean(resultsPresent);

  for (const spec of unsupportedSpecs) {
    const matches = [...bodyText.matchAll(spec.pattern)];
    if (matches.length === 0) continue;
    for (const m of matches) {
      matchedMethodSpans.push([m.index, m.index + m[0].length]);
    }
    const sectionNames = [...new Set(matches.map((m) => resolveSectionForOffset(sections, m.index)))];
    const inMethods = sectionNames.includes("METHODS");
    const inResults = sectionNames.includes("RESULTS");
    const inUnclassifiedOnly = sectionNames.every((sec) => sec === "UNCLASSIFIED_BODY" || sec === "BODY");
    const inSummaryOrBackgroundOnly = sectionNames.every((sec) =>
      ["ABSTRACT", "INTRODUCTION", "BACKGROUND", "DISCUSSION", "LIMITATIONS", "CONCLUSIONS"].includes(sec)
    );

    if (inSummaryOrBackgroundOnly) {
      mentionOnlyMethodsCount++;
      perMethodStatus.push({
        methodId: spec.methodId,
        method: spec.method,
        status: "MENTION_ONLY",
        methodUseState: "METHOD_MENTION_ONLY",
        statVerificationState: STATS_VERIFICATION_STATES.CLAIM_LOCATED,
        textLocated: true,
        numericReconstructionPassed: false,
        modelSpecificationVerified: false,
        executionReproduced: false,
        sectionsDetected: sectionNames,
        reason:
          "Mentioned only in Abstract/Background/Discussion summary prose; Abstract is summary-only and never proves method execution without a Methods/Statistical Analysis specification.",
      });
    } else if (inUnclassifiedOnly) {
      unknownNotAssessedCount++;
      perMethodStatus.push({
        methodId: spec.methodId,
        method: spec.method,
        status: "UNKNOWN_NOT_ASSESSED",
        methodUseState: "METHOD_UNKNOWN",
        statVerificationState: STATS_VERIFICATION_STATES.CLAIM_LOCATED,
        textLocated: true,
        numericReconstructionPassed: false,
        modelSpecificationVerified: false,
        executionReproduced: false,
        sectionsDetected: sectionNames,
        reason:
          "Detected in unclassified body text without an explicit Methods/Results section boundary; treated as METHOD_UNKNOWN until section structure is confirmed.",
      });
    } else if (inMethods) {
      unsupportedNotAssessedCount++;
      const methodUseState =
        inResults || hasSubstantiveResultsSection ? "METHOD_RESULT_LINKED" : "METHOD_PLANNED";
      if (methodUseState === "METHOD_RESULT_LINKED") {
        resultLinkedMethodsCount++;
      } else {
        plannedOnlyMethodsCount++;
      }
      perMethodStatus.push({
        methodId: spec.methodId,
        method: spec.method,
        status: "NOT_ASSESSED",
        methodUseState,
        statVerificationState: STATS_VERIFICATION_STATES.CLAIM_LOCATED,
        textLocated: true,
        numericReconstructionPassed: false,
        modelSpecificationVerified: false,
        executionReproduced: false,
        sectionsDetected: sectionNames,
        reason:
          methodUseState === "METHOD_PLANNED"
            ? "Specified in Methods without a linked quantitative Results output; model-dependent verification requires individual-level data or execution sandbox."
            : "Specified in Methods with linked Results context, but model-dependent likelihood/covariance reconstruction requires full individual-level data or execution sandbox.",
      });
    } else if (inResults) {
      // Referenced only in Results without a Methods specification: do not assume executed method without Methods spec
      unknownNotAssessedCount++;
      perMethodStatus.push({
        methodId: spec.methodId,
        method: spec.method,
        status: "UNKNOWN_NOT_ASSESSED",
        methodUseState: "METHOD_UNKNOWN",
        statVerificationState: STATS_VERIFICATION_STATES.CLAIM_LOCATED,
        textLocated: true,
        numericReconstructionPassed: false,
        modelSpecificationVerified: false,
        executionReproduced: false,
        sectionsDetected: sectionNames,
        reason:
          "Referenced in Results without a corresponding Methods/Statistical Analysis specification; treated as METHOD_UNKNOWN pending human methodological verification.",
      });
    } else {
      unknownNotAssessedCount++;
      perMethodStatus.push({
        methodId: spec.methodId,
        method: spec.method,
        status: "UNKNOWN_NOT_ASSESSED",
        methodUseState: "METHOD_UNKNOWN",
        statVerificationState: STATS_VERIFICATION_STATES.CLAIM_LOCATED,
        textLocated: true,
        numericReconstructionPassed: false,
        modelSpecificationVerified: false,
        executionReproduced: false,
        sectionsDetected: sectionNames,
        reason: "Section context could not confirm execution in Methods/Statistical Analysis.",
      });
    }
  }

  // Unknown / Unrecognized Statistical Method Detector in Methods & Results sections
  const genericMethodCandidateRe =
    /\b((?:[a-z][a-z0-9-]{2,22}\s+){1,3}(?:regression|estimator|smoothing|spline|jackknife|permutation\s+test|rank\s+test|exact\s+test))\b/gi;
  const knownMethodStopwords =
    /\b(?:cox|logistic|poisson|negative\s+binomial|linear\s+mixed|segmented|meta|exact\s+logistic|multiple|multivariable|multivariate|univariate|simple|standard|reported|primary|secondary|sensitivity|post[\s-]?hoc)\b/i;
  const seenUnknownMethods = new Set();
  for (const m of bodyText.matchAll(genericMethodCandidateRe)) {
    const phrase = String(m[1] || "").trim();
    const startIdx = m.index;
    const endIdx = startIdx + m[0].length;
    const overlapsKnown = matchedMethodSpans.some(([s, e]) => startIdx < e && endIdx > s);
    if (overlapsKnown || knownMethodStopwords.test(phrase)) continue;
    const sec = resolveSectionForOffset(sections, startIdx);
    if (!["METHODS", "RESULTS", "UNCLASSIFIED_BODY"].includes(sec)) continue;
    const normKey = phrase.toLowerCase().replace(/\s+/g, " ");
    if (seenUnknownMethods.has(normKey)) continue;
    seenUnknownMethods.add(normKey);
    unknownNotAssessedCount++;
    perMethodStatus.push({
      methodId: `METH_UNKNOWN_${unknownNotAssessedCount}`,
      method: `Unrecognized Method: ${phrase}`,
      status: "UNKNOWN_NOT_ASSESSED",
      methodUseState: "METHOD_UNKNOWN",
      statVerificationState: STATS_VERIFICATION_STATES.CLAIM_LOCATED,
      textLocated: true,
      numericReconstructionPassed: false,
      modelSpecificationVerified: false,
      executionReproduced: false,
      sectionsDetected: [sec],
      reason: "Unrecognized statistical estimator or test outside verified ontology; automated reconstruction abstains.",
    });
  }

  // Visual & Supplementary Artifact Extraction Coverage (tables, figures, equations, supplements, appendices)
  const detectedTables = new Set(
    [...bodyText.matchAll(/\btable\s+(?:S?\d+[a-z]?|[IVX]+)\b/gi)].map((m) =>
      m[0].toLowerCase().replace(/\s+/g, " ")
    )
  );
  const detectedFigures = new Set(
    [...bodyText.matchAll(/\b(?:figure|fig\.?)\s+(?:S?\d+[a-z]?|[IVX]+)\b/gi)].map((m) =>
      m[0].toLowerCase().replace(/\s+/g, " ")
    )
  );
  const detectedEquationsMatches = [
    ...bodyText.matchAll(/\b(?:equation|eq\.?)\s*\(?\s*\d+[a-z]?\s*\)?|\$\$[\s\S]{3,120}\$\$|\\begin\{equation\}/gi),
  ];
  const detectedEquationsCount = detectedEquationsMatches.length;
  const detectedSupplements = new Set(
    [
      ...bodyText.matchAll(
        /\b(?:supplementary\s+(?:table|figure|appendix|material|file|methods?|data|results?)\s*(?:S?\d+[a-z]?)?|eTable\s*\d+|eFigure\s*\d+|online\s+supplement)\b/gi
      ),
    ].map((m) => m[0].toLowerCase().replace(/\s+/g, " "))
  );
  const detectedAppendices = new Set(
    [...bodyText.matchAll(/\bappendix\s+(?:[A-Z]|\d+)\b/gi)].map((m) =>
      m[0].toLowerCase().replace(/\s+/g, " ")
    )
  );
  if (sections.some((s) => s.sectionName === "APPENDIX")) {
    detectedAppendices.add("appendix section");
  }

  const visionExtract = pdfVisionState.visualExtractionSummary || {
    anchoredTablesCount: 0,
    anchoredTableCellsCount: 0,
    anchoredFiguresCount: 0,
    anchoredFigureValuesCount: 0,
    anchoredEquationsCount: 0,
    anchoredSupplementsCount: 0,
    anchoredAppendicesCount: 0,
    omittedPagesCount: 0,
    totalDocumentPages: 0,
  };

  const tablesExtractedCount = Math.min(detectedTables.size, visionExtract.anchoredTablesCount);
  const tablesOmittedCount = Math.max(0, detectedTables.size - tablesExtractedCount);
  const figuresExtractedCount = Math.min(detectedFigures.size, visionExtract.anchoredFiguresCount);
  const figuresOmittedCount = Math.max(0, detectedFigures.size - figuresExtractedCount);
  const equationsExtractedCount = Math.min(detectedEquationsCount, visionExtract.anchoredEquationsCount);
  const equationsOmittedCount = Math.max(0, detectedEquationsCount - equationsExtractedCount);
  const supplementsExtractedCount = supplementAttached
    ? Math.max(visionExtract.anchoredSupplementsCount, detectedSupplements.size)
    : Math.min(detectedSupplements.size, visionExtract.anchoredSupplementsCount);
  const supplementsOmittedCount = Math.max(0, detectedSupplements.size - supplementsExtractedCount);
  const appendicesExtractedCount = Math.min(detectedAppendices.size, visionExtract.anchoredAppendicesCount);
  const appendicesOmittedCount = Math.max(0, detectedAppendices.size - appendicesExtractedCount);
  const totalOmittedVisualAndSupplementaryItems =
    tablesOmittedCount +
    figuresOmittedCount +
    equationsOmittedCount +
    supplementsOmittedCount +
    appendicesOmittedCount;

  const visualAndSupplementaryCoverage = {
    tables: {
      detectedCount: detectedTables.size,
      extractedCount: tablesExtractedCount,
      anchoredCellCount: visionExtract.anchoredTableCellsCount,
      omittedCount: tablesOmittedCount,
      anchorsVerified: visionExtract.anchoredTablesCount > 0,
    },
    figures: {
      detectedCount: detectedFigures.size,
      extractedCount: figuresExtractedCount,
      anchoredValueCount: visionExtract.anchoredFigureValuesCount,
      omittedCount: figuresOmittedCount,
      anchorsVerified: visionExtract.anchoredFiguresCount > 0,
    },
    equations: {
      detectedCount: detectedEquationsCount,
      extractedCount: equationsExtractedCount,
      omittedCount: equationsOmittedCount,
    },
    supplements: {
      detectedCount: detectedSupplements.size,
      extractedCount: supplementsExtractedCount,
      omittedCount: supplementsOmittedCount,
      status: supplementStatus,
      attachedFileName: String(uploadDoc?.supplementFileName || ""),
      supplementSha256: recomputedSupplementSha256 || "",
    },
    appendices: {
      detectedCount: detectedAppendices.size,
      extractedCount: appendicesExtractedCount,
      omittedCount: appendicesOmittedCount,
    },
    totalOmittedVisualAndSupplementaryItems,
    visualAnchorsRequiredForVisualValues: true,
  };

  // Real pagesOmitted & claimsSkipped derived from extraction outcomes (never hardcoded to 0)
  const pagesOmitted = visionVerified
    ? Math.max(visionExtract.omittedPagesCount, Math.max(0, totalTextPages - pdfVisionState.pageCount))
    : detectedTables.size + detectedFigures.size > 0
      ? totalTextPages
      : 0;

  // Count additional model-dependent statistical claims in Results (e.g., standalone p-values, chi-square, t, F, beta coefficients)
  const standaloneStatClaimRe =
    /\b(?:p\s*[<=>≤≥]\s*0?\.\d+|t\s*\(\s*\d+\s*\)\s*=?\s*-?\d+(?:\.\d+)?|F\s*\(\s*\d+\s*,\s*\d+\s*\)\s*=\s*\d+(?:\.\d+)?|chi[\s-]?square\s*=\s*\d+(?:\.\d+)?|r\s*=\s*-?0?\.\d+)\b/gi;
  const allDetectedStatTokens = [...bodyText.matchAll(standaloneStatClaimRe)].length;
  const totalStatisticalClaimsInventoryCount = Math.max(
    claimsDiscovered + unsupportedNotAssessedCount + unknownNotAssessedCount,
    allDetectedStatTokens
  );
  const unreconstructedClaimsCount = Math.max(
    0,
    totalStatisticalClaimsInventoryCount - claimsReconstructed
  );
  const claimsSkipped = unreconstructedClaimsCount + totalOmittedVisualAndSupplementaryItems;

  const totalMethodsObserved =
    reconstructedMethodsCount + unsupportedNotAssessedCount + unknownNotAssessedCount;
  const methodCoverageRatio =
    totalMethodsObserved === 0
      ? 0.0
      : Number((reconstructedMethodsCount / totalMethodsObserved).toFixed(3));
  const methodCoverageLowerBound95 = computeWilsonLowerBound95(
    reconstructedMethodsCount,
    totalMethodsObserved
  );
  const claimCoverageRatio =
    totalStatisticalClaimsInventoryCount === 0
      ? 0.0
      : Number((claimsReconstructed / totalStatisticalClaimsInventoryCount).toFixed(3));
  const claimCoverageLowerBound95 = computeWilsonLowerBound95(
    claimsReconstructed,
    totalStatisticalClaimsInventoryCount
  );
  const completenessAbstentionRequired =
    unsupportedNotAssessedCount > 0 ||
    unknownNotAssessedCount > 0 ||
    totalOmittedVisualAndSupplementaryItems > 0 ||
    pagesOmitted > 0;

  const statisticalMethodCoverage = {
    ontologyVersion: "stat-method-ontology-v3",
    supportedCheckedCount,
    reconstructedMethodsCount,
    executionVerifiedMethodsCount,
    unsupportedNotAssessedCount,
    plannedOnlyMethodsCount,
    resultLinkedMethodsCount,
    unknownNotAssessedCount,
    mentionOnlyMethodsCount,
    totalUsedMethodsCount: totalMethodsObserved,
    coverageRatio: methodCoverageRatio,
    coverageLowerBound95: methodCoverageLowerBound95,
    claimsDiscoveredCount: totalStatisticalClaimsInventoryCount,
    claimsReconstructedCount: claimsReconstructed,
    unreconstructedClaimsCount,
    claimsSkipped,
    pagesOmitted,
    claimCoverageRatio,
    claimCoverageLowerBound95,
    visualAndSupplementaryCoverage,
    completenessAbstentionRequired,
    completenessDisclosure: completenessAbstentionRequired
      ? `Bounded arithmetic reconstruction covered ${reconstructedMethodsCount}/${totalMethodsObserved} distinct statistical method families (0 execution-reproduced; 95% lower bound ${methodCoverageLowerBound95}) and ${claimsReconstructed}/${totalStatisticalClaimsInventoryCount} text-visible claims; completeness claims are withheld due to ${unsupportedNotAssessedCount + unknownNotAssessedCount} unassessed/unknown method(s), ${totalOmittedVisualAndSupplementaryItems} unextracted table/figure/equation/supplement/appendix item(s), and ${pagesOmitted} omitted visual page(s).`
      : `Bounded arithmetic reconstruction covered ${reconstructedMethodsCount}/${totalMethodsObserved} distinct statistical method families (0 execution-reproduced) and ${claimsReconstructed}/${totalStatisticalClaimsInventoryCount} text-visible claims; human verification required.`,
    perMethodStatus,
  };

  // 6. Rule-Screened Methodological Signals (Explicitly labeled RULE_SCREENED, never EXPERT_VERIFIED)
  const hasPrereg = /\b(?:NCT\d{6,8}|ISRCTN\d+|PROSPERO|CRD\d+|pre[\s-]?registered|registered\s+protocol)\b/i.test(combinedProtocolText);
  const hasBlinding = /\b(?:double[\s-]?blind|triple[\s-]?blind|blinded\s+outcome|masked)\b/i.test(combinedProtocolText);
  const hasConfoundingAdj = /\b(?:multivariable|multivariate|adjusted\s+for|propensity\s+score|instrumental\s+variable|directed\s+acyclic)\b/i.test(combinedProtocolText);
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
        humanReviewRequired: true,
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
        humanReviewRequired: concerns.length >= 2,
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
        humanReviewRequired: true,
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
      humanReviewRequired: true,
      supportingEvidence: [anchor],
    });
  }

  // 7. Honest Automated-Screening Decision & Constrained ValidationStatus
  const criticalCount = findings.filter((f) => f.severity === "CRITICAL" && f.evidenceState !== EVIDENCE_STATES.UNVERIFIED).length;
  const majorCount = findings.filter((f) => f.severity === "MAJOR" && f.evidenceState !== EVIDENCE_STATES.UNVERIFIED).length;
  const shouldAbstain = readinessCode === "INCOMPLETE" || readinessCode === "EXTRACTION_FAILURE";

  let refereeDecision;
  const validationStatus = shouldAbstain ? "UNVERIFIED" : "AUTOMATED_SCREENING_ONLY";
  if (shouldAbstain) {
    refereeDecision = "INSUFFICIENT_EVIDENCE";
  } else if (criticalCount > 0 || majorStatisticalDiscrepancies >= 2) {
    refereeDecision = "MAJOR_UNRESOLVED_CONCERNS";
  } else if (majorCount > 0 || majorStatisticalDiscrepancies === 1) {
    refereeDecision = "MATERIAL_CONCERNS";
  } else {
    refereeDecision = "PROVISIONAL_APPRAISAL";
  }

  const verdict = mapModeVerdict(job.reviewMode, refereeDecision);

  // 8. Reclassified Six-Axis Screening Signals:
  // Automated server screening NEVER emits uncalibrated 1..10 rubric numbers or a composite credibilityScore.
  // All numeric rubric fields and credibilityScore are set to 0 (`SCREENING_SIGNALS_ONLY`).
  const scores = {
    methodologyScore: 0,
    significanceScore: 0,
    clarityScore: 0,
    originalityScore: 0,
    mathRigorScore: 0,
    reproducibilityScore: 0,
  };
  const credibilityScore = 0;
  const scoringStatus = "SCREENING_SIGNALS_ONLY";
  const screeningSignals = {
    scoringStatus,
    calibratedNumericScoresAvailable: false,
    compositeCredibilityScoreAvailable: false,
    reason:
      "Automated screening signals are not calibrated against an external expert peer-review validation set; numeric 1-10 rubric scores and composite credibilityScore are withheld pending human adjudication.",
    methodology: {
      signalTier: !methodsPresent
        ? "NOT_LOCATED"
        : criticalCount > 0 || majorCount > 0
          ? "CONCERNS_FLAGGED_BY_RULE_SCREEN"
          : "SOURCE_LOCATED_UNVALIDATED",
    },
    mathRigor: {
      signalTier:
        claimsReconstructed === 0
          ? "NO_RECONSTRUCTIBLE_EXPRESSIONS"
          : majorStatisticalDiscrepancies > 0
            ? "ARITHMETIC_DISCREPANCY_FLAGGED"
            : indeterminateStatisticalChecks > 0
              ? "INDETERMINATE_BOUNDARY_REQUIRES_HUMAN_REVIEW"
              : "ARITHMETIC_CONSISTENT_SCREENED",
    },
    clarity: {
      signalTier:
        sections.length >= 4 && extractionQualityAcceptable
          ? "STRUCTURED_SECTIONS_DETECTED"
          : "LIMITED_STRUCTURE_DETECTED",
    },
    reproducibility: {
      signalTier: codeAuditState.codeBound
        ? "ARTIFACT_HASH_BOUND_NOT_EXECUTED"
        : "NO_ARTIFACT_SUPPLIED",
    },
    originality: { signalTier: "NOT_ASSESSED_BY_AUTOMATED_SCREENING" },
    significance: { signalTier: "NOT_ASSESSED_BY_AUTOMATED_SCREENING" },
    axes: {
      methodology: !methodsPresent
        ? "NOT_LOCATED"
        : criticalCount > 0 || majorCount > 0
          ? "CONCERNS_FLAGGED_BY_RULE_SCREEN"
          : "SOURCE_LOCATED_UNVALIDATED",
      quantitativeConsistency:
        claimsReconstructed === 0
          ? "NO_RECONSTRUCTIBLE_EXPRESSIONS"
          : majorStatisticalDiscrepancies > 0
            ? "ARITHMETIC_DISCREPANCY_FLAGGED"
            : indeterminateStatisticalChecks > 0
              ? "INDETERMINATE_BOUNDARY_REQUIRES_HUMAN_REVIEW"
              : "ARITHMETIC_CONSISTENT_SCREENED",
      reportingClarity:
        sections.length >= 4 && extractionQualityAcceptable
          ? "STRUCTURED_SECTIONS_DETECTED"
          : "LIMITED_STRUCTURE_DETECTED",
      reproducibilityArtifact: codeAuditState.codeBound
        ? "ARTIFACT_HASH_BOUND_NOT_EXECUTED"
        : "NO_ARTIFACT_SUPPLIED",
      originality: "NOT_ASSESSED_BY_AUTOMATED_SCREENING",
      significance: "NOT_ASSESSED_BY_AUTOMATED_SCREENING",
    },
  };

  const abstentionSummaryJson = JSON.stringify({
    shouldAbstainFromVerifiedVerdict: true,
    hardBlockAllVerdicts: shouldAbstain,
    humanAdjudicationRequired: true,
    externallyValidated: false,
    scoringStatus,
    primaryWhatIsMissing: shouldAbstain
      ? "Substantive Methods and/or Results sections required for scientific screening."
      : "Independent human scientific adjudication and blinded external benchmark validation.",
    primaryWhyItMatters: shouldAbstain
      ? "Without complete Methods and Results, quantitative and methodological claims cannot be audited."
      : "Automated text screening and narrow arithmetic checks cannot establish overall scientific validity or calibrated 1-10 scores on their own.",
    primaryBlockedConclusion: shouldAbstain
      ? "Automated screening verdict withheld due to incomplete manuscript."
      : "EXPERT_VERIFIED status, calibrated 6-axis scores, and composite credibilityScore withheld pending human adjudication.",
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
            whyItMatters: "Automated screening is bounded to source location, narrow arithmetic consistency checks, and rule screening.",
            blockedConclusion: "EXPERT_VERIFIED status and composite credibilityScore withheld.",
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
    visualAndSupplementaryCoverage,
    completenessAbstentionRequired,
    scoringStatus,
    screeningSignals,
    reasons: [
      ...(shouldAbstain ? ["Substantive Methods or Results missing."] : []),
      ...(!visionVerified ? ["PDF page vision manifest was not supplied (text-only screening)."] : []),
      ...(totalOmittedVisualAndSupplementaryItems > 0
        ? [`${totalOmittedVisualAndSupplementaryItems} table/figure/equation/supplement/appendix item(s) omitted or unextracted; completeness claims withheld.`]
        : []),
    ],
    requestedActions: [
      ...(shouldAbstain ? ["Upload complete manuscript."] : []),
      ...(!visionVerified ? ["Attach verified PDF page-vision manifest with table/figure cell anchors if visual audit is required."] : []),
      ...(supplementsOmittedCount > 0 || appendicesOmittedCount > 0
        ? ["Upload supplementary tables, figures, and appendices for full audit coverage."]
        : []),
    ],
  });

  const coverageLabel = shouldAbstain
    ? "Evidence insufficient"
    : completenessAbstentionRequired
      ? visionVerified
        ? "Partial automated screening with PDF vision (visual/supplementary/model items omitted; completeness withheld)"
        : "Partial text-only automated screening (visual/supplementary/model items omitted; completeness withheld)"
      : visionVerified
        ? "Bounded automated screening with verified PDF vision manifest (human adjudication required)"
        : "Bounded text-only automated screening (PDF vision not supplied; human adjudication required)";

  const refereeCoverageJson = JSON.stringify({
    pagesExtracted: totalTextPages,
    totalPages: Math.max(totalTextPages, visionExtract.totalDocumentPages || 0),
    textPagesAnalyzed: totalTextPages,
    textPageMarkersDetected,
    pdfPagesAnalyzed,
    pdfVisionState: pdfVisionState.state,
    pagesAnalyzed: visionVerified ? pdfVisionState.pageCount : 0,
    pagesOmitted,
    claimsDiscovered: totalStatisticalClaimsInventoryCount,
    claimsRetained: findings.length,
    claimsReconstructed,
    claimsSkipped,
    indeterminateStatisticalChecks,
    unsupportedClaims: findings.filter((f) => f.evidenceState === EVIDENCE_STATES.UNVERIFIED).length,
    unresolvedClaims: shouldAbstain ? 1 : 0,
    sourceAnchorsVerified: findings.filter((f) => f.evidenceState !== EVIDENCE_STATES.UNVERIFIED).length,
    interPassDisagreements: 0,
    extractionCapApplied: pagesOmitted > 0 || totalOmittedVisualAndSupplementaryItems > 0,
    claimCapApplied: claimsSkipped > 0,
    completenessAbstentionRequired,
    visualAndSupplementaryCoverage,
    humanAdjudicationRequired: true,
    externallyValidated: false,
    scoringStatus,
    screeningSignals,
    codeAuditState,
    metadataExtraction,
    standardizedLabel: coverageLabel,
  });

  const medicalAuditBundle = buildBoundedMedicalAuditDossierServer({
    manuscriptText,
    replicationCodeText,
    documentSha256: recomputedManuscriptSha256,
    consistentArithmeticChecks,
    majorStatisticalDiscrepancies,
    indeterminateStatisticalChecks,
    hasMultiplicityAdjustment,
    extractedContinuousEffects,
    statisticalMethodCoverage,
  });
  const finalCodeReproducibilityState = medicalAuditBundle.codeReproducibilityState;
  codeAuditState.codeReproducibilityState = finalCodeReproducibilityState;
  const scoreStatus = shouldAbstain
    ? ALLOWED_SCORE_STATUSES.NOT_ASSESSED
    : ALLOWED_SCORE_STATUSES.SCREENING_SIGNAL;

  const equatorCodes = (medicalAuditBundle.medicalAuditDossier.routingResult.selectedReportingGuidelines || [])
    .map((g) => (typeof g === "string" ? g : g.code || g.id || ""))
    .filter(Boolean)
    .join(", ") || "EQUATOR-General";
  const robFramework = medicalAuditBundle.medicalAuditDossier.riskOfBiasProfile.primaryFramework || "RoB";
  const robOverall = medicalAuditBundle.medicalAuditDossier.riskOfBiasProfile.overallQualitativeJudgment || "INSUFFICIENT_INFORMATION";
  const clinicalCategory = medicalAuditBundle.medicalAuditDossier.clinicalApplicability.category || "APPLICABILITY_UNDETERMINED";

  const abstractSummary = `Automated server screening of "${title}" (${design}, ${totalTextPages} text page(s), PDF vision=${pdfVisionState.state}, SHA-256 ${recomputedManuscriptSha256.slice(0, 12)}): reconstructed ${claimsReconstructed} quantitative expression(s), recorded ${consistentArithmeticChecks} consistent arithmetic check(s), ${indeterminateStatisticalChecks} indeterminate boundary/context item(s), and flagged ${majorStatisticalDiscrepancies} discrepancy/risk item(s). Numeric 1-10 scores withheld (SCREENING_SIGNALS_ONLY); human scientific adjudication required.`;

  const anchoredFindings = findings.filter((f) => f.evidenceState !== EVIDENCE_STATES.UNVERIFIED);
  const blueTeamVerification = [
    `Anchored ${anchoredFindings.length} verbatim source finding(s) against manuscript digest ${recomputedManuscriptSha256.slice(0, 12)}; readiness=${readinessCode}, visionState=${pdfVisionState.state}, methodsPresent=${methodsPresent}, resultsPresent=${resultsPresent}. No finding is labeled EXPERT_VERIFIED.`,
    "",
    "[STAGE 02a–03c — SOURCE-ANCHORED VERIFICATION LEDGER]",
    "| Finding ID | Verification State | Source Anchor | Verbatim Quote / Verification Basis |",
    "| :--- | :--- | :--- | :--- |",
    ...(findings.length > 0
      ? findings.map((f) => {
          const anchor = (f.supportingEvidence && f.supportingEvidence[0]) || {};
          const loc = anchor.pageNumber > 0 ? `p. ${anchor.pageNumber} (${anchor.section || "Body"})` : anchor.section || "Manuscript";
          const quoteSnippet = String(anchor.exactQuote || f.verificationNotes || f.allegation || "")
            .replace(/\|/g, "/")
            .replace(/\s+/g, " ")
            .slice(0, 140);
          return `| ${f.id} | ${f.evidenceState} | ${loc} | ${quoteSnippet} |`;
        })
      : ["| NONE | SOURCE_LOCATED | Full Text | No structural or arithmetic contradictions flagged |"]),
  ].join("\n");

  const criticalAndMajorFindings = findings.filter((f) => f.severity === "CRITICAL" || f.severity === "MAJOR");
  const redTeamCritique = [
    majorStatisticalDiscrepancies > 0
      ? `Automated screening flagged ${majorStatisticalDiscrepancies} source-anchored discrepancy/risk item(s) (${criticalCount} critical, ${majorCount} major): ${criticalAndMajorFindings.map((f) => f.title).join("; ")}.`
      : `Automated screening found no definite arithmetic interval/2x2 contradictions across ${claimsReconstructed} reconstructed expression(s) (${indeterminateStatisticalChecks} indeterminate boundary/context check(s)) in "${title}"; substantive scientific validity still requires human referee adjudication.`,
    ...(findings.length > 0
      ? [
          "",
          "[STAGE 01a–01g — PRIORITIZED METHODOLOGICAL & QUANTITATIVE FINDINGS]",
          ...findings.map(
            (f) =>
              `[${f.severity}] ${f.id} — ${f.title} (${f.evidenceState}): ${f.allegation}${f.recommendedCorrection ? ` Recommended Action: ${f.recommendedCorrection}` : ""}`
          ),
        ]
      : []),
  ].join("\n");

  const mathAuditReport = [
    `Narrow arithmetic consistency screen: discovered=${claimsDiscovered}, reconstructed=${claimsReconstructed}, consistentChecks=${consistentArithmeticChecks}, indeterminate=${indeterminateStatisticalChecks}, discrepancies=${majorStatisticalDiscrepancies}.`,
    "",
    "[STAGE 01e — STATISTICAL METHOD ONTOLOGY & RECONSTRUCTION COVERAGE]",
    "| Statistical Audit Dimension | Screened Outcome / Count | Methodological & Coverage Gate |",
    "| :--- | :--- | :--- |",
    `| Narrow Arithmetic Reconstructions | ${consistentArithmeticChecks}/${claimsReconstructed} consistent (${majorStatisticalDiscrepancies} discrepancy, ${indeterminateStatisticalChecks} indeterminate) | Exact 2x2, ratio CI symmetry, participant flow & proportion bounds |`,
    `| Statistical Method Ontology V3 | Reconstructed: ${statisticalMethodCoverage.reconstructedMethodsCount || 0} / Linked: ${statisticalMethodCoverage.resultLinkedMethodsCount || 0} / Planned: ${statisticalMethodCoverage.plannedOnlyMethodsCount || 0} | Execution sections only (coverageRatio=${statisticalMethodCoverage.coverageRatio}, unknown=${statisticalMethodCoverage.unknownNotAssessedCount || 0}) |`,
    `| Visual & Table Extraction | Tables: ${visualAndSupplementaryCoverage.tables.cellsReconciled}/${visualAndSupplementaryCoverage.tables.detectedInText} / Figures: ${visualAndSupplementaryCoverage.figures.valuesExtracted}/${visualAndSupplementaryCoverage.figures.detectedInText} | Omitted visual/supplement items: ${totalOmittedVisualAndSupplementaryItems} (completenessAbstention=${completenessAbstentionRequired}) |`,
  ].join("\n");

  const codeAuditReport = [
    codeAuditState.label,
    "",
    "[STAGE 01i — REPRODUCIBILITY, EQUATOR & CLINICAL TRANSPORTABILITY PROFILE]",
    "| Audit Dimension | Assessed Classification | Bounded Screening Evidence & Governance Gate |",
    "| :--- | :--- | :--- |",
    `| Code & Artifact Reproducibility | ${finalCodeReproducibilityState} | Unexecuted artifacts receive zero execution credit |`,
    `| Study Design & EQUATOR Routing | ${medicalAuditBundle.medicalAuditDossier.routingResult.effectiveClassification} | Selected guidelines: ${equatorCodes} |`,
    `| Risk-of-Bias Profile (${robFramework}) | ${robOverall} | Preserves INSUFFICIENT_INFORMATION uncertainty; human confirmation required |`,
    `| Clinical Applicability & Transportability | ${clinicalCategory} | 7-dimension transportability gate (human sign-off required) |`,
  ].join("\n");

  const editorNote = [
    `Decision=${refereeDecision}, Verdict=${verdict} (${job.reviewMode}), ValidationStatus=${validationStatus}, ScoringStatus=${scoringStatus}. Engine role: manuscript-bound automated screening and audit assistant with cryptographic provenance; human scientific adjudication required (externallyValidated=false).`,
    "",
    "[STAGE 08a–08b — SENIOR-CLINICIAN SYNTHESIS & HUMAN ADJUDICATION GATE]",
    `Executive Assessment: ${medicalAuditBundle.seniorClinicianSummary}`,
    ...(criticalAndMajorFindings.length > 0
      ? [
          "",
          "[PRIORITIZED REVISION & RECONCILIATION ACTIONS]",
          ...criticalAndMajorFindings.map(
            (f, idx) => `${idx + 1}. [${f.id}] ${f.title}: ${f.recommendedCorrection || f.allegation}`
          ),
        ]
      : []),
  ].join("\n");

  const copyeditSuggestions = [
    `[STAGE 09a — REPORTING HYGIENE & STRUCTURE FOR "${title}"]`,
    `1. Align Abstract and Results claims with the screened study design (${design} / ${equatorCodes}) and state primary vs. exploratory analyses explicitly.`,
    `2. Harmonize every numerical denominator, interval bound, and p-value across main text, tables, and supplement (${claimsReconstructed} arithmetic check(s); ${majorStatisticalDiscrepancies} discrepancy).`,
    ...(codeAuditState.codeBound
      ? [`3. Ensure locked dependency environment, run instructions, and hash-bound input/output checks accompany the replication archive (${finalCodeReproducibilityState}).`]
      : [`3. Disclose analysis code, locked dependencies, and data availability status clearly to close reproducibility gaps (${finalCodeReproducibilityState}).`]),
    ...(totalOmittedVisualAndSupplementaryItems > 0
      ? [`4. Resolve ${totalOmittedVisualAndSupplementaryItems} visual/supplementary item(s) omitted or unverified in text-only screening by supplying source captions and full tables.`]
      : []),
  ].join("\n");

  const questionEntries = [];
  findings.slice(0, 6).forEach((f, idx) => {
    const detail = f.recommendedCorrection || f.overturnEvidence || f.allegation;
    questionEntries.push(`${idx + 1}. [${f.id} • ${f.severity}] Concerning "${f.title}": ${detail}`);
  });
  if (abstentionReasons.length > 0) {
    abstentionReasons.slice(0, 3).forEach((reason) => {
      questionEntries.push(`${questionEntries.length + 1}. [COMPLETENESS GATE] Please supply missing manuscript evidence to resolve: ${reason}`);
    });
  }
  if (questionEntries.length === 0) {
    questionEntries.push(
      `1. Please confirm exact sample denominators, prespecified primary outcome definitions, and missing-data sensitivity analyses across all tables and supplementary appendices.`
    );
  }
  const reviewerQuestions = questionEntries.join("\n");

  const formattedDossier = [
    `# Automated Scientific Screening Dossier (Cryptographic Provenance): ${title}`,
    `Authors: ${authors} (confidence=${metadataExtraction.authors.confidence}) | Year: ${publicationYear || "Unconfirmed"} (confidence=${metadataExtraction.publicationYear.confidence})`,
    `Study Design: ${design} (${medicalAuditBundle.medicalAuditDossier.routingResult.effectiveClassification}) | EQUATOR: ${equatorCodes} | Readiness: ${readinessCode} | Vision: ${pdfVisionState.state} | Decision: ${refereeDecision} | Verdict: ${verdict}`,
    `Notice: NOT PEER REVIEWED BY A HUMAN — Automated screening output only (ValidationStatus=${validationStatus}).`,
    `Scoring Status: ${scoringStatus} / scoreStatus=${scoreStatus} (Calibrated 1-10 scores and composite credibilityScore withheld pending human adjudication)`,
    `Engine Manifest SHA-256: ${medicalAuditBundle.engineManifestSha256}`,
    `Manuscript SHA-256: ${recomputedManuscriptSha256}`,
    "",
    "## Executive Summary",
    abstractSummary,
    "",
    "## Senior-Clinician Medical & Psychiatry Synthesis",
    medicalAuditBundle.seniorClinicianSummary,
    "",
    "## Narrow Arithmetic & Quantitative Consistency Screening",
    mathAuditReport,
    `Statistical Method Coverage: assessed=${statisticalMethodCoverage.supportedCheckedCount}, unsupported_NOT_ASSESSED=${statisticalMethodCoverage.unsupportedNotAssessedCount}, coverageRatio=${statisticalMethodCoverage.coverageRatio}`,
    "",
    "## Code Artifact Binding, EQUATOR & Risk-of-Bias Profile",
    `${codeAuditReport} [${finalCodeReproducibilityState}]`,
    "",
    "## Source-Anchored Findings",
    ...findings.map((f) => `- [${f.severity}/${f.evidenceState}${f.outcome ? `/${f.outcome}` : ""}] ${f.id} ${f.title}: ${f.allegation}`),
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
    credibilityScore,
    scores,
    scoringStatus,
    scoreStatus,
    scoreValue: null,
    compositeScore: null,
    codeReproducibilityState: finalCodeReproducibilityState,
    engineManifest: medicalAuditBundle.engineManifest,
    engineManifestJson: medicalAuditBundle.engineManifestJson,
    engineManifestSha256: medicalAuditBundle.engineManifestSha256,
    medicalAuditDossier: medicalAuditBundle.medicalAuditDossier,
    medicalAuditDossierJson: medicalAuditBundle.medicalAuditDossierJson,
    seniorClinicianSummary: medicalAuditBundle.seniorClinicianSummary,
    screeningSignals,
    methodologyJustification: `Automated screening signal: ${screeningSignals.axes.methodology}. Calibrated 1-10 score withheld (SCREENING_SIGNALS_ONLY).`,
    significanceJustification: `Automated screening signal: ${screeningSignals.axes.significance}. Calibrated 1-10 score withheld (SCREENING_SIGNALS_ONLY).`,
    clarityJustification: `Automated screening signal: ${screeningSignals.axes.reportingClarity}. Calibrated 1-10 score withheld (SCREENING_SIGNALS_ONLY).`,
    originalityJustification: `Automated screening signal: ${screeningSignals.axes.originality}. Calibrated 1-10 score withheld (SCREENING_SIGNALS_ONLY).`,
    mathRigorJustification: `Automated screening signal: ${screeningSignals.axes.quantitativeConsistency}. Calibrated 1-10 score withheld (SCREENING_SIGNALS_ONLY).`,
    reproducibilityJustification: `${codeAuditState.label} Unexecuted artifacts receive zero reproducibility execution credit (SCREENING_SIGNALS_ONLY).`,
    refereeConfidence: shouldAbstain ? 1 : majorStatisticalDiscrepancies > 0 ? 3 : 3,
    extractionConfidence: extractionQualityAcceptable ? (visionVerified ? 5 : 4) : 2,
    coverageDisclosure: `${coverageLabel} (textPages=${totalTextPages}; pdfPagesAnalyzed=${pdfPagesAnalyzed === null ? "null (not supplied)" : pdfPagesAnalyzed}; ${claimsReconstructed} arithmetic checks; scoring=${scoringStatus}; design=${design}).`,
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
    copyeditSuggestions,
    reviewerQuestions,
    formattedDossier,
    replicationCodeSha256: recomputedReplicationCodeSha256,
    pdfVisionDigestSha256: recomputedPdfVisionDigestSha256,
    pdfVisionState,
    codeAuditState,
    metadataExtraction,
    supplementFileName: String(uploadDoc?.supplementFileName || ""),
    supplementSha256: recomputedSupplementSha256 || "",
    humanAdjudicationRequired: true,
    externallyValidated: false,
    providerRoute: "PaperCriticAutomatedScreeningV3",
    modelId: "automated-screening-engine-v3",
    engineRole: "manuscript-bound automated screening and audit assistant with cryptographic provenance; human scientific adjudication required",
  };
}

/**
 * Helper to discover all document paths under a user subcollection when supported by `store`.
 */
async function listUserSubcollectionDocs(store, userId, subcollectionPath) {
  if (!store || typeof store.listDocuments !== "function") {
    return [];
  }
  return store.listDocuments(`users/${userId}/${subcollectionPath}`);
}

/**
 * Server-side full retention graph cascade purge worker:
 * - Paginates through expired `manuscript_uploads` past `retentionDeleteAfter` (or processes
 *   explicit `candidateUploadPaths`) until exhaustion or `maxPages`.
 * - Cascade-deletes the entire manuscript-linked retention graph:
 *   1. Private storage objects (`artifactStoragePath`, `codeStoragePath`) in the server-configured bucket
 *   2. Streamed private object blobs (`users/{userId}/private_object_blobs/*`)
 *   3. Upload session completion receipt (`users/{userId}/upload_sessions/{uploadSessionId}`)
 *   4. Linked `consent_records` referencing `uploadId` or `uploadPath`
 *   5. Linked `analysis_jobs` referencing `uploadPath`
 *   6. Linked `analysis_nonces/{nonce}` for each purged job
 *   7. Linked `reviews/{reviewId}` (including revalidation lineage reviews) and child
 *      `findings_chunks` + `narrative_chunks`
 *   8. The `manuscript_uploads/{uploadId}` document itself
 * - Writes only a minimal, content-free immutable `users/{userId}/deletion_audit_logs/del_{uploadId}`
 *   record with deletion scope counts and outcome.
 * - Supports idempotent reruns after partial failure and returns backlog health metrics.
 */
async function purgeExpiredManuscriptUploads({
  store,
  objectStore = null,
  candidateUploadPaths = null,
  fetchPagePaths = null,
  pageSize = 100,
  maxPages = 10,
  slaMaxBacklogAgeMs = 2 * 60 * 60 * 1000,
  purgerId = "paper-critic-retention-purger-v2",
  nowMs = Date.now(),
  serverBucketName = process.env.PAPER_CRITIC_PRIVATE_BUCKET || "",
}) {
  const summary = {
    inspected: 0,
    purged: 0,
    alreadyPurged: 0,
    skippedNotExpired: 0,
    errors: 0,
    pagesScanned: 0,
    oldestOutstandingAgeMs: 0,
    slaBreached: false,
    deletedCounts: {
      storageObjects: 0,
      objectBlobs: 0,
      uploadSessions: 0,
      consentRecords: 0,
      analysisJobs: 0,
      analysisNonces: 0,
      reviews: 0,
      reviewChunks: 0,
      manuscriptUploads: 0,
    },
  };

  const pages = [];
  if (typeof fetchPagePaths === "function") {
    let cursor = null;
    for (let p = 0; p < maxPages; p++) {
      const pageResult = await fetchPagePaths(pageSize, cursor);
      const paths = Array.isArray(pageResult) ? pageResult : Array.isArray(pageResult?.paths) ? pageResult.paths : [];
      if (paths.length === 0) break;
      pages.push(paths);
      summary.pagesScanned++;
      cursor = pageResult?.nextCursor || null;
      if (!cursor || paths.length < pageSize) break;
    }
  } else if (Array.isArray(candidateUploadPaths)) {
    for (let i = 0; i < candidateUploadPaths.length; i += pageSize) {
      pages.push(candidateUploadPaths.slice(i, i + pageSize));
      summary.pagesScanned++;
      if (summary.pagesScanned >= maxPages) break;
    }
  }

  for (const pagePaths of pages) {
    for (const uploadPath of pagePaths) {
      summary.inspected++;
      try {
        const match = UPLOAD_PATH_REGEX.exec(uploadPath);
        if (!match) {
          summary.errors++;
          continue;
        }
        const [, userId, uploadId] = match;
        const uploadDoc = await store.runTransaction(async (tx) => tx.get(uploadPath));
        const auditId = `del_${uploadId}`;
        const auditPath = `users/${userId}/deletion_audit_logs/${auditId}`;
        const existingAudit = await store.runTransaction(async (tx) => tx.get(auditPath));

        if (!uploadDoc && existingAudit && existingAudit.outcome === "PURGED_COMPLETE") {
          summary.alreadyPurged++;
          continue;
        }
        if (!uploadDoc && !existingAudit) {
          continue;
        }

        if (uploadDoc) {
          const deleteAfterMs = toMillis(uploadDoc.retentionDeleteAfter);
          if (!(deleteAfterMs > 0) || deleteAfterMs > nowMs) {
            summary.skippedNotExpired++;
            continue;
          }
          const overdueAgeMs = Math.max(0, nowMs - deleteAfterMs);
          if (overdueAgeMs > summary.oldestOutstandingAgeMs) {
            summary.oldestOutstandingAgeMs = overdueAgeMs;
          }
        }

        const artifactStoragePath = String(uploadDoc?.artifactStoragePath || existingAudit?.artifactStoragePath || "");
        const supplementStoragePath = String(uploadDoc?.supplementStoragePath || existingAudit?.supplementStoragePath || "");
        const codeStoragePath = String(uploadDoc?.codeStoragePath || existingAudit?.codeStoragePath || "");
        const uploadSessionId = String(uploadDoc?.uploadSessionId || existingAudit?.uploadSessionId || "");
        const manuscriptSha256 = String(uploadDoc?.declaredManuscriptSha256 || existingAudit?.manuscriptSha256 || "");

        const perUploadCounts = {
          storageObjects: 0,
          objectBlobs: 0,
          uploadSessions: 0,
          consentRecords: 0,
          analysisJobs: 0,
          analysisNonces: 0,
          reviews: 0,
          reviewChunks: 0,
          manuscriptUploads: 0,
        };

        // 1. Delete backing private storage objects (server-configured bucket only)
        if (artifactStoragePath && objectStore && typeof objectStore.deleteObject === "function") {
          const safePath = validatePrivateObjectPath(userId, artifactStoragePath);
          await objectStore.deleteObject(safePath, serverBucketName);
          perUploadCounts.storageObjects++;
        }
        if (supplementStoragePath && objectStore && typeof objectStore.deleteObject === "function") {
          const safeSuppPath = validatePrivateObjectPath(userId, supplementStoragePath);
          await objectStore.deleteObject(safeSuppPath, serverBucketName);
          perUploadCounts.storageObjects++;
        }
        if (codeStoragePath && objectStore && typeof objectStore.deleteObject === "function") {
          const safeCodePath = validatePrivateObjectPath(userId, codeStoragePath);
          await objectStore.deleteObject(safeCodePath, serverBucketName);
          perUploadCounts.storageObjects++;
        }

        // 2. Discover & delete streamed private_object_blobs + upload_sessions
        const blobs = await listUserSubcollectionDocs(store, userId, "private_object_blobs");
        const blobPathsToDelete = blobs
          .filter(
            (b) =>
              b.data &&
              (b.data.uploadId === uploadId ||
                (uploadSessionId &&
                  (b.data.sessionId === uploadSessionId ||
                    b.data.sessionId === `${uploadSessionId}_supp` ||
                    b.data.sessionId === `${uploadSessionId}_code`)))
          )
          .map((b) => b.path);

        const sessionPathsToDelete = [];
        if (uploadSessionId) {
          const sessionPath = `users/${userId}/upload_sessions/${uploadSessionId}`;
          const sess = await store.runTransaction(async (tx) => tx.get(sessionPath));
          if (sess) sessionPathsToDelete.push(sessionPath);
        }
        const allSessions = await listUserSubcollectionDocs(store, userId, "upload_sessions");
        for (const s of allSessions) {
          if (s.data && s.data.uploadId === uploadId && !sessionPathsToDelete.includes(s.path)) {
            sessionPathsToDelete.push(s.path);
          }
        }

        // 3. Discover linked consent_records
        const consents = await listUserSubcollectionDocs(store, userId, "consent_records");
        const consentPathsToDelete = consents
          .filter((c) => c.data && (c.data.uploadId === uploadId || c.data.manuscriptUploadPath === uploadPath))
          .map((c) => c.path);

        // 4. Discover linked analysis_jobs, their nonces, and their produced/superseded reviews
        const jobs = await listUserSubcollectionDocs(store, userId, "analysis_jobs");
        const linkedJobs = jobs.filter(
          (j) =>
            j.data &&
            (j.data.manuscriptUploadPath === uploadPath ||
              (manuscriptSha256 &&
                String(j.data.manuscriptSha256 || "").toLowerCase() === manuscriptSha256.toLowerCase() &&
                !j.data.manuscriptUploadPath))
        );
        const jobPathsToDelete = linkedJobs.map((j) => j.path);
        const noncePathsToDelete = [];
        const reviewIdsSet = new Set();

        for (const j of linkedJobs) {
          const nonce = String(j.data.nonce || "").trim();
          if (nonce) {
            const noncePath = `users/${userId}/analysis_nonces/${nonce}`;
            const nonceDoc = await store.runTransaction(async (tx) => tx.get(noncePath));
            if (nonceDoc) noncePathsToDelete.push(noncePath);
          }
          if (j.data.reviewId) reviewIdsSet.add(String(j.data.reviewId));
          if (j.data.revalidationOfReviewId) reviewIdsSet.add(String(j.data.revalidationOfReviewId));
          if (j.data.supersedesReviewId) reviewIdsSet.add(String(j.data.supersedesReviewId));
        }

        // Also match any reviews under users/{userId}/reviews whose manifest or lineage links to those jobs/upload
        const allReviews = await listUserSubcollectionDocs(store, userId, "reviews");
        for (const r of allReviews) {
          const rId = r.path.split("/").pop();
          if (reviewIdsSet.has(rId)) continue;
          const manifestStr = String(r.data?.analysisManifestJson || "");
          if (
            (manuscriptSha256 && manifestStr.toLowerCase().includes(manuscriptSha256.toLowerCase())) ||
            (r.data?.supersedesReviewId && reviewIdsSet.has(String(r.data.supersedesReviewId)))
          ) {
            reviewIdsSet.add(rId);
          }
        }

        const reviewPathsToDelete = [];
        const chunkPathsToDelete = [];
        for (const reviewId of reviewIdsSet) {
          const reviewPath = `users/${userId}/reviews/${reviewId}`;
          const rDoc = await store.runTransaction(async (tx) => tx.get(reviewPath));
          if (rDoc) {
            reviewPathsToDelete.push(reviewPath);
          }
          const fChunks = await listUserSubcollectionDocs(store, userId, `reviews/${reviewId}/findings_chunks`);
          const nChunks = await listUserSubcollectionDocs(store, userId, `reviews/${reviewId}/narrative_chunks`);
          for (const c of [...fChunks, ...nChunks]) {
            chunkPathsToDelete.push(c.path);
          }
        }

        await store.runTransaction(async (tx) => {
          const freshUpload = await tx.get(uploadPath);
          for (const p of chunkPathsToDelete) {
            tx.delete(p);
            perUploadCounts.reviewChunks++;
          }
          for (const p of reviewPathsToDelete) {
            tx.delete(p);
            perUploadCounts.reviews++;
          }
          for (const p of noncePathsToDelete) {
            tx.delete(p);
            perUploadCounts.analysisNonces++;
          }
          for (const p of jobPathsToDelete) {
            tx.delete(p);
            perUploadCounts.analysisJobs++;
          }
          for (const p of consentPathsToDelete) {
            tx.delete(p);
            perUploadCounts.consentRecords++;
          }
          for (const p of blobPathsToDelete) {
            tx.delete(p);
            perUploadCounts.objectBlobs++;
          }
          for (const p of sessionPathsToDelete) {
            tx.delete(p);
            perUploadCounts.uploadSessions++;
          }
          if (freshUpload) {
            tx.delete(uploadPath);
            perUploadCounts.manuscriptUploads++;
          }

          tx.set(auditPath, {
            userId,
            auditId,
            uploadId,
            uploadPath,
            uploadSessionId,
            artifactStoragePath,
            codeStoragePath,
            manuscriptSha256,
            purgerId,
            deletedAt: new Date(nowMs),
            reason: "RETENTION_WINDOW_EXPIRED",
            outcome: "PURGED_COMPLETE",
            deletedCounts: {
              storageObjects: (existingAudit?.deletedCounts?.storageObjects || 0) + perUploadCounts.storageObjects,
              objectBlobs: (existingAudit?.deletedCounts?.objectBlobs || 0) + perUploadCounts.objectBlobs,
              uploadSessions: (existingAudit?.deletedCounts?.uploadSessions || 0) + perUploadCounts.uploadSessions,
              consentRecords: (existingAudit?.deletedCounts?.consentRecords || 0) + perUploadCounts.consentRecords,
              analysisJobs: (existingAudit?.deletedCounts?.analysisJobs || 0) + perUploadCounts.analysisJobs,
              analysisNonces: (existingAudit?.deletedCounts?.analysisNonces || 0) + perUploadCounts.analysisNonces,
              reviews: (existingAudit?.deletedCounts?.reviews || 0) + perUploadCounts.reviews,
              reviewChunks: (existingAudit?.deletedCounts?.reviewChunks || 0) + perUploadCounts.reviewChunks,
              manuscriptUploads:
                (existingAudit?.deletedCounts?.manuscriptUploads || 0) + perUploadCounts.manuscriptUploads,
            },
          });
        });

        for (const k of Object.keys(summary.deletedCounts)) {
          summary.deletedCounts[k] += perUploadCounts[k];
        }
        summary.purged++;
      } catch {
        summary.errors++;
      }
    }
  }

  summary.slaBreached = summary.oldestOutstandingAgeMs > slaMaxBacklogAgeMs || summary.errors > 0;
  return summary;
}

module.exports = {
  EVIDENCE_STATES,
  STATS_VERIFICATION_STATES,
  VISION_VERIFICATION_STATES,
  MAX_INLINE_MANUSCRIPT_BYTES,
  MAX_INLINE_CODE_BYTES,
  MAX_OBJECT_SUPPLEMENT_BYTES,
  ALLOWED_STORAGE_PROFILE_ID,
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
  runServerRefereeEngine: runServerRefereeAdjudication,
  purgeExpiredManuscriptUploads,
};
