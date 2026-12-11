"use strict";

const { sha256Hex, computeNarrativeChecksum } = require("./attestationSigner");
const {
  EVIDENCE_STATES,
  VISION_VERIFICATION_STATES,
  resolvePageForOffset,
  detectSections,
  resolveSectionForOffset,
  computeCanonicalAnchorId,
} = require("./refereeEngine");
const {
  ALLOWED_CODE_REPRO_STATES,
  ALLOWED_SCORE_STATUSES,
  PROPOSITION_STATUSES,
  ROB_JUDGMENTS,
  buildServerEngineManifest,
} = require("./medicalPsychiatryEngine");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;
const ALLOWED_EVIDENCE_STATES = new Set(Object.values(EVIDENCE_STATES));
const AUTOMATED_ONLY_EVIDENCE_STATES = new Set([
  EVIDENCE_STATES.SOURCE_LOCATED,
  EVIDENCE_STATES.DATA_EXTRACTED,
  EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
  EVIDENCE_STATES.STATISTICALLY_CONSISTENT,
  EVIDENCE_STATES.RULE_SCREENED,
  EVIDENCE_STATES.POTENTIAL_BIAS,
  EVIDENCE_STATES.CLINICALLY_RELEVANT_CONCERN,
  EVIDENCE_STATES.INDETERMINATE,
  EVIDENCE_STATES.UNVERIFIED,
]);

const ALLOWED_MODE_DECISION_VERDICT_REGEX = new RegExp(
  "^((POST_PUBLICATION_APPRAISAL|JOURNAL_REFEREE|CLINICAL_EVIDENCE_APPRAISAL):(INSUFFICIENT_EVIDENCE|OUT_OF_SCOPE):INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT" +
    "|(POST_PUBLICATION_APPRAISAL|JOURNAL_REFEREE|CLINICAL_EVIDENCE_APPRAISAL):PROVISIONAL_APPRAISAL:PROVISIONAL_APPRAISAL(_DESIGN_UNCERTAIN)?" +
    "|POST_PUBLICATION_APPRAISAL:VERIFIED_NO_MAJOR_CONCERNS:(HIGH_CREDIBILITY|SOUND_WITH_CAVEATS)" +
    "|POST_PUBLICATION_APPRAISAL:VERIFIED_WITH_MINOR_CONCERNS:SOUND_WITH_CAVEATS" +
    "|POST_PUBLICATION_APPRAISAL:MATERIAL_CONCERNS:(SOUND_WITH_CAVEATS|REQUIRES_CORRECTION|MAJOR_CONCERNS|LOW_CREDIBILITY)" +
    "|POST_PUBLICATION_APPRAISAL:MAJOR_UNRESOLVED_CONCERNS:(REQUIRES_CORRECTION|MAJOR_CONCERNS|LOW_CREDIBILITY)" +
    "|JOURNAL_REFEREE:VERIFIED_NO_MAJOR_CONCERNS:(ACCEPT|MINOR_REVISION(_WITH_CAVEATS)?)" +
    "|JOURNAL_REFEREE:VERIFIED_WITH_MINOR_CONCERNS:MINOR_REVISION(_WITH_CAVEATS)?" +
    "|JOURNAL_REFEREE:MATERIAL_CONCERNS:(MINOR_REVISION_WITH_CAVEATS|MAJOR_REVISION|REJECT(_AND_RESUBMIT)?)" +
    "|JOURNAL_REFEREE:MAJOR_UNRESOLVED_CONCERNS:(MAJOR_REVISION|REJECT(_AND_RESUBMIT)?)" +
    "|CLINICAL_EVIDENCE_APPRAISAL:VERIFIED_NO_MAJOR_CONCERNS:(HIGH|MODERATE)_CERTAINTY" +
    "|CLINICAL_EVIDENCE_APPRAISAL:VERIFIED_WITH_MINOR_CONCERNS:MODERATE_CERTAINTY" +
    "|CLINICAL_EVIDENCE_APPRAISAL:MATERIAL_CONCERNS:(MODERATE|LOW|VERY_LOW)_CERTAINTY" +
    "|CLINICAL_EVIDENCE_APPRAISAL:MAJOR_UNRESOLVED_CONCERNS:(LOW|VERY_LOW)_CERTAINTY)$"
);

const CANNED_PLACEHOLDER_PATTERNS = [
  /^server-attested manuscript appraisal$/i,
  /^verified via backend job$/i,
  /^server-adjudicated manuscript summary\.?$/i,
  /^server verification complete\.?$/i,
  /^server red-team audit complete\.?$/i,
  /^server editorial note complete\.?$/i,
  /^verified server-side\.?$/i,
];

function isCannedPlaceholder(value) {
  const trimmed = String(value || "").trim();
  return CANNED_PLACEHOLDER_PATTERNS.some((re) => re.test(trimmed));
}

function parseJsonStrict(raw, expectedType, label, errors) {
  if (typeof raw !== "string" || !raw.trim()) {
    errors.push(`${label} must be a non-empty JSON string.`);
    return null;
  }
  try {
    const parsed = JSON.parse(raw);
    if (expectedType === "array" && !Array.isArray(parsed)) {
      errors.push(`${label} must be a JSON array.`);
      return null;
    }
    if (expectedType === "object" && (parsed === null || typeof parsed !== "object" || Array.isArray(parsed))) {
      errors.push(`${label} must be a JSON object.`);
      return null;
    }
    return parsed;
  } catch {
    errors.push(`${label} contains invalid JSON.`);
    return null;
  }
}

function verifyServerAuditChain(entries, expectedCommitment, expectedAnalysisId, expectedManuscriptSha256) {
  if (!Array.isArray(entries) || entries.length !== 9) {
    return { valid: false, reason: "Audit log must contain exactly 9 pipeline stage entries." };
  }
  let prevHash = "GENESIS";
  for (let i = 0; i < entries.length; i++) {
    const e = entries[i];
    if (!e || typeof e !== "object") {
      return { valid: false, reason: `Audit entry ${i} is malformed.` };
    }
    if (Number(e.sequence) !== i) {
      return { valid: false, reason: `Audit entry ${i} has non-monotonic sequence ${e.sequence}.` };
    }
    if (String(e.previousEntryHash) !== prevHash) {
      return { valid: false, reason: `Audit entry ${i} previousEntryHash mismatch.` };
    }
    const summaryStr = String(e.payloadSummary || "");
    const expectedPayloadSha = sha256Hex(summaryStr);
    if (String(e.payloadSha256).toLowerCase() !== expectedPayloadSha) {
      return { valid: false, reason: `Audit entry ${i} payloadSha256 mismatch.` };
    }
    const expectedEntryHash = sha256Hex(
      `${i}|${e.stageCode}|${e.eventType}|${summaryStr}|${expectedPayloadSha}|${prevHash}|${e.timestampMs}`
    );
    if (String(e.entryHash).toLowerCase() !== expectedEntryHash) {
      return { valid: false, reason: `Audit entry ${i} entryHash mismatch.` };
    }
    prevHash = expectedEntryHash;
  }
  const computedCommitment = sha256Hex(
    `COMMIT_V1|${prevHash}|${expectedAnalysisId}|${expectedManuscriptSha256}|${entries.length}`
  );
  if (String(expectedCommitment || "").toLowerCase() !== computedCommitment) {
    return { valid: false, reason: "auditCommitment disagrees with terminal hash and manifest bindings." };
  }
  return { valid: true };
}

/**
 * Strictly validates EVERY field of an EvidenceAnchor against the server-retrieved manuscript text:
 * - exact documentSha256 match
 * - valid integer offsets [0 <= startOffset < endOffset <= text.length]
 * - exact slice equality: manuscriptText.slice(startOffset, endOffset).trim() === exactQuote
 * - exact SHA-256 of exactQuote matching exactQuoteSha256
 * - recomputed pageNumber matching anchor.pageNumber
 * - recomputed section matching anchor.section
 * - recomputed canonical anchorId matching anchor.anchorId
 */
function validateAnchorAgainstManuscript(anchor, manuscriptText, recomputedManuscriptSha256, sections) {
  if (!anchor || typeof anchor !== "object") {
    return { valid: false, reason: "Anchor is not an object." };
  }
  const docSha = String(anchor.documentSha256 || "").trim().toLowerCase();
  const expectedDocSha = String(recomputedManuscriptSha256 || "").trim().toLowerCase();
  if (!HEX64_REGEX.test(docSha) || docSha !== expectedDocSha) {
    return { valid: false, reason: "Anchor documentSha256 does not match server-recomputed manuscript digest." };
  }

  const startOffset = anchor.startOffset;
  const endOffset = anchor.endOffset;
  if (
    !Number.isInteger(startOffset) ||
    !Number.isInteger(endOffset) ||
    startOffset < 0 ||
    endOffset <= startOffset ||
    endOffset > manuscriptText.length
  ) {
    return { valid: false, reason: `Anchor offsets [${startOffset}, ${endOffset}] are out of manuscript bounds.` };
  }

  const quote = String(anchor.exactQuote || "").trim();
  if (quote.length < 12) {
    return { valid: false, reason: "Anchor exactQuote is too short (<12 chars)." };
  }
  const exactSlice = manuscriptText.slice(startOffset, endOffset).trim();
  if (exactSlice !== quote) {
    return { valid: false, reason: "Anchor exactQuote does not equal exact manuscript slice at [startOffset, endOffset]." };
  }

  const quoteSha = String(anchor.exactQuoteSha256 || "").trim().toLowerCase();
  const recomputedQuoteSha = sha256Hex(quote);
  if (!HEX64_REGEX.test(quoteSha) || quoteSha !== recomputedQuoteSha) {
    return { valid: false, reason: "Anchor exactQuoteSha256 does not match SHA-256(exactQuote)." };
  }

  const expectedPage = resolvePageForOffset(manuscriptText, startOffset);
  if (!Number.isInteger(anchor.pageNumber) || anchor.pageNumber !== expectedPage) {
    return {
      valid: false,
      reason: `Anchor pageNumber (${anchor.pageNumber}) disagrees with recomputed page (${expectedPage}).`,
    };
  }

  const expectedSection = resolveSectionForOffset(sections, startOffset);
  if (String(anchor.section || "").trim() !== expectedSection) {
    return {
      valid: false,
      reason: `Anchor section ('${anchor.section}') disagrees with recomputed section ('${expectedSection}').`,
    };
  }

  const expectedAnchorId = computeCanonicalAnchorId(
    expectedDocSha,
    expectedPage,
    expectedSection,
    startOffset,
    endOffset,
    recomputedQuoteSha
  );
  if (String(anchor.anchorId || "").trim() !== expectedAnchorId) {
    return {
      valid: false,
      reason: `Anchor anchorId ('${anchor.anchorId}') disagrees with recomputed canonical anchorId ('${expectedAnchorId}').`,
    };
  }

  return { valid: true };
}

/**
 * Server-only canonical validator executed strictly BEFORE ECDSA signing and BEFORE any Admin SDK
 * write. Admin SDK bypasses Firestore client rules, so this validator enforces EVERY schema,
 * rubric, provenance, full-field anchor, evidence-state, consent-record, vision-state,
 * digest, audit-chain, and scientific consistency invariant.
 */
function validateCanonicalReviewBeforeSigning({
  reviewDoc,
  job,
  manuscriptText,
  recomputedManuscriptSha256,
  recomputedReplicationCodeSha256,
  recomputedPdfVisionDigestSha256,
  verifiedConsentDigest = "",
  humanAdjudicationVerified = false,
  externalBenchmarkValidated = false,
}) {
  const errors = [];

  if (!reviewDoc || typeof reviewDoc !== "object") {
    return { valid: false, errors: ["Review document payload is missing."] };
  }

  // 1. Identity & schema version
  if (reviewDoc.userId !== job.userId) {
    errors.push("reviewDoc.userId does not match job.userId.");
  }
  if (!Number.isInteger(reviewDoc.schemaVersion) || reviewDoc.schemaVersion < 5 || reviewDoc.schemaVersion > 20) {
    errors.push("schemaVersion must be an integer between 5 and 20.");
  }

  // 2. Reject canned / empty / oversized text fields
  const title = String(reviewDoc.title || "").trim();
  const authors = String(reviewDoc.authors || "").trim();
  if (!title || title.length > 500 || isCannedPlaceholder(title)) {
    errors.push("title is empty, oversized, or a generic placeholder.");
  }
  if (!authors || authors.length > 500 || isCannedPlaceholder(authors)) {
    errors.push("authors is empty, oversized, or a generic placeholder.");
  }
  const sizeLimits = [
    ["abstractSummary", 5000],
    ["formattedDossier", 40000],
    ["coverageDisclosure", 2000],
    ["structuredFindingsJson", 60000],
    ["analysisManifestJson", 8000],
    ["engineManifestJson", 8000],
    ["medicalAuditDossierJson", 60000],
    ["seniorClinicianSummary", 6000],
    ["abstentionSummaryJson", 8000],
    ["readinessSummaryJson", 6000],
    ["auditLogJson", 24000],
    ["refereeCoverageJson", 4000],
    ["personalNotes", 5000],
    ["supplementFileName", 256],
  ];
  for (const [field, maxLen] of sizeLimits) {
    const val = String(reviewDoc[field] ?? "");
    if (val.length > maxLen) {
      errors.push(`${field} exceeds max byte/char limit (${val.length} > ${maxLen}).`);
    }
  }
  if (reviewDoc.supplementSha256 !== undefined && String(reviewDoc.supplementSha256 || "").trim() !== "") {
    if (!HEX64_REGEX.test(String(reviewDoc.supplementSha256 || "").trim())) {
      errors.push("supplementSha256 must be a 64-character hex SHA-256 digest.");
    }
  }
  if (!String(reviewDoc.formattedDossier || "").trim()) {
    errors.push("formattedDossier must be non-empty.");
  }
  if (
    isCannedPlaceholder(reviewDoc.abstractSummary) ||
    isCannedPlaceholder(reviewDoc.blueTeamVerification) ||
    isCannedPlaceholder(reviewDoc.redTeamCritique) ||
    isCannedPlaceholder(reviewDoc.editorNote)
  ) {
    errors.push("Narrative fields contain generic placeholder boilerplate.");
  }

  // 3. Exhaustive reviewMode:refereeDecision:verdict allowlist
  const combo = `${reviewDoc.reviewMode}:${reviewDoc.refereeDecision}:${reviewDoc.verdict}`;
  if (!ALLOWED_MODE_DECISION_VERDICT_REGEX.test(combo)) {
    errors.push(`Invalid reviewMode:refereeDecision:verdict pairing '${combo}'.`);
  }

  // 4. Score ranges & automated screening signal enforcement
  const scoreFields = [
    "methodologyScore",
    "significanceScore",
    "clarityScore",
    "originalityScore",
    "mathRigorScore",
    "reproducibilityScore",
  ];
  const expertGatePassed = Boolean(humanAdjudicationVerified && externalBenchmarkValidated);
  const isUnassessed = reviewDoc.verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT";

  if (!expertGatePassed || isUnassessed) {
    if (reviewDoc.credibilityScore !== 0 || scoreFields.some((f) => reviewDoc[f] !== 0)) {
      errors.push(
        isUnassessed
          ? "Unassessed verdict requires all rubric and composite scores to equal 0."
          : "Automated screening outputs cannot emit calibrated 1..10 rubric scores or a composite credibilityScore (all must equal 0 / SCREENING_SIGNALS_ONLY) without external benchmark validation and human adjudication."
      );
    }
    if (
      reviewDoc.scoreStatus !== undefined &&
      reviewDoc.scoreStatus !== ALLOWED_SCORE_STATUSES.NOT_ASSESSED &&
      reviewDoc.scoreStatus !== ALLOWED_SCORE_STATUSES.SCREENING_SIGNAL
    ) {
      errors.push(
        `Automated screening scoreStatus must be NOT_ASSESSED or SCREENING_SIGNAL (got '${reviewDoc.scoreStatus}').`
      );
    }
    if (reviewDoc.scoreValue !== undefined && reviewDoc.scoreValue !== null) {
      errors.push(`Automated screening scoreValue must be null (got ${reviewDoc.scoreValue}).`);
    }
    if (reviewDoc.compositeScore !== undefined && reviewDoc.compositeScore !== null) {
      errors.push(`Automated screening compositeScore must be null (got ${reviewDoc.compositeScore}).`);
    }
  } else {
    let allIntsInRange = true;
    for (const f of scoreFields) {
      const v = reviewDoc[f];
      if (!Number.isInteger(v) || v < 1 || v > 10) {
        errors.push(`${f} must be an integer in 1..10 (got ${v}).`);
        allIntsInRange = false;
      }
    }
    if (allIntsInRange) {
      const expectedComposite = Math.floor(
        (reviewDoc.methodologyScore * 25 +
          reviewDoc.significanceScore * 20 +
          reviewDoc.clarityScore * 15 +
          reviewDoc.originalityScore * 15 +
          reviewDoc.mathRigorScore * 15 +
          reviewDoc.reproducibilityScore * 10 +
          5) / 10
      );
      if (reviewDoc.credibilityScore !== expectedComposite) {
        errors.push(
          `credibilityScore (${reviewDoc.credibilityScore}) does not match canonical composite (${expectedComposite}).`
        );
      }
      if (reviewDoc.scoreStatus !== undefined && reviewDoc.scoreStatus !== ALLOWED_SCORE_STATUSES.EXPERT_CALIBRATED) {
        errors.push(`Expert-calibrated review must set scoreStatus='EXPERT_CALIBRATED' (got '${reviewDoc.scoreStatus}').`);
      }
      if (reviewDoc.compositeScore !== undefined && reviewDoc.compositeScore !== expectedComposite) {
        errors.push(
          `compositeScore (${reviewDoc.compositeScore}) does not match canonical composite (${expectedComposite}).`
        );
      }
    }
  }
  if (reviewDoc.codeReproducibilityState !== undefined && reviewDoc.codeReproducibilityState !== "") {
    const allowedCodeStates = new Set(Object.values(ALLOWED_CODE_REPRO_STATES));
    if (!allowedCodeStates.has(reviewDoc.codeReproducibilityState)) {
      errors.push(`Invalid codeReproducibilityState '${reviewDoc.codeReproducibilityState}'.`);
    } else if (
      !recomputedReplicationCodeSha256 &&
      reviewDoc.codeReproducibilityState !== ALLOWED_CODE_REPRO_STATES.CODE_NOT_SUPPLIED
    ) {
      errors.push(
        `codeReproducibilityState cannot be '${reviewDoc.codeReproducibilityState}' when no replication code was supplied.`
      );
    }
  }
  if (reviewDoc.engineManifestSha256 !== undefined && reviewDoc.engineManifestSha256 !== "") {
    const manifestSha = String(reviewDoc.engineManifestSha256).trim().toLowerCase();
    if (!HEX64_REGEX.test(manifestSha)) {
      errors.push("engineManifestSha256 must be a 64-character hex SHA-256 digest.");
    } else if (typeof reviewDoc.engineManifestJson === "string" && reviewDoc.engineManifestJson.trim()) {
      const parsedEngineManifest = parseJsonStrict(
        reviewDoc.engineManifestJson,
        "object",
        "engineManifestJson",
        errors
      );
      if (parsedEngineManifest) {
        const recomputedEngineManifest = buildServerEngineManifest(parsedEngineManifest);
        if (recomputedEngineManifest.engineManifestSha256 !== manifestSha) {
          errors.push(
            `engineManifestSha256 (${manifestSha}) disagrees with recomputed engine manifest SHA-256 (${recomputedEngineManifest.engineManifestSha256}).`
          );
        }
      }
    }
  }
  if (!Number.isInteger(reviewDoc.refereeConfidence) || reviewDoc.refereeConfidence < 1 || reviewDoc.refereeConfidence > 5) {
    errors.push("refereeConfidence must be an integer in 1..5.");
  }
  if (!Number.isInteger(reviewDoc.extractionConfidence) || reviewDoc.extractionConfidence < 1 || reviewDoc.extractionConfidence > 5) {
    errors.push("extractionConfidence must be an integer in 1..5.");
  }

  // 5. Validation status & human-gate rules for server-attested records
  const automatedValidationStatuses = new Set([
    "AUTOMATED_SCREENING_ONLY",
    "PROVISIONAL_UNADJUDICATED",
    "UNVERIFIED",
  ]);
  const humanAdjudicatedValidationStatuses = new Set([
    "VERIFIED",
    "ADJUDICATED_WITH_CAVEATS",
  ]);
  const verifiedDecisions = new Set(["VERIFIED_NO_MAJOR_CONCERNS", "VERIFIED_WITH_MINOR_CONCERNS"]);

  if (!humanAdjudicationVerified) {
    if (!automatedValidationStatuses.has(reviewDoc.validationStatus)) {
      errors.push(
        `Automated un-adjudicated output cannot claim validationStatus='${reviewDoc.validationStatus}' (must be AUTOMATED_SCREENING_ONLY, PROVISIONAL_UNADJUDICATED, or UNVERIFIED).`
      );
    }
    if (isUnassessed && reviewDoc.validationStatus !== "UNVERIFIED" && reviewDoc.validationStatus !== "AUTOMATED_SCREENING_ONLY") {
      errors.push(
        `Unassessed output cannot claim validationStatus='${reviewDoc.validationStatus}'.`
      );
    }
    if (verifiedDecisions.has(reviewDoc.refereeDecision)) {
      errors.push(
        `Automated screening cannot emit expert-verified refereeDecision='${reviewDoc.refereeDecision}' without human adjudication.`
      );
    }
  } else {
    if (!humanAdjudicatedValidationStatuses.has(reviewDoc.validationStatus) && !automatedValidationStatuses.has(reviewDoc.validationStatus)) {
      errors.push(
        `Human-adjudicated review has unrecognized validationStatus='${reviewDoc.validationStatus}'.`
      );
    }
    if (reviewDoc.validationStatus === "VERIFIED" && !verifiedDecisions.has(reviewDoc.refereeDecision)) {
      errors.push(
        `validationStatus=VERIFIED is incompatible with refereeDecision='${reviewDoc.refereeDecision}'.`
      );
    }
    if (reviewDoc.validationStatus === "VERIFIED" && !expertGatePassed) {
      errors.push(
        "validationStatus=VERIFIED requires both humanAdjudicationVerified and server-verified external benchmark validation."
      );
    }
  }

  // 6. Parse and validate structured JSON metadata payloads
  const findings = parseJsonStrict(reviewDoc.structuredFindingsJson, "array", "structuredFindingsJson", errors);
  const manifest = parseJsonStrict(reviewDoc.analysisManifestJson, "object", "analysisManifestJson", errors);
  const abstention = parseJsonStrict(reviewDoc.abstentionSummaryJson, "object", "abstentionSummaryJson", errors);
  const readiness = parseJsonStrict(reviewDoc.readinessSummaryJson, "object", "readinessSummaryJson", errors);
  const coverage = parseJsonStrict(reviewDoc.refereeCoverageJson, "object", "refereeCoverageJson", errors);
  const auditEntries = parseJsonStrict(reviewDoc.auditLogJson, "array", "auditLogJson", errors);

  // 7. Findings ledger: strict evidenceState enforcement + full-field anchor validation + statistical screen semantics
  if (findings) {
    if (findings.length === 0) {
      errors.push("Attested review cannot have an empty structuredFindingsJson ledger.");
    }
    const sourceText = String(manuscriptText || "");
    const sections = detectSections(sourceText);

    for (let i = 0; i < findings.length; i++) {
      const f = findings[i];
      if (!f || typeof f !== "object" || !String(f.id || "").trim() || !String(f.title || "").trim()) {
        errors.push(`Finding at index ${i} is missing id or title.`);
        continue;
      }
      const evidenceState = String(f.evidenceState || "").trim();
      if (!ALLOWED_EVIDENCE_STATES.has(evidenceState)) {
        errors.push(`Finding '${f.id}' has invalid or missing evidenceState '${evidenceState}'.`);
      } else if (!expertGatePassed && !AUTOMATED_ONLY_EVIDENCE_STATES.has(evidenceState)) {
        errors.push(`Finding '${f.id}' cannot claim evidenceState='${evidenceState}' from automated screening.`);
      }
      if (!expertGatePassed && f.status === "VERIFIED") {
        errors.push(`Finding '${f.id}' cannot emit status='VERIFIED' from automated screening without human adjudication.`);
      }

      if (evidenceState === EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED && f.screenType !== undefined) {
        if (f.screenType !== "ARITHMETIC_CONSISTENCY_SCREEN") {
          errors.push(`Arithmetic finding '${f.id}' must use screenType='ARITHMETIC_CONSISTENCY_SCREEN'.`);
        }
        if (!Array.isArray(f.assumptions) || f.assumptions.length === 0) {
          errors.push(`Arithmetic finding '${f.id}' must declare non-empty statistical assumptions.`);
        }
        if (
          (f.severity === "CRITICAL" || f.severity === "MAJOR" || f.outcome === "INDETERMINATE") &&
          f.humanReviewRequired !== true
        ) {
          errors.push(`Arithmetic finding '${f.id}' (${f.severity}/${f.outcome}) must set humanReviewRequired=true.`);
        }
      }

      const anchors = Array.isArray(f.supportingEvidence) ? f.supportingEvidence : [];
      if (evidenceState !== EVIDENCE_STATES.UNVERIFIED && anchors.length === 0) {
        errors.push(`Anchored finding '${f.id}' (${evidenceState}) lacks supportingEvidence anchors.`);
        continue;
      }
      for (let aIdx = 0; aIdx < anchors.length; aIdx++) {
        const anchorCheck = validateAnchorAgainstManuscript(
          anchors[aIdx],
          sourceText,
          recomputedManuscriptSha256,
          sections
        );
        if (!anchorCheck.valid) {
          errors.push(`Finding '${f.id}' anchor[${aIdx}] failed validation: ${anchorCheck.reason}`);
        }
      }
    }
  }

  // 8. Readiness, PDF vision state, abstention, and coverage consistency
  const hasVerifiedVision = HEX64_REGEX.test(String(recomputedPdfVisionDigestSha256 || ""));
  if (readiness) {
    const readinessCode = String(readiness.readiness || "");
    const blockingReadiness = new Set(["INCOMPLETE", "EXTRACTION_FAILURE", "UNSUPPORTED_FORMAT"]);
    if (blockingReadiness.has(readinessCode) && verifiedDecisions.has(reviewDoc.refereeDecision)) {
      errors.push(`Cannot emit verified refereeDecision '${reviewDoc.refereeDecision}' when readiness='${readinessCode}'.`);
    }
    if (blockingReadiness.has(readinessCode) && reviewDoc.validationStatus === "VERIFIED") {
      errors.push(`Cannot emit validationStatus=VERIFIED when readiness='${readinessCode}'.`);
    }
    if (!hasVerifiedVision && (readiness.visionDigestVerified === true || readiness.visionPagesBound === true)) {
      errors.push("Readiness cannot claim visionDigestVerified=true or visionPagesBound=true when no PDF vision manifest was verified.");
    }
    const expectedVisionState = hasVerifiedVision
      ? VISION_VERIFICATION_STATES.SUPPLIED_AND_VERIFIED
      : VISION_VERIFICATION_STATES.NOT_SUPPLIED;
    if (readiness.visionVerificationState && readiness.visionVerificationState !== expectedVisionState) {
      errors.push(`Readiness visionVerificationState ('${readiness.visionVerificationState}') disagrees with server vision state ('${expectedVisionState}').`);
    }
  }
  if (abstention) {
    if (abstention.shouldAbstainFromVerifiedVerdict === true && verifiedDecisions.has(reviewDoc.refereeDecision)) {
      errors.push("Abstention gate active (shouldAbstainFromVerifiedVerdict=true) contradicts verified refereeDecision.");
    }
    if (abstention.shouldAbstainFromVerifiedVerdict === true && reviewDoc.validationStatus === "VERIFIED") {
      errors.push("Abstention gate active contradicts validationStatus=VERIFIED.");
    }
  }
  if (coverage) {
    const label = String(coverage.standardizedLabel || "");
    const omittedVisual = Number(
      coverage.visualAndSupplementaryCoverage?.totalOmittedVisualAndSupplementaryItems || 0
    );
    const hasCap =
      Boolean(coverage.extractionCapApplied) ||
      Boolean(coverage.claimCapApplied) ||
      Number(coverage.pagesOmitted || 0) > 0 ||
      Number(coverage.claimsSkipped || 0) > 0 ||
      omittedVisual > 0;
    if (hasCap && /complete/i.test(label) && !/completeness\s+withheld/i.test(label)) {
      errors.push("Coverage label cannot claim 'Complete' when extraction/claim caps, omitted pages, or omitted visual/supplementary items exist.");
    }
    if (omittedVisual > 0 && coverage.completenessAbstentionRequired !== true) {
      errors.push("Coverage must set completenessAbstentionRequired=true whenever visual or supplementary items are omitted.");
    }
    if (!hasVerifiedVision && coverage.pdfPagesAnalyzed !== null && coverage.pdfPagesAnalyzed !== undefined) {
      errors.push("Coverage pdfPagesAnalyzed must be null when no PDF vision manifest was supplied.");
    }
  }

  // 9. Exact digest, checksum, and cryptographic consent verification equality
  const expectedFindingsChecksum = sha256Hex(String(reviewDoc.structuredFindingsJson || "").trim());
  if (String(reviewDoc.findingsChecksum || "").toLowerCase() !== expectedFindingsChecksum) {
    errors.push("findingsChecksum does not match SHA-256 of structuredFindingsJson.");
  }
  const expectedNarrativeChecksum = computeNarrativeChecksum({
    abstractSummary: reviewDoc.abstractSummary,
    blueTeamVerification: reviewDoc.blueTeamVerification,
    redTeamCritique: reviewDoc.redTeamCritique,
    mathAuditReport: reviewDoc.mathAuditReport,
    editorNote: reviewDoc.editorNote,
  });
  if (String(reviewDoc.narrativeChecksum || "").toLowerCase() !== expectedNarrativeChecksum) {
    errors.push("narrativeChecksum does not match canonical hash of narrative fields.");
  }

  if (manifest) {
    if (String(manifest.manuscriptSha256 || "").toLowerCase() !== String(recomputedManuscriptSha256 || "").toLowerCase()) {
      errors.push("Manifest manuscriptSha256 disagrees with server-recomputed manuscript digest.");
    }
    if (
      recomputedReplicationCodeSha256 &&
      String(manifest.replicationCodeSha256 || "").toLowerCase() !== String(recomputedReplicationCodeSha256).toLowerCase()
    ) {
      errors.push("Manifest replicationCodeSha256 disagrees with server-recomputed replication code digest.");
    }
    if (
      recomputedPdfVisionDigestSha256 &&
      String(manifest.pdfVisionDigest || "").toLowerCase() !== String(recomputedPdfVisionDigestSha256).toLowerCase()
    ) {
      errors.push("Manifest pdfVisionDigest disagrees with server-recomputed PDF vision digest.");
    }
    if (manifest.consentVerified !== true) {
      errors.push("Manifest consentVerified must be true for attested server execution.");
    }
    const expectedConsentDigest = String(verifiedConsentDigest || "").trim().toLowerCase();
    if (!HEX64_REGEX.test(expectedConsentDigest)) {
      errors.push("Server-verified canonical consent digest is required before marking consentVerified=true.");
    } else if (
      String(manifest.consentDigestAtApproval || "").toLowerCase() !== expectedConsentDigest ||
      String(job.consentDigestAtApproval || "").toLowerCase() !== expectedConsentDigest
    ) {
      errors.push("Manifest or job consentDigestAtApproval does not match server-recomputed canonical consent digest.");
    }
    if (String(manifest.consentRecordPath || "") !== String(job.consentRecordPath || "")) {
      errors.push("Manifest consentRecordPath does not match job.consentRecordPath.");
    }
    if (manifest.consentReviewMode && String(manifest.consentReviewMode) !== String(job.reviewMode || "")) {
      errors.push("Manifest consentReviewMode does not match job.reviewMode.");
    }
    if (reviewDoc.scoreStatus === ALLOWED_SCORE_STATUSES.EXPERT_CALIBRATED) {
      if (
        !String(manifest.benchmarkValidationId || "").trim() ||
        !HEX64_REGEX.test(String(manifest.benchmarkReportSha256 || "").trim())
      ) {
        errors.push(
          "EXPERT_CALIBRATED review must bind both benchmarkValidationId and benchmarkReportSha256 in analysisManifestJson."
        );
      }
    }
    if (auditEntries) {
      const chainResult = verifyServerAuditChain(
        auditEntries,
        reviewDoc.auditCommitment,
        String(manifest.analysisId || ""),
        String(recomputedManuscriptSha256 || "").toLowerCase()
      );
      if (!chainResult.valid) {
        errors.push(`Audit chain verification failed: ${chainResult.reason}`);
      }
    }
  }

  // 10. Validate bounded medical & psychiatry audit dossier invariants when present
  if (typeof reviewDoc.medicalAuditDossierJson === "string" && reviewDoc.medicalAuditDossierJson.trim()) {
    const medicalDossier = parseJsonStrict(
      reviewDoc.medicalAuditDossierJson,
      "object",
      "medicalAuditDossierJson",
      errors
    );
    if (medicalDossier) {
      const psyAudit = medicalDossier.psychiatryAudit;
      if (psyAudit && Array.isArray(psyAudit.propositions)) {
        const contradicted = psyAudit.propositions.filter(
          (p) => p && p.status === PROPOSITION_STATUSES.CONTRADICTED
        ).length;
        if (
          psyAudit.conflictingPropositionsCount !== undefined &&
          Number(psyAudit.conflictingPropositionsCount) !== contradicted
        ) {
          errors.push(
            `psychiatryAudit.conflictingPropositionsCount (${psyAudit.conflictingPropositionsCount}) disagrees with actual CONTRADICTED proposition count (${contradicted}).`
          );
        }
        for (const prop of psyAudit.propositions) {
          if (
            prop &&
            prop.status === PROPOSITION_STATUSES.REPORTED &&
            (!Array.isArray(prop.sourceAnchors) || prop.sourceAnchors.length === 0)
          ) {
            errors.push(
              `Psychiatry proposition '${prop.id || prop.label || "unknown"}' marked REPORTED without sourceAnchors.`
            );
          }
        }
      }

      const rob = medicalDossier.riskOfBiasProfile;
      if (rob) {
        if (rob.humanConfirmationRequired !== true) {
          errors.push("riskOfBiasProfile.humanConfirmationRequired must be true.");
        }
        const domains = rob.frameworkAdapterResult?.officialDomains;
        if (Array.isArray(domains)) {
          for (const dom of domains) {
            if (!dom || typeof dom !== "object") continue;
            const criteria = Array.isArray(dom.signalingCriteria) ? dom.signalingCriteria : [];
            const hasMissingInfo = criteria.some((c) => c && c.judgment === ROB_JUDGMENTS.NO_INFORMATION);
            if (dom.domainJudgment === ROB_JUDGMENTS.LOW_RISK && hasMissingInfo) {
              errors.push(
                `RoB domain '${dom.domainId || dom.domainTitle}' cannot claim LOW_RISK while criteria have NO_INFORMATION.`
              );
            }
          }
        }
      }

      const appEval = medicalDossier.clinicalApplicability;
      if (
        appEval &&
        appEval.category === "DIRECTLY_APPLICABLE" &&
        appEval.humanTransportabilityApproved !== true
      ) {
        errors.push(
          "clinicalApplicability.category cannot claim DIRECTLY_APPLICABLE without humanTransportabilityApproved=true."
        );
      }
    }
  }

  return { valid: errors.length === 0, errors };
}

module.exports = {
  validateCanonicalReviewBeforeSigning,
  validateAnchorAgainstManuscript,
  verifyServerAuditChain,
  ALLOWED_MODE_DECISION_VERDICT_REGEX,
  isCannedPlaceholder,
};
