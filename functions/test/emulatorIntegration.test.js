"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");

const { sha256Hex, verifyAttestation } = require("../src/attestationSigner");
const { computeCanonicalConsentDigest } = require("../src/consentVerifier");
const { EVIDENCE_STATES, VISION_VERIFICATION_STATES } = require("../src/refereeEngine");
const { processAnalysisJob } = require("../src/jobWorker");

/**
 * Integration test exercising the REAL exported `functions/index.js` entrypoint:
 * - Verifies Secret Manager declarations on `onAnalysisJobCreated` & `getAttestationPublicKeys`
 * - Verifies `reapExpiredAnalysisJobs` and `purgeExpiredArtifacts` scheduled exports exist
 * - Verifies `buildPublicKeyManifest` signs the manifest and exposes ONLY SPKI public keys
 * - When `FIRESTORE_EMULATOR_HOST` is active, executes end-to-end Admin SDK transactions
 *   against the live Firestore emulator using the exact Android `ReviewRepository` upload,
 *   canonical consent record, and analysis job schema!
 */
test("Exported functions/index.js declares Secret Manager bindings, reaper, retention purger, and signed public-only keyring", () => {
  const fnModule = require("../index.js");

  assert.ok(fnModule.onAnalysisJobCreated, "onAnalysisJobCreated must be exported");
  assert.equal(fnModule.processAnalysisJob, fnModule.onAnalysisJobCreated, "Non-enumerable processAnalysisJob alias must match onAnalysisJobCreated");
  assert.ok(!Object.keys(fnModule).includes("processAnalysisJob"), "processAnalysisJob alias must remain non-enumerable so Firebase never deploys a duplicate trigger");
  assert.ok(fnModule.reapExpiredAnalysisJobs, "reapExpiredAnalysisJobs scheduled reaper must be exported");
  assert.ok(fnModule.purgeExpiredArtifacts, "purgeExpiredArtifacts scheduled purger must be exported");
  assert.ok(fnModule.getAttestationPublicKeys, "getAttestationPublicKeys endpoint must be exported");

  const ep = fnModule.onAnalysisJobCreated.__endpoint;
  assert.ok(ep, "Cloud Function v2 __endpoint metadata must be present");
  assert.ok(
    Array.isArray(ep.secretEnvironmentVariables) &&
      ep.secretEnvironmentVariables.some((s) => s.key === "ATTESTATION_PRIVATE_KEY_PEM"),
    "onAnalysisJobCreated must bind ATTESTATION_PRIVATE_KEY_PEM via Secret Manager"
  );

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
  assert.ok(manifest.etag.length >= 16);
  assert.ok(manifest.manifestSignatureHex.length >= 64);
  assert.equal(
    fnModule._internals.verifyPublicKeyManifestSignature(manifest, manifest.keys[0].spkiPublicKeyBase64),
    true
  );
  assert.ok(!JSON.stringify(manifest).includes("PRIVATE KEY"), "Manifest must NEVER leak private key material");
  assert.deepEqual(manifest.revokedKeyIds, ["old-key-v0"]);
});

test("End-to-end Admin SDK trigger execution against live Firestore emulator matching Android ReviewRepository contract", async (t) => {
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
    const consentId = `consent-${Date.now()}`;
    const jobId = `job-${Date.now()}`;
    const manuscriptText = `[PAGE 1]
Title: Randomized Trial of Therapy B in Adult ICU Patients
Authors: K. Patel, M. Gomez
Year: 2025
Methods
Double-blind randomized controlled trial (NCT09998888) enrolling 240 adults with blinded adjudication and code on github.com/example/therapy-b.
[PAGE 2]
Results
Table 1 shows 28-day mortality HR 0.78 (95% CI 0.62 to 0.98, p = 0.03) and 18/120 vs 30/120 events (OR 0.53, 95% CI 0.28 to 1.01, p = 0.05).
References
1. CONSORT 2025.`;
    const codeText = "# R script";

    const manuscriptSha256 = sha256Hex(manuscriptText);
    const replicationCodeSha256 = sha256Hex(codeText);
    const uploadPath = `users/${userId}/manuscript_uploads/${uploadId}`;
    const consentPath = `users/${userId}/consent_records/${consentId}`;
    const jobPath = `users/${userId}/analysis_jobs/${jobId}`;
    const nowMs = Date.now();
    const approvedAtMs = nowMs - 4000;

    const consentRecord = {
      userId,
      consentId,
      uploadId,
      manuscriptUploadPath: uploadPath,
      manuscriptSha256,
      replicationCodeSha256,
      pdfVisionDigestSha256: "",
      purpose: "SERVER_REFEREE_ANALYSIS",
      providerRoute: "PaperCriticAutomatedScreeningV3",
      modelId: "automated-screening-engine-v3",
      policyVersion: "privacy-v1",
      termsVersion: "terms-v1",
      approvedAtMs,
      approvedAt: new Date(approvedAtMs),
      createdAt: new Date(nowMs - 4500),
      retentionDeleteAfter: new Date(nowMs + 30 * 24 * 60 * 60 * 1000),
    };
    const canonicalConsentDigestSha256 = computeCanonicalConsentDigest(consentRecord);

    await db.doc(uploadPath).set({
      userId,
      uploadId,
      storageMode: "INLINE_BOUNDED",
      manuscriptText,
      replicationCodeText: codeText,
      declaredManuscriptSha256: manuscriptSha256,
      declaredReplicationCodeSha256: replicationCodeSha256,
      createdAt: new Date(nowMs - 5000),
      retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
    });
    await db.doc(consentPath).set({
      ...consentRecord,
      canonicalConsentDigestSha256,
    });
    await db.doc(jobPath).set({
      userId,
      jobId,
      status: "PENDING",
      manuscriptSha256,
      manuscriptUploadPath: uploadPath,
      consentRecordPath: consentPath,
      replicationCodeSha256,
      consentDigestAtApproval: canonicalConsentDigestSha256,
      reviewMode: "JOURNAL_REFEREE",
      nonce: `emu_nonce_${Date.now()}_abcdef`,
      idempotencyKey: `idem_emu_${Date.now()}`,
      attemptCount: 0,
      createdAt: new Date(nowMs - 3000),
      consentApprovedAt: new Date(approvedAtMs),
      expiresAt: new Date(nowMs + 3600_000),
      retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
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
    assert.equal(persistedReview.validationStatus, "ADJUDICATED_WITH_CAVEATS");
    assert.equal(persistedReview.refereeDecision, "PROVISIONAL_APPRAISAL");

    const findings = JSON.parse(persistedReview.structuredFindingsJson);
    assert.ok(findings.length >= 2);
    assert.ok(findings.every((f) => f.evidenceState !== EVIDENCE_STATES.EXPERT_VERIFIED && f.status !== "VERIFIED"));

    const readiness = JSON.parse(persistedReview.readinessSummaryJson);
    assert.equal(readiness.visionVerificationState, VISION_VERIFICATION_STATES.NOT_SUPPLIED);
    assert.equal(readiness.visionDigestVerified, false);

    const manifest = JSON.parse(persistedReview.analysisManifestJson);
    assert.equal(manifest.consentVerified, true);
    assert.equal(manifest.consentRecordPath, consentPath);
    assert.equal(manifest.consentDigestAtApproval, canonicalConsentDigestSha256);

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
