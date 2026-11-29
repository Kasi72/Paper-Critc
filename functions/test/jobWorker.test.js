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
  buildCanonicalConsentPayload,
  computeCanonicalConsentDigest,
} = require("../src/consentVerifier");
const {
  EVIDENCE_STATES,
  VISION_VERIFICATION_STATES,
  recomputePdfVisionManifestDigest,
  extractMetadataWithConfidence,
  buildAnchor,
  detectSections,
  purgeExpiredManuscriptUploads,
} = require("../src/refereeEngine");
const {
  validateAnchorAgainstManuscript,
} = require("../src/canonicalReviewValidator");
const {
  processAnalysisJob,
  extendJobLease,
  reapStaleRunningJobs,
  classifyWorkerError,
  MAX_CONSENT_AGE_MS,
  MAX_ATTEMPTS,
} = require("../src/jobWorker");
const fnModule = require("../index.js");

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
        delete(path) {
          staged.delete(path);
        },
      };
      const result = await fn(tx);
      docs.clear();
      for (const [k, v] of staged.entries()) docs.set(k, v);
      return result;
    },
  };
}

function createInMemoryObjectStore(initialObjects = {}) {
  const objects = new Map(Object.entries(initialObjects));
  return {
    objects,
    async readUtf8(objectPath) {
      if (!objects.has(objectPath)) {
        const err = new Error(`Not found: ${objectPath}`);
        err.code = "OBJECT_NOT_FOUND";
        throw err;
      }
      return objects.get(objectPath);
    },
    async deleteObject(objectPath) {
      objects.delete(objectPath);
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
Year: 2025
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
We developed a machine learning model to predict inpatient cardiac mortality referencing historical cohorts since 1998.
Methods
We conducted a retrospective cohort study of 300 patients without external validation and performed feature selection on the full dataset before cross-validation; data were normalized before splitting into training and test folds.
[PAGE 2]
Results
Table 1 summarizes model performance and subgroup outcomes. Enrolled 300 patients, excluded 20 patients, analyzed 250 patients. Subgroup mortality showed HR 0.65 (95% CI 0.80 to 1.25, p = 0.002) and binary counts 30/100 vs 30/100 patients (OR 2.85, 95% CI 1.40 to 5.80, p = 0.003). Overall complication rate was 118%.
Discussion
Our model achieved high discrimination.
References
1. TRIPOD Statement.`;

function makeValidPdfVisionManifest() {
  const pageRecords = [
    { pageNumber: 1, width: 800, height: 1100, sha256Hex: sha256Hex("page-1-pixels") },
    { pageNumber: 2, width: 800, height: 1100, sha256Hex: sha256Hex("page-2-pixels") },
  ];
  const digest = recomputePdfVisionManifestDigest(JSON.stringify({ visionEnabled: true, pageRecords }));
  const manifestJson = JSON.stringify({
    visionEnabled: true,
    pageRecords,
    sha256Hex: digest,
  });
  return { manifestJson, digest };
}

function makeUploadConsentAndJob({
  userId = "uid-alice",
  jobId = "job-001",
  uploadId = "upload-001",
  consentId = `consent-${jobId}`,
  storageMode = "INLINE_BOUNDED",
  manuscriptText = CLEAN_RCT_MANUSCRIPT,
  replicationCodeText = "# R script: coxph(Surv(time, status) ~ arm)",
  pdfVisionManifestJson = "",
  declaredPdfVisionDigestSha256 = "",
  uploadOverrides = {},
  consentOverrides = {},
  jobOverrides = {},
  nowMs = 1_750_000_000_000,
}) {
  const manuscriptSha256 = sha256Hex(manuscriptText);
  const replicationCodeSha256 = replicationCodeText ? sha256Hex(replicationCodeText) : "";
  const uploadPath = `users/${userId}/manuscript_uploads/${uploadId}`;
  const consentPath = `users/${userId}/consent_records/${consentId}`;
  const approvedAtMs = nowMs - 60_000;

  const uploadDoc = {
    userId,
    uploadId,
    storageMode,
    ...(storageMode === "PRIVATE_OBJECT_STORE"
      ? {
          artifactStoragePath: `private_artifacts/${userId}/${uploadId}/manuscript.txt`,
          artifactStorageBucket: "paper-critic-private.appspot.com",
          artifactEncryptionMode: "CMEK_OR_GOOGLE_MANAGED_AES256",
          manuscriptByteSize: Buffer.byteLength(manuscriptText, "utf8"),
          ...(replicationCodeText
            ? {
                codeStoragePath: `private_artifacts/${userId}/${uploadId}/replication.code`,
                codeByteSize: Buffer.byteLength(replicationCodeText, "utf8"),
              }
            : {}),
        }
      : {
          manuscriptText,
          replicationCodeText,
        }),
    pdfVisionManifestJson,
    declaredManuscriptSha256: manuscriptSha256,
    declaredReplicationCodeSha256: replicationCodeSha256,
    declaredPdfVisionDigestSha256,
    createdAt: new Date(nowMs - 10_000),
    retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
    ...uploadOverrides,
  };

  const baseConsent = {
    userId,
    consentId,
    uploadId,
    manuscriptUploadPath: uploadPath,
    manuscriptSha256,
    replicationCodeSha256,
    pdfVisionDigestSha256: declaredPdfVisionDigestSha256,
    purpose: "SERVER_REFEREE_ANALYSIS",
    providerRoute: "PaperCriticAutomatedScreeningV3",
    modelId: "automated-screening-engine-v3",
    policyVersion: "privacy-v1",
    termsVersion: "terms-v1",
    approvedAtMs,
    approvedAt: new Date(approvedAtMs),
    createdAt: new Date(nowMs - 8_000),
    ...consentOverrides,
  };
  const canonicalConsentDigestSha256 =
    consentOverrides.canonicalConsentDigestSha256 !== undefined
      ? consentOverrides.canonicalConsentDigestSha256
      : computeCanonicalConsentDigest(baseConsent);
  const consentDoc = {
    ...baseConsent,
    canonicalConsentDigestSha256,
  };

  const job = {
    userId,
    jobId,
    status: "PENDING",
    manuscriptSha256,
    manuscriptUploadPath: uploadPath,
    consentRecordPath: consentPath,
    replicationCodeSha256,
    pdfVisionDigestSha256: declaredPdfVisionDigestSha256,
    consentDigestAtApproval: canonicalConsentDigestSha256,
    reviewMode: "POST_PUBLICATION_APPRAISAL",
    nonce: `nonce_${jobId}_abcdef0123456789`,
    idempotencyKey: `idem_${jobId}_0001`,
    attemptCount: 0,
    createdAt: new Date(nowMs - 5_000),
    consentApprovedAt: new Date(approvedAtMs),
    expiresAt: new Date(nowMs + 60 * 60_000),
    ...jobOverrides,
  };

  return { uploadPath, uploadDoc, consentPath, consentDoc, job };
}

test("Honest automated screening produces distinct verdicts/scores for clean RCT vs flawed study and NEVER emits EXPERT_VERIFIED or VERIFIED without human gate", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey, publicKey } = generateTestKeyPair();
  const spkiBase64 = exportSpkiBase64FromPublicKey(publicKey);

  const clean = makeUploadConsentAndJob({
    jobId: "job-clean-rct",
    uploadId: "up-clean-rct",
    manuscriptText: CLEAN_RCT_MANUSCRIPT,
    nowMs,
  });
  const flawed = makeUploadConsentAndJob({
    jobId: "job-flawed-ml",
    uploadId: "up-flawed-ml",
    manuscriptText: FLAWED_STUDY_MANUSCRIPT,
    replicationCodeText: "",
    nowMs,
  });

  const store = createInMemoryStore({
    [clean.uploadPath]: clean.uploadDoc,
    [clean.consentPath]: clean.consentDoc,
    [`users/uid-alice/analysis_jobs/${clean.job.jobId}`]: clean.job,
    [flawed.uploadPath]: flawed.uploadDoc,
    [flawed.consentPath]: flawed.consentDoc,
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

  assert.notEqual(docClean.title, docFlawed.title);
  assert.notEqual(docClean.findingsChecksum, docFlawed.findingsChecksum);
  assert.ok(docClean.credibilityScore > docFlawed.credibilityScore, "Clean RCT must score strictly higher than flawed study");

  // Honest automated screening labels: NEVER VERIFIED or EXPERT_VERIFIED without human gate
  assert.equal(docClean.refereeDecision, "PROVISIONAL_APPRAISAL");
  assert.equal(docClean.verdict, "PROVISIONAL_APPRAISAL");
  assert.equal(docClean.validationStatus, "ADJUDICATED_WITH_CAVEATS");
  assert.equal(docFlawed.refereeDecision, "MAJOR_UNRESOLVED_CONCERNS");
  assert.equal(docFlawed.validationStatus, "ADJUDICATED_WITH_CAVEATS");

  const allowedAutomatedStates = new Set([
    EVIDENCE_STATES.SOURCE_LOCATED,
    EVIDENCE_STATES.ARITHMETIC_RECONSTRUCTED,
    EVIDENCE_STATES.RULE_SCREENED,
    EVIDENCE_STATES.UNVERIFIED,
  ]);
  const cleanFindings = JSON.parse(docClean.structuredFindingsJson);
  const flawedFindings = JSON.parse(docFlawed.structuredFindingsJson);
  assert.ok(cleanFindings.length >= 2);
  for (const f of [...cleanFindings, ...flawedFindings]) {
    assert.ok(allowedAutomatedStates.has(f.evidenceState), `Unexpected evidenceState: ${f.evidenceState}`);
    assert.notEqual(f.evidenceState, EVIDENCE_STATES.EXPERT_VERIFIED);
    assert.notEqual(f.status, "VERIFIED");
  }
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

test("PDF vision state separates text-only NOT_SUPPLIED (pdfPagesAnalyzed=null) from SUPPLIED_AND_VERIFIED", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  // Case 1: Text-only upload (no PDF vision manifest)
  const textOnly = makeUploadConsentAndJob({
    jobId: "job-text-only",
    uploadId: "up-text-only",
    nowMs,
  });
  const store1 = createInMemoryStore({
    [textOnly.uploadPath]: textOnly.uploadDoc,
    [textOnly.consentPath]: textOnly.consentDoc,
    "users/uid-alice/analysis_jobs/job-text-only": textOnly.job,
  });
  const resTextOnly = await processAnalysisJob({ store: store1, userId: "uid-alice", jobId: "job-text-only", nowMs, signerConfig });
  assert.equal(resTextOnly.status, "COMPLETED");
  const readiness1 = JSON.parse(resTextOnly.reviewDoc.readinessSummaryJson);
  const coverage1 = JSON.parse(resTextOnly.reviewDoc.refereeCoverageJson);
  assert.equal(readiness1.visionVerificationState, VISION_VERIFICATION_STATES.NOT_SUPPLIED);
  assert.equal(readiness1.visionPagesBound, false);
  assert.equal(readiness1.visionDigestVerified, false);
  assert.equal(coverage1.pdfPagesAnalyzed, null);
  assert.equal(coverage1.textPageMarkersDetected, 2);

  // Case 2: Valid PDF vision manifest supplied & verified
  const { manifestJson, digest } = makeValidPdfVisionManifest();
  const withVision = makeUploadConsentAndJob({
    jobId: "job-with-vision",
    uploadId: "up-with-vision",
    pdfVisionManifestJson: manifestJson,
    declaredPdfVisionDigestSha256: digest,
    nowMs,
  });
  const store2 = createInMemoryStore({
    [withVision.uploadPath]: withVision.uploadDoc,
    [withVision.consentPath]: withVision.consentDoc,
    "users/uid-alice/analysis_jobs/job-with-vision": withVision.job,
  });
  const resVision = await processAnalysisJob({ store: store2, userId: "uid-alice", jobId: "job-with-vision", nowMs, signerConfig });
  assert.equal(resVision.status, "COMPLETED");
  const readiness2 = JSON.parse(resVision.reviewDoc.readinessSummaryJson);
  const coverage2 = JSON.parse(resVision.reviewDoc.refereeCoverageJson);
  assert.equal(readiness2.visionVerificationState, VISION_VERIFICATION_STATES.SUPPLIED_AND_VERIFIED);
  assert.equal(readiness2.visionPagesBound, true);
  assert.equal(readiness2.visionDigestVerified, true);
  assert.equal(coverage2.pdfPagesAnalyzed, 2);
});

test("Code artifact binding awards ZERO reproducibility execution credit for unexecuted/arbitrary code text", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  const noCode = makeUploadConsentAndJob({
    jobId: "job-no-code",
    uploadId: "up-no-code",
    replicationCodeText: "",
    nowMs,
  });
  const junkCode = makeUploadConsentAndJob({
    jobId: "job-junk-code",
    uploadId: "up-junk-code",
    replicationCodeText: "THIS IS ARBITRARY NON-EXECUTABLE TEXT NOT REAL R OR PYTHON CODE",
    nowMs,
  });

  const store = createInMemoryStore({
    [noCode.uploadPath]: noCode.uploadDoc,
    [noCode.consentPath]: noCode.consentDoc,
    "users/uid-alice/analysis_jobs/job-no-code": noCode.job,
    [junkCode.uploadPath]: junkCode.uploadDoc,
    [junkCode.consentPath]: junkCode.consentDoc,
    "users/uid-alice/analysis_jobs/job-junk-code": junkCode.job,
  });

  const rNo = await processAnalysisJob({ store, userId: "uid-alice", jobId: "job-no-code", nowMs, signerConfig });
  const rJunk = await processAnalysisJob({ store, userId: "uid-alice", jobId: "job-junk-code", nowMs: nowMs + 100, signerConfig });
  assert.equal(rNo.status, "COMPLETED");
  assert.equal(rJunk.status, "COMPLETED");
  assert.equal(
    rNo.reviewDoc.reproducibilityScore,
    rJunk.reviewDoc.reproducibilityScore,
    "Attaching unexecuted arbitrary text must produce ZERO reproducibility score delta"
  );
  const covJunk = JSON.parse(rJunk.reviewDoc.refereeCoverageJson);
  assert.equal(covJunk.codeAuditState.codeBound, true);
  assert.equal(covJunk.codeAuditState.codeParsed, false);
  assert.equal(covJunk.codeAuditState.codeStaticChecksPassed, false);
  assert.equal(covJunk.codeAuditState.codeExecuted, false);
  assert.equal(covJunk.codeAuditState.codeReproductionResult, "NOT_EXECUTED");
});

test("Hardened anchor validator rejects wrong documentSha256, forged anchorId, wrong pageNumber, wrong section, and invalid bounds", () => {
  const docSha = sha256Hex(CLEAN_RCT_MANUSCRIPT);
  const sections = detectSections(CLEAN_RCT_MANUSCRIPT);
  const target = "Drug A reduced 90-day mortality compared with placebo: HR 0.72 (95% CI 0.56 to 0.92, p = 0.01).";
  const start = CLEAN_RCT_MANUSCRIPT.indexOf(target);
  const end = start + target.length;
  const validAnchor = buildAnchor(CLEAN_RCT_MANUSCRIPT, docSha, sections, start, end);

  assert.equal(validateAnchorAgainstManuscript(validAnchor, CLEAN_RCT_MANUSCRIPT, docSha, sections).valid, true);
  assert.equal(validateAnchorAgainstManuscript({ ...validAnchor, documentSha256: "f".repeat(64) }, CLEAN_RCT_MANUSCRIPT, docSha, sections).valid, false);
  assert.equal(validateAnchorAgainstManuscript({ ...validAnchor, anchorId: "ANC-0000000000000000" }, CLEAN_RCT_MANUSCRIPT, docSha, sections).valid, false);
  assert.equal(validateAnchorAgainstManuscript({ ...validAnchor, pageNumber: 1 }, CLEAN_RCT_MANUSCRIPT, docSha, sections).valid, false);
  assert.equal(validateAnchorAgainstManuscript({ ...validAnchor, section: "METHODS" }, CLEAN_RCT_MANUSCRIPT, docSha, sections).valid, false);
  assert.equal(validateAnchorAgainstManuscript({ ...validAnchor, startOffset: start + 1 }, CLEAN_RCT_MANUSCRIPT, docSha, sections).valid, false);
  assert.equal(validateAnchorAgainstManuscript({ ...validAnchor, exactQuoteSha256: "0".repeat(64) }, CLEAN_RCT_MANUSCRIPT, docSha, sections).valid, false);
});

test("Worker rejects canned callbacks, EXPERT_VERIFIED automated claims, and forged anchors before signing", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  // Case A: Automated callback trying to claim EXPERT_VERIFIED / validationStatus=VERIFIED
  const c1 = makeUploadConsentAndJob({ jobId: "job-expert-spoof", uploadId: "up-expert-spoof", nowMs });
  const docSha = sha256Hex(CLEAN_RCT_MANUSCRIPT);
  const sections = detectSections(CLEAN_RCT_MANUSCRIPT);
  const target = "Drug A reduced 90-day mortality compared with placebo: HR 0.72 (95% CI 0.56 to 0.92, p = 0.01).";
  const start = CLEAN_RCT_MANUSCRIPT.indexOf(target);
  const validAnchor = buildAnchor(CLEAN_RCT_MANUSCRIPT, docSha, sections, start, start + target.length);

  const store1 = createInMemoryStore({
    [c1.uploadPath]: c1.uploadDoc,
    [c1.consentPath]: c1.consentDoc,
    "users/uid-alice/analysis_jobs/job-expert-spoof": c1.job,
  });
  const resSpoof = await processAnalysisJob({
    store: store1,
    userId: "uid-alice",
    jobId: "job-expert-spoof",
    nowMs,
    signerConfig,
    runRefereeAdjudication: async () => ({
      analysisId: "srv-job-expert-spoof",
      refereeDecision: "VERIFIED_NO_MAJOR_CONCERNS",
      verdict: "HIGH_CREDIBILITY",
      validationStatus: "VERIFIED",
      structuredFindingsJson: JSON.stringify([
        {
          id: "SPOOF-1",
          title: "Claimed expert verified",
          allegation: "Spoofed",
          severity: "MINOR",
          status: "VERIFIED",
          evidenceState: EVIDENCE_STATES.EXPERT_VERIFIED,
          supportingEvidence: [validAnchor],
        },
      ]),
      title: "Real Trial Title",
      authors: "Elena Vance",
      abstractSummary: "Unique manuscript summary.",
      blueTeamVerification: "Verification notes.",
      redTeamCritique: "Critique notes.",
      editorNote: "Editorial notes.",
      formattedDossier: "Dossier body",
      scores: { methodologyScore: 8, significanceScore: 8, clarityScore: 8, originalityScore: 7, mathRigorScore: 8, reproducibilityScore: 7 },
      refereeConfidence: 4,
      extractionConfidence: 5,
      abstentionSummaryJson: '{"shouldAbstainFromVerifiedVerdict":false}',
      readinessSummaryJson: '{"readiness":"READY","visionVerificationState":"NOT_SUPPLIED","visionPagesBound":false,"visionDigestVerified":false}',
      refereeCoverageJson: '{"standardizedLabel":"Automated screening","pdfPagesAnalyzed":null}',
    }),
  });
  assert.equal(resSpoof.status, "FAILED");
  assert.equal(resSpoof.errorCode, "CANONICAL_VALIDATION_FAILED");
  assert.equal(store1.docs.get("users/uid-alice/reviews/rev_job-expert-spoof"), undefined);
});

test("Cryptographic consent verification rejects fabricated consent digests, missing consent records, and tampered bindings", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  // 1. Missing consent record
  const missing = makeUploadConsentAndJob({ jobId: "job-no-consent-doc", uploadId: "up-nc", nowMs });
  const storeMissing = createInMemoryStore({
    [missing.uploadPath]: missing.uploadDoc,
    "users/uid-alice/analysis_jobs/job-no-consent-doc": missing.job,
  });
  const rMissing = await processAnalysisJob({ store: storeMissing, userId: "uid-alice", jobId: "job-no-consent-doc", nowMs, signerConfig });
  assert.equal(rMissing.status, "FAILED");
  assert.equal(rMissing.errorCode, "CONSENT_VERIFICATION_FAILED");

  // 2. Fabricated sha256("anything") consent digest
  const forged = makeUploadConsentAndJob({
    jobId: "job-forged-consent",
    uploadId: "up-fc",
    consentOverrides: { canonicalConsentDigestSha256: sha256Hex("anything") },
    nowMs,
  });
  const storeForged = createInMemoryStore({
    [forged.uploadPath]: forged.uploadDoc,
    [forged.consentPath]: forged.consentDoc,
    "users/uid-alice/analysis_jobs/job-forged-consent": forged.job,
  });
  const rForged = await processAnalysisJob({ store: storeForged, userId: "uid-alice", jobId: "job-forged-consent", nowMs, signerConfig });
  assert.equal(rForged.status, "FAILED");
  assert.equal(rForged.errorCode, "CONSENT_VERIFICATION_FAILED");

  // 3. Cross-platform Kotlin/Node canonical consent payload exact parity check
  const canonicalPayload = buildCanonicalConsentPayload({
    userId: "uid-parity-1",
    uploadId: "up-parity-1",
    manuscriptUploadPath: "users/uid-parity-1/manuscript_uploads/up-parity-1",
    manuscriptSha256: "A".repeat(64),
    replicationCodeSha256: "",
    pdfVisionDigestSha256: "",
    purpose: "SERVER_REFEREE_ANALYSIS",
    providerRoute: "PaperCriticAutomatedScreeningV3",
    modelId: "automated-screening-engine-v3",
    policyVersion: "privacy-v1",
    termsVersion: "terms-v1",
    approvedAtMs: 1750000000000,
  });
  const expectedParityPayload = [
    "paper_critic_consent_v1",
    "userId=uid-parity-1",
    "uploadId=up-parity-1",
    "manuscriptUploadPath=users/uid-parity-1/manuscript_uploads/up-parity-1",
    `manuscriptSha256=${"a".repeat(64)}`,
    "replicationCodeSha256=",
    "pdfVisionDigestSha256=",
    "purpose=SERVER_REFEREE_ANALYSIS",
    "providerRoute=PaperCriticAutomatedScreeningV3",
    "modelId=automated-screening-engine-v3",
    "policyVersion=privacy-v1",
    "termsVersion=terms-v1",
    "approvedAtMs=1750000000000",
  ].join("\n");
  assert.equal(canonicalPayload, expectedParityPayload);
});

test("Private object storage reads manuscript from objectStore, enforces 64KB inline cap, and retention purge writes deletion_audit_logs", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  // 1. PRIVATE_OBJECT_STORE flow
  const objBundle = makeUploadConsentAndJob({
    jobId: "job-obj-store",
    uploadId: "up-obj-1",
    storageMode: "PRIVATE_OBJECT_STORE",
    manuscriptText: CLEAN_RCT_MANUSCRIPT,
    replicationCodeText: "# R script",
    nowMs,
  });
  const objectStore = createInMemoryObjectStore({
    [objBundle.uploadDoc.artifactStoragePath]: CLEAN_RCT_MANUSCRIPT,
    [objBundle.uploadDoc.codeStoragePath]: "# R script",
  });
  const store = createInMemoryStore({
    [objBundle.uploadPath]: objBundle.uploadDoc,
    [objBundle.consentPath]: objBundle.consentDoc,
    "users/uid-alice/analysis_jobs/job-obj-store": objBundle.job,
  });

  const resObj = await processAnalysisJob({
    store,
    objectStore,
    userId: "uid-alice",
    jobId: "job-obj-store",
    nowMs,
    signerConfig,
  });
  assert.equal(resObj.status, "COMPLETED");
  assert.equal(resObj.reviewDoc.title, "Multicenter Double-Blind Randomized Trial of Drug A in Hospitalized Adults");

  // 2. Oversized inline manuscript (>64KB) fails with PAYLOAD_TOO_LARGE
  const hugeText = `${CLEAN_RCT_MANUSCRIPT}\n${"X".repeat(70_000)}`;
  const hugeBundle = makeUploadConsentAndJob({
    jobId: "job-huge-inline",
    uploadId: "up-huge",
    storageMode: "INLINE_BOUNDED",
    manuscriptText: hugeText,
    nowMs,
  });
  const hugeStore = createInMemoryStore({
    [hugeBundle.uploadPath]: hugeBundle.uploadDoc,
    [hugeBundle.consentPath]: hugeBundle.consentDoc,
    "users/uid-alice/analysis_jobs/job-huge-inline": hugeBundle.job,
  });
  const resHuge = await processAnalysisJob({ store: hugeStore, userId: "uid-alice", jobId: "job-huge-inline", nowMs, signerConfig });
  assert.equal(resHuge.status, "FAILED");
  assert.equal(resHuge.errorCode, "PAYLOAD_TOO_LARGE");

  // 3. Retention purge worker deletes expired upload + backing object and writes deletion_audit_logs
  const purgeNow = nowMs + 8 * 24 * 60 * 60 * 1000;
  const purgeSummary = await purgeExpiredManuscriptUploads({
    store,
    objectStore,
    candidateUploadPaths: [objBundle.uploadPath],
    purgerId: "test-purger",
    nowMs: purgeNow,
  });
  assert.equal(purgeSummary.purged, 1);
  assert.equal(store.docs.get(objBundle.uploadPath), undefined, "Expired upload doc must be deleted");
  assert.equal(objectStore.objects.has(objBundle.uploadDoc.artifactStoragePath), false, "Backing object must be deleted");
  const auditDoc = store.docs.get(`users/uid-alice/deletion_audit_logs/del_${objBundle.uploadDoc.uploadId}_${purgeNow}`);
  assert.ok(auditDoc, "Deletion audit log entry must be recorded");
  assert.equal(auditDoc.reason, "RETENTION_WINDOW_EXPIRED");
  assert.equal(auditDoc.manuscriptSha256, objBundle.uploadDoc.declaredManuscriptSha256);
});

test("Retry classification, exponential backoff requeuing, lease heartbeat, leaseGeneration guard, and duplicate trigger idempotency", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  assert.equal(classifyWorkerError({ code: "TRANSIENT_STORAGE_ERROR" }).retryable, true);
  assert.equal(classifyWorkerError({ code: "CONTENT_DIGEST_MISMATCH" }).retryable, false);

  // 1. Transient error -> REQUEUED with exponential backoff -> deferred before nextRetryAt -> succeeds after nextRetryAt
  const bRetry = makeUploadConsentAndJob({ jobId: "job-transient", uploadId: "up-tr", nowMs });
  const store = createInMemoryStore({
    [bRetry.uploadPath]: bRetry.uploadDoc,
    [bRetry.consentPath]: bRetry.consentDoc,
    "users/uid-alice/analysis_jobs/job-transient": bRetry.job,
  });
  const transientResult = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-transient",
    workerId: "w-1",
    nowMs,
    retryBaseDelayMs: 5_000,
    signerConfig,
    runRefereeAdjudication: async () => {
      const e = new Error("Firestore unavailable");
      e.code = "UNAVAILABLE";
      throw e;
    },
  });
  assert.equal(transientResult.status, "REQUEUED");
  assert.equal(transientResult.retryable, true);
  assert.equal(transientResult.nextRetryAtMs, nowMs + 5_000);

  // Early retry before nextRetryAt is deferred
  const earlyAttempt = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-transient",
    workerId: "w-2",
    nowMs: nowMs + 1_000,
    signerConfig,
  });
  assert.equal(earlyAttempt.status, "DEFERRED_BACKOFF");
  assert.equal(earlyAttempt.retryable, true);
  assert.equal(earlyAttempt.nextRetryAtMs, nowMs + 5_000);

  // Retry after nextRetryAt succeeds and increments leaseGeneration
  const recovered = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-transient",
    workerId: "w-2",
    nowMs: nowMs + 6_000,
    signerConfig,
  });
  assert.equal(recovered.status, "COMPLETED");
  assert.equal(recovered.leaseGeneration, 2);

  // Duplicate trigger on COMPLETED job returns idempotent ALREADY_COMPLETED
  const duplicate = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-transient",
    workerId: "w-dup",
    nowMs: nowMs + 7_000,
    signerConfig,
  });
  assert.equal(duplicate.status, "ALREADY_COMPLETED");
  assert.equal(duplicate.idempotent, true);

  // 2. Lease heartbeat extends active lease and throws LEASE_LOST if lease was stolen
  const bLease = makeUploadConsentAndJob({
    jobId: "job-hb",
    uploadId: "up-hb",
    nowMs,
    jobOverrides: {
      status: "RUNNING",
      attemptCount: 1,
      leaseOwner: "worker-hb-1",
      leaseGeneration: 3,
      leaseExpiresAt: new Date(nowMs + 60_000),
    },
  });
  const hbStore = createInMemoryStore({ "users/uid-alice/analysis_jobs/job-hb": bLease.job });
  const hbRes = await extendJobLease({
    store: hbStore,
    userId: "uid-alice",
    jobId: "job-hb",
    workerId: "worker-hb-1",
    leaseGeneration: 3,
    leaseDurationMs: 120_000,
    nowMs: nowMs + 10_000,
  });
  assert.equal(hbRes.extended, true);
  assert.equal(hbRes.leaseExpiresAt.getTime(), nowMs + 130_000);
  await assert.rejects(
    () =>
      extendJobLease({
        store: hbStore,
        userId: "uid-alice",
        jobId: "job-hb",
        workerId: "worker-hb-1",
        leaseGeneration: 2, // Stale generation!
        nowMs: nowMs + 12_000,
      }),
    (err) => err.code === "LEASE_LOST"
  );

  // 3. Stale lease reclamation + scheduled reaper + max attempts
  const bStaleReap = makeUploadConsentAndJob({
    jobId: "job-reap-retry",
    uploadId: "up-r1",
    nowMs,
    jobOverrides: {
      status: "RUNNING",
      attemptCount: 1,
      leaseGeneration: 1,
      leaseOwner: "dead-w1",
      leaseExpiresAt: new Date(nowMs - 10_000),
    },
  });
  const bExhausted = makeUploadConsentAndJob({
    jobId: "job-reap-exhaust",
    uploadId: "up-r2",
    nowMs,
    jobOverrides: {
      status: "RUNNING",
      attemptCount: MAX_ATTEMPTS,
      leaseGeneration: MAX_ATTEMPTS,
      leaseOwner: "dead-w2",
      leaseExpiresAt: new Date(nowMs - 10_000),
    },
  });
  const reapStore = createInMemoryStore({
    "users/uid-alice/analysis_jobs/job-reap-retry": bStaleReap.job,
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
  assert.equal(reapStore.docs.get("users/uid-alice/analysis_jobs/job-reap-exhaust").errorCode, "MAX_ATTEMPTS_EXCEEDED");
});

test("Metadata extraction tracks confidence and does NOT promote incidental prose 4-digit years to publicationYear", () => {
  const metaFlawed = extractMetadataWithConfidence(FLAWED_STUDY_MANUSCRIPT, {});
  assert.equal(metaFlawed.metadataExtraction.publicationYear.value, "", "Incidental 1998 in abstract prose must NOT become exact publicationYear");
  assert.equal(metaFlawed.metadataExtraction.publicationYear.confidence, 0.0);
  assert.ok(metaFlawed.metadataExtraction.publicationYear.alternatives.includes("1998"));

  const metaClean = extractMetadataWithConfidence(CLEAN_RCT_MANUSCRIPT, {});
  assert.equal(metaClean.metadataExtraction.publicationYear.value, "2025");
  assert.ok(metaClean.metadataExtraction.publicationYear.confidence >= 0.85);
  assert.equal(metaClean.metadataExtraction.title.sourceField, "LABELED_HEADER");

  const metaStructured = extractMetadataWithConfidence(FLAWED_STUDY_MANUSCRIPT, {
    title: "Explicit Metadata Title",
    authors: "Structured Author",
    publicationYear: "2026",
  });
  assert.equal(metaStructured.metadataExtraction.publicationYear.value, "2026");
  assert.ok(metaStructured.metadataExtraction.publicationYear.confidence >= 0.95);
  assert.equal(metaStructured.metadataExtraction.publicationYear.sourceField, "UPLOAD_STRUCTURED_METADATA");
});

test("Multi-key rotation, signed public key manifest verification, and key revocation lifecycle", async () => {
  const nowMs = 1_750_000_000_000;
  const kpV1 = generateTestKeyPair();
  const kpV2 = generateTestKeyPair();
  const spkiV1 = exportSpkiBase64FromPublicKey(kpV1.publicKey);
  const spkiV2 = exportSpkiBase64FromPublicKey(kpV2.publicKey);

  // 1. Issue attestation using v1
  const b1 = makeUploadConsentAndJob({ jobId: "job-rot-1", uploadId: "up-rot-1", nowMs });
  const store = createInMemoryStore({
    [b1.uploadPath]: b1.uploadDoc,
    [b1.consentPath]: b1.consentDoc,
    "users/uid-alice/analysis_jobs/job-rot-1": b1.job,
  });
  const r1 = await processAnalysisJob({
    store,
    userId: "uid-alice",
    jobId: "job-rot-1",
    nowMs,
    signerConfig: { privateKeyPem: kpV1.privateKey, keyId: "key-v1", issuer: "paper-critic-backend" },
  });
  assert.equal(r1.status, "COMPLETED");

  // 2. Rotate active signing key to v2 while retaining v1 as RETIRED_VERIFY_ONLY
  const rotatedManifest = fnModule._internals.buildPublicKeyManifest(
    {
      ATTESTATION_PRIVATE_KEY_PEM: kpV2.privateKey,
      ATTESTATION_KEY_ID: "key-v2",
      ATTESTATION_ISSUER: "paper-critic-backend",
      ATTESTATION_KEYRING_JSON: JSON.stringify([
        { keyId: "key-v1", spkiPublicKeyBase64: spkiV1, status: "RETIRED", notBeforeMs: nowMs - 10_000, notAfterMs: nowMs + 86_400_000 },
      ]),
    },
    nowMs
  );
  assert.equal(rotatedManifest.keys.length, 2);
  assert.equal(rotatedManifest.activeKeyId, "key-v2");
  assert.ok(rotatedManifest.etag.length >= 16);
  assert.equal(
    fnModule._internals.verifyPublicKeyManifestSignature(rotatedManifest, spkiV2),
    true,
    "Signed public key manifest must verify against active SPKI key"
  );
  assert.equal(
    fnModule._internals.verifyAttestationAgainstManifest(r1.attestation, { ownerUid: "uid-alice" }, rotatedManifest, nowMs + 1000),
    true,
    "v1 attestation must still verify during rotation grace period"
  );

  // 3. Revoke v1 -> manifest signature remains valid, v1 attestation is immediately rejected
  const revokedManifest = fnModule._internals.buildPublicKeyManifest(
    {
      ATTESTATION_PRIVATE_KEY_PEM: kpV2.privateKey,
      ATTESTATION_KEY_ID: "key-v2",
      ATTESTATION_ISSUER: "paper-critic-backend",
      ATTESTATION_REVOKED_KEY_IDS: "key-v1",
      ATTESTATION_KEYRING_JSON: JSON.stringify([
        { keyId: "key-v1", spkiPublicKeyBase64: spkiV1, status: "RETIRED", notBeforeMs: nowMs - 10_000, notAfterMs: nowMs + 86_400_000 },
      ]),
    },
    nowMs + 2000
  );
  assert.equal(fnModule._internals.verifyPublicKeyManifestSignature(revokedManifest, spkiV2), true);
  assert.equal(
    fnModule._internals.verifyAttestationAgainstManifest(r1.attestation, { ownerUid: "uid-alice" }, revokedManifest, nowMs + 3000),
    false,
    "Revoked key v1 must be immediately rejected"
  );
});

test("Replay protection, expiry, stale consent, and secret-free error sanitization", async () => {
  const nowMs = 1_750_000_000_000;
  const { privateKey } = generateTestKeyPair();
  const signerConfig = { privateKeyPem: privateKey, keyId: "k1", issuer: "paper-critic-backend" };

  const reusedNonce = "replayed_nonce_1234567890abcdef";
  const b1 = makeUploadConsentAndJob({ jobId: "job-a", uploadId: "up-a", nowMs, jobOverrides: { nonce: reusedNonce } });
  const b2 = makeUploadConsentAndJob({ jobId: "job-b", uploadId: "up-a", nowMs, jobOverrides: { nonce: reusedNonce } });
  const bExp = makeUploadConsentAndJob({ jobId: "job-exp", uploadId: "up-a", nowMs, jobOverrides: { expiresAt: new Date(nowMs - 1000) } });
  const bStale = makeUploadConsentAndJob({
    jobId: "job-stale",
    uploadId: "up-a",
    nowMs,
    jobOverrides: { consentApprovedAt: new Date(nowMs - MAX_CONSENT_AGE_MS - 5000) },
  });
  const bErr = makeUploadConsentAndJob({ jobId: "job-err", uploadId: "up-a", nowMs });

  const store = createInMemoryStore({
    [b1.uploadPath]: b1.uploadDoc,
    [b1.consentPath]: b1.consentDoc,
    [b2.consentPath]: b2.consentDoc,
    [bExp.consentPath]: bExp.consentDoc,
    [bStale.consentPath]: bStale.consentDoc,
    [bErr.consentPath]: bErr.consentDoc,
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
    refereeDecision: "PROVISIONAL_APPRAISAL",
    verdict: "PROVISIONAL_APPRAISAL",
    validationStatus: "ADJUDICATED_WITH_CAVEATS",
    schemaVersion: 5,
    attestedAtMs: 1750000000000,
    expiresAtMs: 1752592000000,
  });
  assert.ok(payload.startsWith("paper_critic_attestation_v2\nalg=SHA256withECDSA\n"));
  assert.ok(payload.includes(`manuscriptSha256=${"a".repeat(64)}\n`));
  assert.equal(payload.split("\n").length, 19);
});
