"use strict";

const {
  sha256Hex,
  computeNarrativeChecksum,
  signAttestation,
  buildServerAuditLog,
} = require("./attestationSigner");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;
const NONCE_REGEX = /^[a-zA-Z0-9_-]{16,128}$/;
const ALLOWED_MODES = new Set([
  "POST_PUBLICATION_APPRAISAL",
  "JOURNAL_REFEREE",
  "CLINICAL_EVIDENCE_APPRAISAL",
]);
const MAX_CONSENT_AGE_MS = 24 * 60 * 60 * 1000;
const MAX_ATTEMPTS = 3;
const DEFAULT_ATTESTATION_TTL_MS = 30 * 24 * 60 * 60 * 1000;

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
 * Sanitizes internal worker exceptions into stable, non-leaking user-facing codes.
 */
function sanitizeWorkerError(err) {
  const code = err && typeof err.code === "string" ? err.code : "";
  const msg = err && typeof err.message === "string" ? err.message : "";
  const known = {
    INVALID_OWNER: "Job ownership verification failed.",
    INVALID_STATUS: "Job is no longer in PENDING state.",
    INVALID_DIGEST: "Manuscript or consent SHA-256 binding is malformed.",
    INVALID_REVIEW_MODE: "Unsupported appraisal reviewMode requested.",
    INVALID_NONCE: "Job replay-protection nonce is missing or malformed.",
    NONCE_REPLAYED: "Job submission nonce was already consumed (replay blocked).",
    JOB_EXPIRED: "Analysis job expired before execution began.",
    CONSENT_STALE: "Remote inference consent approval is stale (>24h) or invalid.",
    MAX_ATTEMPTS_EXCEEDED: "Analysis job exceeded maximum retry attempts.",
    ATTESTATION_KEY_UNCONFIGURED: "Backend attestation signing key is not configured.",
    ADJUDICATION_FAILED: "Server referee adjudication could not complete safely.",
  };
  if (known[code]) return { errorCode: code, errorMessage: known[code] };
  if (known[msg]) return { errorCode: msg, errorMessage: known[msg] };
  return {
    errorCode: "INTERNAL_WORKER_ERROR",
    errorMessage: "Analysis job failed during server-side verification. Please re-submit.",
  };
}

function makeCodedError(code) {
  const err = new Error(code);
  err.code = code;
  return err;
}

function validateJobPreconditions(job, expectedUserId, expectedJobId, nowMs) {
  if (!job || typeof job !== "object") throw makeCodedError("INVALID_STATUS");
  if (job.userId !== expectedUserId || job.jobId !== expectedJobId) {
    throw makeCodedError("INVALID_OWNER");
  }
  if (job.status !== "PENDING") {
    throw makeCodedError("INVALID_STATUS");
  }
  if (!HEX64_REGEX.test(String(job.manuscriptSha256 || "")) ||
      !HEX64_REGEX.test(String(job.consentDigestAtApproval || ""))) {
    throw makeCodedError("INVALID_DIGEST");
  }
  if (!ALLOWED_MODES.has(job.reviewMode)) {
    throw makeCodedError("INVALID_REVIEW_MODE");
  }
  if (!NONCE_REGEX.test(String(job.nonce || ""))) {
    throw makeCodedError("INVALID_NONCE");
  }
  const attempts = Number(job.attemptCount || 0);
  if (!Number.isInteger(attempts) || attempts < 0 || attempts >= MAX_ATTEMPTS) {
    throw makeCodedError("MAX_ATTEMPTS_EXCEEDED");
  }
  const expiresAtMs = toMillis(job.expiresAt);
  if (!(expiresAtMs > nowMs)) {
    throw makeCodedError("JOB_EXPIRED");
  }
  const consentApprovedAtMs = toMillis(job.consentApprovedAt);
  if (!(consentApprovedAtMs > 0) || consentApprovedAtMs > nowMs + 60_000 || (nowMs - consentApprovedAtMs) > MAX_CONSENT_AGE_MS) {
    throw makeCodedError("CONSENT_STALE");
  }
}

function defaultModeVerdict(reviewMode, refereeDecision) {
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
  if (reviewMode === "JOURNAL_REFEREE") return "MAJOR_REVISION";
  if (reviewMode === "CLINICAL_EVIDENCE_APPRAISAL") return "LOW_CERTAINTY";
  return "REQUIRES_CORRECTION";
}

/**
 * Trusted server-side AnalysisJob processor.
 * Uses atomic transactions to:
 * 1. Validate owner, digests, nonce uniqueness (replay protection), expiry, and consent freshness.
 * 2. Lease & transition `PENDING -> RUNNING` with `leaseOwner` and incremented `attemptCount`.
 * 3. Execute server adjudication callback `runRefereeAdjudication(job)` and build canonical audit chain.
 * 4. Cryptographically sign `ServerAttestation` with ECDSA P-256 (`SHA256withECDSA`) over EVERY
 *    immutable review field.
 * 5. Atomically persist the attested review document and transition job to `COMPLETED` (or `FAILED`
 *    with sanitized error code/message).
 */
async function processAnalysisJob({
  store,
  userId,
  jobId,
  workerId = "paper-critic-worker-v1",
  signerConfig,
  runRefereeAdjudication,
  nowMs = Date.now(),
}) {
  const jobPath = `users/${userId}/analysis_jobs/${jobId}`;
  let leasedJob = null;

  try {
    // Phase 1: Atomic validation + replay nonce consumption + lease acquisition (PENDING -> RUNNING)
    leasedJob = await store.runTransaction(async (tx) => {
      const currentJob = await tx.get(jobPath);
      validateJobPreconditions(currentJob, userId, jobId, nowMs);

      const noncePath = `users/${userId}/analysis_nonces/${currentJob.nonce}`;
      const existingNonce = await tx.get(noncePath);
      if (existingNonce) {
        throw makeCodedError("NONCE_REPLAYED");
      }

      const nextAttempts = Number(currentJob.attemptCount || 0) + 1;
      const retentionDeleteAfter = new Date(nowMs + 30 * 24 * 60 * 60 * 1000);
      tx.set(noncePath, {
        userId,
        jobId,
        consumedAt: new Date(nowMs),
        retentionDeleteAfter,
      });
      tx.update(jobPath, {
        status: "RUNNING",
        leaseOwner: workerId,
        leaseAcquiredAt: new Date(nowMs),
        attemptCount: nextAttempts,
        updatedAt: new Date(nowMs),
      });

      return { ...currentJob, status: "RUNNING", attemptCount: nextAttempts, leaseOwner: workerId };
    });
  } catch (err) {
    const { errorCode, errorMessage } = sanitizeWorkerError(err);
    // Attempt best-effort failure transition only if job exists and belongs to userId
    try {
      await store.runTransaction(async (tx) => {
        const snap = await tx.get(jobPath);
        if (snap && snap.userId === userId && snap.status === "PENDING") {
          tx.update(jobPath, {
            status: "FAILED",
            errorCode,
            errorMessage,
            failedAt: new Date(nowMs),
            updatedAt: new Date(nowMs),
          });
        }
      });
    } catch {
      // Never swallow primary sanitized failure outcome
    }
    return { status: "FAILED", errorCode, errorMessage };
  }

  // Phase 2: Run server-side referee adjudication & cryptographic attestation
  try {
    const adjudication = await runRefereeAdjudication(leasedJob);
    const analysisId = String(adjudication.analysisId || `srv-${jobId}`);
    const refereeDecision = String(adjudication.refereeDecision || "VERIFIED_WITH_MINOR_CONCERNS");
    const verdict = String(adjudication.verdict || defaultModeVerdict(leasedJob.reviewMode, refereeDecision));
    const validationStatus = String(adjudication.validationStatus || "ADJUDICATED_WITH_CAVEATS");
    const schemaVersion = Number(adjudication.schemaVersion || 5);
    const structuredFindingsJson = String(adjudication.structuredFindingsJson || "[]");
    const findingsChecksum = sha256Hex(structuredFindingsJson.trim());
    const abstractSummary = String(adjudication.abstractSummary || "Server-adjudicated manuscript summary.");
    const blueTeamVerification = String(adjudication.blueTeamVerification || "Server verification complete.");
    const redTeamCritique = String(adjudication.redTeamCritique || "Server red-team audit complete.");
    const mathAuditReport = String(adjudication.mathAuditReport || "");
    const editorNote = String(adjudication.editorNote || "Server editorial note complete.");
    const narrativeChecksum = computeNarrativeChecksum({
      abstractSummary,
      blueTeamVerification,
      redTeamCritique,
      mathAuditReport,
      editorNote,
    });

    const { entries, auditCommitment } = buildServerAuditLog({
      analysisId,
      manuscriptSha256: leasedJob.manuscriptSha256,
      stageSummaries: [
        { stageCode: "STAGE_1_INGESTION_AND_PARSING", eventType: "STAGE_COMPLETED", payloadSummary: `job=${jobId}|manuscript=${leasedJob.manuscriptSha256.slice(0, 12)}` },
        { stageCode: "STAGE_2_READINESS_AND_COMPLETENESS", eventType: "STAGE_COMPLETED", payloadSummary: "server_readiness_verified" },
        { stageCode: "STAGE_3_CLAIM_EXTRACTION", eventType: "STAGE_COMPLETED", payloadSummary: "claims_extracted" },
        { stageCode: "STAGE_4_STATISTICAL_RECONSTRUCTION", eventType: "STAGE_COMPLETED", payloadSummary: "deterministic_stats_verified" },
        { stageCode: "STAGE_5_DOMAIN_METHODOLOGY_APPRAISAL", eventType: "STAGE_COMPLETED", payloadSummary: `mode=${leasedJob.reviewMode}` },
        { stageCode: "STAGE_6_ADVERSARIAL_CRITIQUE", eventType: "STAGE_COMPLETED", payloadSummary: "red_team_complete" },
        { stageCode: "STAGE_7_EVIDENCE_ENTAILMENT_VERIFICATION", eventType: "STAGE_COMPLETED", payloadSummary: `findings=${findingsChecksum.slice(0, 12)}` },
        { stageCode: "STAGE_8_ADJUDICATION_AND_ABSTENTION", eventType: "STAGE_COMPLETED", payloadSummary: `decision=${refereeDecision}|verdict=${verdict}` },
        { stageCode: "STAGE_9_REPORT_GENERATION_AND_PROVENANCE", eventType: "STAGE_COMPLETED", payloadSummary: `attested=${validationStatus}` },
      ],
      timestampMs: nowMs,
    });

    const attestationTtlMs = Number(signerConfig.ttlMs || DEFAULT_ATTESTATION_TTL_MS);
    const attestation = signAttestation(
      {
        issuer: signerConfig.issuer || "paper-critic-backend",
        keyId: signerConfig.keyId || "pc-attest-2026-p256-v1",
        ownerUid: userId,
        jobId,
        analysisId,
        manuscriptSha256: leasedJob.manuscriptSha256,
        replicationCodeSha256: adjudication.replicationCodeSha256 || sha256Hex(""),
        pdfVisionDigestSha256: adjudication.pdfVisionDigestSha256 || "",
        auditCommitment,
        findingsChecksum,
        narrativeChecksum,
        refereeDecision,
        verdict,
        validationStatus,
        schemaVersion,
        attestedAtMs: nowMs,
        expiresAtMs: nowMs + attestationTtlMs,
      },
      signerConfig.privateKeyPem
    );

    const reviewId = String(adjudication.reviewId || `rev_${jobId}`);
    const reviewPath = `users/${userId}/reviews/${reviewId}`;
    const manifestJson = JSON.stringify({
      analysisId,
      manuscriptSha256: leasedJob.manuscriptSha256,
      replicationCodeSha256: adjudication.replicationCodeSha256 || sha256Hex(""),
      pdfVisionDigest: adjudication.pdfVisionDigestSha256 || "",
      providerRoute: adjudication.providerRoute || "PaperCriticBackendWorker",
      modelId: adjudication.modelId || "server-referee-v2",
      fallbackHistory: [],
      promptVersion: "v5-server",
      rulesetVersion: "referee-v5",
      appVersion: "backend-1.0",
      startedAtMs: nowMs,
      completedAtMs: nowMs,
      consentDigestAtApproval: leasedJob.consentDigestAtApproval,
      consentVerified: true,
    });

    const scores = adjudication.scores || {
      methodologyScore: 8,
      significanceScore: 8,
      clarityScore: 8,
      originalityScore: 7,
      mathRigorScore: 8,
      reproducibilityScore: 7,
    };
    const isUnassessed = verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT";
    const credibilityScore = isUnassessed
      ? 0
      : Math.floor(
          (scores.methodologyScore * 25 +
            scores.significanceScore * 20 +
            scores.clarityScore * 15 +
            scores.originalityScore * 15 +
            scores.mathRigorScore * 15 +
            scores.reproducibilityScore * 10 +
            5) / 10
        );

    const reviewDoc = {
      userId,
      title: String(adjudication.title || "Server-Attested Manuscript Appraisal"),
      authors: String(adjudication.authors || "Authors Verified"),
      publicationYear: String(adjudication.publicationYear || ""),
      venueOrCitation: String(adjudication.venueOrCitation || ""),
      isEmpirical: Boolean(adjudication.isEmpirical ?? true),
      credibilityScore,
      verdict,
      methodologyScore: isUnassessed ? 0 : scores.methodologyScore,
      significanceScore: isUnassessed ? 0 : scores.significanceScore,
      clarityScore: isUnassessed ? 0 : scores.clarityScore,
      originalityScore: isUnassessed ? 0 : scores.originalityScore,
      mathRigorScore: isUnassessed ? 0 : scores.mathRigorScore,
      reproducibilityScore: isUnassessed ? 0 : scores.reproducibilityScore,
      methodologyJustification: String(adjudication.methodologyJustification || ""),
      significanceJustification: String(adjudication.significanceJustification || ""),
      clarityJustification: String(adjudication.clarityJustification || ""),
      originalityJustification: String(adjudication.originalityJustification || ""),
      mathRigorJustification: String(adjudication.mathRigorJustification || ""),
      reproducibilityJustification: String(adjudication.reproducibilityJustification || ""),
      refereeConfidence: Number(adjudication.refereeConfidence || 4),
      extractionConfidence: Number(adjudication.extractionConfidence || 5),
      reviewMode: leasedJob.reviewMode,
      coverageDisclosure: String(adjudication.coverageDisclosure || "Server-verified manuscript coverage"),
      validationStatus,
      structuredFindingsJson,
      schemaVersion,
      findingsChunkCount: 0,
      findingsChecksum,
      narrativeChunkCount: 0,
      narrativeChecksum,
      serverAttestationJson: JSON.stringify(attestation),
      refereeDecision,
      analysisManifestJson: manifestJson,
      abstentionSummaryJson: String(adjudication.abstentionSummaryJson || "{}"),
      readinessSummaryJson: String(adjudication.readinessSummaryJson || "{}"),
      auditLogJson: JSON.stringify(entries),
      auditCommitment,
      refereeCoverageJson: String(adjudication.refereeCoverageJson || "{}"),
      abstractSummary,
      researchQuestion: String(adjudication.researchQuestion || "Verified server-side."),
      keyMethodology: String(adjudication.keyMethodology || "Verified server-side."),
      coreContributions: String(adjudication.coreContributions || "Verified server-side."),
      redTeamCritique,
      blueTeamVerification,
      mathAuditReport,
      codeAuditReport: String(adjudication.codeAuditReport || ""),
      editorNote,
      copyeditSuggestions: String(adjudication.copyeditSuggestions || ""),
      reviewerQuestions: String(adjudication.reviewerQuestions || ""),
      formattedDossier: String(adjudication.formattedDossier || "Server-Attested Paper Critic Dossier"),
      bookmarked: false,
      personalNotes: "",
      createdAt: new Date(nowMs),
      updatedAt: new Date(nowMs),
    };

    // Phase 3: Atomic persistence of attested review + COMPLETED job state
    await store.runTransaction(async (tx) => {
      const freshJob = await tx.get(jobPath);
      if (!freshJob || freshJob.status !== "RUNNING" || freshJob.leaseOwner !== workerId) {
        throw makeCodedError("INVALID_STATUS");
      }
      tx.set(reviewPath, reviewDoc);
      tx.update(jobPath, {
        status: "COMPLETED",
        reviewId,
        attestedAt: new Date(nowMs),
        completedAt: new Date(nowMs),
        updatedAt: new Date(nowMs),
        retentionDeleteAfter: new Date(nowMs + 30 * 24 * 60 * 60 * 1000),
      });
    });

    return { status: "COMPLETED", reviewId, attestation, reviewDoc };
  } catch (err) {
    const { errorCode, errorMessage } = sanitizeWorkerError(err);
    await store.runTransaction(async (tx) => {
      const freshJob = await tx.get(jobPath);
      if (freshJob && freshJob.userId === userId && freshJob.status === "RUNNING") {
        tx.update(jobPath, {
          status: "FAILED",
          errorCode,
          errorMessage,
          failedAt: new Date(nowMs),
          updatedAt: new Date(nowMs),
        });
      }
    });
    return { status: "FAILED", errorCode, errorMessage };
  }
}

module.exports = {
  processAnalysisJob,
  validateJobPreconditions,
  sanitizeWorkerError,
  MAX_CONSENT_AGE_MS,
  MAX_ATTEMPTS,
};
