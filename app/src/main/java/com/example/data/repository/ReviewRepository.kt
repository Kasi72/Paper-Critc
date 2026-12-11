package com.example.data.repository

import android.util.Log
import com.example.data.model.LedgerLoadState
import com.example.data.model.NarrativeSectionCodec
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFindingCodec
import com.example.data.model.ReviewMode
import com.example.data.model.ScoreStatus
import com.example.util.OperationType
import com.example.util.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.firestore
import com.google.firebase.firestore.snapshots
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await

private const val REPO_TAG = "ReviewRepository"
private const val FINDINGS_CHUNKS_COLLECTION = "findings_chunks"
private const val NARRATIVE_CHUNKS_COLLECTION = "narrative_chunks"
private const val MAX_HYDRATION_CONCURRENCY = 4

class ReviewRepository(
  private val db: FirebaseFirestore = Firebase.firestore,
  private val auth: FirebaseAuth = Firebase.auth
) {

  private fun requireUserId(expectedUserId: String? = null): String {
    val activeUid = auth.currentUser?.uid
      ?: throw IllegalStateException("User must be signed in to access Cloud Paper Reviews.")
    if (!expectedUserId.isNullOrBlank() && activeUid != expectedUserId) {
      throw SecurityException(
        "Active authenticated account ($activeUid) no longer matches operation owner ($expectedUserId); aborting cloud mutation."
      )
    }
    return activeUid
  }

  private suspend fun hydrateReviewChunks(review: PaperReview, ownerUid: String): PaperReview {
    if (review.id.isBlank()) return inspectInlineLedgerIntegrity(review)
    val docRef = db.collection("users").document(ownerUid).collection("reviews").document(review.id)
    var current = review

    // 1. Hydrate chunked findings ledger if present
    if (current.findingsChunkCount > 0) {
      val chunksSnap = docRef
        .collection(FINDINGS_CHUNKS_COLLECTION)
        .orderBy("chunkIndex", Query.Direction.ASCENDING)
        .get()
        .await()

      val orderedPayloads = chunksSnap.documents.mapNotNull { doc -> doc.getString("payload") }
      if (orderedPayloads.size < current.findingsChunkCount) {
        throw IncompleteLedgerException(
          "Incomplete findings ledger chunks for ${current.id}: found ${orderedPayloads.size}/${current.findingsChunkCount}."
        )
      }
      val reassembled = ReviewFindingCodec.reassembleAndVerify(
        chunks = orderedPayloads,
        expectedChecksumSha256 = current.findingsChecksum
      ).getOrElse { err ->
        throw CorruptLedgerException("Corrupt findings ledger for ${current.id}: ${err.message}", err)
      }
      current = current.copy(structuredFindingsJson = reassembled)
    } else {
      current = inspectInlineLedgerIntegrity(current)
    }

    // 2. Hydrate lossless narrative section chunks if present (P1-05)
    if (current.narrativeChunkCount > 0) {
      val narrativeSnap = docRef
        .collection(NARRATIVE_CHUNKS_COLLECTION)
        .orderBy("chunkIndex", Query.Direction.ASCENDING)
        .get()
        .await()

      val orderedNarratives = narrativeSnap.documents.mapNotNull { doc -> doc.getString("payload") }
      if (orderedNarratives.size < current.narrativeChunkCount) {
        throw IncompleteLedgerException(
          "Incomplete narrative chunks for ${current.id}: found ${orderedNarratives.size}/${current.narrativeChunkCount}."
        )
      }
      current = NarrativeSectionCodec.reassembleAndApply(
        review = current,
        chunks = orderedNarratives,
        expectedChecksumSha256 = current.narrativeChecksum
      ).getOrElse { err ->
        throw CorruptLedgerException("Corrupt narrative chunks for ${current.id}: ${err.message}", err)
      }
    }

    return current
  }

  private suspend fun writeDocumentWithLosslessChunks(
    docRef: DocumentReference,
    review: PaperReview,
    uid: String,
    createdAtValue: Any,
    updatedAtValue: Any,
    cleanupPreviousChunks: Boolean
  ) {
    // Validate & package structured findings (both inline AND chunked validated inside packageForCloud)
    val packagedFindings = ReviewFindingCodec.packageForCloud(review.structuredFindingsJson)
    if (packagedFindings.chunks.isNotEmpty()) {
      val verifiedJson = ReviewFindingCodec.reassembleAndVerify(
        chunks = packagedFindings.chunks,
        expectedChecksumSha256 = packagedFindings.checksumSha256
      ).getOrThrow()
      val originalDecoded = ReviewFindingCodec.decodeResult(review.structuredFindingsJson).getOrThrow()
      val verifiedDecoded = ReviewFindingCodec.decodeResult(verifiedJson).getOrThrow()
      if (originalDecoded.size != verifiedDecoded.size ||
        originalDecoded.map { it.id } != verifiedDecoded.map { it.id }
      ) {
        throw IllegalStateException(
          "Pre-commit lossless findings chunk verification failed: count/IDs diverged (${originalDecoded.size} vs ${verifiedDecoded.size})."
        )
      }
    }

    // Package overflowed long narrative sections losslessly into narrative_chunks (P1-05)
    val packagedNarratives = NarrativeSectionCodec.packageOverflowNarratives(review)
    if (packagedNarratives.chunks.isNotEmpty()) {
      NarrativeSectionCodec.reassembleAndApply(
        review = review,
        chunks = packagedNarratives.chunks,
        expectedChecksumSha256 = packagedNarratives.checksumSha256
      ).getOrThrow()
    }

    val normalizedStatus = review.validationStatus.uppercase(Locale.US)
    val clientVerdict = normalizeVerdict(review.verdict, review.resolvedReviewMode())
    val incomingRubric = review.toRubric()
    val clientIsNotAssessed = clientVerdict == "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT" ||
      incomingRubric.scoreStatus == ScoreStatus.NOT_ASSESSED.name
    val clientIsExplicitScreeningOnly = !clientIsNotAssessed &&
      incomingRubric.scoreStatus == ScoreStatus.SCREENING_SIGNAL.name &&
      !incomingRubric.isAssessed
    val clientScoreStatus = when {
      clientIsNotAssessed -> ScoreStatus.NOT_ASSESSED.name
      clientIsExplicitScreeningOnly -> ScoreStatus.SCREENING_SIGNAL.name
      else -> ScoreStatus.CLIENT_DRAFT.name
    }
    val preserveClientProvisionalScores = clientScoreStatus == ScoreStatus.CLIENT_DRAFT.name && incomingRubric.isAssessed
    val provisionalComposite = if (preserveClientProvisionalScores) {
      incomingRubric.overallCredibilityScore.coerceIn(10, 100)
    } else {
      0
    }
    val resolvedProvenanceJson = if (preserveClientProvisionalScores) {
      buildClientDraftScoreProvenanceJson(review)
    } else {
      review.scoreProvenanceJson.trim().take(4000)
    }
    val clientSafeReview = review.copy(
      validationStatus = if (normalizedStatus in setOf("VERIFIED", "ADJUDICATED_WITH_CAVEATS", "AUTOMATED_SCREENING_ONLY", "PROVISIONAL_UNADJUDICATED") ||
        review.serverAttestationJson.isNotBlank()
      ) {
        "PROVISIONAL"
      } else {
        review.validationStatus
      },
      serverAttestationJson = "",
      credibilityScore = provisionalComposite.toLong(),
      methodologyScore = if (preserveClientProvisionalScores) incomingRubric.methodology.coerceIn(1, 10) else 0,
      significanceScore = if (preserveClientProvisionalScores) incomingRubric.significance.coerceIn(1, 10) else 0,
      clarityScore = if (preserveClientProvisionalScores) incomingRubric.clarity.coerceIn(1, 10) else 0,
      originalityScore = if (preserveClientProvisionalScores) incomingRubric.originality.coerceIn(1, 10) else 0,
      mathRigorScore = if (preserveClientProvisionalScores) incomingRubric.mathematicalRigor.coerceIn(1, 10) else 0,
      reproducibilityScore = if (preserveClientProvisionalScores) incomingRubric.reproducibility.coerceIn(1, 10) else 0,
      scoreStatus = clientScoreStatus,
      scoreValue = null,
      compositeScore = null,
      scoreProvenanceJson = resolvedProvenanceJson
    )

    val payload = buildFirestorePayload(
      review = clientSafeReview,
      uid = uid,
      createdAtValue = createdAtValue,
      updatedAtValue = updatedAtValue,
      packagedLedger = packagedFindings,
      packagedNarratives = packagedNarratives
    )

    // P1-02: NEVER swallow enumeration errors during stale-chunk cleanup!
    val existingFindingChunkRefs = if (cleanupPreviousChunks) {
      docRef.collection(FINDINGS_CHUNKS_COLLECTION).get().await().documents.map { it.reference }
    } else {
      emptyList()
    }
    val existingNarrativeChunkRefs = if (cleanupPreviousChunks) {
      docRef.collection(NARRATIVE_CHUNKS_COLLECTION).get().await().documents.map { it.reference }
    } else {
      emptyList()
    }

    val batch = db.batch()
    batch.set(docRef, payload)

    existingFindingChunkRefs.forEach { oldRef ->
      val idx = oldRef.id.removePrefix("chunk_").toIntOrNull()
      if (idx == null || idx >= packagedFindings.chunks.size) {
        batch.delete(oldRef)
      }
    }
    existingNarrativeChunkRefs.forEach { oldRef ->
      val idx = oldRef.id.removePrefix("chunk_").toIntOrNull()
      if (idx == null || idx >= packagedNarratives.chunks.size) {
        batch.delete(oldRef)
      }
    }

    packagedFindings.chunks.forEachIndexed { index, chunkPayload ->
      val chunkRef = docRef.collection(FINDINGS_CHUNKS_COLLECTION).document("chunk_$index")
      batch.set(
        chunkRef,
        mapOf(
          "userId" to uid,
          "chunkIndex" to index,
          "totalChunks" to packagedFindings.chunks.size,
          "payload" to chunkPayload,
          "checksum" to ReviewFindingCodec.sha256Hex(chunkPayload)
        )
      )
    }

    packagedNarratives.chunks.forEachIndexed { index, chunkPayload ->
      val chunkRef = docRef.collection(NARRATIVE_CHUNKS_COLLECTION).document("chunk_$index")
      batch.set(
        chunkRef,
        mapOf(
          "userId" to uid,
          "chunkIndex" to index,
          "totalChunks" to packagedNarratives.chunks.size,
          "payload" to chunkPayload,
          "checksum" to ReviewFindingCodec.sha256Hex(chunkPayload)
        )
      )
    }

    batch.commit().await()
  }

  fun observeReviews(userId: String = requireUserId()): Flow<List<PaperReview>> = flow {
    val path = "users/$userId/reviews"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("reviews")
        .whereEqualTo("userId", userId)
        .snapshots()
        .map { snapshot ->
          val rawReviews = snapshot.toObjects(
            PaperReview::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
          ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
          // Bounded-concurrency hydration so large archives never stall sequentially
          val semaphore = Semaphore(MAX_HYDRATION_CONCURRENCY)
          coroutineScope {
            rawReviews.map { review ->
              async {
                if (review.findingsChunkCount > 0 || review.narrativeChunkCount > 0) {
                  semaphore.withPermit {
                    try {
                      hydrateReviewChunks(review, userId)
                    } catch (e: CancellationException) {
                      throw e
                    } catch (e: Throwable) {
                      Log.w(REPO_TAG, "Failed to hydrate chunks for ${review.id}", e)
                      applyHydrationFailureState(review, e)
                    }
                  }
                } else {
                  inspectInlineLedgerIntegrity(review)
                }
              }
            }.awaitAll()
          }
        }
        .catch { error ->
          val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == userId) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  /**
   * Explicitly retries chunk hydration on demand for a review whose evidence ledger was
   * temporarily unavailable during archive observation.
   */
  suspend fun retryHydrateReview(review: PaperReview, expectedUserId: String): Result<PaperReview> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    return try {
      Result.success(hydrateReviewChunks(review, uid))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  suspend fun getUserReviews(expectedUserId: String? = null): Result<List<PaperReview>> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    val path = "users/$uid/reviews"
    return try {
      val snapshot = db.collection("users")
        .document(uid)
        .collection("reviews")
        .whereEqualTo("userId", uid)
        .get()
        .await()
      val rawReviews = snapshot.toObjects(
        PaperReview::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
      ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
      val semaphore = Semaphore(MAX_HYDRATION_CONCURRENCY)
      val reviews = coroutineScope {
        rawReviews.map { review ->
          async {
            if (review.findingsChunkCount > 0 || review.narrativeChunkCount > 0) {
              semaphore.withPermit {
                try {
                  hydrateReviewChunks(review, uid)
                } catch (e: CancellationException) {
                  throw e
                } catch (e: Throwable) {
                  applyHydrationFailureState(review, e)
                }
              }
            } else {
              inspectInlineLedgerIntegrity(review)
            }
          }
        }.awaitAll()
      }
      Result.success(reviews)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, path)
      Result.failure(e)
    }
  }

  suspend fun getReviewById(reviewId: String, ownerUserId: String? = null): Result<PaperReview> {
    val resolvedOwner = try {
      requireUserId(ownerUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    val docRef = db.collection("users").document(resolvedOwner).collection("reviews").document(reviewId)
    return try {
      val snapshot = docRef.get().await()
      val review = snapshot.toObject(
        PaperReview::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
      ) ?: throw IllegalStateException("Review document $reviewId not found")
      val hydrated = if (review.findingsChunkCount > 0 || review.narrativeChunkCount > 0) {
        hydrateReviewChunks(review, resolvedOwner)
      } else {
        inspectInlineLedgerIntegrity(review)
      }
      Result.success(hydrated)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      Result.failure(e)
    }
  }

  suspend fun createReview(review: PaperReview, expectedUserId: String? = null): Result<String> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    val docRef = db.collection("users").document(uid).collection("reviews").document()
    return try {
      writeDocumentWithLosslessChunks(
        docRef = docRef,
        review = review,
        uid = uid,
        createdAtValue = FieldValue.serverTimestamp(),
        updatedAtValue = FieldValue.serverTimestamp(),
        cleanupPreviousChunks = false
      )
      Result.success(docRef.id)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      Result.failure(e)
    }
  }

  suspend fun updateReview(review: PaperReview, expectedUserId: String? = null): Result<Unit> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    if (review.id.isBlank()) {
      return Result.failure(IllegalArgumentException("Review ID must not be blank for update"))
    }
    val existingCreatedAt = review.createdAt
      ?: return Result.failure(IllegalArgumentException("Review createdAt must not be null for update"))
    val docRef = db.collection("users").document(uid).collection("reviews").document(review.id)
    return try {
      writeDocumentWithLosslessChunks(
        docRef = docRef,
        review = review,
        uid = uid,
        createdAtValue = existingCreatedAt,
        updatedAtValue = FieldValue.serverTimestamp(),
        cleanupPreviousChunks = true
      )
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      Result.failure(e)
    }
  }

  /**
   * Field-level partial update for bookmark state with explicit account-ownership enforcement
   * so concurrent edits never clobber notes and account switches never target another account.
   */
  suspend fun updateBookmark(
    reviewId: String,
    bookmarked: Boolean,
    expectedUserId: String? = null
  ): Result<Unit> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    if (reviewId.isBlank()) {
      return Result.failure(IllegalArgumentException("Review ID must not be blank for bookmark update"))
    }
    val docRef = db.collection("users").document(uid).collection("reviews").document(reviewId)
    return try {
      docRef.update(buildBookmarkPatchPayload(bookmarked)).await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      Result.failure(e)
    }
  }

  /**
   * Field-level partial update for personalNotes with explicit account-ownership enforcement.
   */
  suspend fun updatePersonalNotes(
    reviewId: String,
    notes: String,
    expectedUserId: String? = null
  ): Result<Unit> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    if (reviewId.isBlank()) {
      return Result.failure(IllegalArgumentException("Review ID must not be blank for notes update"))
    }
    val docRef = db.collection("users").document(uid).collection("reviews").document(reviewId)
    return try {
      docRef.update(buildPersonalNotesPatchPayload(notes)).await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      Result.failure(e)
    }
  }

  /**
   * Field-level partial update for [rebuttalsJson] under strict Firestore allowlist rules.
   */
  suspend fun updateRebuttals(
    reviewId: String,
    rebuttalsJson: String,
    expectedUserId: String? = null
  ): Result<Unit> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    if (reviewId.isBlank()) {
      return Result.failure(IllegalArgumentException("Review ID must not be blank for rebuttal update"))
    }
    val trimmed = rebuttalsJson.trim()
    require(trimmed.length <= 60_000 && (trimmed.isEmpty() || (trimmed.startsWith("[") && trimmed.endsWith("]")))) {
      "rebuttalsJson must be a valid JSON array <= 60KB."
    }
    val docRef = db.collection("users").document(uid).collection("reviews").document(reviewId)
    return try {
      docRef.update(buildRebuttalsPatchPayload(trimmed)).await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      Result.failure(e)
    }
  }

  fun observeAnalysisJob(
    jobId: String,
    expectedUserId: String? = null
  ): Flow<AnalysisJobSnapshot?> = flow {
    val uid = requireUserId(expectedUserId)
    val docRef = db.collection("users").document(uid).collection("analysis_jobs").document(jobId)
    emitAll(
      docRef.snapshots()
        .map { snap ->
          if (!snap.exists()) null
          else AnalysisJobSnapshot(
            jobId = snap.id,
            status = snap.getString("status").orEmpty(),
            attemptCount = snap.getLong("attemptCount")?.toInt() ?: 0,
            reviewId = snap.getString("reviewId").orEmpty(),
            errorCode = snap.getString("errorCode").orEmpty(),
            errorMessage = snap.getString("errorMessage").orEmpty(),
            reviewMode = ReviewMode.fromNameOrDefault(snap.getString("reviewMode")),
            manuscriptSha256 = snap.getString("manuscriptSha256").orEmpty(),
            supplementSha256 = snap.getString("supplementSha256").orEmpty(),
            updatedAtMs = snap.getTimestamp("leaseExpiresAt")?.toDate()?.time
              ?: snap.getTimestamp("createdAt")?.toDate()?.time ?: 0L
          )
        }
        .catch { error ->
          if (error is CancellationException) throw error
          val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
          }
          throw error
        }
    )
  }

  fun observeRedactedAdjudications(
    reviewId: String,
    expectedUserId: String? = null
  ): Flow<List<RedactedAdjudicationSummary>> = flow {
    val uid = requireUserId(expectedUserId)
    if (reviewId.isBlank()) {
      emit(emptyList())
      return@flow
    }
    val colRef = db.collection("users").document(uid)
      .collection("reviews").document(reviewId)
      .collection("redacted_adjudications")
    emitAll(
      colRef.snapshots()
        .map { snap ->
          snap.documents.map { doc ->
            RedactedAdjudicationSummary(
              adjudicationId = doc.id,
              status = doc.getString("status").orEmpty(),
              promotedEvidenceState = doc.getString("promotedEvidenceState").orEmpty(),
              revisionVersion = doc.getLong("revisionVersion")?.toInt() ?: 1,
              primaryReviewerPseudonym = doc.getString("primaryReviewerPseudonym").orEmpty(),
              secondaryReviewerPseudonym = doc.getString("secondaryReviewerPseudonym").orEmpty(),
              redactedRationale = doc.getString("redactedRationale").orEmpty(),
              attestationHash = doc.getString("attestationSha256").orEmpty(),
              recordedAtMs = doc.getTimestamp("recordedAt")?.toDate()?.time ?: 0L
            )
          }.sortedByDescending { it.revisionVersion }
        }
        .catch { error ->
          if (error is CancellationException) throw error
          Log.w(REPO_TAG, "Failed to observe redacted_adjudications for $reviewId", error)
          emit(emptyList())
        }
    )
  }

  fun observeAdjudicationAuditEvents(
    expectedUserId: String? = null
  ): Flow<List<AdjudicationAuditEventItem>> = flow {
    val uid = requireUserId(expectedUserId)
    val colRef = db.collection("users").document(uid).collection("adjudication_audit_events")
    emitAll(
      colRef.orderBy("createdAt", Query.Direction.DESCENDING)
        .limit(40)
        .snapshots()
        .map { snap ->
          snap.documents.map { doc ->
            AdjudicationAuditEventItem(
              eventId = doc.id,
              eventType = doc.getString("eventType").orEmpty(),
              reviewId = doc.getString("reviewId").orEmpty(),
              findingId = doc.getString("findingId").orEmpty(),
              outcome = doc.getString("outcome").orEmpty(),
              detail = doc.getString("redactedSummary").orEmpty()
                .ifBlank { doc.getString("detail").orEmpty() },
              timestampMs = doc.getTimestamp("createdAt")?.toDate()?.time ?: 0L
            )
          }
        }
        .catch { error ->
          if (error is CancellationException) throw error
          Log.w(REPO_TAG, "Failed to observe adjudication_audit_events for $uid", error)
          emit(emptyList())
        }
    )
  }

  /**
   * Fail-Visible Recursive Deletion:
   * - Enumerates ALL child chunks (`findings_chunks` and `narrative_chunks`) WITHOUT swallowing
   *   errors. If enumeration fails, nothing is deleted.
   * - For all supported records (<= 499 child docs; current rules cap chunks at 64 + 64 = 128),
   *   deletes ALL children + parent in ONE truly atomic Firestore WriteBatch.
   * - For extraordinary legacy records exceeding 499 children, marks the parent with a resumable
   *   `pendingDeletion` tombstone before multi-batch cleanup so partial failures stay resumable.
   */
  suspend fun deleteReview(reviewId: String, expectedUserId: String? = null): Result<Unit> {
    val uid = try {
      requireUserId(expectedUserId)
    } catch (e: Exception) {
      return Result.failure(e)
    }
    if (reviewId.isBlank()) {
      return Result.failure(IllegalArgumentException("Review ID must not be blank for delete"))
    }
    val docRef = db.collection("users").document(uid).collection("reviews").document(reviewId)
    return deleteReviewAtomically(
      enumerateFindingsChunks = {
        docRef.collection(FINDINGS_CHUNKS_COLLECTION).get().await().documents.map { it.reference }
      },
      enumerateNarrativeChunks = {
        docRef.collection(NARRATIVE_CHUNKS_COLLECTION).get().await().documents.map { it.reference }
      },
      markPendingDeletion = {
        // Resumable tombstone marker ONLY invoked for legacy records > 499 child chunks
        docRef.update(
          mapOf(
            "validationStatus" to "REQUIRES_REANALYSIS",
            "updatedAt" to FieldValue.serverTimestamp()
          )
        ).await()
      },
      commitDeleteRefs = { childRefs ->
        if (childRefs.size <= MAX_SINGLE_BATCH_CHILD_DELETES) {
          // True single-batch atomic deletion of all children + parent (all supported records <= 128 chunks)
          val batch = db.batch()
          childRefs.forEach { batch.delete(it) }
          batch.delete(docRef)
          batch.commit().await()
        } else {
          // Resumable multi-batch cleanup for oversized legacy records (> 499 children)
          val chunkedChildren = childRefs.chunked(450)
          chunkedChildren.forEachIndexed { idx, group ->
            val batch = db.batch()
            group.forEach { batch.delete(it) }
            if (idx == chunkedChildren.lastIndex) {
              batch.delete(docRef)
            }
            batch.commit().await()
          }
        }
      },
      onError = { e -> handleFirestoreError(e, OperationType.DELETE, docRef.path) }
    )
  }

  class IncompleteLedgerException(message: String) : IllegalStateException(message)
  class CorruptLedgerException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

  companion object {
    private val POST_PUB_VERDICTS = setOf(
      "HIGH_CREDIBILITY", "SOUND_WITH_CAVEATS", "REQUIRES_CORRECTION", "MAJOR_CONCERNS", "LOW_CREDIBILITY",
      "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT", "PROVISIONAL_APPRAISAL", "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN"
    )
    private val JOURNAL_VERDICTS = setOf(
      "ACCEPT", "MINOR_REVISION", "MINOR_REVISION_WITH_CAVEATS", "MAJOR_REVISION", "REJECT_AND_RESUBMIT", "REJECT",
      "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT", "PROVISIONAL_APPRAISAL", "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN"
    )
    private val CLINICAL_VERDICTS = setOf(
      "HIGH_CERTAINTY", "MODERATE_CERTAINTY", "LOW_CERTAINTY", "VERY_LOW_CERTAINTY",
      "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT", "PROVISIONAL_APPRAISAL", "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN"
    )

    private val ALLOWED_VALIDATION_STATUSES = setOf(
      "VERIFIED", "ADJUDICATED_WITH_CAVEATS", "AUTOMATED_SCREENING_ONLY",
      "PROVISIONAL_UNADJUDICATED", "PARTIALLY_VALIDATED", "PROVISIONAL",
      "UNVERIFIED", "LEGACY_UNVALIDATED", "REQUIRES_REANALYSIS"
    )

    internal fun verifyExpectedAccountOrThrow(activeUid: String?, expectedUid: String?): String {
      val cleanActive = activeUid?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("User must be signed in to access Cloud Paper Reviews.")
      if (!expectedUid.isNullOrBlank() && cleanActive != expectedUid) {
        throw SecurityException(
          "Account mismatch: active account ($cleanActive) != expected account ($expectedUid)."
        )
      }
      return cleanActive
    }

    /**
     * Inspects inline `structuredFindingsJson` on non-chunked reviews so corrupt JSON is marked
     * [LedgerLoadState.CORRUPT] and NEVER presented as `VERIFIED`.
     */
    internal fun inspectInlineLedgerIntegrity(review: PaperReview): PaperReview {
      if (review.structuredFindingsJson.isBlank()) {
        return review.copy(ledgerLoadState = LedgerLoadState.COMPLETE)
      }
      val decoded = ReviewFindingCodec.decodeResult(review.structuredFindingsJson)
      return if (decoded.isSuccess) {
        review.copy(ledgerLoadState = LedgerLoadState.COMPLETE)
      } else {
        review.copy(
          validationStatus = if (review.validationStatus == "VERIFIED") "REQUIRES_REANALYSIS" else review.validationStatus,
          ledgerLoadState = LedgerLoadState.CORRUPT
        )
      }
    }

    /**
     * P1-01: Explicitly transitions an unhydrated or corrupt review to a non-verified degraded
     * [LedgerLoadState] so the UI/PDF NEVER presents a review with missing evidence as `VERIFIED`.
     */
    internal fun applyHydrationFailureState(review: PaperReview, error: Throwable): PaperReview {
      val state = when (error) {
        is IncompleteLedgerException -> LedgerLoadState.INCOMPLETE
        is CorruptLedgerException -> LedgerLoadState.CORRUPT
        else -> LedgerLoadState.TEMPORARILY_UNAVAILABLE
      }
      val safeStatus = when {
        state == LedgerLoadState.CORRUPT -> "REQUIRES_REANALYSIS"
        review.validationStatus.equals("VERIFIED", ignoreCase = true) -> "PROVISIONAL"
        else -> review.validationStatus
      }
      return review.copy(
        validationStatus = safeStatus,
        ledgerLoadState = state
      )
    }

    internal const val MAX_SINGLE_BATCH_CHILD_DELETES = 499

    internal suspend fun <T> deleteReviewAtomically(
      enumerateFindingsChunks: suspend () -> List<T>,
      enumerateNarrativeChunks: suspend () -> List<T>,
      commitDeleteRefs: suspend (List<T>) -> Unit,
      markPendingDeletion: suspend () -> Unit = {},
      onError: (Exception) -> Unit = {}
    ): Result<Unit> = try {
      val findingRefs = enumerateFindingsChunks()
      val narrativeRefs = enumerateNarrativeChunks()
      val allChildren = findingRefs + narrativeRefs
      if (allChildren.size > MAX_SINGLE_BATCH_CHILD_DELETES) {
        markPendingDeletion()
      }
      commitDeleteRefs(allChildren)
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      onError(e)
      Result.failure(e)
    }

    internal fun buildBookmarkPatchPayload(
      bookmarked: Boolean,
      updatedAtValue: Any = FieldValue.serverTimestamp()
    ): Map<String, Any> = mapOf(
      "bookmarked" to bookmarked,
      "updatedAt" to updatedAtValue
    )

    internal fun buildPersonalNotesPatchPayload(
      notes: String,
      updatedAtValue: Any = FieldValue.serverTimestamp()
    ): Map<String, Any> = mapOf(
      "personalNotes" to notes.trim().take(5000),
      "updatedAt" to updatedAtValue
    )

    internal fun buildRebuttalsPatchPayload(
      rebuttalsJson: String,
      updatedAtValue: Any = FieldValue.serverTimestamp()
    ): Map<String, Any> = mapOf(
      "rebuttalsJson" to rebuttalsJson.trim().take(60_000),
      "updatedAt" to updatedAtValue
    )

    internal fun allowedVerdictsForMode(mode: ReviewMode): Set<String> = when (mode) {
      ReviewMode.POST_PUBLICATION_APPRAISAL -> POST_PUB_VERDICTS
      ReviewMode.JOURNAL_REFEREE -> JOURNAL_VERDICTS
      ReviewMode.CLINICAL_EVIDENCE_APPRAISAL -> CLINICAL_VERDICTS
    }

    internal fun normalizeVerdict(raw: String, mode: ReviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL): String {
      val upper = raw.trim().uppercase(Locale.US).replace(' ', '_').replace('-', '_')
      if (upper in allowedVerdictsForMode(mode)) return upper
      if (upper.contains("PROVISIONAL") && upper.contains("UNCERTAIN")) {
        return "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN"
      }
      if (upper.contains("PROVISIONAL")) {
        return "PROVISIONAL_APPRAISAL"
      }
      if (upper.contains("INSUFFICIENT_EVIDENCE")) {
        return "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
      }
      return when (mode) {
        ReviewMode.POST_PUBLICATION_APPRAISAL -> when {
          upper.contains("VERY_LOW") || upper == "REJECT" || upper.contains("LOW_CRED") -> "LOW_CREDIBILITY"
          upper.contains("LOW_CERT") || upper.contains("RESUBMIT") || upper.contains("MAJOR_CONCERN") -> "MAJOR_CONCERNS"
          upper.contains("CORRECTION") || upper.contains("ERRAT") || upper.contains("MAJOR") -> "REQUIRES_CORRECTION"
          upper.contains("HIGH") || upper == "ACCEPT" -> "HIGH_CREDIBILITY"
          else -> "SOUND_WITH_CAVEATS"
        }
        ReviewMode.CLINICAL_EVIDENCE_APPRAISAL -> when {
          upper.contains("VERY_LOW") || upper == "REJECT" || upper.contains("LOW_CRED") -> "VERY_LOW_CERTAINTY"
          upper.contains("LOW") || upper.contains("RESUBMIT") || upper.contains("MAJOR") || upper.contains("CORRECTION") -> "LOW_CERTAINTY"
          upper.contains("HIGH") || upper == "ACCEPT" -> "HIGH_CERTAINTY"
          else -> "MODERATE_CERTAINTY"
        }
        ReviewMode.JOURNAL_REFEREE -> when {
          upper.contains("VERY_LOW") || upper.contains("LOW_CRED") || upper == "REJECT" -> "REJECT"
          upper.contains("RESUBMIT") || upper.contains("MAJOR_CONCERN") -> "REJECT_AND_RESUBMIT"
          upper.contains("CORRECTION") || upper.contains("LOW_CERT") || upper.contains("MAJOR") -> "MAJOR_REVISION"
          upper.contains("MINOR") && upper.contains("CAVEAT") -> "MINOR_REVISION_WITH_CAVEATS"
          upper.contains("HIGH") || upper == "ACCEPT" -> "ACCEPT"
          else -> "MINOR_REVISION"
        }
      }
    }

    internal fun normalizeValidationStatus(raw: String): String {
      val upper = raw.trim().uppercase(Locale.US).replace(' ', '_')
      return if (upper in ALLOWED_VALIDATION_STATUSES) upper else "LEGACY_UNVALIDATED"
    }

    /**
     * Builds the complete, strictly self-consistent Firestore document payload:
     * - Supports unassessed `INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT` (0 scores) without inventing 50/100.
     * - Never truncates `structuredFindingsJson` or long narrative sections: overflows are stored
     *   losslessly in `findings_chunks` and `narrative_chunks` with SHA-256 verification.
     * - Never fabricates a default publication year ("2026") when year is absent/unverified.
     */
    internal fun buildFirestorePayload(
      review: PaperReview,
      uid: String,
      createdAtValue: Any,
      updatedAtValue: Any,
      packagedLedger: ReviewFindingCodec.LosslessLedgerPackage = ReviewFindingCodec.packageForCloud(review.structuredFindingsJson),
      packagedNarratives: NarrativeSectionCodec.LosslessNarrativePackage = NarrativeSectionCodec.packageOverflowNarratives(review)
    ): Map<String, Any?> {
      val resolvedMode = review.resolvedReviewMode()
      val rubric = review.toRubric()
      val candidateVerdict = normalizeVerdict(review.verdict, resolvedMode)
      val isUnassessed = !rubric.isAssessed
      val isNotAssessed = rubric.scoreStatus == ScoreStatus.NOT_ASSESSED.name ||
        candidateVerdict == "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
      val normalizedVerdict = when {
        rubric.scoreStatus == ScoreStatus.NOT_ASSESSED.name -> "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
        isNotAssessed -> {
          if (candidateVerdict == "PROVISIONAL_APPRAISAL" || candidateVerdict == "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN") {
            candidateVerdict
          } else {
            "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
          }
        }
        else -> candidateVerdict
      }
      val authoritativeComposite = if (isUnassessed) 0L else rubric.overallCredibilityScore.toLong().coerceIn(0L, 100L)
      val basePayload = mutableMapOf<String, Any?>(
        "userId" to uid,
        "title" to review.title.trim().take(500).ifEmpty { "Untitled Manuscript" },
        "authors" to review.authors.trim().take(500).ifEmpty { "Authors not verified" },
        "publicationYear" to review.publicationYear.trim().take(40),
        "venueOrCitation" to review.venueOrCitation.trim().take(500),
        "isEmpirical" to review.isEmpirical,
        "credibilityScore" to authoritativeComposite,
        "verdict" to normalizedVerdict,
        // Structured 6-axis rubric (0 if unassessed/screening signal, otherwise strictly 1..10)
        "methodologyScore" to if (isUnassessed) 0 else rubric.methodology.coerceIn(1, 10),
        "significanceScore" to if (isUnassessed) 0 else rubric.significance.coerceIn(1, 10),
        "clarityScore" to if (isUnassessed) 0 else rubric.clarity.coerceIn(1, 10),
        "originalityScore" to if (isUnassessed) 0 else rubric.originality.coerceIn(1, 10),
        "mathRigorScore" to if (isUnassessed) 0 else rubric.mathematicalRigor.coerceIn(1, 10),
        "reproducibilityScore" to if (isUnassessed) 0 else rubric.reproducibility.coerceIn(1, 10),
        "methodologyJustification" to review.methodologyJustification.trim().take(4000),
        "significanceJustification" to review.significanceJustification.trim().take(4000),
        "clarityJustification" to review.clarityJustification.trim().take(4000),
        "originalityJustification" to review.originalityJustification.trim().take(4000),
        "mathRigorJustification" to review.mathRigorJustification.trim().take(4000),
        "reproducibilityJustification" to review.reproducibilityJustification.trim().take(4000),
        // Separated confidence, mode, provenance & lossless chunked ledger/narrative metadata
        "refereeConfidence" to review.refereeConfidence.coerceIn(1, 5),
        "extractionConfidence" to review.extractionConfidence.coerceIn(1, 5),
        "reviewMode" to resolvedMode.name,
        "coverageDisclosure" to review.coverageDisclosure.trim().take(2000),
        "validationStatus" to normalizeValidationStatus(review.validationStatus),
        "structuredFindingsJson" to packagedLedger.inlineJson,
        "schemaVersion" to review.schemaVersion.coerceAtLeast(5),
        "findingsChunkCount" to packagedLedger.chunks.size,
        "findingsChecksum" to packagedLedger.checksumSha256,
        "narrativeChunkCount" to packagedNarratives.chunks.size,
        "narrativeChecksum" to packagedNarratives.checksumSha256,
        // Narrative dossier sections (full un-truncated copies preserved in narrative_chunks when exceeding inline limits)
        "abstractSummary" to review.abstractSummary.trim().take(5000).ifEmpty { "No abstract summary provided." },
        "researchQuestion" to review.researchQuestion.trim().take(3000).ifEmpty { "Not specified." },
        "keyMethodology" to review.keyMethodology.trim().take(4000).ifEmpty { "Not specified." },
        "coreContributions" to review.coreContributions.trim().take(6000).ifEmpty { "Not specified." },
        "redTeamCritique" to review.redTeamCritique.trim().take(12000).ifEmpty { "No red team critique recorded." },
        "blueTeamVerification" to review.blueTeamVerification.trim().take(10000).ifEmpty { "No verification notes recorded." },
        "mathAuditReport" to review.mathAuditReport.trim().take(8000),
        "codeAuditReport" to review.codeAuditReport.trim().take(8000),
        "editorNote" to review.editorNote.trim().take(8000).ifEmpty { "No editor note recorded." },
        "copyeditSuggestions" to review.copyeditSuggestions.trim().take(8000),
        "reviewerQuestions" to review.reviewerQuestions.trim().take(8000),
        "formattedDossier" to review.formattedDossier.trim().take(40000).ifEmpty { "Paper Critic Appraisal Dossier" },
        "bookmarked" to review.bookmarked,
        "personalNotes" to review.personalNotes.trim().take(5000),
        "createdAt" to createdAtValue,
        "updatedAt" to updatedAtValue,
        "serverAttestationJson" to review.serverAttestationJson.trim().take(4000),
        "refereeDecision" to review.refereeDecision.trim().take(64).ifBlank {
          if (isUnassessed) "INSUFFICIENT_EVIDENCE" else "PROVISIONAL_APPRAISAL"
        },
        "analysisManifestJson" to review.analysisManifestJson.trim().take(8000).ifBlank { "{}" },
        "abstentionSummaryJson" to review.abstentionSummaryJson.trim().take(8000).ifBlank { "{}" },
        "readinessSummaryJson" to review.readinessSummaryJson.trim().take(6000).ifBlank { "{}" },
        "auditLogJson" to review.auditLogJson.trim().take(24000).ifBlank { "[]" },
        "auditCommitment" to review.auditCommitment.trim().take(128),
        "refereeCoverageJson" to review.refereeCoverageJson.trim().take(4000).ifBlank { "{}" }
      )
      if (isUnassessed) {
        val resolvedScoreStatus = if (normalizedVerdict == "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT") {
          ScoreStatus.NOT_ASSESSED.name
        } else {
          ScoreStatus.SCREENING_SIGNAL.name
        }
        basePayload["scoreStatus"] = resolvedScoreStatus
        basePayload["scoreValue"] = null
        basePayload["compositeScore"] = null
        if (review.scoreProvenanceJson.isNotBlank()) {
          basePayload["scoreProvenanceJson"] = review.scoreProvenanceJson.trim().take(4000)
        }
      } else {
        val isCalibrated = rubric.scoreStatus == ScoreStatus.EXPERT_CALIBRATED.name &&
          review.serverAttestationJson.isNotBlank()
        val resolvedAssessedStatus = if (isCalibrated) {
          ScoreStatus.EXPERT_CALIBRATED.name
        } else {
          ScoreStatus.CLIENT_DRAFT.name
        }
        basePayload["scoreStatus"] = resolvedAssessedStatus
        basePayload["scoreValue"] = if (isCalibrated) authoritativeComposite.toInt() else null
        basePayload["compositeScore"] = if (isCalibrated) authoritativeComposite.toInt() else null
        if (!isCalibrated) {
          basePayload["scoreProvenanceJson"] = buildClientDraftScoreProvenanceJson(review)
        } else if (review.scoreProvenanceJson.isNotBlank()) {
          basePayload["scoreProvenanceJson"] = review.scoreProvenanceJson.trim().take(4000)
        }
      }
      if (review.engineManifestJson.isNotBlank()) {
        basePayload["engineManifestJson"] = review.engineManifestJson.trim().take(8000)
      }
      if (review.engineManifestSha256.isNotBlank()) {
        basePayload["engineManifestSha256"] = review.engineManifestSha256.trim().lowercase(Locale.US)
      }
      if (review.medicalAuditDossierJson.isNotBlank()) {
        basePayload["medicalAuditDossierJson"] = review.medicalAuditDossierJson.trim().take(45000)
      }
      if (review.seniorClinicianSummary.isNotBlank()) {
        basePayload["seniorClinicianSummary"] = review.seniorClinicianSummary.trim().take(4000)
      }
      if (review.codeReproducibilityState.isNotBlank()) {
        basePayload["codeReproducibilityState"] = review.codeReproducibilityState.trim()
      }
      if (review.rebuttalsJson.isNotBlank()) {
        basePayload["rebuttalsJson"] = review.rebuttalsJson.trim().take(60_000)
      }
      if (review.supersedesReviewId.isNotBlank()) {
        basePayload["supersedesReviewId"] = review.supersedesReviewId.trim().take(128)
      }
      if (review.revisionNumber > 1 || review.supersedesReviewId.isNotBlank()) {
        basePayload["revisionNumber"] = review.revisionNumber.coerceIn(1, 100)
      }
      if (review.priorAttestationSha256.isNotBlank()) {
        basePayload["priorAttestationSha256"] = review.priorAttestationSha256.trim().lowercase(Locale.US)
      }
      if (review.lineageCommitment.isNotBlank()) {
        basePayload["lineageCommitment"] = review.lineageCommitment.trim().lowercase(Locale.US)
      }
      if (review.supplementFileName.isNotBlank()) {
        basePayload["supplementFileName"] = review.supplementFileName.trim().take(300)
      }
      if (review.supplementSha256.isNotBlank()) {
        basePayload["supplementSha256"] = review.supplementSha256.trim().lowercase(Locale.US)
      }
      return basePayload
    }

    fun sha256Hex(input: String): String = ReviewFindingCodec.sha256Hex(input)

    private fun escapeJsonString(raw: String): String = buildString(raw.length + 8) {
      for (ch in raw) {
        when (ch) {
          '\\' -> append("\\\\")
          '"' -> append("\\\"")
          '\n' -> append("\\n")
          '\r' -> append("\\r")
          '\t' -> append("\\t")
          else -> if (ch.code < 0x20) append("\\u%04x".format(Locale.US, ch.code)) else append(ch)
        }
      }
    }

    private fun extractJsonStringField(json: String, field: String): String? {
      val regex = Regex("\"${Regex.escape(field)}\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
      val match = regex.find(json) ?: return null
      return match.groupValues[1]
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")
        .trim()
    }

    /**
     * Constructs or validates the cryptographic score provenance JSON required by `firestore.rules`
     * for every client-written `CLIENT_DRAFT` scorecard (`serverVerified = false`).
     */
    fun buildClientDraftScoreProvenanceJson(review: PaperReview): String {
      val existing = review.scoreProvenanceJson.trim()
      val hex64 = Regex("^[0-9a-fA-F]{64}$")
      if (existing.startsWith("{") && existing.endsWith("}")) {
        val existingRoute = extractJsonStringField(existing, "providerRoute")
        val existingModel = extractJsonStringField(existing, "modelId")
        val existingPrompt = extractJsonStringField(existing, "promptVersion")
        val existingRespSha = extractJsonStringField(existing, "sourceResponseSha256")
        val existingEngineSha = extractJsonStringField(existing, "engineManifestSha256")
        val existingCommit = extractJsonStringField(existing, "sourceCommit") ?: "android-client-preview"
        if (existingRoute != null && existingRoute.length >= 2 &&
          existingModel != null && existingModel.length >= 2 &&
          existingPrompt != null && existingPrompt.length >= 2 &&
          existingRespSha != null && hex64.matches(existingRespSha) &&
          existingEngineSha != null && hex64.matches(existingEngineSha)
        ) {
          return buildString {
            append('{')
            append("\"schema\":\"paper_critic_score_provenance_v1\",")
            append("\"canonicalContractVersion\":\"paper-critic-result-contract-v1\",")
            append("\"scoreTier\":\"${ScoreStatus.CLIENT_DRAFT.name}\",")
            append("\"providerRoute\":\"${escapeJsonString(existingRoute.take(120))}\",")
            append("\"modelId\":\"${escapeJsonString(existingModel.take(120))}\",")
            append("\"promptVersion\":\"${escapeJsonString(existingPrompt.take(120))}\",")
            append("\"sourceResponseSha256\":\"${existingRespSha.lowercase(Locale.US)}\",")
            append("\"engineManifestSha256\":\"${existingEngineSha.lowercase(Locale.US)}\",")
            append("\"sourceCommit\":\"${escapeJsonString(existingCommit.take(64))}\",")
            append("\"serverVerified\":false")
            append('}')
          }.take(4000)
        }
      }

      var providerRoute = "AndroidClientPreview"
      var modelId = "client-preview-model"
      var promptVersion = "v8-client-preview"
      var sourceCommit = "unpinned-client-build"
      var manifestEngineSha = review.engineManifestSha256.trim().lowercase(Locale.US)

      if (review.analysisManifestJson.trim().startsWith("{")) {
        extractJsonStringField(review.analysisManifestJson, "providerRoute")
          ?.takeIf { it.length >= 2 }?.let { providerRoute = it.take(120) }
        extractJsonStringField(review.analysisManifestJson, "modelId")
          ?.takeIf { it.length >= 2 }?.let { modelId = it.take(120) }
        extractJsonStringField(review.analysisManifestJson, "promptVersion")
          ?.takeIf { it.length >= 2 }?.let { promptVersion = it.take(120) }
        extractJsonStringField(review.analysisManifestJson, "sourceCommit")
          ?.takeIf { it.isNotBlank() }?.let { sourceCommit = it.take(64) }
        if (!hex64.matches(manifestEngineSha)) {
          extractJsonStringField(review.analysisManifestJson, "engineManifestSha256")
            ?.lowercase(Locale.US)?.takeIf { hex64.matches(it) }?.let { manifestEngineSha = it }
        }
      }

      val resolvedEngineSha = if (hex64.matches(manifestEngineSha)) {
        manifestEngineSha
      } else {
        sha256Hex(
          review.engineManifestJson.ifBlank { "paper_critic_client_engine_manifest_v1|$providerRoute|$modelId|$promptVersion" }
        )
      }
      val sourceResponseSha = sha256Hex(
        listOf(
          review.title,
          review.verdict,
          review.credibilityScore.toString(),
          review.methodologyScore.toString(),
          review.significanceScore.toString(),
          review.clarityScore.toString(),
          review.originalityScore.toString(),
          review.mathRigorScore.toString(),
          review.reproducibilityScore.toString(),
          review.editorNote.take(2000)
        ).joinToString("|")
      )

      return buildString {
        append('{')
        append("\"schema\":\"paper_critic_score_provenance_v1\",")
        append("\"canonicalContractVersion\":\"paper-critic-result-contract-v1\",")
        append("\"scoreTier\":\"${ScoreStatus.CLIENT_DRAFT.name}\",")
        append("\"providerRoute\":\"${escapeJsonString(providerRoute)}\",")
        append("\"modelId\":\"${escapeJsonString(modelId)}\",")
        append("\"promptVersion\":\"${escapeJsonString(promptVersion)}\",")
        append("\"sourceResponseSha256\":\"$sourceResponseSha\",")
        append("\"engineManifestSha256\":\"$resolvedEngineSha\",")
        append("\"sourceCommit\":\"${escapeJsonString(sourceCommit)}\",")
        append("\"serverVerified\":false")
        append('}')
      }.take(4000)
    }

    /**
     * Canonical consent serialization format (`paper_critic_consent_v1`).
     * Mode-bound and operation-bound: includes `reviewMode` and `purpose` so consent granted
     * for one appraisal mode cannot be replayed for another mode.
     * Matches backend `functions/src/consentVerifier.js#buildCanonicalConsentPayload` byte-for-byte.
     */
    fun buildCanonicalConsentPayload(
      userId: String,
      uploadId: String,
      manuscriptUploadPath: String,
      manuscriptSha256: String,
      replicationCodeSha256: String = "",
      pdfVisionDigestSha256: String = "",
      reviewMode: ReviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
      purpose: String,
      providerRoute: String,
      modelId: String,
      policyVersion: String,
      termsVersion: String,
      approvedAtMs: Long,
      supplementSha256: String = ""
    ): String {
      val cleanSuppSha = supplementSha256.trim().lowercase(Locale.US)
      val baseLines = mutableListOf(
        if (cleanSuppSha.isEmpty()) "paper_critic_consent_v1" else "paper_critic_consent_v2",
        "userId=${userId.trim()}",
        "uploadId=${uploadId.trim()}",
        "manuscriptUploadPath=${manuscriptUploadPath.trim()}",
        "manuscriptSha256=${manuscriptSha256.trim().lowercase(Locale.US)}",
        "replicationCodeSha256=${replicationCodeSha256.trim().lowercase(Locale.US)}",
        "pdfVisionDigestSha256=${pdfVisionDigestSha256.trim().lowercase(Locale.US)}",
        "reviewMode=${reviewMode.name}",
        "purpose=${purpose.trim()}",
        "providerRoute=${providerRoute.trim()}",
        "modelId=${modelId.trim()}",
        "policyVersion=${policyVersion.trim()}",
        "termsVersion=${termsVersion.trim()}",
        "approvedAtMs=$approvedAtMs"
      )
      if (cleanSuppSha.isNotEmpty()) {
        baseLines.add("supplementSha256=$cleanSuppSha")
      }
      return baseLines.joinToString("\n")
    }

    fun computeCanonicalConsentDigest(
      userId: String,
      uploadId: String,
      manuscriptUploadPath: String,
      manuscriptSha256: String,
      replicationCodeSha256: String = "",
      pdfVisionDigestSha256: String = "",
      reviewMode: ReviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
      purpose: String,
      providerRoute: String,
      modelId: String,
      policyVersion: String,
      termsVersion: String,
      approvedAtMs: Long,
      supplementSha256: String = ""
    ): String = ReviewFindingCodec.sha256Hex(
      buildCanonicalConsentPayload(
        userId = userId,
        uploadId = uploadId,
        manuscriptUploadPath = manuscriptUploadPath,
        manuscriptSha256 = manuscriptSha256,
        replicationCodeSha256 = replicationCodeSha256,
        pdfVisionDigestSha256 = pdfVisionDigestSha256,
        reviewMode = reviewMode,
        purpose = purpose,
        providerRoute = providerRoute,
        modelId = modelId,
        policyVersion = policyVersion,
        termsVersion = termsVersion,
        approvedAtMs = approvedAtMs,
        supplementSha256 = supplementSha256
      )
    )

    /**
     * Streams a UTF-8 `InputStream` in bounded chunks while computing its exact SHA-256 digest
     * and byte count in a single pass.
     */
    fun streamAndHashUtf8Chunks(
      inputStream: java.io.InputStream,
      maxChunkChars: Int = STREAM_CHUNK_CHARS,
      maxTotalBytes: Int = MAX_PRIVATE_OBJECT_MANUSCRIPT_BYTES
    ): StreamedArtifactDigest {
      val digest = java.security.MessageDigest.getInstance("SHA-256")
      val reader = java.io.BufferedReader(java.io.InputStreamReader(inputStream, Charsets.UTF_8))
      val chunks = mutableListOf<StreamedObjectChunk>()
      val buffer = CharArray(8192)
      val currentChunk = StringBuilder()
      var totalBytes = 0
      var chunkIndex = 0

      fun flushCurrentChunk() {
        if (currentChunk.isEmpty()) return
        val chunkStr = currentChunk.toString()
        val chunkBytes = chunkStr.toByteArray(Charsets.UTF_8)
        digest.update(chunkBytes)
        totalBytes += chunkBytes.size
        require(totalBytes <= maxTotalBytes) {
          "Streamed artifact exceeds maximum allowed byte size ($totalBytes > $maxTotalBytes)."
        }
        chunks.add(
          StreamedObjectChunk(
            chunkIndex = chunkIndex++,
            payloadUtf8 = chunkStr,
            byteSize = chunkBytes.size,
            chunkSha256Hex = ReviewFindingCodec.sha256Hex(chunkStr)
          )
        )
        currentChunk.setLength(0)
      }

      var readCount = reader.read(buffer)
      while (readCount != -1) {
        var offset = 0
        while (offset < readCount) {
          val spaceLeft = maxChunkChars - currentChunk.length
          val toCopy = minOf(spaceLeft, readCount - offset)
          currentChunk.append(buffer, offset, toCopy)
          offset += toCopy
          if (currentChunk.length >= maxChunkChars) {
            flushCurrentChunk()
          }
        }
        readCount = reader.read(buffer)
      }
      flushCurrentChunk()

      require(totalBytes >= 20) {
        "Streamed artifact must be at least 20 UTF-8 bytes."
      }
      val fullSha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
      return StreamedArtifactDigest(
        sha256Hex = fullSha256Hex,
        byteSize = totalBytes,
        chunks = chunks
      )
    }

    /**
     * Builds a rule-compliant `manuscript_uploads/{uploadId}` payload for either
     * `PRIVATE_OBJECT_STORE` (requires a verified [PrivateArtifactUploadReceipt] with server-resolved
     * `storageProfileId = "DEFAULT_PRIVATE_ARTIFACTS"`, `uploadSessionId`, `manuscriptObjectGeneration`,
     * and `manuscriptObjectEtag` — never accepts a client-controlled bucket or unverified digest)
     * or `INLINE_BOUNDED` (<= 64KB UTF-8).
     */
    internal fun buildManuscriptUploadPayload(
      uid: String,
      uploadId: String,
      storageMode: UploadStorageMode,
      declaredManuscriptSha256: String,
      manuscriptText: String = "",
      replicationCodeText: String = "",
      supplementText: String = "",
      declaredReplicationCodeSha256: String = "",
      declaredSupplementSha256: String = "",
      pdfVisionManifestJson: String = "",
      declaredPdfVisionDigestSha256: String = "",
      privateUploadReceipt: PrivateArtifactUploadReceipt? = null,
      artifactEncryptionMode: String = "CMEK_OR_GOOGLE_MANAGED_AES256",
      title: String = "",
      authors: String = "",
      publicationYear: String = "",
      venueOrCitation: String = "",
      createdAtValue: Any = FieldValue.serverTimestamp(),
      retentionDeleteAfter: Timestamp? = null
    ): Map<String, Any> {
      require(HEX64_REGEX.matches(declaredManuscriptSha256.trim())) {
        "declaredManuscriptSha256 must be 64-char hex."
      }
      val payload = mutableMapOf<String, Any>(
        "userId" to uid,
        "uploadId" to uploadId,
        "storageMode" to storageMode.name,
        "declaredManuscriptSha256" to declaredManuscriptSha256.trim().lowercase(Locale.US),
        "createdAt" to createdAtValue
      )
      when (storageMode) {
        UploadStorageMode.PRIVATE_OBJECT_STORE -> {
          val receipt = requireNotNull(privateUploadReceipt) {
            "PRIVATE_OBJECT_STORE requires a verified PrivateArtifactUploadReceipt from a completed streaming upload."
          }
          require(receipt.userId == uid && receipt.uploadId == uploadId) {
            "PrivateArtifactUploadReceipt userId/uploadId mismatch."
          }
          require(receipt.storageProfileId == DEFAULT_STORAGE_PROFILE_ID) {
            "storageProfileId must be '$DEFAULT_STORAGE_PROFILE_ID'."
          }
          require(receipt.sessionId.isNotBlank()) { "uploadSessionId must be non-blank." }
          require(
            receipt.artifactStoragePath.startsWith("private_artifacts/$uid/") &&
              !receipt.artifactStoragePath.contains("..")
          ) { "artifactStoragePath must be confined to private_artifacts/$uid/." }
          require(receipt.objectGeneration >= 1L) {
            "manuscriptObjectGeneration must be >= 1."
          }
          require(receipt.etag.trim().length in 16..128) {
            "manuscriptObjectEtag must be 16..128 characters."
          }
          require(receipt.byteSize in 20..MAX_PRIVATE_OBJECT_MANUSCRIPT_BYTES) {
            "manuscriptByteSize must be between 20 bytes and 20MB."
          }
          require(receipt.sha256Hex.equals(declaredManuscriptSha256.trim(), ignoreCase = true)) {
            "PrivateArtifactUploadReceipt sha256Hex does not match declaredManuscriptSha256."
          }
          payload["storageProfileId"] = DEFAULT_STORAGE_PROFILE_ID
          payload["uploadSessionId"] = receipt.sessionId.trim()
          payload["artifactStoragePath"] = receipt.artifactStoragePath.trim()
          payload["manuscriptObjectGeneration"] = receipt.objectGeneration
          payload["manuscriptObjectEtag"] = receipt.etag.trim()
          payload["artifactEncryptionMode"] = artifactEncryptionMode.trim()
          payload["manuscriptByteSize"] = receipt.byteSize
          if (receipt.codeStoragePath.isNotBlank()) {
            require(
              receipt.codeStoragePath.startsWith("private_artifacts/$uid/") &&
                !receipt.codeStoragePath.contains("..")
            ) { "codeStoragePath must be confined to private_artifacts/$uid/." }
            payload["codeStoragePath"] = receipt.codeStoragePath.trim()
            payload["codeObjectGeneration"] = receipt.codeObjectGeneration.coerceAtLeast(1L)
            payload["codeObjectEtag"] = receipt.codeObjectEtag.trim()
            payload["codeByteSize"] = receipt.codeByteSize.coerceIn(0, MAX_PRIVATE_OBJECT_CODE_BYTES)
          }
          if (receipt.supplementStoragePath.isNotBlank()) {
            require(
              receipt.supplementStoragePath.startsWith("private_artifacts/$uid/") &&
                !receipt.supplementStoragePath.contains("..")
            ) { "supplementStoragePath must be confined to private_artifacts/$uid/." }
            payload["supplementStoragePath"] = receipt.supplementStoragePath.trim()
            payload["supplementObjectGeneration"] = receipt.supplementObjectGeneration.coerceAtLeast(1L)
            payload["supplementObjectEtag"] = receipt.supplementObjectEtag.trim()
            payload["supplementByteSize"] = receipt.supplementByteSize.coerceIn(0, MAX_PRIVATE_OBJECT_SUPPLEMENT_BYTES)
          }
        }
        UploadStorageMode.INLINE_BOUNDED -> {
          val textBytes = manuscriptText.toByteArray(Charsets.UTF_8).size
          require(manuscriptText.length >= 20 && textBytes <= MAX_INLINE_MANUSCRIPT_BYTES) {
            "Inline manuscriptText must be 20 chars..64KB; use PRIVATE_OBJECT_STORE for larger manuscripts."
          }
          payload["manuscriptText"] = manuscriptText
          if (replicationCodeText.isNotEmpty()) {
            require(replicationCodeText.toByteArray(Charsets.UTF_8).size <= MAX_INLINE_CODE_BYTES) {
              "Inline replicationCodeText must be <= 32KB; use PRIVATE_OBJECT_STORE for larger code."
            }
            payload["replicationCodeText"] = replicationCodeText
          }
          if (supplementText.isNotEmpty()) {
            require(supplementText.toByteArray(Charsets.UTF_8).size <= MAX_INLINE_MANUSCRIPT_BYTES) {
              "Inline supplementText must be <= 64KB; use PRIVATE_OBJECT_STORE for larger supplements."
            }
            payload["supplementText"] = supplementText
          }
        }
      }
      if (declaredReplicationCodeSha256.isNotBlank()) {
        require(HEX64_REGEX.matches(declaredReplicationCodeSha256.trim())) {
          "declaredReplicationCodeSha256 must be 64-char hex."
        }
        payload["declaredReplicationCodeSha256"] = declaredReplicationCodeSha256.trim().lowercase(Locale.US)
      }
      if (declaredSupplementSha256.isNotBlank()) {
        require(HEX64_REGEX.matches(declaredSupplementSha256.trim())) {
          "declaredSupplementSha256 must be 64-char hex."
        }
        payload["declaredSupplementSha256"] = declaredSupplementSha256.trim().lowercase(Locale.US)
      }
      if (pdfVisionManifestJson.isNotBlank()) {
        require(pdfVisionManifestJson.length <= 40_000) { "pdfVisionManifestJson exceeds 40KB cap." }
        payload["pdfVisionManifestJson"] = pdfVisionManifestJson
      }
      if (declaredPdfVisionDigestSha256.isNotBlank()) {
        require(HEX64_REGEX.matches(declaredPdfVisionDigestSha256.trim())) {
          "declaredPdfVisionDigestSha256 must be 64-char hex."
        }
        payload["declaredPdfVisionDigestSha256"] = declaredPdfVisionDigestSha256.trim().lowercase(Locale.US)
      }
      if (title.isNotBlank()) payload["title"] = title.trim().take(500)
      if (authors.isNotBlank()) payload["authors"] = authors.trim().take(500)
      if (publicationYear.isNotBlank()) payload["publicationYear"] = publicationYear.trim().take(32)
      if (venueOrCitation.isNotBlank()) payload["venueOrCitation"] = venueOrCitation.trim().take(500)
      if (retentionDeleteAfter != null) payload["retentionDeleteAfter"] = retentionDeleteAfter
      return payload
    }

    /**
     * Builds a rule-compliant immutable `consent_records/{consentId}` payload bound to a
     * specific [ManuscriptUploadRef], [ReviewMode], and operation purpose, recomputable server-side.
     */
    internal fun buildConsentRecordPayload(
      uid: String,
      consentId: String,
      uploadRef: ManuscriptUploadRef,
      reviewMode: ReviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
      purpose: String,
      providerRoute: String,
      modelId: String,
      policyVersion: String,
      termsVersion: String,
      approvedAtMs: Long,
      approvedAt: Timestamp,
      createdAtValue: Any = FieldValue.serverTimestamp(),
      retentionDeleteAfter: Timestamp? = null
    ): Pair<Map<String, Any>, String> {
      require(uploadRef.userId == uid) { "Upload ref owner mismatch." }
      require(uploadRef.uploadPath == "users/$uid/manuscript_uploads/${uploadRef.uploadId}") {
        "Upload ref path mismatch."
      }
      if (reviewMode == ReviewMode.CLINICAL_EVIDENCE_APPRAISAL) {
        require(purpose.trim() == "CLINICAL_EVIDENCE_SCREENING" && policyVersion.trim() == "clinical-privacy-v1") {
          "CLINICAL_EVIDENCE_APPRAISAL requires purpose='CLINICAL_EVIDENCE_SCREENING' and policyVersion='clinical-privacy-v1'."
        }
      }
      val digest = computeCanonicalConsentDigest(
        userId = uid,
        uploadId = uploadRef.uploadId,
        manuscriptUploadPath = uploadRef.uploadPath,
        manuscriptSha256 = uploadRef.manuscriptSha256,
        replicationCodeSha256 = uploadRef.replicationCodeSha256,
        pdfVisionDigestSha256 = uploadRef.pdfVisionDigestSha256,
        reviewMode = reviewMode,
        purpose = purpose,
        providerRoute = providerRoute,
        modelId = modelId,
        policyVersion = policyVersion,
        termsVersion = termsVersion,
        approvedAtMs = approvedAtMs,
        supplementSha256 = uploadRef.supplementSha256
      )
      val payload = mutableMapOf<String, Any>(
        "userId" to uid,
        "consentId" to consentId,
        "uploadId" to uploadRef.uploadId,
        "manuscriptUploadPath" to uploadRef.uploadPath,
        "manuscriptSha256" to uploadRef.manuscriptSha256.lowercase(Locale.US),
        "reviewMode" to reviewMode.name,
        "purpose" to purpose.trim(),
        "providerRoute" to providerRoute.trim().take(120),
        "modelId" to modelId.trim().take(120),
        "policyVersion" to policyVersion.trim().take(64),
        "termsVersion" to termsVersion.trim().take(64),
        "approvedAtMs" to approvedAtMs,
        "approvedAt" to approvedAt,
        "canonicalConsentDigestSha256" to digest,
        "createdAt" to createdAtValue
      )
      if (uploadRef.manuscriptObjectGeneration > 0L) {
        payload["manuscriptObjectGeneration"] = uploadRef.manuscriptObjectGeneration
      }
      if (uploadRef.manuscriptObjectEtag.isNotBlank()) {
        payload["manuscriptObjectEtag"] = uploadRef.manuscriptObjectEtag
      }
      if (uploadRef.replicationCodeSha256.isNotBlank()) {
        payload["replicationCodeSha256"] = uploadRef.replicationCodeSha256.lowercase(Locale.US)
      }
      if (uploadRef.supplementSha256.isNotBlank()) {
        payload["supplementSha256"] = uploadRef.supplementSha256.lowercase(Locale.US)
      }
      if (uploadRef.pdfVisionDigestSha256.isNotBlank()) {
        payload["pdfVisionDigestSha256"] = uploadRef.pdfVisionDigestSha256.lowercase(Locale.US)
      }
      if (retentionDeleteAfter != null) {
        payload["retentionDeleteAfter"] = retentionDeleteAfter
      }
      return payload to digest
    }

    /**
     * Builds a hardened, rule-compliant `analysis_jobs/{jobId}` payload requiring typed
     * [ManuscriptUploadRef] and [ConsentRecordRef] so production Android jobs always satisfy
     * `firestore.rules` AND server-side digest + mode-bound canonical consent verification.
     */
    internal fun buildAnalysisJobPayload(
      uid: String,
      jobId: String,
      uploadRef: ManuscriptUploadRef,
      consentRef: ConsentRecordRef,
      reviewMode: ReviewMode,
      nonce: String,
      expiresAt: Timestamp,
      idempotencyKey: String? = null,
      revalidationOfReviewId: String? = null,
      createdAtValue: Any = FieldValue.serverTimestamp(),
      retentionDeleteAfter: Timestamp? = null
    ): Map<String, Any> {
      require(uploadRef.userId == uid) { "uploadRef.userId must match authenticated uid." }
      require(consentRef.userId == uid) { "consentRef.userId must match authenticated uid." }
      require(uploadRef.uploadPath == "users/$uid/manuscript_uploads/${uploadRef.uploadId}") {
        "uploadRef.uploadPath must be owner-scoped."
      }
      require(consentRef.consentRecordPath == "users/$uid/consent_records/${consentRef.consentId}") {
        "consentRef.consentRecordPath must be owner-scoped."
      }
      require(consentRef.manuscriptUploadPath == uploadRef.uploadPath) {
        "consentRef must be bound to the exact uploadRef.uploadPath."
      }
      require(consentRef.manuscriptSha256.equals(uploadRef.manuscriptSha256, ignoreCase = true)) {
        "consentRef.manuscriptSha256 must match uploadRef.manuscriptSha256."
      }
      require(consentRef.reviewMode == reviewMode) {
        "consentRef.reviewMode (${consentRef.reviewMode}) does not match requested job reviewMode ($reviewMode)."
      }
      if (reviewMode == ReviewMode.CLINICAL_EVIDENCE_APPRAISAL) {
        require(
          consentRef.purpose == "CLINICAL_EVIDENCE_SCREENING" &&
            consentRef.policyVersion == "clinical-privacy-v1"
        ) {
          "CLINICAL_EVIDENCE_APPRAISAL job requires a clinical-policy consent record."
        }
      }
      require(HEX64_REGEX.matches(uploadRef.manuscriptSha256.trim())) { "manuscriptSha256 must be 64-char hex." }
      require(HEX64_REGEX.matches(consentRef.canonicalConsentDigestSha256.trim())) {
        "consentDigestAtApproval must be 64-char hex."
      }
      require(NONCE_REGEX.matches(nonce.trim())) { "nonce must be 16-128 URL-safe characters." }

      val payload = mutableMapOf<String, Any>(
        "userId" to uid,
        "jobId" to jobId,
        "status" to "PENDING",
        "manuscriptSha256" to uploadRef.manuscriptSha256.trim().lowercase(Locale.US),
        "manuscriptUploadPath" to uploadRef.uploadPath,
        "consentRecordPath" to consentRef.consentRecordPath,
        "consentDigestAtApproval" to consentRef.canonicalConsentDigestSha256.trim().lowercase(Locale.US),
        "reviewMode" to reviewMode.name,
        "nonce" to nonce.trim(),
        "attemptCount" to 0,
        "createdAt" to createdAtValue,
        "consentApprovedAt" to Timestamp(java.util.Date(consentRef.approvedAtMs)),
        "expiresAt" to expiresAt
      )
      if (uploadRef.manuscriptObjectGeneration > 0L) {
        payload["manuscriptObjectGeneration"] = uploadRef.manuscriptObjectGeneration
      }
      if (uploadRef.manuscriptObjectEtag.isNotBlank()) {
        payload["manuscriptObjectEtag"] = uploadRef.manuscriptObjectEtag
      }
      if (uploadRef.replicationCodeSha256.isNotBlank()) {
        require(HEX64_REGEX.matches(uploadRef.replicationCodeSha256.trim())) {
          "replicationCodeSha256 must be 64-char hex."
        }
        payload["replicationCodeSha256"] = uploadRef.replicationCodeSha256.trim().lowercase(Locale.US)
      }
      if (uploadRef.supplementSha256.isNotBlank()) {
        require(HEX64_REGEX.matches(uploadRef.supplementSha256.trim())) {
          "supplementSha256 must be 64-char hex."
        }
        payload["supplementSha256"] = uploadRef.supplementSha256.trim().lowercase(Locale.US)
      }
      if (uploadRef.pdfVisionDigestSha256.isNotBlank()) {
        require(HEX64_REGEX.matches(uploadRef.pdfVisionDigestSha256.trim())) {
          "pdfVisionDigestSha256 must be 64-char hex."
        }
        payload["pdfVisionDigestSha256"] = uploadRef.pdfVisionDigestSha256.trim().lowercase(Locale.US)
      }
      if (!idempotencyKey.isNullOrBlank()) {
        payload["idempotencyKey"] = idempotencyKey.trim().take(128)
      }
      if (!revalidationOfReviewId.isNullOrBlank()) {
        payload["revalidationOfReviewId"] = revalidationOfReviewId.trim().take(128)
      }
      if (retentionDeleteAfter != null) {
        payload["retentionDeleteAfter"] = retentionDeleteAfter
      }
      return payload
    }

    const val DEFAULT_STORAGE_PROFILE_ID = "DEFAULT_PRIVATE_ARTIFACTS"
    private const val STREAM_CHUNK_CHARS = 32_768
    private const val MAX_INLINE_MANUSCRIPT_BYTES = 65_536
    private const val MAX_INLINE_CODE_BYTES = 32_768
    private const val MAX_PRIVATE_OBJECT_MANUSCRIPT_BYTES = 20_971_520
    private const val MAX_PRIVATE_OBJECT_CODE_BYTES = 5_242_880
    private const val MAX_PRIVATE_OBJECT_SUPPLEMENT_BYTES = 10_485_760
    private val HEX64_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val NONCE_REGEX = Regex("^[a-zA-Z0-9_\\-]{16,128}$")

    fun generateSecureNonce(): String {
      val bytes = ByteArray(24)
      java.security.SecureRandom().nextBytes(bytes)
      return bytes.joinToString("") { "%02x".format(it) }
    }
  }

  /**
   * Executes a real streaming private-artifact upload transaction:
   * - Streams `manuscriptStream` (and optional `replicationCodeStream`) in bounded 32KB chunks
   *   while computing the exact SHA-256 digest and byte count in a single pass.
   * - Persists the immutable owner-scoped private object chunks (`users/{uid}/private_object_blobs/{sessionId}_chunk_{i}`)
   *   and immutable completion receipt (`users/{uid}/upload_sessions/{sessionId}`) containing
   *   `storageProfileId = "DEFAULT_PRIVATE_ARTIFACTS"`, `objectGeneration`, `etag`, `byteSize`, and `sha256Hex`.
   * - Returns a verified [PrivateArtifactUploadReceipt] required to register a `PRIVATE_OBJECT_STORE`
   *   manuscript upload.
   */
  suspend fun streamPrivateArtifactUpload(
    uploadId: String,
    manuscriptStream: java.io.InputStream,
    replicationCodeStream: java.io.InputStream? = null,
    supplementStream: java.io.InputStream? = null,
    objectGeneration: Long = 1L,
    retentionDays: Long = 7L,
    expectedUserId: String? = null
  ): PrivateArtifactUploadReceipt {
    val uid = requireUserId(expectedUserId)
    require(objectGeneration >= 1L) { "objectGeneration must be >= 1." }
    val sessionId = "sess_${uploadId}_g$objectGeneration"
    val artifactStoragePath = "private_artifacts/$uid/$uploadId/manuscript_g$objectGeneration.txt"
    val streamedManuscript = streamAndHashUtf8Chunks(
      inputStream = manuscriptStream,
      maxTotalBytes = MAX_PRIVATE_OBJECT_MANUSCRIPT_BYTES
    )
    val manuscriptEtag = "etag_${objectGeneration}_${streamedManuscript.sha256Hex.take(32)}"

    var codeStoragePath = ""
    var codeObjectGeneration = 0L
    var codeObjectEtag = ""
    var codeByteSize = 0
    var codeSha256Hex = ""
    var codeChunks: List<StreamedObjectChunk> = emptyList()

    if (replicationCodeStream != null) {
      val streamedCode = streamAndHashUtf8Chunks(
        inputStream = replicationCodeStream,
        maxTotalBytes = MAX_PRIVATE_OBJECT_CODE_BYTES
      )
      codeStoragePath = "private_artifacts/$uid/$uploadId/replication_code_g$objectGeneration.py"
      codeObjectGeneration = objectGeneration
      codeObjectEtag = "etag_${objectGeneration}_${streamedCode.sha256Hex.take(32)}"
      codeByteSize = streamedCode.byteSize
      codeSha256Hex = streamedCode.sha256Hex
      codeChunks = streamedCode.chunks
    }

    var supplementStoragePath = ""
    var supplementObjectGeneration = 0L
    var supplementObjectEtag = ""
    var supplementByteSize = 0
    var supplementSha256Hex = ""
    var supplementChunks: List<StreamedObjectChunk> = emptyList()

    if (supplementStream != null) {
      val streamedSupplement = streamAndHashUtf8Chunks(
        inputStream = supplementStream,
        maxTotalBytes = MAX_PRIVATE_OBJECT_SUPPLEMENT_BYTES
      )
      supplementStoragePath = "private_artifacts/$uid/$uploadId/supplement_g$objectGeneration.txt"
      supplementObjectGeneration = objectGeneration
      supplementObjectEtag = "etag_${objectGeneration}_${streamedSupplement.sha256Hex.take(32)}"
      supplementByteSize = streamedSupplement.byteSize
      supplementSha256Hex = streamedSupplement.sha256Hex
      supplementChunks = streamedSupplement.chunks
    }

    val userDoc = db.collection("users").document(uid)
    val blobsCol = userDoc.collection("private_object_blobs")
    val sessionRef = userDoc.collection("upload_sessions").document(sessionId)
    val nowMs = System.currentTimeMillis()
    val retentionAt = Timestamp(java.util.Date(nowMs + retentionDays.coerceIn(1L, 30L) * 24L * 60L * 60_000L))

    try {
      for (chunk in streamedManuscript.chunks) {
        val blobId = "${sessionId}_chunk_${chunk.chunkIndex}"
        val blobPayload = mapOf(
          "userId" to uid,
          "blobId" to blobId,
          "sessionId" to sessionId,
          "uploadId" to uploadId,
          "artifactStoragePath" to artifactStoragePath,
          "objectGeneration" to objectGeneration,
          "chunkIndex" to chunk.chunkIndex,
          "totalChunks" to streamedManuscript.chunks.size,
          "payloadUtf8" to chunk.payloadUtf8,
          "chunkSha256Hex" to chunk.chunkSha256Hex,
          "byteSize" to chunk.byteSize,
          "createdAt" to FieldValue.serverTimestamp()
        )
        blobsCol.document(blobId).set(blobPayload).await()
      }

      if (codeChunks.isNotEmpty()) {
        val codeSessionId = "${sessionId}_code"
        for (chunk in codeChunks) {
          val blobId = "${codeSessionId}_chunk_${chunk.chunkIndex}"
          val blobPayload = mapOf(
            "userId" to uid,
            "blobId" to blobId,
            "sessionId" to codeSessionId,
            "uploadId" to uploadId,
            "artifactStoragePath" to codeStoragePath,
            "objectGeneration" to codeObjectGeneration,
            "chunkIndex" to chunk.chunkIndex,
            "totalChunks" to codeChunks.size,
            "payloadUtf8" to chunk.payloadUtf8,
            "chunkSha256Hex" to chunk.chunkSha256Hex,
            "byteSize" to chunk.byteSize,
            "createdAt" to FieldValue.serverTimestamp()
          )
          blobsCol.document(blobId).set(blobPayload).await()
        }
      }

      if (supplementChunks.isNotEmpty()) {
        val suppSessionId = "${sessionId}_supp"
        for (chunk in supplementChunks) {
          val blobId = "${suppSessionId}_chunk_${chunk.chunkIndex}"
          val blobPayload = mapOf(
            "userId" to uid,
            "blobId" to blobId,
            "sessionId" to suppSessionId,
            "uploadId" to uploadId,
            "artifactStoragePath" to supplementStoragePath,
            "objectGeneration" to supplementObjectGeneration,
            "chunkIndex" to chunk.chunkIndex,
            "totalChunks" to supplementChunks.size,
            "payloadUtf8" to chunk.payloadUtf8,
            "chunkSha256Hex" to chunk.chunkSha256Hex,
            "byteSize" to chunk.byteSize,
            "createdAt" to FieldValue.serverTimestamp()
          )
          blobsCol.document(blobId).set(blobPayload).await()
        }
      }

      val sessionPayload = mutableMapOf<String, Any>(
        "userId" to uid,
        "sessionId" to sessionId,
        "uploadId" to uploadId,
        "storageProfileId" to DEFAULT_STORAGE_PROFILE_ID,
        "artifactStoragePath" to artifactStoragePath,
        "objectGeneration" to objectGeneration,
        "etag" to manuscriptEtag,
        "byteSize" to streamedManuscript.byteSize,
        "sha256Hex" to streamedManuscript.sha256Hex,
        "chunkCount" to streamedManuscript.chunks.size,
        "status" to "COMPLETED",
        "createdAt" to FieldValue.serverTimestamp(),
        "completedAt" to FieldValue.serverTimestamp(),
        "retentionDeleteAfter" to retentionAt
      )
      if (codeStoragePath.isNotBlank()) {
        sessionPayload["codeStoragePath"] = codeStoragePath
        sessionPayload["codeObjectGeneration"] = codeObjectGeneration
        sessionPayload["codeObjectEtag"] = codeObjectEtag
        sessionPayload["codeByteSize"] = codeByteSize
        sessionPayload["codeSha256Hex"] = codeSha256Hex
        sessionPayload["codeChunkCount"] = codeChunks.size
      }
      if (supplementStoragePath.isNotBlank()) {
        sessionPayload["supplementStoragePath"] = supplementStoragePath
        sessionPayload["supplementObjectGeneration"] = supplementObjectGeneration
        sessionPayload["supplementObjectEtag"] = supplementObjectEtag
        sessionPayload["supplementByteSize"] = supplementByteSize
        sessionPayload["supplementSha256Hex"] = supplementSha256Hex
        sessionPayload["supplementChunkCount"] = supplementChunks.size
      }
      sessionRef.set(sessionPayload).await()

      return PrivateArtifactUploadReceipt(
        userId = uid,
        sessionId = sessionId,
        uploadId = uploadId,
        storageProfileId = DEFAULT_STORAGE_PROFILE_ID,
        artifactStoragePath = artifactStoragePath,
        objectGeneration = objectGeneration,
        etag = manuscriptEtag,
        byteSize = streamedManuscript.byteSize,
        sha256Hex = streamedManuscript.sha256Hex,
        chunkCount = streamedManuscript.chunks.size,
        codeStoragePath = codeStoragePath,
        codeObjectGeneration = codeObjectGeneration,
        codeObjectEtag = codeObjectEtag,
        codeByteSize = codeByteSize,
        codeSha256Hex = codeSha256Hex,
        codeChunkCount = codeChunks.size,
        supplementStoragePath = supplementStoragePath,
        supplementObjectGeneration = supplementObjectGeneration,
        supplementObjectEtag = supplementObjectEtag,
        supplementByteSize = supplementByteSize,
        supplementSha256Hex = supplementSha256Hex,
        supplementChunkCount = supplementChunks.size
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, "users/$uid/upload_sessions/$sessionId")
      throw e
    }
  }

  suspend fun createManuscriptUpload(
    manuscriptText: String = "",
    replicationCodeText: String = "",
    supplementText: String = "",
    manuscriptStream: java.io.InputStream? = null,
    replicationCodeStream: java.io.InputStream? = null,
    supplementStream: java.io.InputStream? = null,
    privateUploadReceipt: PrivateArtifactUploadReceipt? = null,
    pdfVisionManifestJson: String = "",
    declaredPdfVisionDigestSha256: String = "",
    storageMode: UploadStorageMode = UploadStorageMode.INLINE_BOUNDED,
    artifactEncryptionMode: String = "CMEK_OR_GOOGLE_MANAGED_AES256",
    title: String = "",
    authors: String = "",
    publicationYear: String = "",
    venueOrCitation: String = "",
    retentionDays: Long = 7L,
    expectedUserId: String? = null
  ): ManuscriptUploadRef {
    val uid = requireUserId(expectedUserId)
    val uploadDocRef =
      if (privateUploadReceipt != null) {
        db.collection("users").document(uid).collection("manuscript_uploads").document(privateUploadReceipt.uploadId)
      } else {
        db.collection("users").document(uid).collection("manuscript_uploads").document()
      }
    val uploadId = uploadDocRef.id
    val uploadPath = "users/$uid/manuscript_uploads/$uploadId"
    val nowMs = System.currentTimeMillis()
    val retentionAt = Timestamp(java.util.Date(nowMs + retentionDays.coerceIn(1L, 30L) * 24L * 60L * 60_000L))

    val verifiedReceipt: PrivateArtifactUploadReceipt? = when (storageMode) {
      UploadStorageMode.INLINE_BOUNDED -> null
      UploadStorageMode.PRIVATE_OBJECT_STORE -> {
        when {
          privateUploadReceipt != null -> privateUploadReceipt
          manuscriptStream != null -> streamPrivateArtifactUpload(
            uploadId = uploadId,
            manuscriptStream = manuscriptStream,
            replicationCodeStream = replicationCodeStream,
            supplementStream = supplementStream ?: supplementText.takeIf { it.isNotEmpty() }?.let {
              java.io.ByteArrayInputStream(it.toByteArray(Charsets.UTF_8))
            },
            retentionDays = retentionDays,
            expectedUserId = uid
          )
          manuscriptText.isNotEmpty() -> streamPrivateArtifactUpload(
            uploadId = uploadId,
            manuscriptStream = java.io.ByteArrayInputStream(manuscriptText.toByteArray(Charsets.UTF_8)),
            replicationCodeStream = if (replicationCodeText.isNotEmpty()) {
              java.io.ByteArrayInputStream(replicationCodeText.toByteArray(Charsets.UTF_8))
            } else {
              replicationCodeStream
            },
            supplementStream = if (supplementText.isNotEmpty()) {
              java.io.ByteArrayInputStream(supplementText.toByteArray(Charsets.UTF_8))
            } else {
              supplementStream
            },
            retentionDays = retentionDays,
            expectedUserId = uid
          )
          else -> throw IllegalArgumentException(
            "PRIVATE_OBJECT_STORE requires actual manuscript content (manuscriptStream, manuscriptText, or verified PrivateArtifactUploadReceipt); metadata-only creation is forbidden."
          )
        }
      }
    }

    val resolvedManuscriptSha = when (storageMode) {
      UploadStorageMode.INLINE_BOUNDED -> ReviewFindingCodec.sha256Hex(manuscriptText)
      UploadStorageMode.PRIVATE_OBJECT_STORE -> verifiedReceipt!!.sha256Hex.lowercase(Locale.US)
    }
    val resolvedCodeSha = when (storageMode) {
      UploadStorageMode.INLINE_BOUNDED ->
        if (replicationCodeText.isNotEmpty()) ReviewFindingCodec.sha256Hex(replicationCodeText) else ""
      UploadStorageMode.PRIVATE_OBJECT_STORE -> verifiedReceipt!!.codeSha256Hex.lowercase(Locale.US)
    }
    val resolvedSupplementSha = when (storageMode) {
      UploadStorageMode.INLINE_BOUNDED ->
        if (supplementText.isNotEmpty()) ReviewFindingCodec.sha256Hex(supplementText) else ""
      UploadStorageMode.PRIVATE_OBJECT_STORE -> verifiedReceipt!!.supplementSha256Hex.lowercase(Locale.US)
    }
    val resolvedVisionSha = declaredPdfVisionDigestSha256.trim().lowercase(Locale.US)

    val payload = buildManuscriptUploadPayload(
      uid = uid,
      uploadId = uploadId,
      storageMode = storageMode,
      declaredManuscriptSha256 = resolvedManuscriptSha,
      manuscriptText = if (storageMode == UploadStorageMode.INLINE_BOUNDED) manuscriptText else "",
      replicationCodeText = if (storageMode == UploadStorageMode.INLINE_BOUNDED) replicationCodeText else "",
      supplementText = if (storageMode == UploadStorageMode.INLINE_BOUNDED) supplementText else "",
      declaredReplicationCodeSha256 = resolvedCodeSha,
      declaredSupplementSha256 = resolvedSupplementSha,
      pdfVisionManifestJson = pdfVisionManifestJson,
      declaredPdfVisionDigestSha256 = resolvedVisionSha,
      privateUploadReceipt = verifiedReceipt,
      artifactEncryptionMode = artifactEncryptionMode,
      title = title,
      authors = authors,
      publicationYear = publicationYear,
      venueOrCitation = venueOrCitation,
      createdAtValue = FieldValue.serverTimestamp(),
      retentionDeleteAfter = retentionAt
    )

    try {
      uploadDocRef.set(payload).await()
      return ManuscriptUploadRef(
        userId = uid,
        uploadId = uploadId,
        uploadPath = uploadPath,
        storageMode = storageMode,
        manuscriptSha256 = resolvedManuscriptSha,
        replicationCodeSha256 = resolvedCodeSha,
        supplementSha256 = resolvedSupplementSha,
        pdfVisionDigestSha256 = resolvedVisionSha,
        storageProfileId = if (storageMode == UploadStorageMode.PRIVATE_OBJECT_STORE) DEFAULT_STORAGE_PROFILE_ID else "",
        uploadSessionId = verifiedReceipt?.sessionId.orEmpty(),
        artifactStoragePath = verifiedReceipt?.artifactStoragePath.orEmpty(),
        manuscriptObjectGeneration = verifiedReceipt?.objectGeneration ?: 0L,
        manuscriptObjectEtag = verifiedReceipt?.etag.orEmpty()
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, uploadPath)
      throw e
    }
  }

  /**
   * Creates an immutable owner-isolated `users/{uid}/consent_records/{consentId}` document bound
   * to [uploadRef] and [reviewMode], returning a typed [ConsentRecordRef] verified server-side
   * prior to execution.
   */
  suspend fun createConsentRecord(
    uploadRef: ManuscriptUploadRef,
    reviewMode: ReviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
    purpose: String = if (reviewMode == ReviewMode.CLINICAL_EVIDENCE_APPRAISAL) {
      "CLINICAL_EVIDENCE_SCREENING"
    } else {
      "SERVER_REFEREE_ANALYSIS"
    },
    providerRoute: String = "PaperCriticAutomatedScreeningV3",
    modelId: String = "automated-screening-engine-v3",
    policyVersion: String = if (reviewMode == ReviewMode.CLINICAL_EVIDENCE_APPRAISAL) {
      "clinical-privacy-v1"
    } else {
      "privacy-v1"
    },
    termsVersion: String = "terms-v1",
    approvedAtMs: Long = System.currentTimeMillis() - 1000L,
    retentionDays: Long = 30L,
    expectedUserId: String? = null
  ): ConsentRecordRef {
    val uid = requireUserId(expectedUserId)
    val consentRef = db.collection("users").document(uid).collection("consent_records").document()
    val consentId = consentRef.id
    val consentRecordPath = "users/$uid/consent_records/$consentId"
    val nowMs = System.currentTimeMillis()
    val safeApprovedAtMs = approvedAtMs.coerceAtMost(nowMs - 500L)
    val retentionAt = Timestamp(java.util.Date(nowMs + retentionDays.coerceIn(1L, 90L) * 24L * 60L * 60_000L))

    val (payload, canonicalDigest) = buildConsentRecordPayload(
      uid = uid,
      consentId = consentId,
      uploadRef = uploadRef,
      reviewMode = reviewMode,
      purpose = purpose,
      providerRoute = providerRoute,
      modelId = modelId,
      policyVersion = policyVersion,
      termsVersion = termsVersion,
      approvedAtMs = safeApprovedAtMs,
      approvedAt = Timestamp(java.util.Date(safeApprovedAtMs)),
      createdAtValue = FieldValue.serverTimestamp(),
      retentionDeleteAfter = retentionAt
    )

    try {
      consentRef.set(payload).await()
      return ConsentRecordRef(
        userId = uid,
        consentId = consentId,
        consentRecordPath = consentRecordPath,
        uploadId = uploadRef.uploadId,
        manuscriptUploadPath = uploadRef.uploadPath,
        manuscriptSha256 = uploadRef.manuscriptSha256,
        replicationCodeSha256 = uploadRef.replicationCodeSha256,
        supplementSha256 = uploadRef.supplementSha256,
        pdfVisionDigestSha256 = uploadRef.pdfVisionDigestSha256,
        reviewMode = reviewMode,
        purpose = purpose,
        providerRoute = providerRoute,
        modelId = modelId,
        policyVersion = policyVersion,
        termsVersion = termsVersion,
        approvedAtMs = safeApprovedAtMs,
        canonicalConsentDigestSha256 = canonicalDigest
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, consentRecordPath)
      throw e
    }
  }

  /**
   * Enqueues a server-attested analysis job under `users/{uid}/analysis_jobs/{jobId}` bound to
   * typed [ManuscriptUploadRef] and [ConsentRecordRef], with replay-protection nonce, idempotency
   * key, consent timestamp binding, mode equality check, and bounded expiry.
   */
  suspend fun enqueueAnalysisJob(
    uploadRef: ManuscriptUploadRef,
    consentRef: ConsentRecordRef,
    reviewMode: ReviewMode,
    ttlMinutes: Long = 60L,
    idempotencyKey: String? = null,
    revalidationOfReviewId: String? = null,
    expectedUserId: String? = null
  ): String {
    val uid = requireUserId(expectedUserId)
    val jobRef = db.collection("users").document(uid).collection("analysis_jobs").document()
    val nowMs = System.currentTimeMillis()
    val boundedTtlMs = ttlMinutes.coerceIn(5L, 24L * 60L - 5L) * 60_000L
    val expiresAt = Timestamp(java.util.Date(nowMs + boundedTtlMs))
    val retentionAt = Timestamp(java.util.Date(nowMs + 30L * 24L * 60L * 60_000L))
    val payload = buildAnalysisJobPayload(
      uid = uid,
      jobId = jobRef.id,
      uploadRef = uploadRef,
      consentRef = consentRef,
      reviewMode = reviewMode,
      nonce = generateSecureNonce(),
      expiresAt = expiresAt,
      idempotencyKey = idempotencyKey ?: "idem_${jobRef.id}",
      revalidationOfReviewId = revalidationOfReviewId,
      createdAtValue = FieldValue.serverTimestamp(),
      retentionDeleteAfter = retentionAt
    )
    try {
      jobRef.set(payload).await()
      return jobRef.id
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, "users/$uid/analysis_jobs/${jobRef.id}")
      throw e
    }
  }
}

enum class UploadStorageMode {
  PRIVATE_OBJECT_STORE,
  INLINE_BOUNDED
}

data class StreamedObjectChunk(
  val chunkIndex: Int,
  val payloadUtf8: String,
  val byteSize: Int,
  val chunkSha256Hex: String
)

data class StreamedArtifactDigest(
  val sha256Hex: String,
  val byteSize: Int,
  val chunks: List<StreamedObjectChunk>
)

data class PrivateArtifactUploadReceipt(
  val userId: String,
  val sessionId: String,
  val uploadId: String,
  val storageProfileId: String,
  val artifactStoragePath: String,
  val objectGeneration: Long,
  val etag: String,
  val byteSize: Int,
  val sha256Hex: String,
  val chunkCount: Int,
  val codeStoragePath: String = "",
  val codeObjectGeneration: Long = 0L,
  val codeObjectEtag: String = "",
  val codeByteSize: Int = 0,
  val codeSha256Hex: String = "",
  val codeChunkCount: Int = 0,
  val supplementStoragePath: String = "",
  val supplementObjectGeneration: Long = 0L,
  val supplementObjectEtag: String = "",
  val supplementByteSize: Int = 0,
  val supplementSha256Hex: String = "",
  val supplementChunkCount: Int = 0
)

data class ManuscriptUploadRef(
  val userId: String,
  val uploadId: String,
  val uploadPath: String,
  val storageMode: UploadStorageMode,
  val manuscriptSha256: String,
  val replicationCodeSha256: String = "",
  val supplementSha256: String = "",
  val pdfVisionDigestSha256: String = "",
  val storageProfileId: String = "",
  val uploadSessionId: String = "",
  val artifactStoragePath: String = "",
  val manuscriptObjectGeneration: Long = 0L,
  val manuscriptObjectEtag: String = ""
)

data class ConsentRecordRef(
  val userId: String,
  val consentId: String,
  val consentRecordPath: String,
  val uploadId: String,
  val manuscriptUploadPath: String,
  val manuscriptSha256: String,
  val replicationCodeSha256: String = "",
  val supplementSha256: String = "",
  val pdfVisionDigestSha256: String = "",
  val reviewMode: ReviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
  val purpose: String,
  val providerRoute: String,
  val modelId: String,
  val policyVersion: String,
  val termsVersion: String,
  val approvedAtMs: Long,
  val canonicalConsentDigestSha256: String
)

data class AnalysisJobSnapshot(
  val jobId: String,
  val status: String,
  val attemptCount: Int,
  val reviewId: String,
  val errorCode: String,
  val errorMessage: String,
  val reviewMode: ReviewMode,
  val manuscriptSha256: String,
  val supplementSha256: String = "",
  val updatedAtMs: Long = 0L
)

data class RedactedAdjudicationSummary(
  val adjudicationId: String,
  val status: String,
  val promotedEvidenceState: String,
  val revisionVersion: Int,
  val primaryReviewerPseudonym: String,
  val secondaryReviewerPseudonym: String = "",
  val redactedRationale: String = "",
  val attestationHash: String = "",
  val recordedAtMs: Long = 0L
)

data class AdjudicationAuditEventItem(
  val eventId: String,
  val eventType: String,
  val reviewId: String,
  val findingId: String = "",
  val outcome: String = "",
  val detail: String = "",
  val timestampMs: Long = 0L
)

