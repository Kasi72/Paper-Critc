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
const {
  ALLOWED_CODE_REPRO_STATES,
  ALLOWED_SCORE_STATUSES,
  buildServerEngineManifest,
} = require("./medicalPsychiatryEngine");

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
const DEFAULT_HEARTBEAT_INTERVAL_MS = 60 * 1000;
const DEFAULT_MAX_EXECUTION_DEADLINE_MS = 4 * 60 * 1000;
const DEFAULT_ATTESTATION_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const DEFAULT_RETRY_BASE_DELAY_MS = 15_000;
const MAX_RETRY_BACKOFF_MS = 10 * 60 * 1000;

const RETRYABLE_ERROR_CODES = new Set([
  "TRANSIENT_FIRESTORE_ERROR",
  "TRANSIENT_STORAGE_ERROR",
  "SIGNER_TRANSIENT_ERROR",
]);

const RETRYABLE_GRPC_CODES = new Set([
  4,
  8,
  10,
  14,
  "ABORTED",
  "UNAVAILABLE",
  "DEADLINE_EXCEEDED",
  "RESOURCE_EXHAUSTED",
]);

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
    const mapped =
      typeof rawCode === "string" && RETRYABLE_ERROR_CODES.has(rawCode)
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
    EXECUTION_DEADLINE_EXCEEDED: {
      msg: "Worker execution exceeded maximum deadline before finalization.",
      retryable: true,
    },
    INVALID_DIGEST: { msg: "Manuscript or consent SHA-256 binding is malformed.", retryable: false },
    INVALID_REVIEW_MODE: { msg: "Unsupported appraisal reviewMode requested.", retryable: false },
    INVALID_NONCE: { msg: "Job replay-protection nonce is missing or malformed.", retryable: false },
    NONCE_REPLAYED: { msg: "Job submission nonce was already consumed (replay blocked).", retryable: false },
    JOB_EXPIRED: { msg: "Analysis job expired before execution began.", retryable: false },
    CONSENT_STALE: { msg: "Remote inference consent approval is stale (>24h) or invalid.", retryable: false },
    CONSENT_VERIFICATION_FAILED: {
      msg: "Server-side canonical consent record verification failed.",
      retryable: false,
    },
    MAX_ATTEMPTS_EXCEEDED: { msg: "Analysis job exceeded maximum retry attempts.", retryable: false },
    CONTENT_UNAVAILABLE: { msg: "Authenticated manuscript upload could not be retrieved.", retryable: false },
    INVALID_STORAGE_BUCKET: {
      msg: "Storage bucket or profile resolution failed server-side isolation policy.",
      retryable: false,
    },
    OBJECT_GENERATION_MISMATCH: {
      msg: "Private storage object generation or ETag changed after upload/consent commitment.",
      retryable: false,
    },
    CONTENT_DIGEST_MISMATCH: {
      msg: "Server-recomputed manuscript, code, or PDF vision digest did not match job commitment.",
      retryable: false,
    },
    PAYLOAD_TOO_LARGE: {
      msg: "Manuscript or code payload exceeded inline or object-storage size cap.",
      retryable: false,
    },
    CANONICAL_VALIDATION_FAILED: {
      msg: "Server output failed canonical schema, anchor, evidence-state, or consistency validation.",
      retryable: false,
    },
    ATTESTATION_KEY_UNCONFIGURED: {
      msg: "Backend attestation signing key is not configured.",
      retryable: false,
    },
    ADJUDICATION_FAILED: { msg: "Server screening adjudication could not complete safely.", retryable: false },
    TRANSIENT_FIRESTORE_ERROR: {
      msg: "Transient database contention; job requeued with exponential backoff.",
      retryable: true,
    },
    TRANSIENT_STORAGE_ERROR: {
      msg: "Transient object-storage error; job requeued with exponential backoff.",
      retryable: true,
    },
    SIGNER_TRANSIENT_ERROR: {
      msg: "Transient signing service error; job requeued with exponential backoff.",
      retryable: true,
    },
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
      heartbeatCount: Number(snap.heartbeatCount || 0) + 1,
      updatedAt: new Date(nowMs),
    });
    return { extended: true, leaseExpiresAt: nextLeaseExpiresAt, leaseGeneration };
  });
}

/**
 * Starts a cancellable periodic lease-renewal loop while active worker stages run.
 * - Renews the lease on an interval (`heartbeatIntervalMs`).
 * - Enforces a maximum execution deadline (`maxExecutionDeadlineMs`) shorter than retry limits.
 * - Immediately stops and records the abort reason if `LEASE_LOST` or `EXECUTION_DEADLINE_EXCEEDED` occurs.
 * - Must always be stopped in a `finally` block so no timer outlives the job.
 */
function startPeriodicLeaseHeartbeat({
  store,
  userId,
  jobId,
  workerId,
  leaseGeneration,
  leaseDurationMs = DEFAULT_LEASE_DURATION_MS,
  heartbeatIntervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS,
  maxExecutionDeadlineMs = DEFAULT_MAX_EXECUTION_DEADLINE_MS,
  baseNowMs = Date.now(),
}) {
  const wallStartMs = Date.now();
  let stopped = false;
  let inFlight = false;
  let heartbeatCount = 0;
  let abortError = null;

  const currentLogicalNowMs = () => baseNowMs + Math.max(0, Date.now() - wallStartMs);

  const checkDeadline = () => {
    const elapsedMs = Date.now() - wallStartMs;
    if (elapsedMs > maxExecutionDeadlineMs) {
      abortError =
        abortError ||
        makeCodedError(
          "EXECUTION_DEADLINE_EXCEEDED",
          `Execution elapsed ${elapsedMs}ms exceeded maxExecutionDeadlineMs (${maxExecutionDeadlineMs}ms)`
        );
      stop();
    }
  };

  const pulseOnce = async () => {
    if (stopped || inFlight) return;
    checkDeadline();
    if (abortError) throw abortError;
    inFlight = true;
    try {
      await extendJobLease({
        store,
        userId,
        jobId,
        workerId,
        leaseGeneration,
        leaseDurationMs,
        nowMs: currentLogicalNowMs(),
      });
      heartbeatCount++;
    } catch (err) {
      abortError = err;
      stop();
      throw err;
    } finally {
      inFlight = false;
    }
  };

  const safeIntervalMs = Math.max(10, Number(heartbeatIntervalMs || DEFAULT_HEARTBEAT_INTERVAL_MS));
  const timer = setInterval(() => {
    pulseOnce().catch(() => {
      // Captured in abortError and surfaced by assertLeaseHealthy()
    });
  }, safeIntervalMs);
  if (timer && typeof timer.unref === "function") {
    timer.unref();
  }

  function stop() {
    if (!stopped) {
      stopped = true;
      clearInterval(timer);
    }
  }

  function assertLeaseHealthy() {
    checkDeadline();
    if (abortError) {
      throw abortError;
    }
  }

  return {
    pulseOnce,
    stop,
    assertLeaseHealthy,
    getHeartbeatCount: () => heartbeatCount,
    getAbortError: () => abortError,
  };
}

/**
 * Trusted server-side AnalysisJob processor with:
 * - Idempotent duplicate-trigger handling for already-COMPLETED jobs
 * - Exponential backoff retry scheduling (`nextRetryAt`) for transient errors
 * - Monotonic `leaseGeneration` tokens + cancellable periodic lease heartbeat (`startPeriodicLeaseHeartbeat`)
 * - Execution deadline enforcement (`maxExecutionDeadlineMs`)
 * - Server-side canonical consent record verification (`retrieveAndVerifyConsentRecord`)
 * - Server-only bucket isolation + upload completion receipt & object-generation verification
 * - Strict canonical validation (`validateCanonicalReviewBeforeSigning`) before ECDSA signing
 * - Immutable versioned revalidation lineage (`supersedesReviewId`, `revisionNumber`, `priorAttestationSha256`, `lineageCommitment`)
 */
async function processAnalysisJob({
  store,
  objectStore = null,
  userId,
  jobId,
  workerId = "paper-critic-gcf-worker-v3",
  signerConfig,
  runRefereeAdjudication = runServerRefereeAdjudication,
  signAttestationFn = signAttestation,
  leaseDurationMs = DEFAULT_LEASE_DURATION_MS,
  heartbeatIntervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS,
  maxExecutionDeadlineMs = DEFAULT_MAX_EXECUTION_DEADLINE_MS,
  retryBaseDelayMs = DEFAULT_RETRY_BASE_DELAY_MS,
  serverBucketName = process.env.PAPER_CRITIC_PRIVATE_BUCKET || "",
  nowMs = Date.now(),
}) {
  const jobPath = `users/${userId}/analysis_jobs/${jobId}`;
  let leasedJob = null;
  let idempotentCompletedResult = null;

  // Phase 1: Atomic lease acquisition, idempotent duplicate check, backoff gate, and nonce consumption
  try {
    leasedJob = await store.runTransaction(async (tx) => {
      const snap = await tx.get(jobPath);
      if (snap && snap.userId === userId && snap.jobId === jobId && snap.status === "COMPLETED") {
        idempotentCompletedResult = {
          status: "ALREADY_COMPLETED",
          idempotent: true,
          reviewId: String(snap.reviewId || `rev_${jobId}`),
          supersedesReviewId: snap.supersedesReviewId || null,
          revisionNumber: Number(snap.revisionNumber || 1),
        };
        return null;
      }

      const { isReclaimingStaleLease } = validateJobPreconditions(snap, userId, jobId, nowMs);

      const nextRetryAtMs = toMillis(snap.nextRetryAt);
      if (snap.status === "PENDING" && nextRetryAtMs > nowMs) {
        idempotentCompletedResult = {
          status: "DEFERRED_BACKOFF",
          retryable: true,
          retryAfterMs: nextRetryAtMs - nowMs,
          nextRetryAtMs,
        };
        return null;
      }

      const noncePath = `users/${userId}/analysis_nonces/${snap.nonce}`;
      const existingNonce = await tx.get(noncePath);

      if (existingNonce) {
        if (existingNonce.jobId !== jobId) {
          throw makeCodedError("NONCE_REPLAYED");
        }
      } else {
        tx.set(noncePath, {
          userId,
          jobId,
          nonce: snap.nonce,
          manuscriptSha256: String(snap.manuscriptSha256).toLowerCase(),
          consumedAt: new Date(nowMs),
        });
      }

      const nextAttemptCount = Number(snap.attemptCount || 0) + 1;
      const nextLeaseGeneration = Number(snap.leaseGeneration || 0) + 1;
      const leaseExpiresAt = new Date(nowMs + leaseDurationMs);
      const existingRecoveryEvents = Array.isArray(snap.recoveryEvents) ? snap.recoveryEvents : [];
      const recoveryEvents = isReclaimingStaleLease
        ? [
            ...existingRecoveryEvents,
            {
              type: "STALE_LEASE_RECLAIMED",
              previousLeaseOwner: snap.leaseOwner || "unknown",
              previousLeaseGeneration: Number(snap.leaseGeneration || 0),
              reclaimedBy: workerId,
              newLeaseGeneration: nextLeaseGeneration,
              attemptCount: nextAttemptCount,
              atMs: nowMs,
            },
          ]
        : existingRecoveryEvents;

      tx.update(jobPath, {
        status: "RUNNING",
        attemptCount: nextAttemptCount,
        leaseOwner: workerId,
        leaseGeneration: nextLeaseGeneration,
        leaseExpiresAt,
        lastHeartbeatAt: new Date(nowMs),
        heartbeatCount: Number(snap.heartbeatCount || 0),
        startedAt: new Date(nowMs),
        updatedAt: new Date(nowMs),
        recoveryEvents,
      });

      return {
        ...snap,
        status: "RUNNING",
        attemptCount: nextAttemptCount,
        leaseOwner: workerId,
        leaseGeneration: nextLeaseGeneration,
        leaseExpiresAt,
        recoveryEvents,
      };
    });
  } catch (preconditionErr) {
    const { errorCode, errorMessage } = sanitizeWorkerError(preconditionErr);
    const isNonTerminalSkip =
      errorCode === "JOB_ALREADY_RUNNING" || errorCode === "INVALID_STATUS" || errorCode === "INVALID_OWNER";
    if (!isNonTerminalSkip) {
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
        // Ignore secondary write conflict
      }
      return { status: "FAILED", retryable: false, errorCode, errorMessage };
    }
    return { status: "REJECTED", retryable: false, errorCode, errorMessage };
  }

  if (idempotentCompletedResult) {
    return idempotentCompletedResult;
  }

  // Start cancellable periodic lease heartbeat & execution deadline guard
  const heartbeat = startPeriodicLeaseHeartbeat({
    store,
    userId,
    jobId,
    workerId,
    leaseGeneration: leasedJob.leaseGeneration,
    leaseDurationMs,
    heartbeatIntervalMs,
    maxExecutionDeadlineMs,
    baseNowMs: nowMs,
  });

  // Phase 2: Retrieve & verify manuscript upload + canonical consent record + periodic heartbeat + adjudicate + validate + sign
  try {
    if (
      !signerConfig ||
      typeof signerConfig.privateKeyPem !== "string" ||
      !signerConfig.privateKeyPem.includes("PRIVATE KEY")
    ) {
      throw makeCodedError("ATTESTATION_KEY_UNCONFIGURED");
    }

    const executionContext = {
      leaseGeneration: leasedJob.leaseGeneration,
      idempotencyKey: leasedJob.idempotencyKey || `idem_${jobId}`,
      workerId,
      assertLeaseHealthy: () => heartbeat.assertLeaseHealthy(),
    };

    const contentBundle = await retrieveAndVerifyManuscriptUpload({
      store,
      objectStore,
      userId,
      job: leasedJob,
      nowMs,
      serverBucketName,
    });
    heartbeat.assertLeaseHealthy();

    const consentVerification = await retrieveAndVerifyConsentRecord({
      store,
      userId,
      job: leasedJob,
      expectedUploadId: contentBundle.uploadId,
      expectedManuscriptSha256: contentBundle.recomputedManuscriptSha256,
      expectedReplicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
      expectedPdfVisionDigestSha256: contentBundle.recomputedPdfVisionDigestSha256,
      expectedSupplementSha256: contentBundle.recomputedSupplementSha256 || "",
      expectedManuscriptObjectGeneration: contentBundle.verifiedManuscriptObjectGeneration || 0,
      nowMs,
      maxConsentAgeMs: MAX_CONSENT_AGE_MS,
    });

    // Immediate heartbeat pulse before long-running adjudication, while periodic interval continues in parallel
    await heartbeat.pulseOnce();

    const adjudication = await runRefereeAdjudication({
      job: leasedJob,
      uploadId: contentBundle.uploadId,
      uploadPath: contentBundle.uploadPath,
      uploadDoc: contentBundle.uploadDoc,
      manuscriptText: contentBundle.manuscriptText,
      supplementText: contentBundle.supplementText || "",
      replicationCodeText: contentBundle.replicationCodeText,
      pdfVisionManifestJson: contentBundle.pdfVisionManifestJson,
      pdfVisionState: contentBundle.pdfVisionState,
      recomputedManuscriptSha256: contentBundle.recomputedManuscriptSha256,
      recomputedSupplementSha256: contentBundle.recomputedSupplementSha256 || "",
      recomputedReplicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
      recomputedPdfVisionDigestSha256: contentBundle.recomputedPdfVisionDigestSha256,
      consentRecord: consentVerification.consentRecord,
      executionContext,
    });
    heartbeat.assertLeaseHealthy();
    if (!adjudication || typeof adjudication !== "object") {
      throw makeCodedError("ADJUDICATION_FAILED");
    }

    const analysisId = String(adjudication.analysisId || `srv-${jobId}`);
    const refereeDecision = String(adjudication.refereeDecision ?? "");
    const verdict = String(adjudication.verdict ?? "");
    const validationStatus = String(adjudication.validationStatus ?? "");
    const schemaVersion = Number(adjudication.schemaVersion || 5);

    const structuredFindingsJson =
      typeof adjudication.structuredFindingsJson === "string"
        ? adjudication.structuredFindingsJson
        : JSON.stringify(adjudication.findings || []);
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

    const { entries, auditCommitment } = buildServerAuditLog({
      analysisId,
      jobId,
      userId,
      manuscriptSha256: contentBundle.recomputedManuscriptSha256,
      refereeDecision,
      verdict,
      findingsChecksum,
      narrativeChecksum,
      timestampMs: nowMs,
    });

    // Resolve immutable versioned revalidation lineage if this job revalidates an existing review
    let supersedesReviewId = "";
    let priorAttestationSha256 = "";
    let revisionNumber = 1;
    let priorBookmarked = false;
    let priorPersonalNotes = "";

    if (leasedJob.revalidationOfReviewId) {
      supersedesReviewId = String(leasedJob.revalidationOfReviewId).trim();
      const priorReviewPath = `users/${userId}/reviews/${supersedesReviewId}`;
      const priorReview = await store.runTransaction(async (tx) => tx.get(priorReviewPath));
      if (priorReview && priorReview.userId === userId) {
        revisionNumber = Number(priorReview.revisionNumber || 1) + 1;
        priorAttestationSha256 = priorReview.serverAttestationJson
          ? sha256Hex(String(priorReview.serverAttestationJson))
          : "";
        priorBookmarked = Boolean(priorReview.bookmarked);
        priorPersonalNotes = String(priorReview.personalNotes || "");
      } else {
        revisionNumber = 2;
      }
    }

    const reviewId = supersedesReviewId
      ? `rev_${jobId}_v${revisionNumber}`
      : String(adjudication.reviewId || `rev_${jobId}`);
    const reviewPath = `users/${userId}/reviews/${reviewId}`;
    const lineageCommitment = supersedesReviewId
      ? sha256Hex(
          `LINEAGE_V1|${userId}|${supersedesReviewId}|${reviewId}|${revisionNumber}|${priorAttestationSha256}|${contentBundle.recomputedManuscriptSha256}`
        )
      : "";

    const resolvedEngineManifest =
      adjudication.engineManifest && typeof adjudication.engineManifest === "object"
        ? adjudication.engineManifest
        : buildServerEngineManifest();
    const resolvedEngineManifestSha256 = String(
      adjudication.engineManifestSha256 || resolvedEngineManifest.engineManifestSha256 || ""
    ).toLowerCase();
    const resolvedEngineManifestJson =
      typeof adjudication.engineManifestJson === "string" && adjudication.engineManifestJson.trim()
        ? adjudication.engineManifestJson
        : JSON.stringify(resolvedEngineManifest);

    const expertGatePassed = Boolean(
      adjudication.humanAdjudicationVerified === true && adjudication.externalBenchmarkValidated === true
    );
    const scores = adjudication.scores && typeof adjudication.scores === "object" ? adjudication.scores : {};
    const isUnassessed = verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT" || !expertGatePassed;
    const methodologyScore = scores.methodologyScore !== undefined ? scores.methodologyScore : 0;
    const significanceScore = scores.significanceScore !== undefined ? scores.significanceScore : 0;
    const clarityScore = scores.clarityScore !== undefined ? scores.clarityScore : 0;
    const originalityScore = scores.originalityScore !== undefined ? scores.originalityScore : 0;
    const mathRigorScore = scores.mathRigorScore !== undefined ? scores.mathRigorScore : 0;
    const reproducibilityScore = scores.reproducibilityScore !== undefined ? scores.reproducibilityScore : 0;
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
    const resolvedScoreStatus = String(
      adjudication.scoreStatus ||
        (verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
          ? ALLOWED_SCORE_STATUSES.NOT_ASSESSED
          : expertGatePassed
            ? ALLOWED_SCORE_STATUSES.EXPERT_CALIBRATED
            : ALLOWED_SCORE_STATUSES.SCREENING_SIGNAL)
    );
    const resolvedScoreValue =
      resolvedScoreStatus === ALLOWED_SCORE_STATUSES.EXPERT_CALIBRATED ? credibilityScore : null;
    const resolvedCompositeScore =
      resolvedScoreStatus === ALLOWED_SCORE_STATUSES.EXPERT_CALIBRATED ? credibilityScore : null;
    const resolvedCodeReproState = String(
      adjudication.codeReproducibilityState ||
        (contentBundle.recomputedReplicationCodeSha256
          ? ALLOWED_CODE_REPRO_STATES.CODE_BOUND_NOT_EXECUTED
          : ALLOWED_CODE_REPRO_STATES.CODE_NOT_SUPPLIED)
    );

    const manifestJson = JSON.stringify({
      analysisId,
      manuscriptSha256: contentBundle.recomputedManuscriptSha256,
      manuscriptObjectGeneration: contentBundle.verifiedManuscriptObjectGeneration || 0,
      manuscriptObjectEtag: contentBundle.verifiedManuscriptObjectEtag || "",
      replicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
      supplementSha256: contentBundle.recomputedSupplementSha256 || "",
      codeReproducibilityState: resolvedCodeReproState,
      pdfVisionDigest: contentBundle.recomputedPdfVisionDigestSha256,
      pdfVisionState: contentBundle.pdfVisionState?.state || "NOT_SUPPLIED",
      providerRoute: String(adjudication.providerRoute || "PaperCriticAutomatedScreeningV3"),
      modelId: String(adjudication.modelId || "automated-screening-engine-v3"),
      engineRole: String(
        adjudication.engineRole ||
          "manuscript-bound automated screening and audit assistant with cryptographic provenance; human scientific adjudication required"
      ),
      scoringStatus: String(adjudication.scoringStatus || "SCREENING_SIGNALS_ONLY"),
      scoreStatus: resolvedScoreStatus,
      scoreValue: resolvedScoreValue,
      compositeScore: resolvedCompositeScore,
      engineManifestSha256: resolvedEngineManifestSha256,
      engineManifest: resolvedEngineManifest,
      humanAdjudicationRequired: true,
      externallyValidated: false,
      fallbackHistory: [],
      promptVersion: "v8-automated-screening",
      rulesetVersion: "referee-v8",
      appVersion: "backend-4.0",
      canonicalContractVersion: "paper-critic-result-contract-v1",
      sourceCommit: String(
        resolvedEngineManifest?.sourceCommit ||
          process.env.PAPER_CRITIC_SOURCE_COMMIT ||
          process.env.GITHUB_SHA ||
          "unpinned-local-build"
      ),
      startedAtMs: nowMs,
      completedAtMs: nowMs,
      consentRecordPath: consentVerification.consentRecordPath,
      consentDigestAtApproval: consentVerification.recomputedConsentDigest,
      consentReviewMode: consentVerification.consentRecord.reviewMode,
      consentPurpose: consentVerification.consentRecord.purpose,
      consentPolicyVersion: consentVerification.consentRecord.policyVersion,
      consentTermsVersion: consentVerification.consentRecord.termsVersion,
      consentVerified: true,
      revisionNumber,
      supersedesReviewId,
      priorAttestationSha256,
      lineageCommitment,
    });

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
      scoreStatus: resolvedScoreStatus,
      scoreValue: resolvedScoreValue,
      compositeScore: resolvedCompositeScore,
      codeReproducibilityState: resolvedCodeReproState,
      engineManifestJson: resolvedEngineManifestJson,
      engineManifestSha256: resolvedEngineManifestSha256,
      medicalAuditDossierJson: String(adjudication.medicalAuditDossierJson ?? ""),
      seniorClinicianSummary: String(adjudication.seniorClinicianSummary ?? ""),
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
      bookmarked: priorBookmarked,
      personalNotes: priorPersonalNotes,
      revisionNumber,
      supersedesReviewId,
      priorAttestationSha256,
      lineageCommitment,
      supplementFileName: String(contentBundle.uploadDoc?.supplementFileName || adjudication.supplementFileName || ""),
      supplementSha256: String(contentBundle.recomputedSupplementSha256 || ""),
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

    heartbeat.assertLeaseHealthy();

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
      tx.set(reviewPath, reviewDoc);
      tx.update(jobPath, {
        status: "COMPLETED",
        reviewId,
        supersedesReviewId: supersedesReviewId || null,
        revisionNumber,
        lineageCommitment: lineageCommitment || null,
        attestedAt: new Date(nowMs),
        completedAt: new Date(nowMs),
        updatedAt: new Date(nowMs),
        retentionDeleteAfter: new Date(nowMs + 30 * 24 * 60 * 60 * 1000),
      });
    });

    if (idempotentReplay) {
      return {
        status: "ALREADY_COMPLETED",
        idempotent: true,
        reviewId,
        supersedesReviewId: supersedesReviewId || null,
        revisionNumber,
      };
    }
    return {
      status: "COMPLETED",
      reviewId,
      supersedesReviewId: supersedesReviewId || null,
      revisionNumber,
      lineageCommitment: lineageCommitment || null,
      attestation,
      reviewDoc,
      leaseGeneration: leasedJob.leaseGeneration,
      heartbeatCount: heartbeat.getHeartbeatCount(),
    };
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
  } finally {
    heartbeat.stop();
  }
}

/**
 * Scheduled reaper that atomically recovers stranded RUNNING jobs whose `leaseExpiresAt <= nowMs`.
 * Supports paginated scanning across multiple pages (`fetchPagePaths`) and returns backlog health metrics.
 */
async function reapStaleRunningJobs({
  store,
  candidateJobPaths = null,
  fetchPagePaths = null,
  pageSize = 100,
  maxPages = 10,
  slaMaxStaleLeaseAgeMs = 15 * 60 * 1000,
  reaperId = "paper-critic-reaper-v3",
  retryBaseDelayMs = DEFAULT_RETRY_BASE_DELAY_MS,
  nowMs = Date.now(),
}) {
  const summary = {
    inspected: 0,
    requeued: 0,
    failed: 0,
    skippedActive: 0,
    pagesScanned: 0,
    oldestOutstandingAgeMs: 0,
    oldestStaleAgeMs: 0,
    slaBreached: false,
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
  } else if (Array.isArray(candidateJobPaths)) {
    for (let i = 0; i < candidateJobPaths.length; i += pageSize) {
      pages.push(candidateJobPaths.slice(i, i + pageSize));
      summary.pagesScanned++;
      if (summary.pagesScanned >= maxPages) break;
    }
  }

  for (const pagePaths of pages) {
    for (const jobPath of pagePaths) {
      summary.inspected++;
      await store.runTransaction(async (tx) => {
        const job = await tx.get(jobPath);
        if (!job || job.status !== "RUNNING") return;
        const leaseExpiresAtMs = toMillis(job.leaseExpiresAt);
        if (leaseExpiresAtMs > nowMs) {
          summary.skippedActive++;
          return;
        }
        const staleAgeMs = Math.max(0, nowMs - leaseExpiresAtMs);
        if (staleAgeMs > summary.oldestOutstandingAgeMs) {
          summary.oldestOutstandingAgeMs = staleAgeMs;
          summary.oldestStaleAgeMs = staleAgeMs;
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
  }

  summary.slaBreached = summary.oldestOutstandingAgeMs > slaMaxStaleLeaseAgeMs;
  return summary;
}

module.exports = {
  processAnalysisJob,
  extendJobLease,
  startPeriodicLeaseHeartbeat,
  reapStaleRunningJobs,
  validateJobPreconditions,
  classifyWorkerError,
  sanitizeWorkerError,
  computeExponentialBackoffMs,
  MAX_CONSENT_AGE_MS,
  MAX_ATTEMPTS,
  DEFAULT_LEASE_DURATION_MS,
  DEFAULT_HEARTBEAT_INTERVAL_MS,
  DEFAULT_MAX_EXECUTION_DEADLINE_MS,
  DEFAULT_RETRY_BASE_DELAY_MS,
};
