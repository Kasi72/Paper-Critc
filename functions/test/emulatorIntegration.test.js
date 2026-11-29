"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");

const { sha256Hex, verifyAttestation } = require("../src/attestationSigner");
const { computeCanonicalConsentDigest } = require("../src/consentVerifier");
const {
  EVIDENCE_STATES,
  VISION_VERIFICATION_STATES,
  purgeExpiredManuscriptUploads,
} = require("../src/refereeEngine");
const { processAnalysisJob } = require("../src/jobWorker");

/**
 * Integration test exercising the REAL exported `functions/index.js` entrypoint:
 * - Verifies Secret Manager declarations on `onAnalysisJobCreated` & `getAttestationPublicKeys`
 * - Verifies `reapExpiredAnalysisJobs` and `purgeExpiredArtifacts` scheduled exports exist
 * - Verifies `buildPublicKeyManifest` signs the manifest, binds `manifestSigningKeyId`, and exposes ONLY SPKI public keys
 * - When `FIRESTORE_EMULATOR_HOST` is active, executes end-to-end Admin SDK transactions
 *   against the live Firestore emulator for both `INLINE_BOUNDED` and streamed `PRIVATE_OBJECT_STORE`
 *   uploads, mode-bound consent, uncalibrated score gating (`credibilityScore === 0`), and full
 *   retention graph cascade purging!
 */
test("Exported functions/index.js declares Secret Manager bindings, reaper, retention purger, and signed public-only keyring", () => {
  const fnModule = require("../index.js");

  assert.ok(fnModule.onAnalysisJobCreated, "onAnalysisJobCreated must be exported");
  assert.equal(fnModule.processAnalysisJob, fnModule.onAnalysisJobCreated, "Direct processAnalysisJob export must match onAnalysisJobCreated");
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
  assert.equal(manifest.manifestSigningKeyId, "ci-rot-key-v2");
  assert.ok(manifest.keys[0].spkiPublicKeyBase64.length > 80);
  assert.ok(manifest.etag.length >= 16);
  assert.ok(manifest.manifestSignatureHex.length >= 64);
  assert.equal(
    fnModule._internals.verifyPublicKeyManifestSignature(manifest, manifest.keys[0].spkiPublicKeyBase64),
    true
  );
  // Tampering with manifestSigningKeyId or etag MUST invalidate manifest signature verification
  assert.equal(
    fnModule._internals.verifyPublicKeyManifestSignature(
      { ...manifest, manifestSigningKeyId: "wrong-key" },
      manifest.keys[0].spkiPublicKeyBase64
    ),
    false
  );
  assert.equal(
    fnModule._internals.verifyPublicKeyManifestSignature(
      { ...manifest, etag: "W/\"tampered\"" },
      manifest.keys[0].spkiPublicKeyBase64
    ),
    false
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
      reviewMode: "JOURNAL_REFEREE",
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
    assert.equal(persistedReview.validationStatus, "AUTOMATED_SCREENING_ONLY");
    assert.equal(persistedReview.refereeDecision, "PROVISIONAL_APPRAISAL");
    assert.equal(persistedReview.credibilityScore, 0, "Automated screening must emit 0 numeric score without human calibration gate");
    assert.equal(persistedReview.methodologyScore, 0);

    const findings = JSON.parse(persistedReview.structuredFindingsJson);
    assert.ok(findings.length >= 2);
    assert.ok(findings.every((f) => f.evidenceState !== EVIDENCE_STATES.EXPERT_VERIFIED && f.status !== "VERIFIED"));
    // Boundary CI (0.28 to 1.01, p = 0.05) must be INDETERMINATE rather than a false contradiction
    const boundaryFinding = findings.find((f) => f.outcome === "INDETERMINATE");
    assert.ok(boundaryFinding, "Boundary CI/p-value finding must be emitted as INDETERMINATE");
    assert.equal(boundaryFinding.outcome, "INDETERMINATE");
    assert.equal(boundaryFinding.humanReviewRequired, true);

    const readiness = JSON.parse(persistedReview.readinessSummaryJson);
    assert.equal(readiness.visionVerificationState, VISION_VERIFICATION_STATES.NOT_SUPPLIED);
    assert.equal(readiness.visionDigestVerified, false);
    assert.equal(readiness.scoringStatus, "SCREENING_SIGNALS_ONLY");

    const manifest = JSON.parse(persistedReview.analysisManifestJson);
    assert.equal(manifest.consentVerified, true);
    assert.equal(manifest.consentRecordPath, consentPath);
    assert.equal(manifest.consentDigestAtApproval, canonicalConsentDigestSha256);
    assert.equal(manifest.consentReviewMode, "JOURNAL_REFEREE");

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

    // Staging smoke test 2: Streamed PRIVATE_OBJECT_STORE upload via upload_sessions + private_object_blobs + full retention graph purge
    const streamUploadId = `up-stream-${Date.now()}`;
    const streamSessionId = `sess_${streamUploadId}_g1`;
    const streamConsentId = `consent-stream-${Date.now()}`;
    const streamJobId = `job-stream-${Date.now()}`;
    const objectPath = `private_artifacts/${userId}/${streamUploadId}/manuscript.txt`;
    const etag = `etag_1_${manuscriptSha256.slice(0, 32)}`;
    const chunk0 = manuscriptText.slice(0, 180);
    const chunk1 = manuscriptText.slice(180);

    await db.doc(`users/${userId}/private_object_blobs/${streamSessionId}_chunk_0`).set({
      userId,
      blobId: `${streamSessionId}_chunk_0`,
      sessionId: streamSessionId,
      uploadId: streamUploadId,
      artifactStoragePath: objectPath,
      chunkIndex: 0,
      totalChunks: 2,
      payloadUtf8: chunk0,
      byteSize: Buffer.byteLength(chunk0, "utf8"),
      chunkSha256Hex: sha256Hex(chunk0),
      objectGeneration: 1,
      createdAt: new Date(nowMs - 5000),
    });
    await db.doc(`users/${userId}/private_object_blobs/${streamSessionId}_chunk_1`).set({
      userId,
      blobId: `${streamSessionId}_chunk_1`,
      sessionId: streamSessionId,
      uploadId: streamUploadId,
      artifactStoragePath: objectPath,
      chunkIndex: 1,
      totalChunks: 2,
      payloadUtf8: chunk1,
      byteSize: Buffer.byteLength(chunk1, "utf8"),
      chunkSha256Hex: sha256Hex(chunk1),
      objectGeneration: 1,
      createdAt: new Date(nowMs - 5000),
    });
    await db.doc(`users/${userId}/upload_sessions/${streamSessionId}`).set({
      userId,
      sessionId: streamSessionId,
      uploadId: streamUploadId,
      storageProfileId: "DEFAULT_PRIVATE_ARTIFACTS",
      artifactStoragePath: objectPath,
      objectGeneration: 1,
      etag,
      status: "COMPLETED",
      byteSize: Buffer.byteLength(manuscriptText, "utf8"),
      sha256Hex: manuscriptSha256,
      chunkCount: 2,
      createdAt: new Date(nowMs - 5000),
      completedAt: new Date(nowMs - 4900),
      retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
    });

    const streamUploadPath = `users/${userId}/manuscript_uploads/${streamUploadId}`;
    const streamConsentPath = `users/${userId}/consent_records/${streamConsentId}`;
    const streamJobPath = `users/${userId}/analysis_jobs/${streamJobId}`;

    await db.doc(streamUploadPath).set({
      userId,
      uploadId: streamUploadId,
      storageMode: "PRIVATE_OBJECT_STORE",
      storageProfileId: "DEFAULT_PRIVATE_ARTIFACTS",
      uploadSessionId: streamSessionId,
      artifactStoragePath: objectPath,
      manuscriptObjectGeneration: 1,
      manuscriptObjectEtag: etag,
      artifactEncryptionMode: "CMEK_OR_GOOGLE_MANAGED_AES256",
      manuscriptByteSize: Buffer.byteLength(manuscriptText, "utf8"),
      declaredManuscriptSha256: manuscriptSha256,
      createdAt: new Date(nowMs - 4800),
      retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
    });

    const streamConsent = {
      userId,
      consentId: streamConsentId,
      uploadId: streamUploadId,
      manuscriptUploadPath: streamUploadPath,
      manuscriptSha256,
      replicationCodeSha256: "",
      pdfVisionDigestSha256: "",
      reviewMode: "CLINICAL_EVIDENCE_APPRAISAL",
      purpose: "CLINICAL_EVIDENCE_SCREENING",
      providerRoute: "PaperCriticAutomatedScreeningV3",
      modelId: "automated-screening-engine-v3",
      policyVersion: "clinical-privacy-v1",
      termsVersion: "terms-v1",
      approvedAtMs,
      approvedAt: new Date(approvedAtMs),
      manuscriptObjectGeneration: 1,
      manuscriptObjectEtag: etag,
      createdAt: new Date(nowMs - 4500),
      retentionDeleteAfter: new Date(nowMs + 30 * 24 * 60 * 60 * 1000),
    };
    const streamConsentDigest = computeCanonicalConsentDigest(streamConsent);
    await db.doc(streamConsentPath).set({
      ...streamConsent,
      canonicalConsentDigestSha256: streamConsentDigest,
    });
    await db.doc(streamJobPath).set({
      userId,
      jobId: streamJobId,
      status: "PENDING",
      manuscriptSha256,
      manuscriptUploadPath: streamUploadPath,
      consentRecordPath: streamConsentPath,
      consentDigestAtApproval: streamConsentDigest,
      reviewMode: "CLINICAL_EVIDENCE_APPRAISAL",
      manuscriptObjectGeneration: 1,
      manuscriptObjectEtag: etag,
      nonce: `emu_stream_nonce_${Date.now()}`,
      idempotencyKey: `idem_stream_${Date.now()}`,
      attemptCount: 0,
      createdAt: new Date(nowMs - 3000),
      consentApprovedAt: new Date(approvedAtMs),
      expiresAt: new Date(nowMs + 3600_000),
      retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
    });

    const streamResult = await processAnalysisJob({
      store,
      userId,
      jobId: streamJobId,
      workerId: "emu-worker-stream",
      nowMs,
      signerConfig: {
        privateKeyPem: privateKey,
        keyId: "emu-key-v1",
        issuer: "paper-critic-backend",
        ttlMs: 86_400_000,
      },
    });
    assert.equal(streamResult.status, "COMPLETED");

    // Verify end-to-end production wiring of the medical/psychiatry/statistical/RoB/manifest engine on the written review
    const streamReviewDoc = await db.doc(`users/${userId}/reviews/${streamResult.reviewId}`).get();
    assert.equal(streamReviewDoc.exists, true);
    const streamReview = streamReviewDoc.data();
    assert.equal(streamReview.scoreStatus, "SCREENING_SIGNAL");
    assert.equal(streamReview.scoreValue, null);
    assert.equal(streamReview.compositeScore, null);
    assert.equal(typeof streamReview.engineManifestSha256, "string");
    assert.equal(streamReview.engineManifestSha256.length, 64);
    assert.ok(streamReview.engineManifestJson.includes("paper_critic_engine_manifest_v1"));
    assert.ok(streamReview.medicalAuditDossierJson.includes("BOUNDED_RECONSTRUCTION_PROTOTYPE"));
    assert.ok(streamReview.seniorClinicianSummary.includes("human psychiatric adjudication is required"));
    assert.equal(streamReview.codeReproducibilityState, "CODE_NOT_SUPPLIED");
    const parsedManifest = JSON.parse(streamReview.analysisManifestJson);
    assert.equal(parsedManifest.engineManifestSha256, streamReview.engineManifestSha256);

    // Verify server-enforced authenticated two-step human adjudication workflow
    const { issueReviewerSession, submitServerHumanAdjudication } = fnModule._internals;
    await db.doc("expert_reviewers/dr_psych_1").set({
      reviewerUid: "dr_psych_1",
      fullName: "Dr. E. Vance",
      specialty: "Board-Certified Psychiatrist",
      qualificationsVerified: true,
      conflictOfInterestDeclared: true,
      hasDisqualifyingConflictOfInterest: false,
      coiDisclosureStatement: "No competing financial or clinical trial allegiance interests.",
      active: true,
    });
    await db.doc("expert_reviewers/dr_biostat_2").set({
      reviewerUid: "dr_biostat_2",
      fullName: "Dr. R. Lin",
      specialty: "Clinical Biostatistician",
      qualificationsVerified: true,
      conflictOfInterestDeclared: true,
      hasDisqualifyingConflictOfInterest: false,
      coiDisclosureStatement: "No competing financial or statistical consulting interests.",
      active: true,
    });
    const findingsList = JSON.parse(streamReview.structuredFindingsJson);
    assert.ok(findingsList.length > 0);
    const targetFindingId = findingsList[0].id;

    // 1. Issue server-bound single-use PRIMARY & SECONDARY sessions
    const primarySession = await issueReviewerSession({
      store,
      ownerUid: userId,
      reviewId: streamResult.reviewId,
      findingId: targetFindingId,
      reviewerUid: "dr_psych_1",
      role: "PRIMARY",
      issuedByUid: "server-coordinator",
      nowMs,
    });
    const secondarySession = await issueReviewerSession({
      store,
      ownerUid: userId,
      reviewId: streamResult.reviewId,
      findingId: targetFindingId,
      reviewerUid: "dr_biostat_2",
      role: "SECONDARY",
      issuedByUid: "server-coordinator",
      nowMs,
    });

    // 2. Unauthenticated or client-override attempts MUST fail closed
    await assert.rejects(
      () =>
        submitServerHumanAdjudication({
          store,
          ownerUid: userId,
          authenticatedActorUid: "",
          appCheckVerified: true,
          sessionId: primarySession.sessionId,
          nonce: `nonce_unauth_${nowMs}`,
          idempotencyKey: `idem_unauth_${nowMs}`,
          reviewId: streamResult.reviewId,
          findingId: targetFindingId,
          rationale: "Unauthenticated attempt must fail immediately.",
          signerConfig: { privateKeyPem: privateKey, keyId: "emu-key-v1" },
          nowMs,
        }),
      /UNAUTHENTICATED/
    );
    await assert.rejects(
      () =>
        submitServerHumanAdjudication({
          store,
          ownerUid: userId,
          authenticatedActorUid: "dr_psych_1",
          appCheckVerified: true,
          sessionId: primarySession.sessionId,
          nonce: `nonce_override_${nowMs}`,
          idempotencyKey: `idem_override_${nowMs}`,
          reviewId: streamResult.reviewId,
          findingId: targetFindingId,
          rationale: "Attempting client policy override must fail.",
          requireDoubleReviewOverride: false,
          signerConfig: { privateKeyPem: privateKey, keyId: "emu-key-v1" },
          nowMs,
        }),
      /CLIENT_POLICY_OVERRIDE_FORBIDDEN/
    );

    // 3. Primary reviewer step -> AWAITING_SECOND_REVIEWER (not promoted yet)
    const step1 = await submitServerHumanAdjudication({
      store,
      ownerUid: userId,
      authenticatedActorUid: "dr_psych_1",
      appCheckVerified: true,
      sessionId: primarySession.sessionId,
      nonce: `nonce_step1_${nowMs}`,
      idempotencyKey: `idem_step1_${nowMs}`,
      reviewId: streamResult.reviewId,
      findingId: targetFindingId,
      rationale: "Primary psychiatric verification of trial eligibility and outcome scale reporting.",
      signerConfig: { privateKeyPem: privateKey, keyId: "emu-key-v1" },
      nowMs,
    });
    assert.equal(step1.status, "AWAITING_SECOND_REVIEWER");
    assert.equal(step1.promotedEvidenceState, null);

    // 4. Secondary independent biostatistician step -> completes quorum & creates immutable v2 review
    const adjResult = await submitServerHumanAdjudication({
      store,
      ownerUid: userId,
      authenticatedActorUid: "dr_biostat_2",
      appCheckVerified: true,
      sessionId: secondarySession.sessionId,
      nonce: `nonce_step2_${nowMs}`,
      idempotencyKey: `idem_step2_${nowMs}`,
      reviewId: streamResult.reviewId,
      findingId: targetFindingId,
      approved: true,
      disagreementResolved: true,
      rationale: "Secondary independent biostatistical verification of 2x2 counts and RoB domains.",
      signerConfig: { privateKeyPem: privateKey, keyId: "emu-key-v1" },
      nowMs: nowMs + 100,
    });
    assert.equal(adjResult.status, "HUMAN_ADJUDICATION_RECORDED");
    assert.equal(adjResult.promotedEvidenceState, "HUMAN_CONFIRMED");
    assert.equal(adjResult.revisionVersion, 2);
    const v2Doc = await db.doc(`users/${userId}/reviews/${adjResult.newReviewVersionId}`).get();
    assert.equal(v2Doc.exists, true);
    assert.equal(v2Doc.data().validationStatus, "ADJUDICATED_WITH_CAVEATS");
    const v2Findings = JSON.parse(v2Doc.data().structuredFindingsJson);
    const promotedFinding = v2Findings.find((f) => f.id === targetFindingId);
    assert.equal(promotedFinding.evidenceState, "HUMAN_CONFIRMED");

    // Full retention graph cascade purge on expiry deletes blobs, session, upload, consent, job, nonce, and review
    const purgeResult = await purgeExpiredManuscriptUploads({
      store,
      candidateUploadPaths: [streamUploadPath],
      purgerId: "emu-purger",
      nowMs: nowMs + 8 * 24 * 60 * 60 * 1000,
    });
    assert.equal(purgeResult.purged, 1);
    assert.equal((await db.doc(streamUploadPath).get()).exists, false);
    assert.equal((await db.doc(`users/${userId}/upload_sessions/${streamSessionId}`).get()).exists, false);
    assert.equal((await db.doc(`users/${userId}/private_object_blobs/${streamSessionId}_chunk_0`).get()).exists, false);
    assert.equal((await db.doc(streamConsentPath).get()).exists, false);
    assert.equal((await db.doc(streamJobPath).get()).exists, false);
    assert.equal((await db.doc(`users/${userId}/reviews/${streamResult.reviewId}`).get()).exists, false);
    const delAudit = (await db.doc(`users/${userId}/deletion_audit_logs/del_${streamUploadId}`).get()).data();
    assert.ok(delAudit);
    assert.equal(delAudit.outcome, "PURGED_COMPLETE");
  } finally {
    await app.delete();
  }
});
