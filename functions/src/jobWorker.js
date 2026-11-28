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
    INVALID_STATUS: "Job is no longer eligible for execution.",
    JOB_ALREADY_RUNNING: "Analysis job is actively leased by another worker.",
    INVALID_DIGEST: "Manuscript or consent SHA-256 binding is malformed.",
    INVALID_REVIEW_MODE: "Unsupported appraisal reviewMode requested.",
    INVALID_NONCE: "Job replay-protection nonce is missing or malformed.",
    NONCE_REPLAYED: "Job submission nonce was already consumed (replay blocked).",
    JOB_EXPIRED: "Analysis job expired before execution began.",
    CONSENT_STALE: "Remote inference consent approval is stale (>24h) or invalid.",
    MAX_ATTEMPTS_EXCEEDED: "Analysis job exceeded maximum retry attempts.",
    CONTENT_UNAVAILABLE: "Authenticated manuscript upload could not be retrieved.",
    CONTENT_DIGEST_MISMATCH: "Server-recomputed manuscript, code, or PDF vision digest did not match job commitment.",
    CANONICAL_VALIDATION_FAILED: "Server referee output failed canonical schema, anchor, or consistency validation.",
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

function makeCodedError(code, detail) {
  const err = new Error(detail ? `${code}: ${detail}` : code);
  err.code = code;
  return err;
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
 * Trusted server-side AnalysisJob processor.
 * Uses atomic transactions to:
 * 1. Validate owner, digests, manuscriptUploadPath, nonce uniqueness (with same-job stale-lease
 *    reclamation), expiry, consent freshness, and lease bounds (`leaseExpiresAt`).
 * 2. Lease & transition `PENDING` (or expired `RUNNING`) -> `RUNNING` with `leaseOwner`,
 *    `leaseExpiresAt`, incremented `attemptCount`, and recovery audit event if reclaimed.
 * 3. Retrieve authenticated manuscript upload from Firestore, recompute all content & PDF vision
 *    SHA-256 digests server-side, and run real referee adjudication.
 * 4. Run strict server-only `validateCanonicalReviewBeforeSigning` across schema, verdict allowlist,
 *    score ranges/composite math, source-anchored findings, digest equality, and 9-stage audit chain.
 * 5. Cryptographically sign `ServerAttestation` with ECDSA P-256 (`SHA256withECDSA`) ONLY after
 *    canonical validation passes, then atomically persist review + `COMPLETED` job state.
 */
async function processAnalysisJob({
  store,
  userId,
  jobId,
  workerId = "paper-critic-worker-v2",
  signerConfig,
  runRefereeAdjudication = runServerRefereeAdjudication,
  leaseDurationMs = DEFAULT_LEASE_DURATION_MS,
  nowMs = Date.now(),
}) {
  const jobPath = `users/${userId}/analysis_jobs/${jobId}`;
  let leasedJob = null;
  let reclaimedFromOwner = null;

  try {
    // Phase 1: Atomic validation + replay nonce consumption + lease acquisition (or stale-lease reclamation)
    leasedJob = await store.runTransaction(async (tx) => {
      const currentJob = await tx.get(jobPath);
      const { isReclaimingStaleLease } = validateJobPreconditions(currentJob, userId, jobId, nowMs);

      const noncePath = `users/${userId}/analysis_nonces/${currentJob.nonce}`;
      const existingNonce = await tx.get(noncePath);
      if (existingNonce) {
        if (!(isReclaimingStaleLease && existingNonce.jobId === jobId && existingNonce.userId === userId)) {
          throw makeCodedError("NONCE_REPLAYED");
        }
      }

      const nextAttempts = Number(currentJob.attemptCount || 0) + 1;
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
        leaseAcquiredAt: new Date(nowMs),
        leaseExpiresAt,
        attemptCount: nextAttempts,
        recoveryEvents,
        updatedAt: new Date(nowMs),
      });

      return {
        ...currentJob,
        status: "RUNNING",
        attemptCount: nextAttempts,
        leaseOwner: workerId,
        leaseExpiresAt,
        recoveryEvents,
      };
    });
  } catch (err) {
    const { errorCode, errorMessage } = sanitizeWorkerError(err);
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

  // Phase 2: Retrieve authenticated manuscript content, recompute all digests, run referee, validate canonically, sign
  try {
    const contentBundle = await retrieveAndVerifyManuscriptUpload({
      store,
      userId,
      job: leasedJob,
    });

    const adjudication = await runRefereeAdjudication({
      job: leasedJob,
      ...contentBundle,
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
      ? `job=${jobId}|manuscript=${contentBundle.recomputedManuscriptSha256.slice(0, 12)}|reclaimedFrom=${reclaimedFromOwner}|attempt=${leasedJob.attemptCount}`
      : `job=${jobId}|manuscript=${contentBundle.recomputedManuscriptSha256.slice(0, 12)}|attempt=${leasedJob.attemptCount}`;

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
        { stageCode: "STAGE_9_REPORT_GENERATION_AND_PROVENANCE", eventType: "STAGE_COMPLETED", payloadSummary: `attested=${validationStatus}|narrative=${narrativeChecksum.slice(0, 12)}` },
      ],
      timestampMs: nowMs,
    });

    const manifestJson = JSON.stringify({
      analysisId,
      manuscriptSha256: contentBundle.recomputedManuscriptSha256,
      replicationCodeSha256: contentBundle.recomputedReplicationCodeSha256,
      pdfVisionDigest: contentBundle.recomputedPdfVisionDigestSha256,
      providerRoute: String(adjudication.providerRoute || "PaperCriticBackendRefereeV2"),
      modelId: String(adjudication.modelId || "deterministic-server-referee-v2"),
      fallbackHistory: [],
      promptVersion: "v6-server-verified",
      rulesetVersion: "referee-v6",
      appVersion: "backend-2.0",
      startedAtMs: nowMs,
      completedAtMs: nowMs,
      consentDigestAtApproval: leasedJob.consentDigestAtApproval,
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
    });
    if (!validation.valid) {
      const err = makeCodedError("CANONICAL_VALIDATION_FAILED", validation.errors.join(" | "));
      err.validationErrors = validation.errors;
      throw err;
    }

    const attestationTtlMs = Number(signerConfig.ttlMs || DEFAULT_ATTESTATION_TTL_MS);
    const attestation = signAttestation(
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

    // Phase 3: Atomic persistence of attested review + COMPLETED job state
    await store.runTransaction(async (tx) => {
      const freshJob = await tx.get(jobPath);
      if (!freshJob || freshJob.status !== "RUNNING" || freshJob.leaseOwner !== workerId) {
        throw makeCodedError("INVALID_STATUS");
      }
      // Preserve existing user annotations (bookmarked, personalNotes, createdAt) on server revalidation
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

    return { status: "COMPLETED", reviewId, attestation, reviewDoc };
  } catch (err) {
    const { errorCode, errorMessage } = sanitizeWorkerError(err);
    await store.runTransaction(async (tx) => {
      const freshJob = await tx.get(jobPath);
      if (freshJob && freshJob.userId === userId && freshJob.status === "RUNNING" && freshJob.leaseOwner === workerId) {
        tx.update(jobPath, {
          status: "FAILED",
          errorCode,
          errorMessage,
          failedAt: new Date(nowMs),
          updatedAt: new Date(nowMs),
        });
      }
    });
    return {
      status: "FAILED",
      errorCode,
      errorMessage,
      validationErrors: Array.isArray(err.validationErrors) ? err.validationErrors : undefined,
    };
  }
}

/**
 * Scheduled reaper that atomically recovers stranded RUNNING jobs whose `leaseExpiresAt <= nowMs`.
 * - If `attemptCount < MAX_ATTEMPTS` and job has not expired: resets to `PENDING` with a
 *   `STALE_LEASE_REQUEUED` recovery audit event so a worker can reclaim and execute it.
 * - If `attemptCount >= MAX_ATTEMPTS` or job `expiresAt <= nowMs`: transitions to `FAILED` with
 *   a `STALE_LEASE_EXHAUSTED` recovery audit event.
 */
async function reapStaleRunningJobs({
  store,
  candidateJobPaths,
  reaperId = "paper-critic-reaper-v1",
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
        tx.update(jobPath, {
          status: "PENDING",
          leaseOwner: null,
          leaseExpiresAt: null,
          recoveryEvents: [
            ...existingEvents,
            {
              type: "STALE_LEASE_REQUEUED",
              previousLeaseOwner: job.leaseOwner || "unknown",
              reaperId,
              attemptCount: attempts,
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
  reapStaleRunningJobs,
  validateJobPreconditions,
  sanitizeWorkerError,
  MAX_CONSENT_AGE_MS,
  MAX_ATTEMPTS,
  DEFAULT_LEASE_DURATION_MS,
};
