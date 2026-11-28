"use strict";

const { sha256Hex, computeNarrativeChecksum } = require("./attestationSigner");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;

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
 * Server-only canonical validator executed strictly BEFORE ECDSA signing and BEFORE any Admin SDK
 * write. Admin SDK bypasses Firestore client rules, so this validator enforces EVERY schema,
 * rubric, provenance, anchor, digest, audit-chain, and scientific consistency invariant.
 */
function validateCanonicalReviewBeforeSigning({
  reviewDoc,
  job,
  manuscriptText,
  recomputedManuscriptSha256,
  recomputedReplicationCodeSha256,
  recomputedPdfVisionDigestSha256,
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
    ["abstentionSummaryJson", 8000],
    ["readinessSummaryJson", 6000],
    ["auditLogJson", 24000],
    ["refereeCoverageJson", 4000],
    ["personalNotes", 5000],
  ];
  for (const [field, maxLen] of sizeLimits) {
    const val = String(reviewDoc[field] ?? "");
    if (val.length > maxLen) {
      errors.push(`${field} exceeds max byte/char limit (${val.length} > ${maxLen}).`);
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

  // 4. Score ranges & exact composite recomputation
  const scoreFields = [
    "methodologyScore",
    "significanceScore",
    "clarityScore",
    "originalityScore",
    "mathRigorScore",
    "reproducibilityScore",
  ];
  const isUnassessed = reviewDoc.verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT";
  if (isUnassessed) {
    if (reviewDoc.credibilityScore !== 0 || scoreFields.some((f) => reviewDoc[f] !== 0)) {
      errors.push("Unassessed verdict requires all rubric and composite scores to equal 0.");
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
    }
  }
  if (!Number.isInteger(reviewDoc.refereeConfidence) || reviewDoc.refereeConfidence < 1 || reviewDoc.refereeConfidence > 5) {
    errors.push("refereeConfidence must be an integer in 1..5.");
  }
  if (!Number.isInteger(reviewDoc.extractionConfidence) || reviewDoc.extractionConfidence < 1 || reviewDoc.extractionConfidence > 5) {
    errors.push("extractionConfidence must be an integer in 1..5.");
  }

  // 5. Validation status rules for server-attested records
  const allowedAttestedStatuses = new Set(["VERIFIED", "ADJUDICATED_WITH_CAVEATS"]);
  if (!allowedAttestedStatuses.has(reviewDoc.validationStatus)) {
    errors.push(`Server-attested review validationStatus must be VERIFIED or ADJUDICATED_WITH_CAVEATS (got '${reviewDoc.validationStatus}').`);
  }
  const verifiedDecisions = new Set(["VERIFIED_NO_MAJOR_CONCERNS", "VERIFIED_WITH_MINOR_CONCERNS"]);
  if (reviewDoc.validationStatus === "VERIFIED" && !verifiedDecisions.has(reviewDoc.refereeDecision)) {
    errors.push(`validationStatus=VERIFIED is incompatible with refereeDecision='${reviewDoc.refereeDecision}'.`);
  }

  // 6. Parse and validate structured JSON metadata payloads
  const findings = parseJsonStrict(reviewDoc.structuredFindingsJson, "array", "structuredFindingsJson", errors);
  const manifest = parseJsonStrict(reviewDoc.analysisManifestJson, "object", "analysisManifestJson", errors);
  const abstention = parseJsonStrict(reviewDoc.abstentionSummaryJson, "object", "abstentionSummaryJson", errors);
  const readiness = parseJsonStrict(reviewDoc.readinessSummaryJson, "object", "readinessSummaryJson", errors);
  const coverage = parseJsonStrict(reviewDoc.refereeCoverageJson, "object", "refereeCoverageJson", errors);
  const auditEntries = parseJsonStrict(reviewDoc.auditLogJson, "array", "auditLogJson", errors);

  // 7. Findings ledger & verbatim source-anchor verification against retrieved manuscriptText
  if (findings) {
    if (findings.length === 0) {
      errors.push("Attested review cannot have an empty structuredFindingsJson ledger.");
    }
    const verifiedFindings = findings.filter((f) => f && f.status === "VERIFIED");
    if (reviewDoc.validationStatus === "VERIFIED" && verifiedFindings.length === 0) {
      errors.push("validationStatus=VERIFIED requires at least one source-anchored VERIFIED finding.");
    }
    const sourceText = String(manuscriptText || "");
    for (let i = 0; i < findings.length; i++) {
      const f = findings[i];
      if (!f || typeof f !== "object" || !String(f.id || "").trim() || !String(f.title || "").trim()) {
        errors.push(`Finding at index ${i} is missing id or title.`);
        continue;
      }
      if (f.status === "VERIFIED") {
        const anchors = Array.isArray(f.supportingEvidence) ? f.supportingEvidence : [];
        if (anchors.length === 0) {
          errors.push(`VERIFIED finding '${f.id}' lacks supportingEvidence anchors.`);
          continue;
        }
        const hasAuthenticAnchor = anchors.some((a) => {
          if (!a || typeof a !== "object") return false;
          const quote = String(a.exactQuote || "").trim();
          const quoteSha = String(a.exactQuoteSha256 || a.sourceChecksum || "").trim().toLowerCase();
          if (quote.length < 12 || !HEX64_REGEX.test(quoteSha)) return false;
          if (sha256Hex(quote) !== quoteSha) return false;
          if (typeof a.startOffset === "number" && typeof a.endOffset === "number" && a.endOffset > a.startOffset) {
            const slice = sourceText.slice(a.startOffset, a.endOffset).trim();
            if (slice === quote) return true;
          }
          return sourceText.includes(quote);
        });
        if (!hasAuthenticAnchor) {
          errors.push(`VERIFIED finding '${f.id}' has no verbatim source anchor matching retrieved manuscript.`);
        }
      }
    }
  }

  // 8. Readiness, abstention, and coverage consistency
  if (readiness) {
    const readinessCode = String(readiness.readiness || "");
    const blockingReadiness = new Set(["INCOMPLETE", "EXTRACTION_FAILURE", "UNSUPPORTED_FORMAT"]);
    if (blockingReadiness.has(readinessCode) && verifiedDecisions.has(reviewDoc.refereeDecision)) {
      errors.push(`Cannot emit verified refereeDecision '${reviewDoc.refereeDecision}' when readiness='${readinessCode}'.`);
    }
    if (blockingReadiness.has(readinessCode) && reviewDoc.validationStatus === "VERIFIED") {
      errors.push(`Cannot emit validationStatus=VERIFIED when readiness='${readinessCode}'.`);
    }
    if (readiness.methodsPresent !== true || readiness.resultsPresent !== true) {
      if (verifiedDecisions.has(reviewDoc.refereeDecision)) {
        errors.push("Verified refereeDecision requires both methodsPresent=true and resultsPresent=true.");
      }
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
    const hasCap =
      Boolean(coverage.extractionCapApplied) ||
      Boolean(coverage.claimCapApplied) ||
      Number(coverage.pagesOmitted || 0) > 0 ||
      Number(coverage.claimsSkipped || 0) > 0;
    if (hasCap && /complete/i.test(label)) {
      errors.push("Coverage label cannot claim 'Complete' when extraction/claim caps or omitted pages exist.");
    }
  }

  // 9. Exact digest & checksum equality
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
    if (String(manifest.consentDigestAtApproval || "").toLowerCase() !== String(job.consentDigestAtApproval || "").toLowerCase()) {
      errors.push("Manifest consentDigestAtApproval does not match job.consentDigestAtApproval.");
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

  return { valid: errors.length === 0, errors };
}

module.exports = {
  validateCanonicalReviewBeforeSigning,
  verifyServerAuditChain,
  ALLOWED_MODE_DECISION_VERDICT_REGEX,
  isCannedPlaceholder,
};
