package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.ai.ChatbotRolePersona
import com.example.data.ai.GeminiModelTier
import com.example.data.ai.GroundedWebSource
import com.example.data.ai.epistemic.FlawSeverityTier
import com.example.data.ai.epistemic.ReportingStatus
import com.example.data.ai.referee.AbstentionResult
import com.example.data.ai.referee.AnalysisManifest
import com.example.data.ai.referee.AttestationVerificationState
import com.example.data.ai.referee.AuditLogVerificationStatus
import com.example.data.ai.referee.DocumentReadinessAssessment
import com.example.data.ai.referee.RefereeCoverageMetrics
import com.example.data.ai.referee.RefereeDecision
import com.example.data.ai.referee.ServerAttestation
import com.example.data.ai.referee.TamperEvidentAuditLog
import com.example.data.model.FindingStatus
import com.example.data.model.LedgerLoadState
import com.example.data.model.PaperReview
import com.example.data.model.PaperReviewRubric
import com.example.data.model.ReviewFinding
import com.example.data.model.ScoreStatus
import com.example.ui.components.EditorialMetricPill
import com.example.ui.components.IosCredibilityArcGauge
import com.example.ui.components.IosGroupedCard
import com.example.ui.components.IosInsetDivider
import com.example.ui.components.IosSecondarySquircleButton
import com.example.ui.components.IosSegmentedControl
import com.example.ui.components.IosSettingToggleRow
import com.example.ui.components.IosSixAxisRadarChart
import com.example.ui.components.IosSquircleButton
import com.example.ui.components.IosSquircleIconBadge
import com.example.ui.components.IosSubTabBar
import com.example.ui.components.IosSubTabEntry
import com.example.ui.components.LocalNeumorphicPalette
import com.example.ui.components.NeuStackedLedgerBar
import com.example.ui.components.SquircleShape
import com.example.ui.components.neuRaised
import com.example.ui.components.neuRecessed
import com.example.ui.theme.CupertinoAmber
import com.example.ui.theme.CupertinoBlue
import com.example.ui.theme.CupertinoGreen
import com.example.ui.theme.CupertinoIndigo
import com.example.ui.theme.CupertinoRed
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.PlayfairDisplayFamily
import com.example.ui.viewmodel.FollowUpQaState
import com.example.ui.viewmodel.RefereeChatMessageUi
import com.example.ui.viewmodel.RefereeChatUiState
import com.example.ui.viewmodel.SearchGroundingUiState
import com.example.util.CalloutTone
import com.example.util.DossierFormattingEngine
import com.example.util.PdfExportScope
import com.example.util.PdfReportExporter
import com.example.util.ReportBlock
import com.example.util.SeverityLevel
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun OutputTabScreen(
  review: PaperReview?,
  allReviews: List<PaperReview>,
  offlineCachedIds: Set<String> = emptySet(),
  followUpState: FollowUpQaState,
  refereeChatState: RefereeChatUiState = RefereeChatUiState(),
  searchGroundingState: SearchGroundingUiState = SearchGroundingUiState.Idle,
  reportTextScale: Float,
  onSelectReview: (PaperReview) -> Unit,
  onGoToAnalyze: () -> Unit,
  onToggleBookmark: (PaperReview) -> Unit,
  onSaveOfflineCache: (PaperReview) -> Unit = {},
  onSavePersonalNotes: (PaperReview, String) -> Unit,
  onDeleteReview: (String) -> Unit,
  onAskFollowUp: (PaperReview, String) -> Unit,
  onSendChatMessage: (PaperReview?, String) -> Unit = { rev, msg ->
    if (rev != null) onAskFollowUp(rev, msg)
  },
  onClearChatHistory: (PaperReview?) -> Unit = {},
  onUpdateChatPersona: (ChatbotRolePersona) -> Unit = {},
  onUpdateChatModelTier: (GeminiModelTier) -> Unit = {},
  onUpdateChatSearchGrounding: (Boolean) -> Unit = {},
  onRunGoogleSearchVerification: (PaperReview) -> Unit = {},
  isRetryingHydration: Boolean = false,
  onRetryHydration: (PaperReview) -> Unit = {},
  onRequestServerRevalidation: ((PaperReview) -> Unit)? = null
) {
  val activeReview = review ?: allReviews.firstOrNull()
  var emptyModeTab by rememberSaveable { mutableIntStateOf(0) }
  var chatDraft by rememberSaveable { mutableStateOf("") }

  if (activeReview == null) {
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 14.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      item {
        IosSegmentedControl(
          items = listOf("30-Stage Dossier Output", "Multi-Turn Gemini Chat"),
          selectedIndex = emptyModeTab,
          onSelect = { emptyModeTab = it }
        )
      }

      if (emptyModeTab == 0) {
        item {
          IosGroupedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
              modifier = Modifier.fillMaxWidth(),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              IosSquircleIconBadge(
                icon = Icons.Default.Analytics,
                tint = CupertinoBlue,
                size = 48.dp,
                cornerRadius = 10.dp
              )
              Text(
                text = "No Paper Analysed Yet",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
              )
              Text(
                text = "Import a PDF, Word (.docx/.doc), or Text manuscript in the Upload tab to generate a complete 30-stage critical referee report, or switch above to chat directly with the Multi-Turn Gemini Referee.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
              IosSquircleButton(
                text = "Go to Upload Tab",
                onClick = onGoToAnalyze,
                icon = Icons.Default.AutoAwesome,
                containerColor = CupertinoBlue,
                cornerRadius = 10.dp,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("output_empty_go_analyze_button")
              )
            }
          }
        }
      } else {
        item {
          MultiTurnGeminiChatbotCard(
            chatState = refereeChatState,
            inputDraft = chatDraft,
            onInputDraftChange = { chatDraft = it },
            onSendMessage = {
              if (chatDraft.isNotBlank()) {
                onSendChatMessage(null, chatDraft)
                chatDraft = ""
              }
            },
            onClearHistory = { onClearChatHistory(null) },
            onSelectPersona = onUpdateChatPersona,
            onSelectModelTier = onUpdateChatModelTier,
            onToggleSearchGrounding = onUpdateChatSearchGrounding
          )
        }
      }
    }
    return
  }

  DossierDetailView(
    review = activeReview,
    recentReviews = allReviews.take(6),
    isCachedOffline = activeReview.id in offlineCachedIds,
    followUpState = followUpState,
    refereeChatState = refereeChatState,
    searchGroundingState = searchGroundingState,
    reportTextScale = reportTextScale,
    onSelectReview = onSelectReview,
    onBackToAnalyze = onGoToAnalyze,
    onToggleBookmark = { onToggleBookmark(activeReview) },
    onSaveOfflineCache = { onSaveOfflineCache(activeReview) },
    onSavePersonalNotes = { notes -> onSavePersonalNotes(activeReview, notes) },
    onDelete = { onDeleteReview(activeReview.id) },
    onAskFollowUp = { q -> onAskFollowUp(activeReview, q) },
    onSendChatMessage = { msg -> onSendChatMessage(activeReview, msg) },
    onClearChatHistory = { onClearChatHistory(activeReview) },
    onUpdateChatPersona = onUpdateChatPersona,
    onUpdateChatModelTier = onUpdateChatModelTier,
    onUpdateChatSearchGrounding = onUpdateChatSearchGrounding,
    onRunGoogleSearchVerification = { onRunGoogleSearchVerification(activeReview) },
    isRetryingHydration = isRetryingHydration,
    onRetryHydration = { onRetryHydration(activeReview) },
    onRequestServerRevalidation = onRequestServerRevalidation?.let { cb -> { cb(activeReview) } }
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DossierDetailView(
  review: PaperReview,
  recentReviews: List<PaperReview> = emptyList(),
  isCachedOffline: Boolean = true,
  followUpState: FollowUpQaState,
  refereeChatState: RefereeChatUiState = RefereeChatUiState(),
  searchGroundingState: SearchGroundingUiState = SearchGroundingUiState.Idle,
  reportTextScale: Float = 1.0f,
  onSelectReview: (PaperReview) -> Unit = {},
  onBackToAnalyze: () -> Unit,
  onToggleBookmark: () -> Unit,
  onSaveOfflineCache: () -> Unit = {},
  onSavePersonalNotes: (String) -> Unit,
  onDelete: () -> Unit,
  onAskFollowUp: (String) -> Unit,
  onSendChatMessage: (String) -> Unit = onAskFollowUp,
  onClearChatHistory: () -> Unit = {},
  onUpdateChatPersona: (ChatbotRolePersona) -> Unit = {},
  onUpdateChatModelTier: (GeminiModelTier) -> Unit = {},
  onUpdateChatSearchGrounding: (Boolean) -> Unit = {},
  onRunGoogleSearchVerification: () -> Unit = {},
  isRetryingHydration: Boolean = false,
  onRetryHydration: () -> Unit = {},
  onRequestServerRevalidation: (() -> Unit)? = null
) {
  BackHandler { onBackToAnalyze() }

  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var isExportingPdf by remember { mutableStateOf(false) }
  var selectedSectionTab by rememberSaveable { mutableIntStateOf(0) }
  var overviewSubSegment by rememberSaveable { mutableIntStateOf(0) }
  var redBlueSubSegment by rememberSaveable { mutableIntStateOf(0) }
  var mathCodeSubSegment by rememberSaveable { mutableIntStateOf(0) }
  var editorCopySubSegment by rememberSaveable { mutableIntStateOf(0) }

  var followUpInput by rememberSaveable { mutableStateOf("") }
  var showDeleteConfirm by remember { mutableStateOf(false) }
  var showDossierSearch by rememberSaveable { mutableStateOf(false) }
  var dossierSearchQuery by rememberSaveable { mutableStateOf("") }
  var authorNotesDraft by remember(review.id, review.personalNotes) {
    mutableStateOf(review.personalNotes)
  }

  val dossierSearchMatches = remember(review, dossierSearchQuery) {
    DossierFormattingEngine.searchDossier(review, dossierSearchQuery)
  }

  if (showDeleteConfirm) {
    val cleanTitle = DossierFormattingEngine.normalizeTitle(review.title)
    AlertDialog(
      onDismissRequest = { showDeleteConfirm = false },
      title = { Text("Delete Referee Dossier?", fontWeight = FontWeight.Bold) },
      text = {
        Text(
          "Permanently delete \"$cleanTitle\" from your offline Room cache and cloud portfolio? This cannot be undone."
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            showDeleteConfirm = false
            onDelete()
          },
          modifier = Modifier.testTag("confirm_delete_dossier_button")
        ) {
          Text("Delete", color = CupertinoRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(
          onClick = { showDeleteConfirm = false },
          modifier = Modifier.testTag("cancel_delete_dossier_button")
        ) {
          Text("Cancel")
        }
      }
    )
  }

  val tabRubric = remember(
    review.id,
    review.credibilityScore,
    review.methodologyScore,
    review.significanceScore,
    review.clarityScore,
    review.originalityScore,
    review.mathRigorScore,
    review.reproducibilityScore,
    review.verdict,
    review.scoreStatus
  ) {
    review.toRubric()
  }
  val sectionTabs = listOf(
    IosSubTabEntry("Rubric", Icons.Default.Gavel, if (!tabRubric.isAssessed) "N/A" else "${tabRubric.overallCredibilityScore}%"),
    IosSubTabEntry("Red/Blue", Icons.Default.Security, "01a–03c"),
    IosSubTabEntry("Quant", Icons.Default.Functions, "01e/02a"),
    IosSubTabEntry("Editor", Icons.Default.EditNote, "08b/09c"),
    IosSubTabEntry(
      "Chat",
      Icons.Default.Forum,
      if (refereeChatState.messages.isNotEmpty()) "${refereeChatState.messages.size}" else "AI"
    ),
    IosSubTabEntry("PDF", Icons.Default.PictureAsPdf, "A4")
  )

  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .testTag("dossier_detail_list"),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
    verticalArrangement = Arrangement.spacedBy(15.dp)
  ) {
    // Quick switcher if user has multiple analysed papers
    if (recentReviews.size > 1) {
      item {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
          Text(
            text = "ANALYSED PAPERS (SQL + CLOUD PORTFOLIO)",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
          )
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            recentReviews.forEach { itemReview ->
              val isSelected = itemReview.id == review.id && review.id.isNotBlank()
              val squircle = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
              Box(
                modifier = Modifier
                  .clip(squircle)
                  .background(
                    if (isSelected) CupertinoBlue
                    else MaterialTheme.colorScheme.surface
                  )
                  .border(
                    width = 0.75.dp,
                    color = if (isSelected) CupertinoBlue
                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    shape = squircle
                  )
                  .clickable { onSelectReview(itemReview) }
                  .padding(horizontal = 11.dp, vertical = 7.dp)
              ) {
                val chipTitle = DossierFormattingEngine.normalizeTitle(itemReview.title)
                Text(
                  text = chipTitle.take(28) + if (chipTitle.length > 28) "…" else "",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface
                )
              }
            }
          }
        }
      }
    }

    // Top Dossier Verdict Card (Sharp iOS Squircle Card)
    item {
      IosGroupedCard {
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            val backShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
            Box(
              modifier = Modifier
                .size(38.dp)
                .clip(backShape)
                .background(CupertinoBlue.copy(alpha = 0.12f))
                .border(0.6.dp, CupertinoBlue.copy(alpha = 0.30f), backShape)
                .clickable { onBackToAnalyze() }
                .testTag("dossier_back_button"),
              contentAlignment = Alignment.Center
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "New Analysis",
                tint = CupertinoBlue,
                modifier = Modifier.size(18.dp)
              )
            }
            val headerRefereeDecision = remember(review.id, review.refereeDecision) {
              RefereeDecision.fromNameOrNull(review.refereeDecision)
            }
            val effectiveHeaderVerdict = remember(review.verdict, headerRefereeDecision, review.reviewMode) {
              if (headerRefereeDecision != null) {
                com.example.data.ai.Reviewer2PipelineService.mapRefereeDecisionToModeVerdict(
                  decision = headerRefereeDecision,
                  reviewMode = review.resolvedReviewMode(),
                  domainAppraisal = null,
                  preOrchestratorVerdict = review.verdict,
                  compositeScore = review.toRubric().overallCredibilityScore
                )
              } else {
                review.verdict
              }
            }
            FlowRow(
              modifier = Modifier.weight(1f),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              VerdictSquircleBadge(decision = effectiveHeaderVerdict)
              TrackSquircleBadge(isEmpirical = review.isEmpirical)
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
          ) {
            IconButton(
              onClick = { showDossierSearch = !showDossierSearch },
              modifier = Modifier.testTag("dossier_search_toggle_button")
            ) {
              Icon(
                imageVector = if (showDossierSearch) Icons.Default.Close else Icons.Default.Search,
                contentDescription = "Search inside dossier",
                tint = if (showDossierSearch) CupertinoBlue else MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            IconButton(
              onClick = {
                if (!isExportingPdf) {
                  isExportingPdf = true
                  scope.launch {
                    val res = PdfReportExporter.exportAndSharePdf(context, review)
                    isExportingPdf = false
                    res.onFailure { err ->
                      Toast.makeText(
                        context,
                        "PDF export failed: ${err.localizedMessage}",
                        Toast.LENGTH_SHORT
                      ).show()
                    }
                  }
                }
              },
              enabled = !isExportingPdf,
              modifier = Modifier.testTag("share_pdf_dossier_button")
            ) {
              Icon(
                imageVector = Icons.Default.PictureAsPdf,
                contentDescription = "Export & Share PDF",
                tint = CupertinoRed
              )
            }
            IconButton(
              onClick = onToggleBookmark,
              modifier = Modifier.testTag("pin_dossier_button")
            ) {
              Icon(
                imageVector = if (review.bookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                contentDescription = "Bookmark Review",
                tint = if (review.bookmarked) CupertinoBlue else MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            IconButton(
              onClick = {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                  type = "text/plain"
                  putExtra(Intent.EXTRA_SUBJECT, "Referee Report: ${DossierFormattingEngine.normalizeTitle(review.title)}")
                  putExtra(Intent.EXTRA_TEXT, review.formattedDossier)
                }
                context.startActivity(Intent.createChooser(sendIntent, "Share Referee Report"))
              },
              modifier = Modifier.testTag("share_dossier_button")
            ) {
              Icon(
                imageVector = Icons.Default.Share,
                contentDescription = "Share Report",
                tint = CupertinoBlue
              )
            }
            if (review.id.isNotBlank()) {
              IconButton(
                onClick = { showDeleteConfirm = true },
                modifier = Modifier.testTag("delete_dossier_button")
              ) {
                Icon(
                  imageVector = Icons.Default.DeleteOutline,
                  contentDescription = "Delete Report",
                  tint = CupertinoRed
                )
              }
            }
          }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Room Offline SQLite Status Chip
        val cachePillShape = SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f)
        val cacheColor = if (isCachedOffline) CupertinoGreen else CupertinoAmber
        Row(
          modifier = Modifier
            .clip(cachePillShape)
            .background(cacheColor.copy(alpha = 0.11f))
            .border(0.6.dp, cacheColor.copy(alpha = 0.35f), cachePillShape)
            .clickable { onSaveOfflineCache() }
            .padding(horizontal = 8.dp, vertical = 3.5.dp)
            .testTag("dossier_offline_cache_badge"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
          Icon(
            imageVector = Icons.Default.OfflinePin,
            contentDescription = "Offline Room Cache Status",
            tint = cacheColor,
            modifier = Modifier.size(13.dp)
          )
          Text(
            text = if (isCachedOffline) "ROOM SQLITE CACHED (OFFLINE READY)" else "TAP TO CACHE FOR OFFLINE ACCESS",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            color = cacheColor
          )
        }

        val refereeDecision = remember(review.id, review.refereeDecision) {
          RefereeDecision.fromNameOrNull(review.refereeDecision)
        }
        val abstentionResult = remember(review.id, review.abstentionSummaryJson) {
          AbstentionResult.fromJson(review.abstentionSummaryJson)
        }
        val analysisManifest = remember(review.id, review.analysisManifestJson) {
          AnalysisManifest.fromJson(review.analysisManifestJson)
        }
        val readinessAssessment = remember(review.id, review.readinessSummaryJson) {
          DocumentReadinessAssessment.fromJson(review.readinessSummaryJson)
        }
        val auditVerification = remember(
          review.id,
          review.auditLogJson,
          review.auditCommitment,
          analysisManifest?.analysisId,
          analysisManifest?.manuscriptSha256
        ) {
          TamperEvidentAuditLog.verifyAuditLog(
            auditLogJson = review.auditLogJson,
            commitment = review.auditCommitment,
            expectedAnalysisId = analysisManifest?.analysisId.orEmpty(),
            expectedManuscriptSha256 = analysisManifest?.manuscriptSha256.orEmpty()
          )
        }
        val refereeCoverage = remember(review.id, review.refereeCoverageJson) {
          RefereeCoverageMetrics.fromJson(review.refereeCoverageJson)
        }

        if (refereeDecision != null) {
          Spacer(modifier = Modifier.height(6.dp))
          val refColor = when {
            refereeDecision.isVerified -> CupertinoGreen
            refereeDecision == RefereeDecision.MATERIAL_CONCERNS -> CupertinoAmber
            refereeDecision == RefereeDecision.MAJOR_UNRESOLVED_CONCERNS -> CupertinoRed
            else -> CupertinoBlue
          }
          val refShape = SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f)
          Row(
            modifier = Modifier
              .clip(refShape)
              .background(refColor.copy(alpha = 0.11f))
              .border(0.6.dp, refColor.copy(alpha = 0.35f), refShape)
              .padding(horizontal = 8.dp, vertical = 4.dp)
              .testTag("dossier_referee_decision_badge"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
          ) {
            Icon(
              imageVector = Icons.Default.Gavel,
              contentDescription = "Autonomous Referee Decision",
              tint = refColor,
              modifier = Modifier.size(13.dp)
            )
            Text(
              text = "REFEREE DECISION: ${refereeDecision.displayLabel.uppercase(Locale.US)}",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.Bold,
              color = refColor
            )
          }
        }

        val attestationResult = remember(
          review.id,
          review.userId,
          review.serverAttestationJson,
          review.analysisManifestJson,
          review.auditCommitment,
          review.findingsChecksum,
          review.refereeDecision,
          review.verdict,
          review.validationStatus,
          review.schemaVersion
        ) {
          ServerAttestation.evaluateVerificationStateForReview(review)
        }

        Spacer(modifier = Modifier.height(6.dp))
        val attShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
        when (attestationResult.state) {
          AttestationVerificationState.VERIFIED_ACTIVE -> {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(attShape)
                .background(CupertinoGreen.copy(alpha = 0.11f))
                .border(0.75.dp, CupertinoGreen.copy(alpha = 0.40f), attShape)
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .testTag("dossier_server_attested_badge"),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Icon(
                imageVector = Icons.Default.Verified,
                contentDescription = "Active server attestation",
                tint = CupertinoGreen,
                modifier = Modifier.size(15.dp)
              )
              Text(
                text = "SERVER-ATTESTED (ACTIVE) • ${attestationResult.keyId.ifBlank { "verified-key" }}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoGreen
              )
            }
          }

          AttestationVerificationState.EXPIRED_ATTESTATION -> {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .clip(attShape)
                .background(CupertinoAmber.copy(alpha = 0.16f))
                .border(0.9.dp, CupertinoAmber.copy(alpha = 0.65f), attShape)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("dossier_expired_attestation_banner"),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Text(
                text = "SERVER ATTESTATION EXPIRED — REVALIDATION REQUIRED",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoAmber
              )
              Text(
                text = "This dossier was previously signed by ${attestationResult.issuer.ifBlank { "the backend" }} (key ${attestationResult.keyId.ifBlank { "unknown" }}), but its attestation window has expired. Revalidate on the server before citing as an active verified appraisal.",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurface
              )
              TextButton(
                onClick = { onRequestServerRevalidation?.invoke() ?: onBackToAnalyze() },
                modifier = Modifier
                  .heightIn(min = 48.dp)
                  .testTag("dossier_revalidate_attestation_button"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.Refresh,
                  contentDescription = "Revalidate expired server attestation",
                  tint = CupertinoAmber,
                  modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = "Revalidate on Server",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoAmber
                )
              }
            }
          }

          AttestationVerificationState.REVOKED_KEY -> {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .clip(attShape)
                .background(CupertinoRed.copy(alpha = 0.14f))
                .border(0.9.dp, CupertinoRed.copy(alpha = 0.65f), attShape)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("dossier_revoked_key_warning"),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Text(
                text = "ATTESTATION SIGNING KEY REVOKED — REVALIDATION REQUIRED",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoRed
              )
              Text(
                text = "The signing key (${attestationResult.keyId.ifBlank { "unknown" }}) for this dossier has been revoked. Do not rely on this signature; submit for fresh server revalidation.",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurface
              )
              TextButton(
                onClick = { onRequestServerRevalidation?.invoke() ?: onBackToAnalyze() },
                modifier = Modifier
                  .heightIn(min = 48.dp)
                  .testTag("dossier_revalidate_revoked_button"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.Refresh,
                  contentDescription = "Revalidate revoked attestation on server",
                  tint = CupertinoRed,
                  modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text = "Revalidate on Server",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoRed
                )
              }
            }
          }

          AttestationVerificationState.UNVERIFIED_OR_PROVISIONAL -> {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .clip(attShape)
                .background(CupertinoAmber.copy(alpha = 0.14f))
                .border(0.85.dp, CupertinoAmber.copy(alpha = 0.55f), attShape)
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .testTag("dossier_client_unattested_warning"),
              verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
              Text(
                text = "CLIENT-GENERATED APPRAISAL — NO SERVER ATTESTATION",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoAmber
              )
              Text(
                text = "Generated and checked client-side without a cryptographic server attestation signature. Treat as provisional appraisal rather than externally attested certification.",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurface
              )
            }
          }
        }

        val hasVerifiedHumanAdjudication =
          attestationResult.state == AttestationVerificationState.VERIFIED_ACTIVE &&
            review.validationStatus.uppercase(Locale.US) in setOf("VERIFIED", "ADJUDICATED_WITH_CAVEATS")
        if (!hasVerifiedHumanAdjudication) {
          Spacer(modifier = Modifier.height(6.dp))
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(attShape)
              .background(CupertinoRed.copy(alpha = 0.09f))
              .border(0.85.dp, CupertinoRed.copy(alpha = 0.45f), attShape)
              .padding(horizontal = 10.dp, vertical = 7.dp)
              .testTag("dossier_human_review_required_banner"),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = "NOT PEER REVIEWED BY A HUMAN — AUTOMATED SCREENING ONLY",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.Bold,
              color = CupertinoRed
            )
            val bannerScoreStatus = remember(review.id, review.scoreStatus, review.verdict, review.credibilityScore) {
              PaperReviewRubric.resolveScoreStatus(review)
            }
            Text(
              text = when {
                bannerScoreStatus == ScoreStatus.CLIENT_DRAFT ->
                  "Unverified client-side AI preview draft (not server-attested). Numeric rubric scores below are provisional client estimates — submit for server screening and independent human peer review for formal certification."
                bannerScoreStatus.isProvisionalOrDraft() ->
                  "Automated AI screening and deterministic forensic checks only. Numeric rubric scores below are AI-provisional estimates — independent human peer review is required for formal certification."
                else ->
                  "Automated screening and bounded verification checks only. Calibrated numeric scores (1-10 and 0-100) are withheld until authenticated human expert adjudication is verified on the server."
              },
              style = MaterialTheme.typography.labelSmall,
              fontSize = 10.sp,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }

        if (review.coverageDisclosure.isNotBlank() || review.validationStatus.isNotBlank()) {
          Spacer(modifier = Modifier.height(6.dp))
          val valColor = when (review.validationStatus.uppercase(Locale.US)) {
            "VERIFIED" -> CupertinoGreen
            "ADJUDICATED_WITH_CAVEATS" -> CupertinoBlue
            else -> CupertinoAmber
          }
          val valShape = SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f)
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(valShape)
              .background(valColor.copy(alpha = 0.08f))
              .border(0.6.dp, valColor.copy(alpha = 0.28f), valShape)
              .padding(horizontal = 9.dp, vertical = 5.dp)
              .testTag("dossier_provenance_banner"),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = "${review.resolvedReviewMode().displayTitle.uppercase(Locale.US)} • ${review.validationStatus.replace('_', ' ')}",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.sp,
              fontWeight = FontWeight.Bold,
              color = valColor
            )
            if (review.coverageDisclosure.isNotBlank()) {
              Text(
                text = review.coverageDisclosure,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }

        if (refereeCoverage != null) {
          Spacer(modifier = Modifier.height(6.dp))
          val hasAnyCap = refereeCoverage.extractionCapApplied ||
            refereeCoverage.claimCapApplied ||
            refereeCoverage.pagesOmitted > 0 ||
            refereeCoverage.claimsSkipped > 0
          val safeLabel = if (hasAnyCap && refereeCoverage.standardizedLabel.contains("Complete", ignoreCase = true)) {
            RefereeCoverageMetrics.LABEL_PARTIAL
          } else {
            refereeCoverage.standardizedLabel
          }
          val covColor = when (safeLabel) {
            RefereeCoverageMetrics.LABEL_COMPLETE -> CupertinoGreen
            RefereeCoverageMetrics.LABEL_PARTIAL, RefereeCoverageMetrics.LABEL_PRELIMINARY -> CupertinoAmber
            else -> CupertinoRed
          }
          val covShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(covShape)
              .background(covColor.copy(alpha = 0.08f))
              .border(0.6.dp, covColor.copy(alpha = 0.32f), covShape)
              .padding(horizontal = 10.dp, vertical = 7.dp)
              .testTag("dossier_coverage_metrics_card"),
            verticalArrangement = Arrangement.spacedBy(3.dp)
          ) {
            Text(
              text = safeLabel.uppercase(Locale.US),
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.Bold,
              color = covColor
            )
            Text(
              text = "Pages: ${refereeCoverage.pagesExtracted}/${refereeCoverage.totalPages} extracted • ${refereeCoverage.pagesAnalyzed} analyzed • ${refereeCoverage.pagesOmitted} omitted",
              style = MaterialTheme.typography.labelSmall,
              fontSize = 10.sp,
              color = MaterialTheme.colorScheme.onSurface
            )
            Text(
              text = "Claims: ${refereeCoverage.claimsDiscovered} discovered • ${refereeCoverage.claimsRetained} retained • ${refereeCoverage.claimsReconstructed} reconstructed • ${refereeCoverage.claimsSkipped} skipped",
              style = MaterialTheme.typography.labelSmall,
              fontSize = 10.sp,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
              text = "Anchors verified: ${refereeCoverage.sourceAnchorsVerified} • Unsupported: ${refereeCoverage.unsupportedClaims} • Unresolved: ${refereeCoverage.unresolvedClaims} • Disagreements: ${refereeCoverage.interPassDisagreements}",
              style = MaterialTheme.typography.labelSmall,
              fontSize = 10.sp,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }

        if (abstentionResult != null && abstentionResult.shouldAbstainFromVerifiedVerdict) {
          Spacer(modifier = Modifier.height(6.dp))
          val absShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
          val absColor = if (abstentionResult.hardBlockAllVerdicts) CupertinoRed else CupertinoAmber
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(absShape)
              .background(absColor.copy(alpha = 0.10f))
              .border(0.75.dp, absColor.copy(alpha = 0.42f), absShape)
              .padding(horizontal = 10.dp, vertical = 8.dp)
              .testTag("dossier_abstention_gate_card"),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Text(
              text = "SAFE ABSTENTION GATE (${abstentionResult.triggeredReasons.size} TRIGGER(S))",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.Bold,
              color = absColor
            )
            if (abstentionResult.primaryWhatIsMissing.isNotBlank()) {
              Text(
                text = "What is missing: ${abstentionResult.primaryWhatIsMissing}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
              )
            }
            if (abstentionResult.primaryWhyItMatters.isNotBlank()) {
              Text(
                text = "Why it matters: ${abstentionResult.primaryWhyItMatters}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            if (abstentionResult.primaryBlockedConclusion.isNotBlank()) {
              Text(
                text = "Blocked conclusion: ${abstentionResult.primaryBlockedConclusion}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = absColor
              )
            }
            if (abstentionResult.combinedNextSteps.isNotEmpty()) {
              Text(
                text = "Next steps: ${abstentionResult.combinedNextSteps.joinToString(" • ")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }

        if (analysisManifest != null || readinessAssessment != null || auditVerification.entryCount > 0 || review.auditCommitment.isNotBlank()) {
          Spacer(modifier = Modifier.height(6.dp))
          var showProvenanceDetails by rememberSaveable(review.id) { mutableStateOf(false) }
          val provShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
          val auditHeaderColor = when (auditVerification.status) {
            AuditLogVerificationStatus.VERIFIED -> CupertinoIndigo
            AuditLogVerificationStatus.LOCAL_CHAIN_ONLY,
            AuditLogVerificationStatus.MISSING_COMMITMENT,
            AuditLogVerificationStatus.NOT_AVAILABLE -> CupertinoAmber
            AuditLogVerificationStatus.TAMPERED -> CupertinoRed
          }
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(provShape)
              .background(CupertinoIndigo.copy(alpha = 0.06f))
              .border(0.6.dp, CupertinoIndigo.copy(alpha = 0.28f), provShape)
              .padding(horizontal = 10.dp, vertical = 7.dp)
              .testTag("dossier_provenance_manifest_card"),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clickable { showProvenanceDetails = !showProvenanceDetails }
                .padding(vertical = 4.dp)
                .testTag("toggle_provenance_manifest_button"),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = buildString {
                  append("PROVENANCE & AUDIT CHAIN")
                  when (auditVerification.status) {
                    AuditLogVerificationStatus.VERIFIED ->
                      append(" • COMMITTED SHA-256 VERIFIED (${auditVerification.entryCount})")
                    AuditLogVerificationStatus.LOCAL_CHAIN_ONLY ->
                      append(" • LOCAL CHAIN ONLY (${auditVerification.entryCount})")
                    AuditLogVerificationStatus.MISSING_COMMITMENT ->
                      append(" • COMMITMENT MISMATCH (${auditVerification.entryCount})")
                    AuditLogVerificationStatus.NOT_AVAILABLE ->
                      append(" • AUDIT LOG NOT AVAILABLE")
                    AuditLogVerificationStatus.TAMPERED ->
                      append(" • CHAIN TAMPERED")
                  }
                },
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = auditHeaderColor,
                modifier = Modifier.weight(1f)
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = if (showProvenanceDetails) "Hide ▲" else "Inspect ▼",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoBlue,
                maxLines = 1,
                softWrap = false
              )
            }
            if (showProvenanceDetails) {
              Text(
                text = "Audit Status: ${auditVerification.status.displayLabel} — ${auditVerification.detail}",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = auditHeaderColor
              )
              if (readinessAssessment != null) {
                Text(
                  text = "Readiness: ${readinessAssessment.readiness.displayLabel} • ${readinessAssessment.supplementStatus.displayLabel}",
                  style = MaterialTheme.typography.labelSmall,
                  fontSize = 10.sp,
                  color = MaterialTheme.colorScheme.onSurface
                )
              }
              if (analysisManifest != null) {
                Text(
                  text = "Provider: ${analysisManifest.providerRoute} • Model: ${analysisManifest.modelId}",
                  style = MaterialTheme.typography.labelSmall,
                  fontSize = 10.sp,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = "Manuscript SHA-256: ${analysisManifest.manuscriptSha256.take(24)}… • Ruleset: ${analysisManifest.rulesetVersion} (${analysisManifest.promptVersion})",
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = 9.5.sp,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                  text = "Consent verified: ${analysisManifest.consentVerified} • Fallback trail: ${analysisManifest.fallbackHistory.ifEmpty { listOf("None") }.joinToString(", ")}",
                  style = MaterialTheme.typography.labelSmall,
                  fontSize = 10.sp,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        }

        if (review.coverageDisclosure.contains("Quantitative Coverage Partial", ignoreCase = true) ||
          review.coverageDisclosure.contains("omitted by cap", ignoreCase = true)
        ) {
          Spacer(modifier = Modifier.height(6.dp))
          val partialShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(partialShape)
              .background(CupertinoAmber.copy(alpha = 0.12f))
              .border(0.75.dp, CupertinoAmber.copy(alpha = 0.45f), partialShape)
              .padding(horizontal = 10.dp, vertical = 7.dp)
              .testTag("dossier_partial_coverage_banner"),
            verticalArrangement = Arrangement.spacedBy(3.dp)
          ) {
            Text(
              text = "PARTIAL QUANTITATIVE COVERAGE — CAPS APPLIED",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.Bold,
              color = CupertinoAmber
            )
            Text(
              text = "Discovery, reconstruction, unsupported-domain, or ledger-injection caps were reached. Scores reflect partial deterministic screening, not a complete quantitative audit.",
              style = MaterialTheme.typography.labelSmall,
              fontSize = 10.sp,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }

        if (review.ledgerLoadState != LedgerLoadState.COMPLETE) {
          Spacer(modifier = Modifier.height(6.dp))
          val degradedShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
          val degradedColor = if (review.ledgerLoadState == LedgerLoadState.CORRUPT) CupertinoRed else CupertinoAmber
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(degradedShape)
              .background(degradedColor.copy(alpha = 0.10f))
              .border(0.75.dp, degradedColor.copy(alpha = 0.40f), degradedShape)
              .padding(horizontal = 10.dp, vertical = 8.dp)
              .testTag("dossier_degraded_ledger_banner"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Text(
              text = when (review.ledgerLoadState) {
                LedgerLoadState.TEMPORARILY_UNAVAILABLE ->
                  "CLOUD FINDINGS TEMPORARILY UNAVAILABLE — NOT VERIFIED"
                LedgerLoadState.INCOMPLETE ->
                  "INCOMPLETE CLOUD CHUNKS — FINDINGS LEDGER PARTIAL"
                LedgerLoadState.CORRUPT ->
                  "CORRUPT LEDGER CHECKSUM / JSON — FINDINGS QUARANTINED"
                LedgerLoadState.COMPLETE -> ""
              },
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.ExtraBold,
              color = degradedColor
            )
            Text(
              text = "This dossier cannot be treated as fully verified until all structured findings and narrative chunks re-hydrate cleanly from cloud storage.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (review.id.isNotBlank() && !review.id.startsWith("local_") && !review.id.startsWith("sql_")) {
              IosSecondarySquircleButton(
                text = if (isRetryingHydration) "Re-Fetching Cloud Findings..." else "Retry Cloud Hydration",
                onClick = onRetryHydration,
                tintColor = degradedColor,
                modifier = Modifier.testTag("retry_hydrate_dossier_button")
              )
            }
          }
        }

        Spacer(modifier = Modifier.height(8.dp))

        val normalizedDisplayTitle = remember(review.title) {
          DossierFormattingEngine.normalizeTitle(review.title)
        }
        val cleanCitationLine = remember(review.authors, review.publicationYear, review.venueOrCitation) {
          val parts = buildList {
            val auth = review.authors.trim()
            val yr = review.publicationYear.trim()
            if (auth.isNotBlank() && yr.isNotBlank()) add("$auth ($yr)")
            else if (auth.isNotBlank()) add(auth)
            else if (yr.isNotBlank()) add("($yr)")
            val venue = review.venueOrCitation.trim()
            if (venue.isNotBlank()) add(venue)
          }
          parts.joinToString(" • ").ifBlank { "Uploaded Academic Manuscript" }
        }

        Text(
          text = normalizedDisplayTitle,
          style = MaterialTheme.typography.titleMedium,
          fontFamily = PlayfairDisplayFamily,
          fontSize = 19.5.sp,
          lineHeight = 25.sp,
          letterSpacing = (-0.2).sp,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(modifier = Modifier.height(4.dp))

        Text(
          text = cleanCitationLine,
          style = MaterialTheme.typography.labelSmall,
          fontSize = 11.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(8.dp))

        // 4-Phase 30-Stage Pipeline Architecture Ribbon
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(horizontal = 9.dp, vertical = 5.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          listOf(
            "I. DECONSTRUCT" to CupertinoBlue,
            "II. RED TEAM" to CupertinoRed,
            "III. VERIFY" to CupertinoGreen,
            "IV. EDITOR" to CupertinoIndigo
          ).forEach { (phaseLabel, phaseTint) ->
            Text(
              text = phaseLabel,
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 8.sp,
              fontWeight = FontWeight.ExtraBold,
              color = phaseTint,
              maxLines = 1,
              softWrap = false
            )
          }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val rubric = remember(
          review.id,
          review.editorNote,
          review.credibilityScore,
          review.methodologyScore,
          review.significanceScore,
          review.clarityScore,
          review.originalityScore,
          review.mathRigorScore,
          review.reproducibilityScore,
          review.verdict,
          review.scoreStatus
        ) {
          review.toRubric()
        }
        val headerScoreStatus = remember(review.id, review.scoreStatus, review.verdict, review.credibilityScore) {
          PaperReviewRubric.resolveScoreStatus(review)
        }
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            IosCredibilityArcGauge(
              score = rubric.overallCredibilityScore,
              label = when {
                headerScoreStatus == ScoreStatus.CLIENT_DRAFT -> "DRAFT"
                headerScoreStatus.isProvisionalOrDraft() -> "PROVISIONAL"
                else -> "CREDIBILITY"
              },
              size = 78.dp,
              isAssessed = rubric.isAssessed
            )
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Text(
                text = when {
                  rubric.isAssessed && headerScoreStatus == ScoreStatus.CLIENT_DRAFT ->
                    "CLIENT DRAFT (UNVERIFIED)"
                  rubric.isAssessed && headerScoreStatus.isProvisionalOrDraft() ->
                    "AI PROVISIONAL COMPOSITE"
                  rubric.isAssessed -> "WEIGHTED CREDIBILITY SCORE"
                  headerScoreStatus == ScoreStatus.SCREENING_SIGNAL -> "AUTOMATED SCREENING ONLY"
                  else -> "NOT ASSESSED (READINESS BLOCKED)"
                },
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (rubric.isAssessed) CupertinoBlue else CupertinoAmber
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Box(
                  modifier = Modifier
                    .clip(SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f))
                    .background(CupertinoIndigo.copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                  Text(
                    text = "SCI ${rubric.refereeConfidence}/5",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoIndigo,
                    maxLines = 1,
                    softWrap = false
                  )
                }
                Box(
                  modifier = Modifier
                    .clip(SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f))
                    .background(CupertinoGreen.copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                  Text(
                    text = "EXT ${rubric.extractionConfidence}/5",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoGreen,
                    maxLines = 1,
                    softWrap = false
                  )
                }
              }
              Text(
                text = when {
                  rubric.isAssessed && headerScoreStatus == ScoreStatus.CLIENT_DRAFT ->
                    "Unverified client AI draft (${rubric.overallCredibilityScore}/100)"
                  rubric.isAssessed && headerScoreStatus.isProvisionalOrDraft() ->
                    "Weighted 6-axis AI estimate (${rubric.overallCredibilityScore}/100)"
                  rubric.isAssessed -> "Calibrated 6-axis composite (${rubric.overallCredibilityScore}/100)"
                  headerScoreStatus == ScoreStatus.SCREENING_SIGNAL ->
                    "Legacy screening record (re-run paper for scored rubric)"
                  else -> "Insufficient readable text for quantitative rubric"
                },
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }

          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              IosScorePill(
                label = "METHODOLOGY",
                score = rubric.methodology,
                max = 10,
                isAssessed = rubric.isAssessed,
                modifier = Modifier.weight(1f)
              )
              IosScorePill(
                label = "SIGNIFICANCE",
                score = rubric.significance,
                max = 10,
                isAssessed = rubric.isAssessed,
                modifier = Modifier.weight(1f)
              )
              IosScorePill(
                label = "CLARITY",
                score = rubric.clarity,
                max = 10,
                isAssessed = rubric.isAssessed,
                modifier = Modifier.weight(1f)
              )
            }
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              IosScorePill(
                label = "ORIGINALITY",
                score = rubric.originality,
                max = 10,
                isAssessed = rubric.isAssessed,
                modifier = Modifier.weight(1f)
              )
              IosScorePill(
                label = "MATH RIGOR",
                score = rubric.mathematicalRigor,
                max = 10,
                isAssessed = rubric.isAssessed,
                modifier = Modifier.weight(1f)
              )
              IosScorePill(
                label = "REPRODUCIBILITY",
                score = rubric.reproducibility,
                max = 10,
                isAssessed = rubric.isAssessed,
                modifier = Modifier.weight(1f)
              )
            }
          }
        }
      }
    }

    // Collapsible Cross-Dossier Instant Keyword Search & Jump Panel
    if (showDossierSearch) {
      item {
        IosGroupedCard(
          header = "Find Across All 30 Referee Stages"
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val searchPalette = LocalNeumorphicPalette.current
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .neuRecessed(
                  cornerRadius = 24.dp,
                  depth = 4.5.dp,
                  cavityColor = searchPalette.surfaceRecessed
                )
            ) {
              OutlinedTextField(
                value = dossierSearchQuery,
                onValueChange = { dossierSearchQuery = it },
                placeholder = { Text("Search e.g. IQR, PRISMA, FAIL, bias…") },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Find in dossier",
                    tint = MaterialTheme.colorScheme.primary
                  )
                },
                trailingIcon = {
                  if (dossierSearchQuery.isNotEmpty()) {
                    IconButton(onClick = { dossierSearchQuery = "" }) {
                      Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear search",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                      )
                    }
                  }
                },
                singleLine = true,
                shape = SquircleShape(cornerRadius = 24.dp, smoothing = 0.86f),
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = Color.Transparent,
                  unfocusedBorderColor = Color.Transparent,
                  focusedContainerColor = Color.Transparent,
                  unfocusedContainerColor = Color.Transparent
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("dossier_search_input")
              )
            }

            if (dossierSearchQuery.trim().length >= 2) {
              if (dossierSearchMatches.isEmpty()) {
                Text(
                  text = "No matches found for \"${dossierSearchQuery.trim()}\" in this dossier.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              } else {
                Text(
                  text = "${dossierSearchMatches.sumOf { it.matchCount }} match(es) across ${dossierSearchMatches.size} section(s) — tap to jump:",
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  color = CupertinoBlue,
                  fontWeight = FontWeight.Bold
                )
                dossierSearchMatches.forEach { hit ->
                  val hitShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
                  Column(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clip(hitShape)
                      .background(CupertinoBlue.copy(alpha = 0.08f))
                      .border(0.6.dp, CupertinoBlue.copy(alpha = 0.28f), hitShape)
                      .clickable {
                        selectedSectionTab = hit.sectionTabIndex
                        when (hit.sectionTabIndex) {
                          0 -> overviewSubSegment = hit.subSegmentIndex
                          1 -> redBlueSubSegment = hit.subSegmentIndex
                          2 -> mathCodeSubSegment = hit.subSegmentIndex
                          3 -> editorCopySubSegment = hit.subSegmentIndex
                        }
                      }
                      .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                  ) {
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalAlignment = Alignment.CenterVertically
                    ) {
                      Text(
                        text = hit.sectionTitle,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoBlue,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                      Spacer(modifier = Modifier.width(8.dp))
                      Text(
                        text = "${hit.matchCount} hit${if (hit.matchCount == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoIndigo,
                        maxLines = 1,
                        softWrap = false
                      )
                    }
                    Text(
                      text = hit.snippet,
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurface,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis
                    )
                  }
                }
              }
            }
          }
        }
      }
    }

    // Sharp-Edged iOS Squircle Sub-Tab Bar for Output Sections
    item {
      IosSubTabBar(
        tabs = sectionTabs,
        selectedIndex = selectedSectionTab,
        onSelect = { selectedSectionTab = it },
        tagPrefix = "dossier_tab"
      )
    }

    // Active Output Sub-Tab Content with Inner Segmented Sub-Tabs for long sections
    when (selectedSectionTab) {
      0 -> {
        item {
          IosSegmentedControl(
            items = listOf("Rubric Scorecard", "Summary & RQ", "Editor Memo", "My Notes"),
            selectedIndex = overviewSubSegment,
            onSelect = { overviewSubSegment = it }
          )
        }
        when (overviewSubSegment) {
          0 -> {
            item {
              RefereeDimensionBreakdownCard(review = review)
            }
            if (review.seniorClinicianSummary.isNotBlank() || review.codeReproducibilityState.isNotBlank() || review.medicalAuditDossierJson.isNotBlank()) {
              item {
                IosGroupedCard(
                  header = "Clinician, EQUATOR, Risk-of-Bias & Reproducibility Summary",
                  modifier = Modifier.testTag("dossier_senior_clinician_card")
                ) {
                  val codeState = review.codeReproducibilityState.ifBlank { "CODE_NOT_SUPPLIED" }
                  val medicalTableBlocks = remember(review.id, review.medicalAuditDossierJson, review.codeReproducibilityState) {
                    DossierFormattingEngine.extractMedicalAuditHighlights(
                      medicalAuditDossierJson = review.medicalAuditDossierJson,
                      seniorClinicianSummary = "",
                      codeReproducibilityState = review.codeReproducibilityState
                    ).filterIsInstance<ReportBlock.AuditTable>()
                  }
                  val totalChecksCount = medicalTableBlocks.sumOf { it.rows.size }

                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                  ) {
                    EditorialMetricPill(
                      label = "CODE REPRODUCIBILITY",
                      value = codeState.replace('_', ' '),
                      accentColor = if (codeState.contains("VERIFIED", ignoreCase = true)) CupertinoGreen else CupertinoIndigo
                    )
                    if (totalChecksCount > 0) {
                      EditorialMetricPill(
                        label = "CLINICAL AUDIT",
                        value = "$totalChecksCount DOMAINS",
                        accentColor = CupertinoBlue
                      )
                    }
                  }
                  Spacer(modifier = Modifier.height(6.dp))
                  Text(
                    text = "CODE REPRODUCIBILITY: ${codeState.replace('_', ' ')}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoIndigo
                  )
                  if (review.seniorClinicianSummary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                      text = DossierFormattingEngine.humanizeInternalEnums(review.seniorClinicianSummary.trim()),
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurface
                    )
                  }
                  if (medicalTableBlocks.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    StructuredReportBlocksColumn(
                      blocks = medicalTableBlocks,
                      textScale = reportTextScale
                    )
                  }
                }
              }
            }
            item {
              val structuredFindings = remember(review.id, review.structuredFindingsJson) {
                review.parsedFindings()
              }
              if (structuredFindings.isNotEmpty()) {
                EvidenceLedgerCard(
                  findings = structuredFindings,
                  textScale = reportTextScale
                )
              }
            }
          }
          1 -> {
            item {
              DossierSectionCard(
                stageNumber = "STAGE 00a–00c",
                title = "Executive Summary, Research Question & Contributions",
                badgeColor = CupertinoBlue,
                body = buildString {
                  if (review.abstractSummary.isNotBlank()) {
                    appendLine("Executive Assessment: ${review.abstractSummary.trim()}")
                  }
                  if (review.researchQuestion.isNotBlank()) {
                    appendLine()
                    appendLine("[STAGE 00b — RESEARCH QUESTION]")
                    appendLine(review.researchQuestion.trim())
                  }
                  if (review.keyMethodology.isNotBlank()) {
                    appendLine()
                    appendLine("[STAGE 00b — KEY METHODOLOGY]")
                    appendLine(review.keyMethodology.trim())
                  }
                  if (review.coreContributions.isNotBlank()) {
                    appendLine()
                    appendLine("[STAGE 00c — CLAIMED CONTRIBUTIONS]")
                    appendLine(review.coreContributions.trim())
                  }
                }.trim(),
                textScale = reportTextScale
              )
            }
          }
          2 -> {
            item {
              DossierSectionCard(
                stageNumber = "STAGE 04a–08b",
                title = "Senior Editor Verdict & Decision Memo",
                badgeColor = CupertinoIndigo,
                body = review.editorNote,
                textScale = reportTextScale
              )
            }
          }
          3 -> {
            item {
              AuthorRevisionNotesCard(
                notes = authorNotesDraft,
                onNotesChange = { authorNotesDraft = it },
                onSaveNotes = {
                  onSavePersonalNotes(authorNotesDraft)
                  Toast.makeText(context, "Notes saved to SQL & Cloud Dossier", Toast.LENGTH_SHORT).show()
                }
              )
            }
          }
        }
      }

      1 -> {
        item {
          IosSegmentedControl(
            items = listOf(
              "Red Team (01a–01g)",
              "Blue Team (02c–03c)",
              "Google Search (03b)"
            ),
            selectedIndex = redBlueSubSegment,
            onSelect = { redBlueSubSegment = it }
          )
        }
        when (redBlueSubSegment) {
          0 -> {
            item {
              DossierSectionCard(
                stageNumber = "STAGE 01a–01g • RED TEAM",
                title = "Adversarial Breaker / Butcher / Shredder / Void Critique",
                badgeColor = CupertinoRed,
                body = review.redTeamCritique,
                textScale = reportTextScale
              )
            }
          }
          1 -> {
            item {
              DossierSectionCard(
                stageNumber = "STAGE 02c–03c • BLUE TEAM & CHECKER",
                title = "Verification Cascade, Rebuttal Defense & Verified List v2",
                badgeColor = CupertinoGreen,
                body = review.blueTeamVerification,
                textScale = reportTextScale
              )
            }
          }
          2 -> {
            item {
              Stage03bGoogleSearchGroundingCard(
                review = review,
                searchGroundingState = searchGroundingState,
                textScale = reportTextScale,
                onRunSearchVerification = onRunGoogleSearchVerification
              )
            }
          }
        }
      }

      2 -> {
        item {
          IosSegmentedControl(
            items = listOf(
              "Quant & Stats (01e–02a)",
              "Repro & Leakage (01i–01n)"
            ),
            selectedIndex = mathCodeSubSegment,
            onSelect = { mathCodeSubSegment = it }
          )
        }
        when (mathCodeSubSegment) {
          0 -> {
            item {
              DossierSectionCard(
                stageNumber = "STAGE 01e–01fd & 02a • QUANTITATIVE AUDIT",
                title = "Quantitative, Statistical & Mathematical Audit",
                badgeColor = CupertinoIndigo,
                body = review.mathAuditReport,
                textScale = reportTextScale
              )
            }
          }
          1 -> {
            item {
              DossierSectionCard(
                stageNumber = "STAGE 01i–01n • CODE & LEAKAGE",
                title = "Reproducibility, Data Leakage & GRIM Statistics",
                badgeColor = CupertinoAmber,
                body = review.codeAuditReport,
                textScale = reportTextScale
              )
            }
          }
        }
      }

      3 -> {
        item {
          IosSegmentedControl(
            items = listOf(
              "Copyedit & De-Fluff (09a–09c)",
              "Mandatory Author Questions"
            ),
            selectedIndex = editorCopySubSegment,
            onSelect = { editorCopySubSegment = it }
          )
        }
        when (editorCopySubSegment) {
          0 -> {
            item {
              DossierSectionCard(
                stageNumber = "STAGE 08a–09c • PHD-SKILLS",
                title = "Academic Copyedit, De-Fluffing & Revision Actions",
                badgeColor = CupertinoBlue,
                body = review.copyeditSuggestions,
                textScale = reportTextScale
              )
            }
          }
          1 -> {
            item {
              DossierSectionCard(
                stageNumber = "REFEREE INTERROGATION",
                title = "Mandatory Questions for the Authors",
                badgeColor = CupertinoIndigo,
                body = review.reviewerQuestions.ifBlank { "No additional author interrogation questions recorded." },
                textScale = reportTextScale
              )
            }
          }
        }
      }

      4 -> {
        item {
          MultiTurnGeminiChatbotCard(
            chatState = refereeChatState,
            inputDraft = followUpInput,
            onInputDraftChange = { followUpInput = it },
            onSendMessage = {
              if (followUpInput.isNotBlank()) {
                onSendChatMessage(followUpInput)
                followUpInput = ""
              }
            },
            onClearHistory = onClearChatHistory,
            onSelectPersona = onUpdateChatPersona,
            onSelectModelTier = onUpdateChatModelTier,
            onToggleSearchGrounding = onUpdateChatSearchGrounding
          )
        }
      }

      5 -> {
        item {
          PdfAndOfflineExportCard(
            review = review,
            isCachedOffline = isCachedOffline,
            isExportingPdf = isExportingPdf,
            onSharePdf = { exportScope ->
              if (!isExportingPdf) {
                isExportingPdf = true
                scope.launch {
                  val res = PdfReportExporter.exportAndSharePdf(context, review, exportScope)
                  isExportingPdf = false
                  res.onFailure { err ->
                    Toast.makeText(
                      context,
                      "PDF export failed: ${err.localizedMessage}",
                      Toast.LENGTH_SHORT
                    ).show()
                  }
                }
              }
            },
            onSaveOfflineCache = onSaveOfflineCache
          )
        }
        item {
          PlainTextExportCard(
            plainText = review.formattedDossier,
            textScale = reportTextScale,
            onCopy = {
              val clipboard =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
              clipboard.setPrimaryClip(
                ClipData.newPlainText("Referee Report", review.formattedDossier)
              )
              Toast.makeText(
                context,
                "Plain-text report copied to clipboard",
                Toast.LENGTH_SHORT
              ).show()
            }
          )
        }
      }
    }
  }
}

@Composable
private fun Stage03bGoogleSearchGroundingCard(
  review: PaperReview,
  searchGroundingState: SearchGroundingUiState,
  textScale: Float = 1.0f,
  onRunSearchVerification: () -> Unit
) {
  val context = LocalContext.current
  val isRunning = searchGroundingState is SearchGroundingUiState.Loading

  IosGroupedCard(
    header = "Stage 03b • External Literature & Citation Grounding (Google Search)"
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      IosSquircleIconBadge(
        icon = Icons.Default.TravelExplore,
        tint = CupertinoBlue,
        size = 38.dp,
        cornerRadius = 8.dp
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "Live Google Search Grounding (Tool.googleSearch)",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold
        )
        Text(
          text = "Verify prior art, SOTA benchmark claims, and external citations for '${review.title.take(40)}'",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }

    Spacer(modifier = Modifier.height(10.dp))

    IosSquircleButton(
      text = if (isRunning) "Searching Google Scholar & Web..." else "Run Stage 03b Google Search Verification",
      onClick = onRunSearchVerification,
      enabled = !isRunning,
      icon = Icons.Default.Search,
      containerColor = CupertinoBlue,
      cornerRadius = 9.dp,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("run_stage03b_google_search_button")
    )

    when (searchGroundingState) {
      is SearchGroundingUiState.Idle -> {}
      is SearchGroundingUiState.Loading -> {
        Spacer(modifier = Modifier.height(12.dp))
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = CupertinoBlue
          )
          Text(
            text = "Grounding manuscript claims against live Google Search data...",
            style = MaterialTheme.typography.bodySmall,
            color = CupertinoBlue
          )
        }
      }
      is SearchGroundingUiState.Error -> {
        Spacer(modifier = Modifier.height(10.dp))
        Text(
          text = searchGroundingState.message,
          style = MaterialTheme.typography.bodySmall,
          color = CupertinoRed
        )
      }
      is SearchGroundingUiState.Success -> {
        val result = searchGroundingState.result
        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(10.dp))

        if (result.searchQueries.isNotEmpty()) {
          Text(
            text = "EXECUTED GOOGLE SEARCH QUERIES",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.Bold,
            color = CupertinoBlue
          )
          Spacer(modifier = Modifier.height(6.dp))
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            result.searchQueries.forEach { query ->
              val chipShape = SquircleShape(cornerRadius = 7.dp, smoothing = 0.88f)
              Box(
                modifier = Modifier
                  .clip(chipShape)
                  .background(CupertinoBlue.copy(alpha = 0.10f))
                  .border(0.6.dp, CupertinoBlue.copy(alpha = 0.30f), chipShape)
                  .padding(horizontal = 9.dp, vertical = 5.dp)
              ) {
                Text(
                  text = "🔍 $query",
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  color = CupertinoBlue
                )
              }
            }
          }
          Spacer(modifier = Modifier.height(10.dp))
        }

        Text(
          text = result.summaryText,
          style = MaterialTheme.typography.bodyLarge.copy(
            fontSize = (14.5f * textScale).sp,
            lineHeight = (22f * textScale).sp
          ),
          color = MaterialTheme.colorScheme.onSurface
        )

        if (result.sources.isNotEmpty()) {
          Spacer(modifier = Modifier.height(12.dp))
          Text(
            text = "GROUNDED WEB SOURCES (${result.sources.size})",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.Bold,
            color = CupertinoGreen
          )
          Spacer(modifier = Modifier.height(6.dp))
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            result.sources.forEach { src ->
              GroundedSourceItemRow(
                source = src,
                onClick = { openSafeExternalUrl(context, src.url) }
              )
            }
          }
        }
      }
    }
  }
}

internal fun isSafeExternalWebUrl(rawUrl: String): Boolean {
  val trimmed = rawUrl.trim()
  if (trimmed.isBlank()) return false
  val parsed = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return false
  val scheme = parsed.scheme?.lowercase() ?: return false
  val host = parsed.host?.trim().orEmpty()
  return (scheme == "https" || scheme == "http") && host.isNotBlank()
}

private fun openSafeExternalUrl(context: Context, rawUrl: String) {
  if (!isSafeExternalWebUrl(rawUrl)) {
    Toast.makeText(context, "Blocked unsupported link scheme.", Toast.LENGTH_SHORT).show()
    return
  }
  runCatching {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl.trim()))
      .addCategory(Intent.CATEGORY_BROWSABLE)
    context.startActivity(intent)
  }
}

@Composable
private fun GroundedSourceItemRow(
  source: GroundedWebSource,
  onClick: () -> Unit
) {
  val shape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(shape)
      .background(CupertinoGreen.copy(alpha = 0.08f))
      .border(0.6.dp, CupertinoGreen.copy(alpha = 0.30f), shape)
      .clickable { onClick() }
      .padding(horizontal = 10.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.weight(1f)
    ) {
      Icon(
        imageVector = Icons.Default.Language,
        contentDescription = null,
        tint = CupertinoGreen,
        modifier = Modifier.size(16.dp)
      )
      Column {
        Text(
          text = source.title,
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = source.url,
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFamily,
          fontSize = 10.sp,
          color = CupertinoBlue,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
    }
    Icon(
      imageVector = Icons.AutoMirrored.Filled.OpenInNew,
      contentDescription = "Open web source",
      tint = CupertinoBlue,
      modifier = Modifier.size(15.dp)
    )
  }
}

@Composable
private fun MultiTurnGeminiChatbotCard(
  chatState: RefereeChatUiState,
  inputDraft: String,
  onInputDraftChange: (String) -> Unit,
  onSendMessage: () -> Unit,
  onClearHistory: () -> Unit,
  onSelectPersona: (ChatbotRolePersona) -> Unit,
  onSelectModelTier: (GeminiModelTier) -> Unit,
  onToggleSearchGrounding: (Boolean) -> Unit
) {
  val context = LocalContext.current
  val personas = ChatbotRolePersona.entries
  val modelTiers = GeminiModelTier.entries

  IosGroupedCard(
    header = "Multi-Turn Gemini Referee Chatbot (SQL-Persisted + Search Grounding)"
  ) {
    // 1. Persona Selector
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Row(
        modifier = Modifier.weight(1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        IosSquircleIconBadge(
          icon = Icons.Default.Psychology,
          tint = CupertinoIndigo,
          size = 32.dp,
          cornerRadius = 7.dp
        )
        Column {
          Text(
            text = "Referee Persona (${chatState.selectedPersona.stageTag})",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold
          )
          Text(
            text = chatState.selectedPersona.description,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }
      if (chatState.messages.isNotEmpty()) {
        IconButton(
          onClick = onClearHistory,
          modifier = Modifier.testTag("clear_chat_history_button")
        ) {
          Icon(
            imageVector = Icons.Default.DeleteOutline,
            contentDescription = "Clear Chat History",
            tint = CupertinoRed
          )
        }
      }
    }

    Spacer(modifier = Modifier.height(8.dp))

    IosSegmentedControl(
      items = personas.map { it.shortLabel },
      selectedIndex = personas.indexOf(chatState.selectedPersona).coerceAtLeast(0),
      onSelect = { idx -> onSelectPersona(personas[idx]) }
    )

    Spacer(modifier = Modifier.height(10.dp))

    // 2. Gemini Model Reasoning Tier Selector
    Text(
      text = "GEMINI MODEL TIER: ${chatState.selectedModelTier.modelId.uppercase()} — ${chatState.selectedModelTier.description}",
      style = MaterialTheme.typography.labelSmall,
      fontFamily = JetBrainsMonoFamily,
      fontSize = 10.sp,
      fontWeight = FontWeight.SemiBold,
      color = CupertinoBlue
    )
    Spacer(modifier = Modifier.height(6.dp))

    IosSegmentedControl(
      items = modelTiers.map { it.shortLabel },
      selectedIndex = modelTiers.indexOf(chatState.selectedModelTier).coerceAtLeast(0),
      onSelect = { idx -> onSelectModelTier(modelTiers[idx]) }
    )

    Spacer(modifier = Modifier.height(8.dp))
    IosInsetDivider()

    // 3. Google Search Grounding Toggle (iOS Cupertino Switch)
    IosSettingToggleRow(
      icon = Icons.Default.TravelExplore,
      iconTint = CupertinoGreen,
      title = "Google Search Grounding (Tool.googleSearch)",
      subtitle = "Ground chat answers in live web citations, SOTA benchmarks, and prior art",
      checked = chatState.enableSearchGrounding,
      onCheckedChange = onToggleSearchGrounding,
      modifier = Modifier.testTag("toggle_chat_search_grounding")
    )

    IosInsetDivider()
    Spacer(modifier = Modifier.height(10.dp))

    // 4. Quick Prompts
    val quickPrompts = listOf(
      "Draft a point-by-point rebuttal to the #1 [CRITICAL] flaw",
      "Verify with Google Search if newer SOTA baselines exist for this task",
      "Cross-examine my identification strategy as hostile Reviewer 2"
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      quickPrompts.forEach { prompt ->
        IosSecondarySquircleButton(
          text = prompt,
          onClick = { onInputDraftChange(prompt) },
          tintColor = CupertinoBlue,
          cornerRadius = 8.dp,
          modifier = Modifier.fillMaxWidth()
        )
      }
    }

    Spacer(modifier = Modifier.height(12.dp))

    // 5. Multi-Turn Conversation Thread (Persisted in Room SQLite)
    if (chatState.messages.isEmpty() && !chatState.isStreaming) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .clip(SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f))
          .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
          .padding(12.dp)
      ) {
        Text(
          text = "Multi-turn conversation ready. Messages are stored in your on-device SQL database (sql_chat_messages) and maintain full multi-turn context across follow-up questions.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        chatState.messages.forEach { msg ->
          ChatTurnBubble(
            message = msg,
            onOpenUrl = { url -> openSafeExternalUrl(context, url) }
          )
        }

        if (chatState.isStreaming) {
          val streamingMsg = RefereeChatMessageUi(
            id = -1L,
            role = "model",
            persona = chatState.selectedPersona,
            modelTier = chatState.selectedModelTier,
            text = chatState.streamingPartialText.ifBlank { "Thinking & grounding response..." },
            searchQueries = chatState.streamingQueries,
            sources = chatState.streamingSources
          )
          ChatTurnBubble(
            message = streamingMsg,
            isStreaming = true,
            onOpenUrl = { url -> openSafeExternalUrl(context, url) }
          )
        }
      }
    }

    if (chatState.errorMessage != null) {
      Spacer(modifier = Modifier.height(8.dp))
      Text(
        text = chatState.errorMessage,
        style = MaterialTheme.typography.bodySmall,
        color = CupertinoRed
      )
    }

    Spacer(modifier = Modifier.height(10.dp))

    OutlinedTextField(
      value = inputDraft,
      onValueChange = onInputDraftChange,
      label = {
        Text("Message ${chatState.selectedPersona.shortLabel} (${chatState.selectedModelTier.shortLabel})")
      },
      modifier = Modifier
        .fillMaxWidth()
        .testTag("referee_qa_input"),
      minLines = 2,
      maxLines = 5,
      shape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f),
      colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = CupertinoBlue
      )
    )

    Spacer(modifier = Modifier.height(10.dp))

    IosSquircleButton(
      text = if (chatState.isStreaming) {
        "Streaming Multi-Turn Response..."
      } else {
        "Send to ${chatState.selectedPersona.shortLabel}"
      },
      onClick = onSendMessage,
      enabled = !chatState.isStreaming && inputDraft.isNotBlank(),
      icon = Icons.AutoMirrored.Filled.Send,
      containerColor = CupertinoBlue,
      cornerRadius = 9.dp,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("referee_qa_send_button")
    )
  }
}

@Composable
private fun ChatTurnBubble(
  message: RefereeChatMessageUi,
  isStreaming: Boolean = false,
  onOpenUrl: (String) -> Unit
) {
  val isUser = message.role == "user"
  val bubbleShape = SquircleShape(cornerRadius = 10.dp, smoothing = 0.86f)
  val bgColor = if (isUser) {
    CupertinoBlue.copy(alpha = 0.14f)
  } else {
    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f)
  }
  val borderColor = if (isUser) {
    CupertinoBlue.copy(alpha = 0.35f)
  } else {
    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(bubbleShape)
      .background(bgColor)
      .border(0.75.dp, borderColor, bubbleShape)
      .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp)
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(
        text = if (isUser) {
          "RESEARCHER / AUTHOR"
        } else {
          "${message.persona.shortLabel.uppercase()} • ${message.modelTier.modelId}"
        },
        style = MaterialTheme.typography.labelSmall,
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Bold,
        color = if (isUser) CupertinoBlue else CupertinoIndigo
      )
      if (isStreaming) {
        CircularProgressIndicator(
          modifier = Modifier.size(14.dp),
          strokeWidth = 2.dp,
          color = CupertinoBlue
        )
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f))

    Text(
      text = message.text,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface
    )

    if (message.searchQueries.isNotEmpty()) {
      Text(
        text = "Google Search: ${message.searchQueries.joinToString(" • ")}",
        style = MaterialTheme.typography.labelSmall,
        fontFamily = JetBrainsMonoFamily,
        fontSize = 10.sp,
        color = CupertinoGreen
      )
    }

    if (message.sources.isNotEmpty()) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        message.sources.take(4).forEach { src ->
          GroundedSourceItemRow(
            source = src,
            onClick = { onOpenUrl(src.url) }
          )
        }
      }
    }
  }
}

@Composable
fun VerdictSquircleBadge(decision: String) {
  val palette = LocalNeumorphicPalette.current
  val normalized = decision.uppercase()
  val (textColor, icon) = when {
    normalized in setOf("ACCEPT", "HIGH_CREDIBILITY", "HIGH_CERTAINTY") ->
      CupertinoGreen to Icons.Default.Verified
    normalized in setOf("MINOR_REVISION", "MINOR_REVISION_WITH_CAVEATS", "SOUND_WITH_CAVEATS", "MODERATE_CERTAINTY") ->
      CupertinoBlue to Icons.Default.Verified
    normalized in setOf(
      "MAJOR_REVISION",
      "REQUIRES_CORRECTION",
      "LOW_CERTAINTY",
      "PROVISIONAL_APPRAISAL",
      "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN",
      "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
    ) ->
      CupertinoAmber to Icons.Default.Shield
    else -> CupertinoRed to Icons.Default.ReportProblem
  }
  val displayLabel = when (normalized) {
    "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT" -> "INSUFFICIENT EVIDENCE"
    "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN" -> "PROVISIONAL (DESIGN UNCERTAIN)"
    else -> decision.replace('_', ' ').uppercase()
  }

  val pillRadius = 11.dp
  Row(
    modifier = Modifier
      .neuRaised(
        cornerRadius = pillRadius,
        elevation = 3.2.dp,
        surfaceColor = palette.surfaceElevated,
        accentGlowColor = textColor.copy(alpha = 0.22f)
      )
      .padding(horizontal = 10.dp, vertical = 5.5.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp)
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = textColor,
      modifier = Modifier.size(13.dp)
    )
    Text(
      text = displayLabel,
      style = MaterialTheme.typography.labelSmall,
      fontSize = 10.sp,
      fontWeight = FontWeight.ExtraBold,
      color = textColor,
      maxLines = 1,
      softWrap = false,
      overflow = TextOverflow.Ellipsis
    )
  }
}

@Composable
private fun TrackSquircleBadge(isEmpirical: Boolean) {
  val palette = LocalNeumorphicPalette.current
  Box(
    modifier = Modifier
      .neuRecessed(
        cornerRadius = 10.dp,
        depth = 2.dp,
        cavityColor = palette.surfaceRecessed
      )
      .padding(horizontal = 9.dp, vertical = 5.dp)
  ) {
    Text(
      text = if (isEmpirical) "EMPIRICAL" else "THEORY",
      style = MaterialTheme.typography.labelSmall,
      fontSize = 9.5.sp,
      fontWeight = FontWeight.Bold,
      color = CupertinoIndigo,
      maxLines = 1,
      softWrap = false
    )
  }
}

@Composable
private fun IosScorePill(
  label: String,
  score: Int,
  max: Int,
  modifier: Modifier = Modifier,
  isPrimary: Boolean = false,
  isAssessed: Boolean = true
) {
  val palette = LocalNeumorphicPalette.current
  Column(
    modifier = modifier
      .neuRecessed(
        cornerRadius = 12.dp,
        depth = 2.4.dp,
        cavityColor = palette.surfaceRecessed
      )
      .padding(vertical = 8.dp, horizontal = 4.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontSize = 8.sp,
      letterSpacing = 0.15.sp,
      fontWeight = FontWeight.Bold,
      color = if (isPrimary) CupertinoBlue else MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 1,
      softWrap = false,
      overflow = TextOverflow.Ellipsis
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = if (isAssessed) "$score/$max" else "N/A",
      style = MaterialTheme.typography.titleSmall,
      fontFamily = JetBrainsMonoFamily,
      fontWeight = FontWeight.ExtraBold,
      maxLines = 1,
      softWrap = false,
      color = when {
        !isAssessed -> CupertinoAmber
        isPrimary -> CupertinoBlue
        else -> MaterialTheme.colorScheme.onSurface
      }
    )
  }
}

@Composable
private fun RefereeDimensionBreakdownCard(review: PaperReview) {
  val rubric = remember(
    review.id,
    review.editorNote,
    review.credibilityScore,
    review.methodologyScore,
    review.mathRigorScore,
    review.reproducibilityScore,
    review.verdict,
    review.scoreStatus
  ) {
    review.toRubric()
  }
  val criteria = remember(rubric) { rubric.criteriaList() }
  val resolvedScoreStatus = remember(review.id, review.scoreStatus, review.verdict, review.credibilityScore) {
    PaperReviewRubric.resolveScoreStatus(review)
  }

  IosGroupedCard(
    header = "Structured Appraisal Rubric (6-Axis Weighted Composite)"
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      val rubricStatusLabel = when {
        rubric.isAssessed && resolvedScoreStatus == ScoreStatus.CLIENT_DRAFT ->
          "CLIENT DRAFT ${rubric.overallCredibilityScore}/100"
        rubric.isAssessed && resolvedScoreStatus.isProvisionalOrDraft() ->
          "AI PROVISIONAL ${rubric.overallCredibilityScore}/100"
        rubric.isAssessed -> "WEIGHTED ${rubric.overallCredibilityScore}/100"
        resolvedScoreStatus == ScoreStatus.SCREENING_SIGNAL -> "SCREENING SIGNAL (SCORE WITHHELD)"
        else -> "NOT ASSESSED (READINESS BLOCKED)"
      }
      Text(
        text = rubricStatusLabel,
        style = MaterialTheme.typography.labelSmall,
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Bold,
        color = if (rubric.isAssessed) CupertinoBlue else CupertinoAmber,
        modifier = Modifier
          .weight(1f)
          .testTag("rubric_score_status_label")
      )
      Spacer(modifier = Modifier.width(8.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
          modifier = Modifier
            .clip(SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f))
            .background(CupertinoIndigo.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 3.dp)
        ) {
          Text(
            text = "SCI ${rubric.refereeConfidence}/5",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.Bold,
            color = CupertinoIndigo,
            maxLines = 1,
            softWrap = false
          )
        }
        Box(
          modifier = Modifier
            .clip(SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f))
            .background(CupertinoGreen.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 3.dp)
        ) {
          Text(
            text = "EXT ${rubric.extractionConfidence}/5",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.Bold,
            color = CupertinoGreen,
            maxLines = 1,
            softWrap = false
          )
        }
      }
    }
    Spacer(modifier = Modifier.height(12.dp))

    // 6-Axis Scientific Radar Polygon + Executive Telemetry Summary
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      IosSixAxisRadarChart(
        methodology = rubric.methodology,
        mathRigor = rubric.mathematicalRigor,
        significance = rubric.significance,
        reproducibility = rubric.reproducibility,
        originality = rubric.originality,
        clarity = rubric.clarity,
        isAssessed = rubric.isAssessed,
        size = 152.dp
      )
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Text(
          text = "6-AXIS FINGERPRINT",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFamily,
          fontSize = 9.sp,
          fontWeight = FontWeight.ExtraBold,
          color = CupertinoIndigo
        )
        Text(
          text = if (rubric.isAssessed) {
            "Weighted hexagonal profile across Methodology (25%), Math Rigor (20%), Significance (15%), Reproducibility (15%), Originality (15%), and Clarity (10%)."
          } else {
            "Numeric 6-axis rubric scores are withheld until quantitative readiness and human/server verification requirements are satisfied."
          },
          style = MaterialTheme.typography.labelSmall,
          fontSize = 10.sp,
          lineHeight = 14.5.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        EditorialMetricPill(
          label = "COMPOSITE",
          value = if (rubric.isAssessed) "${rubric.overallCredibilityScore}/100" else "WITHHELD",
          accentColor = if (rubric.isAssessed) CupertinoBlue else CupertinoAmber
        )
      }
    }
    Spacer(modifier = Modifier.height(12.dp))

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
      criteria.forEach { criterion ->
        val barColor = when {
          !rubric.isAssessed -> CupertinoAmber
          criterion.score >= 8 -> CupertinoGreen
          criterion.score >= 6 -> CupertinoBlue
          criterion.score >= 4 -> CupertinoAmber
          else -> CupertinoRed
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "${criterion.criterion} (${criterion.weightPercent}%)",
              style = MaterialTheme.typography.bodySmall,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.weight(1f)
            )
            Text(
              text = if (rubric.isAssessed) "${criterion.score} / ${criterion.maxScore}" else "N/A",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.Bold,
              color = barColor
            )
          }
          LinearProgressIndicator(
            progress = {
              if (rubric.isAssessed) (criterion.score.toFloat() / criterion.maxScore.toFloat()).coerceIn(0f, 1f) else 0f
            },
            modifier = Modifier
              .fillMaxWidth()
              .height(6.dp)
              .clip(SquircleShape(cornerRadius = 3.dp, smoothing = 0.88f)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
          )
          if (criterion.justification.isNotBlank()) {
            Text(
              text = DossierFormattingEngine.cleanAcademicProse(criterion.justification),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    }
  }
}

@Composable
private fun DossierSectionCard(
  stageNumber: String,
  title: String,
  badgeColor: Color,
  body: String,
  textScale: Float = 1.0f,
  useMonospace: Boolean = false
) {
  val context = LocalContext.current
  val parsedBlocks = remember(body) {
    DossierFormattingEngine.parseStructuredBlocks(body, stripInternalTags = true)
  }

  IosGroupedCard {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      val badgeShape = SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f)
      Box(
        modifier = Modifier
          .clip(badgeShape)
          .background(badgeColor.copy(alpha = 0.14f))
          .border(0.6.dp, badgeColor.copy(alpha = 0.30f), badgeShape)
          .padding(horizontal = 9.dp, vertical = 4.dp)
      ) {
        Text(
          text = stageNumber,
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFamily,
          fontWeight = FontWeight.Bold,
          color = badgeColor
        )
      }

      IconButton(
        onClick = {
          val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
          val cleanedCopy = DossierFormattingEngine.cleanAcademicProse(body)
          clipboard.setPrimaryClip(ClipData.newPlainText(title, cleanedCopy))
          Toast.makeText(context, "Copied $title", Toast.LENGTH_SHORT).show()
        }
      ) {
        Icon(
          imageVector = Icons.Default.ContentCopy,
          contentDescription = "Copy section",
          tint = CupertinoBlue,
          modifier = Modifier.size(18.dp)
        )
      }
    }

    Text(
      text = title,
      style = MaterialTheme.typography.titleMedium,
      fontFamily = PlayfairDisplayFamily,
      fontSize = 17.5.sp,
      fontWeight = FontWeight.Bold,
      color = MaterialTheme.colorScheme.onSurface
    )

    Spacer(modifier = Modifier.height(8.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    Spacer(modifier = Modifier.height(10.dp))

    if (useMonospace) {
      Text(
        text = DossierFormattingEngine.cleanAcademicProse(body),
        style = MaterialTheme.typography.bodyMedium.copy(
          fontFamily = JetBrainsMonoFamily,
          fontSize = (13f * textScale).sp,
          lineHeight = (20f * textScale).sp
        ),
        color = MaterialTheme.colorScheme.onSurface
      )
    } else if (parsedBlocks.isEmpty()) {
      Text(
        text = "No findings recorded for this stage.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    } else {
      StructuredReportBlocksColumn(
        blocks = parsedBlocks,
        textScale = textScale
      )
    }
  }
}

@Composable
private fun StructuredReportBlocksColumn(
  blocks: List<ReportBlock>,
  textScale: Float
) {
  val bodyStyle = MaterialTheme.typography.bodyMedium.copy(
    fontSize = (14.2f * textScale).sp,
    lineHeight = (21.5f * textScale).sp
  )

  Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
    blocks.forEach { block ->
      when (block) {
        is ReportBlock.SubHeader -> {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            if (block.tag.isNotBlank()) {
              val tagShape = SquircleShape(cornerRadius = 5.dp, smoothing = 0.88f)
              Box(
                modifier = Modifier
                  .clip(tagShape)
                  .background(CupertinoBlue.copy(alpha = 0.11f))
                  .padding(horizontal = 7.dp, vertical = 2.5.dp)
              ) {
                Text(
                  text = block.tag.uppercase(Locale.US),
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = (10f * textScale).sp,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoBlue
                )
              }
            }
            Text(
              text = block.title,
              style = MaterialTheme.typography.titleSmall.copy(
                fontSize = (14.5f * textScale).sp,
                lineHeight = (20f * textScale).sp
              ),
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }

        is ReportBlock.SeverityCard -> {
          val accent = when (block.level) {
            SeverityLevel.CRITICAL, SeverityLevel.MUST_FIX, SeverityLevel.FAIL -> CupertinoRed
            SeverityLevel.MAJOR, SeverityLevel.SHOULD_FIX, SeverityLevel.WARN -> CupertinoAmber
            SeverityLevel.MINOR -> CupertinoIndigo
            SeverityLevel.DISMISSED, SeverityLevel.PASS -> CupertinoGreen
            SeverityLevel.RECOMMENDED -> CupertinoBlue
          }
          val cardShape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.88f)
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(cardShape)
              .background(accent.copy(alpha = 0.08f))
              .border(0.75.dp, accent.copy(alpha = 0.32f), cardShape)
              .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
          ) {
            val pillShape = SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f)
            Box(
              modifier = Modifier
                .clip(pillShape)
                .background(accent)
                .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
              Text(
                text = block.label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (9.5f * textScale).sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
              )
            }
            Text(
              text = block.body,
              style = bodyStyle,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }

        is ReportBlock.Callout -> {
          val accent = when (block.tone) {
            CalloutTone.BOTTOM_LINE -> CupertinoBlue
            CalloutTone.FUTURE_RESEARCH -> CupertinoIndigo
            CalloutTone.ALERT -> CupertinoAmber
            CalloutTone.INFO -> MaterialTheme.colorScheme.primary
          }
          val cardShape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.88f)
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(cardShape)
              .background(accent.copy(alpha = 0.09f))
              .border(0.75.dp, accent.copy(alpha = 0.30f), cardShape)
              .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Text(
              text = block.title.uppercase(Locale.US),
              style = MaterialTheme.typography.labelSmall.copy(
                fontSize = (10.5f * textScale).sp
              ),
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.Bold,
              color = accent
            )
            Text(
              text = block.body,
              style = bodyStyle,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }

        is ReportBlock.Bullet -> {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = block.marker,
              style = MaterialTheme.typography.labelMedium.copy(
                fontSize = (12.5f * textScale).sp,
                lineHeight = (21.5f * textScale).sp
              ),
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.Bold,
              color = CupertinoBlue,
              modifier = Modifier.widthIn(min = if (block.marker.length > 3) 34.dp else 18.dp)
            )
            Text(
              text = block.body,
              style = bodyStyle,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.weight(1f)
            )
          }
        }

        is ReportBlock.Equation -> {
          val eqShape = SquircleShape(cornerRadius = 7.dp, smoothing = 0.88f)
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .clip(eqShape)
              .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
              .border(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), eqShape)
              .padding(horizontal = 11.dp, vertical = 8.dp)
          ) {
            Text(
              text = block.expression,
              style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = JetBrainsMonoFamily,
                fontSize = (12.5f * textScale).sp,
                lineHeight = (19f * textScale).sp
              ),
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }

        is ReportBlock.AuditTable -> {
          val tableShape = SquircleShape(cornerRadius = 10.dp, smoothing = 0.88f)
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(tableShape)
              .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), tableShape)
          ) {
            // Compact table header strip
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .background(CupertinoIndigo.copy(alpha = 0.12f))
                .padding(horizontal = 10.dp, vertical = 7.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = block.headers.joinToString(" • ").uppercase(Locale.US),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (9.5f * textScale).sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoIndigo,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = "${block.rows.size} DIAGNOSTIC CHECKS",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = (9f * textScale).sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
              )
            }

            block.rows.forEachIndexed { rowIdx, cells ->
              if (rowIdx > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
              }
              val dimText = cells.getOrElse(0) { "" }
              val evidenceText = if (cells.size >= 4) cells[1] else ""
              val statusRaw = when {
                cells.size >= 4 -> cells[2]
                cells.size == 3 -> cells[1]
                else -> ""
              }.trim()
              val statusUpper = statusRaw.uppercase(Locale.US)
              val detailText = when {
                cells.size >= 4 -> cells[3]
                cells.size == 3 -> cells[2]
                cells.size == 2 -> cells[1]
                else -> ""
              }
              val badgeColor = when {
                statusUpper == "PASS" || statusUpper.contains("LOW RISK") || statusUpper.contains("DIRECTLY APPLICABLE") -> CupertinoGreen
                statusUpper in setOf("WARN", "MAJOR") || statusUpper.contains("CONCERNS") || statusUpper.contains("PARTIALLY") || statusUpper.contains("UNDETERMINED") -> CupertinoAmber
                statusUpper in setOf("FAIL", "CRITICAL") || statusUpper.contains("HIGH RISK") -> CupertinoRed
                else -> CupertinoIndigo
              }
              val isCompactPill = statusRaw.isNotBlank() && statusRaw.length <= 24
              val rowBg = if (rowIdx % 2 == 0) {
                MaterialTheme.colorScheme.surface
              } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
              }

              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .background(rowBg)
                  .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.5.dp)
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Text(
                    text = dimText,
                    style = MaterialTheme.typography.labelMedium.copy(
                      fontSize = (12.5f * textScale).sp
                    ),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                  )
                  if (isCompactPill) {
                    Spacer(modifier = Modifier.width(8.dp))
                    val statusPill = SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f)
                    Box(
                      modifier = Modifier
                        .clip(statusPill)
                        .background(badgeColor)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                      Text(
                        text = statusUpper,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = (9f * textScale).sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        softWrap = false
                      )
                    }
                  }
                }
                if (statusRaw.isNotBlank() && !isCompactPill) {
                  Text(
                    text = statusRaw,
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFamily,
                      fontSize = (10.5f * textScale).sp
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = badgeColor
                  )
                }
                if (evidenceText.isNotBlank()) {
                  Text(
                    text = evidenceText,
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFamily,
                      fontSize = (10.5f * textScale).sp,
                      lineHeight = (15f * textScale).sp
                    ),
                    color = CupertinoBlue
                  )
                }
                if (detailText.isNotBlank()) {
                  Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodySmall.copy(
                      fontSize = (12.8f * textScale).sp,
                      lineHeight = (18.5f * textScale).sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                  )
                }
              }
            }
          }
        }

        is ReportBlock.Paragraph -> {
          Text(
            text = block.text,
            style = bodyStyle,
            color = MaterialTheme.colorScheme.onSurface
          )
        }
      }
    }
  }
}

@Composable
private fun AuthorRevisionNotesCard(
  notes: String,
  onNotesChange: (String) -> Unit,
  onSaveNotes: () -> Unit
) {
  IosGroupedCard(
    header = "Author Revision & Rebuttal Scratchpad"
  ) {
    Text(
      text = "Track your experiments, responses to Reviewer 2, and camera-ready checklist items.",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
      value = notes,
      onValueChange = onNotesChange,
      placeholder = { Text("Add rebuttal notes or TODO experiments...") },
      modifier = Modifier
        .fillMaxWidth()
        .testTag("author_notes_input"),
      minLines = 3,
      maxLines = 6,
      shape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f),
      colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = CupertinoBlue
      )
    )
    Spacer(modifier = Modifier.height(10.dp))
    IosSquircleButton(
      text = "Save Notes to SQL & Cloud Dossier",
      onClick = onSaveNotes,
      icon = Icons.Default.CheckCircle,
      containerColor = CupertinoBlue,
      cornerRadius = 9.dp,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("save_author_notes_button")
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvidenceLedgerCard(
  findings: List<ReviewFinding>,
  textScale: Float = 1.0f
) {
  val context = LocalContext.current
  var inspectedFinding by remember { mutableStateOf<ReviewFinding?>(null) }
  var selectedLedgerFilter by remember { mutableIntStateOf(0) }
  val verifiedCount = findings.count { it.status == FindingStatus.VERIFIED }
  val partialCount = findings.count { it.status == FindingStatus.PARTIALLY_SUPPORTED }
  val contradictedCount = findings.count { it.status == FindingStatus.CONTRADICTED }
  val unverifiedCount = findings.count { it.status == FindingStatus.UNVERIFIED }
  val criticalCount = findings.count {
    it.status != FindingStatus.CONTRADICTED && it.severity.equals("CRITICAL", ignoreCase = true)
  }
  val majorCount = findings.count {
    it.status != FindingStatus.CONTRADICTED && it.severity.equals("MAJOR", ignoreCase = true)
  }
  val highSeverityCount = criticalCount + majorCount

  val visibleFindings = remember(findings, selectedLedgerFilter) {
    when (selectedLedgerFilter) {
      1 -> findings.filter { it.status == FindingStatus.VERIFIED }
      2 -> findings.filter {
        it.status != FindingStatus.CONTRADICTED &&
          (it.severity.equals("CRITICAL", ignoreCase = true) || it.severity.equals("MAJOR", ignoreCase = true))
      }
      3 -> findings.filter { it.status == FindingStatus.UNVERIFIED || it.status == FindingStatus.PARTIALLY_SUPPORTED }
      4 -> findings.filter { it.status == FindingStatus.CONTRADICTED }
      else -> findings
    }
  }

  IosGroupedCard(
    header = "Source-Anchored Evidence Ledger (${findings.size} Findings)",
    footer = "$verifiedCount Verified • $unverifiedCount Unverified • $contradictedCount Contradicted/Dismissed. Every VERIFIED finding is checked against extracted manuscript text."
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.testTag("evidence_ledger_card")
    ) {
      NeuStackedLedgerBar(
        verifiedCount = verifiedCount,
        partiallySupportedCount = partialCount,
        unverifiedCount = unverifiedCount,
        contradictedCount = contradictedCount,
        criticalCount = criticalCount,
        majorCount = majorCount
      )

      // Interactive Ledger Filter Console
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        val filterOptions = listOf(
          Triple(0, "ALL (${findings.size})", CupertinoBlue),
          Triple(1, "VERIFIED ($verifiedCount)", CupertinoGreen),
          Triple(2, "CRIT/MAJOR ($highSeverityCount)", CupertinoRed),
          Triple(3, "UNVERIFIED (${unverifiedCount + partialCount})", CupertinoAmber),
          Triple(4, "DISMISSED ($contradictedCount)", CupertinoIndigo)
        )
        filterOptions.forEach { (idx, label, tint) ->
          val isSelected = selectedLedgerFilter == idx
          val pillShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
          Box(
            modifier = Modifier
              .clip(pillShape)
              .background(if (isSelected) tint else tint.copy(alpha = 0.10f))
              .border(0.6.dp, if (isSelected) tint else tint.copy(alpha = 0.30f), pillShape)
              .clickable { selectedLedgerFilter = idx }
              .padding(horizontal = 9.dp, vertical = 5.dp)
          ) {
            Text(
              text = label,
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 8.8.sp,
              fontWeight = FontWeight.ExtraBold,
              color = if (isSelected) Color.White else tint,
              maxLines = 1,
              softWrap = false
            )
          }
        }
      }

      visibleFindings.forEach { finding ->
        val accent = when {
          finding.status == FindingStatus.CONTRADICTED -> MaterialTheme.colorScheme.onSurfaceVariant
          finding.severity.equals("CRITICAL", ignoreCase = true) -> CupertinoRed
          finding.severity.equals("MAJOR", ignoreCase = true) -> CupertinoAmber
          finding.severity.equals("MINOR", ignoreCase = true) -> CupertinoIndigo
          else -> CupertinoBlue
        }
        val statusColor = when (finding.status) {
          FindingStatus.VERIFIED -> CupertinoGreen
          FindingStatus.PARTIALLY_SUPPORTED -> CupertinoBlue
          FindingStatus.UNVERIFIED -> CupertinoAmber
          FindingStatus.CONTRADICTED, FindingStatus.NOT_APPLICABLE -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val cardShape = SquircleShape(cornerRadius = 10.dp, smoothing = 0.88f)
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(accent.copy(alpha = 0.07f))
            .border(0.75.dp, accent.copy(alpha = 0.30f), cardShape)
            .padding(11.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
          ) {
            FlowRow(
              modifier = Modifier.weight(1f),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              Box(
                modifier = Modifier
                  .clip(SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f))
                  .background(accent)
                  .padding(horizontal = 6.dp, vertical = 2.dp)
              ) {
                Text(
                  text = "${finding.id} • ${finding.severity}",
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = 9.sp,
                  fontWeight = FontWeight.Bold,
                  color = Color.White,
                  maxLines = 1,
                  softWrap = false
                )
              }
              Box(
                modifier = Modifier
                  .clip(SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f))
                  .background(statusColor)
                  .padding(horizontal = 6.dp, vertical = 2.dp)
              ) {
                Text(
                  text = finding.status.displayBadge,
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = 9.sp,
                  fontWeight = FontWeight.Bold,
                  color = Color.White,
                  maxLines = 1,
                  softWrap = false
                )
              }
              if (finding.reportingStatus == "NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL") {
                Box(
                  modifier = Modifier
                    .clip(SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f))
                    .background(CupertinoAmber)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag("finding_not_assessable_badge_${finding.id}")
                ) {
                  Text(
                    text = "NOT ASSESSABLE",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false
                  )
                }
              }
            }
            val pageNum = finding.supportingEvidence.firstOrNull()?.pageNumber ?: 0
            if (pageNum > 0 || finding.supportingEvidence.isNotEmpty() || finding.counterEvidence.isNotEmpty()) {
              Spacer(modifier = Modifier.width(6.dp))
              Box(
                modifier = Modifier
                  .clip(SquircleShape(cornerRadius = 5.dp, smoothing = 0.88f))
                  .background(CupertinoBlue.copy(alpha = 0.12f))
                  .clickable { inspectedFinding = finding }
                  .padding(horizontal = 7.dp, vertical = 3.dp)
                  .testTag("inspect_evidence_page_${finding.id}")
              ) {
                Text(
                  text = if (pageNum > 0) "PAGE $pageNum ↗" else "SOURCE ↗",
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  fontSize = 9.5.sp,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoBlue,
                  maxLines = 1,
                  softWrap = false
                )
              }
            }
          }

          Text(
            text = finding.title,
            style = MaterialTheme.typography.bodyMedium.copy(
              fontSize = (13.5f * textScale).sp,
              fontWeight = FontWeight.Bold
            ),
            color = MaterialTheme.colorScheme.onSurface
          )

          Text(
            text = finding.allegation,
            style = MaterialTheme.typography.bodySmall.copy(
              fontSize = (12.5f * textScale).sp,
              lineHeight = (18f * textScale).sp
            ),
            color = MaterialTheme.colorScheme.onSurface
          )

          if (finding.methodologicalJustification.isNotBlank()) {
            Text(
              text = "Why it matters: ${finding.methodologicalJustification}",
              style = MaterialTheme.typography.labelSmall.copy(
                fontSize = (11.5f * textScale).sp,
                lineHeight = (16f * textScale).sp
              ),
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }

          val primaryAnchor = finding.supportingEvidence.firstOrNull()
          val quote = primaryAnchor?.exactQuote?.trim().orEmpty()
          if (quote.isNotBlank()) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .clip(SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                .clickable { inspectedFinding = finding }
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("inspect_evidence_quote_${finding.id}"),
              verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
              Text(
                text = "Evidence: \"$quote\"",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
              Text(
                text = "Tap to inspect anchor location, section & provenance",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = CupertinoBlue
              )
            }
          }

          val counter = finding.counterEvidence.firstOrNull()?.exactQuote?.trim().orEmpty()
          if (counter.isNotBlank()) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .clip(SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f))
                .background(CupertinoGreen.copy(alpha = 0.10f))
                .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
              Text(
                text = "Counterevidence: \"$counter\"",
                style = MaterialTheme.typography.labelSmall,
                color = CupertinoGreen
              )
            }
          }

          if (finding.flawTier.isNotBlank() || finding.reportingStatus.isNotBlank()) {
            val tierText = buildList {
              if (finding.flawTier.isNotBlank()) {
                add("Severity tier: ${FlawSeverityTier.fromNameOrDefault(finding.flawTier).displayLabel}")
              }
              if (finding.reportingStatus.isNotBlank()) {
                add("Reporting status: ${ReportingStatus.fromNameOrDefault(finding.reportingStatus).displayLabel}")
              }
            }.joinToString(" • ")
            Text(
              text = tierText,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              color = CupertinoIndigo
            )
          }

          if (finding.recommendedCorrection.isNotBlank() && finding.status != FindingStatus.CONTRADICTED) {
            Text(
              text = "Required action: ${finding.recommendedCorrection}",
              style = MaterialTheme.typography.labelSmall,
              color = CupertinoBlue
            )
          }

          val hasTechnicalProvenance = finding.verificationNotes.isNotBlank() ||
            finding.overturnEvidence.isNotBlank() ||
            finding.provenanceSummary.isNotBlank() ||
            (primaryAnchor?.startOffset != null && primaryAnchor.startOffset > 0)
          if (hasTechnicalProvenance) {
            var showProvenance by remember(finding.id) { mutableStateOf(false) }
            TextButton(
              onClick = { showProvenance = !showProvenance },
              modifier = Modifier
                .testTag("toggle_technical_provenance_${finding.id}")
            ) {
              Text(
                text = if (showProvenance) "Hide technical provenance" else "Technical provenance & defense record",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            if (showProvenance) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(SquircleShape(cornerRadius = 6.dp, smoothing = 0.88f))
                  .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                  .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                val startOff = primaryAnchor?.startOffset
                val endOff = primaryAnchor?.endOffset
                if (primaryAnchor != null && ((startOff != null && startOff > 0) || (endOff != null && endOff > 0))) {
                  Text(
                    text = "Source offsets: Page ${primaryAnchor.pageNumber} [${startOff ?: 0}–${endOff ?: 0}]",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                if (finding.verificationNotes.isNotBlank()) {
                  Text(
                    text = "Defense / Audit record: ${finding.verificationNotes}",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = statusColor
                  )
                }
                if (finding.overturnEvidence.isNotBlank() && finding.status != FindingStatus.CONTRADICTED) {
                  Text(
                    text = "Minimum overturn evidence: ${finding.overturnEvidence}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                if (finding.provenanceSummary.isNotBlank()) {
                  Text(
                    text = "Parser / Rule / Coverage: ${finding.provenanceSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }
          }
        }
      }
    }
  }

  val activeFinding = inspectedFinding
  if (activeFinding != null) {
    AlertDialog(
      onDismissRequest = { inspectedFinding = null },
      modifier = Modifier.testTag("evidence_anchor_inspector_dialog"),
      title = {
        Text(
          text = "${activeFinding.id} • Source Evidence Anchors",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold
        )
      },
      text = {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Text(
            text = activeFinding.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
          )
          Text(
            text = "Status: ${activeFinding.status.displayBadge} • Severity: ${activeFinding.severity}",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            color = CupertinoBlue
          )

          if (activeFinding.supportingEvidence.isNotEmpty()) {
            Text(
              text = "Supporting Source Passages (${activeFinding.supportingEvidence.size})",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface
            )
            activeFinding.supportingEvidence.forEachIndexed { idx, anchor ->
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f))
                  .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                  .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                val locParts = buildList {
                  if (anchor.pageNumber > 0) add("Page ${anchor.pageNumber}")
                  anchor.section?.takeIf { it.isNotBlank() }?.let { add(it) }
                  if ((anchor.startOffset ?: 0) > 0 || (anchor.endOffset ?: 0) > 0) {
                    add("Chars ${anchor.startOffset ?: 0}–${anchor.endOffset ?: 0}")
                  }
                  if (!anchor.documentId.isNullOrBlank()) add("Doc ${anchor.documentId}")
                }
                Text(
                  text = locParts.ifEmpty { listOf("Anchor #${idx + 1}") }.joinToString(" • "),
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoBlue
                )
                if (!anchor.boundingBox.isNullOrEmpty() && anchor.boundingBox.size == 4) {
                  val b = anchor.boundingBox
                  Text(
                    text = "Normalized bbox: [${"%.2f".format(b[0])}, ${"%.2f".format(b[1])}, ${"%.2f".format(b[2])}, ${"%.2f".format(b[3])}]",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                Text(
                  text = "\"${anchor.exactQuote}\"",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface
                )
              }
            }
          }

          if (activeFinding.counterEvidence.isNotEmpty()) {
            Text(
              text = "Counterevidence Passages (${activeFinding.counterEvidence.size})",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = CupertinoGreen
            )
            activeFinding.counterEvidence.forEach { ce ->
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f))
                  .background(CupertinoGreen.copy(alpha = 0.10f))
                  .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                Text(
                  text = buildList {
                    if (ce.pageNumber > 0) add("Page ${ce.pageNumber}")
                    ce.section?.takeIf { it.isNotBlank() }?.let { add(it) }
                  }.ifEmpty { listOf("Defense Passage") }.joinToString(" • "),
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoGreen
                )
                Text(
                  text = "\"${ce.exactQuote}\"",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface
                )
              }
            }
          }

          if (activeFinding.provenanceSummary.isNotBlank()) {
            Text(
              text = "Provenance: ${activeFinding.provenanceSummary}",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 10.sp,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      },
      confirmButton = {
        val primaryQuote = activeFinding.supportingEvidence.firstOrNull()?.exactQuote.orEmpty()
        if (primaryQuote.isNotBlank()) {
          TextButton(
            onClick = {
              val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
              cm?.setPrimaryClip(ClipData.newPlainText("Evidence Quote", primaryQuote))
              Toast.makeText(context, "Evidence quote copied", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.testTag("copy_evidence_anchor_quote_button")
          ) {
            Text("Copy Quote")
          }
        }
      },
      dismissButton = {
        TextButton(
          onClick = { inspectedFinding = null },
          modifier = Modifier.testTag("close_evidence_anchor_inspector_button")
        ) {
          Text("Close")
        }
      }
    )
  }
}

@Composable
private fun PdfAndOfflineExportCard(
  review: PaperReview,
  isCachedOffline: Boolean,
  isExportingPdf: Boolean,
  onSharePdf: (PdfExportScope) -> Unit,
  onSaveOfflineCache: () -> Unit
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var isSavingPdf by remember { mutableStateOf(false) }
  var selectedExportScope by rememberSaveable { mutableStateOf(PdfExportScope.SCIENTIFIC_APPRAISAL_REPORT) }

  val suggestedFileName = remember(review.title, selectedExportScope) {
    val slug = review.title
      .lowercase(Locale.US)
      .replace(Regex("""[^a-z0-9]+"""), "_")
      .trim('_')
      .take(38)
      .ifBlank { "paper_critic_dossier" }
    "${slug}_${selectedExportScope.fileSuffix}.pdf"
  }

  val savePdfLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/pdf")
  ) { uri ->
    if (uri != null) {
      isSavingPdf = true
      scope.launch {
        val res = PdfReportExporter.writePdfToUri(context, review, uri, selectedExportScope)
        isSavingPdf = false
        res.onSuccess {
          Toast.makeText(context, "Saved ${selectedExportScope.displayName} (.pdf)", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
          Toast.makeText(context, "PDF save failed: ${err.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
      }
    }
  }

  IosGroupedCard(
    header = "Export & Share Publication-Grade PDF",
    footer = "Scientific Appraisal Report exports a focused evidence-first A4 report (zero rubric truncation, widow/orphan pagination). Full Appendix also appends raw Stage 01 Red Team, Fortify Q&A, and Copyedit logs."
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        IosSquircleIconBadge(
          icon = Icons.Default.PictureAsPdf,
          tint = CupertinoRed,
          size = 38.dp,
          cornerRadius = 8.dp
        )
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = selectedExportScope.displayName,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
          )
          Text(
            text = if (selectedExportScope == PdfExportScope.SCIENTIFIC_APPRAISAL_REPORT) {
              "Evidence-first A4 report: Coverage disclosure, untruncated 6-axis rubric, Findings Ledger & Quantitative Audit."
            } else {
              "Complete archive including full Scientific Appraisal Report plus raw Stage 01, Reviewer 2 Q&A & Copyedit appendices."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }

      val scopes = PdfExportScope.entries
      IosSegmentedControl(
        items = scopes.map { it.shortLabel },
        selectedIndex = scopes.indexOf(selectedExportScope).coerceAtLeast(0),
        onSelect = { idx -> selectedExportScope = scopes[idx] },
        modifier = Modifier.testTag("pdf_export_scope_selector")
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        IosSquircleButton(
          text = if (isExportingPdf) "Rendering PDF..." else "Share PDF",
          onClick = { onSharePdf(selectedExportScope) },
          enabled = !isExportingPdf,
          icon = Icons.Default.Share,
          containerColor = CupertinoRed,
          cornerRadius = 9.dp,
          modifier = Modifier
            .weight(1f)
            .testTag("share_pdf_report_button")
        )
        IosSecondarySquircleButton(
          text = if (isSavingPdf) "Saving..." else "Save .pdf File",
          onClick = { savePdfLauncher.launch(suggestedFileName) },
          enabled = !isSavingPdf,
          icon = Icons.Default.Download,
          tintColor = CupertinoBlue,
          cornerRadius = 9.dp,
          modifier = Modifier
            .weight(1f)
            .testTag("save_pdf_file_button")
        )
      }

      IosInsetDivider()

      IosSecondarySquircleButton(
        text = if (isCachedOffline) "Verified in Room Offline Cache (Re-Save)" else "Save to Room Offline Database",
        onClick = onSaveOfflineCache,
        icon = Icons.Default.OfflinePin,
        tintColor = if (isCachedOffline) CupertinoGreen else CupertinoAmber,
        cornerRadius = 9.dp,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("cache_offline_room_button")
      )
    }
  }
}

@Composable
private fun PlainTextExportCard(
  plainText: String,
  textScale: Float = 1.0f,
  onCopy: () -> Unit
) {
  val context = LocalContext.current
  val saveTxtLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
    contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
  ) { uri ->
    if (uri != null) {
      runCatching {
        context.contentResolver.openOutputStream(uri)?.use { out ->
          out.write(plainText.toByteArray(Charsets.UTF_8))
        }
      }.onSuccess {
        Toast.makeText(context, "Saved referee report (.txt) to device", Toast.LENGTH_SHORT).show()
      }.onFailure { err ->
        Toast.makeText(context, "Save failed: ${err.localizedMessage}", Toast.LENGTH_SHORT).show()
      }
    }
  }

  IosGroupedCard(
    header = "Stage 10_render • Plain-Text Referee Report"
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
        text = "Zero-markdown ASCII dossier ready for OpenReview, HotCRP, ScholarOne, or local .txt archive.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        IosSecondarySquircleButton(
          text = "Copy All",
          onClick = onCopy,
          icon = Icons.Default.ContentCopy,
          tintColor = CupertinoBlue,
          cornerRadius = 9.dp,
          modifier = Modifier
            .weight(1f)
            .testTag("copy_plain_text_button")
        )
        IosSquircleButton(
          text = "Save .txt File",
          onClick = { saveTxtLauncher.launch("is_it_credible_referee_report.txt") },
          icon = Icons.Default.Description,
          containerColor = CupertinoBlue,
          cornerRadius = 9.dp,
          modifier = Modifier
            .weight(1f)
            .testTag("save_plain_text_file_button")
        )
      }
    }

    Spacer(modifier = Modifier.height(10.dp))

    Box(
      modifier = Modifier
        .fillMaxWidth()
        .clip(SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f))
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
        .padding(12.dp)
    ) {
      Text(
        text = plainText,
        fontFamily = JetBrainsMonoFamily,
        fontSize = (12f * textScale).sp,
        lineHeight = (18f * textScale).sp,
        color = MaterialTheme.colorScheme.onSurface
      )
    }
  }
}
