const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_researcher_1";
const BOB_UID = "bob_reviewer_2";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function buildLegacyReviewPayload(userId, nowTimestamp) {
  return {
    userId,
    title: "Yell at It: Prompt Engineering for Automated Peer Review",
    authors: "Garg et al.",
    publicationYear: "2026",
    venueOrCitation: "Working Paper, isitcredible.com (2026)",
    isEmpirical: true,
    credibilityScore: 84,
    verdict: "MINOR_REVISION",
    abstractSummary: "Evaluates a 30+ stage adversarial LLM peer-review pipeline with verification cascades.",
    researchQuestion: "Does adversarial red-team prompting paired with a blue-team verification cascade outperform single-pass LLM peer review?",
    keyMethodology: "Pairwise blinded evaluations across 20 benchmark economics and ML manuscripts.",
    coreContributions: "1. Multi-stage Breaker/Butcher/Shredder red team. 2. Verification cascade reducing false positives.",
    redTeamCritique: "Sample size of 20 benchmark pairings may underpower subgroup heterogeneity analysis.",
    blueTeamVerification: "Verified numerical consistency across Table 1 (15 wins, 4 ties, 1 loss).",
    mathAuditReport: "All inline notation and win-rate confidence intervals verified.",
    codeAuditReport: "Pipeline stages are deterministic at temperature 0.0 for metadata extraction.",
    editorNote: "Strong methodological contribution to automated scholarly auditing; minor clarifications requested.",
    copyeditSuggestions: "Tighten Section 3.2 transition between Stage 02c Blue Team and Stage 03a Checker.",
    reviewerQuestions: "Q1: How sensitive is the cascade to temperature > 0.2 in Stage 01a?",
    formattedDossier: "IS IT CREDIBLE? - Automated Peer Review Dossier",
    bookmarked: false,
    personalNotes: "Excellent reference architecture for AI-assisted peer review.",
    createdAt: nowTimestamp,
    updatedAt: nowTimestamp,
  };
}

function buildSampleAttestationJson() {
  return JSON.stringify({
    issuer: "papercritic-referee-signer",
    keyId: "k-2026-11",
    analysisId: "ana-1",
    manuscriptSha256: "a".repeat(64),
    auditCommitment: "b".repeat(64),
    validationStatus: "VERIFIED",
    attestedAtMs: 1700000000000,
    signatureHex: "f".repeat(64),
  });
}

function buildFullV5ReviewPayload(userId, nowTimestamp, overrides = {}) {
  return {
    ...buildLegacyReviewPayload(userId, nowTimestamp),
    title: "Need Estimates of Psychiatric Beds: A Systematic Review and Meta-Analysis",
    authors: "Mundt et al.",
    publicationYear: "2022",
    venueOrCitation: "World Psychiatry",
    credibilityScore: 0,
    verdict: "REQUIRES_CORRECTION",
    methodologyScore: 0,
    significanceScore: 0,
    clarityScore: 0,
    originalityScore: 0,
    mathRigorScore: 0,
    reproducibilityScore: 0,
    scoreStatus: "SCREENING_SIGNAL",
    scoreValue: null,
    compositeScore: null,
    methodologyJustification: "Random-effects meta-analyses and meta-regression were executed across 65 studies; quality checklist was unvalidated.",
    significanceJustification: "High policy relevance across HIC and LMIC health systems.",
    clarityJustification: "Clear PRISMA flow and stratified synthesis tables.",
    originalityJustification: "Comprehensive global benchmark of normative psychiatric bed estimates.",
    mathRigorJustification: "Narrative Page 8 long-stay CI (9, 95% CI 1.26 to 2.35) conflicts with Figure 2 Page 9 (95% CI 3-15).",
    reproducibilityJustification: "Protocol registration and raw extraction sheet links should be archived.",
    refereeConfidence: 4,
    extractionConfidence: 5,
    reviewMode: "POST_PUBLICATION_APPRAISAL",
    coverageDisclosure: "12/12 page(s) extracted • Engine: PDFBox-Android (Full ToUnicode) • Visual Pages Pass 1: P1,P5,P8,P9 • Pass 2: P8,P9",
    validationStatus: "PROVISIONAL",
    schemaVersion: 5,
    findingsChunkCount: 0,
    findingsChecksum: "",
    narrativeChunkCount: 0,
    narrativeChecksum: "",
    serverAttestationJson: "",
    refereeDecision: "MATERIAL_CONCERNS",
    analysisManifestJson: "{\"analysisId\":\"ana-1\",\"consentVerified\":true}",
    abstentionSummaryJson: "{\"shouldAbstainFromVerifiedVerdict\":false}",
    readinessSummaryJson: "{\"readiness\":\"READY\"}",
    auditLogJson: "[{\"sequence\":0,\"entryHash\":\"abc\"}]",
    auditCommitment: "a".repeat(64),
    refereeCoverageJson: "{\"standardizedLabel\":\"Complete\"}",
    structuredFindingsJson: JSON.stringify([
      {
        id: "Q-01",
        title: "Deterministic Discrepancy Requiring Source Reconciliation: 9, 95% CI 1.26 to 2.35",
        allegation: "Narrative text reports point estimate 9 outside [1.26, 2.35]; Figure 2 on Page 9 shows 9 (95% CI 3-15).",
        severity: "CRITICAL",
        status: "VERIFIED",
      },
    ]),
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read, list, or write reviews", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("reviews").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("reviews")
      .doc("r_unauth")
      .set(buildFullV5ReviewPayload(ALICE_UID, new Date(Date.now() - 1000)))
  );
});

test("Round-trip preservation & strict v5 immutability: create preserves fields; post-create only bookmark/personalNotes may update", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const reviewsCol = aliceDb.collection("users").doc(ALICE_UID).collection("reviews");

  await assertSucceeds(reviewsCol.where("userId", "==", ALICE_UID).get());

  const now = new Date(Date.now() - 1000);
  const written = buildFullV5ReviewPayload(ALICE_UID, now);
  const reviewRef = reviewsCol.doc("review_v5_roundtrip");

  await assertSucceeds(reviewRef.set(written));
  const snap = await assertSucceeds(reviewRef.get());
  assert.equal(snap.exists, true);
  const loaded = snap.data();

  const fieldsToVerify = [
    "credibilityScore",
    "verdict",
    "methodologyScore",
    "significanceScore",
    "clarityScore",
    "originalityScore",
    "mathRigorScore",
    "reproducibilityScore",
    "refereeConfidence",
    "extractionConfidence",
    "reviewMode",
    "coverageDisclosure",
    "validationStatus",
    "structuredFindingsJson",
    "serverAttestationJson",
    "refereeDecision",
    "auditCommitment",
  ];
  for (const field of fieldsToVerify) {
    assert.equal(loaded[field], written[field], `Round-trip mismatch on field '${field}'`);
  }

  // Post-creation: annotation updates succeed independently
  await assertSucceeds(
    reviewRef.update({
      bookmarked: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(
    reviewRef.update({
      personalNotes: "Verified after erratum.",
      updatedAt: new Date(Date.now() - 250),
    })
  );

  // Post-creation: ANY mutation to verdict, rubric, findings, attestation, or provenance MUST fail
  await assertFails(
    reviewRef.update({
      verdict: "HIGH_CREDIBILITY",
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    reviewRef.update({
      reviewMode: "CLINICAL_EVIDENCE_APPRAISAL",
      verdict: "MODERATE_CERTAINTY",
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    reviewRef.update({
      serverAttestationJson: buildSampleAttestationJson(),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  await assertSucceeds(reviewRef.delete());
});

test("Pre-v5 legacy docs: cannot be created directly, remain immutable on analysis, and allow annotation-only updates", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const reviewRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("reviews")
    .doc("legacy_doc_001");

  // Direct client creation of pre-v5 doc without v5 provenance MUST fail
  await assertFails(reviewRef.set(buildLegacyReviewPayload(ALICE_UID, created)));

  // Seed legacy doc via admin context (representing pre-existing Firestore record)
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context
      .firestore()
      .collection("users")
      .doc(ALICE_UID)
      .collection("reviews")
      .doc("legacy_doc_001")
      .set(buildLegacyReviewPayload(ALICE_UID, created));
  });

  // Owner can still update bookmark & personalNotes on pre-v5 docs
  await assertSucceeds(
    reviewRef.update({
      bookmarked: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(
    reviewRef.update({
      personalNotes: "Legacy note retained safely.",
      updatedAt: new Date(Date.now() - 250),
    })
  );

  // Owner CANNOT overwrite legacy doc's verdict/rubric in-place
  await assertFails(
    reviewRef.set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        updatedAt: new Date(Date.now() - 100),
      })
    )
  );
});

test("Cross-user isolation: Bob cannot read, list, update, or delete Alice's v5 review", async () => {
  const now = new Date(Date.now() - 1000);
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context
      .firestore()
      .collection("users")
      .doc(ALICE_UID)
      .collection("reviews")
      .doc("alice_rev_1")
      .set(buildFullV5ReviewPayload(ALICE_UID, now));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const aliceDocFromBob = bobDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("reviews")
    .doc("alice_rev_1");

  await assertFails(aliceDocFromBob.get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("reviews").get()
  );
  await assertFails(aliceDocFromBob.update({ bookmarked: true }));
  await assertFails(aliceDocFromBob.delete());
});

test("Strict schema & attestation trust boundary: rejects unattested VERIFIED/ADJUDICATED_WITH_CAVEATS, zero rubric scores, cross-mode verdicts, composite mismatch, partial rubrics, ghost keys, and createdAt tampering", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const reviewsCol = aliceDb.collection("users").doc(ALICE_UID).collection("reviews");

  // 0. Strict client-vs-server trust boundary: clients can NEVER create VERIFIED,
  // ADJUDICATED_WITH_CAVEATS, or ANY non-empty serverAttestationJson — even with valid-looking JSON.
  await assertFails(
    reviewsCol.doc("bad_client_verified_empty_att").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        validationStatus: "VERIFIED",
        serverAttestationJson: "",
      })
    )
  );
  await assertFails(
    reviewsCol.doc("bad_client_verified_forged_att").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        validationStatus: "VERIFIED",
        serverAttestationJson: buildSampleAttestationJson(),
      })
    )
  );
  await assertFails(
    reviewsCol.doc("bad_client_caveats_forged_att").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        validationStatus: "ADJUDICATED_WITH_CAVEATS",
        serverAttestationJson: buildSampleAttestationJson(),
      })
    )
  );
  await assertFails(
    reviewsCol.doc("bad_client_provisional_with_att").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        validationStatus: "PROVISIONAL",
        serverAttestationJson: buildSampleAttestationJson(),
      })
    )
  );
  // PROVISIONAL without serverAttestationJson succeeds cleanly for client creates
  await assertSucceeds(
    reviewsCol.doc("ok_unattested_provisional").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        validationStatus: "PROVISIONAL",
        serverAttestationJson: "",
      })
    )
  );
  // Backend Admin SDK (rules bypassed) can persist VERIFIED attested review; owner can read & annotate only
  const adminAttestedId = "server_attested_verified_01";
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context
      .firestore()
      .collection("users")
      .doc(ALICE_UID)
      .collection("reviews")
      .doc(adminAttestedId)
      .set(
        buildFullV5ReviewPayload(ALICE_UID, created, {
          reviewMode: "POST_PUBLICATION_APPRAISAL",
          refereeDecision: "VERIFIED_NO_MAJOR_CONCERNS",
          verdict: "HIGH_CREDIBILITY",
          credibilityScore: 85,
          methodologyScore: 9,
          significanceScore: 9,
          clarityScore: 8,
          originalityScore: 8,
          mathRigorScore: 9,
          reproducibilityScore: 8,
          scoreStatus: "EXPERT_CALIBRATED",
          scoreValue: 85,
          compositeScore: 85,
          validationStatus: "VERIFIED",
          serverAttestationJson: buildSampleAttestationJson(),
        })
      );
  });
  const attestedRef = reviewsCol.doc(adminAttestedId);
  const attestedSnap = await assertSucceeds(attestedRef.get());
  assert.equal(attestedSnap.data().validationStatus, "VERIFIED");
  await assertSucceeds(attestedRef.update({ bookmarked: true, updatedAt: new Date(Date.now() - 200) }));
  await assertFails(attestedRef.update({ serverAttestationJson: "", updatedAt: new Date(Date.now() - 100) }));
  await assertFails(attestedRef.update({ validationStatus: "PROVISIONAL", updatedAt: new Date(Date.now() - 100) }));

  // 1. Reject non-zero client scores when scoreStatus is SCREENING_SIGNAL, reject client writes of AI_PROVISIONAL / AI_PROVISIONAL_SERVER_RECEIPT / EXPERT_CALIBRATED, and allow valid CLIENT_DRAFT with cryptographic scoreProvenanceJson
  const validClientDraftProvenance = JSON.stringify({
    schema: "paper_critic_score_provenance_v1",
    canonicalContractVersion: "paper-critic-result-contract-v1",
    scoreTier: "CLIENT_DRAFT",
    providerRoute: "FirebaseAI",
    modelId: "gemini-2.5-pro",
    promptVersion: "v8-client-preview",
    sourceResponseSha256: "a".repeat(64),
    engineManifestSha256: "b".repeat(64),
    sourceCommit: "android-client-preview",
    serverVerified: false,
  });
  await assertFails(
    reviewsCol.doc("bad_client_nonzero_rubric").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        methodologyScore: 6,
        significanceScore: 8,
        clarityScore: 7,
        originalityScore: 7,
        mathRigorScore: 5,
        reproducibilityScore: 4,
        credibilityScore: 64,
      })
    )
  );
  // Reject client writes claiming server-authoritative AI_PROVISIONAL, AI_PROVISIONAL_SERVER_RECEIPT, or EXPERT_CALIBRATED
  for (const forbiddenStatus of ["AI_PROVISIONAL", "AI_PROVISIONAL_SERVER_RECEIPT", "EXPERT_CALIBRATED"]) {
    await assertFails(
      reviewsCol.doc(`bad_client_${forbiddenStatus.toLowerCase()}`).set(
        buildFullV5ReviewPayload(ALICE_UID, created, {
          scoreStatus: forbiddenStatus,
          methodologyScore: 6,
          significanceScore: 8,
          clarityScore: 7,
          originalityScore: 7,
          mathRigorScore: 5,
          reproducibilityScore: 4,
          credibilityScore: 64,
          scoreValue: null,
          compositeScore: null,
          scoreProvenanceJson: validClientDraftProvenance,
        })
      )
    );
  }
  // Allow valid CLIENT_DRAFT with cryptographic provenance and null calibrated fields
  await assertSucceeds(
    reviewsCol.doc("ok_client_draft").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "CLIENT_DRAFT",
        methodologyScore: 6,
        significanceScore: 8,
        clarityScore: 7,
        originalityScore: 7,
        mathRigorScore: 5,
        reproducibilityScore: 4,
        credibilityScore: 64,
        scoreValue: null,
        compositeScore: null,
        scoreProvenanceJson: validClientDraftProvenance,
      })
    )
  );
  // Reject CLIENT_DRAFT without scoreProvenanceJson or with serverVerified:true
  await assertFails(
    reviewsCol.doc("bad_client_draft_no_provenance").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "CLIENT_DRAFT",
        methodologyScore: 6,
        significanceScore: 8,
        clarityScore: 7,
        originalityScore: 7,
        mathRigorScore: 5,
        reproducibilityScore: 4,
        credibilityScore: 64,
        scoreValue: null,
        compositeScore: null,
      })
    )
  );
  await assertFails(
    reviewsCol.doc("bad_client_draft_spoofed_server_verified").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "CLIENT_DRAFT",
        methodologyScore: 6,
        significanceScore: 8,
        clarityScore: 7,
        originalityScore: 7,
        mathRigorScore: 5,
        reproducibilityScore: 4,
        credibilityScore: 64,
        scoreValue: null,
        compositeScore: null,
        scoreProvenanceJson: validClientDraftProvenance.replace('"serverVerified":false', '"serverVerified":true'),
      })
    )
  );
  // Reject CLIENT_DRAFT if client populates calibrated scoreValue or compositeScore
  await assertFails(
    reviewsCol.doc("bad_client_draft_calibrated_fields").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "CLIENT_DRAFT",
        methodologyScore: 6,
        significanceScore: 8,
        clarityScore: 7,
        originalityScore: 7,
        mathRigorScore: 5,
        reproducibilityScore: 4,
        credibilityScore: 64,
        scoreValue: 64,
        compositeScore: 64,
        scoreProvenanceJson: validClientDraftProvenance,
      })
    )
  );
  // Reject CLIENT_DRAFT when credibilityScore does not match weighted 6-axis composite
  await assertFails(
    reviewsCol.doc("bad_client_draft_wrong_composite").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "CLIENT_DRAFT",
        methodologyScore: 6,
        significanceScore: 8,
        clarityScore: 7,
        originalityScore: 7,
        mathRigorScore: 5,
        reproducibilityScore: 4,
        credibilityScore: 92,
        scoreValue: null,
        compositeScore: null,
        scoreProvenanceJson: validClientDraftProvenance,
      })
    )
  );
  // Owner can idempotently delete a non-existent/stale review ID without PERMISSION_DENIED
  await assertSucceeds(reviewsCol.doc("non_existent_stale_review_id").delete());
  await assertFails(
    reviewsCol.doc("bad_not_assessed_wrong_verdict").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "NOT_ASSESSED",
        verdict: "REQUIRES_CORRECTION",
      })
    )
  );

  // 2. Reject cross-mode verdicts
  await assertFails(
    reviewsCol.doc("bad_clinical_accept").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        reviewMode: "CLINICAL_EVIDENCE_APPRAISAL",
        verdict: "ACCEPT",
      })
    )
  );
  await assertFails(
    reviewsCol.doc("bad_referee_certainty").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        reviewMode: "JOURNAL_REFEREE",
        verdict: "HIGH_CERTAINTY",
      })
    )
  );
  await assertFails(
    reviewsCol.doc("bad_postpub_accept").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        reviewMode: "POST_PUBLICATION_APPRAISAL",
        verdict: "ACCEPT",
      })
    )
  );

  // 3. Reject non-zero credibilityScore on client write even when axes are zero
  await assertFails(
    reviewsCol.doc("bad_composite_mismatch").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        credibilityScore: 85,
      })
    )
  );

  // 4. Reject partial rubric (missing reproducibilityScore)
  const partialRubric = buildFullV5ReviewPayload(ALICE_UID, created);
  delete partialRubric.reproducibilityScore;
  await assertFails(reviewsCol.doc("bad_partial_rubric").set(partialRubric));

  // 5. Reject payload containing unexpected "id" key
  await assertFails(
    reviewsCol.doc("review_bad_id").set({
      ...buildFullV5ReviewPayload(ALICE_UID, created),
      id: "review_bad_id",
    })
  );

  const reviewRef = reviewsCol.doc("review_v5_002");
  await assertSucceeds(reviewRef.set(buildFullV5ReviewPayload(ALICE_UID, created)));

  // 6. Reject ghost field injection, out-of-range fields, and createdAt tampering on update
  await assertFails(
    reviewRef.update({
      isAdminApproved: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    reviewRef.update({
      methodologyScore: 8,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    reviewRef.update({
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("v5 lossless chunked findings (immutable chunks), unverified empty publicationYear, and concurrent field-level bookmark/notes updates", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 3000);
  const reviewRef = aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_chunked_01");

  await assertSucceeds(
    reviewRef.set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        publicationYear: "",
        structuredFindingsJson: "",
        schemaVersion: 5,
        findingsChunkCount: 2,
        findingsChecksum: "abc123def456",
      })
    )
  );

  const chunk0Ref = reviewRef.collection("findings_chunks").doc("chunk_0");
  await assertSucceeds(
    chunk0Ref.set({
      userId: ALICE_UID,
      chunkIndex: 0,
      totalChunks: 2,
      payload: "[{\"id\":\"F-01\"}]",
      checksum: "deadbeef",
    })
  );
  // Post-create chunk overwrite MUST fail
  await assertFails(
    chunk0Ref.update({
      payload: "[{\"id\":\"F-TAMPERED\"}]",
    })
  );

  // Cross-user access to findings_chunks MUST fail
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("reviews")
      .doc("review_chunked_01")
      .collection("findings_chunks")
      .doc("chunk_0")
      .get()
  );

  // Field-level partial updates for bookmark and personalNotes succeed independently
  await assertSucceeds(
    reviewRef.update({
      bookmarked: true,
      updatedAt: new Date(Date.now() - 200),
    })
  );
  await assertSucceeds(
    reviewRef.update({
      personalNotes: "Verified independently without clobbering bookmark.",
      updatedAt: new Date(Date.now() - 100),
    })
  );

  const updatedSnap = await assertSucceeds(reviewRef.get());
  assert.equal(updatedSnap.data().bookmarked, true);
  assert.equal(updatedSnap.data().personalNotes, "Verified independently without clobbering bookmark.");
  assert.equal(updatedSnap.data().publicationYear, "");
});

test("Unassessed readiness-gate zero-score records and lossless narrative_chunks subcollection rules", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 2000);
  const unassessedRef = aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_unassessed_01");

  await assertSucceeds(
    unassessedRef.set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        verdict: "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT",
        refereeDecision: "INSUFFICIENT_EVIDENCE",
        credibilityScore: 0,
        methodologyScore: 0,
        significanceScore: 0,
        clarityScore: 0,
        originalityScore: 0,
        mathRigorScore: 0,
        reproducibilityScore: 0,
        validationStatus: "UNVERIFIED",
        serverAttestationJson: "",
        narrativeChunkCount: 1,
        narrativeChecksum: "cafebabe",
      })
    )
  );

  const nChunkRef = unassessedRef.collection("narrative_chunks").doc("chunk_0");
  await assertSucceeds(
    nChunkRef.set({
      userId: ALICE_UID,
      chunkIndex: 0,
      totalChunks: 1,
      payload: "{\"formattedDossier\":\"Full un-truncated narrative\"}",
      checksum: "cafebabe",
    })
  );

  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("reviews")
      .doc("review_unassessed_01")
      .collection("narrative_chunks")
      .doc("chunk_0")
      .get()
  );

  await assertSucceeds(nChunkRef.delete());
  await assertSucceeds(unassessedRef.delete());
});

test("Referee provenance, manifest, abstention, auditCommitment immutability, analysis_jobs rules, and max-payload CEL stress", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 1500);
  const ref = aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_referee_meta_01");
  const commitHash = "a".repeat(64);

  await assertSucceeds(
    ref.set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        verdict: "SOUND_WITH_CAVEATS",
        refereeDecision: "VERIFIED_WITH_MINOR_CONCERNS",
        analysisManifestJson: "{\"analysisId\":\"ana-1\",\"modelId\":\"gemini-3.8-flash\"}",
        abstentionSummaryJson: "{\"shouldAbstainFromVerifiedVerdict\":false}",
        readinessSummaryJson: "{\"readiness\":\"READY\"}",
        auditLogJson: "[{\"sequence\":0,\"entryHash\":\"abc\"}]",
        auditCommitment: commitHash,
        refereeCoverageJson: "{\"standardizedLabel\":\"Complete quantitative coverage\"}",
      })
    )
  );

  // Exhaustive reviewMode:refereeDecision:verdict allowlist rejects all contradictory pairings (zero .+)
  const forbiddenPairings = [
    ["POST_PUBLICATION_APPRAISAL", "VERIFIED_WITH_MINOR_CONCERNS", "REQUIRES_CORRECTION"],
    ["POST_PUBLICATION_APPRAISAL", "VERIFIED_NO_MAJOR_CONCERNS", "LOW_CREDIBILITY"],
    ["POST_PUBLICATION_APPRAISAL", "VERIFIED_NO_MAJOR_CONCERNS", "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"],
    ["POST_PUBLICATION_APPRAISAL", "MATERIAL_CONCERNS", "HIGH_CREDIBILITY"],
    ["POST_PUBLICATION_APPRAISAL", "MATERIAL_CONCERNS", "PROVISIONAL_APPRAISAL"],
    ["POST_PUBLICATION_APPRAISAL", "MAJOR_UNRESOLVED_CONCERNS", "SOUND_WITH_CAVEATS"],
    ["JOURNAL_REFEREE", "VERIFIED_NO_MAJOR_CONCERNS", "REJECT"],
    ["JOURNAL_REFEREE", "VERIFIED_WITH_MINOR_CONCERNS", "ACCEPT"],
    ["JOURNAL_REFEREE", "MATERIAL_CONCERNS", "ACCEPT"],
    ["JOURNAL_REFEREE", "MAJOR_UNRESOLVED_CONCERNS", "MINOR_REVISION"],
    ["CLINICAL_EVIDENCE_APPRAISAL", "VERIFIED_NO_MAJOR_CONCERNS", "VERY_LOW_CERTAINTY"],
    ["CLINICAL_EVIDENCE_APPRAISAL", "VERIFIED_WITH_MINOR_CONCERNS", "HIGH_CERTAINTY"],
    ["CLINICAL_EVIDENCE_APPRAISAL", "MAJOR_UNRESOLVED_CONCERNS", "MODERATE_CERTAINTY"],
  ];
  for (let i = 0; i < forbiddenPairings.length; i++) {
    const [reviewMode, refereeDecision, verdict] = forbiddenPairings[i];
    const zeroScores = verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
      ? {
          credibilityScore: 0,
          methodologyScore: 0,
          significanceScore: 0,
          clarityScore: 0,
          originalityScore: 0,
          mathRigorScore: 0,
          reproducibilityScore: 0,
        }
      : {};
    await assertFails(
      aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc(`bad_pair_${i}`).set(
        buildFullV5ReviewPayload(ALICE_UID, created, {
          reviewMode,
          refereeDecision,
          verdict,
          ...zeroScores,
        })
      )
    );
  }

  // Bookmark partial update succeeds while all provenance fields remain immutable
  await assertSucceeds(
    ref.update({
      bookmarked: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertFails(
    ref.update({
      auditCommitment: "b".repeat(64),
      updatedAt: new Date(Date.now() - 900),
    })
  );
  await assertFails(
    ref.update({
      auditLogJson: "[{\"sequence\":0,\"entryHash\":\"tampered\"}]",
      updatedAt: new Date(Date.now() - 800),
    })
  );

  // PROVISIONAL_APPRAISAL verdict paired with PROVISIONAL_APPRAISAL refereeDecision succeeds without attestation
  const provRef = aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_prov_01");
  await assertSucceeds(
    provRef.set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        verdict: "PROVISIONAL_APPRAISAL",
        refereeDecision: "PROVISIONAL_APPRAISAL",
        validationStatus: "PROVISIONAL",
        serverAttestationJson: "",
      })
    )
  );

  // Contradictory PROVISIONAL_APPRAISAL refereeDecision + HIGH_CREDIBILITY verdict MUST fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_contradict_01").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        credibilityScore: 95,
        methodologyScore: 10,
        significanceScore: 10,
        clarityScore: 9,
        originalityScore: 9,
        mathRigorScore: 9,
        reproducibilityScore: 10,
        verdict: "HIGH_CREDIBILITY",
        refereeDecision: "PROVISIONAL_APPRAISAL",
      })
    )
  );

  // Unknown refereeDecision enum MUST fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_referee_bad_01").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        refereeDecision: "UNKNOWN_VERDICT",
      })
    )
  );

  // Oversized narrative & malformed JSON shape MUST fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_oversized_abs").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        abstractSummary: "A".repeat(5001),
      })
    )
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_bad_json_shape").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        auditLogJson: "not-json-array",
      })
    )
  );

  // Max-size payload CEL stress check (~110KB combined payload) must stay well under 1000 CEL limit
  const maxRef = aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("review_max_cel_stress");
  await assertSucceeds(
    maxRef.set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        formattedDossier: "D".repeat(39990),
        structuredFindingsJson: `[{"id":"M-1","note":"${"X".repeat(40000)}"}]`,
        auditLogJson: `[{"seq":0,"hash":"${"h".repeat(20000)}"}]`,
        analysisManifestJson: `{"id":"${"m".repeat(7500)}"}`,
      })
    )
  );

  // Immutable owner-isolated manuscript_uploads/{uploadId} rules (INLINE_BOUNDED <= 64KB + PRIVATE_OBJECT_STORE metadata-only)
  const uploadsCol = aliceDb.collection("users").doc(ALICE_UID).collection("manuscript_uploads");
  const nowMs = Date.now();
  const validUpload = {
    userId: ALICE_UID,
    uploadId: "upload_001",
    storageMode: "INLINE_BOUNDED",
    manuscriptText: "Methods: Randomized controlled trial of 400 adults comparing Drug A vs placebo.\nResults: HR 0.72 (95% CI 0.56 to 0.92, p = 0.01).",
    declaredManuscriptSha256: "a".repeat(64),
    createdAt: new Date(nowMs - 3000),
    retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
  };
  await assertSucceeds(uploadsCol.doc("upload_001").set(validUpload));
  // Uploads are immutable after creation (prevents post-consent tampering)
  await assertFails(uploadsCol.doc("upload_001").update({ manuscriptText: "Tampered manuscript body text here." }));
  // Oversized inline plaintext (> 65,536 bytes) MUST fail (must use PRIVATE_OBJECT_STORE)
  await assertFails(
    uploadsCol.doc("upload_oversized_inline").set({
      ...validUpload,
      uploadId: "upload_oversized_inline",
      manuscriptText: "M".repeat(65537),
    })
  );
  // Immutable upload_sessions/{sessionId} and private_object_blobs/{blobId} for real streamed PRIVATE_OBJECT_STORE uploads
  const sessionsCol = aliceDb.collection("users").doc(ALICE_UID).collection("upload_sessions");
  const blobsCol = aliceDb.collection("users").doc(ALICE_UID).collection("private_object_blobs");
  const validSession = {
    userId: ALICE_UID,
    sessionId: "sess_upload_obj_001_g1",
    uploadId: "upload_obj_001",
    storageProfileId: "DEFAULT_PRIVATE_ARTIFACTS",
    artifactStoragePath: `private_artifacts/${ALICE_UID}/upload_obj_001/manuscript.txt`,
    objectGeneration: 1,
    etag: "etag_1_" + "a".repeat(32),
    status: "COMPLETED",
    byteSize: 120000,
    sha256Hex: "a".repeat(64),
    chunkCount: 1,
    createdAt: new Date(nowMs - 3000),
    completedAt: new Date(nowMs - 2900),
    retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
  };
  await assertSucceeds(sessionsCol.doc("sess_upload_obj_001_g1").set(validSession));
  await assertFails(sessionsCol.doc("sess_upload_obj_001_g1").update({ objectGeneration: 2 }));
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("upload_sessions").doc("sess_upload_obj_001_g1").get()
  );
  const validBlob = {
    userId: ALICE_UID,
    blobId: "sess_upload_obj_001_g1_chunk_0",
    sessionId: "sess_upload_obj_001_g1",
    uploadId: "upload_obj_001",
    artifactStoragePath: `private_artifacts/${ALICE_UID}/upload_obj_001/manuscript.txt`,
    chunkIndex: 0,
    totalChunks: 1,
    payloadUtf8: "Streamed private manuscript chunk body.",
    byteSize: 39,
    chunkSha256Hex: "c".repeat(64),
    objectGeneration: 1,
    createdAt: new Date(nowMs - 3000),
  };
  await assertSucceeds(blobsCol.doc("sess_upload_obj_001_g1_chunk_0").set(validBlob));
  await assertFails(blobsCol.doc("sess_upload_obj_001_g1_chunk_0").update({ payloadUtf8: "Tampered" }));

  // Valid PRIVATE_OBJECT_STORE upload bound to uploadSessionId, objectGeneration, and server storageProfileId succeeds
  const validObjectUpload = {
    userId: ALICE_UID,
    uploadId: "upload_obj_001",
    storageMode: "PRIVATE_OBJECT_STORE",
    storageProfileId: "DEFAULT_PRIVATE_ARTIFACTS",
    uploadSessionId: "sess_upload_obj_001_g1",
    artifactStoragePath: `private_artifacts/${ALICE_UID}/upload_obj_001/manuscript.txt`,
    manuscriptObjectGeneration: 1,
    manuscriptObjectEtag: "etag_1_" + "a".repeat(32),
    artifactEncryptionMode: "CMEK_OR_GOOGLE_MANAGED_AES256",
    manuscriptByteSize: 120000,
    declaredManuscriptSha256: "a".repeat(64),
    createdAt: new Date(nowMs - 3000),
    retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
  };
  await assertSucceeds(uploadsCol.doc("upload_obj_001").set(validObjectUpload));
  // Client-controlled artifactStorageBucket MUST be rejected by rules
  await assertFails(
    uploadsCol.doc("upload_obj_bad_bucket").set({
      ...validObjectUpload,
      uploadId: "upload_obj_bad_bucket",
      artifactStorageBucket: "attacker-exfil-bucket.appspot.com",
    })
  );
  // PRIVATE_OBJECT_STORE with inline manuscriptText MUST fail
  await assertFails(
    uploadsCol.doc("upload_obj_inline_leak").set({
      ...validObjectUpload,
      uploadId: "upload_obj_inline_leak",
      manuscriptText: "Inline plaintext forbidden in object store mode.",
    })
  );
  // PRIVATE_OBJECT_STORE with cross-user or path-traversal artifactStoragePath MUST fail
  await assertFails(
    uploadsCol.doc("upload_obj_cross").set({
      ...validObjectUpload,
      uploadId: "upload_obj_cross",
      artifactStoragePath: `private_artifacts/${BOB_UID}/upload_obj_cross/manuscript.txt`,
    })
  );
  await assertFails(
    uploadsCol.doc("upload_obj_traversal").set({
      ...validObjectUpload,
      uploadId: "upload_obj_traversal",
      artifactStoragePath: `private_artifacts/${ALICE_UID}/../${BOB_UID}/manuscript.txt`,
    })
  );
  // Bob cannot read Alice's manuscript upload
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("manuscript_uploads").doc("upload_001").get()
  );

  // Immutable owner-isolated mode-bound consent_records/{consentId} rules
  const consentsCol = aliceDb.collection("users").doc(ALICE_UID).collection("consent_records");
  const validConsent = {
    userId: ALICE_UID,
    consentId: "consent_001",
    uploadId: "upload_001",
    manuscriptUploadPath: `users/${ALICE_UID}/manuscript_uploads/upload_001`,
    manuscriptSha256: "a".repeat(64),
    reviewMode: "POST_PUBLICATION_APPRAISAL",
    purpose: "SERVER_REFEREE_ANALYSIS",
    providerRoute: "PaperCriticAutomatedScreeningV3",
    modelId: "automated-screening-engine-v3",
    policyVersion: "privacy-v1",
    termsVersion: "terms-v1",
    approvedAtMs: nowMs - 5000,
    approvedAt: new Date(nowMs - 5000),
    canonicalConsentDigestSha256: "b".repeat(64),
    createdAt: new Date(nowMs - 3000),
    retentionDeleteAfter: new Date(nowMs + 30 * 24 * 60 * 60 * 1000),
  };
  await assertSucceeds(consentsCol.doc("consent_001").set(validConsent));
  // CLINICAL_EVIDENCE_APPRAISAL consent without clinical purpose + clinical-privacy-v1 MUST fail
  await assertFails(
    consentsCol.doc("consent_clinical_bad_policy").set({
      ...validConsent,
      consentId: "consent_clinical_bad_policy",
      reviewMode: "CLINICAL_EVIDENCE_APPRAISAL",
      purpose: "SERVER_REFEREE_ANALYSIS",
      policyVersion: "privacy-v1",
    })
  );
  // CLINICAL_EVIDENCE_APPRAISAL consent with CLINICAL_EVIDENCE_SCREENING + clinical-privacy-v1 succeeds
  await assertSucceeds(
    consentsCol.doc("consent_clinical_ok").set({
      ...validConsent,
      consentId: "consent_clinical_ok",
      reviewMode: "CLINICAL_EVIDENCE_APPRAISAL",
      purpose: "CLINICAL_EVIDENCE_SCREENING",
      policyVersion: "clinical-privacy-v1",
    })
  );
  // Consent records are immutable after creation
  await assertFails(consentsCol.doc("consent_001").update({ policyVersion: "privacy-v2" }));
  // Cross-user or mismatched upload path on consent record MUST fail
  await assertFails(
    consentsCol.doc("consent_bad_upload").set({
      ...validConsent,
      consentId: "consent_bad_upload",
      manuscriptUploadPath: `users/${BOB_UID}/manuscript_uploads/upload_001`,
    })
  );
  await assertFails(
    consentsCol.doc("consent_bad_purpose").set({
      ...validConsent,
      consentId: "consent_bad_purpose",
      purpose: "ARBITRARY_SCRAPING",
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("consent_records").doc("consent_001").get()
  );

  // Hardened analysis_jobs/{jobId} rules (owner-bound manuscriptUploadPath + consentRecordPath, nonce, idempotencyKey, attemptCount, consent freshness, future expiresAt)
  const jobsCol = aliceDb.collection("users").doc(ALICE_UID).collection("analysis_jobs");
  const validJob = {
    userId: ALICE_UID,
    jobId: "job_001",
    status: "PENDING",
    manuscriptSha256: "a".repeat(64),
    manuscriptUploadPath: `users/${ALICE_UID}/manuscript_uploads/upload_001`,
    consentRecordPath: `users/${ALICE_UID}/consent_records/consent_001`,
    consentDigestAtApproval: "b".repeat(64),
    reviewMode: "POST_PUBLICATION_APPRAISAL",
    nonce: "nonce_secure_random_123456",
    idempotencyKey: "idem_job_001_key",
    attemptCount: 0,
    createdAt: new Date(nowMs - 2000),
    consentApprovedAt: new Date(nowMs - 5000),
    expiresAt: new Date(nowMs + 30 * 60 * 1000),
    retentionDeleteAfter: new Date(nowMs + 7 * 24 * 60 * 60 * 1000),
  };
  await assertSucceeds(jobsCol.doc("job_001").set(validJob));
  // Missing manuscriptUploadPath MUST fail
  const { manuscriptUploadPath: _omitUpload, ...jobWithoutUpload } = validJob;
  await assertFails(jobsCol.doc("job_no_upload").set({ ...jobWithoutUpload, jobId: "job_no_upload" }));
  // Missing consentRecordPath MUST fail
  const { consentRecordPath: _omitConsent, ...jobWithoutConsent } = validJob;
  await assertFails(jobsCol.doc("job_no_consent").set({ ...jobWithoutConsent, jobId: "job_no_consent" }));
  // Cross-user manuscriptUploadPath or consentRecordPath MUST fail
  await assertFails(
    jobsCol.doc("job_cross_upload").set({
      ...validJob,
      jobId: "job_cross_upload",
      manuscriptUploadPath: `users/${BOB_UID}/manuscript_uploads/upload_001`,
    })
  );
  await assertFails(
    jobsCol.doc("job_cross_consent").set({
      ...validJob,
      jobId: "job_cross_consent",
      consentRecordPath: `users/${BOB_UID}/consent_records/consent_001`,
    })
  );
  await assertFails(
    jobsCol.doc("job_bad_status").set({ ...validJob, jobId: "job_bad_status", status: "COMPLETED" })
  );
  await assertFails(
    jobsCol.doc("job_bad_hash").set({ ...validJob, jobId: "job_bad_hash", manuscriptSha256: "short" })
  );
  await assertFails(
    jobsCol.doc("job_bad_nonce").set({ ...validJob, jobId: "job_bad_nonce", nonce: "short" })
  );
  await assertFails(
    jobsCol.doc("job_bad_attempt").set({ ...validJob, jobId: "job_bad_attempt", attemptCount: 1 })
  );
  await assertFails(
    jobsCol.doc("job_stale_consent").set({
      ...validJob,
      jobId: "job_stale_consent",
      consentApprovedAt: new Date(nowMs - 25 * 60 * 60 * 1000),
    })
  );
  await assertFails(
    jobsCol.doc("job_expired").set({
      ...validJob,
      jobId: "job_expired",
      expiresAt: new Date(nowMs - 1000),
    })
  );
  await assertFails(
    jobsCol.doc("job_too_far_expiry").set({
      ...validJob,
      jobId: "job_too_far_expiry",
      expiresAt: new Date(nowMs + 25 * 60 * 60 * 1000),
    })
  );
  await assertFails(jobsCol.doc("job_001").update({ status: "COMPLETED" }));
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("analysis_jobs").doc("job_001").get()
  );

  // Server-only deletion_audit_logs/{auditId}: denies all client writes, allows owner read, denies cross-user read
  const delAuditCol = aliceDb.collection("users").doc(ALICE_UID).collection("deletion_audit_logs");
  await assertFails(
    delAuditCol.doc("del_001").set({
      userId: ALICE_UID,
      auditId: "del_001",
      uploadId: "upload_001",
      reason: "CLIENT_FORGED_DELETE",
    })
  );
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore()
      .collection("users")
      .doc(ALICE_UID)
      .collection("deletion_audit_logs")
      .doc("del_server_001")
      .set({
        userId: ALICE_UID,
        auditId: "del_server_001",
        uploadId: "upload_001",
        reason: "RETENTION_WINDOW_EXPIRED",
        deletedAt: new Date(nowMs),
      });
  });
  await assertSucceeds(delAuditCol.doc("del_server_001").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("deletion_audit_logs").doc("del_server_001").get()
  );

  // Server-only analysis_nonces/{nonce} MUST deny all client reads and writes
  const noncesCol = aliceDb.collection("users").doc(ALICE_UID).collection("analysis_nonces");
  await assertFails(noncesCol.doc("nonce_secure_random_123456").set({ userId: ALICE_UID, jobId: "job_001" }));
  await assertFails(noncesCol.doc("nonce_secure_random_123456").get());
  await assertFails(noncesCol.get());

  // Explicit score semantics & bounded medical auditor fields on client review writes:
  // Clients MAY write scoreStatus in ['NOT_ASSESSED', 'SCREENING_SIGNAL'] with scoreValue: null and compositeScore: null,
  // plus engineManifestSha256 and 7-state codeReproducibilityState.
  const boundedMedicalRef = aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_bounded_med_01");
  await assertSucceeds(
    boundedMedicalRef.set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "SCREENING_SIGNAL",
        scoreValue: null,
        compositeScore: null,
        engineManifestJson: "{\"schema\":\"paper_critic_engine_manifest_v1\"}",
        engineManifestSha256: "e".repeat(64),
        medicalAuditDossierJson: "{\"engineManifestSha256\":\"" + "e".repeat(64) + "\"}",
        seniorClinicianSummary: "Source-anchored screening summary requiring human adjudication.",
        codeReproducibilityState: "CODE_STATIC_CHECKED",
      })
    )
  );
  // Clients MUST NOT claim scoreStatus == "EXPERT_CALIBRATED" or non-null scoreValue / compositeScore
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_forged_calibrated").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "EXPERT_CALIBRATED",
        scoreValue: null,
        compositeScore: null,
      })
    )
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_forged_score_val").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        scoreStatus: "SCREENING_SIGNAL",
        scoreValue: 85,
        compositeScore: null,
      })
    )
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_bad_code_state").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        codeReproducibilityState: "CODE_MAGICALLY_VERIFIED",
      })
    )
  );

  // Clients can store valid CODE_TOKEN_SCREENED or CODE_STATIC_CHECKED enum strings cleanly
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_code_token_screened").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        codeReproducibilityState: "CODE_TOKEN_SCREENED",
      })
    )
  );

  // Server-only human_adjudications/{adjudicationId} and expert_reviewers/{reviewerUid} MUST deny all client writes
  const adjCol = boundedMedicalRef.collection("human_adjudications");
  await assertFails(
    adjCol.doc("adj_client_forged").set({
      adjudicationId: "adj_client_forged",
      reviewId: "rev_bounded_med_01",
      promotedEvidenceState: "HUMAN_CONFIRMED",
    })
  );
  await assertFails(
    aliceDb.collection("expert_reviewers").doc(ALICE_UID).set({
      reviewerUid: ALICE_UID,
      qualificationsVerified: true,
    })
  );

  // Server-only adjudication security collections: deny client writes (and private internal collections deny client reads too)
  await assertFails(
    boundedMedicalRef.collection("reviewer_sessions").doc("rsess_forged").set({
      reviewerUid: ALICE_UID,
      role: "PRIMARY",
    })
  );
  await assertFails(
    boundedMedicalRef.collection("adjudication_idempotency").doc("idem_forged").set({ ok: true })
  );
  await assertFails(
    boundedMedicalRef.collection("adjudication_idempotency").doc("idem_forged").get()
  );
  await assertFails(
    aliceDb.collection("benchmark_validations").doc("bench_forged").set({
      active: true,
      heldOutStatus: "BLINDED_HELD_OUT_VERIFIED",
    })
  );
  await assertFails(
    aliceDb.collection("internal_pilot_allowlist").doc(ALICE_UID).set({
      active: true,
      singleReviewAllowed: true,
    })
  );
  await assertFails(
    aliceDb.collection("internal_pilot_allowlist").doc(ALICE_UID).get()
  );
  await assertFails(
    aliceDb.collection("rate_limits").doc(`human_adjudication_${ALICE_UID}`).set({ count: 0 })
  );
  await assertFails(
    aliceDb.collection("rate_limits").doc(`human_adjudication_${ALICE_UID}`).get()
  );
  await assertFails(
    aliceDb.collection("security_audit_events").doc("evt_forged").set({ outcome: "ALLOW" })
  );
  await assertFails(
    aliceDb.collection("security_audit_events").doc("evt_forged").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("adjudication_nonces").doc("nonce_forged").set({ used: true })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("adjudication_nonces").doc("nonce_forged").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("adjudication_audit_events").doc("evt_forged").set({ ok: true })
  );
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("reviews").doc("rev_bounded_med_01")
      .collection("human_adjudications").doc("adj_srv_confidential_1")
      .set({
        adjudicationId: "adj_srv_confidential_1",
        userId: ALICE_UID,
        ownerUid: ALICE_UID,
        primaryReviewerUid: BOB_UID,
        primaryReviewerCoiStatement: "No conflicts of interest.",
      });
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("reviews").doc("rev_bounded_med_01")
      .collection("redacted_adjudications").doc("adj_srv_redacted_1")
      .set({
        adjudicationId: "adj_srv_redacted_1",
        userId: ALICE_UID,
        ownerUid: ALICE_UID,
        status: "HUMAN_CONFIRMED",
        promotedEvidenceState: "HUMAN_CONFIRMED",
        revisionVersion: 2,
        primaryReviewerPseudonym: "REV-a1b2c3d4",
        redactedRationale: "Primary methodology critique independently verified against Table 2.",
      });
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("reviews").doc("rev_bounded_med_01")
      .collection("reviewer_sessions").doc("rsess_srv_1")
      .set({ sessionId: "rsess_srv_1", ownerUid: ALICE_UID, reviewerUid: BOB_UID });
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("adjudication_audit_events").doc("evt_srv_1")
      .set({ eventId: "evt_srv_1", ownerUid: ALICE_UID, eventType: "HUMAN_ADJUDICATION_SUBMITTED" });
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("adjudication_audit_events").doc("evt_srv_leaked_pseudonym")
      .set({ eventId: "evt_srv_leaked_pseudonym", ownerUid: ALICE_UID, actorPseudonym: "REV-a1b2c3d4" });
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("reviews").doc("rev_bounded_med_01")
      .collection("assignment_quotas").doc("finding_F-01")
      .set({ swapCount: 1, totalAssignments: 2 });
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("reviews").doc("rev_bounded_med_01")
      .collection("assignment_idempotency").doc("idem_1")
      .set({ sessionId: "rsess_srv_1" });
    await ctx.firestore()
      .collection("users").doc(ALICE_UID)
      .collection("reviews").doc("rev_bounded_med_01")
      .collection("active_reviewer_slots").doc("F-01_PRIMARY")
      .set({ sessionId: "rsess_srv_1", reviewerUid: BOB_UID });
    await ctx.firestore()
      .collection("security_alerts").doc("alert_srv_1")
      .set({ alertType: "REPEATED_REVIEWER_SWAPPING", severity: "HIGH" });
    await ctx.firestore()
      .collection("benchmark_validations").doc("bench_srv_1")
      .set({ active: true, domain: "psychiatry", heldOutStatus: "BLINDED_HELD_OUT_VERIFIED" });
  });
  // P0: Manuscript owner MUST NOT read or list raw human_adjudications or reviewer_sessions
  await assertFails(boundedMedicalRef.collection("human_adjudications").doc("adj_srv_confidential_1").get());
  await assertFails(boundedMedicalRef.collection("human_adjudications").get());
  await assertFails(boundedMedicalRef.collection("reviewer_sessions").doc("rsess_srv_1").get());
  await assertFails(boundedMedicalRef.collection("reviewer_sessions").get());
  // Assigned reviewer (Bob) CAN get his own reviewer session by ID, but cannot list all sessions or read owner's redacted adjudication
  await assertSucceeds(
    bobDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_bounded_med_01").collection("reviewer_sessions").doc("rsess_srv_1").get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_bounded_med_01").collection("reviewer_sessions").get()
  );
  // Manuscript owner CAN read and list redacted_adjudications; non-owners cannot
  await assertSucceeds(boundedMedicalRef.collection("redacted_adjudications").doc("adj_srv_redacted_1").get());
  await assertSucceeds(boundedMedicalRef.collection("redacted_adjudications").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_bounded_med_01").collection("redacted_adjudications").doc("adj_srv_redacted_1").get()
  );
  // Owner can read redacted adjudication_audit_events without actorPseudonym, but any doc leaking actorPseudonym is DENIED
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("adjudication_audit_events").doc("evt_srv_1").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("adjudication_audit_events").doc("evt_srv_leaked_pseudonym").get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("adjudication_audit_events").doc("evt_srv_1").get()
  );
  // Server-only editor quota, idempotency, active slot, and security alert collections are strictly denied to all clients
  await assertFails(boundedMedicalRef.collection("assignment_quotas").doc("finding_F-01").get());
  await assertFails(boundedMedicalRef.collection("assignment_quotas").doc("finding_F-01").set({ swapCount: 0 }));
  await assertFails(boundedMedicalRef.collection("assignment_idempotency").doc("idem_1").get());
  await assertFails(boundedMedicalRef.collection("active_reviewer_slots").doc("F-01_PRIMARY").get());
  await assertFails(aliceDb.collection("security_alerts").doc("alert_srv_1").get());
  await assertFails(bobDb.collection("security_alerts").doc("alert_srv_1").set({ alertType: "FAKE" }));
  // P1: Benchmark validation metadata is strictly server-only (client reads denied)
  await assertFails(aliceDb.collection("benchmark_validations").doc("bench_srv_1").get());
  await assertFails(bobDb.collection("benchmark_validations").doc("bench_srv_1").get());

  // Owner can update finding-linked rebuttalsJson ONLY as a bounded JSON array without mutating scores/attestation
  const validRebuttalArray = JSON.stringify([
    {
      findingId: "F-01",
      resolutionStatus: "ADDRESSED_IN_REVISION",
      authorResponseText: "Added sensitivity check in Table S2.",
      aiDraftedRebuttalText: "",
      manuscriptChangeLocation: "Section 3.2, p. 12",
      updatedAtMs: 1750000001000,
    },
  ]);
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_code_token_screened").update({
      rebuttalsJson: validRebuttalArray,
      updatedAt: Timestamp.now(),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_code_token_screened").update({
      rebuttalsJson: "{not_an_array}",
      updatedAt: Timestamp.now(),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_code_token_screened").update({
      rebuttalsJson: validRebuttalArray,
      validationStatus: "VERIFIED",
      updatedAt: Timestamp.now(),
    })
  );

  // Client can record optional v1->v2 revision lineage and supplement digest safely
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_v2_lineage").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        supersedesReviewId: "rev_code_token_screened",
        revisionNumber: 2,
        supplementFileName: "appendix_s1.pdf",
        supplementSha256: "b".repeat(64),
      })
    )
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_v2_bad_supp_sha").set(
      buildFullV5ReviewPayload(ALICE_UID, created, {
        supplementSha256: "not-a-hex-digest",
      })
    )
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_v2_lineage").delete()
  );

  // Supplement hash and inline supplement text allowed cleanly on manuscript_uploads, consents, and analysis_jobs
  await assertSucceeds(
    uploadsCol.doc("upload_with_supp").set({
      userId: ALICE_UID,
      uploadId: "upload_with_supp",
      storageMode: "INLINE_BOUNDED",
      manuscriptText: "Revised randomized trial manuscript text with full Table S1 sensitivity appendix.",
      supplementText: "Supplementary Appendix Table S1: Full sensitivity regression coefficients.",
      declaredManuscriptSha256: "c".repeat(64),
      declaredSupplementSha256: "d".repeat(64),
      createdAt: created,
    })
  );
  await assertFails(
    uploadsCol.doc("upload_bad_supp_sha").set({
      userId: ALICE_UID,
      uploadId: "upload_bad_supp_sha",
      storageMode: "INLINE_BOUNDED",
      manuscriptText: "Revised randomized trial manuscript text with invalid supplement sha.",
      supplementText: "Appendix S1",
      declaredManuscriptSha256: "c".repeat(64),
      declaredSupplementSha256: "bad_sha",
      createdAt: created,
    })
  );
  await assertSucceeds(uploadsCol.doc("upload_with_supp").delete());

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("reviews").doc("rev_code_token_screened").delete()
  );
  await assertSucceeds(boundedMedicalRef.delete());
  await assertSucceeds(sessionsCol.doc("sess_upload_obj_001_g1").delete());
  await assertSucceeds(blobsCol.doc("sess_upload_obj_001_g1_chunk_0").delete());
  await assertSucceeds(consentsCol.doc("consent_clinical_ok").delete());
  await assertSucceeds(uploadsCol.doc("upload_obj_001").delete());
  await assertSucceeds(uploadsCol.doc("upload_001").delete());
  await assertSucceeds(consentsCol.doc("consent_001").delete());
  await assertSucceeds(jobsCol.doc("job_001").delete());
  await assertSucceeds(maxRef.delete());
  await assertSucceeds(provRef.delete());
  await assertSucceeds(ref.delete());
});



