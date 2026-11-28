"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");

const {
  sha256Hex,
  buildCanonicalSigningPayload,
  verifyAttestation,
  exportSpkiBase64FromPublicKey,
} = require("../src/attestationSigner");
const {
  processAnalysisJob,
  reapStaleRunningJobs,
  MAX_CONSENT_AGE_MS,
  MAX_ATTEMPTS,
} = require("../src/jobWorker");

function createInMemoryStore(initialDocs = {}) {
  const docs = new Map(Object.entries(initialDocs));
  return {
    docs,
    async runTransaction(fn) {
      const staged = new Map(docs);
      const tx = {
        async get(path) {
          const val = staged.get(path);
          return val ? structuredClone(val) : null;
        },
        set(path, data) {
          staged.set(path, structuredClone(data));
        },
        update(path, patch) {
          const cur = staged.get(path);
          if (!cur) throw new Error(`Document not found: ${path}`);
          staged.set(path, structuredClone({ ...cur, ...patch }));
        },
      };
      const result = await fn(tx);
      docs.clear();
      for (const [k, v] of staged.entries()) docs.set(k, v);
      return result;
    },
  };
}

function generateTestKeyPair() {
  return crypto.generateKeyPairSync("ec", {
    namedCurve: "prime256v1",
    publicKeyEncoding: { type: "spki", format: "pem" },
    privateKeyEncoding: { type: "pkcs8", format: "pem" },
  });
}

const CLEAN_RCT_MANUSCRIPT = `[PAGE 1]
Title: Multicenter Double-Blind Randomized Trial of Drug A in Hospitalized Adults
Authors: Elena Vance, Marcus Chen, Priya Nair
Abstract
We evaluated Drug A versus placebo in 400 hospitalized adults in a pre-registered trial (NCT05512345).
Methods
This randomized, double-blind, placebo-controlled trial enrolled 400 hospitalized adult patients across 12 centers (NCT05512345), with masked outcome adjudication, intention-to-treat multivariable Cox regression, and reproducible analysis scripts published on github.com/example/drug-a-rct.
[PAGE 2]
Results
Table 1 reports primary outcomes. Enrolled 400 patients, lost to follow-up 0 patients, analyzed 400 patients. Drug A reduced 90-day mortality compared with placebo: HR 0.72 (95% CI 0.56 to 0.92, p = 0.01). In the binary 2x2 table, mortality occurred in 20/200 vs 40/200 patients (OR 0.44, 95% CI 0.25 to 0.79, p = 0.006).
Discussion
Drug A demonstrated statistically consistent benefit with complete follow-up.
References
1. CONSORT 2025 Statement.`;

const FLAWED_STUDY_MANUSCRIPT = `[PAGE 1]
Title: Retrospective Machine Learning Risk Model for Cardiac Mortality
Authors: J. Doe, A. Roe
Abstract
We developed a machine learning model to predict inpatient cardiac mortality.
Methods
We conducted a retrospective cohort study of 300 patients without external validation and performed feature selection on the full dataset before cross-validation; data were normalized before splitting into training and test folds.
[PAGE 2]
Results
Table 1 summarizes model performance and subgroup outcomes. Enrolled 300 patients, excluded 20 patients, analyzed 250 patients. Subgroup mortality showed HR 0.65 (95% CI 0.80 to 1.25, p = 0.002) and binary counts 30/100 vs 30/100 patients (OR 2.85, 95% CI 1.40 to 5.80, p = 0.003). Overall complication rate was 118%.
Discussion
Our model achieved high discrimination.
References
1. TRIPOD Statement.`;

function makeUploadAndJob({
  userId = "uid-alice",
  jobId = "job-001",
  uploadId = "upload-001",
  manuscriptText = CLEAN_RCT_MANUSCRIPT,
  replicationCodeText = "# R script: coxph(Surv(time, status) ~ arm)",
  pdfVisionManifestJson = "",
  jobOverrides = {},
  nowMs = 1_750_000_000_000,
}) {
  const manuscriptSha256 = sha256Hex(manuscriptText);
  const replicationCodeSha256 = sha256Hex(replicationCodeText);
  const uploadPath = `users/${userId}/manuscript_uploads/${uploadId}`;
  const uploadDoc = {
    userId,
    uploadId,
    manuscriptText,
    replicationCodeText,
    pdfVisionManifestJson,
    declaredManuscriptSha256: manuscriptSha256,
    declaredReplicationCodeSha256: replicationCodeSha256,
    createdAt: new Date(nowMs - 10_000),
  };
  const job = {
    userId,
    jobId,
    status: "PENDING",
    manuscriptSha256,
    manuscriptUploadPath: uploadPath,
    replicationCodeSha256,
    consentDigestAtApproval: sha256Hex(`consent|${manuscriptSha256}`),
    reviewMode: "POST_PUBLICATION_APPRAISAL",
    nonce: `nonce_${jobId}_abcdef0123456789`,
    attemptCount: 0,
    createdAt: new Date(nowMs - 5_000),
    consentApprovedAt: new Date(nowMs - 60_000),
    expiresAt: new Date(nowMs + 60 * 60_000),
    ...jobOverrides,
  };
  return { uploadPath, uploadDoc, job };
}

test("Real backend referee produces materially different attested findings, scores, and verdicts for two distinct manuscripts", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey, publicKey } = generateTestKeyPair();
  const spkiBase64 = exportSpkiBase64FromPublicKey(publicKey);

  const clean = makeUploadAndJob({
    jobId: "job-clean-rct",
    uploadId: "up-clean-rct",
    manuscriptText: CLEAN_RCT_MANUSCRIPT,
    nowMs,
  });
  const flawed = makeUploadAndJob({
    jobId: "job-flawed-ml",
    uploadId: "up-flawed-ml",
    manuscriptText: FLAWED_STUDY_MANUSCRIPT,
    replicationCodeText: "",
    nowMs,
  });

  const store = createInMemoryStore({
    [clean.uploadPath]: clean.uploadDoc,
    [`users/uid-alice/analysis_jobs/${clean.job.jobId}`]: clean.job,
    [flawed.uploadPath]: flawed.uploadDoc,
    [`users/uid-alice/analysis_jobs/${flawed.job.jobId}`]: flawed.job,
  });

  const signerConfig = {
    privateKeyPem: privateKey,
    keyId: "test-k1",
    issuer: "paper-critic-backend",
    ttlMs: 86_400_000,
  };

  const rClean = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: clean.job.jobId,
    workerId: "worker-real-1",
    nowMs,
    signerConfig,
  });
  const rFlawed = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: flawed.job.jobId,
    workerId: "worker-real-2",
    nowMs: nowMs + 500,
    signerConfig,
  });

  assert.equal(rClean.status, "COMPLETED");
  assert.equal(rFlawed.status, "COMPLETED");

  const docClean = store.docs.get(`users/uid-alice/reviews/${rClean.reviewId}`);
  const docFlawed = store.docs.get(`users/uid-alice/reviews/${rFlawed.reviewId}`);

  // Distinct titles, digests, verdicts, scores, and non-empty source-anchored findings
  assert.notEqual(docClean.title, docFlawed.title);
  assert.notEqual(docClean.findingsChecksum, docFlawed.findingsChecksum);
  assert.notEqual(docClean.credibilityScore, docFlawed.credibilityScore);
  assert.ok(docClean.credibilityScore > docFlawed.credibilityScore, "Clean RCT must score strictly higher than flawed study");
  assert.equal(docClean.refereeDecision, "VERIFIED_NO_MAJOR_CONCERNS");
  assert.equal(docClean.validationStatus, "VERIFIED");
  assert.equal(docFlawed.refereeDecision, "MAJOR_UNRESOLVED_CONCERNS");
  assert.equal(docFlawed.validationStatus, "ADJUDICATED_WITH_CAVEATS");

  const cleanFindings = JSON.parse(docClean.structuredFindingsJson);
  const flawedFindings = JSON.parse(docFlawed.structuredFindingsJson);
  assert.ok(cleanFindings.length >= 2);
  assert.ok(flawedFindings.some((f) => f.severity === "CRITICAL"));
  assert.ok(flawedFindings.some((f) => /Impossible Confidence Interval|2x2 Odds Ratio|Data Leakage|Impossible Proportion/i.test(f.title)));

  // Both attestations verify cryptographically against pinned SPKI public key
  for (const [doc, job] of [[docClean, clean.job], [docFlawed, flawed.job]]) {
    const att = JSON.parse(doc.serverAttestationJson);
    assert.equal(
      verifyAttestation(
        att,
        {
          ownerUid: "uid-alice",
          jobId: job.jobId,
          analysisId: `srv-${job.jobId}`,
          manuscriptSha256: job.manuscriptSha256,
          auditCommitment: doc.auditCommitment,
          findingsChecksum: doc.findingsChecksum,
          narrativeChecksum: doc.narrativeChecksum,
          refereeDecision: doc.refereeDecision,
          verdict: doc.verdict,
          validationStatus: doc.validationStatus,
          schemaVersion: 5,
        },
        spkiBase64,
        nowMs + 2000
      ),
      true
    );
  }
});

test("Worker rejects canned callbacks, empty findings, invalid score/verdict combinations, and malformed server outputs before signing", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  // Case A: Canned callback returning empty findings [] and generic placeholder title
  const c1 = makeUploadAndJob({ jobId: "job-canned", uploadId: "up-canned", nowMs });
  const store1 = createInMemoryStore({
    [c1.uploadPath]: c1.uploadDoc,
    "users/uid-alice/analysis_jobs/job-canned": c1.job,
  });
  const resCanned = await processAnalysisJob({
    store: store1,
    userId: "uid-alice",
    jobId: "job-canned",
    nowMs,
    signerConfig,
    runRefereeAdjudication: async () => ({
      analysisId: "srv-job-canned",
      refereeDecision: "VERIFIED_WITH_MINOR_CONCERNS",
      verdict: "SOUND_WITH_CAVEATS",
      validationStatus: "ADJUDICATED_WITH_CAVEATS",
      structuredFindingsJson: "[]",
      title: "Server-Attested Manuscript Appraisal",
      authors: "Verified via Backend Job",
      abstractSummary: "Server-adjudicated manuscript summary.",
      blueTeamVerification: "Server verification complete.",
      redTeamCritique: "Server red-team audit complete.",
      editorNote: "Server editorial note complete.",
      formattedDossier: "Canned dossier",
      scores: { methodologyScore: 8, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
      refereeConfidence: 4,
      extractionConfidence: 5,
      abstentionSummaryJson: '{"shouldAbstainFromVerifiedVerdict":false}',
      readinessSummaryJson: '{"readiness":"READY","methodsPresent":true,"resultsPresent":true}',
      refereeCoverageJson: '{"standardizedLabel":"Complete quantitative coverage"}',
    }),
  });
  assert.equal(resCanned.status, "FAILED");
  assert.equal(resCanned.errorCode, "CANONICAL_VALIDATION_FAILED");
  assert.equal(store1.docs.get("users/uid-alice/reviews/rev_job-canned"), undefined, "No review may be persisted when validation fails");

  // Case B: Contradictory VERIFIED_NO_MAJOR_CONCERNS + REJECT + out-of-range score 15 + unanchored finding
  const c2 = makeUploadAndJob({ jobId: "job-bad-combo", uploadId: "up-bad-combo", nowMs });
  const store2 = createInMemoryStore({
    [c2.uploadPath]: c2.uploadDoc,
    "users/uid-alice/analysis_jobs/job-bad-combo": c2.job,
  });
  const resBadCombo = await processAnalysisJob({
    store: store2,
    userId: "uid-alice",
    jobId: "job-bad-combo",
    nowMs,
    signerConfig,
    runRefereeAdjudication: async () => ({
      analysisId: "srv-job-bad-combo",
      refereeDecision: "VERIFIED_NO_MAJOR_CONCERNS",
      verdict: "REJECT",
      validationStatus: "VERIFIED",
      structuredFindingsJson: JSON.stringify([
        { id: "FAKE-1", title: "Fabricated quote", status: "VERIFIED", supportingEvidence: [{ exactQuote: "This quote is nowhere in manuscript", exactQuoteSha256: sha256Hex("This quote is nowhere in manuscript") }] },
      ]),
      title: "Real Paper Title",
      authors: "Real Author",
      abstractSummary: "Unique manuscript summary.",
      blueTeamVerification: "Blue team verification.",
      redTeamCritique: "Red team critique.",
      editorNote: "Editorial note.",
      formattedDossier: "Dossier body",
      scores: { methodologyScore: 15, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
      credibilityScore: 99,
      refereeConfidence: 4,
      extractionConfidence: 5,
      abstentionSummaryJson: '{"shouldAbstainFromVerifiedVerdict":true}',
      readinessSummaryJson: '{"readiness":"INCOMPLETE","methodsPresent":false,"resultsPresent":false}',
      refereeCoverageJson: '{"standardizedLabel":"Complete quantitative coverage","pagesOmitted":2}',
    }),
  });
  assert.equal(resBadCombo.status, "FAILED");
  assert.equal(resBadCombo.errorCode, "CANONICAL_VALIDATION_FAILED");
  assert.equal(store2.docs.get("users/uid-alice/reviews/rev_job-bad-combo"), undefined);
});

test("Worker refuses attestation when manuscript content is missing or digest disagrees with job commitment", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  // Missing upload object
  const missing = makeUploadAndJob({ jobId: "job-missing-content", uploadId: "up-missing", nowMs });
  const storeMissing = createInMemoryStore({
    "users/uid-alice/analysis_jobs/job-missing-content": missing.job,
  });
  const rMissing = await processAnalysisJob({
    store: storeMissing,
    userId: "uid-alice",
    jobId: "job-missing-content",
    nowMs,
    signerConfig,
  });
  assert.equal(rMissing.status, "FAILED");
  assert.equal(rMissing.errorCode, "CONTENT_UNAVAILABLE");

  // Tampered upload text (SHA-256 no longer matches job.manuscriptSha256)
  const tampered = makeUploadAndJob({ jobId: "job-tampered-content", uploadId: "up-tampered", nowMs });
  const storeTampered = createInMemoryStore({
    [tampered.uploadPath]: { ...tampered.uploadDoc, manuscriptText: `${tampered.uploadDoc.manuscriptText}\nTAMPERED_AFTER_CONSENT` },
    "users/uid-alice/analysis_jobs/job-tampered-content": tampered.job,
  });
  const rTampered = await processAnalysisJob({
    store: storeTampered,
    userId: "uid-alice",
    jobId: "job-tampered-content",
    nowMs,
    signerConfig,
  });
  assert.equal(rTampered.status, "FAILED");
  assert.equal(rTampered.errorCode, "CONTENT_DIGEST_MISMATCH");
});

test("Stale RUNNING lease reclamation, active-lease protection, scheduled reaper, and max-attempt cap", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey, publicKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  const bundle = makeUploadAndJob({
    jobId: "job-lease-1",
    uploadId: "up-lease-1",
    nowMs,
    jobOverrides: {
      status: "RUNNING",
      attemptCount: 1,
      leaseOwner: "crashed-worker-1",
      leaseAcquiredAt: new Date(nowMs - 400_000),
      leaseExpiresAt: new Date(nowMs + 60_000), // Still active!
    },
  });
  const store = createInMemoryStore({
    [bundle.uploadPath]: bundle.uploadDoc,
    "users/uid-alice/analysis_jobs/job-lease-1": bundle.job,
    [`users/uid-alice/analysis_nonces/${bundle.job.nonce}`]: {
      userId: "uid-alice",
      jobId: "job-lease-1",
      consumedAt: new Date(nowMs - 400_000),
    },
  });

  // 1. Active lease MUST NOT be clobbered
  const activeAttempt = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-lease-1",
    workerId: "worker-2",
    nowMs,
    signerConfig,
  });
  assert.equal(activeAttempt.status, "FAILED");
  assert.equal(activeAttempt.errorCode, "JOB_ALREADY_RUNNING");
  assert.equal(store.docs.get("users/uid-alice/analysis_jobs/job-lease-1").status, "RUNNING");

  // 2. Once leaseExpiresAt passes, worker-2 atomically reclaims and completes with recovery audit event
  const reclaimed = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-lease-1",
    workerId: "worker-2",
    nowMs: nowMs + 120_000,
    signerConfig,
  });
  assert.equal(reclaimed.status, "COMPLETED");
  const finalJob = store.docs.get("users/uid-alice/analysis_jobs/job-lease-1");
  assert.equal(finalJob.attemptCount, 2);
  assert.equal(finalJob.leaseOwner, "worker-2");
  assert.ok(finalJob.recoveryEvents.some((e) => e.type === "STALE_LEASE_RECLAIMED"));
  const auditEntries = JSON.parse(reclaimed.reviewDoc.auditLogJson);
  assert.equal(auditEntries[0].eventType, "LEASE_RECOVERY_COMPLETED");

  // 3. Scheduled reaper requeues recoverable stale job and fails max-attempt exhausted job
  const bRetry = makeUploadAndJob({
    jobId: "job-reap-retry",
    uploadId: "up-r1",
    nowMs,
    jobOverrides: {
      status: "RUNNING",
      attemptCount: 1,
      leaseOwner: "dead-w1",
      leaseExpiresAt: new Date(nowMs - 10_000),
    },
  });
  const bExhausted = makeUploadAndJob({
    jobId: "job-reap-exhaust",
    uploadId: "up-r2",
    nowMs,
    jobOverrides: {
      status: "RUNNING",
      attemptCount: MAX_ATTEMPTS,
      leaseOwner: "dead-w2",
      leaseExpiresAt: new Date(nowMs - 10_000),
    },
  });
  const reapStore = createInMemoryStore({
    "users/uid-alice/analysis_jobs/job-reap-retry": bRetry.job,
    "users/uid-alice/analysis_jobs/job-reap-exhaust": bExhausted.job,
  });
  const summary = await reapStaleRunningJobs({
    store: reapStore,
    candidateJobPaths: [
      "users/uid-alice/analysis_jobs/job-reap-retry",
      "users/uid-alice/analysis_jobs/job-reap-exhaust",
    ],
    nowMs,
  });
  assert.equal(summary.requeued, 1);
  assert.equal(summary.failed, 1);
  assert.equal(reapStore.docs.get("users/uid-alice/analysis_jobs/job-reap-retry").status, "PENDING");
  assert.equal(reapStore.docs.get("users/uid-alice/analysis_jobs/job-reap-exhaust").status, "FAILED");
  assert.equal(reapStore.docs.get("users/uid-alice/analysis_jobs/job-reap-exhaust").errorCode, "MAX_ATTEMPTS_EXCEEDED");

  // Also check server revalidation preserves existing bookmark & notes while refreshing expiry
  const spkiBase64 = exportSpkiBase64FromPublicKey(publicKey);
  const reval = makeUploadAndJob({
    jobId: "job-reval-1",
    uploadId: "up-lease-1",
    nowMs: nowMs + 500_000,
    jobOverrides: { revalidationOfReviewId: reclaimed.reviewId },
  });
  const existingRev = store.docs.get(`users/uid-alice/reviews/${reclaimed.reviewId}`);
  store.docs.set(`users/uid-alice/reviews/${reclaimed.reviewId}`, {
    ...existingRev,
    bookmarked: true,
    personalNotes: "Preserved user note",
  });
  store.docs.set("users/uid-alice/analysis_jobs/job-reval-1", reval.job);
  const revalRes = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-reval-1",
    workerId: "worker-reval",
    nowMs: nowMs + 500_000,
    signerConfig: { ...signerConfig, ttlMs: 86_400_000 },
  });
  assert.equal(revalRes.status, "COMPLETED");
  assert.equal(revalRes.reviewId, reclaimed.reviewId);
  const refreshed = store.docs.get(`users/uid-alice/reviews/${reclaimed.reviewId}`);
  assert.equal(refreshed.bookmarked, true);
  assert.equal(refreshed.personalNotes, "Preserved user note");
  assert.equal(
    verifyAttestation(JSON.parse(refreshed.serverAttestationJson), { ownerUid: "uid-alice" }, spkiBase64, nowMs + 600_000),
    true
  );
});

test("Replay protection, expiry, stale consent, and secret-free error sanitization", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  const reusedNonce = "replayed_nonce_1234567890abcdef";
  const b1 = makeUploadAndJob({ jobId: "job-a", uploadId: "up-a", nowMs, jobOverrides: { nonce: reusedNonce } });
  const b2 = makeUploadAndJob({ jobId: "job-b", uploadId: "up-a", nowMs, jobOverrides: { nonce: reusedNonce } });
  const bExp = makeUploadAndJob({ jobId: "job-exp", uploadId: "up-a", nowMs, jobOverrides: { expiresAt: new Date(nowMs - 1000) } });
  const bStale = makeUploadAndJob({ jobId: "job-stale", uploadId: "up-a", nowMs, jobOverrides: { consentApprovedAt: new Date(nowMs - MAX_CONSENT_AGE_MS - 5000) } });
  const bErr = makeUploadAndJob({ jobId: "job-err", uploadId: "up-a", nowMs });

  const store = createInMemoryStore({
    [b1.uploadPath]: b1.uploadDoc,
    "users/uid-alice/analysis_jobs/job-a": b1.job,
    "users/uid-alice/analysis_jobs/job-b": b2.job,
    "users/uid-alice/analysis_jobs/job-exp": bExp.job,
    "users/uid-alice/analysis_jobs/job-stale": bStale.job,
    "users/uid-alice/analysis_jobs/job-err": bErr.job,
  });

  const r1 = await processAnalysisJob({ store, userId: "uid-alice", jobId: "job-a", nowMs, signerConfig });
  assert.equal(r1.status, "COMPLETED");
  const r2 = await processAnalysisJob({ store, userId: "uid-alice", jobId: "job-b", nowMs: nowMs + 1000, signerConfig });
  assert.equal(r2.status, "FAILED");
  assert.equal(r2.errorCode, "NONCE_REPLAYED");

  const rExp = await processAnalysisJob({ store, userId: "uid-alice", jobId: "job-exp", nowMs, signerConfig });
  assert.equal(rExp.status, "FAILED");
  assert.equal(rExp.errorCode, "JOB_EXPIRED");

  const rStale = await processAnalysisJob({ store, userId: "uid-alice", jobId: "job-stale", nowMs, signerConfig });
  assert.equal(rStale.status, "FAILED");
  assert.equal(rStale.errorCode, "CONSENT_STALE");

  const rErr = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-err",
    nowMs,
    signerConfig,
    runRefereeAdjudication: async () => {
      throw new Error("SECRET_INTERNAL_TOKEN=sk-99999 failed at line 42");
    },
  });
  assert.equal(rErr.status, "FAILED");
  assert.equal(rErr.errorCode, "INTERNAL_WORKER_ERROR");
  assert.ok(!rErr.errorMessage.includes("sk-99999"));
});

test("Canonical signing payload matches exact Kotlin ServerAttestation v2 specification", () => {
  const payload = buildCanonicalSigningPayload({
    algorithm: "SHA256withECDSA",
    issuer: "paper-critic-backend",
    keyId: "pc-attest-2026-p256-v1",
    ownerUid: "uid-alice",
    jobId: "job-001",
    analysisId: "srv-job-001",
    manuscriptSha256: "A".repeat(64),
    replicationCodeSha256: sha256Hex(""),
    pdfVisionDigestSha256: "",
    auditCommitment: "B".repeat(64),
    findingsChecksum: "C".repeat(64),
    narrativeChecksum: "D".repeat(64),
    refereeDecision: "VERIFIED_NO_MAJOR_CONCERNS",
    verdict: "HIGH_CREDIBILITY",
    validationStatus: "VERIFIED",
    schemaVersion: 5,
    attestedAtMs: 1750000000000,
    expiresAtMs: 1752592000000,
  });
  assert.ok(payload.startsWith("paper_critic_attestation_v2\nalg=SHA256withECDSA\n"));
  assert.ok(payload.includes(`manuscriptSha256=${"a".repeat(64)}\n`));
  assert.equal(payload.split("\n").length, 19);
});
