package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.PaperReview
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewRepositoryRuleTest : FirestoreEmulatorTestBase() {

  private fun sampleReview(title: String = "Yell at It: Automated Peer Review") = PaperReview(
    title = title,
    authors = "S. Garg, R. Kasi",
    publicationYear = "2026",
    venueOrCitation = "isitcredible.com Working Paper",
    isEmpirical = true,
    credibilityScore = 88L,
    verdict = "SOUND_WITH_CAVEATS",
    schemaVersion = 5,
    validationStatus = "PROVISIONAL",
    refereeDecision = "MATERIAL_CONCERNS",
    analysisManifestJson = """{"analysisId":"ana-sample","manuscriptSha256":"${"a".repeat(64)}","consentVerified":true}""",
    abstentionSummaryJson = """{"shouldAbstainFromVerifiedVerdict":true}""",
    readinessSummaryJson = """{"readiness":"READY"}""",
    auditLogJson = """[{"sequence":0,"stageCode":"S1_INGEST"}]""",
    auditCommitment = "b".repeat(64),
    refereeCoverageJson = """{"pagesExtracted":1}""",
    serverAttestationJson = "",
    abstractSummary = "Evaluates a 30-stage adversarial LLM peer-review pipeline.",
    researchQuestion = "Does adversarial red-teaming paired with blue-team verification beat single-shot LLM review?",
    keyMethodology = "Blinded pairwise tournament across 20 benchmark manuscripts.",
    coreContributions = "1. Red-team Breaker/Butcher/Shredder. 2. Verification cascade.",
    redTeamCritique = "Subgroup power is limited at N=20 manuscripts.",
    blueTeamVerification = "Verified exact binomial test and Table 1 win counts (15-4-1).",
    mathAuditReport = "All inline equations verified.",
    codeAuditReport = "Deterministic stage caching verified.",
    editorNote = "Valuable contribution to automated scholarly verification.",
    copyeditSuggestions = "Clarify Figure 2 axis labels.",
    reviewerQuestions = "How does cost scale on 100-page appendices?",
    formattedDossier = "IS IT CREDIBLE? - Full Plain-Text Report",
    bookmarked = false,
    personalNotes = "Initial test dossier."
  )

  @Test
  fun createReview_validPayload_createsDocumentAndReturnsId() = runBlocking {
    signInTestUser(ALICE_EMAIL)
    val repository = ReviewRepository(firestore)

    val createResult = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createReview(sampleReview())
    }
    assertTrue(createResult.isSuccess)
    val reviewId = createResult.getOrThrow()
    assertTrue(reviewId.isNotEmpty())
  }

  @Test
  fun getUserReviews_authenticatedOwner_returnsMatchingReviews() = runBlocking {
    signInTestUser(ALICE_EMAIL)
    val repository = ReviewRepository(firestore)
    val reviewId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createReview(sampleReview("Paper Alpha")).getOrThrow()
    }

    val reviewsResult = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.getUserReviews()
    }
    assertTrue(reviewsResult.isSuccess)
    assertTrue(reviewsResult.getOrThrow().any { it.id == reviewId })
  }

  @Test
  fun observeReviews_authenticatedOwner_emitsRealtimeUpdatesWithUpdatedNotes() = runBlocking {
    val uid = signInTestUser(ALICE_EMAIL)
    val repository = ReviewRepository(firestore)
    val reviewId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createReview(sampleReview("Observable Paper")).getOrThrow()
    }

    val emitted = withTimeout(FLOW_TIMEOUT_MS) {
      repository.observeReviews(uid).first { list -> list.any { it.id == reviewId } }
    }
    val createdReview = emitted.first { it.id == reviewId }
    assertNotNull(createdReview.createdAt)

    val bookmarkUpdate = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.updateBookmark(createdReview.id, bookmarked = true, expectedUserId = uid)
    }
    assertTrue(bookmarkUpdate.isSuccess)
    val notesUpdate = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.updatePersonalNotes(createdReview.id, notes = "Verified by referee", expectedUserId = uid)
    }
    assertTrue(notesUpdate.isSuccess)
  }

  @Test
  fun getReviewById_crossUserAccess_failsWithPermissionDenied() = runBlocking {
    val aliceUid = signInTestUser(ALICE_EMAIL)
    val aliceRepo = ReviewRepository(firestore)
    val reviewId = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createReview(sampleReview("Alice Confidential Paper")).getOrThrow()
    }

    signInTestUser(BOB_EMAIL)
    val bobRepo = ReviewRepository(firestore)
    // Layer 1 (P1-06 client boundary): ReviewRepository refuses cross-account access before hitting Firestore
    val repoResult = withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.getReviewById(reviewId, ownerUserId = aliceUid)
    }
    assertTrue(repoResult.isFailure)
    assertTrue(
      "Expected SecurityException from repository account guard, got ${repoResult.exceptionOrNull()}",
      repoResult.exceptionOrNull() is SecurityException
    )

    // Layer 2 (zero-trust Firestore server rule): Direct Firestore read by Bob must fail with PERMISSION_DENIED
    val directResult = runCatching {
      withTimeout(DEFAULT_TIMEOUT_MS) {
        firestore.collection("users").document(aliceUid)
          .collection("reviews").document(reviewId)
          .get()
          .await()
      }
    }
    assertTrue(directResult.isFailure)
    val firestoreException = directResult.exceptionOrNull()?.unwrapFirestoreException()
    assertNotNull(firestoreException)
    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreException?.code)
  }

  @Test
  fun observeReviews_unauthenticatedUser_failsWithPermissionDenied() = runBlocking {
    val aliceUid = signInTestUser(ALICE_EMAIL)
    auth.signOut()
    val repository = ReviewRepository(firestore)

    var caught: Throwable? = null
    try {
      withTimeout(FLOW_TIMEOUT_MS) {
        repository.observeReviews(aliceUid).first()
      }
    } catch (e: Throwable) {
      caught = e
    }
    assertNotNull(caught)
    val firestoreException = caught?.unwrapFirestoreException()
    assertNotNull("Expected nested FirebaseFirestoreException, got $caught", firestoreException)
    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreException?.code)
  }

  @Test
  fun createAndUpdateReview_provisionalAppraisalAndAuditCommitmentImmutability_enforcedByRules() = runBlocking {
    val uid = signInTestUser(ALICE_EMAIL)
    val repository = ReviewRepository(firestore)

    val committedReview = sampleReview("Committed Provisional Paper").copy(
      verdict = "PROVISIONAL_APPRAISAL",
      refereeDecision = "PROVISIONAL_APPRAISAL",
      auditLogJson = """[{"sequence":0,"stageCode":"S1_INGEST","eventType":"STAGE_COMPLETED","payloadSummary":"s1","payloadSha256":"a","previousEntryHash":"GENESIS","entryHash":"h0","timestampMs":1}]""",
      auditCommitment = "commit-sha256-deadbeef"
    )
    val reviewId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createReview(committedReview).getOrThrow()
    }
    val savedReview = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.getReviewById(reviewId).getOrThrow()
    }

    // Annotation-only partial updates (bookmark + personalNotes) succeed on committed reviews
    val bookmarkResult = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.updateBookmark(savedReview.id, bookmarked = true, expectedUserId = uid)
    }
    assertTrue(
      "Expected bookmark update to succeed, got ${bookmarkResult.exceptionOrNull()}",
      bookmarkResult.isSuccess
    )
    val notesUpdate = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.updatePersonalNotes(savedReview.id, notes = "Saved after commit", expectedUserId = uid)
    }
    assertTrue(
      "Expected personalNotes update to succeed, got ${notesUpdate.exceptionOrNull()}",
      notesUpdate.isSuccess
    )

    // Full-document overwrite / verdict mutation after creation MUST be rejected by strict immutability rules
    val fullOverwriteResult = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.updateReview(savedReview.copy(verdict = "HIGH_CREDIBILITY"))
    }
    assertTrue("Post-creation full-document overwrite must be rejected", fullOverwriteResult.isFailure)
    assertEquals(
      FirebaseFirestoreException.Code.PERMISSION_DENIED,
      fullOverwriteResult.exceptionOrNull()?.unwrapFirestoreException()?.code
    )

    // Mutating auditCommitment or auditLogJson after commit must be rejected by Firestore rules
    val tamperResult = runCatching {
      withTimeout(DEFAULT_TIMEOUT_MS) {
        firestore.collection("users").document(uid)
          .collection("reviews").document(reviewId)
          .update(mapOf("auditCommitment" to "tampered-commitment"))
          .await()
      }
    }
    assertTrue("Mutating committed auditCommitment must fail", tamperResult.isFailure)
    assertEquals(
      FirebaseFirestoreException.Code.PERMISSION_DENIED,
      tamperResult.exceptionOrNull()?.unwrapFirestoreException()?.code
    )

    // Contradictory refereeDecision vs verdict must be rejected by rules
    val contradictoryResult = runCatching {
      withTimeout(DEFAULT_TIMEOUT_MS) {
        repository.createReview(
          sampleReview("Contradictory Verdict").copy(
            verdict = "HIGH_CREDIBILITY",
            refereeDecision = "INSUFFICIENT_EVIDENCE"
          )
        ).getOrThrow()
      }
    }
    assertTrue("Contradictory refereeDecision vs verdict must fail", contradictoryResult.isFailure)
    assertEquals(
      FirebaseFirestoreException.Code.PERMISSION_DENIED,
      contradictoryResult.exceptionOrNull()?.unwrapFirestoreException()?.code
    )
  }

  @Test
  fun androidRepository_createUploadConsentAndEnqueueAnalysisJob_passesLiveFirestoreRulesAndBindsDigests() = runBlocking {
    val uid = signInTestUser(ALICE_EMAIL)
    val repository = ReviewRepository(firestore)

    val manuscriptText = """
      [PAGE 1]
      Title: Randomized Trial of Drug A in Hospitalized Adults
      Methods
      Double-blind randomized controlled trial (NCT05512345) enrolling 200 adult patients.
      [PAGE 2]
      Results
      Table 1 reports 90-day mortality HR 0.72 (95% CI 0.56 to 0.92, p = 0.01).
      References
      1. CONSORT 2025.
    """.trimIndent()
    val codeText = "# R script: coxph(Surv(time, status) ~ arm)"

    // 1. Real Android repository creates immutable manuscript upload
    val uploadRef = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createManuscriptUpload(
        manuscriptText = manuscriptText,
        replicationCodeText = codeText,
        storageMode = UploadStorageMode.INLINE_BOUNDED,
        title = "Randomized Trial of Drug A in Hospitalized Adults",
        publicationYear = "2025",
        expectedUserId = uid
      )
    }
    assertEquals("users/$uid/manuscript_uploads/${uploadRef.uploadId}", uploadRef.uploadPath)
    assertEquals(64, uploadRef.manuscriptSha256.length)
    assertEquals(64, uploadRef.replicationCodeSha256.length)

    // 2. Real Android repository creates immutable canonical consent record bound to uploadRef
    val consentRef = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createConsentRecord(
        uploadRef = uploadRef,
        purpose = "SERVER_REFEREE_ANALYSIS",
        expectedUserId = uid
      )
    }
    assertEquals("users/$uid/consent_records/${consentRef.consentId}", consentRef.consentRecordPath)
    assertEquals(uploadRef.uploadPath, consentRef.manuscriptUploadPath)
    assertEquals(64, consentRef.canonicalConsentDigestSha256.length)

    // 3. Real Android repository enqueues rule-compliant analysis_jobs document referencing BOTH uploadRef & consentRef
    val jobId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.enqueueAnalysisJob(
        uploadRef = uploadRef,
        consentRef = consentRef,
        reviewMode = com.example.data.model.ReviewMode.POST_PUBLICATION_APPRAISAL,
        expectedUserId = uid
      )
    }
    assertTrue(jobId.isNotBlank())

    val persistedJob = withTimeout(DEFAULT_TIMEOUT_MS) {
      firestore.collection("users").document(uid)
        .collection("analysis_jobs").document(jobId)
        .get()
        .await()
    }
    assertTrue("Persisted analysis job must exist", persistedJob.exists())
    assertEquals("PENDING", persistedJob.getString("status"))
    assertEquals(uploadRef.uploadPath, persistedJob.getString("manuscriptUploadPath"))
    assertEquals(consentRef.consentRecordPath, persistedJob.getString("consentRecordPath"))
    assertEquals(uploadRef.manuscriptSha256, persistedJob.getString("manuscriptSha256"))
    assertEquals(uploadRef.replicationCodeSha256, persistedJob.getString("replicationCodeSha256"))
    assertEquals(consentRef.canonicalConsentDigestSha256, persistedJob.getString("consentDigestAtApproval"))
    assertTrue((persistedJob.getString("idempotencyKey") ?: "").length >= 8)

    // 4. Real Android repository PRIVATE_OBJECT_STORE streaming upload writes blobs, upload_sessions receipt, and upload metadata
    val objectUploadRef = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createManuscriptUpload(
        manuscriptText = manuscriptText,
        replicationCodeText = codeText,
        storageMode = UploadStorageMode.PRIVATE_OBJECT_STORE,
        expectedUserId = uid
      )
    }
    assertEquals(UploadStorageMode.PRIVATE_OBJECT_STORE, objectUploadRef.storageMode)
    assertTrue(objectUploadRef.uploadSessionId.isNotBlank())
    assertEquals(1L, objectUploadRef.manuscriptObjectGeneration)
    assertTrue(objectUploadRef.manuscriptObjectEtag.startsWith("etag_1_"))

    val persistedSession = withTimeout(DEFAULT_TIMEOUT_MS) {
      firestore.collection("users").document(uid)
        .collection("upload_sessions").document(objectUploadRef.uploadSessionId)
        .get()
        .await()
    }
    assertTrue("Streaming upload must write upload_sessions completion receipt", persistedSession.exists())
    assertEquals("COMPLETED", persistedSession.getString("status"))
    assertEquals(objectUploadRef.manuscriptSha256, persistedSession.getString("sha256Hex"))

    // 5. Clinical mode consent + job requires CLINICAL_EVIDENCE_SCREENING purpose and clinical-privacy-v1 policy
    val clinicalConsentRef = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createConsentRecord(
        uploadRef = objectUploadRef,
        reviewMode = com.example.data.model.ReviewMode.CLINICAL_EVIDENCE_APPRAISAL,
        purpose = "CLINICAL_EVIDENCE_SCREENING",
        policyVersion = "clinical-privacy-v1",
        expectedUserId = uid
      )
    }
    assertEquals(com.example.data.model.ReviewMode.CLINICAL_EVIDENCE_APPRAISAL, clinicalConsentRef.reviewMode)
    val clinicalJobId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.enqueueAnalysisJob(
        uploadRef = objectUploadRef,
        consentRef = clinicalConsentRef,
        reviewMode = com.example.data.model.ReviewMode.CLINICAL_EVIDENCE_APPRAISAL,
        expectedUserId = uid
      )
    }
    assertTrue(clinicalJobId.isNotBlank())

    // 6. Legacy/broken job payload missing manuscriptUploadPath or consentRecordPath MUST be rejected by Firestore rules
    val missingPathsResult = runCatching {
      withTimeout(DEFAULT_TIMEOUT_MS) {
        val nowMs = System.currentTimeMillis()
        firestore.collection("users").document(uid)
          .collection("analysis_jobs").document("job_broken_legacy")
          .set(
            mapOf(
              "userId" to uid,
              "jobId" to "job_broken_legacy",
              "status" to "PENDING",
              "manuscriptSha256" to uploadRef.manuscriptSha256,
              "consentDigestAtApproval" to consentRef.canonicalConsentDigestSha256,
              "reviewMode" to "POST_PUBLICATION_APPRAISAL",
              "nonce" to ReviewRepository.generateSecureNonce(),
              "attemptCount" to 0,
              "createdAt" to com.google.firebase.Timestamp(java.util.Date(nowMs - 2000L)),
              "consentApprovedAt" to com.google.firebase.Timestamp(java.util.Date(nowMs - 3000L)),
              "expiresAt" to com.google.firebase.Timestamp(java.util.Date(nowMs + 30 * 60_000L))
            )
          )
          .await()
      }
    }
    assertTrue("Job missing manuscriptUploadPath & consentRecordPath must fail rules", missingPathsResult.isFailure)
    assertEquals(
      FirebaseFirestoreException.Code.PERMISSION_DENIED,
      missingPathsResult.exceptionOrNull()?.unwrapFirestoreException()?.code
    )
  }

  private companion object {
    const val ALICE_EMAIL = "alice@papercritic.org"
    const val BOB_EMAIL = "bob@papercritic.org"
    const val DEFAULT_TIMEOUT_MS = 15000L
    const val FLOW_TIMEOUT_MS = 10000L
  }
}

