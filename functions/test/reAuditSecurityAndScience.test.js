"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");

const { sha256Hex, verifyAttestation, exportSpkiBase64FromPublicKey } = require("../src/attestationSigner");
const { validateCanonicalReviewBeforeSigning } = require("../src/canonicalReviewValidator");
const {
  issueReviewerSession,
  submitServerHumanAdjudication,
  REVIEWER_ANONYMITY_POLICY,
} = require("../src/humanAdjudicationService");
const {
  ALLOWED_CODE_REPRO_STATES,
  PROPOSITION_STATUSES,
  ROB_JUDGMENTS,
  evaluateCodeReproducibilityStateServer,
  evaluateMcidAgainstExtractedEffect,
  evaluateBlindedBenchmarkReport,
  buildBoundedMedicalAuditDossierServer,
} = require("../src/medicalPsychiatryEngine");
const {
  runServerRefereeAdjudication,
  recomputePdfVisionManifestDigest,
} = require("../src/refereeEngine");
const { _internals } = require("../index.js");

const { handleSubmitHumanAdjudicationHttp } = _internals;

function createInMemoryStore(initialDocs = {}) {
  const docs = new Map(Object.entries(initialDocs));
  return {
    docs,
    async runTransaction(fn) {
      const staged = new Map(docs);
      const tx = {
        async get(docPath) {
          const val = staged.get(docPath);
          return val ? structuredClone(val) : null;
        },
        set(docPath, data) {
          staged.set(docPath, structuredClone(data));
        },
        update(docPath, patch) {
          const cur = staged.get(docPath);
          if (!cur) throw new Error(`Document not found: ${docPath}`);
          staged.set(docPath, structuredClone({ ...cur, ...patch }));
        },
        delete(docPath) {
          staged.delete(docPath);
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
  const { publicKey, privateKey } = crypto.generateKeyPairSync("ec", {
    namedCurve: "prime256v1",
    publicKeyEncoding: { type: "spki", format: "pem" },
    privateKeyEncoding: { type: "pkcs8", format: "pem" },
  });
  return { publicKey, privateKey, spkiBase64: exportSpkiBase64FromPublicKey(publicKey) };
}

function makeMockRes() {
  const res = {
    statusCode: 200,
    headers: {},
    body: null,
    status(code) {
      res.statusCode = code;
      return res;
    },
    json(payload) {
      res.body = payload;
      return res;
    },
  };
  return res;
}

function makeValidBenchmarkDoc(domain = "psychiatry", expiresAtMs = 0) {
  return {
    active: true,
    domain,
    heldOutStatus: "BLINDED_HELD_OUT",
    corpusVersion: "psych-heldout-2026.2",
    calibrationModelVersion: "calib-v2.0",
    reviewerQuorum: 2,
    sampleSize: 120,
    expiresAtMs,
    metrics: {
      precision: 0.91,
      recall: 0.89,
      majorErrorMissRate: 0.04,
      expectedCalibrationError: 0.04,
      brierScore: 0.09,
      abstentionRate: 0.12,
      interRaterKappa: 0.84,
    },
    subgroupMetrics: {
      depression: { precision: 0.90, recall: 0.86 },
      bipolar: { precision: 0.88, recall: 0.82 },
    },
  };
}

function makeBaseReviewDoc(ownerUid = "owner-uid-1", reviewId = "rev-1", reviewMode = "POST_PUBLICATION_APPRAISAL") {
  const manuscriptSha256 = sha256Hex("manuscript");
  const consentDigest = sha256Hex("consent");
  return {
    userId: ownerUid,
    sourceJobId: `job-${reviewId}`,
    manuscriptSha256,
    title: "Trial of Sertraline vs Placebo",
    authors: "Patel et al.",
    publicationYear: "2025",
    venueOrCitation: "Journal",
    isEmpirical: true,
    reviewMode,
    refereeDecision: "PROVISIONAL_APPRAISAL",
    verdict: "PROVISIONAL_APPRAISAL",
    validationStatus: "AUTOMATED_SCREENING_ONLY",
    humanAdjudicationVerified: false,
    externalBenchmarkValidated: false,
    credibilityScore: 0,
    methodologyScore: 0,
    significanceScore: 0,
    clarityScore: 0,
    originalityScore: 0,
    mathRigorScore: 0,
    reproducibilityScore: 0,
    scoreStatus: "SCREENING_SIGNAL",
    scoreValue: null,
    compositeScore: null,
    refereeConfidence: 3,
    extractionConfidence: 5,
    schemaVersion: 5,
    findingsChecksum: sha256Hex("[]"),
    narrativeChecksum: sha256Hex("narrative"),
    auditCommitment: sha256Hex("audit"),
    abstractSummary: "Abstract",
    blueTeamVerification: "Blue team",
    redTeamCritique: "Red team",
    editorNote: "Editor note",
    formattedDossier: "Formatted dossier",
    analysisManifestJson: JSON.stringify({
      jobId: `job-${reviewId}`,
      analysisId: `srv-${reviewId}`,
      manuscriptSha256,
      domain: "psychiatry",
      consentRecordPath: `users/${ownerUid}/consent_records/consent-${reviewId}`,
      consentDigestAtApproval: consentDigest,
    }),
    abstentionSummaryJson: '{"shouldAbstainFromVerifiedVerdict":false}',
    readinessSummaryJson: '{"readiness":"READY","visionVerificationState":"NOT_SUPPLIED","visionPagesBound":false,"visionDigestVerified":false}',
    refereeCoverageJson: '{"standardizedLabel":"Automated screening","pdfPagesAnalyzed":null}',
    structuredFindingsJson: JSON.stringify([
      {
        id: "F-01",
        title: "OR arithmetic screen",
        allegation: "2x2 odds ratio verified within tolerance",
        severity: "MINOR",
        status: "FLAGGED_BY_AUTOMATED_SCREEN",
        evidenceState: "ARITHMETIC_RECONSTRUCTED",
        supportingEvidence: [
          {
            documentSha256: sha256Hex("manuscript"),
            anchorId: "ANC-1",
            pageNumber: 1,
            section: "RESULTS",
            startOffset: 0,
            endOffset: 10,
            exactQuote: "OR = 2.67",
            exactQuoteSha256: sha256Hex("OR = 2.67"),
          },
        ],
      },
    ]),
  };
}

function makeVerifiedReviewer(uid, specialty = "Board-Certified Psychiatrist") {
  return {
    reviewerUid: uid,
    fullName: `Dr. ${uid}`,
    specialty,
    qualificationsVerified: true,
    conflictOfInterestDeclared: true,
    hasDisqualifyingConflictOfInterest: false,
    coiDisclosureStatement: "No financial or trial allegiance conflicts.",
    active: true,
  };
}

test("HTTP submitHumanAdjudication enforces Firebase Auth, App Check, reviewer spoofing rejection, quorum, nonces, and benchmark gating", async () => {
  const nowMs = 1_760_000_000_000;
  const { privateKey, spkiBase64 } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k-http-1", issuer: "paper-critic-backend", ttlMs: 86_400_000 };
  const ownerUid = "owner-uid-1";
  const rev1 = "rev-http-1";
  const store = createInMemoryStore({
    [`users/${ownerUid}/reviews/${rev1}`]: makeBaseReviewDoc(ownerUid, rev1, "JOURNAL_REFEREE"),
    "expert_reviewers/rev-psych-a": makeVerifiedReviewer("rev-psych-a", "Psychiatrist"),
    "expert_reviewers/rev-stat-b": makeVerifiedReviewer("rev-stat-b", "Biostatistician"),
    [`expert_reviewers/${ownerUid}`]: makeVerifiedReviewer(ownerUid, "Psychiatrist"),
    "benchmark_validations/bench-valid-1": makeValidBenchmarkDoc("psychiatry", nowMs + 86_400_000),
    "benchmark_validations/bench-failed-1": {
      active: true,
      domain: "psychiatry",
      heldOutStatus: "ENGINEERING_ONLY",
      metrics: { precision: 0.60, recall: 0.60 },
    },
  });

  const sessionA = await issueReviewerSession({
    store,
    ownerUid,
    reviewId: rev1,
    findingId: "F-01",
    reviewerUid: "rev-psych-a",
    role: "PRIMARY",
    nowMs,
  });
  const sessionB = await issueReviewerSession({
    store,
    ownerUid,
    reviewId: rev1,
    findingId: "F-01",
    reviewerUid: "rev-stat-b",
    role: "SECONDARY",
    nowMs,
  });

  // 1. Method not allowed
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp({ method: "GET", headers: {}, body: {} }, res, { store, signerConfig, nowMs });
    assert.equal(res.statusCode, 405);
    assert.equal(res.body.error, "METHOD_NOT_ALLOWED");
  }

  // 2. Missing Bearer token -> 401
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      { method: "POST", headers: {}, body: { ownerUid, reviewId: rev1, findingId: "F-01" } },
      res,
      { store, signerConfig, nowMs }
    );
    assert.equal(res.statusCode, 401);
    assert.equal(res.body.error, "UNAUTHENTICATED");
  }

  // 3. Invalid Bearer token -> 401
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      { method: "POST", headers: { authorization: "Bearer bad-token" }, body: { ownerUid, reviewId: rev1, findingId: "F-01" } },
      res,
      {
        store,
        signerConfig,
        nowMs,
        verifyIdToken: async () => {
          throw new Error("Invalid ID token");
        },
      }
    );
    assert.equal(res.statusCode, 401);
    assert.equal(res.body.error, "UNAUTHENTICATED");
  }

  // 4. Missing App Check -> 403
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      { method: "POST", headers: { authorization: "Bearer valid-a" }, body: { ownerUid, reviewId: rev1, findingId: "F-01" } },
      res,
      {
        store,
        signerConfig,
        nowMs,
        verifyIdToken: async () => ({ uid: "rev-psych-a" }),
      }
    );
    assert.equal(res.statusCode, 403);
    assert.equal(res.body.error, "APP_CHECK_REQUIRED");
  }

  // 5. Spoofed primaryReviewerUid in body -> 400
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer valid-a", "x-firebase-appcheck": "ac-ok" },
        body: {
          ownerUid,
          reviewId: rev1,
          findingId: "F-01",
          primaryReviewerUid: "rev-psych-a",
          sessionId: sessionA.sessionId,
        },
      },
      res,
      {
        store,
        signerConfig,
        nowMs,
        verifyIdToken: async () => ({ uid: "rev-psych-a" }),
        verifyAppCheckToken: async () => ({ appId: "app-1" }),
      }
    );
    assert.equal(res.statusCode, 400);
    assert.equal(res.body.error, "CLIENT_POLICY_OVERRIDE_FORBIDDEN");
  }

  // 6. Actor mismatch against bound reviewer session -> 403 ACTOR_SESSION_MISMATCH
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer valid-b", "x-firebase-appcheck": "ac-ok" },
        body: {
          ownerUid,
          reviewId: rev1,
          findingId: "F-01",
          sessionId: sessionA.sessionId,
          nonce: "nonce_mismatch_1",
          idempotencyKey: "idem_mismatch_1",
          humanRationale: "Attempting to hijack reviewer session bound to another UID.",
        },
      },
      res,
      {
        store,
        signerConfig,
        nowMs,
        verifyIdToken: async () => ({ uid: "rev-stat-b" }),
        verifyAppCheckToken: async () => ({ appId: "app-1" }),
      }
    );
    assert.equal(res.statusCode, 403);
    assert.equal(res.body.error, "ACTOR_SESSION_MISMATCH");
  }

  // 7. Primary valid HTTP step -> 200 AWAITING_SECOND_REVIEWER
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer valid-a", "x-firebase-appcheck": "ac-ok" },
        body: {
          ownerUid,
          reviewId: rev1,
          findingId: "F-01",
          sessionId: sessionA.sessionId,
          nonce: "nonce_http_a_1",
          idempotencyKey: "idem_http_a_1",
          humanRationale: "Primary psychiatric reviewer verified diagnostic scale and outcome anchor.",
        },
      },
      res,
      {
        store,
        signerConfig,
        nowMs,
        verifyIdToken: async () => ({ uid: "rev-psych-a" }),
        verifyAppCheckToken: async () => ({ appId: "app-1" }),
      }
    );
    assert.equal(res.statusCode, 200);
    assert.equal(res.body.status, "AWAITING_SECOND_REVIEWER");
  }

  // 8. Reused primary session MUST fail with 409 SESSION_ALREADY_CONSUMED
  {
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer valid-a", "x-firebase-appcheck": "ac-ok" },
        body: {
          ownerUid,
          reviewId: rev1,
          findingId: "F-01",
          sessionId: sessionA.sessionId,
          nonce: "nonce_http_a_reuse",
          idempotencyKey: "idem_http_a_reuse",
          humanRationale: "Attempting to replay single-use reviewer session.",
        },
      },
      res,
      {
        store,
        signerConfig,
        nowMs,
        verifyIdToken: async () => ({ uid: "rev-psych-a" }),
        verifyAppCheckToken: async () => ({ appId: "app-1" }),
      }
    );
    assert.equal(res.statusCode, 409);
    assert.equal(res.body.error, "SESSION_ALREADY_CONSUMED");
  }

  // 9. Trying to promote calibratedScores with failed/non-blinded benchmark MUST fail with 403 BENCHMARK_THRESHOLDS_NOT_MET
  {
    const badBenchSession = await issueReviewerSession({
      store,
      ownerUid,
      reviewId: rev1,
      findingId: "F-01",
      reviewerUid: "rev-stat-b",
      role: "SECONDARY",
      nowMs,
    });
    const res = makeMockRes();
    await handleSubmitHumanAdjudicationHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer valid-b", "x-firebase-appcheck": "ac-ok" },
        body: {
          ownerUid,
          reviewId: rev1,
          findingId: "F-01",
          sessionId: badBenchSession.sessionId,
          nonce: "nonce_bad_bench_1",
          idempotencyKey: "idem_bad_bench_1",
          humanRationale: "Attempting calibration promotion with non-blinded benchmark validation record.",
          calibratedScores: { methodologyScore: 8, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
          benchmarkValidationId: "bench-failed-1",
        },
      },
      res,
      {
        store,
        signerConfig,
        nowMs,
        verifyIdToken: async () => ({ uid: "rev-stat-b" }),
        verifyAppCheckToken: async () => ({ appId: "app-1" }),
      }
    );
    assert.equal(res.statusCode, 403);
    assert.equal(res.body.error, "BENCHMARK_THRESHOLDS_NOT_MET");
  }

  // 10. Secondary step with valid blinded held-out benchmark succeeds, promotes EXPERT_CALIBRATED, and idempotent replay returns same result
  const validSecondaryReq = {
    method: "POST",
    headers: { authorization: "Bearer valid-b", "x-firebase-appcheck": "ac-ok" },
    body: {
      ownerUid,
      reviewId: rev1,
      findingId: "F-01",
      sessionId: sessionB.sessionId,
      nonce: "nonce_http_b_ok",
      idempotencyKey: "idem_http_b_ok",
      humanRationale: "Secondary independent biostatistician verified 2x2 counts and blinded benchmark metrics.",
      calibratedScores: { methodologyScore: 8, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
      benchmarkValidationId: "bench-valid-1",
    },
  };
  const depsOk = {
    store,
    signerConfig,
    nowMs: nowMs + 100,
    verifyIdToken: async () => ({ uid: "rev-stat-b" }),
    verifyAppCheckToken: async () => ({ appId: "app-1" }),
  };
  const resOk = makeMockRes();
  await handleSubmitHumanAdjudicationHttp(validSecondaryReq, resOk, depsOk);
  assert.equal(resOk.statusCode, 200);
  assert.equal(resOk.body.status, "HUMAN_ADJUDICATION_RECORDED");
  assert.equal(resOk.body.promotedEvidenceState, "HUMAN_CONFIRMED");
  assert.equal(resOk.body.scoreStatus, "EXPERT_CALIBRATED");
  assert.equal(resOk.body.externalBenchmarkValidated, true);
  assert.equal(resOk.body.revisionVersion, 2);

  const promotedDoc = store.docs.get(`users/${ownerUid}/reviews/${resOk.body.newReviewVersionId}`);
  const promotedManifest = JSON.parse(promotedDoc.analysisManifestJson);
  assert.equal(promotedDoc.scoreStatus, "EXPERT_CALIBRATED");
  assert.equal(promotedDoc.validationStatus, "ADJUDICATED_WITH_CAVEATS");
  assert.ok(promotedDoc.credibilityScore > 0);
  assert.equal(
    verifyAttestation(
      JSON.parse(promotedDoc.serverAttestationJson),
      {
        ownerUid,
        jobId: promotedManifest.jobId,
        analysisId: promotedManifest.analysisId,
        manuscriptSha256: promotedManifest.manuscriptSha256,
        auditCommitment: promotedDoc.auditCommitment,
        findingsChecksum: promotedDoc.findingsChecksum,
        narrativeChecksum: promotedDoc.narrativeChecksum,
        refereeDecision: promotedDoc.refereeDecision,
        verdict: promotedDoc.verdict,
        validationStatus: promotedDoc.validationStatus,
        schemaVersion: 5,
      },
      spkiBase64,
      nowMs + 200
    ),
    true
  );

  // Idempotent replay with identical key returns cached committed response
  const resReplay = makeMockRes();
  await handleSubmitHumanAdjudicationHttp(validSecondaryReq, resReplay, depsOk);
  assert.equal(resReplay.statusCode, 200);
  assert.equal(resReplay.body.idempotentReplay, true);
  assert.equal(resReplay.body.newReviewVersionId, resOk.body.newReviewVersionId);

  // Different idempotencyKey re-using same nonce fails with 409 NONCE_REPLAYED
  const resNonceReplay = makeMockRes();
  await handleSubmitHumanAdjudicationHttp(
    {
      ...validSecondaryReq,
      body: { ...validSecondaryReq.body, idempotencyKey: "idem_different_key_99" },
    },
    resNonceReplay,
    depsOk
  );
  assert.equal(resNonceReplay.statusCode, 409);
  assert.equal(resNonceReplay.body.error, "NONCE_REPLAYED");
});

test("INTERNAL_PILOT allowlist and per-actor rate limiting enforce fail-closed server control", async () => {
  const nowMs = 1_760_100_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k-pilot", issuer: "paper-critic-backend" };
  const ownerUid = "pilot-owner-1";
  const revId = "rev-pilot-1";
  const store = createInMemoryStore({
    [`users/${ownerUid}/reviews/${revId}`]: makeBaseReviewDoc(ownerUid, revId, "INTERNAL_PILOT"),
    "expert_reviewers/rev-pilot-a": makeVerifiedReviewer("rev-pilot-a", "Psychiatrist"),
  });
  const sess1 = await issueReviewerSession({
    store,
    ownerUid,
    reviewId: revId,
    findingId: "F-01",
    reviewerUid: "rev-pilot-a",
    role: "PRIMARY",
    nowMs,
  });

  // Without internal_pilot_allowlist, INTERNAL_PILOT fails closed
  await assert.rejects(
    () =>
      submitServerHumanAdjudication({
        store,
        ownerUid,
        authenticatedActorUid: "rev-pilot-a",
        appCheckVerified: true,
        sessionId: sess1.sessionId,
        nonce: "nonce_pilot_deny",
        idempotencyKey: "idem_pilot_deny",
        reviewId: revId,
        findingId: "F-01",
        rationale: "Attempting single review without allowlist must fail.",
        signerConfig,
        nowMs,
      }),
    /INTERNAL_PILOT_NOT_ALLOWLISTED/
  );

  // Seed active server allowlist + hit rate limit boundary
  const sess2 = await issueReviewerSession({
    store,
    ownerUid,
    reviewId: revId,
    findingId: "F-01",
    reviewerUid: "rev-pilot-a",
    role: "PRIMARY",
    nowMs: nowMs + 10,
  });
  store.docs.set(`internal_pilot_allowlist/${ownerUid}`, {
    active: true,
    singleReviewAllowed: true,
    expiresAtMs: nowMs + 86_400_000,
  });
  const resPilot = await submitServerHumanAdjudication({
    store,
    ownerUid,
    authenticatedActorUid: "rev-pilot-a",
    appCheckVerified: true,
    sessionId: sess2.sessionId,
    nonce: "nonce_pilot_allow",
    idempotencyKey: "idem_pilot_allow",
    reviewId: revId,
    findingId: "F-01",
    rationale: "Allowlisted internal pilot single-reviewer verification check.",
    signerConfig,
    nowMs: nowMs + 20,
  });
  assert.equal(resPilot.status, "HUMAN_ADJUDICATION_RECORDED");
  assert.equal(resPilot.promotedEvidenceState, "HUMAN_CONFIRMED");
  assert.equal(resPilot.policyDecision.pilotVisibility, "INTERNAL_PILOT_ONLY");

  // Saturate rate limit and verify 429 RATE_LIMIT_EXCEEDED
  store.docs.set("rate_limits/human_adjudication_rev-pilot-a", {
    actorUid: "rev-pilot-a",
    windowStartMs: nowMs,
    count: 30,
  });
  const sess3 = await issueReviewerSession({
    store,
    ownerUid,
    reviewId: revId,
    findingId: "F-01",
    reviewerUid: "rev-pilot-a",
    role: "PRIMARY",
    nowMs: nowMs + 30,
  });
  await assert.rejects(
    () =>
      submitServerHumanAdjudication({
        store,
        ownerUid,
        authenticatedActorUid: "rev-pilot-a",
        appCheckVerified: true,
        sessionId: sess3.sessionId,
        nonce: "nonce_rate_limit",
        idempotencyKey: "idem_rate_limit",
        reviewId: revId,
        findingId: "F-01",
        rationale: "Should be rejected by per-actor hourly rate limiter.",
        signerConfig,
        nowMs: nowMs + 40,
      }),
    /RATE_LIMIT_EXCEEDED/
  );
});

test("canonicalReviewValidator forbids VERIFIED or ADJUDICATED_WITH_CAVEATS when humanAdjudicationVerified is false", () => {
  const manuscript = "Randomized controlled trial.\nResults: OR = 2.67 (95% CI 1.40 to 5.10, p = 0.003).";
  const baseReview = makeBaseReviewDoc("uid-alice", "rev-c1", "POST_PUBLICATION_APPRAISAL");
  baseReview.structuredFindingsJson = JSON.stringify([
    {
      id: "F-01",
      title: "Screen",
      allegation: "2x2 screen",
      severity: "MINOR",
      status: "FLAGGED_BY_AUTOMATED_SCREEN",
      evidenceState: "ARITHMETIC_RECONSTRUCTED",
      supportingEvidence: [
        {
          documentSha256: sha256Hex(manuscript),
          anchorId: "ANC-0000000000000001",
          pageNumber: 1,
          section: "RESULTS",
          startOffset: manuscript.indexOf("OR = 2.67"),
          endOffset: manuscript.indexOf("OR = 2.67") + 9,
          exactQuote: "OR = 2.67",
          exactQuoteSha256: sha256Hex("OR = 2.67"),
        },
      ],
    },
  ]);

  const consentDigest = sha256Hex("consent-c1");
  const manuscriptSha256 = sha256Hex(manuscript);
  const job = {
    userId: "uid-alice",
    reviewMode: "POST_PUBLICATION_APPRAISAL",
    consentRecordPath: "users/uid-alice/consent_records/consent-c1",
    consentDigestAtApproval: consentDigest,
  };

  const unadjVerified = validateCanonicalReviewBeforeSigning({
    reviewDoc: { ...baseReview, validationStatus: "VERIFIED" },
    job,
    manuscriptText: manuscript,
    recomputedManuscriptSha256: manuscriptSha256,
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: "",
    verifiedConsentDigest: consentDigest,
    humanAdjudicationVerified: false,
    externalBenchmarkValidated: false,
  });
  assert.equal(unadjVerified.valid, false);
  assert.ok(unadjVerified.errors.some((e) => /un-adjudicated|human adjudication/i.test(e)));

  const unadjCaveats = validateCanonicalReviewBeforeSigning({
    reviewDoc: { ...baseReview, validationStatus: "ADJUDICATED_WITH_CAVEATS" },
    job,
    manuscriptText: manuscript,
    recomputedManuscriptSha256: manuscriptSha256,
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: "",
    verifiedConsentDigest: consentDigest,
    humanAdjudicationVerified: false,
    externalBenchmarkValidated: false,
  });
  assert.equal(unadjCaveats.valid, false);
  assert.ok(unadjCaveats.errors.some((e) => /un-adjudicated|human adjudication/i.test(e)));

  const unbenchmarkedCalibrated = validateCanonicalReviewBeforeSigning({
    reviewDoc: {
      ...baseReview,
      validationStatus: "ADJUDICATED_WITH_CAVEATS",
      scoreStatus: "EXPERT_CALIBRATED",
      credibilityScore: 80,
      methodologyScore: 8,
      significanceScore: 8,
      clarityScore: 8,
      originalityScore: 8,
      mathRigorScore: 8,
      reproducibilityScore: 8,
      scoreValue: 80,
      compositeScore: 80,
    },
    job,
    manuscriptText: manuscript,
    recomputedManuscriptSha256: manuscriptSha256,
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: "",
    verifiedConsentDigest: consentDigest,
    humanAdjudicationVerified: true,
    externalBenchmarkValidated: false,
  });
  assert.equal(unbenchmarkedCalibrated.valid, false);
  assert.ok(unbenchmarkedCalibrated.errors.some((e) => /EXPERT_CALIBRATED/i.test(e)));
});

test("Shared golden medical audit fixtures pass server scientific hardening invariants across all 7 scenarios", async () => {
  const fixturesPath = path.join(__dirname, "golden_medical_audit_fixtures.json");
  const fixtureBundle = JSON.parse(fs.readFileSync(fixturesPath, "utf8"));
  assert.equal(fixtureBundle.fixtures.length, 7);

  for (const fx of fixtureBundle.fixtures) {
    const manuscriptSha256 = sha256Hex(fx.manuscriptText);
    const codeSha256 = fx.replicationCodeText ? sha256Hex(fx.replicationCodeText) : "";
    const adjudication = await runServerRefereeAdjudication({
      job: {
        userId: "golden-user",
        jobId: `job_${fx.id}`,
        reviewMode: "POST_PUBLICATION_APPRAISAL",
      },
      uploadDoc: {
        title: fx.id,
        authors: "Golden Fixture Author",
        publicationYear: "2025",
        venueOrCitation: "Golden Benchmark",
      },
      manuscriptText: fx.manuscriptText,
      replicationCodeText: fx.replicationCodeText,
      recomputedManuscriptSha256: manuscriptSha256,
      recomputedReplicationCodeSha256: codeSha256,
      recomputedPdfVisionDigestSha256: "",
    });

    assert.equal(adjudication.validationStatus, "AUTOMATED_SCREENING_ONLY");
    assert.equal(adjudication.credibilityScore, 0);
    assert.equal(adjudication.scoreStatus, "SCREENING_SIGNAL");
    const dossier = JSON.parse(adjudication.medicalAuditDossierJson);
    const exp = fx.expected;
    const findProp = (id) => (dossier.psychiatryAudit.propositionRecords || []).find((p) => p.propositionId === id);

    const canonicalToServerDesigns = {
      PARALLEL_RANDOMIZED_TRIAL: ["RANDOMIZED_CONTROLLED_TRIAL_PARALLEL", "PARALLEL_RANDOMIZED_TRIAL"],
      COHORT_STUDY: ["RETROSPECTIVE_COHORT_EHR_REGISTRY_STUDY", "PROSPECTIVE_COHORT_STUDY", "OBSERVATIONAL_COHORT", "COHORT_STUDY"],
      OBSERVATIONAL_COHORT: ["RETROSPECTIVE_COHORT_EHR_REGISTRY_STUDY", "PROSPECTIVE_COHORT_STUDY", "OBSERVATIONAL_COHORT"],
    };
    if (exp.primaryStudyDesign) {
      const allowed = canonicalToServerDesigns[exp.primaryStudyDesign] || [exp.primaryStudyDesign];
      assert.ok(
        allowed.includes(dossier.routingResult.primaryClassification),
        `${fx.id} design mismatch: got ${dossier.routingResult.primaryClassification}, expected one of ${allowed.join(", ")}`
      );
    }
    if (exp.primaryFramework) {
      assert.equal(dossier.riskOfBiasProfile.primaryFramework, exp.primaryFramework, `${fx.id} framework mismatch`);
    }
    if (typeof exp.structuredInterviewUsed === "boolean") {
      assert.equal(dossier.psychiatryAudit.diagnosticAudit.structuredInterviewUsed, exp.structuredInterviewUsed, `${fx.id} structuredInterviewUsed mismatch`);
    }
    if (typeof exp.diagnosticBlindingReported === "boolean") {
      assert.equal(dossier.psychiatryAudit.diagnosticAudit.diagnosticBlindingReported, exp.diagnosticBlindingReported, `${fx.id} blinding mismatch`);
    }
    if (typeof exp.conflictingPropositionsCount === "number") {
      assert.equal(dossier.psychiatryAudit.conflictingPropositionsCount, exp.conflictingPropositionsCount, `${fx.id} conflicts mismatch`);
    }
    if (typeof exp.minConflictingPropositionsCount === "number") {
      assert.ok(dossier.psychiatryAudit.conflictingPropositionsCount >= exp.minConflictingPropositionsCount, `${fx.id} min conflicts mismatch`);
    }
    if (exp.structuredInterviewStatus) {
      const siProp = findProp("PSY-PROP-STRUCTURED-INTERVIEW");
      assert.ok(siProp, `${fx.id} missing PSY-PROP-STRUCTURED-INTERVIEW`);
      assert.equal(siProp.status, exp.structuredInterviewStatus, `${fx.id} proposition status`);
      if (exp.structuredInterviewBackgroundMentionOnly) {
        assert.equal(siProp.clarification, "BACKGROUND_OR_DISCUSSION_MENTION_ONLY_NOT_LOCATED_IN_METHODS");
      }
    }
    if (exp.blindingStatus) {
      const blProp = findProp("PSY-PROP-DIAGNOSTIC-BLINDING") || findProp("PSY-PROP-BLINDING-INTEGRITY");
      assert.ok(blProp, `${fx.id} missing blinding proposition`);
      assert.equal(blProp.status, exp.blindingStatus, `${fx.id} blinding proposition status`);
    }
    if (exp.requiresInsufficientInfoDomain) {
      const domains = dossier.riskOfBiasProfile.frameworkAdapterResult.officialDomains;
      assert.ok(
        domains.some((d) => d.judgment === ROB_JUDGMENTS.NO_INFORMATION),
        `${fx.id} must preserve NO_INFORMATION`
      );
    }
    if (exp.expectedApplicability) {
      assert.equal(dossier.clinicalApplicability.category, exp.expectedApplicability, `${fx.id} applicability mismatch`);
    }
    if (typeof exp.mcidAssessable === "boolean") {
      const isMcidAssessable = dossier.mcidEvaluation.status !== "MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL";
      assert.equal(isMcidAssessable, exp.mcidAssessable, `${fx.id} mcidAssessable mismatch`);
      if (!exp.mcidAssessable) {
        assert.ok(dossier.seniorClinicianSummary.includes("MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL"));
      }
    }
    if (exp.codeReproducibilityState) {
      assert.equal(dossier.codeReproducibilityState, exp.codeReproducibilityState, `${fx.id} code state mismatch`);
    }
    if (typeof exp.minNotAssessedMethodsCount === "number") {
      assert.ok(
        dossier.statisticalMethodCoverage.unsupportedNotAssessedCount >= exp.minNotAssessedMethodsCount,
        `${fx.id} unsupported method disclosure count`
      );
      for (const reqMethod of exp.requiredNotAssessedMethods) {
        const hit = dossier.statisticalMethodCoverage.perMethodStatus.find((m) => m.method === reqMethod);
        assert.ok(hit && hit.status === "NOT_ASSESSED", `${fx.id} missing NOT_ASSESSED entry for ${reqMethod}`);
      }
    }
  }
});

test("AST/lockfile/sandbox gating separates CODE_TOKEN_SCREENED, CODE_PARSED, CODE_STATIC_CHECKED, and CODE_REPRODUCED", () => {
  const code = "library(stats)\nglm(response ~ arm, family = binomial)";
  assert.equal(
    evaluateCodeReproducibilityStateServer(code, { performTokenScreen: true }),
    ALLOWED_CODE_REPRO_STATES.CODE_TOKEN_SCREENED
  );
  assert.equal(
    evaluateCodeReproducibilityStateServer(code, { astParserVerified: true }),
    ALLOWED_CODE_REPRO_STATES.CODE_PARSED
  );
  assert.equal(
    evaluateCodeReproducibilityStateServer(code, {
      astParserVerified: true,
      dependencyMetadataVerified: true,
    }),
    ALLOWED_CODE_REPRO_STATES.CODE_STATIC_CHECKED
  );
  assert.equal(
    evaluateCodeReproducibilityStateServer(code, {
      sandboxExecutionReceipt: {
        command: "Rscript run.R",
        lockfileSha256: "a".repeat(64),
        inputHash: "b".repeat(64),
        outputHash: "c".repeat(64),
        timeoutMs: 5000,
        reproduced: true,
      },
    }),
    ALLOWED_CODE_REPRO_STATES.CODE_REPRODUCED
  );
});

test("Reviewer confidentiality, protected assignReviewerSession/revokeReviewerSession endpoints, and superseding appeals preserve blinded peer review", async () => {
  const nowMs = 1_760_200_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k-conf-1", issuer: "paper-critic-backend" };
  const ownerUid = "owner-confidential-1";
  const revId = "rev-confidential-1";
  const {
    handleAssignReviewerSessionHttp,
    handleRevokeReviewerSessionHttp,
    submitAdjudicationAppealOrCorrection,
  } = _internals;

  const store = createInMemoryStore({
    [`users/${ownerUid}/reviews/${revId}`]: makeBaseReviewDoc(ownerUid, revId, "JOURNAL_REFEREE"),
    "editor_admins/editor-chief-1": { active: true, canAssignReviewers: true, role: "CHIEF_EDITOR" },
    "expert_reviewers/rev-psych-1": makeVerifiedReviewer("rev-psych-1", "Board-Certified Psychiatrist"),
    "expert_reviewers/rev-stat-2": makeVerifiedReviewer("rev-stat-2", "Clinical Biostatistician"),
    "expert_reviewers/rev-incompatible-3": makeVerifiedReviewer("rev-incompatible-3", "Astrophysics"),
    "benchmark_validations/bench-psych-1": makeValidBenchmarkDoc("psychiatry", nowMs + 86_400_000),
  });

  // 1. Non-editor attempting to assign a reviewer session -> 403 EDITOR_ROLE_REQUIRED
  {
    const res = makeMockRes();
    await handleAssignReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer non-editor", "x-firebase-appcheck": "ac-ok" },
        body: {
          ownerUid,
          reviewId: revId,
          findingId: "F-01",
          reviewerUid: "rev-psych-1",
          role: "PRIMARY",
          assignmentReason: "Initial blinded psychiatry primary assignment.",
        },
      },
      res,
      {
        store,
        nowMs,
        verifyIdToken: async () => ({ uid: "random-non-editor-uid" }),
        verifyAppCheckToken: async () => ({ appId: "app-1" }),
      }
    );
    assert.equal(res.statusCode, 403);
    assert.equal(res.body.error, "EDITOR_ROLE_REQUIRED");
  }

  // 2. Editor assigning a reviewer with incompatible specialty -> 403 REVIEWER_SPECIALTY_MISMATCH
  {
    const res = makeMockRes();
    await handleAssignReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer editor", "x-firebase-appcheck": "ac-ok" },
        body: {
          ownerUid,
          reviewId: revId,
          findingId: "F-01",
          reviewerUid: "rev-incompatible-3",
          role: "PRIMARY",
          assignmentReason: "Attempting assignment with mismatched specialty.",
        },
      },
      res,
      {
        store,
        nowMs,
        verifyIdToken: async () => ({ uid: "editor-chief-1" }),
        verifyAppCheckToken: async () => ({ appId: "app-1" }),
      }
    );
    assert.equal(res.statusCode, 403);
    assert.equal(res.body.error, "REVIEWER_SPECIALTY_MISMATCH");
  }

  // 3. Editor assigns PRIMARY and SECONDARY sessions, then revokes PRIMARY session and issues a replacement
  const resAssign1 = makeMockRes();
  await handleAssignReviewerSessionHttp(
    {
      method: "POST",
      headers: { authorization: "Bearer editor", "x-firebase-appcheck": "ac-ok" },
      body: {
        ownerUid,
        reviewId: revId,
        findingId: "F-01",
        reviewerUid: "rev-psych-1",
        role: "PRIMARY",
        assignmentReason: "Matched board-certified psychiatrist for primary review.",
      },
    },
    resAssign1,
    {
      store,
      nowMs,
      verifyIdToken: async () => ({ uid: "editor-chief-1" }),
      verifyAppCheckToken: async () => ({ appId: "app-1" }),
    }
  );
  assert.equal(resAssign1.statusCode, 200);
  assert.ok(resAssign1.body.reviewerPseudonym.startsWith("ADJ-TAG-"));

  const resRevoke = makeMockRes();
  await handleRevokeReviewerSessionHttp(
    {
      method: "POST",
      headers: { authorization: "Bearer editor", "x-firebase-appcheck": "ac-ok" },
      body: { ownerUid, reviewId: revId, sessionId: resAssign1.body.sessionId, reason: "Reassigned due to schedule conflict" },
    },
    resRevoke,
    {
      store,
      nowMs: nowMs + 10,
      verifyIdToken: async () => ({ uid: "editor-chief-1" }),
      verifyAppCheckToken: async () => ({ appId: "app-1" }),
    }
  );
  assert.equal(resRevoke.statusCode, 200);
  assert.equal(resRevoke.body.revoked, true);

  // Attempting to use revoked session fails with 409 SESSION_REVOKED
  const resUseRevoked = makeMockRes();
  await handleSubmitHumanAdjudicationHttp(
    {
      method: "POST",
      headers: { authorization: "Bearer rev1", "x-firebase-appcheck": "ac-ok" },
      body: {
        ownerUid,
        reviewId: revId,
        findingId: "F-01",
        sessionId: resAssign1.body.sessionId,
        nonce: "nonce_revoked_1",
        idempotencyKey: "idem_revoked_1",
        humanRationale: "Attempting to submit with a revoked reviewer session.",
      },
    },
    resUseRevoked,
    {
      store,
      signerConfig,
      nowMs: nowMs + 20,
      verifyIdToken: async () => ({ uid: "rev-psych-1" }),
      verifyAppCheckToken: async () => ({ appId: "app-1" }),
    }
  );
  assert.equal(resUseRevoked.statusCode, 403);
  assert.equal(resUseRevoked.body.error, "SESSION_REVOKED");

  // Re-issue active PRIMARY and SECONDARY sessions and complete adjudication
  const activePrimary = await issueReviewerSession({
    store,
    ownerUid,
    reviewId: revId,
    findingId: "F-01",
    reviewerUid: "rev-psych-1",
    role: "PRIMARY",
    nowMs: nowMs + 30,
  });
  const activeSecondary = await issueReviewerSession({
    store,
    ownerUid,
    reviewId: revId,
    findingId: "F-01",
    reviewerUid: "rev-stat-2",
    role: "SECONDARY",
    nowMs: nowMs + 30,
  });

  await submitServerHumanAdjudication({
    store,
    ownerUid,
    authenticatedActorUid: "rev-psych-1",
    appCheckVerified: true,
    sessionId: activePrimary.sessionId,
    nonce: "nonce_conf_p1",
    idempotencyKey: "idem_conf_p1",
    reviewId: revId,
    findingId: "F-01",
    rationale: "Primary reviewer Dr. rev-psych-1 (rev-psych-1@clinic.org) confirmed 2x2 counts.",
    signerConfig,
    nowMs: nowMs + 40,
  });

  const committed = await submitServerHumanAdjudication({
    store,
    ownerUid,
    authenticatedActorUid: "rev-stat-2",
    appCheckVerified: true,
    sessionId: activeSecondary.sessionId,
    nonce: "nonce_conf_s2",
    idempotencyKey: "idem_conf_s2",
    reviewId: revId,
    findingId: "F-01",
    rationale: "Secondary reviewer rev-stat-2 verified OR and held-out benchmark receipt.",
    calibratedScores: { methodologyScore: 8, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
    benchmarkValidationId: "bench-psych-1",
    signerConfig,
    nowMs: nowMs + 50,
  });

  // Verify owner-visible redacted_adjudications record and new review version contain ZERO reviewer UIDs, emails, COI statements, or session IDs
  const redactedDoc = store.docs.get(committed.redactedAdjudicationPath);
  assert.ok(redactedDoc, "Owner-facing redacted adjudication record must be created");
  const redactedSerialized = JSON.stringify(redactedDoc);
  assert.ok(!redactedSerialized.includes("rev-psych-1"), "Redacted adjudication must not leak primaryReviewerUid");
  assert.ok(!redactedSerialized.includes("rev-stat-2"), "Redacted adjudication must not leak secondaryReviewerUid");
  assert.ok(!redactedSerialized.includes("clinic.org"), "Redacted rationale must scrub reviewer email addresses");
  assert.equal("primaryReviewerUid" in redactedDoc, false);
  assert.equal("secondaryReviewerUid" in redactedDoc, false);
  assert.equal("primaryReviewerCoiStatement" in redactedDoc, false);
  assert.equal("secondaryReviewerCoiStatement" in redactedDoc, false);
  assert.equal("primaryReviewerSessionId" in redactedDoc, false);
  assert.ok(redactedDoc.benchmarkReceiptSha256 && redactedDoc.benchmarkReceiptSha256.length === 64);

  const promotedReview = store.docs.get(`users/${ownerUid}/reviews/${committed.newReviewVersionId}`);
  assert.ok(!promotedReview.structuredFindingsJson.includes("rev-psych-1"));
  assert.ok(!promotedReview.structuredFindingsJson.includes("rev-stat-2"));
  const promotedManifest = JSON.parse(promotedReview.analysisManifestJson);
  assert.equal("corpusVersion" in promotedManifest, false);
  assert.equal(promotedManifest.benchmarkReceiptSha256.length, 64);

  // Verify confidential_reviewer_ledger contains retention metadata
  const priorAdjudicationId = committed.adjudicationPath.split("/").pop();
  const ledgerDoc = store.docs.get(`confidential_reviewer_ledger/${revId}_${priorAdjudicationId}`);
  assert.ok(ledgerDoc);
  assert.equal(ledgerDoc.retentionPolicyId, "reviewer-governance-retention-v1");
  assert.equal(ledgerDoc.anonymityPreservedPostPublication, true);

  // Verify superseding appeal/correction preserves prior adjudication record immutably
  const appealRes = await submitAdjudicationAppealOrCorrection({
    store,
    authenticatedEditorUid: "editor-chief-1",
    appCheckVerified: true,
    ownerUid,
    reviewId: revId,
    priorAdjudicationId,
    findingId: "F-01",
    appealReason: "Post-publication erratum clarified denominator count and requires superseding quorum.",
    nowMs: nowMs + 500,
  });
  assert.equal(appealRes.status, "OPEN_FOR_SUPERSEDING_QUORUM");
  assert.ok(store.docs.get(committed.adjudicationPath), "Prior adjudication record must remain immutable");
});

test("Statistical method ontology v2 tracks distinct method families, mention-only vs execution, unknown detectors, and proposition/transportability attributes", async () => {
  const manuscriptText = `[PAGE 1]
Title: Randomized Trial of Esketamine With Mixed-Effects and Survival Analysis
Abstract
We conducted a double-blind randomized trial.
Introduction
Previous trials have used propensity score matching and network meta-analysis to compare antidepressants.
Methods
Eligible adult patients with treatment-resistant depression (DSM-5-TR, aged 18 to 64 years, baseline MADRS >= 28) were enrolled at 12 academic medical center outpatient clinics (n = 200).
Patients were randomized to intranasal esketamine 56 mg twice weekly plus oral antidepressant versus oral antidepressant plus matched placebo for 8 weeks of follow-up.
Exclusion criteria required excluding patients with psychotic disorder or active substance use disorder.
The primary efficacy endpoint was change from baseline in MADRS total score at week 8, assessed by blinded independent raters.
The CAPS-5 trauma scale will be administered in a planned future extension sub-study.
Longitudinal MADRS scores were analyzed using MMRM (mixed-effects model for repeated measures) and ANCOVA, time-to-relapse was analyzed via Cox proportional hazards regression and Kaplan-Meier curves, and binary remission was analyzed using multivariable logistic regression and 2x2 contingency tables.
We also applied quantum topological persistent spline (QTPS) to exploratory biomarkers.
Results
In the esketamine arm, 48/100 (48.0%) vs 25/100 (25.0%) achieved remission (OR = 2.77, 95% CI 1.52 to 5.05, p = 0.0008).
Mean MADRS change was -15.4 vs -10.2 (MD = -5.2, 95% CI -7.8 to -2.6, p = 0.0001).`;

  const adjudication = await runServerRefereeAdjudication({
    job: { userId: "stat-u1", jobId: "job-stat-v2", reviewMode: "CLINICAL_EVIDENCE_APPRAISAL" },
    uploadDoc: { title: "Stat Ontology v2 Test", authors: "Lee et al.", publicationYear: "2025", venueOrCitation: "Journal" },
    manuscriptText,
    replicationCodeText: "",
    recomputedManuscriptSha256: sha256Hex(manuscriptText),
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: "",
  });

  const dossier = JSON.parse(adjudication.medicalAuditDossierJson);
  const cov = dossier.statisticalMethodCoverage;
  assert.equal(cov.ontologyVersion, "stat-method-ontology-v3");
  assert.ok(cov.reconstructedMethodsCount >= 2, "Multiple distinct reconstructable method families must be counted separately, never collapsed into 1");
  assert.equal(cov.executionVerifiedMethodsCount, 0, "Regex-based bounded arithmetic reconstruction must NEVER report executionVerifiedMethodsCount > 0");
  assert.ok(cov.perMethodStatus.every((m) => m.methodUseState !== "METHOD_EXECUTION_VERIFIED"), "METHOD_EXECUTION_VERIFIED must never be emitted from regex checks");
  assert.ok(cov.perMethodStatus.some((m) => m.methodUseState === "METHOD_RESULT_RECONSTRUCTED" && m.numericReconstructionPassed === true && m.executionReproduced === false && m.modelSpecificationVerified === false));
  assert.ok(cov.unsupportedNotAssessedCount >= 3, "MMRM, Cox PH, Kaplan-Meier, ANCOVA, logistic regression must be tracked individually");
  assert.ok(cov.mentionOnlyMethodsCount >= 1, "Introduction mentions (propensity score, network meta-analysis) must be classified as METHOD_MENTION_ONLY");
  assert.ok(cov.claimCoverageRatio >= 0 && cov.claimCoverageRatio <= 1);
  assert.ok(cov.coverageLowerBound95 >= 0 && cov.coverageLowerBound95 <= cov.coverageRatio);
  assert.equal(cov.completenessAbstentionRequired, true);

  // Verify planned-only psychiatric proposition detection and structured attributes
  const props = dossier.psychiatryAudit.propositionRecords;
  const blindingProp = props.find((p) => p.propositionId === "PSY-PROP-DIAGNOSTIC-BLINDING");
  assert.ok(blindingProp);
  assert.ok(["ADMINISTERED", "ADMINISTERED_AND_ANALYZED"].includes(blindingProp.actualUseState));
  const plannedInterviewProp = props.find((p) => p.propositionId === "PSY-PROP-STRUCTURED-INTERVIEW");
  assert.ok(plannedInterviewProp);
  assert.equal(plannedInterviewProp.actualUseState, "PLANNED_ONLY");
  assert.equal(plannedInterviewProp.reportedPositive, false);

  // Verify evidence-anchored transportability records
  const app = dossier.clinicalApplicability;
  assert.ok(Array.isArray(app.transportabilityEvidenceRecords));
  assert.equal(app.transportabilityEvidenceRecords.length, 7);
  assert.ok(app.transportabilityEvidenceRecords.every((r) => r.reported && r.sourceAnchor));
});

test("Opaque per-adjudication reviewer tags prevent cross-finding/revision/role correlation and owner audit events omit actorPseudonym", async () => {
  const { publicKey, privateKey } = generateTestKeyPair();
  const signerConfig = { keyId: "k-opaque-1", privateKeyPem: privateKey, publicKeyPem: publicKey };
  const ownerUid = "owner-opaque-1";
  const revId = "rev-opaque-1";
  const nowMs = Date.UTC(2026, 11, 1, 16, 0, 0);

  assert.equal(REVIEWER_ANONYMITY_POLICY, "DOUBLE_BLIND_OPAQUE_PER_ADJUDICATION_POST_PUBLICATION_PRESERVED");

  const baseDoc = makeBaseReviewDoc(ownerUid, revId, "JOURNAL_REFEREE");
  const baseFindings = JSON.parse(baseDoc.structuredFindingsJson);
  baseFindings.push({ ...baseFindings[0], id: "F-02", title: "Secondary blinding check" });
  baseDoc.structuredFindingsJson = JSON.stringify(baseFindings);

  const store = createInMemoryStore({
    [`users/${ownerUid}/reviews/${revId}`]: baseDoc,
    "editor_admins/editor-1": { active: true, canAssignReviewers: true, role: "CHIEF_EDITOR" },
    "expert_reviewers/rev-psych-1": makeVerifiedReviewer("rev-psych-1", "Board-Certified Psychiatrist"),
    "expert_reviewers/rev-stat-2": makeVerifiedReviewer("rev-stat-2", "Clinical Biostatistician"),
    "benchmark_validations/bench-psych-1": makeValidBenchmarkDoc("psychiatry", nowMs + 86_400_000),
  });

  // Same reviewer pair adjudicates F-01 (PRIMARY=rev-psych-1, SECONDARY=rev-stat-2) and F-02 (roles swapped)
  const s1p = await issueReviewerSession({ store, ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-psych-1", role: "PRIMARY", nowMs });
  const s1s = await issueReviewerSession({ store, ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-stat-2", role: "SECONDARY", nowMs });
  await submitServerHumanAdjudication({
    store, ownerUid, authenticatedActorUid: "rev-psych-1", appCheckVerified: true,
    sessionId: s1p.sessionId, nonce: "n1p", idempotencyKey: "i1p", reviewId: revId, findingId: "F-01",
    rationale: "Primary verification for finding F-01 completed.", signerConfig, nowMs: nowMs + 10,
  });
  const adj1 = await submitServerHumanAdjudication({
    store, ownerUid, authenticatedActorUid: "rev-stat-2", appCheckVerified: true,
    sessionId: s1s.sessionId, nonce: "n1s", idempotencyKey: "i1s", reviewId: revId, findingId: "F-01",
    rationale: "Secondary verification for finding F-01 completed.",
    calibratedScores: { methodologyScore: 8, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
    benchmarkValidationId: "bench-psych-1", signerConfig, nowMs: nowMs + 20,
  });

  // Second finding on the newly promoted review version with the SAME reviewers (roles swapped)
  const revId2 = adj1.newReviewVersionId;
  const s2p = await issueReviewerSession({ store, ownerUid, reviewId: revId2, findingId: "F-02", reviewerUid: "rev-stat-2", role: "PRIMARY", nowMs: nowMs + 30 });
  const s2s = await issueReviewerSession({ store, ownerUid, reviewId: revId2, findingId: "F-02", reviewerUid: "rev-psych-1", role: "SECONDARY", nowMs: nowMs + 30 });
  await submitServerHumanAdjudication({
    store, ownerUid, authenticatedActorUid: "rev-stat-2", appCheckVerified: true,
    sessionId: s2p.sessionId, nonce: "n2p", idempotencyKey: "i2p", reviewId: revId2, findingId: "F-02",
    rationale: "Primary verification for finding F-02 completed.", signerConfig, nowMs: nowMs + 40,
  });
  const adj2 = await submitServerHumanAdjudication({
    store, ownerUid, authenticatedActorUid: "rev-psych-1", appCheckVerified: true,
    sessionId: s2s.sessionId, nonce: "n2s", idempotencyKey: "i2s", reviewId: revId2, findingId: "F-02",
    rationale: "Secondary verification for finding F-02 completed.",
    calibratedScores: { methodologyScore: 8, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
    benchmarkValidationId: "bench-psych-1", signerConfig, nowMs: nowMs + 50,
  });

  const red1 = store.docs.get(adj1.redactedAdjudicationPath);
  const red2 = store.docs.get(adj2.redactedAdjudicationPath);
  const tags = [
    red1.primaryReviewerPseudonym,
    red1.secondaryReviewerPseudonym,
    red2.primaryReviewerPseudonym,
    red2.secondaryReviewerPseudonym,
  ];
  assert.ok(tags.every((t) => /^ADJ-TAG-[0-9a-f]{16}$/.test(t)), `Expected opaque ADJ-TAG-<16hex>, got ${JSON.stringify(tags)}`);
  assert.equal(new Set(tags).size, 4, "Same reviewer across findings/revisions/roles MUST receive distinct non-correlatable opaque tags");
  assert.equal(red1.anonymityPolicy, REVIEWER_ANONYMITY_POLICY);

  // Every owner-readable adjudication_audit_events/* document MUST omit actorPseudonym and actorUid
  const ownerAuditEvents = [...store.docs.entries()].filter(([k]) => k.startsWith(`users/${ownerUid}/adjudication_audit_events/`));
  assert.ok(ownerAuditEvents.length >= 2);
  for (const [docPath, doc] of ownerAuditEvents) {
    assert.equal("actorPseudonym" in doc, false, `${docPath} must not expose actorPseudonym to manuscript owner`);
    assert.equal("actorUid" in doc, false, `${docPath} must not expose actorUid to manuscript owner`);
  }
});

test("Editor assignment/revocation endpoints enforce payload limits, reason/TTL validation, active-slot uniqueness, idempotency, rate/swap quotas, and security alerts", async () => {
  const ownerUid = "owner-hardening-1";
  const revId = "rev-hardening-1";
  const nowMs = Date.UTC(2026, 11, 1, 17, 0, 0);
  const { handleAssignReviewerSessionHttp, handleRevokeReviewerSessionHttp } = _internals;

  const store = createInMemoryStore({
    [`users/${ownerUid}/reviews/${revId}`]: makeBaseReviewDoc(ownerUid, revId, "JOURNAL_REFEREE"),
    "editor_admins/editor-1": { active: true, canAssignReviewers: true, role: "CHIEF_EDITOR" },
    "expert_reviewers/rev-psych-1": makeVerifiedReviewer("rev-psych-1", "Board-Certified Psychiatrist"),
    "expert_reviewers/rev-stat-2": makeVerifiedReviewer("rev-stat-2", "Clinical Biostatistician"),
  });

  const editorCtx = (ts) => ({
    store,
    nowMs: ts,
    verifyIdToken: async () => ({ uid: "editor-1" }),
    verifyAppCheckToken: async () => ({ appId: "app-1" }),
  });

  // 1. Payload size > 16KB -> 413 PAYLOAD_TOO_LARGE
  {
    const res = makeMockRes();
    await handleAssignReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
        body: { ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-psych-1", role: "PRIMARY", assignmentReason: "x".repeat(20_000) },
      },
      res,
      editorCtx(nowMs)
    );
    assert.equal(res.statusCode, 413);
    assert.equal(res.body.error, "PAYLOAD_TOO_LARGE");
  }

  // 2. Missing/short assignmentReason -> 400 INVALID_ASSIGNMENT_REASON
  {
    const res = makeMockRes();
    await handleAssignReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
        body: { ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-psych-1", role: "PRIMARY", assignmentReason: "short" },
      },
      res,
      editorCtx(nowMs + 1)
    );
    assert.equal(res.statusCode, 400);
    assert.equal(res.body.error, "INVALID_ASSIGNMENT_REASON");
  }

  // 3. Out-of-bounds ttlMs -> 400 INVALID_ASSIGNMENT_TTL
  {
    const res = makeMockRes();
    await handleAssignReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
        body: {
          ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-psych-1", role: "PRIMARY",
          assignmentReason: "Valid blinded assignment reason for TTL check.",
          ttlMs: 1000, // below 15 minutes
        },
      },
      res,
      editorCtx(nowMs + 2)
    );
    assert.equal(res.statusCode, 400);
    assert.equal(res.body.error, "INVALID_ASSIGNMENT_TTL");
  }

  // 4. Valid assignment with idempotencyKey -> 200, and replay with same idempotencyKey returns identical sessionId
  const resFirst = makeMockRes();
  await handleAssignReviewerSessionHttp(
    {
      method: "POST",
      headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
      body: {
        ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-psych-1", role: "PRIMARY",
        assignmentReason: "Primary psychiatry verification for finding F-01.",
        idempotencyKey: "assign_idem_001",
      },
    },
    resFirst,
    editorCtx(nowMs + 10)
  );
  assert.equal(resFirst.statusCode, 200);

  const resReplay = makeMockRes();
  await handleAssignReviewerSessionHttp(
    {
      method: "POST",
      headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
      body: {
        ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-psych-1", role: "PRIMARY",
        assignmentReason: "Primary psychiatry verification for finding F-01.",
        idempotencyKey: "assign_idem_001",
      },
    },
    resReplay,
    editorCtx(nowMs + 11)
  );
  assert.equal(resReplay.statusCode, 200);
  assert.equal(resReplay.body.idempotentReplay, true);
  assert.equal(resReplay.body.sessionId, resFirst.body.sessionId);

  // 5. Attempting a second active session for the same (findingId, role) without revoking -> 409 ACTIVE_SESSION_ALREADY_EXISTS
  {
    const resDup = makeMockRes();
    await handleAssignReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
        body: {
          ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-stat-2", role: "PRIMARY",
          assignmentReason: "Attempting conflicting active primary slot.",
          idempotencyKey: "assign_idem_dup",
        },
      },
      resDup,
      editorCtx(nowMs + 12)
    );
    assert.equal(resDup.statusCode, 409);
    assert.equal(resDup.body.error, "ACTIVE_SESSION_ALREADY_EXISTS");
  }

  // 6. Repeatedly revoke and swap reviewers on F-01 -> triggers REPEATED_REVIEWER_SWAPPING alert (>=2 swaps) and 429 FINDING_SWAP_QUOTA_EXCEEDED once quota (4) is reached
  let currentSessionId = resFirst.body.sessionId;
  for (let swap = 1; swap <= 3; swap++) {
    const revRes = makeMockRes();
    await handleRevokeReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
        body: { ownerUid, reviewId: revId, sessionId: currentSessionId, reason: `Schedule conflict swap #${swap}` },
      },
      revRes,
      editorCtx(nowMs + 100 + swap * 10)
    );
    assert.equal(revRes.statusCode, 200);

    const nextRes = makeMockRes();
    await handleAssignReviewerSessionHttp(
      {
        method: "POST",
        headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
        body: {
          ownerUid, reviewId: revId, findingId: "F-01",
          reviewerUid: swap % 2 === 1 ? "rev-stat-2" : "rev-psych-1",
          role: "PRIMARY",
          assignmentReason: `Replacement reviewer assignment swap #${swap}.`,
          idempotencyKey: `assign_swap_${swap}`,
        },
      },
      nextRes,
      editorCtx(nowMs + 105 + swap * 10)
    );
    assert.equal(nextRes.statusCode, 200);
    currentSessionId = nextRes.body.sessionId;
  }

  // Verify REPEATED_REVIEWER_SWAPPING security alert was recorded
  const swapAlerts = [...store.docs.entries()].filter(
    ([k, v]) => k.startsWith("security_alerts/") && v.alertType === "REPEATED_REVIEWER_SWAPPING"
  );
  assert.ok(swapAlerts.length >= 1, "Repeated reviewer swapping must emit a server-only REPEATED_REVIEWER_SWAPPING security alert");

  // 4th revoke + swap attempt (5th total assignment on finding F-01) must hit 429 FINDING_SWAP_QUOTA_EXCEEDED
  const revRes4 = makeMockRes();
  await handleRevokeReviewerSessionHttp(
    {
      method: "POST",
      headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
      body: { ownerUid, reviewId: revId, sessionId: currentSessionId, reason: "Fourth swap attempting reviewer shopping" },
    },
    revRes4,
    editorCtx(nowMs + 200)
  );
  assert.equal(revRes4.statusCode, 200);

  const resQuotaBlocked = makeMockRes();
  await handleAssignReviewerSessionHttp(
    {
      method: "POST",
      headers: { authorization: "Bearer ed", "x-firebase-appcheck": "ac" },
      body: {
        ownerUid, reviewId: revId, findingId: "F-01", reviewerUid: "rev-stat-2", role: "PRIMARY",
        assignmentReason: "Exceeding per-finding swap quota.",
        idempotencyKey: "assign_swap_4",
      },
    },
    resQuotaBlocked,
    editorCtx(nowMs + 205)
  );
  assert.equal(resQuotaBlocked.statusCode, 429);
  assert.equal(resQuotaBlocked.body.error, "FINDING_SWAP_QUOTA_EXCEEDED");
});

test("Scientific method-use semantics treat Abstract as summary-only, UNCLASSIFIED_BODY and Results-only without Methods as METHOD_UNKNOWN, and distinguish METHOD_PLANNED vs METHOD_RESULT_LINKED", async () => {
  const manuscriptText = `[PAGE 1]
Title: Section-Aware Statistical Semantics Test
Abstract
We used Cox proportional hazards regression and Kaplan-Meier survival curves in this trial.
Methods
Binary remission was modeled with multivariable logistic regression.
Results
Logistic regression yielded significant remission differences. Marginal structural models (IPTW) showed balanced covariates.
`;
  const adjudication = await runServerRefereeAdjudication({
    job: { userId: "sem-u1", jobId: "job-sem-1", reviewMode: "CLINICAL_EVIDENCE_APPRAISAL" },
    uploadDoc: { title: "Section Semantics", authors: "Ng et al.", publicationYear: "2026", venueOrCitation: "Journal" },
    manuscriptText,
    replicationCodeText: "",
    recomputedManuscriptSha256: sha256Hex(manuscriptText),
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: "",
  });

  const dossier = JSON.parse(adjudication.medicalAuditDossierJson);
  const cov = dossier.statisticalMethodCoverage;
  const byId = Object.fromEntries(cov.perMethodStatus.map((m) => [m.methodId, m]));

  // Abstract-only mentions must be METHOD_MENTION_ONLY, never execution
  assert.equal(byId.METH_COX_PH.methodUseState, "METHOD_MENTION_ONLY");

  // Methods + linked Results -> METHOD_RESULT_LINKED
  assert.equal(byId.METH_GLM.methodUseState, "METHOD_RESULT_LINKED");

  // Results-only without Methods specification -> METHOD_UNKNOWN
  assert.equal(byId.METH_MSM_IPTW.methodUseState, "METHOD_UNKNOWN");

  // Protocol / Methods-only manuscript without a Results section -> METHOD_PLANNED
  const protocolText = `[PAGE 1]
Title: Statistical Analysis Plan Protocol
Methods
Longitudinal outcomes will be analyzed using MMRM (mixed-effects model for repeated measures).`;
  const protocolAdj = await runServerRefereeAdjudication({
    job: { userId: "sem-u-proto", jobId: "job-sem-proto", reviewMode: "CLINICAL_EVIDENCE_APPRAISAL" },
    uploadDoc: { title: "SAP Protocol", authors: "Ng et al.", publicationYear: "2026", venueOrCitation: "Journal" },
    manuscriptText: protocolText,
    replicationCodeText: "",
    recomputedManuscriptSha256: sha256Hex(protocolText),
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: "",
  });
  const protoCov = JSON.parse(protocolAdj.medicalAuditDossierJson).statisticalMethodCoverage;
  assert.ok(protoCov.perMethodStatus.some((m) => m.methodId === "METH_MMRM_LME" && m.methodUseState === "METHOD_PLANNED"));

  // Unclassified body text (no section headers) must NEVER count as verified execution -> METHOD_UNKNOWN
  const unclassifiedText = "[PAGE 1]\nThis unstructured note mentions Cox proportional hazards regression and MMRM without section headers.";
  const unclassifiedAdj = await runServerRefereeAdjudication({
    job: { userId: "sem-u2", jobId: "job-sem-2", reviewMode: "CLINICAL_EVIDENCE_APPRAISAL" },
    uploadDoc: { title: "Unclassified", authors: "Ng et al.", publicationYear: "2026", venueOrCitation: "Journal" },
    manuscriptText: unclassifiedText,
    replicationCodeText: "",
    recomputedManuscriptSha256: sha256Hex(unclassifiedText),
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: "",
  });
  const uncov = JSON.parse(unclassifiedAdj.medicalAuditDossierJson).statisticalMethodCoverage;
  assert.ok(uncov.perMethodStatus.some((m) => m.methodId === "METH_COX_PH" && m.methodUseState === "METHOD_UNKNOWN"));
  assert.equal(uncov.executionVerifiedMethodsCount, 0);
});

test("Visual & supplementary extraction coverage requires immutable anchors, sets real pagesOmitted/claimsSkipped, and enforces completenessAbstentionRequired", async () => {
  const manuscriptText = `[PAGE 1]
Title: Trial With Tables, Figures, Equations, and Supplementary Appendix
Methods
Randomized controlled trial of 200 adults. See Table 1, Table 2, Figure 1, Equation 1, Supplementary Table S1, and Appendix A for full stratified models.
Results
Remission occurred in 48/100 vs 25/100 patients (OR = 2.77, 95% CI 1.52 to 5.05, p = 0.0008).`;

  const page1Hash = "1".repeat(64);
  const page2Hash = "2".repeat(64);
  const validManifest = JSON.stringify({
    schema: "paper_critic_pdf_vision_manifest_v1",
    totalDocumentPages: 4,
    pages: [
      { pageNumber: 1, imageSha256: page1Hash, width: 1200, height: 1600 },
      { pageNumber: 2, imageSha256: page2Hash, width: 1200, height: 1600 },
    ],
    tableExtractions: [
      {
        tableId: "Table 1",
        pageNumber: 2,
        pageImageSha256: page2Hash,
        cells: [
          { rowIndex: 1, colIndex: 2, value: "48/100", boundingBox: { x: 0.1, y: 0.2, width: 0.2, height: 0.05 } },
        ],
      },
    ],
  });

  const adj = await runServerRefereeAdjudication({
    job: { userId: "vis-u1", jobId: "job-vis-1", reviewMode: "CLINICAL_EVIDENCE_APPRAISAL" },
    uploadDoc: {
      title: "Visual Coverage Test",
      authors: "Kim et al.",
      publicationYear: "2026",
      venueOrCitation: "Journal",
      pdfVisionManifestJson: validManifest,
    },
    manuscriptText,
    replicationCodeText: "",
    recomputedManuscriptSha256: sha256Hex(manuscriptText),
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: recomputePdfVisionManifestDigest(validManifest),
  });

  const coverage = JSON.parse(adj.refereeCoverageJson);
  const dossier = JSON.parse(adj.medicalAuditDossierJson);
  const cov = dossier.statisticalMethodCoverage;
  const vis = cov.visualAndSupplementaryCoverage;

  assert.equal(cov.pagesOmitted, 2, "4-page PDF with 2 rendered pages must report pagesOmitted = 2");
  assert.equal(coverage.pagesOmitted, 2);
  assert.equal(vis.tables.detectedCount, 3);
  assert.equal(vis.tables.extractedCount, 1);
  assert.equal(vis.tables.omittedCount, 2);
  assert.equal(vis.figures.omittedCount, 1);
  assert.equal(vis.equations.omittedCount, 1);
  assert.ok(vis.supplements.omittedCount >= 1);
  assert.ok(vis.appendices.omittedCount >= 1);
  assert.ok(coverage.claimsSkipped >= 5, "Omitted tables/figures/equations/supplements/appendices must populate real claimsSkipped");
  assert.equal(coverage.completenessAbstentionRequired, true);
  assert.equal(cov.completenessAbstentionRequired, true);

  // Unanchored visual extraction (mismatched pageImageSha256) must fail closed with INVALID_VISUAL_ANCHOR
  const badManifest = JSON.stringify({
    schema: "paper_critic_pdf_vision_manifest_v1",
    totalDocumentPages: 2,
    pages: [{ pageNumber: 1, imageSha256: page1Hash, width: 1200, height: 1600 }],
    tableExtractions: [
      {
        tableId: "Table 1",
        pageNumber: 1,
        pageImageSha256: "f".repeat(64), // mismatched page hash!
        cells: [{ rowIndex: 1, colIndex: 1, value: "48/100", boundingBox: { x: 0.1, y: 0.2, width: 0.2, height: 0.05 } }],
      },
    ],
  });
  assert.throws(
    () => recomputePdfVisionManifestDigest(badManifest),
    /INVALID_VISUAL_ANCHOR/
  );
  await assert.rejects(
    () =>
      runServerRefereeAdjudication({
        job: { userId: "vis-u2", jobId: "job-vis-2", reviewMode: "CLINICAL_EVIDENCE_APPRAISAL" },
        uploadDoc: {
          title: "Bad Visual Anchor",
          authors: "Kim et al.",
          publicationYear: "2026",
          venueOrCitation: "Journal",
          pdfVisionManifestJson: badManifest,
        },
        manuscriptText,
        replicationCodeText: "",
        recomputedManuscriptSha256: sha256Hex(manuscriptText),
        recomputedReplicationCodeSha256: "",
        recomputedPdfVisionDigestSha256: sha256Hex(badManifest),
      }),
    /INVALID_VISUAL_ANCHOR/
  );

  // Canonical validator must reject a dossier that claims completeness when visual/supplementary items are omitted
  const tamperedDossier = {
    ...dossier,
    statisticalMethodCoverage: {
      ...cov,
      completenessAbstentionRequired: false,
    },
  };
  const tamperedAdj = {
    ...adj,
    medicalAuditDossierJson: JSON.stringify(tamperedDossier),
    refereeCoverageJson: JSON.stringify({
      ...coverage,
      completenessAbstentionRequired: false,
      standardizedLabel: "Complete Quantitative Audit",
    }),
  };
  const validationRes = validateCanonicalReviewBeforeSigning({
    reviewDoc: tamperedAdj,
    job: { userId: "vis-u1", jobId: "job-vis-1", reviewMode: "CLINICAL_EVIDENCE_APPRAISAL" },
    manuscriptText,
    recomputedManuscriptSha256: sha256Hex(manuscriptText),
    recomputedReplicationCodeSha256: "",
    recomputedPdfVisionDigestSha256: recomputePdfVisionManifestDigest(validManifest),
  });
  assert.equal(validationRes.valid, false);
  assert.ok(
    validationRes.errors.some((e) => /completenessAbstentionRequired|omitted/i.test(e)),
    `Expected completeness abstention error, got: ${JSON.stringify(validationRes.errors)}`
  );
});

test("Supply-chain lockfile reproducibility and repo-wide zero-PDF working tree invariants hold", () => {
  const repoRoot = path.resolve(__dirname, "../..");
  const pkgJsonPath = path.join(repoRoot, "functions", "package.json");
  const lockfilePath = path.join(repoRoot, "functions", "package-lock.json");

  assert.ok(fs.existsSync(lockfilePath), "functions/package-lock.json must be committed for reproducible npm ci builds");
  const pkg = JSON.parse(fs.readFileSync(pkgJsonPath, "utf8"));
  const lock = JSON.parse(fs.readFileSync(lockfilePath, "utf8"));
  assert.ok(lock.lockfileVersion >= 2, "package-lock.json must use lockfileVersion >= 2");
  const rootDeps = (lock.packages && lock.packages[""] && lock.packages[""].dependencies) || {};
  for (const depName of Object.keys(pkg.dependencies || {})) {
    assert.ok(depName in rootDeps, `functions/package-lock.json must lock dependency ${depName}`);
  }

  // Verify zero .pdf files exist anywhere in the repository working tree
  const foundPdfs = [];
  const skipDirs = new Set([".git", ".gradle", "build", "node_modules"]);
  function walk(dir) {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (skipDirs.has(entry.name)) continue;
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) walk(full);
      else if (entry.name.toLowerCase().endsWith(".pdf")) foundPdfs.push(path.relative(repoRoot, full));
    }
  }
  walk(repoRoot);
  assert.deepEqual(foundPdfs, [], `Working tree must contain zero PDF files, found: ${foundPdfs.join(", ")}`);
});


