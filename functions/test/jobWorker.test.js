"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");

const {
  sha256Hex,
  buildCanonicalSigningPayload,
  signAttestation,
  verifyAttestation,
  exportSpkiBase64FromPublicKey,
} = require("../src/attestationSigner");
const { processAnalysisJob, MAX_CONSENT_AGE_MS } = require("../src/jobWorker");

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

function makePendingJob(overrides = {}, nowMs = 1_750_000_000_000) {
  return {
    userId: "uid-alice",
    jobId: "job-001",
    status: "PENDING",
    manuscriptSha256: "a".repeat(64),
    consentDigestAtApproval: "b".repeat(64),
    reviewMode: "POST_PUBLICATION_APPRAISAL",
    nonce: "nonce_unique_abcdef0123456789",
    attemptCount: 0,
    createdAt: new Date(nowMs - 5_000),
    consentApprovedAt: new Date(nowMs - 60_000),
    expiresAt: new Date(nowMs + 60 * 60_000),
    ...overrides,
  };
}

test("AnalysisJob worker transitions PENDING -> RUNNING -> COMPLETED and signs valid ECDSA P-256 attestation", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey, publicKey } = generateTestKeyPair();
  const job = makePendingJob({}, nowMs);
  const store = createInMemoryStore({ "users/uid-alice/analysis_jobs/job-001": job });

  const res = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-001",
    workerId: "worker-test-1",
    nowMs,
    signerConfig: {
      privateKeyPem: privateKey,
      keyId: "test-k1",
      issuer: "paper-critic-backend",
      ttlMs: 86_400_000,
    },
    runRefereeAdjudication: async () => ({
      analysisId: "srv-job-001",
      refereeDecision: "VERIFIED_NO_MAJOR_CONCERNS",
      verdict: "HIGH_CREDIBILITY",
      validationStatus: "VERIFIED",
      structuredFindingsJson: '[{"id":"Q-01","status":"VERIFIED"}]',
      title: "Verified Clinical Trial",
      authors: "Smith et al.",
    }),
  });

  assert.equal(res.status, "COMPLETED");
  assert.equal(res.reviewId, "rev_job-001");

  const finalJob = store.docs.get("users/uid-alice/analysis_jobs/job-001");
  assert.equal(finalJob.status, "COMPLETED");
  assert.equal(finalJob.attemptCount, 1);
  assert.equal(finalJob.leaseOwner, "worker-test-1");
  assert.equal(finalJob.reviewId, "rev_job-001");

  const nonceRecord = store.docs.get(`users/uid-alice/analysis_nonces/${job.nonce}`);
  assert.ok(nonceRecord, "Nonce must be recorded in server-only analysis_nonces ledger");

  const reviewDoc = store.docs.get("users/uid-alice/reviews/rev_job-001");
  assert.equal(reviewDoc.validationStatus, "VERIFIED");
  assert.equal(reviewDoc.verdict, "HIGH_CREDIBILITY");

  const parsedAttestation = JSON.parse(reviewDoc.serverAttestationJson);
  const spkiBase64 = exportSpkiBase64FromPublicKey(publicKey);
  assert.equal(
    verifyAttestation(
      parsedAttestation,
      {
        ownerUid: "uid-alice",
        jobId: "job-001",
        analysisId: "srv-job-001",
        manuscriptSha256: job.manuscriptSha256,
        auditCommitment: reviewDoc.auditCommitment,
        findingsChecksum: reviewDoc.findingsChecksum,
        narrativeChecksum: reviewDoc.narrativeChecksum,
        refereeDecision: "VERIFIED_NO_MAJOR_CONCERNS",
        verdict: "HIGH_CREDIBILITY",
        validationStatus: "VERIFIED",
        schemaVersion: 5,
      },
      spkiBase64,
      nowMs + 1000
    ),
    true
  );

  // Tampering ANY signed field invalidates cryptographic signature
  assert.equal(
    verifyAttestation(
      { ...parsedAttestation, verdict: "REJECT" },
      { verdict: "REJECT" },
      spkiBase64,
      nowMs + 1000
    ),
    false
  );
  // Expiry invalidates attestation
  assert.equal(
    verifyAttestation(parsedAttestation, {}, spkiBase64, nowMs + 86_400_001),
    false
  );
});

test("AnalysisJob worker blocks replayed nonce across second job submission", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const reusedNonce = "replayed_nonce_1234567890abcdef";
  const job1 = makePendingJob({ jobId: "job-a", nonce: reusedNonce }, nowMs);
  const job2 = makePendingJob({ jobId: "job-b", nonce: reusedNonce }, nowMs);
  const store = createInMemoryStore({
    "users/uid-alice/analysis_jobs/job-a": job1,
    "users/uid-alice/analysis_jobs/job-b": job2,
  });

  const r1 = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-a",
    nowMs,
    signerConfig: { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" },
    runRefereeAdjudication: async () => ({ validationStatus: "VERIFIED" }),
  });
  assert.equal(r1.status, "COMPLETED");

  const r2 = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-b",
    nowMs: nowMs + 1000,
    signerConfig: { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" },
    runRefereeAdjudication: async () => ({ validationStatus: "VERIFIED" }),
  });
  assert.equal(r2.status, "FAILED");
  assert.equal(r2.errorCode, "NONCE_REPLAYED");
  assert.equal(store.docs.get("users/uid-alice/analysis_jobs/job-b").status, "FAILED");
});

test("AnalysisJob worker rejects expired job and stale consent (>24h) with sanitized errors", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();

  const expiredJob = makePendingJob({ jobId: "job-exp", expiresAt: new Date(nowMs - 1000) }, nowMs);
  const staleConsentJob = makePendingJob(
    { jobId: "job-stale", nonce: "nonce_stale_1234567890abcd", consentApprovedAt: new Date(nowMs - MAX_CONSENT_AGE_MS - 5000) },
    nowMs
  );
  const store = createInMemoryStore({
    "users/uid-alice/analysis_jobs/job-exp": expiredJob,
    "users/uid-alice/analysis_jobs/job-stale": staleConsentJob,
  });

  const expRes = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-exp",
    nowMs,
    signerConfig: { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" },
    runRefereeAdjudication: async () => ({ validationStatus: "VERIFIED" }),
  });
  assert.equal(expRes.status, "FAILED");
  assert.equal(expRes.errorCode, "JOB_EXPIRED");

  const staleRes = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-stale",
    nowMs,
    signerConfig: { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" },
    runRefereeAdjudication: async () => ({ validationStatus: "VERIFIED" }),
  });
  assert.equal(staleRes.status, "FAILED");
  assert.equal(staleRes.errorCode, "CONSENT_STALE");
});

test("AnalysisJob worker sanitizes internal adjudication errors and never leaks secrets or stack traces", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const job = makePendingJob({ jobId: "job-err", nonce: "nonce_err_1234567890abcdef" }, nowMs);
  const store = createInMemoryStore({ "users/uid-alice/analysis_jobs/job-err": job });

  const res = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-err",
    nowMs,
    signerConfig: { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" },
    runRefereeAdjudication: async () => {
      throw new Error("SECRET_INTERNAL_TOKEN=sk-99999 failed at line 42");
    },
  });

  assert.equal(res.status, "FAILED");
  assert.equal(res.errorCode, "INTERNAL_WORKER_ERROR");
  assert.ok(!res.errorMessage.includes("sk-99999"));
  const stored = store.docs.get("users/uid-alice/analysis_jobs/job-err");
  assert.equal(stored.status, "FAILED");
  assert.ok(!stored.errorMessage.includes("sk-99999"));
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
