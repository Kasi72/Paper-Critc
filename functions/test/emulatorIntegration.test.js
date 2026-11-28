"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");

const { sha256Hex, verifyAttestation } = require("../src/attestationSigner");
const { processAnalysisJob } = require("../src/jobWorker");

/**
 * Integration test exercising the REAL exported `functions/index.js` entrypoint:
 * - Verifies Secret Manager declarations on `onAnalysisJobCreated` & `getAttestationPublicKeys`
 * - Verifies `reapExpiredAnalysisJobs` scheduled export exists
 * - Verifies `buildPublicKeyManifest` exposes ONLY SPKI public keys (never private key PEM)
 * - When `FIRESTORE_EMULATOR_HOST` is active, executes end-to-end Admin SDK transactions
 *   against the live Firestore emulator (`createAdminStore(db)` -> `processAnalysisJob`)!
 */
test("Exported functions/index.js declares Secret Manager bindings, reaper, and public-only keyring", () => {
  const fnModule = require("../index.js");

  assert.ok(fnModule.onAnalysisJobCreated, "onAnalysisJobCreated must be exported");
  assert.ok(fnModule.reapExpiredAnalysisJobs, "reapExpiredAnalysisJobs scheduled reaper must be exported");
  assert.ok(fnModule.getAttestationPublicKeys, "getAttestationPublicKeys endpoint must be exported");

  // Verify Secret Manager configuration on v2 Cloud Function endpoint metadata
  const ep = fnModule.onAnalysisJobCreated.__endpoint;
  assert.ok(ep, "Cloud Function v2 __endpoint metadata must be present");
  assert.ok(
    Array.isArray(ep.secretEnvironmentVariables) &&
      ep.secretEnvironmentVariables.some((s) => s.key === "ATTESTATION_PRIVATE_KEY_PEM"),
    "onAnalysisJobCreated must bind ATTESTATION_PRIVATE_KEY_PEM via Secret Manager"
  );

  // Verify public key manifest publishes SPKI public key without leaking private key
  const { privateKey } = crypto.generateKeyPairSync("ec", {
    namedCurve: "prime256v1",
    publicKeyEncoding: { type: "spki", format: "pem" },
    privateKeyEncoding: { type: "pkcs8", format: "pem" },
  });
  const manifest = fnModule._internals.buildPublicKeyManifest({
    ATTESTATION_PRIVATE_KEY_PEM: privateKey,
    ATTESTATION_KEY_ID: "ci-rot-key-v2",
    ATTESTATION_ISSUER: "paper-critic-backend",
    ATTESTATION_REVOKED_KEY_IDS: "old-key-v0",
  });
  assert.equal(manifest.keys.length, 1);
  assert.equal(manifest.keys[0].keyId, "ci-rot-key-v2");
  assert.ok(manifest.keys[0].spkiPublicKeyBase64.length > 80);
  assert.ok(!JSON.stringify(manifest).includes("PRIVATE KEY"), "Manifest must NEVER leak private key material");
  assert.deepEqual(manifest.revokedKeyIds, ["old-key-v0"]);
});

test("End-to-end Admin SDK trigger execution against live Firestore emulator (when FIRESTORE_EMULATOR_HOST is set)", async (t) => {
  if (!process.env.FIRESTORE_EMULATOR_HOST) {
    t.skip("FIRESTORE_EMULATOR_HOST not set; run inside firebase emulators:exec --only firestore");
    return;
  }

  const admin = require("firebase-admin");
  const { getFirestore } = require("firebase-admin/firestore");
  const fnModule = require("../index.js");

  const projectId = process.env.GCLOUD_PROJECT || "demo-no-project";
  const appName = `emulator-int-${Date.now()}`;
  const app = admin.initializeApp({ projectId }, appName);
  const db = getFirestore(app, fnModule._internals.DATABASE_ID);
  const store = fnModule._internals.createAdminStore(db);

  try {
    const { privateKey } = crypto.generateKeyPairSync("ec", {
      namedCurve: "prime256v1",
      publicKeyEncoding: { type: "spki", format: "pem" },
      privateKeyEncoding: { type: "pkcs8", format: "pem" },
    });
    const pubManifest = fnModule._internals.buildPublicKeyManifest({
      ATTESTATION_PRIVATE_KEY_PEM: privateKey,
      ATTESTATION_KEY_ID: "emu-key-v1",
    });

    const userId = "uid-emulator-alice";
    const uploadId = `up-${Date.now()}`;
    const jobId = `job-${Date.now()}`;
    const manuscriptText = `[PAGE 1]
Title: Randomized Trial of Therapy B in Adult ICU Patients
Authors: K. Patel, M. Gomez
Methods
Double-blind randomized controlled trial (NCT09998888) enrolling 240 adults with blinded adjudication and code on github.com/example/therapy-b.
[PAGE 2]
Results
Table 1 shows 28-day mortality HR 0.78 (95% CI 0.62 to 0.98, p = 0.03) and 18/120 vs 30/120 events (OR 0.53, 95% CI 0.28 to 1.01, p = 0.05).
References
1. CONSORT 2025.`;

    const manuscriptSha256 = sha256Hex(manuscriptText);
    const uploadPath = `users/${userId}/manuscript_uploads/${uploadId}`;
    const jobPath = `users/${userId}/analysis_jobs/${jobId}`;
    const nowMs = Date.now();

    await db.doc(uploadPath).set({
      userId,
      uploadId,
      manuscriptText,
      replicationCodeText: "# R script",
      declaredManuscriptSha256: manuscriptSha256,
      createdAt: new Date(nowMs - 5000),
    });
    await db.doc(jobPath).set({
      userId,
      jobId,
      status: "PENDING",
      manuscriptSha256,
      manuscriptUploadPath: uploadPath,
      replicationCodeSha256: sha256Hex("# R script"),
      consentDigestAtApproval: sha256Hex(`consent|${manuscriptSha256}`),
      reviewMode: "JOURNAL_REFEREE",
      nonce: `emu_nonce_${Date.now()}_abcdef`,
      attemptCount: 0,
      createdAt: new Date(nowMs - 3000),
      consentApprovedAt: new Date(nowMs - 4000),
      expiresAt: new Date(nowMs + 3600_000),
    });

    const result = await processAnalysisJob({
      store,
      userId,
      jobId,
      workerId: "emu-worker-1",
      nowMs,
      signerConfig: {
        privateKeyPem: privateKey,
        keyId: "emu-key-v1",
        issuer: "paper-critic-backend",
        ttlMs: 86_400_000,
      },
    });

    assert.equal(result.status, "COMPLETED");
    const persistedJob = (await db.doc(jobPath).get()).data();
    const persistedReview = (await db.doc(`users/${userId}/reviews/${result.reviewId}`).get()).data();
    assert.equal(persistedJob.status, "COMPLETED");
    assert.ok(persistedReview, "Admin SDK worker must write attested review to Firestore");
    assert.equal(persistedReview.reviewMode, "JOURNAL_REFEREE");
    assert.ok(JSON.parse(persistedReview.structuredFindingsJson).length >= 2);
    assert.equal(
      verifyAttestation(
        JSON.parse(persistedReview.serverAttestationJson),
        {
          ownerUid: userId,
          jobId,
          manuscriptSha256,
          auditCommitment: persistedReview.auditCommitment,
          findingsChecksum: persistedReview.findingsChecksum,
          narrativeChecksum: persistedReview.narrativeChecksum,
        },
        pubManifest.keys[0].spkiPublicKeyBase64,
        nowMs + 1000
      ),
      true
    );
  } finally {
    await app.delete();
  }
});
