"use strict";

const {
  sha256Hex,
  computeNarrativeChecksum,
  signAttestation,
} = require("./attestationSigner");
const {
  validateCanonicalReviewBeforeSigning,
} = require("./canonicalReviewValidator");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;

function makeAdjudicationError(code, detail) {
  const err = new Error(detail ? `${code}: ${detail}` : code);
  err.code = code;
  return err;
}

/**
 * Matches Android `HumanAdjudicationWorkflowEngine.computeHumanAttestationHash` byte-for-byte.
 */
function computeHumanAttestationHash({
  findingId,
  primaryReviewerId,
  secondReviewerId = "",
  rationale,
  approvedAtMs,
  revisionVersion,
  priorVersionHash,
}) {
  const payload = [
    "paper_critic_human_attestation_v1",
    `findingId=${findingId}`,
    `primaryReviewerId=${primaryReviewerId}`,
    `secondReviewerId=${secondReviewerId || ""}`,
    `revisionVersion=${revisionVersion}`,
    `priorVersionHash=${priorVersionHash}`,
    `approvedAtMs=${approvedAtMs}`,
    `rationale=${String(rationale || "").trim()}`,
  ].join("\n");
  return sha256Hex(payload);
}

function validateVerifiedReviewerDoc(reviewerDoc, reviewerUid, roleLabel) {
  if (!reviewerDoc || typeof reviewerDoc !== "object") {
    throw makeAdjudicationError(
      "REVIEWER_NOT_REGISTERED",
      `${roleLabel} (${reviewerUid}) does not have a server-verified expert_reviewers credential record`
    );
  }
  if (reviewerDoc.qualificationsVerified !== true) {
    throw makeAdjudicationError(
      "REVIEWER_UNQUALIFIED",
      `${roleLabel} (${reviewerUid}) qualificationsVerified is not true`
    );
  }
  if (reviewerDoc.conflictOfInterestDeclared !== true || reviewerDoc.hasDisqualifyingConflictOfInterest === true) {
    throw makeAdjudicationError(
      "REVIEWER_COI_DISQUALIFIED",
      `${roleLabel} (${reviewerUid}) lacks a clean conflict-of-interest declaration`
    );
  }
  if (!String(reviewerDoc.specialty || "").trim() || !String(reviewerDoc.coiDisclosureStatement || "").trim()) {
    throw makeAdjudicationError(
      "REVIEWER_CREDENTIAL_INCOMPLETE",
      `${roleLabel} (${reviewerUid}) is missing specialty or coiDisclosureStatement`
    );
  }
}

/**
 * Server-enforced human adjudication service:
 * - Verifies registered expert credentials in `expert_reviewers/{uid}` (not editable by clients).
 * - Enforces reviewer independence (`primaryReviewerUid !== secondaryReviewerUid` and neither equals `userId`).
 * - Enforces double-review quorum, COI declaration, and rationale length.
 * - Writes an immutable `users/{userId}/reviews/{reviewId}/human_adjudications/{adjudicationId}` record.
 * - Mints a new immutable review version (`${reviewId}_v${nextRevision}`) without mutating the prior review in place,
 *   promotes the adjudicated finding to `HUMAN_CONFIRMED`, and signs a fresh ECDSA attestation.
 */
async function submitServerHumanAdjudication({
  store,
  userId,
  reviewId,
  adjudicationId,
  findingId,
  primaryReviewerUid,
  secondaryReviewerUid,
  primaryApproved = true,
  secondApproved = true,
  disagreementResolved = true,
  humanRationale,
  rationale,
  requireDoubleReview = true,
  calibratedScores = null,
  externalBenchmarkValidated = false,
  manuscriptText = "",
  signerConfig,
  signAttestationFn = signAttestation,
  nowMs = Date.now(),
}) {
  const cleanUserId = String(userId || "").trim();
  const cleanReviewId = String(reviewId || "").trim();
  const cleanFindingId = String(findingId || "").trim();
  const cleanPrimaryUid = String(primaryReviewerUid || "").trim();
  const cleanSecondUid = String(secondaryReviewerUid || "").trim();
  const cleanRationale = String(humanRationale || rationale || "").trim();

  if (!cleanUserId || !cleanReviewId || !cleanFindingId || !cleanPrimaryUid) {
    throw makeAdjudicationError("INVALID_ADJUDICATION_REQUEST", "Missing userId, reviewId, findingId, or primaryReviewerUid");
  }
  if (requireDoubleReview && !cleanSecondUid) {
    throw makeAdjudicationError("DOUBLE_REVIEW_REQUIRED", "Restricted clinical/publication adjudication requires two independent reviewers");
  }
  if (cleanSecondUid && cleanPrimaryUid === cleanSecondUid) {
    throw makeAdjudicationError("REVIEWER_INDEPENDENCE_VIOLATION", "Primary and secondary reviewers must be distinct individuals");
  }
  if (cleanPrimaryUid === cleanUserId || (cleanSecondUid && cleanSecondUid === cleanUserId)) {
    throw makeAdjudicationError("REVIEWER_INDEPENDENCE_VIOLATION", "Manuscript owner cannot self-adjudicate findings to HUMAN_CONFIRMED");
  }
  if (primaryApproved !== true || (requireDoubleReview && (secondApproved !== true || disagreementResolved !== true))) {
    throw makeAdjudicationError("QUORUM_NOT_MET", "Both reviewers must approve and resolve any disagreement before promoting to HUMAN_CONFIRMED");
  }
  if (cleanRationale.length < 20) {
    throw makeAdjudicationError("INSUFFICIENT_RATIONALE", "Human adjudication rationale must be at least 20 characters");
  }
  if (
    !signerConfig ||
    typeof signerConfig.privateKeyPem !== "string" ||
    !signerConfig.privateKeyPem.includes("PRIVATE KEY")
  ) {
    throw makeAdjudicationError("ATTESTATION_KEY_UNCONFIGURED", "Server attestation private key is required");
  }

  return store.runTransaction(async (tx) => {
    const primaryDoc = await tx.get(`expert_reviewers/${cleanPrimaryUid}`);
    validateVerifiedReviewerDoc(primaryDoc, cleanPrimaryUid, "Primary reviewer");

    let secondDoc = null;
    if (cleanSecondUid) {
      secondDoc = await tx.get(`expert_reviewers/${cleanSecondUid}`);
      validateVerifiedReviewerDoc(secondDoc, cleanSecondUid, "Secondary reviewer");
    }

    const reviewPath = `users/${cleanUserId}/reviews/${cleanReviewId}`;
    const priorReview = await tx.get(reviewPath);
    if (!priorReview || priorReview.userId !== cleanUserId) {
      throw makeAdjudicationError("REVIEW_NOT_FOUND", `Review ${reviewPath} not found`);
    }

    let findings;
    try {
      findings = JSON.parse(String(priorReview.structuredFindingsJson || "[]"));
    } catch {
      throw makeAdjudicationError("CORRUPT_FINDINGS_LEDGER", "Existing review structuredFindingsJson is invalid JSON");
    }
    const targetIdx = Array.isArray(findings) ? findings.findIndex((f) => f && f.id === cleanFindingId) : -1;
    if (targetIdx < 0) {
      throw makeAdjudicationError("FINDING_NOT_FOUND", `Finding '${cleanFindingId}' not found in review '${cleanReviewId}'`);
    }

    const nextRevisionNumber = Number(priorReview.revisionNumber || 1) + 1;
    const priorAttestationSha256 = priorReview.serverAttestationJson
      ? sha256Hex(String(priorReview.serverAttestationJson))
      : sha256Hex(String(priorReview.auditCommitment || cleanReviewId));

    const humanAttestationSha256 = computeHumanAttestationHash({
      findingId: cleanFindingId,
      primaryReviewerId: cleanPrimaryUid,
      secondReviewerId: cleanSecondUid,
      rationale: cleanRationale,
      approvedAtMs: nowMs,
      revisionVersion: nextRevisionNumber,
      priorVersionHash: priorAttestationSha256,
    });

    const resolvedAdjudicationId =
      String(adjudicationId || "").trim() || `adj_${cleanFindingId}_v${nextRevisionNumber}`;
    const adjudicationPath = `${reviewPath}/human_adjudications/${resolvedAdjudicationId}`;

    const adjudicationRecord = {
      adjudicationId: resolvedAdjudicationId,
      userId: cleanUserId,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      primaryReviewerUid: cleanPrimaryUid,
      primaryReviewerSpecialty: String(primaryDoc.specialty),
      primaryReviewerCoiStatement: String(primaryDoc.coiDisclosureStatement),
      secondaryReviewerUid: cleanSecondUid || null,
      secondaryReviewerSpecialty: secondDoc ? String(secondDoc.specialty) : null,
      secondaryReviewerCoiStatement: secondDoc ? String(secondDoc.coiDisclosureStatement) : null,
      primaryApproved: true,
      secondApproved: Boolean(cleanSecondUid ? secondApproved : false),
      disagreementResolved: Boolean(disagreementResolved),
      humanRationale: cleanRationale,
      approvedAtMs: nowMs,
      revisionVersion: nextRevisionNumber,
      priorVersionHash: priorAttestationSha256,
      humanAttestationSha256,
      serverVerifiedRecord: true,
      createdAt: new Date(nowMs),
    };

    const updatedFindings = findings.map((f, idx) =>
      idx === targetIdx
        ? {
            ...f,
            evidenceState: "HUMAN_CONFIRMED",
            humanReviewRequired: false,
            humanAdjudicationId: resolvedAdjudicationId,
            humanAttestationSha256,
            verificationNotes: `HUMAN_CONFIRMED (v${nextRevisionNumber}, attestation=${humanAttestationSha256.slice(0, 16)}): ${cleanRationale}`,
          }
        : f
    );

    const updatedFindingsJson = JSON.stringify(updatedFindings);
    const updatedFindingsChecksum = sha256Hex(updatedFindingsJson.trim());
    const newReviewId = `${cleanReviewId.replace(/_v\d+$/, "")}_v${nextRevisionNumber}`;
    const newReviewPath = `users/${cleanUserId}/reviews/${newReviewId}`;

    const manifestObj = JSON.parse(String(priorReview.analysisManifestJson || "{}"));
    const manuscriptSha256 = String(manifestObj.manuscriptSha256 || "").toLowerCase();
    const lineageCommitment = HEX64_REGEX.test(manuscriptSha256)
      ? sha256Hex(
          `LINEAGE_V1|${cleanUserId}|${cleanReviewId}|${newReviewId}|${nextRevisionNumber}|${priorAttestationSha256}|${manuscriptSha256}`
        )
      : "";

    const expertGatePassed = Boolean(externalBenchmarkValidated === true && calibratedScores);
    let scoreStatus = priorReview.scoreStatus || "SCREENING_SIGNAL";
    let scoreValue = null;
    let compositeScore = null;
    let methodologyScore = 0;
    let significanceScore = 0;
    let clarityScore = 0;
    let originalityScore = 0;
    let mathRigorScore = 0;
    let reproducibilityScore = 0;
    let credibilityScore = 0;

    if (expertGatePassed) {
      methodologyScore = Number(calibratedScores.methodologyScore);
      significanceScore = Number(calibratedScores.significanceScore);
      clarityScore = Number(calibratedScores.clarityScore);
      originalityScore = Number(calibratedScores.originalityScore);
      mathRigorScore = Number(calibratedScores.mathRigorScore);
      reproducibilityScore = Number(calibratedScores.reproducibilityScore);
      compositeScore = Math.floor(
        (methodologyScore * 25 +
          significanceScore * 20 +
          clarityScore * 15 +
          originalityScore * 15 +
          mathRigorScore * 15 +
          reproducibilityScore * 10 +
          5) / 10
      );
      credibilityScore = compositeScore;
      scoreValue = compositeScore;
      scoreStatus = "EXPERT_CALIBRATED";
    }

    const updatedManifestJson = JSON.stringify({
      ...manifestObj,
      humanAdjudicationVerified: true,
      humanAdjudicationRecordPath: adjudicationPath,
      humanAttestationSha256,
      externallyValidated: Boolean(externalBenchmarkValidated),
      scoringStatus: scoreStatus,
      revisionNumber: nextRevisionNumber,
      supersedesReviewId: cleanReviewId,
      priorAttestationSha256,
      lineageCommitment,
    });

    const narrativeChecksum = computeNarrativeChecksum({
      abstractSummary: priorReview.abstractSummary,
      blueTeamVerification: priorReview.blueTeamVerification,
      redTeamCritique: priorReview.redTeamCritique,
      mathAuditReport: priorReview.mathAuditReport,
      editorNote: priorReview.editorNote,
    });

    const candidateNewReview = {
      ...priorReview,
      credibilityScore,
      methodologyScore,
      significanceScore,
      clarityScore,
      originalityScore,
      mathRigorScore,
      reproducibilityScore,
      scoreStatus,
      scoreValue,
      compositeScore,
      structuredFindingsJson: updatedFindingsJson,
      findingsChecksum: updatedFindingsChecksum,
      narrativeChecksum,
      analysisManifestJson: updatedManifestJson,
      revisionNumber: nextRevisionNumber,
      supersedesReviewId: cleanReviewId,
      priorAttestationSha256,
      lineageCommitment,
      updatedAt: new Date(nowMs),
    };

    if (manuscriptText && HEX64_REGEX.test(manuscriptSha256)) {
      const validation = validateCanonicalReviewBeforeSigning({
        reviewDoc: candidateNewReview,
        job: {
          userId: cleanUserId,
          reviewMode: priorReview.reviewMode,
          consentRecordPath: manifestObj.consentRecordPath || "",
          consentDigestAtApproval: manifestObj.consentDigestAtApproval || "",
        },
        manuscriptText,
        recomputedManuscriptSha256: manuscriptSha256,
        recomputedReplicationCodeSha256: String(manifestObj.replicationCodeSha256 || ""),
        recomputedPdfVisionDigestSha256: String(manifestObj.pdfVisionDigest || ""),
        verifiedConsentDigest: String(manifestObj.consentDigestAtApproval || ""),
        humanAdjudicationVerified: true,
        externalBenchmarkValidated: Boolean(externalBenchmarkValidated),
      });
      if (!validation.valid) {
        throw makeAdjudicationError("CANONICAL_VALIDATION_FAILED", validation.errors.join(" | "));
      }
    }

    const attestation = signAttestationFn(
      {
        issuer: signerConfig.issuer || "paper-critic-backend",
        keyId: signerConfig.keyId || "pc-attest-2026-p256-v1",
        ownerUid: cleanUserId,
        jobId: String(manifestObj.jobId || cleanReviewId.replace(/^rev_/, "")),
        analysisId: String(manifestObj.analysisId || `srv-${cleanReviewId}`),
        manuscriptSha256,
        replicationCodeSha256: String(manifestObj.replicationCodeSha256 || ""),
        pdfVisionDigestSha256: String(manifestObj.pdfVisionDigest || ""),
        auditCommitment: String(priorReview.auditCommitment || ""),
        findingsChecksum: updatedFindingsChecksum,
        narrativeChecksum,
        refereeDecision: String(priorReview.refereeDecision || ""),
        verdict: String(priorReview.verdict || ""),
        validationStatus: String(priorReview.validationStatus || "ADJUDICATED_WITH_CAVEATS"),
        schemaVersion: Number(priorReview.schemaVersion || 5),
        attestedAtMs: nowMs,
        expiresAtMs: nowMs + Number(signerConfig.ttlMs || 30 * 24 * 60 * 60 * 1000),
      },
      signerConfig.privateKeyPem
    );

    const finalNewReview = {
      ...candidateNewReview,
      serverAttestationJson: JSON.stringify(attestation),
    };

    tx.set(adjudicationPath, adjudicationRecord);
    tx.set(newReviewPath, finalNewReview);

    return {
      status: "HUMAN_ADJUDICATION_RECORDED",
      promotedEvidenceState: "HUMAN_CONFIRMED",
      adjudicationId: resolvedAdjudicationId,
      adjudicationPath,
      newReviewId,
      newReviewVersionId: newReviewId,
      newReviewPath,
      supersedesReviewId: cleanReviewId,
      revisionNumber: nextRevisionNumber,
      revisionVersion: nextRevisionNumber,
      humanAttestationSha256,
      adjudicationRecord,
      newReviewDoc: finalNewReview,
    };
  });
}

module.exports = {
  submitServerHumanAdjudication,
  computeHumanAttestationHash,
  validateVerifiedReviewerDoc,
};
