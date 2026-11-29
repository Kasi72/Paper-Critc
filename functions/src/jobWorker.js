"use strict";

const {
  sha256Hex,
  computeNarrativeChecksum,
  signAttestation,
  buildServerAuditLog,
} = require("./attestationSigner");
const {
  retrieveAndVerifyManuscriptUpload,
  runServerRefereeAdjudication,
} = require("./refereeEngine");
const {
  retrieveAndVerifyConsentRecord,
  CONSENT_PATH_REGEX,
} = require("./consentVerifier");
const {
  validateCanonicalReviewBeforeSigning,
} = require("./canonicalReviewValidator");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;
const NONCE_REGEX = /^[a-zA-Z0-9_-]{16,128}$/;
const UPLOAD_PATH_REGEX = /^users\/[a-zA-Z0-9_-]{1,128}\/manuscript_uploads\/[a-zA-Z0-9_-]{1,128}$/;
const ALLOWED_MODES = new Set([
  "POST_PUBLICATION_APPRAISAL",
  "JOURNAL_REFEREE",
  "CLINICAL_EVIDENCE_APPRAISAL",
]);
const MAX_CONSENT_AGE_MS = 24 * 60 * 60 * 1000;
const MAX_ATTEMPTS = 3;
const DEFAULT_LEASE_DURATION_MS = 5 * 60 * 1000;
const DEFAULT_ATTESTATION_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const DEFAULT_RETRY_BASE_DELAY_MS = 15_000;
const MAX_RETRY_BACKOFF_MS = 10 * 60 * 1000;

const RETRYABLE_ERROR_CODES = new Set([
  "TRANSIENT_FIRESTORE_ERROR",
  "TRANSIENT_STORAGE_ERROR",
  "SIGNER_TRANSIENT_ERROR",
]);

const RETRYABLE_GRPC_CODES = new Set([4, 8, 10, 14, "ABORTED", "UNAVAILABLE", "DEADLINE_EXCEEDED", "RESOURCE_EXHAUSTED"]);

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
 * Classifies and sanitizes worker errors into stable, secret-free codes and retryability flags.
 */
function classifyWorkerError(err) {
  const rawCode = err && (typeof err.code === "string" || typeof err.code === "number") ? err.code : "";
  const msg = err && typeof err.message === "string" ? err.message : "";

  if (RETRYABLE_GRPC_CODES.has(rawCode) || err?.retryable === true) {
    const mapped = typeof rawCode === "string" && RETRYABLE_ERROR_CODES.has(rawCode)
      ? rawCode
      : "TRANSIENT_FIRESTORE_ERROR";
    return {
      errorCode: mapped,
      errorMessage: "Transient backend error encountered; job eligible for automatic retry with backoff.",
      retryable: true,
    };
  }

  const known = {
    INVALID_OWNER: { msg: "Job ownership verification failed.", retryable: false },
    INVALID_STATUS: { msg: "Job is no longer eligible for execution.", retryable: false },
    JOB_ALREADY_RUNNING: { msg: "Analysis job is actively leased by another worker.", retryable: false },
    LEASE_LOST: { msg: "Worker lease generation was superseded before finalization.", retryable: false },
    INVALID_DIGEST: { msg: "Manuscript or consent SHA-256 binding is malformed.", retryable: false },
    INVALID_REVIEW_MODE: { msg: "Unsupported appraisal reviewMode requested.", retryable: false },
    INVALID_NONCE: { msg: "Job replay-protection nonce is missing or malformed.", retryable: false },
    NONCE_REPLAYED: { msg: "Job submission nonce was already consumed (replay blocked).", retryable: false },
    JOB_EXPIRED: { msg: "Analysis job expired before execution began.", retryable: false },
    CONSENT_STALE: { msg: "Remote inference consent approval is stale (>24h) or invalid.", retryable: false },
    CONSENT_VERIFICATION_FAILED: { msg: "Server-side canonical consent record verification failed.", retryable: false },
    MAX_ATTEMPTS_EXCEEDED: { msg: "Analysis job exceeded maximum retry attempts.", retryable: false },
    CONTENT_UNAVAILABLE: { msg: "Authenticated manuscript upload could not be retrieved.", retryable: false },
    CONTENT_DIGEST_MISMATCH: { msg: "Server-recomputed manuscript, code, or PDF vision digest did not match job commitment.", retryable: false },
    PAYLOAD_TOO_LARGE: { msg: "Manuscript or code payload exceeded inline or object-storage size cap.", retryable: false },
    CANONICAL_VALIDATION_FAILED: { msg: "Server output failed canonical schema, anchor, evidence-state, or consistency validation.", retryable: false },
    ATTESTATION_KEY_UNCONFIGURED: { msg: "Backend attestation signing key is not configured.", retryable: false },
    ADJUDICATION_FAILED: { msg: "Server screening adjudication could not complete safely.", retryable: false },
    TRANSIENT_FIRESTORE_ERROR: { msg: "Transient database contention; job requeued with exponential backoff.", retryable: true },
    TRANSIENT_STORAGE_ERROR: { msg: "Transient object-storage error; job requeued with exponential backoff.", retryable: true },
    SIGNER_TRANSIENT_ERROR: { msg: "Transient signing service error; job requeued with exponential backoff.", retryable: true },
  };

  const entry = (typeof rawCode === "string" && known[rawCode]) || known[msg];
  if (entry) {
    const code = typeof rawCode === "string" && known[rawCode] ? rawCode : msg;
    return { errorCode: code, errorMessage: entry.msg, retryable: entry.retryable };
  }
  return {
    errorCode: "INTERNAL_WORKER_ERROR",
    errorMessage: "Analysis job failed during server-side verification. Please re-submit.",
    retryable: false,
  };
}

function sanitizeWorkerError(err) {
  const { errorCode, errorMessage } = classifyWorkerError(err);
  return { errorCode, errorMessage };
}

function makeCodedError(code, detail, retryable = false) {
  const err = new Error(detail ? `${code}: ${detail}` : code);
  err.code = code;
  if (retryable) err.retryable = true;
  return err;
}

function computeExponentialBackoffMs(attemptCount, baseDelayMs = DEFAULT_RETRY_BASE_DELAY_MS) {
  const exp = Math.max(0, Number(attemptCount || 1) - 1);
  return Math.min(MAX_RETRY_BACKOFF_MS, Math.round(baseDelayMs * Math.pow(2, exp)));
}

function validateJobPreconditions(job, expectedUserId, expectedJobId, nowMs) {
  if (!job || typeof job !== "object") throw makeCodedError("INVALID_STATUS");
  if (job.userId !== expectedUserId || job.jobId !== expectedJobId) {
    throw makeCodedError("INVALID_OWNER");
  }

  let isReclaimingStaleLease = false;
  if (job.status === "PENDING") {
    isReclaimingStaleLease = false;
  } else if (job.status === "RUNNING") {
    const leaseExpiresAtMs = toMillis(job.leaseExpiresAt);
    if (leaseExpiresAtMs > nowMs) {
      throw makeCodedError("JOB_ALREADY_RUNNING");
    }
    isReclaimingStaleLease = true;
  } else {
    throw makeCodedError("INVALID_STATUS");
  }

  if (
    !HEX64_REGEX.test(String(job.manuscriptSha256 || "")) ||
    !HEX64_REGEX.test(String(job.consentDigestAtApproval || ""))
  ) {
    throw makeCodedError("INVALID_DIGEST");
  }
  const uploadPath = String(job.manuscriptUploadPath || "");
  if (!UPLOAD_PATH_REGEX.test(uploadPath) || !uploadPath.startsWith(`users/${expectedUserId}/manuscript_uploads/`)) {
    throw makeCodedError("CONTENT_UNAVAILABLE");
  }
  const consentPath = String(job.consentRecordPath || "");
  const consentMatch = CONSENT_PATH_REGEX.exec(consentPath);
  if (!consentMatch || consentMatch[1] !== expectedUserId) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED");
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
  if (
    !(consentApprovedAtMs > 0) ||
    consentApprovedAtMs > nowMs + 60_000 ||
    nowMs - consentApprovedAtMs > MAX_CONSENT_AGE_MS
  ) {
    throw makeCodedError("CONSENT_STALE");
  }

  return { isReclaimingStaleLease };
}

/**
 * Atomically extends an active worker lease heartbeat ONLY if `leaseOwner` and monotonic
 * `leaseGeneration` still match the Firestore document. Throws `LEASE_LOST` if stolen.
 */
async function extendJobLease({
  store,
  userId,
  jobId,
  workerId,
  leaseGeneration,
  leaseDurationMs = DEFAULT_LEASE_DURATION_MS,
  nowMs = Date.now(),
}) {
  const jobPath = `users/${userId}/analysis_jobs/${jobId}`;
  return store.runTransaction(async (tx) => {
    const snap = await tx.get(jobPath);
    if (
      !snap ||
      snap.userId !== userId ||
      snap.status !== "RUNNING" ||
      snap.leaseOwner !== workerId ||
      Number(snap.leaseGeneration || 0) !== Number(leaseGeneration)
    ) {
      throw makeCodedError("LEASE_LOST", "Lease ownership or generation changed during heartbeat");
    }
    const nextLeaseExpiresAt = new Date(nowMs + leaseDurationMs);
    tx.update(jobPath, {
      leaseExpiresAt: nextLeaseExpiresAt,
      lastHeartbeatAt: new Date(nowMs),
      updatedAt: new Date(nowMs),
    });
    return { extended: true, leaseExpiresAt: nextLeaseExpiresAt, leaseGeneration };
  });
}

/**
 * Trusted server-side AnalysisJob processor with:
 * - Idempotent duplicate-trigger handling for already-COMPLETED jobs
 * - Exponential backoff retry scheduling (`nextRetryAt`) for transient errors
 * - Monotonic `leaseGeneration` tokens + heartbeat lease extension (`extendJobLease`)
 * - Server-side canonical consent record verification (`retrieveAndVerifyConsentRecord`)
 * - Private object-store / bounded-inline manuscript retrieval & SHA-256 recomputation
 * - Strict canonical validation (`validateCanonicalReviewBeforeSigning`) before ECDSA signing
 */
async function processAnalysisJob({
  store,
  objectStore = null,
  userId,
  jobId,
  workerId = "paper-critic-worker-v3",
  signerConfig,
  signAttestationFn = signAttestation,
  runRefereeAdjudication = runServerRefereeAdjudication,
  leaseDurationMs = DEFAULT_LEASE_DURATION_MS,
  retryBaseDelayMs = DEFAULT_RETRY_BASE_DELAY_MS,
  enableLeaseHeartbeat = true,
  nowMs = Date.now(),
}) {
  const jobPath = `users/${userId}/analysis_jobs/${jobId}`;
  let leasedJob = null;
  let reclaimedFromOwner = null;

  try {
    // Phase 1: Atomic idempotency check + backoff check + nonce verification + lease acquisition
    const phase1Result = await store.runTransaction(async (tx) => {
      const currentJob = await tx.get(jobPath);
      if (currentJob && currentJob.userId === userId && currentJob.status === "COMPLETED") {
        return {
          alreadyCompleted: true,
          reviewId: currentJob.reviewId || `rev_${jobId}`,
          idempotencyKey: currentJob.idempotencyKey || "",
        };
      }
      if (currentJob && currentJob.userId === userId && currentJob.status === "PENDING") {
        const nextRetryAtMs = toMillis(currentJob.nextRetryAt);
        if (nextRetryAtMs > nowMs) {
          return { deferredBackoff: true, nextRetryAtMs };
        }
      }

      const { isReclaimingStaleLease } = validateJobPreconditions(currentJob, userId, jobId, nowMs);
      const priorAttempts = Number(currentJob.attemptCount || 0);
      const isRetryAttempt = isReclaimingStaleLease || priorAttempts > 0;

      const noncePath = `users/${userId}/analysis_nonces/${currentJob.nonce}`;
      const existingNonce = await tx.get(noncePath);
      if (existingNonce) {
        if (!(isRetryAttempt && existingNonce.jobId === jobId && existingNonce.userId === userId)) {
          throw makeCodedError("NONCE_REPLAYED");
        }
      }

      const nextAttempts = priorAttempts + 1;
      const nextLeaseGeneration = Number(currentJob.leaseGeneration || 0) + 1;
      const retentionDeleteAfter = new Date(nowMs + 30 * 24 * 60 * 60 * 1000);
      const leaseExpiresAt = new Date(nowMs + leaseDurationMs);
      const existingRecoveryEvents = Array.isArray(currentJob.recoveryEvents) ? currentJob.recoveryEvents : [];
      const recoveryEvents = isReclaimingStaleLease
        ? [
            ...existingRecoveryEvents,
            {
              type: "STALE_LEASE_RECLAIMED",
              previousLeaseOwner: currentJob.leaseOwner || "unknown",
              newLeaseOwner: workerId,
              leaseGeneration: nextLeaseGeneration,
              attemptCount: nextAttempts,
              reclaimedAtMs: nowMs,
            },
          ]
        : existingRecoveryEvents;
      if (isReclaimingStaleLease) {
        reclaimedFromOwner = currentJob.leaseOwner || "unknown";
      }

      if (!existingNonce) {
        tx.set(noncePath, {
          userId,
          jobId,
          consumedAt: new Date(nowMs),
          retentionDeleteAfter,
        });
      }
      tx.update(jobPath, {
        status: "RUNNING",
        leaseOwner: workerId,
        leaseGeneration: nextLeaseGeneration,
        leaseAcquiredAt: new Date(nowMs),
        leaseExpiresAt,
        nextRetryAt: null,
        attemptCount: nextAttempts,
        recoveryEvents,
        updatedAt: new Date(nowMs),
      });

      return {
        leasedJob: {
          ...currentJob,
          status: "RUNNING",
          attemptCount: nextAttempts,
          leaseOwner: workerId,
          leaseGeneration: nextLeaseGeneration,
          leaseExpiresAt,
          recoveryEvents,
        },
      };
    });

    if (phase1Result.alreadyCompleted) {
      return {
        status: "ALREADY_COMPLETED",
        idempotent: true,
        reviewId: phase1Result.reviewId,
      };
    }
    if (phase1Result.deferredBackoff) {
      return {
        status: "DEFERRED_BACKOFF",
        retryable: true,
        nextRetryAtMs: phase1Result.nextRetryAtMs,
      };
    }
    leasedJob = phase1Result.leasedJob;
  } catch (err) {
    const { errorCode, errorMessage, retryable } = classifyWorkerError(err);
    if (retryable) {
      return { status: "REQUEUED", retryable: true, errorCode, errorMessage };
    }
    if (errorCode !== "JOB_ALREADY_RUNNING") {
      try {
        await store.runTransaction(async (tx) => {
          const snap = await tx.get(jobPath);
          if (!snap || snap.userId !== userId) return;
          const staleRunning = snap.status === "RUNNING" && toMillis(snap.leaseExpiresAt) <= nowMs;
          if (snap.status === "PENDING" || staleRunning) {
            const existingRecovery = Array.isArray(snap.recoveryEvents) ? snap.recoveryEvents : [];
            const nextRecovery = staleRunning
              ? [
                  ...existingRecovery,
                  {
                    type: "STALE_LEASE_FAILED",
                    previousLeaseOwner: snap.leaseOwner || "unknown",
                    errorCode,
                    atMs: nowMs,
                  },
                ]
              : existingRecovery;
            tx.update(jobPath, {
              status: "FAILED",
              errorCode,
              errorMessage,
              recoveryEvents: nextRecovery,
              failedAt: new Date(nowMs),
              updatedAt: new Date(nowMs),
            });
          }
        });
      } catch {
        // Never swallow primary sanitized failure outcome
      }
    }
    return { status: "FAILED", errorCode, errorMessage };
  }

  // Phase 2: Retrieve upload, verify canonical consent record, heartbeat lease, adjudicate, validate, sign
  try {
    const contentBundle = await retrieveAndVerifyManuscriptUpload({
      store,
      objectStore,
      userId,
      job: leasedJob,
    });

    const consentVerification = await retrieveAndVerifyConsentRecord({
      store,
      userId,
      job: leasedJob,
      expectedUploadId: contentBundle.uploadId,
      expectedManuscriptSha256: contentBundle.recomputedManuscriptSha256,
      expectedReplicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
      expectedPdfVisionDigestSha256: contentBundle.recomputedPdfVisionDigestSha256,
      nowMs,
      maxConsentAgeMs: MAX_CONSENT_AGE_MS,
    });

    if (enableLeaseHeartbeat) {
      await extendJobLease({
        store,
        userId,
        jobId,
        workerId,
        leaseGeneration: leasedJob.leaseGeneration,
        leaseDurationMs,
        nowMs: nowMs + 1,
      });
    }

    const adjudication = await runRefereeAdjudication({
      job: leasedJob,
      ...contentBundle,
      consentVerification,
    });
    if (!adjudication || typeof adjudication !== "object") {
      throw makeCodedError("CANONICAL_VALIDATION_FAILED", "Empty adjudication response");
    }

    const analysisId = String(adjudication.analysisId || `srv-${jobId}`);
    const refereeDecision = String(adjudication.refereeDecision || "");
    const verdict = String(adjudication.verdict || "");
    const validationStatus = String(adjudication.validationStatus || "");
    const schemaVersion = Number(adjudication.schemaVersion ?? 5);
    const structuredFindingsJson = String(adjudication.structuredFindingsJson ?? "");
    const findingsChecksum = sha256Hex(structuredFindingsJson.trim());
    const abstractSummary = String(adjudication.abstractSummary ?? "");
    const blueTeamVerification = String(adjudication.blueTeamVerification ?? "");
    const redTeamCritique = String(adjudication.redTeamCritique ?? "");
    const mathAuditReport = String(adjudication.mathAuditReport ?? "");
    const editorNote = String(adjudication.editorNote ?? "");
    const narrativeChecksum = computeNarrativeChecksum({
      abstractSummary,
      blueTeamVerification,
      redTeamCritique,
      mathAuditReport,
      editorNote,
    });

    const stage1Summary = reclaimedFromOwner
      ? `job=${jobId}|manuscript=${contentBundle.recomputedManuscriptSha256.slice(0, 12)}|reclaimedFrom=${reclaimedFromOwner}|attempt=${leasedJob.attemptCount}|gen=${leasedJob.leaseGeneration}`
      : `job=${jobId}|manuscript=${contentBundle.recomputedManuscriptSha256.slice(0, 12)}|attempt=${leasedJob.attemptCount}|gen=${leasedJob.leaseGeneration}`;

    const { entries, auditCommitment } = buildServerAuditLog({
      analysisId,
      manuscriptSha256: contentBundle.recomputedManuscriptSha256,
      stageSummaries: [
        { stageCode: "STAGE_1_INGESTION_AND_PARSING", eventType: reclaimedFromOwner ? "LEASE_RECOVERY_COMPLETED" : "STAGE_COMPLETED", payloadSummary: stage1Summary },
        { stageCode: "STAGE_2_READINESS_AND_COMPLETENESS", eventType: "STAGE_COMPLETED", payloadSummary: `readiness=${String(adjudication.readinessSummaryJson || "").slice(0, 80)}` },
        { stageCode: "STAGE_3_CLAIM_EXTRACTION", eventType: "STAGE_COMPLETED", payloadSummary: `findingsSha=${findingsChecksum.slice(0, 12)}` },
        { stageCode: "STAGE_4_STATISTICAL_RECONSTRUCTION", eventType: "STAGE_COMPLETED", payloadSummary: `mathAudit=${sha256Hex(mathAuditReport).slice(0, 12)}` },
        { stageCode: "STAGE_5_DOMAIN_METHODOLOGY_APPRAISAL", eventType: "STAGE_COMPLETED", payloadSummary: `mode=${leasedJob.reviewMode}` },
        { stageCode: "STAGE_6_ADVERSARIAL_CRITIQUE", eventType: "STAGE_COMPLETED", payloadSummary: `redTeam=${sha256Hex(redTeamCritique).slice(0, 12)}` },
        { stageCode: "STAGE_7_EVIDENCE_ENTAILMENT_VERIFICATION", eventType: "STAGE_COMPLETED", payloadSummary: `findings=${findingsChecksum.slice(0, 12)}` },
        { stageCode: "STAGE_8_ADJUDICATION_AND_ABSTENTION", eventType: "STAGE_COMPLETED", payloadSummary: `decision=${refereeDecision}|verdict=${verdict}` },
        { stageCode: "STAGE_9_REPORT_GENERATION_AND_PROVENANCE", eventType: "STAGE_COMPLETED", payloadSummary: `attested=${validationStatus}|consent=${consentVerification.recomputedConsentDigest.slice(0, 12)}` },
      ],
      timestampMs: nowMs,
    });

    const manifestJson = JSON.stringify({
      analysisId,
      manuscriptSha256: contentBundle.recomputedManuscriptSha256,
      replicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
      pdfVisionDigest: contentBundle.recomputedPdfVisionDigestSha256,
      pdfVisionState: contentBundle.pdfVisionState?.state || "NOT_SUPPLIED",
      providerRoute: String(adjudication.providerRoute || "PaperCriticAutomatedScreeningV3"),
      modelId: String(adjudication.modelId || "automated-screening-engine-v3"),
      engineRole: String(
        adjudication.engineRole ||
          "manuscript-bound automated screening and audit assistant with cryptographic provenance; human scientific adjudication required"
      ),
      humanAdjudicationRequired: true,
      externallyValidated: false,
      fallbackHistory: [],
      promptVersion: "v7-automated-screening",
      rulesetVersion: "referee-v7",
      appVersion: "backend-3.0",
      startedAtMs: nowMs,
      completedAtMs: nowMs,
      consentRecordPath: consentVerification.consentRecordPath,
      consentDigestAtApproval: consentVerification.recomputedConsentDigest,
      consentPolicyVersion: consentVerification.consentRecord.policyVersion,
      consentTermsVersion: consentVerification.consentRecord.termsVersion,
      consentVerified: true,
    });

    const scores = adjudication.scores && typeof adjudication.scores === "object" ? adjudication.scores : {};
    const methodologyScore = scores.methodologyScore;
    const significanceScore = scores.significanceScore;
    const clarityScore = scores.clarityScore;
    const originalityScore = scores.originalityScore;
    const mathRigorScore = scores.mathRigorScore;
    const reproducibilityScore = scores.reproducibilityScore;
    const isUnassessed = verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT";
    const credibilityScore =
      adjudication.credibilityScore !== undefined
        ? adjudication.credibilityScore
        : isUnassessed
          ? 0
          : Math.floor(
              (Number(methodologyScore) * 25 +
                Number(significanceScore) * 20 +
                Number(clarityScore) * 15 +
                Number(originalityScore) * 15 +
                Number(mathRigorScore) * 15 +
                Number(reproducibilityScore) * 10 +
                5) / 10
            );

    const reviewId = String(
      leasedJob.revalidationOfReviewId || adjudication.reviewId || `rev_${jobId}`
    );
    const reviewPath = `users/${userId}/reviews/${reviewId}`;

    const candidateReviewDoc = {
      userId,
      title: String(adjudication.title ?? ""),
      authors: String(adjudication.authors ?? ""),
      publicationYear: String(adjudication.publicationYear ?? ""),
      venueOrCitation: String(adjudication.venueOrCitation ?? ""),
      isEmpirical: Boolean(adjudication.isEmpirical ?? true),
      credibilityScore,
      verdict,
      methodologyScore,
      significanceScore,
      clarityScore,
      originalityScore,
      mathRigorScore,
      reproducibilityScore,
      methodologyJustification: String(adjudication.methodologyJustification ?? ""),
      significanceJustification: String(adjudication.significanceJustification ?? ""),
      clarityJustification: String(adjudication.clarityJustification ?? ""),
      originalityJustification: String(adjudication.originalityJustification ?? ""),
      mathRigorJustification: String(adjudication.mathRigorJustification ?? ""),
      reproducibilityJustification: String(adjudication.reproducibilityJustification ?? ""),
      refereeConfidence: adjudication.refereeConfidence,
      extractionConfidence: adjudication.extractionConfidence,
      reviewMode: leasedJob.reviewMode,
      coverageDisclosure: String(adjudication.coverageDisclosure ?? ""),
      validationStatus,
      structuredFindingsJson,
      schemaVersion,
      findingsChunkCount: 0,
      findingsChecksum,
      narrativeChunkCount: 0,
      narrativeChecksum,
      serverAttestationJson: "",
      refereeDecision,
      analysisManifestJson: manifestJson,
      abstentionSummaryJson: String(adjudication.abstentionSummaryJson ?? ""),
      readinessSummaryJson: String(adjudication.readinessSummaryJson ?? ""),
      auditLogJson: JSON.stringify(entries),
      auditCommitment,
      refereeCoverageJson: String(adjudication.refereeCoverageJson ?? ""),
      abstractSummary,
      researchQuestion: String(adjudication.researchQuestion ?? ""),
      keyMethodology: String(adjudication.keyMethodology ?? ""),
      coreContributions: String(adjudication.coreContributions ?? ""),
      redTeamCritique,
      blueTeamVerification,
      mathAuditReport,
      codeAuditReport: String(adjudication.codeAuditReport ?? ""),
      editorNote,
      copyeditSuggestions: String(adjudication.copyeditSuggestions ?? ""),
      reviewerQuestions: String(adjudication.reviewerQuestions ?? ""),
      formattedDossier: String(adjudication.formattedDossier ?? ""),
      bookmarked: false,
      personalNotes: "",
      createdAt: new Date(nowMs),
      updatedAt: new Date(nowMs),
    };

    // MANDATORY PRE-SIGNING SERVER CANONICAL VALIDATION
    const validation = validateCanonicalReviewBeforeSigning({
      reviewDoc: candidateReviewDoc,
      job: leasedJob,
      manuscriptText: contentBundle.manuscriptText,
      recomputedManuscriptSha256: contentBundle.recomputedManuscriptSha256,
      recomputedReplicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
      recomputedPdfVisionDigestSha256: contentBundle.recomputedPdfVisionDigestSha256,
      verifiedConsentDigest: consentVerification.recomputedConsentDigest,
      humanAdjudicationVerified: false,
      externalBenchmarkValidated: false,
    });
    if (!validation.valid) {
      const err = makeCodedError("CANONICAL_VALIDATION_FAILED", validation.errors.join(" | "));
      err.validationErrors = validation.errors;
      throw err;
    }

    const attestationTtlMs = Number(signerConfig.ttlMs || DEFAULT_ATTESTATION_TTL_MS);
    const attestation = signAttestationFn(
      {
        issuer: signerConfig.issuer || "paper-critic-backend",
        keyId: signerConfig.keyId || "pc-attest-2026-p256-v1",
        ownerUid: userId,
        jobId,
        analysisId,
        manuscriptSha256: contentBundle.recomputedManuscriptSha256,
        replicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
        pdfVisionDigestSha256: contentBundle.recomputedPdfVisionDigestSha256,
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

    const reviewDoc = {
      ...candidateReviewDoc,
      serverAttestationJson: JSON.stringify(attestation),
    };

    // Phase 3: Atomic idempotent finalization strictly gated by leaseOwner + leaseGeneration
    let idempotentReplay = false;
    await store.runTransaction(async (tx) => {
      const freshJob = await tx.get(jobPath);
      if (
        freshJob &&
        freshJob.userId === userId &&
        freshJob.status === "COMPLETED" &&
        (!leasedJob.idempotencyKey || freshJob.idempotencyKey === leasedJob.idempotencyKey)
      ) {
        idempotentReplay = true;
        return;
      }
      if (
        !freshJob ||
        freshJob.status !== "RUNNING" ||
        freshJob.leaseOwner !== workerId ||
        Number(freshJob.leaseGeneration || 0) !== Number(leasedJob.leaseGeneration)
      ) {
        throw makeCodedError("LEASE_LOST", "Lease generation or owner mismatch during Phase 3 finalization");
      }
      if (leasedJob.revalidationOfReviewId) {
        const existingReview = await tx.get(reviewPath);
        if (existingReview && existingReview.userId === userId) {
          reviewDoc.bookmarked = Boolean(existingReview.bookmarked);
          reviewDoc.personalNotes = String(existingReview.personalNotes || "");
          reviewDoc.createdAt = existingReview.createdAt || reviewDoc.createdAt;
        }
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

    if (idempotentReplay) {
      return { status: "ALREADY_COMPLETED", idempotent: true, reviewId };
    }
    return { status: "COMPLETED", reviewId, attestation, reviewDoc, leaseGeneration: leasedJob.leaseGeneration };
  } catch (err) {
    const { errorCode, errorMessage, retryable } = classifyWorkerError(err);
    const canRetry =
      retryable &&
      leasedJob &&
      Number(leasedJob.attemptCount || 0) < MAX_ATTEMPTS &&
      toMillis(leasedJob.expiresAt) > nowMs;

    if (canRetry) {
      const backoffMs = computeExponentialBackoffMs(leasedJob.attemptCount, retryBaseDelayMs);
      const nextRetryAtMs = nowMs + backoffMs;
      try {
        await store.runTransaction(async (tx) => {
          const freshJob = await tx.get(jobPath);
          if (
            freshJob &&
            freshJob.userId === userId &&
            freshJob.status === "RUNNING" &&
            freshJob.leaseOwner === workerId &&
            Number(freshJob.leaseGeneration || 0) === Number(leasedJob.leaseGeneration)
          ) {
            const existingEvents = Array.isArray(freshJob.recoveryEvents) ? freshJob.recoveryEvents : [];
            tx.update(jobPath, {
              status: "PENDING",
              leaseOwner: null,
              leaseExpiresAt: null,
              nextRetryAt: new Date(nextRetryAtMs),
              lastErrorCode: errorCode,
              recoveryEvents: [
                ...existingEvents,
                {
                  type: "TRANSIENT_ERROR_REQUEUED",
                  previousLeaseOwner: workerId,
                  leaseGeneration: leasedJob.leaseGeneration,
                  attemptCount: leasedJob.attemptCount,
                  errorCode,
                  nextRetryAtMs,
                  atMs: nowMs,
                },
              ],
              updatedAt: new Date(nowMs),
            });
          }
        });
      } catch {
        // Best-effort requeue update
      }
      return {
        status: "REQUEUED",
        retryable: true,
        errorCode,
        errorMessage,
        nextRetryAtMs,
        attemptCount: leasedJob.attemptCount,
      };
    }

    try {
      await store.runTransaction(async (tx) => {
        const freshJob = await tx.get(jobPath);
        if (
          freshJob &&
          freshJob.userId === userId &&
          freshJob.status === "RUNNING" &&
          freshJob.leaseOwner === workerId &&
          Number(freshJob.leaseGeneration || 0) === Number(leasedJob.leaseGeneration)
        ) {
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
      // Never lose primary failure code on cleanup contention
    }
    return {
      status: "FAILED",
      retryable: false,
      errorCode,
      errorMessage,
      validationErrors: Array.isArray(err.validationErrors) ? err.validationErrors : undefined,
    };
  }
}

/**
 * Scheduled reaper that atomically recovers stranded RUNNING jobs whose `leaseExpiresAt <= nowMs`.
 */
async function reapStaleRunningJobs({
  store,
  candidateJobPaths,
  reaperId = "paper-critic-reaper-v2",
  retryBaseDelayMs = DEFAULT_RETRY_BASE_DELAY_MS,
  nowMs = Date.now(),
}) {
  const summary = { inspected: 0, requeued: 0, failed: 0, skippedActive: 0 };
  for (const jobPath of candidateJobPaths) {
    summary.inspected++;
    await store.runTransaction(async (tx) => {
      const job = await tx.get(jobPath);
      if (!job || job.status !== "RUNNING") return;
      const leaseExpiresAtMs = toMillis(job.leaseExpiresAt);
      if (leaseExpiresAtMs > nowMs) {
        summary.skippedActive++;
        return;
      }
      const attempts = Number(job.attemptCount || 0);
      const jobExpired = !(toMillis(job.expiresAt) > nowMs);
      const existingEvents = Array.isArray(job.recoveryEvents) ? job.recoveryEvents : [];
      if (attempts >= MAX_ATTEMPTS || jobExpired) {
        const errorCode = jobExpired ? "JOB_EXPIRED" : "MAX_ATTEMPTS_EXCEEDED";
        tx.update(jobPath, {
          status: "FAILED",
          errorCode,
          errorMessage: sanitizeWorkerError({ code: errorCode }).errorMessage,
          recoveryEvents: [
            ...existingEvents,
            {
              type: "STALE_LEASE_EXHAUSTED",
              previousLeaseOwner: job.leaseOwner || "unknown",
              leaseGeneration: Number(job.leaseGeneration || 0),
              reaperId,
              attemptCount: attempts,
              atMs: nowMs,
            },
          ],
          failedAt: new Date(nowMs),
          updatedAt: new Date(nowMs),
        });
        summary.failed++;
      } else {
        const backoffMs = computeExponentialBackoffMs(attempts, retryBaseDelayMs);
        tx.update(jobPath, {
          status: "PENDING",
          leaseOwner: null,
          leaseExpiresAt: null,
          nextRetryAt: new Date(nowMs + backoffMs),
          recoveryEvents: [
            ...existingEvents,
            {
              type: "STALE_LEASE_REQUEUED",
              previousLeaseOwner: job.leaseOwner || "unknown",
              leaseGeneration: Number(job.leaseGeneration || 0),
              reaperId,
              attemptCount: attempts,
              nextRetryAtMs: nowMs + backoffMs,
              atMs: nowMs,
            },
          ],
          updatedAt: new Date(nowMs),
        });
        summary.requeued++;
      }
    });
  }
  return summary;
}

module.exports = {
  processAnalysisJob,
  extendJobLease,
  reapStaleRunningJobs,
  validateJobPreconditions,
  classifyWorkerError,
  sanitizeWorkerError,
  computeExponentialBackoffMs,
  MAX_CONSENT_AGE_MS,
  MAX_ATTEMPTS,
  DEFAULT_LEASE_DURATION_MS,
  DEFAULT_RETRY_BASE_DELAY_MS,
};
