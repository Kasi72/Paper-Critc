package com.example.ui.viewmodel

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.BuildConfig
import com.example.R
import com.example.data.ai.ChatTurnInput
import com.example.data.ai.ChatbotRolePersona
import com.example.data.ai.ExternalApiGatewayClient
import com.example.data.ai.ForensicPreFlightReport
import com.example.data.ai.GeminiModelTier
import com.example.data.ai.GroundedWebSource
import com.example.data.ai.ManuscriptForensicEngine
import com.example.data.ai.Reviewer2PipelineService
import com.example.data.ai.SearchGroundingResult
import com.example.data.ai.referee.AnalysisManifest
import com.example.data.ai.referee.AttestationKeyRegistryLoader
import com.example.data.ai.referee.LocalReferenceCleanupHook
import com.example.data.ai.referee.ServerAttestation
import com.example.data.ai.referee.TamperEvidentAuditLog
import com.example.data.local.ANONYMOUS_OWNER_SCOPE
import com.example.data.local.PaperCriticSqlDatabase
import com.example.data.local.SqlChatMessageEntity
import com.example.data.local.normalizeOwnerScope
import com.example.data.model.AiApiProviderEntry
import com.example.data.model.ApiProtocolType
import com.example.data.model.BenchmarkManuscript
import com.example.data.model.BenchmarkManuscriptCatalog
import com.example.data.model.DefaultAiProviderCatalog
import com.example.data.model.FindingRebuttalCodec
import com.example.data.model.FindingRebuttalItem
import com.example.data.model.FindingResolutionStatus
import com.example.data.model.LedgerLoadState
import com.example.data.model.PaperReview
import com.example.data.model.PipelineOptions
import com.example.data.model.ReviewFinding
import com.example.data.model.ReviewMode
import com.example.data.model.RevisionDiffReport
import com.example.data.remote.ScholarlyDocumentFetcher
import com.example.data.repository.AdjudicationAuditEventItem
import com.example.data.repository.LocalReviewRepository
import com.example.data.repository.RedactedAdjudicationSummary
import com.example.data.repository.ReviewRepository
import com.example.data.repository.UploadStorageMode
import com.example.util.DocumentCoverageReport
import com.example.util.ExtractedManuscriptFile
import com.example.util.ExtractedSupplementFile
import com.example.util.ManuscriptExtractor
import com.example.util.ManuscriptInputFormat
import com.example.util.NetworkHealthChecker
import com.example.util.PdfSourceCache
import com.example.util.PdfVisionHasher
import com.example.util.RevisionDiffEngine
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PaperCriticVM"
private const val STOP_TIMEOUT_MILLIS = 5000L

enum class ThemeModePreference(val label: String) {
  SYSTEM("System"),
  IOS_LIGHT("Light"),
  IOS_DARK("Dark")
}

sealed interface AiProviderRoute {
  data object BuiltInKeyless : AiProviderRoute
  data class CustomProvider(val provider: AiApiProviderEntry) : AiProviderRoute
  data class UnavailableCustomProvider(val providerId: String, val reason: String) : AiProviderRoute
}

/**
 * Canonical digest of PDF page images actually eligible for remote vision inference.
 * Streams page index, dimensions, bitmap config, and deterministic pixel bytes into SHA-256
 * without ever persisting raw image bytes.
 */
data class PdfVisionContentDigest(
  val visionEnabled: Boolean,
  val bitmapCount: Int,
  val selectedPageIndices: List<Int>,
  val sha256Hex: String
)

data class RemoteInferenceConsentRecord(
  val manuscriptContentSha256: String,
  val replicationCodeSha256: String,
  val supplementSha256: String = "",
  val pdfBitmapCount: Int,
  val visionEnabled: Boolean = true,
  val selectedVisionPages: List<Int> = emptyList(),
  val pdfVisionDigestSha256: String = "",
  val providerFingerprint: String,
  val ownerScope: String,
  val sessionGeneration: Long
)

data class AppSettingsState(
  val themeMode: ThemeModePreference = ThemeModePreference.IOS_LIGHT,
  val compactDossierMode: Boolean = false,
  val monospaceEquations: Boolean = true,
  val reviewStrictness: String = "BALANCED_AREA_CHAIR",
  val autoSaveToCloud: Boolean = true,
  val confidentialLocalOnly: Boolean = false,
  val enablePdfVisionPages: Boolean = true,
  val enableLegalScreen: Boolean = true,
  val enableGrimStatsCheck: Boolean = true,
  val useCustomApiProvider: Boolean = false,
  val autoFallbackToKeylessEngine: Boolean = false,
  val activeProviderId: String = DefaultAiProviderCatalog.BUILTIN_KEYLESS_ID,
  val defaultVenue: String = "Top-Tier Peer-Reviewed Journal / Conference",
  val defaultOptions: PipelineOptions = PipelineOptions(),
  val reportTextScale: Float = 1.0f
)

sealed interface ArchiveUiState {
  data object Loading : ArchiveUiState
  data class Success(val reviews: List<PaperReview>) : ArchiveUiState
  data class Error(val message: String) : ArchiveUiState
}

sealed interface PipelineExecutionState {
  data object Idle : PipelineExecutionState
  data class Running(
    val stageCode: String,
    val stageLabel: String,
    val progress: Float
  ) : PipelineExecutionState
  data class Completed(val review: PaperReview, val savedToCloud: Boolean) : PipelineExecutionState
  data class Error(val message: String) : PipelineExecutionState
}

sealed interface FollowUpQaState {
  data object Idle : FollowUpQaState
  data object Loading : FollowUpQaState
  data class Streaming(val question: String, val partialAnswer: String) : FollowUpQaState
  data class Success(val question: String, val answer: String) : FollowUpQaState
  data class Error(val message: String) : FollowUpQaState
}

sealed interface SearchGroundingUiState {
  data object Idle : SearchGroundingUiState
  data object Loading : SearchGroundingUiState
  data class Success(val result: SearchGroundingResult) : SearchGroundingUiState
  data class Error(val message: String) : SearchGroundingUiState
}

enum class ExecutionEngineMode(val label: String, val subtitle: String) {
  CLIENT_PREVIEW(
    label = "Client Preview",
    subtitle = "On-device + fast Gemini preview (unattested draft)"
  ),
  SERVER_VERIFIED(
    label = "Trusted Server (Attested)",
    subtitle = "Private cloud upload, consent binding & ECDSA attestation"
  )
}

sealed interface ServerVerificationJobState {
  data object Idle : ServerVerificationJobState
  data class AwaitingConsentConfirmation(
    val title: String,
    val manuscriptSha256: String,
    val codeSha256: String,
    val supplementSha256: String,
    val visionDigestSha256: String,
    val reviewMode: ReviewMode,
    val providerSummary: String,
    val linkedPriorReviewId: String? = null
  ) : ServerVerificationJobState
  data class UploadingArtifacts(val detail: String, val progress: Float) : ServerVerificationJobState
  data class Queued(val jobId: String, val detail: String) : ServerVerificationJobState
  data class Running(val jobId: String, val attemptCount: Int, val detail: String) : ServerVerificationJobState
  data class Completed(val review: PaperReview) : ServerVerificationJobState
  data class Error(val message: String) : ServerVerificationJobState
}

data class AttestationKeyringUiState(
  val isRefreshing: Boolean = false,
  val lastOutcomeDetail: String = "",
  val manifestVersion: Int = 0,
  val activeKeyId: String = "",
  val etag: String = "",
  val revokedCount: Int = 0
)

data class RefereeChatMessageUi(
  val id: Long = 0L,
  val role: String, // "user" or "model"
  val persona: ChatbotRolePersona = ChatbotRolePersona.BLUE_TEAM_COACH,
  val modelTier: GeminiModelTier = GeminiModelTier.GENERAL_FLASH,
  val text: String,
  val searchQueries: List<String> = emptyList(),
  val sources: List<GroundedWebSource> = emptyList()
)

data class RefereeChatUiState(
  val messages: List<RefereeChatMessageUi> = emptyList(),
  val selectedPersona: ChatbotRolePersona = ChatbotRolePersona.BLUE_TEAM_COACH,
  val selectedModelTier: GeminiModelTier = GeminiModelTier.GENERAL_FLASH,
  val enableSearchGrounding: Boolean = true,
  val isStreaming: Boolean = false,
  val streamingPartialText: String = "",
  val streamingQueries: List<String> = emptyList(),
  val streamingSources: List<GroundedWebSource> = emptyList(),
  val errorMessage: String? = null
)

data class WorkbenchFormState(
  val draftId: String = UUID.randomUUID().toString(),
  val inputModeIndex: Int = 0, // 0 = PDF/Word/Text File, 1 = Paste/Edit Text, 2 = Sample Papers, 3 = DOI / arXiv
  val title: String = BenchmarkManuscriptCatalog.samples.first().title,
  val authors: String = BenchmarkManuscriptCatalog.samples.first().authors,
  val year: String = BenchmarkManuscriptCatalog.samples.first().year,
  val venueOrCitation: String = BenchmarkManuscriptCatalog.samples.first().venue,
  val manuscriptText: String = BenchmarkManuscriptCatalog.samples.first().manuscriptText,
  val importedFileName: String? = "yell_at_it_reviewer2.pdf (Benchmark Sample)",
  val importedFormat: ManuscriptInputFormat = ManuscriptInputFormat.PDF,
  val importedWordCount: Int = 240,
  val importedPageCount: Int = 1,
  val pdfPageBitmaps: List<Bitmap> = emptyList(),
  val pdfSourceCachePath: String? = null,
  val coverageReport: DocumentCoverageReport? = DocumentCoverageReport.forCompleteText(
    text = BenchmarkManuscriptCatalog.samples.first().manuscriptText,
    engine = "Benchmark Sample Text"
  ),
  val importedFileBanner: String? = "Ready: Benchmark #1 — Yell at It (reviewer2)",
  val replicationCodeFileName: String? = null,
  val replicationCodeText: String = "",
  val replicationCodeBoundDraftId: String? = null,
  val supplementFileName: String? = null,
  val supplementText: String = "",
  val supplementFormat: ManuscriptInputFormat = ManuscriptInputFormat.TEXT,
  val supplementWordCount: Int = 0,
  val supplementSha256: String = "",
  val supplementBoundDraftId: String? = null,
  val doiOrArxivQuery: String = "",
  val isFetchingScholarly: Boolean = false,
  val linkedPriorReviewId: String? = null,
  val userEditedMetadataFields: Set<String> = emptySet(),
  val metadataNeedsReconfirmation: Boolean = false,
  val options: PipelineOptions = PipelineOptions()
)

class PaperCriticViewModel(
  private val repository: ReviewRepository,
  private val localRepository: LocalReviewRepository,
  private val pipelineService: Reviewer2PipelineService,
  private val prefs: SharedPreferences?,
  initialUserId: String?,
  private val isNetworkAvailable: () -> Boolean = { true }
) : ViewModel() {

  private val _authenticatedUserId = MutableStateFlow(initialUserId)
  val authenticatedUserId: StateFlow<String?> = _authenticatedUserId.asStateFlow()

  private val activeOwnerScope: StateFlow<String> = _authenticatedUserId
    .map { normalizeOwnerScope(it) }
    .stateIn(viewModelScope, SharingStarted.Eagerly, normalizeOwnerScope(initialUserId))

  private val sessionGeneration = AtomicLong(0L)

  internal fun currentOwnerScope(): String = normalizeOwnerScope(_authenticatedUserId.value)

  internal fun currentSessionGeneration(): Long = sessionGeneration.get()

  private val _localReviews = MutableStateFlow<List<PaperReview>>(emptyList())

  @OptIn(ExperimentalCoroutinesApi::class)
  private val sqlReviewsFlow: StateFlow<List<PaperReview>> = activeOwnerScope
    .flatMapLatest { scope ->
      localRepository.observeCachedReviews(scope).catch { emit(emptyList()) }
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

  /**
   * Local reports authored while signed out remain quarantined in [ANONYMOUS_OWNER_SCOPE] until
   * a signed-in user explicitly adopts them.
   */
  val adoptableAnonymousReviews: StateFlow<List<PaperReview>> = combine(
    _authenticatedUserId,
    localRepository.observeAnonymousReviews().catch { emit(emptyList()) }
  ) { uid, anonymousList ->
    if (uid.isNullOrBlank()) emptyList() else anonymousList
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

  /**
   * P1-07: Count of legacy/signed-out custom API provider credentials remaining in
   * [ANONYMOUS_OWNER_SCOPE] so signed-in users can explicitly opt in to recover them.
   */
  val anonymousCustomProviderCount: StateFlow<Int> = combine(
    _authenticatedUserId,
    localRepository.observeAnonymousCustomProviderCount().catch { emit(0) }
  ) { uid, count ->
    if (uid.isNullOrBlank()) 0 else count
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), 0)

  private val _isRetryingHydration = MutableStateFlow(false)
  val isRetryingHydration: StateFlow<Boolean> = _isRetryingHydration.asStateFlow()

  val offlineCachedIds: StateFlow<Set<String>> = sqlReviewsFlow
    .map { list -> list.map { it.id }.filter { it.isNotBlank() }.toSet() }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptySet())

  @OptIn(ExperimentalCoroutinesApi::class)
  val sqlCachedReviewCount: StateFlow<Int> = activeOwnerScope
    .flatMapLatest { scope ->
      localRepository.observeCachedReviewCount(scope).catch { emit(0) }
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), 0)

  @OptIn(ExperimentalCoroutinesApi::class)
  val sqlTotalChatMessageCount: StateFlow<Int> = activeOwnerScope
    .flatMapLatest { scope ->
      localRepository.observeTotalChatMessageCount(scope).catch { emit(0) }
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), 0)

  @OptIn(ExperimentalCoroutinesApi::class)
  val apiProviders: StateFlow<List<AiApiProviderEntry>> = activeOwnerScope
    .flatMapLatest { scope ->
      localRepository.observeApiProviders(scope)
        .map { sqlList ->
          val sqlById = sqlList.associate { it.id to it.toDomain() }
          val mergedPresets = DefaultAiProviderCatalog.presets.map { preset ->
            sqlById[preset.id] ?: preset
          }
          val presetIds = DefaultAiProviderCatalog.presets.map { it.id }.toSet()
          val customEntries = sqlList
            .filter { it.id !in presetIds }
            .map { it.toDomain() }
          mergedPresets + customEntries
        }
        .catch { emit(DefaultAiProviderCatalog.presets) }
    }
    .stateIn(
      viewModelScope,
      SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      DefaultAiProviderCatalog.presets
    )

  private val _isTestingApiKey = MutableStateFlow(false)
  val isTestingApiKey: StateFlow<Boolean> = _isTestingApiKey.asStateFlow()

  private val _apiTestResultMessage = MutableStateFlow<String?>(null)
  val apiTestResultMessage: StateFlow<String?> = _apiTestResultMessage.asStateFlow()

  val unsyncedLocalCount: StateFlow<Int> = combine(
    _authenticatedUserId,
    _localReviews,
    sqlReviewsFlow
  ) { uid, memList, sqlList ->
    val combined = (memList + sqlList).distinctBy { it.id.ifBlank { it.title } }
    if (uid.isNullOrBlank()) {
      combined.count { it.id.startsWith("local_") || it.id.startsWith("sql_") || it.userId.isBlank() }
    } else {
      combined.count {
        it.userId == uid && (it.id.startsWith("local_") || it.id.startsWith("sql_"))
      }
    }
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), 0)

  private val _isSyncingPortfolio = MutableStateFlow(false)
  val isSyncingPortfolio: StateFlow<Boolean> = _isSyncingPortfolio.asStateFlow()

  @OptIn(ExperimentalCoroutinesApi::class)
  private val cloudReviewsFlow: StateFlow<ArchiveUiState> = _authenticatedUserId
    .flatMapLatest { uid ->
      if (!uid.isNullOrBlank()) {
        repository.observeReviews(uid)
          .onEach { cloudList ->
            val snapSession = sessionGeneration.get()
            if (_authenticatedUserId.value == uid) {
              runSuspendCatching {
                localRepository.cacheReviewsOffline(cloudList, ownerScope = uid)
              }
              // P1-03: Automatically flush pending offline dirty annotations when cloud connectivity resumes
              if (!_settingsState.value.confidentialLocalOnly &&
                canCommitInferenceResult(uid, snapSession, currentOwnerScope(), sessionGeneration.get())
              ) {
                runSuspendCatching {
                  val dirtyRows = localRepository.getDirtyAnnotationReviews(uid)
                  for (dirty in dirtyRows) {
                    if (!canCommitInferenceResult(uid, snapSession, currentOwnerScope(), sessionGeneration.get())) break
                    val isCloudDoc = dirty.id.isNotBlank() &&
                      !dirty.id.startsWith("local_") &&
                      !dirty.id.startsWith("sql_")
                    if (!isCloudDoc) continue
                    if (dirty.bookmarkDirty) {
                      val ackRev = dirty.bookmarkRevision
                      if (repository.updateBookmark(dirty.id, dirty.bookmarked, expectedUserId = uid).isSuccess) {
                        localRepository.clearBookmarkDirtyIfRevisionMatches(dirty.id, uid, ackRev)
                      }
                    }
                    if (dirty.personalNotesDirty) {
                      val ackRev = dirty.personalNotesRevision
                      if (repository.updatePersonalNotes(dirty.id, dirty.personalNotes, expectedUserId = uid).isSuccess) {
                        localRepository.clearPersonalNotesDirtyIfRevisionMatches(dirty.id, uid, ackRev)
                      }
                    }
                    if (dirty.rebuttalsDirty) {
                      val ackRev = dirty.rebuttalsRevision
                      if (repository.updateRebuttals(dirty.id, dirty.rebuttalsJson, expectedUserId = uid).isSuccess) {
                        localRepository.clearRebuttalsDirtyIfRevisionMatches(dirty.id, uid, ackRev)
                      }
                    }
                  }
                }
              }
            }
          }
          .map<List<PaperReview>, ArchiveUiState> { ArchiveUiState.Success(it) }
          .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing user reviews", rootError)
            emit(ArchiveUiState.Error(rootError.message ?: "Failed to load cloud dossiers."))
          }
      } else {
        flowOf(ArchiveUiState.Success(emptyList()))
      }
    }
    .stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = ArchiveUiState.Success(emptyList())
    )

  val archiveState: StateFlow<ArchiveUiState> = combine(
    _authenticatedUserId,
    cloudReviewsFlow,
    _localReviews,
    sqlReviewsFlow
  ) { activeUid, cloudState, localList, sqlList ->
    // Presentation-boundary ownership filter: strictly reject any record not belonging to active account
    fun belongsToActiveAccount(review: PaperReview): Boolean =
      if (activeUid.isNullOrBlank()) {
        review.userId.isBlank() || review.userId == ANONYMOUS_OWNER_SCOPE
      } else {
        review.userId == activeUid
      }

    val scopedSqlList = sqlList.filter(::belongsToActiveAccount)
    val scopedLocalList = localList.filter(::belongsToActiveAccount)
    val mergedLocalAndSql = (scopedLocalList + scopedSqlList).distinctBy { it.id.ifBlank { it.title } }
    val sqlById = scopedSqlList.associateBy { it.id }

    when (cloudState) {
      is ArchiveUiState.Loading -> {
        if (mergedLocalAndSql.isNotEmpty()) ArchiveUiState.Success(mergedLocalAndSql) else ArchiveUiState.Loading
      }
      is ArchiveUiState.Error -> {
        if (mergedLocalAndSql.isNotEmpty()) ArchiveUiState.Success(mergedLocalAndSql) else cloudState
      }
      is ArchiveUiState.Success -> {
        val scopedCloud = cloudState.reviews
          .filter(::belongsToActiveAccount)
          .map { cloudReview ->
            // Preserve local merged annotations (dirty offline notes/bookmarks) and intact local ledger
            // when a transient hydration failure occurs (NEVER mask CORRUPT cloud ledgers).
            val localCached = sqlById[cloudReview.id]
            if (localCached != null) {
              val isTransientDegraded = cloudReview.ledgerLoadState == LedgerLoadState.TEMPORARILY_UNAVAILABLE
              val localComplete = localCached.ledgerLoadState == LedgerLoadState.COMPLETE
              val findingsNeedRestore = isTransientDegraded && cloudReview.findingsChunkCount > 0
              val findingsChecksumOk = localCached.structuredFindingsJson.isNotBlank() &&
                (cloudReview.findingsChecksum.isBlank() ||
                  localCached.findingsChecksum.isBlank() ||
                  cloudReview.findingsChecksum == localCached.findingsChecksum)
              val restoreIntactLocalFindings = localComplete && findingsNeedRestore && findingsChecksumOk

              val narrativesNeedRestore = isTransientDegraded && cloudReview.narrativeChunkCount > 0
              val narrativeChecksumOk = cloudReview.narrativeChecksum.isBlank() ||
                localCached.narrativeChecksum.isBlank() ||
                cloudReview.narrativeChecksum == localCached.narrativeChecksum
              val restoreIntactLocalNarratives = localComplete && narrativesNeedRestore && narrativeChecksumOk

              val allDegradedRestored = isTransientDegraded &&
                (restoreIntactLocalFindings || restoreIntactLocalNarratives) &&
                (!findingsNeedRestore || restoreIntactLocalFindings) &&
                (!narrativesNeedRestore || restoreIntactLocalNarratives)

              cloudReview.copy(
                bookmarked = localCached.bookmarked,
                personalNotes = localCached.personalNotes,
                rebuttalsJson = if (localCached.rebuttalsJson.isNotBlank() && cloudReview.rebuttalsJson.isBlank()) {
                  localCached.rebuttalsJson
                } else {
                  cloudReview.rebuttalsJson
                },
                structuredFindingsJson = if (restoreIntactLocalFindings) localCached.structuredFindingsJson else cloudReview.structuredFindingsJson,
                abstractSummary = if (restoreIntactLocalNarratives) localCached.abstractSummary else cloudReview.abstractSummary,
                researchQuestion = if (restoreIntactLocalNarratives) localCached.researchQuestion else cloudReview.researchQuestion,
                keyMethodology = if (restoreIntactLocalNarratives) localCached.keyMethodology else cloudReview.keyMethodology,
                coreContributions = if (restoreIntactLocalNarratives) localCached.coreContributions else cloudReview.coreContributions,
                redTeamCritique = if (restoreIntactLocalNarratives) localCached.redTeamCritique else cloudReview.redTeamCritique,
                blueTeamVerification = if (restoreIntactLocalNarratives) localCached.blueTeamVerification else cloudReview.blueTeamVerification,
                mathAuditReport = if (restoreIntactLocalNarratives) localCached.mathAuditReport else cloudReview.mathAuditReport,
                codeAuditReport = if (restoreIntactLocalNarratives) localCached.codeAuditReport else cloudReview.codeAuditReport,
                editorNote = if (restoreIntactLocalNarratives) localCached.editorNote else cloudReview.editorNote,
                copyeditSuggestions = if (restoreIntactLocalNarratives) localCached.copyeditSuggestions else cloudReview.copyeditSuggestions,
                reviewerQuestions = if (restoreIntactLocalNarratives) localCached.reviewerQuestions else cloudReview.reviewerQuestions,
                formattedDossier = if (restoreIntactLocalNarratives) localCached.formattedDossier else cloudReview.formattedDossier,
                validationStatus = if (allDegradedRestored) localCached.validationStatus else cloudReview.validationStatus,
                ledgerLoadState = if (allDegradedRestored) LedgerLoadState.COMPLETE else cloudReview.ledgerLoadState
              )
            } else {
              cloudReview
            }
          }
        val cloudIds = scopedCloud.map { it.id }.toSet()
        val unsyncedLocal = mergedLocalAndSql.filter { it.id !in cloudIds }
        ArchiveUiState.Success((unsyncedLocal + scopedCloud).distinctBy { it.id.ifBlank { it.title } })
      }
    }
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
    initialValue = ArchiveUiState.Success(emptyList())
  )

  // Main iOS Tab Index: 0 = Upload (Input), 1 = Output (Analysis Results), 2 = Review History (Dossiers), 3 = Settings
  private val _activeMainTab = MutableStateFlow(0)
  val activeMainTab: StateFlow<Int> = _activeMainTab.asStateFlow()

  private val initialSettings = loadSettingsFromPrefs(prefs, normalizeOwnerScope(initialUserId))
  private val _settingsState = MutableStateFlow(initialSettings)
  val settingsState: StateFlow<AppSettingsState> = _settingsState.asStateFlow()

  private val _formState = MutableStateFlow(
    WorkbenchFormState(
      venueOrCitation = BenchmarkManuscriptCatalog.samples.first().venue,
      options = initialSettings.defaultOptions
    )
  )
  val formState: StateFlow<WorkbenchFormState> = _formState.asStateFlow()

  private val _remoteInferenceConsent = MutableStateFlow<RemoteInferenceConsentRecord?>(null)
  internal val currentRemoteConsentRecordForTest: RemoteInferenceConsentRecord?
    get() = _remoteInferenceConsent.value

  val hasValidRemoteInferenceConsent: StateFlow<Boolean> = combine(
    _remoteInferenceConsent,
    _formState,
    _settingsState,
    apiProviders,
    activeOwnerScope
  ) { consent, form, settings, providers, scope ->
    if (!settings.confidentialLocalOnly) {
      true
    } else {
      val route = resolveAiProviderRoute(settings, providers)
      val expected = computeRemoteConsentKey(
        form = form,
        providerRoute = route,
        ownerScope = scope,
        sessionGen = sessionGeneration.get(),
        enablePdfVisionPages = settings.enablePdfVisionPages
      )
      consent != null && consent == expected
    }
  }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

  fun isRemoteInferenceConsentValidNow(): Boolean {
    val settings = _settingsState.value
    if (!settings.confidentialLocalOnly) return true
    val route = resolveAiProviderRoute(settings, apiProviders.value)
    val expected = computeRemoteConsentKey(
      form = _formState.value,
      providerRoute = route,
      ownerScope = currentOwnerScope(),
      sessionGen = sessionGeneration.get(),
      enablePdfVisionPages = settings.enablePdfVisionPages
    )
    return _remoteInferenceConsent.value != null && _remoteInferenceConsent.value == expected
  }

  fun confirmRemoteInferenceForCurrentDraft() {
    val settings = _settingsState.value
    val route = resolveAiProviderRoute(settings, apiProviders.value)
    _remoteInferenceConsent.value = computeRemoteConsentKey(
      form = _formState.value,
      providerRoute = route,
      ownerScope = currentOwnerScope(),
      sessionGen = sessionGeneration.get(),
      enablePdfVisionPages = settings.enablePdfVisionPages
    )
  }

  internal fun updatePdfPageBitmapsForTest(
    bitmaps: List<Bitmap>,
    visionPageNumbers: List<Int> = (1..bitmaps.size).toList()
  ) {
    _formState.update { current ->
      val updatedCov = (current.coverageReport ?: DocumentCoverageReport.forCompleteText(current.manuscriptText)).copy(
        visionPagesAttached = bitmaps.size,
        visionPageNumbers = visionPageNumbers
      )
      current.copy(
        pdfPageBitmaps = bitmaps,
        coverageReport = updatedCov
      )
    }
  }

  // Off-main-thread debounced deterministic pre-flight forensic & quantitative audit
  @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
  val preFlightReport: StateFlow<ForensicPreFlightReport> = _formState
    .map {
      listOf(
        it.manuscriptText,
        it.options.isEmpirical,
        resolveBoundReplicationCode(it),
        resolveBoundSupplementText(it),
        it.coverageReport
      )
    }
    .distinctUntilChanged()
    .debounce(260L)
    .mapLatest { tuple ->
      val text = tuple[0] as String
      val isEmpirical = tuple[1] as Boolean
      val code = tuple[2] as String
      val suppText = tuple[3] as String
      val cov = tuple[4] as DocumentCoverageReport?
      val resolvedCov = cov ?: if (text.isNotBlank()) {
        DocumentCoverageReport.forDirectPastedText(text, engine = "Direct Text Editor")
      } else {
        DocumentCoverageReport.unknown("Empty manuscript editor")
      }
      withContext(Dispatchers.Default) {
        ManuscriptForensicEngine.analyzeManuscript(
          text = text,
          isEmpiricalTrack = isEmpirical,
          replicationCode = code,
          coverageReport = resolvedCov,
          supplementText = suppText
        )
      }
    }
    .stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = ManuscriptForensicEngine.analyzeManuscript(
        text = BenchmarkManuscriptCatalog.samples.first().manuscriptText,
        isEmpiricalTrack = initialSettings.defaultOptions.isEmpirical,
        replicationCode = "",
        coverageReport = DocumentCoverageReport.forCompleteText(
          text = BenchmarkManuscriptCatalog.samples.first().manuscriptText,
          engine = "Benchmark Sample Text"
        )
      )
    )

  private var activePipelineJob: Job? = null
  private var activeChatJob: Job? = null
  private var activeSearchGroundingJob: Job? = null
  private var activeSyncJob: Job? = null
  private var activeImportJob: Job? = null
  private var activeCodeImportJob: Job? = null
  private var activeSupplementImportJob: Job? = null
  private var activeScholarlyFetchJob: Job? = null
  private var activeServerJob: Job? = null
  private var activeKeyringJob: Job? = null

  private suspend inline fun <T> runSuspendCatching(crossinline block: suspend () -> T): Result<T> =
    try {
      Result.success(block())
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      Result.failure(e)
    }

  private val _pipelineState = MutableStateFlow<PipelineExecutionState>(PipelineExecutionState.Idle)
  val pipelineState: StateFlow<PipelineExecutionState> = _pipelineState.asStateFlow()

  private val _executionEngineMode = MutableStateFlow(ExecutionEngineMode.CLIENT_PREVIEW)
  val executionEngineMode: StateFlow<ExecutionEngineMode> = _executionEngineMode.asStateFlow()

  private val _serverVerificationState = MutableStateFlow<ServerVerificationJobState>(ServerVerificationJobState.Idle)
  val serverVerificationState: StateFlow<ServerVerificationJobState> = _serverVerificationState.asStateFlow()

  private val _attestationKeyringState = MutableStateFlow(AttestationKeyringUiState())
  val attestationKeyringState: StateFlow<AttestationKeyringUiState> = _attestationKeyringState.asStateFlow()

  private val _attestationRefreshEpoch = MutableStateFlow(0)
  val attestationRefreshEpoch: StateFlow<Int> = _attestationRefreshEpoch.asStateFlow()

  private val _selectedDossier = MutableStateFlow<PaperReview?>(null)
  val selectedDossier: StateFlow<PaperReview?> = _selectedDossier.asStateFlow()

  @OptIn(ExperimentalCoroutinesApi::class)
  val redactedAdjudications: StateFlow<List<RedactedAdjudicationSummary>> = combine(
    _selectedDossier,
    _authenticatedUserId
  ) { dossier, uid ->
    dossier?.id.orEmpty() to uid.orEmpty()
  }.flatMapLatest { (reviewId, uid) ->
    if (uid.isBlank() || reviewId.isBlank() || reviewId.startsWith("local_") || reviewId.startsWith("sql_")) {
      flowOf(emptyList())
    } else {
      repository.observeRedactedAdjudications(reviewId, expectedUserId = uid).catch { emit(emptyList()) }
    }
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

  @OptIn(ExperimentalCoroutinesApi::class)
  val adjudicationAuditEvents: StateFlow<List<AdjudicationAuditEventItem>> = _authenticatedUserId
    .flatMapLatest { uid ->
      if (uid.isNullOrBlank()) {
        flowOf(emptyList())
      } else {
        repository.observeAdjudicationAuditEvents(expectedUserId = uid).catch { emit(emptyList()) }
      }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

  @OptIn(ExperimentalCoroutinesApi::class)
  val activeDossierRebuttals: StateFlow<List<FindingRebuttalItem>> = combine(
    _selectedDossier,
    activeOwnerScope
  ) { dossier, scope ->
    dossier to scope
  }.flatMapLatest { (dossier, scope) ->
    val reviewId = dossier?.id.orEmpty()
    if (reviewId.isBlank()) {
      flowOf(dossier?.parsedRebuttals().orEmpty())
    } else {
      localRepository.observeFindingRebuttals(reviewId, scope)
        .map { sqlItems ->
          if (sqlItems.isNotEmpty()) sqlItems else dossier?.parsedRebuttals().orEmpty()
        }
        .catch { emit(dossier?.parsedRebuttals().orEmpty()) }
    }
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

  private val _aiDraftingFindingIds = MutableStateFlow<Set<String>>(emptySet())
  val aiDraftingFindingIds: StateFlow<Set<String>> = _aiDraftingFindingIds.asStateFlow()

  private val _activeRevisionDiff = MutableStateFlow<RevisionDiffReport?>(null)
  val activeRevisionDiff: StateFlow<RevisionDiffReport?> = _activeRevisionDiff.asStateFlow()

  private val _followUpState = MutableStateFlow<FollowUpQaState>(FollowUpQaState.Idle)
  val followUpState: StateFlow<FollowUpQaState> = _followUpState.asStateFlow()

  private val _searchGroundingState = MutableStateFlow<SearchGroundingUiState>(SearchGroundingUiState.Idle)
  val searchGroundingState: StateFlow<SearchGroundingUiState> = _searchGroundingState.asStateFlow()

  // Multi-Turn Gemini Referee Chatbot State
  private val _chatConfigState = MutableStateFlow(RefereeChatUiState())

  @OptIn(ExperimentalCoroutinesApi::class)
  private val activeDossierChatEntities: StateFlow<List<SqlChatMessageEntity>> = combine(
    _selectedDossier,
    activeOwnerScope
  ) { dossier, scope ->
    val reviewKey = dossier?.id?.ifBlank { "global_workbench_chat" } ?: "global_workbench_chat"
    reviewKey to scope
  }.flatMapLatest { (reviewKey, scope) ->
    localRepository.observeChatMessages(reviewKey, scope).catch { emit(emptyList()) }
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

  val refereeChatState: StateFlow<RefereeChatUiState> = combine(
    _chatConfigState,
    activeDossierChatEntities
  ) { config, sqlMessages ->
    val mappedMessages = sqlMessages.map { entity ->
      val persona = ChatbotRolePersona.entries.find { it.id == entity.personaId }
        ?: ChatbotRolePersona.BLUE_TEAM_COACH
      val tier = GeminiModelTier.entries.find { it.modelId == entity.modelTierId }
        ?: GeminiModelTier.GENERAL_FLASH
      val parsedQueries = entity.searchGroundedQueries
        .split("||")
        .map { it.trim() }
        .filter { it.isNotBlank() }
      val parsedSources = entity.searchGroundedSources
        .lines()
        .mapNotNull { line ->
          val parts = line.split("|~|")
          if (parts.size == 2 && parts[1].isNotBlank()) {
            GroundedWebSource(title = parts[0], url = parts[1])
          } else null
        }
      RefereeChatMessageUi(
        id = entity.messageId,
        role = entity.role,
        persona = persona,
        modelTier = tier,
        text = entity.content,
        searchQueries = parsedQueries,
        sources = parsedSources
      )
    }
    config.copy(messages = mappedMessages)
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
    initialValue = RefereeChatUiState()
  )

  private val _statusBanner = MutableStateFlow<String?>(null)
  val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

  init {
    viewModelScope.launch {
      runSuspendCatching { localRepository.migratePlaintextApiKeysIfNeeded() }
        .onSuccess { migrated ->
          if (migrated > 0) {
            Log.i(TAG, "Migrated $migrated legacy API key(s) to Android Keystore AES-256-GCM.")
          } else if (migrated < 0) {
            _statusBanner.value = "Encrypted credential storage (Android Keystore) is unavailable; legacy API keys are locked."
          }
        }
        .onFailure { err ->
          Log.w(TAG, "API key migration check failed", err)
        }
    }
  }

  /**
   * Enforces strict account/session isolation on every login, logout, or account switch (P0-02):
   * - Bumps [sessionGeneration] so any in-flight inference, import, or sync from the previous session is discarded.
   * - Cancels active pipeline, chat, grounding, sync, and document/code import jobs.
   * - Clears the manuscript workbench form (text, replication code, metadata, rendered PDF bitmaps)
   *   so confidential unpublished manuscripts NEVER leak across accounts on a shared device.
   * - Clears all account-scoped in-memory reviews, selected dossiers, and provider test banners.
   * - Reloads account-scoped provider/engine preferences so Account B never inherits Account A's config.
   */
  fun onAuthenticatedUserChanged(newUserId: String?) {
    val previousScope = currentOwnerScope()
    val nextScope = normalizeOwnerScope(newUserId)
    if (previousScope == nextScope && _authenticatedUserId.value == newUserId) {
      return
    }

    sessionGeneration.incrementAndGet()
    activePipelineJob?.cancel()
    activePipelineJob = null
    activeChatJob?.cancel()
    activeChatJob = null
    activeSearchGroundingJob?.cancel()
    activeSearchGroundingJob = null
    activeSyncJob?.cancel()
    activeSyncJob = null
    activeImportJob?.cancel()
    activeImportJob = null
    activeCodeImportJob?.cancel()
    activeCodeImportJob = null
    activeSupplementImportJob?.cancel()
    activeSupplementImportJob = null
    activeScholarlyFetchJob?.cancel()
    activeScholarlyFetchJob = null
    activeServerJob?.cancel()
    activeServerJob = null
    activeKeyringJob?.cancel()
    activeKeyringJob = null

    _localReviews.value = emptyList()
    _selectedDossier.value = null
    _remoteInferenceConsent.value = null
    _pipelineState.value = PipelineExecutionState.Idle
    _serverVerificationState.value = ServerVerificationJobState.Idle
    _activeRevisionDiff.value = null
    _aiDraftingFindingIds.value = emptySet()
    _followUpState.value = FollowUpQaState.Idle
    _searchGroundingState.value = SearchGroundingUiState.Idle
    _apiTestResultMessage.value = null
    _isRetryingHydration.value = false
    _chatConfigState.update {
      it.copy(
        isStreaming = false,
        streamingPartialText = "",
        streamingQueries = emptyList(),
        streamingSources = emptyList(),
        errorMessage = null
      )
    }

    _authenticatedUserId.value = newUserId
    val reloadedSettings = loadSettingsFromPrefs(prefs, nextScope)
    _settingsState.value = reloadedSettings

    // P0-02: Wipe workbench manuscript text, replication code, supplement, metadata, and PDF page bitmaps
    _formState.value = WorkbenchFormState(
      inputModeIndex = _formState.value.inputModeIndex,
      title = "",
      authors = "",
      year = "",
      venueOrCitation = reloadedSettings.defaultVenue,
      manuscriptText = "",
      importedFileName = null,
      importedFormat = ManuscriptInputFormat.TEXT,
      importedWordCount = 0,
      importedPageCount = 0,
      pdfPageBitmaps = emptyList(),
      pdfSourceCachePath = null,
      coverageReport = null,
      importedFileBanner = null,
      replicationCodeFileName = null,
      replicationCodeText = "",
      supplementFileName = null,
      supplementText = "",
      supplementSha256 = "",
      supplementWordCount = 0,
      supplementBoundDraftId = null,
      doiOrArxivQuery = "",
      isFetchingScholarly = false,
      linkedPriorReviewId = null,
      options = reloadedSettings.defaultOptions
    )

    if (!newUserId.isNullOrBlank() &&
      shouldAllowPortfolioSync(
        confidentialLocalOnly = reloadedSettings.confidentialLocalOnly,
        autoSaveToCloud = reloadedSettings.autoSaveToCloud,
        isAutomatic = true
      )
    ) {
      syncPortfolioToCloud(isAutomatic = true)
    }
  }

  /**
   * P1-07: Explicit opt-in one-time recovery flow allowing a signed-in user to move legacy
   * signed-out/anonymous API provider credentials into their authenticated account scope.
   */
  fun adoptAnonymousApiProvidersForCurrentUser() {
    val uid = _authenticatedUserId.value?.takeIf { it.isNotBlank() }
    if (uid == null) {
      _statusBanner.value = "Sign in with Google before recovering legacy API provider credentials."
      return
    }
    val sessionAtStart = sessionGeneration.get()
    viewModelScope.launch {
      val moved = runSuspendCatching {
        localRepository.adoptAnonymousApiProvidersToAccount(uid)
      }.getOrDefault(0)
      if (!canCommitInferenceResult(uid, sessionAtStart, currentOwnerScope(), sessionGeneration.get())) {
        return@launch
      }
      _statusBanner.value = if (moved > 0) {
        "Recovered $moved legacy API provider configuration(s) into your account."
      } else {
        "No legacy signed-out API provider configurations were found."
      }
    }
  }

  /**
   * Explicitly adopts anonymous local drafts created while signed out into the currently
   * authenticated user's scope so they can be viewed and optionally synced to Firestore.
   */
  fun adoptAnonymousReviewsForCurrentUser(reviewIds: Collection<String>? = null) {
    val uid = _authenticatedUserId.value?.takeIf { it.isNotBlank() }
    if (uid == null) {
      _statusBanner.value = "Sign in with Google before adopting local anonymous reports."
      return
    }
    val sessionAtStart = sessionGeneration.get()
    viewModelScope.launch {
      val idsToAdopt = reviewIds?.toList()
        ?: localRepository.getCachedReviewsOnce(ANONYMOUS_OWNER_SCOPE).map { it.id }
      if (idsToAdopt.isEmpty()) {
        _statusBanner.value = "No local anonymous drafts found to adopt."
        return@launch
      }
      if (!canCommitInferenceResult(uid, sessionAtStart, currentOwnerScope(), sessionGeneration.get())) {
        return@launch
      }
      val adoptedCount = runSuspendCatching {
        localRepository.adoptAnonymousReviewsToAccount(idsToAdopt, uid)
      }.getOrDefault(0)
      if (adoptedCount > 0) {
        _statusBanner.value = "Adopted $adoptedCount local anonymous report(s) into your account. Tap Sync Now to upload."
      } else {
        _statusBanner.value = "No local anonymous reports were adopted."
      }
    }
  }

  fun syncPortfolioToCloud() = syncPortfolioToCloud(isAutomatic = false)

  fun syncPortfolioToCloud(isAutomatic: Boolean) {
    val settings = _settingsState.value
    if (settings.confidentialLocalOnly) {
      if (!isAutomatic) {
        _statusBanner.value = "Local-Only Report Storage is active. Disable it in Settings → Cloud to sync to Firestore."
      }
      return
    }
    if (!shouldAllowPortfolioSync(
        confidentialLocalOnly = settings.confidentialLocalOnly,
        autoSaveToCloud = settings.autoSaveToCloud,
        isAutomatic = isAutomatic
      )
    ) {
      return
    }
    val uid = _authenticatedUserId.value?.takeIf { it.isNotBlank() }
    if (uid == null) {
      if (!isAutomatic) {
        _statusBanner.value = "Sign in with Google to sync your paper review portfolio across devices."
      }
      return
    }
    if (_isSyncingPortfolio.value) return
    val initiatingSession = sessionGeneration.get()

    activeSyncJob = viewModelScope.launch {
      _isSyncingPortfolio.value = true
      try {
        // P1-03: Flush dirty offline annotations (bookmarks & personalNotes) BEFORE pulling cloud snapshots
        val dirtyEntities = runSuspendCatching {
          localRepository.getDirtyAnnotationReviews(uid)
        }.getOrDefault(emptyList())
        var syncedAnnotationsCount = 0
        for (dirty in dirtyEntities) {
          if (!canCommitInferenceResult(uid, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
            return@launch
          }
          val isCloudId = dirty.id.isNotBlank() &&
            !dirty.id.startsWith("local_") &&
            !dirty.id.startsWith("sql_")
          if (!isCloudId) continue
          if (dirty.bookmarkDirty) {
            val ackRev = dirty.bookmarkRevision
            val res = repository.updateBookmark(dirty.id, dirty.bookmarked, expectedUserId = uid)
            if (res.isSuccess) {
              runSuspendCatching { localRepository.clearBookmarkDirtyIfRevisionMatches(dirty.id, uid, ackRev) }
              syncedAnnotationsCount++
            }
          }
          if (dirty.personalNotesDirty) {
            val ackRev = dirty.personalNotesRevision
            val res = repository.updatePersonalNotes(dirty.id, dirty.personalNotes, expectedUserId = uid)
            if (res.isSuccess) {
              runSuspendCatching { localRepository.clearPersonalNotesDirtyIfRevisionMatches(dirty.id, uid, ackRev) }
              syncedAnnotationsCount++
            }
          }
          if (dirty.rebuttalsDirty) {
            val ackRev = dirty.rebuttalsRevision
            val res = repository.updateRebuttals(dirty.id, dirty.rebuttalsJson, expectedUserId = uid)
            if (res.isSuccess) {
              runSuspendCatching { localRepository.clearRebuttalsDirtyIfRevisionMatches(dirty.id, uid, ackRev) }
              syncedAnnotationsCount++
            }
          }
        }

        // Strictly scope upload candidates to records already owned by [uid] — NEVER auto-upload
        // anonymous drafts or another user's cached records.
        val scopedSqlReviews = localRepository.getCachedReviewsOnce(uid)
        val candidatePool = (_localReviews.value + scopedSqlReviews)
          .distinctBy { it.id.ifBlank { it.title } }
        val pendingLocal = candidatePool.filter {
          it.userId == uid && (it.id.startsWith("local_") || it.id.startsWith("sql_"))
        }
        var uploadedCount = 0
        for (localItem in pendingLocal) {
          if (!canCommitInferenceResult(uid, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
            return@launch
          }
          val saveResult = repository.createReview(localItem.copy(userId = uid), expectedUserId = uid)
          if (saveResult.isSuccess) {
            val newCloudId = saveResult.getOrThrow()
            uploadedCount++
            val syncedItem = repository.getReviewById(newCloudId, uid).getOrNull()
              ?: localItem.copy(id = newCloudId, userId = uid)
            if (!canCommitInferenceResult(uid, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
              return@launch
            }
            runSuspendCatching {
              localRepository.migrateChatHistory(localItem.id, newCloudId, uid)
              localRepository.removeCachedReview(localItem.id, uid)
              localRepository.cacheReviewOffline(syncedItem, ownerScope = uid)
            }
            _localReviews.update { currentList ->
              currentList.filterNot { it.id == localItem.id }
            }
            if (_selectedDossier.value?.id == localItem.id) {
              _selectedDossier.value = syncedItem
            }
          }
        }
        if (!canCommitInferenceResult(uid, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }
        val refreshResult = repository.getUserReviews(expectedUserId = uid)
        val cloudList = refreshResult.getOrNull().orEmpty()
        if (cloudList.isNotEmpty() &&
          canCommitInferenceResult(uid, initiatingSession, currentOwnerScope(), sessionGeneration.get())
        ) {
          runSuspendCatching {
            localRepository.cacheReviewsOffline(cloudList, ownerScope = uid)
          }
        }
        val totalSynced = cloudList.size
        _statusBanner.value = when {
          uploadedCount > 0 ->
            "Synced $uploadedCount account review(s) to Google Cloud ($totalSynced total in portfolio)."
          syncedAnnotationsCount > 0 ->
            "Synced $syncedAnnotationsCount offline note/bookmark update(s) to Google Cloud ($totalSynced total)."
          else ->
            "Portfolio synced across SQL cache & Google Cloud ($totalSynced dossier(s) up to date)."
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Portfolio sync encountered an error", e)
        if (canCommitInferenceResult(uid, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
          _statusBanner.value = "Sync error: ${e.localizedMessage ?: "Could not reach Firestore"}"
        }
      } finally {
        if (activeSyncJob === coroutineContext[Job]) {
          _isSyncingPortfolio.value = false
          activeSyncJob = null
        }
      }
    }
  }

  fun selectMainTab(index: Int) {
    _activeMainTab.value = index.coerceIn(0, 3)
  }

  fun updateInputModeIndex(index: Int) {
    _formState.update { it.copy(inputModeIndex = index.coerceIn(0, 3)) }
  }

  fun updateDoiOrArxivQuery(query: String) {
    _formState.update { it.copy(doiOrArxivQuery = query) }
  }

  fun setLinkedPriorReviewId(reviewId: String?) {
    val cleanId = reviewId?.trim()?.takeIf { it.isNotBlank() }
    _formState.update { it.copy(linkedPriorReviewId = cleanId) }
  }

  fun updateTitle(value: String) {
    _formState.update {
      it.copy(
        title = value,
        userEditedMetadataFields = it.userEditedMetadataFields + "title",
        metadataNeedsReconfirmation = false
      )
    }
  }

  fun updateAuthors(value: String) {
    _formState.update {
      it.copy(
        authors = value,
        userEditedMetadataFields = it.userEditedMetadataFields + "authors",
        metadataNeedsReconfirmation = false
      )
    }
  }

  fun updateYear(value: String) {
    _formState.update {
      it.copy(
        year = value,
        userEditedMetadataFields = it.userEditedMetadataFields + "year",
        metadataNeedsReconfirmation = false
      )
    }
  }

  fun updateVenue(value: String) {
    _formState.update {
      it.copy(
        venueOrCitation = value,
        userEditedMetadataFields = it.userEditedMetadataFields + "venue",
        metadataNeedsReconfirmation = false
      )
    }
  }

  fun confirmRetainedMetadata() {
    _formState.update { it.copy(metadataNeedsReconfirmation = false) }
  }

  fun updateManuscriptText(value: String) {
    val words = if (value.isBlank()) 0 else value.trim().split(Regex("""\s+""")).size
    _formState.update { current ->
      if (value == current.manuscriptText) return@update current
      val prevLen = current.manuscriptText.length
      val deltaLen = kotlin.math.abs(value.length - prevLen)
      val contentDisjointReplacement = prevLen >= 60 && value.length >= 60 &&
        computeWordOverlapRatio(current.manuscriptText, value) < 0.35
      val isSubstantiveDocumentReplacement = current.importedFileName != null ||
        value.isBlank() ||
        (prevLen >= 80 && deltaLen > (prevLen * 0.40).toInt()) ||
        contentDisjointReplacement
      val updatedCoverage = if (value.isBlank()) {
        DocumentCoverageReport.unknown("Manuscript editor is empty.")
      } else {
        DocumentCoverageReport.forDirectPastedText(value, engine = "Direct Text Editor")
      }
      if (isSubstantiveDocumentReplacement) {
        val keepTitle = "title" in current.userEditedMetadataFields && value.isNotBlank()
        val keepAuthors = "authors" in current.userEditedMetadataFields && value.isNotBlank()
        val keepYear = "year" in current.userEditedMetadataFields && value.isNotBlank()
        val keepVenue = "venue" in current.userEditedMetadataFields && value.isNotBlank()
        val retainedAnyUserMetadata = keepTitle || keepAuthors || keepYear || keepVenue
        current.copy(
          draftId = UUID.randomUUID().toString(),
          title = if (keepTitle) current.title else "",
          authors = if (keepAuthors) current.authors else "",
          year = if (keepYear) current.year else "",
          venueOrCitation = if (keepVenue) current.venueOrCitation else "",
          manuscriptText = value,
          importedFileName = null,
          importedFileBanner = null,
          importedFormat = ManuscriptInputFormat.TEXT,
          importedWordCount = words,
          importedPageCount = (words / 350).coerceAtLeast(1),
          pdfPageBitmaps = emptyList(),
          pdfSourceCachePath = null,
          replicationCodeFileName = null,
          replicationCodeText = "",
          replicationCodeBoundDraftId = null,
          supplementFileName = null,
          supplementText = "",
          supplementWordCount = 0,
          supplementSha256 = "",
          supplementBoundDraftId = null,
          metadataNeedsReconfirmation = retainedAnyUserMetadata,
          coverageReport = updatedCoverage
        )
      } else {
        current.copy(
          manuscriptText = value,
          importedFormat = ManuscriptInputFormat.TEXT,
          importedWordCount = words,
          importedPageCount = (words / 350).coerceAtLeast(1),
          pdfPageBitmaps = emptyList(),
          pdfSourceCachePath = null,
          coverageReport = updatedCoverage
        )
      }
    }
  }

  private fun computeWordOverlapRatio(previousText: String, nextText: String): Double {
    val wordRegex = Regex("""[a-z0-9]{3,}""")
    val prevTokens = wordRegex.findAll(previousText.take(4000).lowercase(java.util.Locale.US))
      .map { it.value }
      .take(250)
      .toSet()
    val nextTokens = wordRegex.findAll(nextText.take(4000).lowercase(java.util.Locale.US))
      .map { it.value }
      .take(250)
      .toSet()
    if (prevTokens.size < 8 || nextTokens.size < 8) return 1.0
    val intersection = prevTokens.count { it in nextTokens }
    val union = prevTokens.size + nextTokens.size - intersection
    return if (union <= 0) 1.0 else intersection.toDouble() / union.toDouble()
  }

  fun updateReplicationCodeText(value: String) {
    _formState.update { current ->
      current.copy(
        replicationCodeText = value,
        replicationCodeBoundDraftId = if (value.isBlank()) null else current.draftId,
        replicationCodeFileName = if (value.isBlank()) null else current.replicationCodeFileName
      )
    }
  }

  fun updatePipelineOptions(transform: (PipelineOptions) -> PipelineOptions) {
    _formState.update { it.copy(options = transform(it.options)) }
  }

  fun updateSettings(transform: (AppSettingsState) -> AppSettingsState) {
    val previous = _settingsState.value
    val updated = transform(previous)
    _settingsState.value = updated
    saveSettingsToPrefs(prefs, updated, currentOwnerScope())
    if (updated.defaultOptions != previous.defaultOptions) {
      _formState.update { form ->
        form.copy(options = updated.defaultOptions)
      }
    }
  }

  fun loadBenchmarkManuscript(sample: BenchmarkManuscript) {
    val words = sample.manuscriptText.trim().split(Regex("""\s+""")).size
    _remoteInferenceConsent.value = null
    _formState.update {
      it.copy(
        draftId = UUID.randomUUID().toString(),
        title = sample.title,
        authors = sample.authors,
        year = sample.year,
        venueOrCitation = sample.venue,
        manuscriptText = sample.manuscriptText,
        importedFileName = "${sample.id}.txt",
        importedFormat = ManuscriptInputFormat.TEXT,
        importedWordCount = words,
        importedPageCount = 1,
        pdfPageBitmaps = emptyList(),
        pdfSourceCachePath = null,
        replicationCodeFileName = null,
        replicationCodeText = "",
        replicationCodeBoundDraftId = null,
        supplementFileName = null,
        supplementText = "",
        supplementWordCount = 0,
        supplementSha256 = "",
        supplementBoundDraftId = null,
        linkedPriorReviewId = null,
        userEditedMetadataFields = emptySet(),
        metadataNeedsReconfirmation = false,
        coverageReport = DocumentCoverageReport.forCompleteText(
          text = sample.manuscriptText,
          engine = "Benchmark Sample Text"
        ),
        importedFileBanner = "Loaded ${sample.badge}",
        options = it.options.copy(isEmpirical = sample.isEmpirical)
      )
    }
    _statusBanner.value = "Loaded sample paper: ${sample.title}"
  }

  fun clearManuscriptForm() {
    _remoteInferenceConsent.value = null
    _formState.update {
      WorkbenchFormState(
        draftId = UUID.randomUUID().toString(),
        inputModeIndex = it.inputModeIndex,
        title = "",
        authors = "",
        year = "",
        venueOrCitation = _settingsState.value.defaultVenue,
        manuscriptText = "",
        importedFileName = null,
        importedWordCount = 0,
        importedPageCount = 0,
        pdfPageBitmaps = emptyList(),
        pdfSourceCachePath = null,
        coverageReport = null,
        importedFileBanner = null,
        replicationCodeFileName = null,
        replicationCodeText = "",
        replicationCodeBoundDraftId = null,
        supplementFileName = null,
        supplementText = "",
        supplementWordCount = 0,
        supplementSha256 = "",
        supplementBoundDraftId = null,
        doiOrArxivQuery = "",
        isFetchingScholarly = false,
        linkedPriorReviewId = null,
        userEditedMetadataFields = emptySet(),
        metadataNeedsReconfirmation = false,
        options = _settingsState.value.defaultOptions
      )
    }
    _statusBanner.value = "Cleared manuscript input."
  }

  /**
   * Session-bound commit helper for asynchronous manuscript extraction:
   * - Refuses to write if the active account or session generation changed mid-extraction.
   * - Assigns a fresh [WorkbenchFormState.draftId] and ALWAYS clears any previously attached
   *   replication code + prior manuscript's source-derived metadata so Paper B can NEVER inherit
   *   Paper A's code or bibliographic identity.
   */
  internal fun applyExtractedManuscriptIfSessionValid(
    extracted: ExtractedManuscriptFile,
    initiatingOwnerScope: String,
    initiatingSessionGen: Long,
    pdfSourceCachePath: String? = null,
    fetchedAuthors: String = "",
    fetchedYear: String = "",
    fetchedVenue: String = ""
  ): Boolean {
    if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
      Log.w(TAG, "Account switched during manuscript extraction; discarding extracted document to prevent cross-account leak.")
      return false
    }
    _remoteInferenceConsent.value = null
    val hadAttachedCode = _formState.value.replicationCodeText.isNotBlank() ||
      _formState.value.replicationCodeFileName != null
    val hadAttachedSupp = _formState.value.supplementText.isNotBlank() ||
      _formState.value.supplementFileName != null
    _formState.update { current ->
      current.copy(
        draftId = UUID.randomUUID().toString(),
        title = extracted.inferredTitle,
        authors = fetchedAuthors,
        year = fetchedYear,
        venueOrCitation = fetchedVenue,
        manuscriptText = extracted.extractedText,
        importedFileName = extracted.fileName,
        importedFormat = extracted.format,
        importedWordCount = extracted.wordCount,
        importedPageCount = extracted.pageCount,
        pdfPageBitmaps = extracted.pdfPageBitmaps,
        pdfSourceCachePath = pdfSourceCachePath,
        replicationCodeFileName = null,
        replicationCodeText = "",
        replicationCodeBoundDraftId = null,
        supplementFileName = null,
        supplementText = "",
        supplementWordCount = 0,
        supplementSha256 = "",
        supplementBoundDraftId = null,
        userEditedMetadataFields = emptySet(),
        metadataNeedsReconfirmation = false,
        coverageReport = extracted.coverageReport,
        importedFileBanner = extracted.summaryNotice
      )
    }
    _statusBanner.value = if (hadAttachedCode || hadAttachedSupp) {
      "${extracted.summaryNotice} Previous attachments were cleared for the new manuscript."
    } else {
      extracted.summaryNotice
    }
    return true
  }

  /**
   * Session-bound commit helper for asynchronous replication-code extraction.
   * Binds the attached code package explicitly to the current [WorkbenchFormState.draftId].
   */
  internal fun applyExtractedCodeIfSessionValid(
    fileName: String,
    codeText: String,
    initiatingOwnerScope: String,
    initiatingSessionGen: Long,
    expectedDraftId: String? = null
  ): Boolean {
    if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
      Log.w(TAG, "Account switched during replication-code extraction; discarding code package to prevent cross-account leak.")
      return false
    }
    val currentDraftId = _formState.value.draftId
    if (!expectedDraftId.isNullOrBlank() && expectedDraftId != currentDraftId) {
      Log.w(TAG, "Manuscript changed during replication-code extraction; discarding code package to prevent cross-manuscript contamination.")
      return false
    }
    _remoteInferenceConsent.value = null
    _formState.update {
      it.copy(
        replicationCodeFileName = fileName,
        replicationCodeText = codeText,
        replicationCodeBoundDraftId = it.draftId,
        options = it.options.copy(enableCodeAudit = true)
      )
    }
    _statusBanner.value = "Attached replication code: $fileName (${codeText.lines().size} lines)"
    return true
  }

  internal fun applyExtractedSupplementIfSessionValid(
    extracted: ExtractedSupplementFile,
    initiatingOwnerScope: String,
    initiatingSessionGen: Long,
    expectedDraftId: String? = null
  ): Boolean {
    if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
      return false
    }
    val currentDraftId = _formState.value.draftId
    if (!expectedDraftId.isNullOrBlank() && expectedDraftId != currentDraftId) {
      return false
    }
    _remoteInferenceConsent.value = null
    _formState.update {
      it.copy(
        supplementFileName = extracted.fileName,
        supplementText = extracted.extractedText,
        supplementFormat = extracted.format,
        supplementWordCount = extracted.wordCount,
        supplementSha256 = extracted.sha256Hex,
        supplementBoundDraftId = it.draftId
      )
    }
    _statusBanner.value = extracted.summaryNotice
    return true
  }

  fun importSupplementFromUri(context: Context, uri: Uri) {
    val initiatingOwnerScope = currentOwnerScope()
    val initiatingSessionGen = sessionGeneration.get()
    val initiatingDraftId = _formState.value.draftId
    activeSupplementImportJob?.cancel()
    activeSupplementImportJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      try {
        _statusBanner.value = "Extracting supplementary material..."
        val result = ManuscriptExtractor.extractSupplementFromUri(context, uri)
        result.onSuccess { supp ->
          applyExtractedSupplementIfSessionValid(
            extracted = supp,
            initiatingOwnerScope = initiatingOwnerScope,
            initiatingSessionGen = initiatingSessionGen,
            expectedDraftId = initiatingDraftId
          )
        }.onFailure { error ->
          if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
            _statusBanner.value = "Could not load supplement: ${error.localizedMessage ?: "Unknown error"}"
          }
        }
      } finally {
        if (activeSupplementImportJob === currentJob) {
          activeSupplementImportJob = null
        }
      }
    }
  }

  fun clearSupplementAttachment() {
    _remoteInferenceConsent.value = null
    _formState.update {
      it.copy(
        supplementFileName = null,
        supplementText = "",
        supplementWordCount = 0,
        supplementSha256 = "",
        supplementBoundDraftId = null
      )
    }
    _statusBanner.value = "Removed supplementary material attachment."
  }

  fun fetchScholarlyDocument(context: Context, rawQuery: String) {
    val cleanQuery = rawQuery.trim()
    if (cleanQuery.isBlank()) {
      _statusBanner.value = "Enter a DOI or arXiv identifier to fetch."
      return
    }
    if (!isNetworkAvailable()) {
      _statusBanner.value = "Internet connection required to query Crossref / arXiv."
      return
    }
    val initiatingOwnerScope = currentOwnerScope()
    val initiatingSessionGen = sessionGeneration.get()
    val renderVision = _settingsState.value.enablePdfVisionPages
    activeScholarlyFetchJob?.cancel()
    activeScholarlyFetchJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      _formState.update { it.copy(doiOrArxivQuery = cleanQuery, isFetchingScholarly = true) }
      try {
        _statusBanner.value = "Resolving DOI / arXiv metadata & open-access PDF..."
        val result = ScholarlyDocumentFetcher.fetchScholarlyDocument(
          context = context,
          rawQuery = cleanQuery,
          ownerScope = initiatingOwnerScope,
          renderPdfBitmaps = renderVision
        )
        if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }
        result.onSuccess { doc ->
          val extracted = doc.extractedManuscript
          if (extracted != null) {
            // Also index cached PDF by manuscript text SHA-256 so DossierDetailView can open it later
            if (doc.cachedPdfFile != null && doc.cachedPdfFile.exists()) {
              val textKey = sha256Hex(extracted.extractedText)
              runSuspendCatching {
                PdfSourceCache.saveUriToCache(context, initiatingOwnerScope, textKey, Uri.fromFile(doc.cachedPdfFile))
              }
            }
            applyExtractedManuscriptIfSessionValid(
              extracted = extracted,
              initiatingOwnerScope = initiatingOwnerScope,
              initiatingSessionGen = initiatingSessionGen,
              pdfSourceCachePath = doc.cachedPdfFile?.absolutePath,
              fetchedAuthors = doc.metadata.authors,
              fetchedYear = doc.metadata.year,
              fetchedVenue = doc.metadata.venueOrCitation
            )
            _statusBanner.value = doc.notice
          } else {
            _formState.update {
              it.copy(
                title = doc.metadata.title.ifBlank { it.title },
                authors = doc.metadata.authors.ifBlank { it.authors },
                year = doc.metadata.year.ifBlank { it.year },
                venueOrCitation = doc.metadata.venueOrCitation.ifBlank { it.venueOrCitation }
              )
            }
            _statusBanner.value = doc.notice
          }
        }.onFailure { err ->
          _statusBanner.value = "Lookup failed: ${err.localizedMessage ?: "Unable to fetch DOI/arXiv."}"
        }
      } finally {
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          _formState.update { it.copy(isFetchingScholarly = false) }
        }
        if (activeScholarlyFetchJob === currentJob) {
          activeScholarlyFetchJob = null
        }
      }
    }
  }

  fun resolvePdfFileForReview(context: Context, review: PaperReview?): File? {
    val scope = currentOwnerScope()
    val form = _formState.value
    // Check currently loaded form PDF first if it matches title or digest
    val loadedPath = form.pdfSourceCachePath
    if (!loadedPath.isNullOrBlank()) {
      val loadedFile = File(loadedPath)
      if (loadedFile.exists() && loadedFile.isFile) {
        if (review == null ||
          (form.title.isNotBlank() && form.title.equals(review.title, ignoreCase = true))
        ) {
          return loadedFile
        }
      }
    }
    if (review == null) return null
    val sha = AnalysisManifest.fromJson(review.analysisManifestJson)?.manuscriptSha256?.trim().orEmpty()
    if (sha.isNotBlank()) {
      val bySha = PdfSourceCache.fileForKey(context, scope, sha)
      if (bySha.exists() && bySha.isFile) return bySha
    }
    val byId = review.id.trim().takeIf { it.isNotBlank() }?.let {
      PdfSourceCache.fileForKey(context, scope, it)
    }
    if (byId != null && byId.exists() && byId.isFile) return byId
    return null
  }

  fun importManuscriptFromUri(context: Context, uri: Uri) {
    val initiatingOwnerScope = currentOwnerScope()
    val initiatingSessionGen = sessionGeneration.get()
    activeImportJob?.cancel()
    activeImportJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      try {
        _statusBanner.value = "Extracting full document text & page coordinates..."
        val renderVision = _settingsState.value.enablePdfVisionPages
        val result = ManuscriptExtractor.extractFromUri(context, uri, renderPdfBitmaps = renderVision)
        result.onSuccess { extracted ->
          val cachedPdfPath = if (extracted.format == ManuscriptInputFormat.PDF) {
            val textSha = sha256Hex(extracted.extractedText)
            PdfSourceCache.saveUriToCache(context, initiatingOwnerScope, textSha, uri)?.absolutePath
          } else {
            null
          }
          applyExtractedManuscriptIfSessionValid(
            extracted = extracted,
            initiatingOwnerScope = initiatingOwnerScope,
            initiatingSessionGen = initiatingSessionGen,
            pdfSourceCachePath = cachedPdfPath
          )
        }.onFailure { error ->
          if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
            Log.e(TAG, "Failed to extract manuscript file", error)
            _statusBanner.value = "Could not extract file: ${error.localizedMessage ?: "Unknown error"}"
          }
        }
      } finally {
        if (activeImportJob === currentJob) {
          activeImportJob = null
        }
      }
    }
  }

  fun importSharedManuscriptText(subject: String?, sharedText: String) {
    val cleaned = sharedText.trim()
    if (cleaned.isBlank()) return
    val words = cleaned.split(Regex("""\s+""")).size
    val inferredTitle = subject?.trim()?.takeIf { it.length in 4..180 }
      ?: cleaned.lineSequence().firstOrNull { it.trim().length in 10..160 }?.trim()
      ?: "Shared Academic Manuscript"
    _remoteInferenceConsent.value = null
    _formState.update { current ->
      current.copy(
        draftId = UUID.randomUUID().toString(),
        inputModeIndex = 1,
        title = inferredTitle,
        authors = "",
        year = "",
        venueOrCitation = "",
        manuscriptText = cleaned,
        importedFileName = "shared_manuscript.txt",
        importedFormat = ManuscriptInputFormat.TEXT,
        importedWordCount = words,
        importedPageCount = (words / 350).coerceAtLeast(1),
        pdfPageBitmaps = emptyList(),
        replicationCodeFileName = null,
        replicationCodeText = "",
        replicationCodeBoundDraftId = null,
        userEditedMetadataFields = emptySet(),
        metadataNeedsReconfirmation = false,
        coverageReport = DocumentCoverageReport.forDirectPastedText(
          text = cleaned,
          engine = "Shared Plain Text"
        ),
        importedFileBanner = "Imported shared text ($words words)"
      )
    }
    _activeMainTab.value = 0
    _statusBanner.value = "Imported shared manuscript text ($words words). Ready to analyze."
  }

  fun importReplicationCodeFromUri(context: Context, uri: Uri) {
    val initiatingOwnerScope = currentOwnerScope()
    val initiatingSessionGen = sessionGeneration.get()
    val initiatingDraftId = _formState.value.draftId
    activeCodeImportJob?.cancel()
    activeCodeImportJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      try {
        _statusBanner.value = "Extracting replication code package (Stage 00_prep_code)..."
        val result = ManuscriptExtractor.extractReplicationCodeFromUri(context, uri)
        result.onSuccess { (fileName, codeText) ->
          applyExtractedCodeIfSessionValid(fileName, codeText, initiatingOwnerScope, initiatingSessionGen, initiatingDraftId)
        }.onFailure { error ->
          if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
            Log.e(TAG, "Failed to extract replication code", error)
            _statusBanner.value = "Could not load code package: ${error.localizedMessage ?: "Unknown error"}"
          }
        }
      } finally {
        if (activeCodeImportJob === currentJob) {
          activeCodeImportJob = null
        }
      }
    }
  }

  fun cancelRunningPipeline() {
    activePipelineJob?.cancel()
    activePipelineJob = null
    _pipelineState.value = PipelineExecutionState.Idle
    _statusBanner.value = "Analysis cancelled."
  }

  fun runAdversarialReviewAndSave() {
    if (activePipelineJob?.isActive == true) return
    val form = _formState.value
    val settings = _settingsState.value
    if (form.manuscriptText.isBlank() && form.pdfPageBitmaps.isEmpty()) {
      _pipelineState.value = PipelineExecutionState.Error(
        "Please import a PDF, Word (.docx/.doc), or Text file—or paste your paper's text—before running the analysis."
      )
      return
    }
    if (!isNetworkAvailable()) {
      _pipelineState.value = PipelineExecutionState.Error(
        "No internet connection detected. Connect to Wi-Fi or mobile data to run the 30-stage AI analysis. Your cached dossiers and PDF exports in Review History remain fully available offline."
      )
      _statusBanner.value = "Offline mode: reconnect to run new AI analyses."
      return
    }

    // Fail-closed provider routing: NEVER silently route to built-in Firebase AI Logic if
    // custom provider mode is enabled and the selected provider/key is unavailable.
    val providerRoute = resolveAiProviderRoute(settings, apiProviders.value)
    val activeExternal = when (providerRoute) {
      is AiProviderRoute.BuiltInKeyless -> null
      is AiProviderRoute.CustomProvider -> providerRoute.provider
      is AiProviderRoute.UnavailableCustomProvider -> {
        _pipelineState.value = PipelineExecutionState.Error(providerRoute.reason)
        _statusBanner.value = providerRoute.reason
        return
      }
    }

    // Capture initiating account & session generation BEFORE inference starts
    val initiatingUid = _authenticatedUserId.value?.takeIf { it.isNotBlank() }
    val initiatingOwnerScope = normalizeOwnerScope(initiatingUid)
    val initiatingSessionGen = sessionGeneration.get()

    // Capture consent digest + vision digest AT THE ANALYSIS BOUNDARY
    val consentAtDispatch = computeRemoteConsentKey(
      form = form,
      providerRoute = providerRoute,
      ownerScope = initiatingOwnerScope,
      sessionGen = initiatingSessionGen,
      enablePdfVisionPages = settings.enablePdfVisionPages
    )
    val consentDigestSha = TamperEvidentAuditLog.sha256Hex(
      "${consentAtDispatch.manuscriptContentSha256}|${consentAtDispatch.replicationCodeSha256}|${consentAtDispatch.supplementSha256}|${consentAtDispatch.pdfVisionDigestSha256}|${consentAtDispatch.providerFingerprint}"
    )
    if (settings.confidentialLocalOnly && _remoteInferenceConsent.value != consentAtDispatch) {
      val msg = "Remote AI inference consent is required for this exact manuscript content, PDF page images, supplement, code attachment, and provider under Local-Only Report Storage."
      _pipelineState.value = PipelineExecutionState.Error(msg)
      _statusBanner.value = msg
      return
    }

    // Strictly enforce draft-bound replication code and supplement at the analysis boundary
    val boundReplicationCode = resolveBoundReplicationCode(form)
    val boundSupplementText = resolveBoundSupplementText(form)
    val boundSupplementSha = resolveBoundSupplementSha256(form)
    val boundSupplementFileName = if (boundSupplementText.isNotBlank()) form.supplementFileName.orEmpty() else ""
    val linkedPrior = form.linkedPriorReviewId?.let { id ->
      val combined = (_localReviews.value + sqlReviewsFlow.value)
      combined.firstOrNull { it.id == id }
    }
    val cleanupHook = LocalReferenceCleanupHook()

    activePipelineJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      _pipelineState.value = PipelineExecutionState.Running(
        stageCode = "00a",
        stageLabel = "Initializing Reviewer2 + PhD-Skills Pipeline...",
        progress = 0.08f
      )
      _followUpState.value = FollowUpQaState.Idle
      _searchGroundingState.value = SearchGroundingUiState.Idle
      try {
        val generatedReview = pipelineService.runAdversarialPipeline(
          title = form.title,
          authors = form.authors,
          year = form.year,
          venueOrCitation = form.venueOrCitation.ifBlank { settings.defaultVenue },
          manuscriptText = form.manuscriptText,
          replicationCodeText = boundReplicationCode,
          supplementText = boundSupplementText,
          supplementFileName = boundSupplementFileName,
          supplementSha256 = boundSupplementSha,
          pdfPageBitmaps = if (settings.enablePdfVisionPages) form.pdfPageBitmaps else emptyList(),
          coverageReport = form.coverageReport ?: if (form.manuscriptText.isNotBlank()) {
            DocumentCoverageReport.forDirectPastedText(
              text = form.manuscriptText,
              engine = "Direct Text Editor"
            )
          } else {
            DocumentCoverageReport.unknown("No text or file coverage report attached")
          },
          reviewStrictness = settings.reviewStrictness,
          options = form.options,
          externalProvider = activeExternal,
          autoFallbackToKeylessFirebase = settings.autoFallbackToKeylessEngine,
          pdfVisionDigestSha256 = consentAtDispatch.pdfVisionDigestSha256,
          consentVerified = !settings.confidentialLocalOnly || _remoteInferenceConsent.value == consentAtDispatch,
          consentDigestAtApproval = consentDigestSha,
          allowInternalModelFallback = settings.autoFallbackToKeylessEngine || providerRoute is AiProviderRoute.BuiltInKeyless,
          remotePayloadCleanupHook = cleanupHook,
          onStageUpdate = { code, label, progress ->
            if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
              _pipelineState.value = PipelineExecutionState.Running(
                stageCode = code,
                stageLabel = label,
                progress = progress
              )
            }
          }
        )

        // Session-bound commit guard: if the account changed or signed out mid-run, discard result
        if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          Log.w(TAG, "Account session switched during pipeline run; discarding result to prevent cross-account contamination.")
          return@launch
        }

        val generatedSha256 = AnalysisManifest.fromJson(generatedReview.analysisManifestJson)
          ?.manuscriptSha256?.trim().orEmpty()
          .ifBlank { sha256Hex(form.manuscriptText) }
        val lineageRevNum = if (linkedPrior != null) (linkedPrior.revisionNumber.coerceAtLeast(1) + 1) else 1
        val lineageCommitment = if (linkedPrior != null) {
          TamperEvidentAuditLog.sha256Hex(
            "lineage_v1|${linkedPrior.id}|${linkedPrior.auditCommitment}|$generatedSha256|$lineageRevNum"
          )
        } else {
          ""
        }
        val priorAttestSig = linkedPrior?.let {
          ServerAttestation.fromJson(it.serverAttestationJson)?.signatureHex.orEmpty()
        }.orEmpty()
        val scopedReview = generatedReview.copy(
          userId = initiatingUid.orEmpty(),
          supersedesReviewId = linkedPrior?.id.orEmpty(),
          revisionNumber = lineageRevNum,
          priorAttestationSha256 = if (priorAttestSig.isNotBlank()) TamperEvidentAuditLog.sha256Hex(priorAttestSig) else "",
          lineageCommitment = lineageCommitment
        )
        val shouldSyncCloud = !settings.confidentialLocalOnly && settings.autoSaveToCloud && initiatingUid != null
        val finalReview = if (shouldSyncCloud) {
          val saveResult = repository.createReview(scopedReview, expectedUserId = initiatingUid!!)
          if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
            return@launch
          }
          if (saveResult.isSuccess) {
            val newId = saveResult.getOrThrow()
            val refreshed = repository.getReviewById(newId, initiatingUid).getOrNull()
            _statusBanner.value = "Analysis complete & saved to Room Offline DB + Cloud Library."
            refreshed ?: scopedReview.copy(id = newId, userId = initiatingUid)
          } else {
            val localId = "local_${UUID.randomUUID()}"
            val fallback = scopedReview.copy(id = localId)
            _localReviews.update { listOf(fallback) + it }
            _statusBanner.value = "Analysis complete (cached in Room Offline Database)."
            fallback
          }
        } else {
          val localId = "local_${UUID.randomUUID()}"
          val localReview = scopedReview.copy(id = localId)
          _localReviews.update { listOf(localReview) + it }
          _statusBanner.value = if (settings.confidentialLocalOnly) {
            "Local-only report storage: saved strictly on-device (no cloud upload; AI analysis used your selected remote provider)."
          } else {
            "Analysis complete & cached in Room Offline Database!"
          }
          localReview
        }

        if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }

        // Persist strictly under the initiating account's ownerScope
        runSuspendCatching {
          localRepository.cacheReviewOffline(finalReview, ownerScope = initiatingOwnerScope)
        }

        _pipelineState.value = PipelineExecutionState.Completed(
          review = finalReview,
          savedToCloud = initiatingUid != null && !finalReview.id.startsWith("local_")
        )
        _selectedDossier.value = finalReview
        _activeMainTab.value = 1
      } catch (e: CancellationException) {
        if (_pipelineState.value is PipelineExecutionState.Running) {
          _pipelineState.value = PipelineExecutionState.Idle
        }
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "Pipeline execution failed", e)
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          _pipelineState.value = PipelineExecutionState.Error(
            Reviewer2PipelineService.formatThrowableDetails(e)
          )
        }
      } finally {
        cleanupHook.cleanupAll("viewmodel_pipeline_exit")
        if (activePipelineJob === currentJob) {
          activePipelineJob = null
        }
      }
    }
  }

  // ==========================================================================
  // TRUSTED SERVER VERIFICATION, DYNAMIC KEYRING ATTESTATION, REBUTTALS & DIFF
  // ==========================================================================

  fun setExecutionEngineMode(mode: ExecutionEngineMode) {
    _executionEngineMode.value = mode
    _serverVerificationState.value = ServerVerificationJobState.Idle
  }

  fun cancelServerVerification() {
    activeServerJob?.cancel()
    activeServerJob = null
    _serverVerificationState.value = ServerVerificationJobState.Idle
    _statusBanner.value = "Trusted server verification cancelled."
  }

  fun dismissServerVerificationPrompt() {
    if (_serverVerificationState.value is ServerVerificationJobState.AwaitingConsentConfirmation ||
      _serverVerificationState.value is ServerVerificationJobState.Error ||
      _serverVerificationState.value is ServerVerificationJobState.Completed
    ) {
      _serverVerificationState.value = ServerVerificationJobState.Idle
    }
  }

  fun refreshAttestationKeyring(context: Context) {
    if (_attestationKeyringState.value.isRefreshing) return
    val initiatingScope = currentOwnerScope()
    val initiatingGen = sessionGeneration.get()
    activeKeyringJob?.cancel()
    activeKeyringJob = viewModelScope.launch {
      _attestationKeyringState.update { it.copy(isRefreshing = true) }
      try {
        val outcome = AttestationKeyRegistryLoader.fetchAndRefreshDynamicKeyring(
          context = context.applicationContext,
          buildConfigPublicKeySpkiB64 = BuildConfig.ATTESTATION_PUBLIC_KEY_SPKI_B64,
          buildConfigKeyId = BuildConfig.ATTESTATION_KEY_ID,
          buildConfigIssuer = BuildConfig.ATTESTATION_ISSUER,
          buildConfigRevokedKeyIds = BuildConfig.ATTESTATION_REVOKED_KEY_IDS
        )
        if (!canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }
        _attestationKeyringState.value = AttestationKeyringUiState(
          isRefreshing = false,
          lastOutcomeDetail = outcome.detail,
          manifestVersion = outcome.manifestVersion,
          activeKeyId = outcome.activeKeyId,
          etag = outcome.etag,
          revokedCount = outcome.revokedKeyIds.size
        )
        _attestationRefreshEpoch.update { it + 1 }
        _statusBanner.value = outcome.detail
      } finally {
        _attestationKeyringState.update { it.copy(isRefreshing = false) }
        activeKeyringJob = null
      }
    }
  }

  fun runTrustedServerVerification(
    context: Context,
    consentConfirmed: Boolean = false,
    revalidationOfReviewId: String? = null
  ) {
    if (activeServerJob?.isActive == true) return
    val uid = _authenticatedUserId.value?.takeIf { it.isNotBlank() }
    if (uid == null) {
      val msg = "Sign in with Google to verify manuscripts on the Trusted Server and receive ECDSA attestations."
      _serverVerificationState.value = ServerVerificationJobState.Error(msg)
      _statusBanner.value = msg
      return
    }
    val form = _formState.value
    val settings = _settingsState.value
    if (settings.confidentialLocalOnly) {
      val msg = "Local-Only Storage is enabled in Settings. Disable it before uploading manuscripts to the Trusted Server."
      _serverVerificationState.value = ServerVerificationJobState.Error(msg)
      _statusBanner.value = msg
      return
    }
    if (form.manuscriptText.isBlank()) {
      val msg = "Import a PDF, Word, Text, or DOI/arXiv manuscript before running server verification."
      _serverVerificationState.value = ServerVerificationJobState.Error(msg)
      return
    }
    if (!isNetworkAvailable()) {
      val msg = "Internet connection required for Trusted Server verification."
      _serverVerificationState.value = ServerVerificationJobState.Error(msg)
      _statusBanner.value = msg
      return
    }

    val boundCode = resolveBoundReplicationCode(form)
    val boundSuppText = resolveBoundSupplementText(form)
    val manuscriptSha = sha256Hex(form.manuscriptText)
    val codeSha = if (boundCode.isNotBlank()) sha256Hex(boundCode) else ""
    val suppSha = if (boundSuppText.isNotBlank()) resolveBoundSupplementSha256(form) else ""
    val visionManifest = PdfVisionHasher.computeManifest(
      bitmaps = if (settings.enablePdfVisionPages) form.pdfPageBitmaps else emptyList(),
      visionEnabled = settings.enablePdfVisionPages,
      selectedPageIndices = form.coverageReport?.visionPageNumbers.orEmpty()
    )

    val serverVisionManifestJson = visionManifest.toJsonString()
    val serverVisionDigest = visionManifest.computeServerManifestDigestSha256()

    if (!consentConfirmed) {
      _serverVerificationState.value = ServerVerificationJobState.AwaitingConsentConfirmation(
        title = form.title.ifBlank { form.importedFileName ?: "Untitled Manuscript" },
        manuscriptSha256 = manuscriptSha,
        codeSha256 = codeSha,
        supplementSha256 = suppSha,
        visionDigestSha256 = serverVisionDigest,
        reviewMode = form.options.reviewMode,
        providerSummary = "Trusted Server Screening Engine V3 (${form.options.reviewMode.shortLabel})",
        linkedPriorReviewId = revalidationOfReviewId ?: form.linkedPriorReviewId
      )
      return
    }

    val initiatingScope = currentOwnerScope()
    val initiatingGen = sessionGeneration.get()
    val effectivePriorId = (revalidationOfReviewId ?: form.linkedPriorReviewId)?.trim()?.takeIf { it.isNotBlank() }
    val appCtx = context.applicationContext

    activeServerJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      try {
        _serverVerificationState.value = ServerVerificationJobState.UploadingArtifacts(
          detail = "Streaming private artifacts & SHA-256 digests...",
          progress = 0.25f
        )
        val usePrivateObjectStore = form.manuscriptText.length > 60_000 ||
          boundCode.length > 20_000 ||
          boundSuppText.length > 20_000
        val storageMode = if (usePrivateObjectStore) {
          UploadStorageMode.PRIVATE_OBJECT_STORE
        } else {
          UploadStorageMode.INLINE_BOUNDED
        }
        val uploadRef = repository.createManuscriptUpload(
          manuscriptText = form.manuscriptText,
          replicationCodeText = boundCode,
          supplementText = boundSuppText,
          pdfVisionManifestJson = serverVisionManifestJson,
          declaredPdfVisionDigestSha256 = serverVisionDigest,
          storageMode = storageMode,
          title = form.title,
          authors = form.authors,
          publicationYear = form.year,
          venueOrCitation = form.venueOrCitation.ifBlank { settings.defaultVenue },
          expectedUserId = uid
        )
        if (!canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }

        _serverVerificationState.value = ServerVerificationJobState.UploadingArtifacts(
          detail = "Recording cryptographic consent bound to ${form.options.reviewMode.shortLabel}...",
          progress = 0.52f
        )
        val consentRef = repository.createConsentRecord(
          uploadRef = uploadRef,
          reviewMode = form.options.reviewMode,
          expectedUserId = uid
        )
        if (!canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }

        _serverVerificationState.value = ServerVerificationJobState.UploadingArtifacts(
          detail = "Enqueuing server analysis job...",
          progress = 0.78f
        )
        val jobId = repository.enqueueAnalysisJob(
          uploadRef = uploadRef,
          consentRef = consentRef,
          reviewMode = form.options.reviewMode,
          revalidationOfReviewId = effectivePriorId,
          expectedUserId = uid
        )
        if (!canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }

        _serverVerificationState.value = ServerVerificationJobState.Queued(
          jobId = jobId,
          detail = "Job $jobId queued on Trusted Server..."
        )

        var terminalSnapshot: com.example.data.repository.AnalysisJobSnapshot? = null
        repository.observeAnalysisJob(jobId, expectedUserId = uid)
          .takeWhile { snap ->
            if (!canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
              false
            } else if (snap == null) {
              true
            } else {
              val st = snap.status.uppercase(Locale.US)
              when (st) {
                "QUEUED", "PENDING" -> {
                  _serverVerificationState.value = ServerVerificationJobState.Queued(
                    jobId = snap.jobId,
                    detail = "Queued in Trusted Server execution queue..."
                  )
                  true
                }
                "RUNNING", "PROCESSING", "IN_PROGRESS" -> {
                  _serverVerificationState.value = ServerVerificationJobState.Running(
                    jobId = snap.jobId,
                    attemptCount = snap.attemptCount,
                    detail = "Running server referee & ECDSA attestation signer (attempt ${snap.attemptCount.coerceAtLeast(1)})..."
                  )
                  true
                }
                "COMPLETED", "FAILED", "ERROR", "DEAD_LETTER", "REJECTED", "CANCELLED" -> {
                  terminalSnapshot = snap
                  false
                }
                else -> {
                  _serverVerificationState.value = ServerVerificationJobState.Running(
                    jobId = snap.jobId,
                    attemptCount = snap.attemptCount,
                    detail = "Server status: ${snap.status}"
                  )
                  true
                }
              }
            }
          }
          .collect { }

        if (!canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }

        val doneSnap = terminalSnapshot
          ?: throw IllegalStateException("Server job observation ended before completion.")
        val doneStatus = doneSnap.status.uppercase(Locale.US)
        if (doneStatus != "COMPLETED" || doneSnap.reviewId.isBlank()) {
          val reason = doneSnap.errorMessage.ifBlank {
            "Server job ended with status ${doneSnap.status} (${doneSnap.errorCode.ifBlank { "UNKNOWN" }})."
          }
          _serverVerificationState.value = ServerVerificationJobState.Error(reason)
          _statusBanner.value = reason
          return@launch
        }

        runSuspendCatching {
          AttestationKeyRegistryLoader.fetchAndRefreshDynamicKeyring(
            context = appCtx,
            buildConfigPublicKeySpkiB64 = BuildConfig.ATTESTATION_PUBLIC_KEY_SPKI_B64,
            buildConfigKeyId = BuildConfig.ATTESTATION_KEY_ID,
            buildConfigIssuer = BuildConfig.ATTESTATION_ISSUER,
            buildConfigRevokedKeyIds = BuildConfig.ATTESTATION_REVOKED_KEY_IDS
          )
        }.onSuccess { _attestationRefreshEpoch.update { it + 1 } }

        val fetchedReview = repository.getReviewById(doneSnap.reviewId, ownerUserId = uid).getOrThrow()
        val withSupp = if (boundSuppText.isNotBlank() && fetchedReview.supplementFileName.isBlank()) {
          fetchedReview.copy(
            supplementFileName = form.supplementFileName.orEmpty(),
            supplementSha256 = suppSha
          )
        } else {
          fetchedReview
        }

        // Preserve local cached PDF copy under the final manuscriptSha256 & reviewId if available
        val cachedFormPdf = form.pdfSourceCachePath?.let { File(it) }?.takeIf { it.exists() }
        if (cachedFormPdf != null) {
          runSuspendCatching {
            val bytes = cachedFormPdf.readBytes()
            val finalSha = AnalysisManifest.fromJson(withSupp.analysisManifestJson)?.manuscriptSha256?.trim().orEmpty()
              .ifBlank { doneSnap.manuscriptSha256.ifBlank { manuscriptSha } }
            PdfSourceCache.saveBytesToCache(appCtx, initiatingScope, finalSha, bytes)
            PdfSourceCache.saveBytesToCache(appCtx, initiatingScope, withSupp.id, bytes)
          }
        }

        runSuspendCatching {
          localRepository.cacheReviewOffline(withSupp, ownerScope = initiatingScope)
        }

        _serverVerificationState.value = ServerVerificationJobState.Completed(withSupp)
        _selectedDossier.value = withSupp
        _activeMainTab.value = 1
        _statusBanner.value = "Trusted Server dossier attested and synced (${withSupp.id.take(8)})."
      } catch (e: CancellationException) {
        if (_serverVerificationState.value !is ServerVerificationJobState.Idle) {
          _serverVerificationState.value = ServerVerificationJobState.Idle
        }
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "Trusted server verification failed", e)
        if (canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
          val msg = Reviewer2PipelineService.formatThrowableDetails(e)
          _serverVerificationState.value = ServerVerificationJobState.Error(msg)
          _statusBanner.value = "Server verification failed: $msg"
        }
      } finally {
        if (activeServerJob === currentJob) {
          activeServerJob = null
        }
      }
    }
  }

  fun revalidateDossierOnServer(context: Context, review: PaperReview) {
    _formState.update { it.copy(linkedPriorReviewId = review.id.ifBlank { null }) }
    setExecutionEngineMode(ExecutionEngineMode.SERVER_VERIFIED)
    val hasDraftText = _formState.value.manuscriptText.isNotBlank() &&
      (_formState.value.title.equals(review.title, ignoreCase = true) || _formState.value.title.isBlank())
    if (hasDraftText) {
      runTrustedServerVerification(context = context, consentConfirmed = false, revalidationOfReviewId = review.id)
    } else {
      _activeMainTab.value = 0
      _statusBanner.value = "Linked prior dossier '${review.title.take(30)}' for server revalidation. Confirm consent or attach revised PDF in Upload."
    }
  }

  fun updateFindingRebuttal(review: PaperReview, updatedItem: FindingRebuttalItem) {
    val ownerScope = currentOwnerScope()
    val activeUid = _authenticatedUserId.value
    val initiatingSession = sessionGeneration.get()
    val normalizedItem = updatedItem.copy(updatedAtMs = System.currentTimeMillis())

    val currentList = activeDossierRebuttals.value.ifEmpty { review.parsedRebuttals() }.toMutableList()
    val existingIdx = currentList.indexOfFirst { it.findingId == normalizedItem.findingId }
    if (existingIdx >= 0) currentList[existingIdx] = normalizedItem else currentList.add(normalizedItem)
    val encoded = FindingRebuttalCodec.encode(currentList)
    val updatedReview = review.copy(rebuttalsJson = encoded)

    _localReviews.update { list ->
      list.map { if (it.id == review.id) updatedReview else it }
    }
    _selectedDossier.update { current ->
      if (current?.id == review.id) updatedReview else current
    }

    val canCloudSync = !activeUid.isNullOrBlank() &&
      !_settingsState.value.confidentialLocalOnly &&
      review.id.isNotBlank() &&
      !review.id.startsWith("local_") &&
      !review.id.startsWith("sql_")

    viewModelScope.launch {
      val ackRev = runSuspendCatching {
        localRepository.upsertFindingRebuttal(
          review = updatedReview,
          item = normalizedItem,
          ownerScope = ownerScope,
          markDirty = true
        )
      }.getOrElse { return@launch }

      if (!canCloudSync) return@launch
      val cloudRes = repository.updateRebuttals(review.id, encoded, expectedUserId = activeUid)
      if (!canCommitInferenceResult(ownerScope, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
        return@launch
      }
      cloudRes.onSuccess {
        runSuspendCatching {
          localRepository.clearRebuttalsDirtyIfRevisionMatches(review.id, ownerScope, ackRev)
        }
      }
    }
  }

  fun aiDraftFindingRebuttal(review: PaperReview, finding: ReviewFinding) {
    if (finding.id in _aiDraftingFindingIds.value) return
    if (!isNetworkAvailable()) {
      _statusBanner.value = "Internet connection required for AI rebuttal drafting."
      return
    }
    val providerRoute = resolveAiProviderRoute(_settingsState.value, apiProviders.value)
    val activeExternal = when (providerRoute) {
      is AiProviderRoute.BuiltInKeyless -> null
      is AiProviderRoute.CustomProvider -> providerRoute.provider
      is AiProviderRoute.UnavailableCustomProvider -> {
        _statusBanner.value = providerRoute.reason
        return
      }
    }

    val initiatingScope = currentOwnerScope()
    val initiatingGen = sessionGeneration.get()
    val existingItem = activeDossierRebuttals.value.firstOrNull { it.findingId == finding.id }
      ?: review.parsedRebuttals().firstOrNull { it.findingId == finding.id }
      ?: FindingRebuttalItem(findingId = finding.id)

    _aiDraftingFindingIds.update { it + finding.id }
    viewModelScope.launch {
      try {
        val result = pipelineService.draftFindingRebuttal(
          review = review,
          finding = finding,
          authorNotes = existingItem.authorResponseText,
          manuscriptChangeLocation = existingItem.manuscriptChangeLocation,
          externalProvider = activeExternal
        )
        if (!canCommitInferenceResult(initiatingScope, initiatingGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }
        result.onSuccess { draftText ->
          val nextStatus = when (existingItem.resolutionStatus) {
            FindingResolutionStatus.OPEN, FindingResolutionStatus.IN_PROGRESS ->
              FindingResolutionStatus.REBUTTAL_DRAFTED
            else -> existingItem.resolutionStatus
          }
          val mergedItem = existingItem.copy(
            resolutionStatus = nextStatus,
            aiDraftedRebuttalText = draftText,
            authorResponseText = existingItem.authorResponseText.ifBlank { draftText },
            updatedAtMs = System.currentTimeMillis()
          )
          updateFindingRebuttal(review, mergedItem)
          _statusBanner.value = "AI rebuttal drafted for ${finding.id}."
        }.onFailure { err ->
          _statusBanner.value = "Could not draft rebuttal: ${err.localizedMessage ?: "AI error"}"
        }
      } finally {
        _aiDraftingFindingIds.update { it - finding.id }
      }
    }
  }

  fun openRevisionDiffAgainst(v2: PaperReview, v1Id: String? = null) {
    val targetV1Id = v1Id?.trim()?.takeIf { it.isNotBlank() }
      ?: v2.supersedesReviewId.trim().takeIf { it.isNotBlank() }
    val ownerScope = currentOwnerScope()
    val activeUid = _authenticatedUserId.value
    viewModelScope.launch {
      val pool = (_localReviews.value + sqlReviewsFlow.value)
        .filter { it.id != v2.id && it.id.isNotBlank() }
        .distinctBy { it.id }

      var prior: PaperReview? = if (targetV1Id != null) {
        pool.firstOrNull { it.id == targetV1Id }
          ?: localRepository.getCachedReviewsOnce(ownerScope).firstOrNull { it.id == targetV1Id }
      } else {
        pool.firstOrNull()
      }

      if (prior == null && targetV1Id != null && !activeUid.isNullOrBlank()) {
        prior = repository.getReviewById(targetV1Id, ownerUserId = activeUid).getOrNull()
      }
      if (prior == null) {
        _statusBanner.value = "No prior manuscript version found to compare against."
        return@launch
      }
      _activeRevisionDiff.value = RevisionDiffEngine.compareVersions(priorV1 = prior, revisedV2 = v2)
    }
  }

  fun dismissRevisionDiff() {
    _activeRevisionDiff.value = null
  }

  fun cacheReviewOfflineNow(review: PaperReview) {
    val ownerScope = currentOwnerScope()
    val sessionAtStart = sessionGeneration.get()
    viewModelScope.launch {
      val ensured = if (review.id.isBlank()) {
        review.copy(id = "sql_${UUID.randomUUID()}", userId = _authenticatedUserId.value.orEmpty())
      } else {
        review
      }
      runSuspendCatching {
        localRepository.cacheReviewOffline(ensured, ownerScope = ownerScope)
      }.onSuccess {
        if (!canCommitInferenceResult(ownerScope, sessionAtStart, currentOwnerScope(), sessionGeneration.get())) {
          return@onSuccess
        }
        _localReviews.update { list ->
          if (list.any { it.id == ensured.id }) list.map { if (it.id == ensured.id) ensured else it } else list + ensured
        }
        if (_selectedDossier.value?.id == review.id || _selectedDossier.value?.id == ensured.id) {
          _selectedDossier.value = ensured
        }
        _statusBanner.value = "Saved '${ensured.title.take(30)}' to Room offline cache."
      }.onFailure { err ->
        _statusBanner.value = "Offline cache failed: ${err.localizedMessage}"
      }
    }
  }

  fun openDossier(review: PaperReview) {
    if (_selectedDossier.value?.id != review.id) {
      activeChatJob?.cancel()
      activeChatJob = null
      activeSearchGroundingJob?.cancel()
      activeSearchGroundingJob = null
      _chatConfigState.update {
        it.copy(
          isStreaming = false,
          streamingPartialText = "",
          streamingQueries = emptyList(),
          streamingSources = emptyList(),
          errorMessage = null
        )
      }
    }
    _selectedDossier.value = review
    _followUpState.value = FollowUpQaState.Idle
    _searchGroundingState.value = SearchGroundingUiState.Idle
    _activeMainTab.value = 1
  }

  fun closeDossier() {
    _activeMainTab.value = 0
  }

  /**
   * P1-01: On-demand retry hydration when a cloud dossier loaded with degraded/unavailable chunks.
   */
  fun retryHydrateSelectedDossier(review: PaperReview) {
    val activeUid = _authenticatedUserId.value?.takeIf { it.isNotBlank() }
    if (activeUid == null || review.id.isBlank() || review.id.startsWith("local_") || review.id.startsWith("sql_")) {
      _statusBanner.value = "Sign in to re-fetch cloud findings chunks for this dossier."
      return
    }
    if (_isRetryingHydration.value) return
    val initiatingSession = sessionGeneration.get()
    viewModelScope.launch {
      _isRetryingHydration.value = true
      try {
        val result = repository.retryHydrateReview(review, expectedUserId = activeUid)
        if (!canCommitInferenceResult(activeUid, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }
        result.onSuccess { hydrated ->
          runSuspendCatching {
            localRepository.cacheReviewOffline(hydrated, ownerScope = activeUid)
          }
          if (_selectedDossier.value?.id == hydrated.id) {
            _selectedDossier.value = hydrated
          }
          _statusBanner.value = if (hydrated.ledgerLoadState == LedgerLoadState.COMPLETE) {
            "Verified findings and full narrative sections re-hydrated from cloud."
          } else {
            "Re-fetch incomplete (${hydrated.ledgerLoadState.name.replace('_', ' ')}). Check connection and retry."
          }
        }.onFailure { err ->
          _statusBanner.value = "Could not re-fetch cloud findings: ${err.localizedMessage ?: "Network unavailable"}"
        }
      } finally {
        _isRetryingHydration.value = false
      }
    }
  }

  fun toggleBookmark(review: PaperReview) {
    val activeUid = _authenticatedUserId.value
    val ownerScope = currentOwnerScope()
    val initiatingSession = sessionGeneration.get()
    val newBookmarked = !review.bookmarked
    _localReviews.update { list ->
      list.map { if (it.id == review.id) it.copy(bookmarked = newBookmarked) else it }
    }
    _selectedDossier.update { current ->
      if (current?.id == review.id) current.copy(bookmarked = newBookmarked) else current
    }
    val isLocalOnly = activeUid.isNullOrBlank() ||
      review.id.startsWith("local_") ||
      review.id.startsWith("sql_") ||
      review.createdAt == null
    viewModelScope.launch {
      // Persist locally FIRST and capture the exact monotonic bookmarkRevision before cloud upload
      val persistedRevision = runSuspendCatching {
        localRepository.updateBookmark(review, bookmarked = newBookmarked, ownerScope = ownerScope)
      }.getOrElse { return@launch }

      if (isLocalOnly) {
        if (canCommitInferenceResult(ownerScope, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
          _statusBanner.value = if (newBookmarked) "Starred in offline Room cache." else "Removed star from offline Room cache."
        }
        return@launch
      }

      // Field-level partial update with strict account-ownership guard & revision-checked ack
      val result = repository.updateBookmark(review.id, newBookmarked, expectedUserId = activeUid)
      if (!canCommitInferenceResult(ownerScope, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
        return@launch
      }
      result.onSuccess {
        runSuspendCatching {
          localRepository.clearBookmarkDirtyIfRevisionMatches(review.id, ownerScope, persistedRevision)
        }
        _statusBanner.value = if (newBookmarked) "Added to starred dossiers." else "Removed from starred dossiers."
      }.onFailure {
        _statusBanner.value = if (newBookmarked) {
          "Starred locally in Room cache (cloud sync pending)."
        } else {
          "Unstarred locally in Room cache (cloud sync pending)."
        }
      }
    }
  }

  fun savePersonalNotes(review: PaperReview, notes: String) {
    val activeUid = _authenticatedUserId.value
    val ownerScope = currentOwnerScope()
    val initiatingSession = sessionGeneration.get()
    _localReviews.update { list ->
      list.map { if (it.id == review.id) it.copy(personalNotes = notes) else it }
    }
    _selectedDossier.update { current ->
      if (current?.id == review.id) current.copy(personalNotes = notes) else current
    }
    val isLocalOnly = activeUid.isNullOrBlank() ||
      review.id.startsWith("local_") ||
      review.id.startsWith("sql_") ||
      review.createdAt == null
    viewModelScope.launch {
      // Persist locally FIRST and capture the exact monotonic personalNotesRevision before cloud upload
      val persistedRevision = runSuspendCatching {
        localRepository.updatePersonalNotes(review, personalNotes = notes, ownerScope = ownerScope)
      }.getOrElse { return@launch }

      if (isLocalOnly) {
        if (canCommitInferenceResult(ownerScope, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
          _statusBanner.value = "Notes saved to Room offline dossier."
        }
        return@launch
      }

      // Field-level partial update with strict account-ownership guard & revision-checked ack
      val result = repository.updatePersonalNotes(review.id, notes, expectedUserId = activeUid)
      if (!canCommitInferenceResult(ownerScope, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
        return@launch
      }
      result.onSuccess {
        runSuspendCatching {
          localRepository.clearPersonalNotesDirtyIfRevisionMatches(review.id, ownerScope, persistedRevision)
        }
        _statusBanner.value = "Referee notes saved to Room & Cloud Library."
      }.onFailure {
        _statusBanner.value = "Notes saved offline to Room cache (cloud sync pending)."
      }
    }
  }

  fun deleteReview(reviewId: String) {
    val activeUid = _authenticatedUserId.value
    val ownerScope = currentOwnerScope()
    val initiatingSession = sessionGeneration.get()
    if (reviewId.isBlank()) return
    val isLocalOnly = reviewId.startsWith("local_") || reviewId.startsWith("sql_") || activeUid.isNullOrBlank()
    if (isLocalOnly) {
      _localReviews.update { list -> list.filterNot { it.id == reviewId } }
      if (_selectedDossier.value?.id == reviewId) {
        activeChatJob?.cancel()
        activeChatJob = null
        activeSearchGroundingJob?.cancel()
        activeSearchGroundingJob = null
        _selectedDossier.value = null
      }
      viewModelScope.launch {
        runSuspendCatching {
          localRepository.removeCachedReview(reviewId, ownerScope)
        }
      }
      _statusBanner.value = "Review dossier deleted from offline Room cache."
      return
    }

    // P1-02 + P1-06: For cloud dossiers, require fail-visible atomic recursive cloud delete
    // (parent + findings_chunks + narrative_chunks) with expectedUserId verification before
    // removing the local record so failed deletions remain visible and retryable.
    viewModelScope.launch {
      val result = repository.deleteReview(reviewId, expectedUserId = activeUid)
      if (!canCommitInferenceResult(ownerScope, initiatingSession, currentOwnerScope(), sessionGeneration.get())) {
        return@launch
      }
      result.onSuccess {
        _localReviews.update { list -> list.filterNot { it.id == reviewId } }
        if (_selectedDossier.value?.id == reviewId) {
          activeChatJob?.cancel()
          activeChatJob = null
          activeSearchGroundingJob?.cancel()
          activeSearchGroundingJob = null
          _selectedDossier.value = null
        }
        runSuspendCatching {
          localRepository.removeCachedReview(reviewId, ownerScope)
        }
        _statusBanner.value = "Review dossier and all cloud chunks deleted."
      }.onFailure { error ->
        _statusBanner.value = "Cloud delete failed (retained to avoid orphaned cloud chunks): ${error.localizedMessage ?: "Check connection and retry."}"
      }
    }
  }

  // ==========================================================================
  // STAGE 03b: Live Google Search Grounding for Citations & Literature
  // ==========================================================================
  fun runStage03bGoogleSearchVerification(review: PaperReview) {
    if (activeSearchGroundingJob?.isActive == true || _searchGroundingState.value is SearchGroundingUiState.Loading) return
    val initiatingOwnerScope = currentOwnerScope()
    val initiatingSessionGen = sessionGeneration.get()
    activeSearchGroundingJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      _searchGroundingState.value = SearchGroundingUiState.Loading
      try {
        val claimsBlock = buildString {
          appendLine("Abstract Summary: ${review.abstractSummary}")
          appendLine("Research Question: ${review.researchQuestion}")
          appendLine("Key Methodology: ${review.keyMethodology}")
          appendLine("Claimed Contributions (00c): ${review.coreContributions}")
        }.trim()

        val result = pipelineService.runGoogleSearchLiteratureVerification(
          title = review.title,
          authors = review.authors,
          year = review.publicationYear,
          venue = review.venueOrCitation,
          claimsAndSummary = claimsBlock
        )
        if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }
        _searchGroundingState.value = SearchGroundingUiState.Success(result)
        // Field-level update so concurrent offline note/bookmark edits are NEVER overwritten
        runSuspendCatching {
          localRepository.updateSearchGroundingReport(
            review = review,
            report = result.summaryText,
            ownerScope = initiatingOwnerScope
          )
        }
        _statusBanner.value = "Stage 03b Google Search Grounding complete (${result.sources.size} web source(s))."
      } catch (e: TimeoutCancellationException) {
        Log.e(TAG, "Google Search Grounding timed out", e)
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          _searchGroundingState.value = SearchGroundingUiState.Error(
            "Stage 03b Google Search Grounding timed out after 90 seconds."
          )
        }
      } catch (e: CancellationException) {
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get()) &&
          _searchGroundingState.value is SearchGroundingUiState.Loading
        ) {
          _searchGroundingState.value = SearchGroundingUiState.Idle
        }
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "Google Search Grounding failed", e)
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          _searchGroundingState.value = SearchGroundingUiState.Error(
            Reviewer2PipelineService.formatThrowableDetails(e)
          )
        }
      } finally {
        if (activeSearchGroundingJob === currentJob) {
          activeSearchGroundingJob = null
        }
      }
    }
  }

  // ==========================================================================
  // MULTI-TURN GEMINI REFEREE CHATBOT (startChat + sendMessageStream + SQL)
  // ==========================================================================
  fun updateChatPersona(persona: ChatbotRolePersona) {
    _chatConfigState.update {
      it.copy(
        selectedPersona = persona,
        enableSearchGrounding = if (persona == ChatbotRolePersona.SEARCH_FACT_CHECKER) true else it.enableSearchGrounding
      )
    }
  }

  fun updateChatModelTier(modelTier: GeminiModelTier) {
    _chatConfigState.update { it.copy(selectedModelTier = modelTier) }
  }

  fun updateChatSearchGrounding(enabled: Boolean) {
    _chatConfigState.update { it.copy(enableSearchGrounding = enabled) }
  }

  fun sendMultiTurnChatMessage(review: PaperReview?, userMessage: String) {
    val trimmed = userMessage.trim()
    if (trimmed.isBlank() || _chatConfigState.value.isStreaming || activeChatJob?.isActive == true) return

    // Fail-closed provider routing for multi-turn chat too
    val providerRoute = resolveAiProviderRoute(_settingsState.value, apiProviders.value)
    val activeExternal = when (providerRoute) {
      is AiProviderRoute.BuiltInKeyless -> null
      is AiProviderRoute.CustomProvider -> providerRoute.provider
      is AiProviderRoute.UnavailableCustomProvider -> {
        _chatConfigState.update { it.copy(errorMessage = providerRoute.reason) }
        _statusBanner.value = providerRoute.reason
        return
      }
    }

    val currentConfig = refereeChatState.value
    val reviewKey = review?.id?.ifBlank { "global_workbench_chat" } ?: "global_workbench_chat"
    val priorHistory = currentConfig.messages.map {
      ChatTurnInput(role = it.role, text = it.text)
    }
    val initiatingOwnerScope = currentOwnerScope()
    val initiatingSessionGen = sessionGeneration.get()

    activeChatJob = viewModelScope.launch {
      val currentJob = coroutineContext[Job]
      // 1. Persist user message to SQLite under initiatingOwnerScope
      runSuspendCatching {
        localRepository.insertChatMessage(
          SqlChatMessageEntity(
            reviewId = reviewKey,
            ownerScope = initiatingOwnerScope,
            role = "user",
            personaId = currentConfig.selectedPersona.id,
            modelTierId = currentConfig.selectedModelTier.modelId,
            content = trimmed
          )
        )
      }

      _chatConfigState.update {
        it.copy(
          isStreaming = true,
          streamingPartialText = "",
          streamingQueries = emptyList(),
          streamingSources = emptyList(),
          errorMessage = null
        )
      }

      var finalReply = ""
      var finalQueries: List<String> = emptyList()
      var finalSources: List<GroundedWebSource> = emptyList()

      try {
        pipelineService.streamMultiTurnRefereeChat(
          review = review,
          history = priorHistory,
          userMessage = trimmed,
          persona = currentConfig.selectedPersona,
          modelTier = currentConfig.selectedModelTier,
          enableSearchGrounding = currentConfig.enableSearchGrounding,
          externalProvider = activeExternal,
          autoFallbackToKeylessFirebase = _settingsState.value.autoFallbackToKeylessEngine
        ).collect { chunk ->
          if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
            return@collect
          }
          finalReply = chunk.partialText
          finalQueries = chunk.searchQueries
          finalSources = chunk.sources
          _chatConfigState.update {
            it.copy(
              isStreaming = true,
              streamingPartialText = chunk.partialText,
              streamingQueries = chunk.searchQueries,
              streamingSources = chunk.sources
            )
          }
        }

        if (!canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          return@launch
        }

        if (finalReply.isNotBlank()) {
          val serializedQueries = finalQueries.joinToString("||")
          val serializedSources = finalSources.joinToString("\n") { "${it.title}|~|${it.url}" }
          runSuspendCatching {
            localRepository.insertChatMessage(
              SqlChatMessageEntity(
                reviewId = reviewKey,
                ownerScope = initiatingOwnerScope,
                role = "model",
                personaId = currentConfig.selectedPersona.id,
                modelTierId = currentConfig.selectedModelTier.modelId,
                content = finalReply,
                searchGroundedQueries = serializedQueries,
                searchGroundedSources = serializedSources
              )
            )
          }
          _chatConfigState.update {
            it.copy(
              isStreaming = false,
              streamingPartialText = "",
              streamingQueries = emptyList(),
              streamingSources = emptyList()
            )
          }
        } else {
          _chatConfigState.update {
            it.copy(
              isStreaming = false,
              errorMessage = "Gemini returned an empty response."
            )
          }
        }
      } catch (e: TimeoutCancellationException) {
        Log.e(TAG, "Multi-turn chat stream timed out", e)
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          _chatConfigState.update {
            it.copy(
              isStreaming = false,
              errorMessage = "Gemini chat response timed out after 90 seconds."
            )
          }
        }
      } catch (e: CancellationException) {
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get()) &&
          activeChatJob === currentJob
        ) {
          _chatConfigState.update {
            it.copy(
              isStreaming = false,
              streamingPartialText = "",
              streamingQueries = emptyList(),
              streamingSources = emptyList()
            )
          }
        }
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "Multi-turn chat stream failed", e)
        if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
          _chatConfigState.update {
            it.copy(
              isStreaming = false,
              errorMessage = Reviewer2PipelineService.formatThrowableDetails(e)
            )
          }
        }
      } finally {
        if (activeChatJob === currentJob) {
          activeChatJob = null
        }
      }
    }
  }

  fun clearMultiTurnChatHistory(review: PaperReview?) {
    activeChatJob?.cancel()
    activeChatJob = null
    val reviewKey = review?.id?.ifBlank { "global_workbench_chat" } ?: "global_workbench_chat"
    val ownerScope = currentOwnerScope()
    viewModelScope.launch {
      runSuspendCatching { localRepository.clearChatHistory(reviewKey, ownerScope) }
      _chatConfigState.update {
        it.copy(
          isStreaming = false,
          streamingPartialText = "",
          streamingQueries = emptyList(),
          streamingSources = emptyList(),
          errorMessage = null
        )
      }
      _statusBanner.value = "Cleared Gemini Referee chat history."
    }
  }

  // ==========================================================================
  // CUSTOM / FREE AI API PROVIDERS & API KEYS MANAGEMENT (ACCOUNT-SCOPED SQL)
  // ==========================================================================
  fun saveOrUpdateApiProvider(entry: AiApiProviderEntry) {
    val ownerScope = currentOwnerScope()
    val sessionAtStart = sessionGeneration.get()
    viewModelScope.launch {
      if (entry.protocolType != ApiProtocolType.FIREBASE_AI_LOGIC_KEYLESS) {
        val urlValidation = runCatching {
          ExternalApiGatewayClient.validateEndpointUrl(entry.baseUrl, resolveDns = false)
        }
        if (urlValidation.isFailure) {
          val msg = urlValidation.exceptionOrNull()?.localizedMessage
            ?: "Invalid provider endpoint URL. HTTPS is required."
          _apiTestResultMessage.value = "❌ $msg"
          _statusBanner.value = msg
          return@launch
        }
      }
      val updatedEntry = entry.copy(
        enabled = entry.apiKey.isNotBlank() || entry.protocolType == ApiProtocolType.FIREBASE_AI_LOGIC_KEYLESS
      )
      val saveOutcome = runSuspendCatching {
        localRepository.upsertApiProvider(updatedEntry, ownerScope)
      }
      if (!canCommitInferenceResult(ownerScope, sessionAtStart, currentOwnerScope(), sessionGeneration.get())) {
        return@launch
      }
      if (saveOutcome.isFailure) {
        val err = saveOutcome.exceptionOrNull()
        val msg = err?.localizedMessage
          ?: "Encrypted credential storage (Android Keystore) is unavailable. Key was not saved."
        _apiTestResultMessage.value = "❌ $msg"
        _statusBanner.value = msg
        return@launch
      }
      if (updatedEntry.apiKey.isNotBlank() &&
        updatedEntry.protocolType != ApiProtocolType.FIREBASE_AI_LOGIC_KEYLESS
      ) {
        updateSettings {
          it.copy(
            activeProviderId = updatedEntry.id,
            useCustomApiProvider = true
          )
        }
      }
      _statusBanner.value = "Saved encrypted API key & HTTPS configuration for ${updatedEntry.serviceName}."
    }
  }

  fun addCustomApiProvider(
    serviceName: String,
    protocolType: ApiProtocolType,
    baseUrl: String,
    modelId: String,
    apiKey: String,
    notes: String
  ) {
    val cleanName = serviceName.trim()
    if (cleanName.isEmpty()) return
    val newEntry = AiApiProviderEntry(
      id = "custom_api_${UUID.randomUUID()}",
      serviceName = cleanName,
      protocolType = protocolType,
      baseUrl = baseUrl.trim().ifBlank { "https://openrouter.ai/api/v1/chat/completions" },
      modelId = modelId.trim().ifBlank { "deepseek/deepseek-r1:free" },
      apiKey = apiKey.trim(),
      isFreeTierPreset = false,
      enabled = apiKey.isNotBlank(),
      notes = notes.trim().ifBlank { "Custom user-added AI API service" }
    )
    saveOrUpdateApiProvider(newEntry)
  }

  fun selectActiveApiProvider(providerId: String) {
    val target = apiProviders.value.find { it.id == providerId } ?: return
    val isKeyless = target.protocolType == ApiProtocolType.FIREBASE_AI_LOGIC_KEYLESS
    updateSettings {
      it.copy(
        activeProviderId = providerId,
        useCustomApiProvider = !isKeyless
      )
    }
    _statusBanner.value = "Active AI Analysis Provider: ${target.serviceName}"
  }

  fun deleteCustomApiProvider(providerId: String) {
    if (providerId == DefaultAiProviderCatalog.BUILTIN_KEYLESS_ID) return
    val ownerScope = currentOwnerScope()
    viewModelScope.launch {
      runSuspendCatching { localRepository.deleteApiProvider(providerId, ownerScope) }
      if (_settingsState.value.activeProviderId == providerId) {
        updateSettings {
          it.copy(
            activeProviderId = DefaultAiProviderCatalog.BUILTIN_KEYLESS_ID,
            useCustomApiProvider = false
          )
        }
      }
      _statusBanner.value = "Removed custom API service."
    }
  }

  fun testApiProviderKey(entry: AiApiProviderEntry) {
    if (_isTestingApiKey.value) return
    val initiatingOwnerScope = currentOwnerScope()
    val initiatingSessionGen = sessionGeneration.get()
    viewModelScope.launch {
      _isTestingApiKey.value = true
      _apiTestResultMessage.value = "Testing connection to ${entry.serviceName} (${entry.modelId})..."
      val result = ExternalApiGatewayClient.testProviderConnection(entry)
      if (canCommitInferenceResult(initiatingOwnerScope, initiatingSessionGen, currentOwnerScope(), sessionGeneration.get())) {
        result.onSuccess { message ->
          _apiTestResultMessage.value = "✅ $message"
          _statusBanner.value = "API key verified for ${entry.serviceName}!"
        }.onFailure { error ->
          _apiTestResultMessage.value = "❌ ${error.localizedMessage ?: "Connection test failed."}"
        }
      }
      _isTestingApiKey.value = false
    }
  }

  fun askFollowUpQuestion(review: PaperReview, question: String) {
    sendMultiTurnChatMessage(review, question)
  }

  fun dismissStatusBanner() {
    _statusBanner.value = null
  }

  override fun onCleared() {
    activePipelineJob?.cancel()
    activeChatJob?.cancel()
    activeSearchGroundingJob?.cancel()
    activeSyncJob?.cancel()
    activeImportJob?.cancel()
    activeCodeImportJob?.cancel()
    activeSupplementImportJob?.cancel()
    activeScholarlyFetchJob?.cancel()
    activeServerJob?.cancel()
    activeKeyringJob?.cancel()
    activePipelineJob = null
    activeChatJob = null
    activeSearchGroundingJob = null
    activeSyncJob = null
    activeImportJob = null
    activeCodeImportJob = null
    activeSupplementImportJob = null
    activeScholarlyFetchJob = null
    activeServerJob = null
    activeKeyringJob = null
    _formState.update { it.copy(pdfPageBitmaps = emptyList()) }
    super.onCleared()
  }

  companion object {
    private const val PREFS_NAME = "paper_critic_settings"

    /**
     * Authoritative session-commit guard: ensures results from an in-flight inference or sync
     * can ONLY commit if both the account owner scope and monotonic session generation still match.
     */
    internal fun canCommitInferenceResult(
      initiatingOwnerScope: String,
      initiatingSessionGen: Long,
      currentOwnerScope: String,
      currentSessionGen: Long
    ): Boolean = initiatingOwnerScope == currentOwnerScope && initiatingSessionGen == currentSessionGen

    /**
     * Fail-closed AI provider router:
     * - When [AppSettingsState.useCustomApiProvider] is false -> [AiProviderRoute.BuiltInKeyless].
     * - When true, the selected provider MUST exist and have a readable, non-blank API key;
     *   otherwise returns [AiProviderRoute.UnavailableCustomProvider] so the caller aborts
     *   loudly instead of silently falling back to built-in Firebase AI Logic.
     */
    internal fun resolveAiProviderRoute(
      settings: AppSettingsState,
      providers: List<AiApiProviderEntry>
    ): AiProviderRoute {
      if (!settings.useCustomApiProvider) {
        return AiProviderRoute.BuiltInKeyless
      }
      val selected = providers.find { it.id == settings.activeProviderId }
        ?: return AiProviderRoute.UnavailableCustomProvider(
          providerId = settings.activeProviderId,
          reason = "Selected custom API provider is not configured for this account. Configure it in Settings → API Keys or switch back to Built-in Keyless Engine."
        )
      if (selected.protocolType == ApiProtocolType.FIREBASE_AI_LOGIC_KEYLESS) {
        return AiProviderRoute.BuiltInKeyless
      }
      if (!selected.enabled || selected.apiKey.isBlank()) {
        return AiProviderRoute.UnavailableCustomProvider(
          providerId = selected.id,
          reason = "Custom API provider '${selected.serviceName}' has no readable API key in this account's encrypted vault. Re-enter the API key in Settings → API Keys or explicitly switch back to Built-in Keyless Engine."
        )
      }
      return AiProviderRoute.CustomProvider(selected)
    }

    internal fun shouldAllowPortfolioSync(
      confidentialLocalOnly: Boolean,
      autoSaveToCloud: Boolean,
      isAutomatic: Boolean
    ): Boolean {
      if (confidentialLocalOnly) return false
      if (isAutomatic && !autoSaveToCloud) return false
      return true
    }

    internal fun resolveBoundReplicationCode(form: WorkbenchFormState): String =
      if (form.replicationCodeText.isNotBlank() && form.replicationCodeBoundDraftId == form.draftId) {
        form.replicationCodeText
      } else {
        ""
      }

    internal fun resolveBoundSupplementText(form: WorkbenchFormState): String =
      if (form.supplementText.isNotBlank() && form.supplementBoundDraftId == form.draftId) {
        form.supplementText
      } else {
        ""
      }

    internal fun resolveBoundSupplementSha256(form: WorkbenchFormState): String =
      if (form.supplementText.isNotBlank() && form.supplementBoundDraftId == form.draftId) {
        form.supplementSha256.ifBlank { sha256Hex(form.supplementText) }
      } else {
        ""
      }

    private fun sha256Hex(text: String): String {
      val digest = java.security.MessageDigest.getInstance("SHA-256")
      return digest.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    internal fun computePdfVisionContentDigest(
      bitmaps: List<Bitmap>,
      visionEnabled: Boolean,
      selectedPageIndices: List<Int> = (1..bitmaps.size).toList()
    ): PdfVisionContentDigest {
      val manifest = com.example.util.PdfVisionHasher.computeManifest(
        bitmaps = bitmaps,
        visionEnabled = visionEnabled,
        selectedPageIndices = selectedPageIndices
      )
      return PdfVisionContentDigest(
        visionEnabled = manifest.visionEnabled,
        bitmapCount = manifest.bitmapCount,
        selectedPageIndices = manifest.selectedPageIndices,
        sha256Hex = manifest.sha256Hex
      )
    }

    internal fun computeRemoteConsentKey(
      form: WorkbenchFormState,
      providerRoute: AiProviderRoute,
      ownerScope: String,
      sessionGen: Long,
      enablePdfVisionPages: Boolean = true
    ): RemoteInferenceConsentRecord {
      val providerFingerprint = when (providerRoute) {
        is AiProviderRoute.BuiltInKeyless -> "firebase_ai_logic_keyless"
        is AiProviderRoute.CustomProvider ->
          "custom:${providerRoute.provider.id}:${providerRoute.provider.baseUrl.trim()}:${providerRoute.provider.modelId.trim()}"
        is AiProviderRoute.UnavailableCustomProvider -> "unavailable:${providerRoute.providerId}"
      }
      val effectiveVisionPages = if (enablePdfVisionPages) {
        val rawPages = form.coverageReport?.visionPageNumbers.orEmpty()
        if (rawPages.size == form.pdfPageBitmaps.size) rawPages else (1..form.pdfPageBitmaps.size).toList()
      } else {
        emptyList()
      }
      val visionDigest = computePdfVisionContentDigest(
        bitmaps = form.pdfPageBitmaps,
        visionEnabled = enablePdfVisionPages,
        selectedPageIndices = effectiveVisionPages
      )
      return RemoteInferenceConsentRecord(
        manuscriptContentSha256 = sha256Hex(form.manuscriptText),
        replicationCodeSha256 = sha256Hex(resolveBoundReplicationCode(form)),
        supplementSha256 = resolveBoundSupplementSha256(form),
        pdfBitmapCount = visionDigest.bitmapCount,
        visionEnabled = visionDigest.visionEnabled,
        selectedVisionPages = visionDigest.selectedPageIndices,
        pdfVisionDigestSha256 = visionDigest.sha256Hex,
        providerFingerprint = providerFingerprint,
        ownerScope = normalizeOwnerScope(ownerScope),
        sessionGeneration = sessionGen
      )
    }

    private fun scopedPrefKey(ownerScope: String, baseKey: String): String =
      "scope_${ownerScope}_$baseKey"

    internal fun loadSettingsFromPrefs(
      prefs: SharedPreferences?,
      ownerScope: String = ANONYMOUS_OWNER_SCOPE
    ): AppSettingsState {
      if (prefs == null) return AppSettingsState()
      val safeScope = normalizeOwnerScope(ownerScope)
      val themeName = prefs.getString("themeMode", ThemeModePreference.IOS_LIGHT.name)
      val themeMode = ThemeModePreference.entries.find { it.name == themeName }
        ?: ThemeModePreference.IOS_LIGHT
      val reviewMode = ReviewMode.fromNameOrDefault(
        prefs.getString("opt_reviewMode", ReviewMode.POST_PUBLICATION_APPRAISAL.name)
      )
      // Provider & cloud-sync privacy settings are strictly scoped per account
      val useCustomProvider = prefs.getBoolean(scopedPrefKey(safeScope, "useCustomApiProvider"), false)
      val autoFallback = prefs.getBoolean(scopedPrefKey(safeScope, "autoFallbackToKeylessEngine"), false)
      val activeProviderId = prefs.getString(
        scopedPrefKey(safeScope, "activeProviderId"),
        DefaultAiProviderCatalog.BUILTIN_KEYLESS_ID
      ) ?: DefaultAiProviderCatalog.BUILTIN_KEYLESS_ID
      val autoSaveToCloud = prefs.getBoolean(scopedPrefKey(safeScope, "autoSaveToCloud"), true)
      val confidentialLocalOnly = prefs.getBoolean(scopedPrefKey(safeScope, "confidentialLocalOnly"), false)

      return AppSettingsState(
        themeMode = themeMode,
        compactDossierMode = prefs.getBoolean("compactDossierMode", false),
        monospaceEquations = prefs.getBoolean("monospaceEquations", true),
        reviewStrictness = prefs.getString("reviewStrictness", "BALANCED_AREA_CHAIR")
          ?: "BALANCED_AREA_CHAIR",
        autoSaveToCloud = autoSaveToCloud,
        confidentialLocalOnly = confidentialLocalOnly,
        enablePdfVisionPages = prefs.getBoolean("enablePdfVisionPages", true),
        enableLegalScreen = prefs.getBoolean("enableLegalScreen", true),
        enableGrimStatsCheck = prefs.getBoolean("enableGrimStatsCheck", true),
        useCustomApiProvider = useCustomProvider,
        autoFallbackToKeylessEngine = autoFallback,
        activeProviderId = activeProviderId,
        defaultVenue = prefs.getString("defaultVenue", "Top-Tier Peer-Reviewed Journal / Conference")
          ?: "Top-Tier Peer-Reviewed Journal / Conference",
        defaultOptions = PipelineOptions(
          isEmpirical = prefs.getBoolean("opt_isEmpirical", true),
          enableMathAudit = prefs.getBoolean("opt_enableMathAudit", true),
          enableCodeAudit = prefs.getBoolean("opt_enableCodeAudit", true),
          enableEditorNote = prefs.getBoolean("opt_enableEditorNote", true),
          enableCopyeditWriterMode = prefs.getBoolean("opt_enableCopyeditWriterMode", true),
          reviewMode = reviewMode
        ),
        reportTextScale = prefs.getFloat("reportTextScale", 1.0f)
      )
    }

    internal fun saveSettingsToPrefs(
      prefs: SharedPreferences?,
      state: AppSettingsState,
      ownerScope: String = ANONYMOUS_OWNER_SCOPE
    ) {
      val safeScope = normalizeOwnerScope(ownerScope)
      prefs?.edit()?.apply {
        putString("themeMode", state.themeMode.name)
        putBoolean("compactDossierMode", state.compactDossierMode)
        putBoolean("monospaceEquations", state.monospaceEquations)
        putString("reviewStrictness", state.reviewStrictness)
        putBoolean(scopedPrefKey(safeScope, "autoSaveToCloud"), state.autoSaveToCloud)
        putBoolean(scopedPrefKey(safeScope, "confidentialLocalOnly"), state.confidentialLocalOnly)
        putBoolean("enablePdfVisionPages", state.enablePdfVisionPages)
        putBoolean("enableLegalScreen", state.enableLegalScreen)
        putBoolean("enableGrimStatsCheck", state.enableGrimStatsCheck)
        putBoolean(scopedPrefKey(safeScope, "useCustomApiProvider"), state.useCustomApiProvider)
        putBoolean(scopedPrefKey(safeScope, "autoFallbackToKeylessEngine"), state.autoFallbackToKeylessEngine)
        putString(scopedPrefKey(safeScope, "activeProviderId"), state.activeProviderId)
        putString("defaultVenue", state.defaultVenue)
        putBoolean("opt_isEmpirical", state.defaultOptions.isEmpirical)
        putBoolean("opt_enableMathAudit", state.defaultOptions.enableMathAudit)
        putBoolean("opt_enableCodeAudit", state.defaultOptions.enableCodeAudit)
        putBoolean("opt_enableEditorNote", state.defaultOptions.enableEditorNote)
        putBoolean("opt_enableCopyeditWriterMode", state.defaultOptions.enableCopyeditWriterMode)
        putString("opt_reviewMode", state.defaultOptions.reviewMode.name)
        putFloat("reportTextScale", state.reportTextScale)
        apply()
      }
    }

    fun factory(currentUserId: String?) = viewModelFactory {
      initializer {
        val app = checkNotNull(this[APPLICATION_KEY]) {
          "APPLICATION_KEY missing from CreationExtras"
        }
        val databaseId = app.getString(R.string.firestore_database_id)
        val db = FirebaseFirestore.getInstance(databaseId)
        val sqlDatabase = PaperCriticSqlDatabase.getDatabase(app)
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        PaperCriticViewModel(
          repository = ReviewRepository(db),
          localRepository = LocalReviewRepository(sqlDatabase.sqlDao()),
          pipelineService = Reviewer2PipelineService(),
          prefs = prefs,
          initialUserId = currentUserId,
          isNetworkAvailable = { NetworkHealthChecker.isInternetReachable(app) }
        )
      }
    }
  }
}
