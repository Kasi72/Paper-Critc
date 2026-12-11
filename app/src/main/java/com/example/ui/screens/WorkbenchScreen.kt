package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.ai.ForensicPreFlightReport
import com.example.data.ai.ManuscriptForensicEngine
import com.example.data.ai.QuantFindingStatus
import com.example.data.model.BenchmarkManuscript
import com.example.data.model.BenchmarkManuscriptCatalog
import com.example.data.model.PaperReview
import com.example.data.model.PipelineOptions
import com.example.ui.components.IosGroupedCard
import com.example.ui.components.IosInsetDivider
import com.example.ui.components.IosSecondarySquircleButton
import com.example.ui.components.IosSegmentedControl
import com.example.ui.components.IosSettingToggleRow
import com.example.ui.components.IosSquircleButton
import com.example.ui.components.IosSquircleIconBadge
import com.example.ui.components.IosSubTabBar
import com.example.ui.components.IosSubTabEntry
import com.example.ui.components.LocalNeumorphicPalette
import com.example.ui.components.SquircleShape
import com.example.ui.components.EditorialMetricPill
import com.example.ui.components.neuRaised
import com.example.ui.components.neuRecessed
import com.example.ui.theme.AmberGold400
import com.example.ui.theme.CupertinoAmber
import com.example.ui.theme.CupertinoBlue
import com.example.ui.theme.CupertinoGreen
import com.example.ui.theme.CupertinoIndigo
import com.example.ui.theme.CupertinoRed
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.PlayfairDisplayFamily
import com.example.ui.theme.SlateNavy900
import com.example.ui.viewmodel.PipelineExecutionState
import com.example.ui.viewmodel.WorkbenchFormState
import com.example.util.DossierFormattingEngine

import androidx.compose.material.icons.filled.Attachment
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.CircularProgressIndicator
import com.example.ui.components.PdfPageInspectorModal
import com.example.ui.viewmodel.ExecutionEngineMode
import com.example.ui.viewmodel.ServerVerificationJobState
import java.io.File

@Composable
fun WorkbenchScreen(
  formState: WorkbenchFormState,
  preFlight: ForensicPreFlightReport? = null,
  pipelineState: PipelineExecutionState,
  priorReviews: List<PaperReview> = emptyList(),
  pdfSourceFile: File? = null,
  onInputModeChange: (Int) -> Unit,
  onTitleChange: (String) -> Unit,
  onAuthorsChange: (String) -> Unit,
  onYearChange: (String) -> Unit,
  onVenueChange: (String) -> Unit,
  onManuscriptTextChange: (String) -> Unit,
  onReplicationCodeChange: (String) -> Unit = {},
  onOptionsChange: ((PipelineOptions) -> PipelineOptions) -> Unit,
  onSelectBenchmark: (BenchmarkManuscript) -> Unit,
  onClearForm: () -> Unit,
  onImportDocumentUri: (Uri) -> Unit,
  onImportReplicationCodeUri: (Uri) -> Unit = {},
  onImportSupplementUri: (Uri) -> Unit = {},
  onClearSupplement: () -> Unit = {},
  onDoiOrArxivQueryChange: (String) -> Unit = {},
  onFetchScholarlyDocument: (String) -> Unit = {},
  onLinkPriorReview: (String?) -> Unit = {},
  onRunPipeline: () -> Unit,
  onCancelPipeline: () -> Unit = {},
  onOpenCompletedDossier: (PaperReview) -> Unit,
  confidentialLocalOnly: Boolean = false,
  activeAiProviderSummary: String = "Firebase Gemini (Cloud AI)",
  hasValidRemoteConsent: Boolean = !confidentialLocalOnly,
  onConfirmRemoteInferenceConsent: () -> Unit = {},
  executionEngineMode: ExecutionEngineMode = ExecutionEngineMode.CLIENT_PREVIEW,
  serverVerificationState: ServerVerificationJobState = ServerVerificationJobState.Idle,
  isSignedIn: Boolean = false,
  onExecutionEngineModeChange: (ExecutionEngineMode) -> Unit = {},
  onRunServerVerification: (Boolean) -> Unit = {},
  onCancelServerVerification: () -> Unit = {},
  onDismissServerPrompt: () -> Unit = {}
) {
  var showConfidentialProviderDialog by remember { mutableStateOf(false) }
  var inspectPdfPageNumber by remember { mutableStateOf<Int?>(null) }

  if (inspectPdfPageNumber != null && pdfSourceFile != null && pdfSourceFile.exists()) {
    PdfPageInspectorModal(
      pdfFile = pdfSourceFile,
      initialPage = inspectPdfPageNumber!!,
      documentTitle = formState.title.ifBlank { formState.importedFileName.orEmpty() },
      onDismiss = { inspectPdfPageNumber = null }
    )
  }

  val pendingServerConsent = serverVerificationState as? ServerVerificationJobState.AwaitingConsentConfirmation
  if (pendingServerConsent != null) {
    AlertDialog(
      onDismissRequest = onDismissServerPrompt,
      modifier = Modifier.testTag("server_verification_consent_dialog"),
      title = {
        Text(
          text = "Confirm Trusted Server Verification",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold
        )
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "Private artifacts will be uploaded for consented server screening (${pendingServerConsent.providerSummary}) and signed with ECDSA attestation:",
            style = MaterialTheme.typography.bodySmall
          )
          Text(
            text = "• Manuscript: ${pendingServerConsent.title}\n" +
              "• Manuscript SHA-256: ${pendingServerConsent.manuscriptSha256.take(16)}…\n" +
              (if (pendingServerConsent.supplementSha256.isNotBlank()) "• Supplement SHA-256: ${pendingServerConsent.supplementSha256.take(16)}…\n" else "") +
              (if (pendingServerConsent.codeSha256.isNotBlank()) "• Code SHA-256: ${pendingServerConsent.codeSha256.take(16)}…\n" else "") +
              (if (pendingServerConsent.visionDigestSha256.isNotBlank()) "• PDF Vision Digest: ${pendingServerConsent.visionDigestSha256.take(16)}…\n" else "") +
              "• Framing Mode: ${pendingServerConsent.reviewMode.displayTitle}",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            color = CupertinoBlue
          )
        }
      },
      confirmButton = {
        Button(
          onClick = { onRunServerVerification(true) },
          modifier = Modifier.testTag("confirm_server_verification_button")
        ) {
          Text("Consent & Verify on Server")
        }
      },
      dismissButton = {
        TextButton(
          onClick = onDismissServerPrompt,
          modifier = Modifier.testTag("cancel_server_consent_button")
        ) {
          Text("Cancel")
        }
      }
    )
  }

  val triggerRunPipeline: () -> Unit = {
    if (confidentialLocalOnly && !hasValidRemoteConsent) {
      showConfidentialProviderDialog = true
    } else {
      onRunPipeline()
    }
  }

  if (showConfidentialProviderDialog) {
    AlertDialog(
      onDismissRequest = { showConfidentialProviderDialog = false },
      title = { Text("Confirm Remote AI Inference Provider") },
      text = {
        Text(
          "Local-Only Report Storage keeps your generated review dossier strictly on-device in Room SQLite (no Firestore upload), " +
            "but AI appraisal still sends manuscript text and any attached replication code to your selected remote AI provider:\n\n" +
            "Active Provider: $activeAiProviderSummary\n\n" +
            "This consent is cryptographically bound to the current manuscript content, code package, provider, and account session. Any edit will require fresh confirmation."
        )
      },
      confirmButton = {
        Button(
          onClick = {
            onConfirmRemoteInferenceConsent()
            showConfidentialProviderDialog = false
            onRunPipeline()
          },
          modifier = Modifier.testTag("confirm_remote_provider_inference_button")
        ) {
          Text("Confirm & Run Analysis")
        }
      },
      dismissButton = {
        TextButton(onClick = { showConfidentialProviderDialog = false }) {
          Text("Cancel")
        }
      }
    )
  }
  // Zero-permission Storage Access Framework launchers for PDF, Word (.docx/.doc), Text, and Replication Code
  val pdfPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri: Uri? ->
    if (uri != null) onImportDocumentUri(uri)
  }

  val wordPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri: Uri? ->
    if (uri != null) onImportDocumentUri(uri)
  }

  val textPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri: Uri? ->
    if (uri != null) onImportDocumentUri(uri)
  }

  val universalPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri: Uri? ->
    if (uri != null) onImportDocumentUri(uri)
  }

  val codePackagePickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri: Uri? ->
    if (uri != null) onImportReplicationCodeUri(uri)
  }

  val supplementPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri: Uri? ->
    if (uri != null) onImportSupplementUri(uri)
  }

  // Active sub-tab on the Upload Workbench to eliminate long vertical scrolling:
  // 0 = Import Source, 1 = Manuscript Editor, 2 = Forensic Pre-Flight, 3 = Audit Toggles & Run
  var activeWorkbenchSubTab by rememberSaveable { mutableIntStateOf(0) }
  var activeForensicSubSegment by rememberSaveable { mutableIntStateOf(0) }

  val resolvedPreFlight = preFlight ?: remember(
    formState.manuscriptText,
    formState.options.isEmpirical,
    formState.replicationCodeText,
    formState.coverageReport
  ) {
    val resolvedCov = formState.coverageReport ?: if (formState.manuscriptText.isNotBlank()) {
      com.example.util.DocumentCoverageReport.forCompleteText(
        text = formState.manuscriptText,
        engine = "Direct Text Editor"
      )
    } else {
      com.example.util.DocumentCoverageReport.unknown("Empty manuscript editor")
    }
    ManuscriptForensicEngine.analyzeManuscript(
      text = formState.manuscriptText,
      isEmpiricalTrack = formState.options.isEmpirical,
      replicationCode = formState.replicationCodeText,
      coverageReport = resolvedCov
    )
  }

  val quantIssueCount = resolvedPreFlight.quantForensics.criticalDiscrepancyCount +
    resolvedPreFlight.quantForensics.warningCount
  val forensicAlertCount = resolvedPreFlight.proceduralLeakageAlerts.size +
    resolvedPreFlight.grimAndNumericAlerts.size +
    resolvedPreFlight.symbolAndNotationAlerts.size +
    quantIssueCount

  val activeModuleCount = listOf(
    formState.options.isEmpirical,
    formState.options.enableMathAudit,
    formState.options.enableCodeAudit,
    formState.options.enableEditorNote,
    formState.options.enableCopyeditWriterMode
  ).count { it }

  val subTabs = listOf(
    IosSubTabEntry(
      title = "Files",
      icon = Icons.Default.UploadFile,
      badge = formState.importedFormat.displayBadge.replace(" Document", "")
    ),
    IosSubTabEntry(
      title = "Editor",
      icon = Icons.Default.EditNote,
      badge = "${formState.importedWordCount}w"
    ),
    IosSubTabEntry(
      title = "Scan",
      icon = Icons.Default.Radar,
      badge = if (forensicAlertCount > 0) "$forensicAlertCount!" else "OK"
    ),
    IosSubTabEntry(
      title = "Stages",
      icon = Icons.Default.Tune,
      badge = "$activeModuleCount/5"
    )
  )

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 16.dp, vertical = 14.dp),
    verticalArrangement = Arrangement.spacedBy(15.dp)
  ) {
    // Authentic ui-neumorphism Hero Section modeled directly on the reference layout:
    // 1) Deeply carved INSET top hero capsule with extruded circular "30" medallion on the left
    // 2) Twin side-by-side raised Bento capsules right underneath (Live Telemetry + Tactile Run Audit)
    val palette = LocalNeumorphicPalette.current
    val isRunningNow = pipelineState is PipelineExecutionState.Running

    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      // 1. Carved Inset Top Hero Capsule
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 4.dp)
          .neuRecessed(
            cornerRadius = 28.dp,
            depth = 6.dp,
            cavityColor = palette.surfaceRecessed
          )
          .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp)
      ) {
        // Extruded Circular "30 STAGES" Medallion on the left
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.Center,
          modifier = Modifier
            .size(64.dp)
            .neuRaised(
              cornerRadius = 32.dp,
              elevation = 6.dp,
              surfaceColor = palette.surfaceRaised
            )
        ) {
          Text(
            text = "30",
            style = MaterialTheme.typography.titleLarge,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary
          )
          Text(
            text = "STAGES",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 7.5.sp,
            letterSpacing = 0.7.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          Text(
            text = if (formState.title.isBlank()) {
              "Paper Review Workbench"
            } else {
              DossierFormattingEngine.normalizeTitle(formState.title)
            },
            style = MaterialTheme.typography.titleMedium,
            fontFamily = PlayfairDisplayFamily,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.2).sp,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
          Text(
            text = "${DossierFormattingEngine.formatCleanCitation(formState.authors, formState.year, "", fallback = resolvedPreFlight.detectedDiscipline)} • ${resolvedPreFlight.studyDesign.displayName}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            EditorialMetricPill(
              label = "DOMAIN",
              value = resolvedPreFlight.detectedDiscipline.substringBefore(" /").take(14),
              accentColor = CupertinoIndigo
            )
            EditorialMetricPill(
              label = "CLAIMS",
              value = "${resolvedPreFlight.statisticalClaims.size + resolvedPreFlight.extractedSampleSizes.size}",
              accentColor = CupertinoBlue
            )
          }
        }
      }

      // 2. Side-by-Side Sculpted Bento Row (Telemetry Capsule + Run Audit Tactile Capsule)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        // Left Raised Telemetry Capsule
        Row(
          modifier = Modifier
            .weight(1.32f)
            .neuRaised(
              cornerRadius = 18.dp,
              elevation = 6.dp,
              surfaceColor = palette.surfaceRaised
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          HeroTelemetryMetric("WORDS", "${resolvedPreFlight.wordCount}", MaterialTheme.colorScheme.onSurface)
          HeroTelemetryMetric("EQS", "${resolvedPreFlight.extractedEquations.size}", CupertinoBlue)
          HeroTelemetryMetric("QUANT", "${resolvedPreFlight.quantForensics.diagnosticTable.size}", CupertinoIndigo)
          HeroTelemetryMetric(
            label = "SCAN",
            value = if (forensicAlertCount == 0) "CLEAN" else "${forensicAlertCount}F",
            tint = if (forensicAlertCount == 0) CupertinoGreen else CupertinoAmber
          )
        }

        // Right Raised Tactile "Run Audit" Bento Capsule (depresses into carved inset when running)
        val runPillRadius = 18.dp
        val runPillShape = SquircleShape(cornerRadius = runPillRadius, smoothing = 0.86f)
        Box(
          contentAlignment = Alignment.Center,
          modifier = Modifier
            .weight(0.68f)
            .then(
              if (isRunningNow) {
                Modifier.neuRecessed(
                  cornerRadius = runPillRadius,
                  depth = 4.5.dp,
                  cavityColor = palette.surfaceRecessed
                )
              } else {
                Modifier.neuRaised(
                  cornerRadius = runPillRadius,
                  elevation = 6.dp,
                  surfaceColor = palette.surfaceRaised,
                  accentGlowColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                )
              }
            )
            .clip(runPillShape)
            .clickable(enabled = !isRunningNow) { triggerRunPipeline() }
            .padding(horizontal = 10.dp, vertical = 14.dp)
            .testTag("hero_quick_run_audit_button")
        ) {
          Text(
            text = if (isRunningNow) "RUNNING…" else "▶ RUN AUDIT",
            style = MaterialTheme.typography.labelMedium,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1
          )
        }
      }
    }

    // Pure ui-neumorphism Tactile Sub-Tab Bar (Raised Inactive Pills / Carved Inset Active Pill)
    IosSubTabBar(
      tabs = subTabs,
      selectedIndex = activeWorkbenchSubTab,
      onSelect = { activeWorkbenchSubTab = it },
      tagPrefix = "workbench_sub_tab"
    )

    // Sub-Tab Content (eliminates long single-page scrolling)
    when (activeWorkbenchSubTab) {
      0 -> {
        IosGroupedCard(
          header = "Paper Input Source"
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            IosSegmentedControl(
              items = listOf("Upload", "Paste", "Samples", "DOI / arXiv"),
              selectedIndex = formState.inputModeIndex.coerceIn(0, 3),
              onSelect = { modeIdx ->
                onInputModeChange(modeIdx)
                if (modeIdx == 1) {
                  activeWorkbenchSubTab = 1
                }
              },
              modifier = Modifier.testTag("input_source_segmented_control")
            )

            when (formState.inputModeIndex) {
              0 -> {
                Text(
                  text = "Choose your manuscript file format to parse and inspect:",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                ) {
                  FormatUploadSquircleTile(
                    title = "PDF Paper",
                    subtitle = ".pdf + Vision",
                    icon = Icons.Default.PictureAsPdf,
                    accentColor = CupertinoRed,
                    onClick = {
                      pdfPickerLauncher.launch(arrayOf("application/pdf"))
                    },
                    modifier = Modifier
                      .weight(1f)
                      .testTag("import_pdf_squircle_button")
                  )
                  FormatUploadSquircleTile(
                    title = "Word Doc",
                    subtitle = ".docx / .doc",
                    icon = Icons.Default.Description,
                    accentColor = CupertinoBlue,
                    onClick = {
                      wordPickerLauncher.launch(
                        arrayOf(
                          "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                          "application/msword",
                          "application/rtf",
                          "*/*"
                        )
                      )
                    },
                    modifier = Modifier
                      .weight(1f)
                      .testTag("import_word_squircle_button")
                  )
                  FormatUploadSquircleTile(
                    title = "Plain Text",
                    subtitle = ".txt / .tex",
                    icon = Icons.AutoMirrored.Filled.Article,
                    accentColor = CupertinoIndigo,
                    onClick = {
                      textPickerLauncher.launch(
                        arrayOf("text/plain", "text/markdown", "application/x-tex", "*/*")
                      )
                    },
                    modifier = Modifier
                      .weight(1f)
                      .testTag("import_text_squircle_button")
                  )
                }

                Row(
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  modifier = Modifier.fillMaxWidth()
                ) {
                  IosSecondarySquircleButton(
                    text = "Browse All Files",
                    icon = Icons.Default.UploadFile,
                    onClick = {
                      universalPickerLauncher.launch(
                        arrayOf(
                          "application/pdf",
                          "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                          "application/msword",
                          "text/plain",
                          "text/markdown",
                          "*/*"
                        )
                      )
                    },
                    modifier = Modifier
                      .weight(1f)
                      .testTag("import_manuscript_button")
                  )
                  IosSecondarySquircleButton(
                    text = "Clear",
                    icon = Icons.Default.Clear,
                    tintColor = CupertinoRed,
                    onClick = onClearForm,
                    modifier = Modifier.testTag("clear_manuscript_button")
                  )
                }
              }

              1 -> {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                  modifier = Modifier.fillMaxWidth()
                ) {
                  Text(
                    text = "Switch to the '2. Paper Editor' sub-tab to paste or edit your manuscript text.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  IosSecondarySquircleButton(
                    text = "Open Editor",
                    icon = Icons.Default.EditNote,
                    tintColor = CupertinoBlue,
                    onClick = { activeWorkbenchSubTab = 1 }
                  )
                }
              }

              2 -> {
                Text(
                  text = "Tap any benchmark paper to load its full abstract, equations, and empirical setup:",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                  BenchmarkManuscriptCatalog.samples.forEachIndexed { index, sample ->
                    val isSelected = formState.title == sample.title
                    val cardRadius = 14.dp
                    val cardShape = SquircleShape(cornerRadius = cardRadius, smoothing = 0.86f)
                    Box(
                      modifier = Modifier
                        .fillMaxWidth()
                        .then(
                          if (isSelected) {
                            Modifier.neuRecessed(
                              cornerRadius = cardRadius,
                              depth = 3.5.dp,
                              cavityColor = palette.surfaceRecessed,
                              focusGlowColor = CupertinoBlue
                            )
                          } else {
                            Modifier.neuRaised(
                              cornerRadius = cardRadius,
                              elevation = 4.dp,
                              surfaceColor = palette.surfaceRaised
                            )
                          }
                        )
                        .clip(cardShape)
                        .clickable { onSelectBenchmark(sample) }
                        .padding(12.dp)
                        .testTag("benchmark_sample_card_$index")
                    ) {
                      Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                      ) {
                        Column(
                          modifier = Modifier.weight(1f),
                          verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                          Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                          ) {
                            Text(
                              text = sample.badge,
                              style = MaterialTheme.typography.labelSmall,
                              fontFamily = JetBrainsMonoFamily,
                              color = CupertinoBlue,
                              fontWeight = FontWeight.ExtraBold
                            )
                            if (isSelected) {
                              val activePill = SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f)
                              Box(
                                modifier = Modifier
                                  .clip(activePill)
                                  .background(CupertinoGreen)
                                  .padding(horizontal = 5.dp, vertical = 1.5.dp)
                              ) {
                                Text(
                                  text = "LOADED",
                                  style = MaterialTheme.typography.labelSmall,
                                  fontFamily = JetBrainsMonoFamily,
                                  fontSize = 8.sp,
                                  fontWeight = FontWeight.ExtraBold,
                                  color = Color.White
                                )
                              }
                            }
                          }
                          Text(
                            text = sample.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontFamily = PlayfairDisplayFamily,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                          )
                          Text(
                            text = "${sample.authors} (${sample.year}) • ${sample.venue}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                          )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        IosSquircleIconBadge(
                          icon = if (isSelected) Icons.Default.CheckCircle else Icons.Default.Description,
                          tint = if (isSelected) CupertinoGreen else CupertinoBlue,
                          size = 34.dp,
                          cornerRadius = 9.dp
                        )
                      }
                    }
                  }
                }
              }

              3 -> {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                  Text(
                    text = "Resolve open-access preprints or journal DOIs via SSRF-pinned Crossref & arXiv HTTPS APIs:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                  OutlinedTextField(
                    value = formState.doiOrArxivQuery,
                    onValueChange = onDoiOrArxivQueryChange,
                    label = { Text(stringResource(R.string.label_doi_or_arxiv_input)) },
                    singleLine = true,
                    shape = SquircleShape(cornerRadius = 10.dp, smoothing = 0.86f),
                    colors = OutlinedTextFieldDefaults.colors(
                      focusedBorderColor = CupertinoBlue,
                      focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                      unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
                    ),
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("doi_arxiv_input")
                  )
                  Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                      .fillMaxWidth()
                      .horizontalScroll(rememberScrollState())
                  ) {
                    listOf("arXiv:1706.03762", "10.1038/s41586-021-03819-2").forEach { presetId ->
                      val chipShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
                      Text(
                        text = presetId,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFamily,
                        color = CupertinoBlue,
                        modifier = Modifier
                          .clip(chipShape)
                          .background(CupertinoBlue.copy(alpha = 0.10f))
                          .clickable { onDoiOrArxivQueryChange(presetId) }
                          .padding(horizontal = 10.dp, vertical = 7.dp)
                      )
                    }
                  }
                  IosSquircleButton(
                    text = if (formState.isFetchingScholarly) "Resolving Paper…" else stringResource(R.string.btn_fetch_doi_arxiv),
                    icon = Icons.Default.Language,
                    enabled = !formState.isFetchingScholarly && formState.doiOrArxivQuery.isNotBlank(),
                    onClick = { onFetchScholarlyDocument(formState.doiOrArxivQuery) },
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("fetch_doi_arxiv_button")
                  )
                }
              }
            }

            // Loaded Document Status Banner + PDF Page Thumbnails (Carved Clay Basin)
            if (formState.importedFileBanner != null) {
              Column(
                modifier = Modifier
                  .fillMaxWidth()
                  .neuRecessed(
                    cornerRadius = 16.dp,
                    depth = 4.dp,
                    cavityColor = palette.surfaceRecessed
                  )
                  .padding(13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = CupertinoGreen,
                    modifier = Modifier.size(19.dp)
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = formState.importedFileBanner,
                      style = MaterialTheme.typography.labelMedium,
                      color = CupertinoGreen,
                      fontWeight = FontWeight.Bold
                    )
                    Text(
                      text = "${formState.importedFormat.displayBadge} • ${formState.importedWordCount}w • ~${formState.importedPageCount}p",
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = JetBrainsMonoFamily,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                  }
                  if (pdfSourceFile != null && pdfSourceFile.exists()) {
                    IosSecondarySquircleButton(
                      text = "Zoom",
                      icon = Icons.Default.ZoomIn,
                      onClick = { inspectPdfPageNumber = 1 },
                      tintColor = CupertinoIndigo,
                      modifier = Modifier.testTag("workbench_inspect_pdf_pages_button")
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                  }
                  IosSecondarySquircleButton(
                    text = "Edit",
                    onClick = { activeWorkbenchSubTab = 1 },
                    tintColor = MaterialTheme.colorScheme.primary
                  )
                }

                formState.coverageReport?.let { cov ->
                  val covAccent = if (cov.isHighCoverage) CupertinoGreen else CupertinoAmber
                  val covShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
                  Column(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clip(covShape)
                      .background(covAccent.copy(alpha = 0.09f))
                      .border(0.6.dp, covAccent.copy(alpha = 0.30f), covShape)
                      .padding(horizontal = 9.dp, vertical = 6.dp)
                      .testTag("document_coverage_banner"),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                  ) {
                    Text(
                      text = "DOCUMENT COVERAGE • EXTRACTION CONFIDENCE ${cov.extractionConfidence}/5",
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = JetBrainsMonoFamily,
                      fontSize = 9.5.sp,
                      fontWeight = FontWeight.Bold,
                      color = covAccent
                    )
                    Text(
                      text = cov.toDisclosureLine(),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                  }
                }

                  if (formState.pdfPageBitmaps.isNotEmpty()) {
                    Text(
                      text = "Rendered PDF Pages Attached for Gemini Vision:",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                      modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                    ) {
                      formState.pdfPageBitmaps.forEachIndexed { pageIndex, bmp ->
                        val targetPageNum = (formState.coverageReport?.visionPageNumbers?.getOrNull(pageIndex)) ?: (pageIndex + 1)
                        val canInspectPdf = pdfSourceFile != null && pdfSourceFile.exists()
                        val pageShape = SquircleShape(cornerRadius = 7.dp, smoothing = 0.88f)
                        Surface(
                          shape = pageShape,
                          shadowElevation = 2.dp,
                          modifier = Modifier
                            .size(width = 72.dp, height = 98.dp)
                            .clip(pageShape)
                            .clickable(enabled = canInspectPdf) { inspectPdfPageNumber = targetPageNum }
                            .testTag("pdf_preview_thumbnail_$pageIndex")
                        ) {
                          Box {
                            Image(
                              bitmap = bmp.asImageBitmap(),
                              contentDescription = "PDF Page $targetPageNum",
                              contentScale = ContentScale.Crop,
                              modifier = Modifier.fillMaxSize()
                            )
                            Surface(
                              color = SlateNavy900.copy(alpha = 0.82f),
                              shape = SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f),
                              modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                            ) {
                              Text(
                                text = "P$targetPageNum",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFamily,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                              )
                            }
                          }
                        }
                      }
                  }
                }
              }
            }

            IosInsetDivider()

            // Stage 00_prep_code / --code-dir Replication Code Attachment
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
              ) {
                IosSquircleIconBadge(
                  icon = Icons.Default.Code,
                  tint = CupertinoGreen,
                  size = 32.dp,
                  cornerRadius = 7.dp
                )
                Column {
                  Text(
                    text = "Replication Code (--code-dir)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                  )
                  Text(
                    text = formState.replicationCodeFileName
                      ?: "Attach .py, .R, .do, .ipynb, or .zip scripts for Stage 01i",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    color = if (formState.replicationCodeFileName != null) CupertinoGreen else MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
              Spacer(modifier = Modifier.width(8.dp))
              IosSecondarySquircleButton(
                text = if (formState.replicationCodeText.isNotBlank()) "Replace" else "Attach Code",
                icon = Icons.Default.Code,
                tintColor = CupertinoGreen,
                onClick = {
                  codePackagePickerLauncher.launch(arrayOf("*/*"))
                },
                modifier = Modifier.testTag("attach_replication_code_button")
              )
            }

            IosInsetDivider()

            // Dedicated Supplement Attachment (Slot 2 of Multi-File Input Dock)
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
              ) {
                IosSquircleIconBadge(
                  icon = Icons.Default.Attachment,
                  tint = CupertinoAmber,
                  size = 32.dp,
                  cornerRadius = 7.dp
                )
                Column {
                  Text(
                    text = stringResource(R.string.label_supplement_dock),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                  )
                  Text(
                    text = if (formState.supplementFileName != null && formState.supplementBoundDraftId == formState.draftId) {
                      "${formState.supplementFileName} • ${formState.supplementWordCount}w • ${formState.supplementSha256.take(8)}"
                    } else {
                      "Attach separate Appendix, PRISMA/CONSORT checklist, or eTables (.pdf, .docx, .csv, .txt)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    color = if (formState.supplementFileName != null) CupertinoAmber else MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
              Spacer(modifier = Modifier.width(6.dp))
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                if (formState.supplementFileName != null && formState.supplementBoundDraftId == formState.draftId) {
                  IosSecondarySquircleButton(
                    text = "Clear",
                    icon = Icons.Default.Clear,
                    tintColor = CupertinoRed,
                    onClick = onClearSupplement,
                    modifier = Modifier.testTag("clear_supplement_button")
                  )
                }
                IosSecondarySquircleButton(
                  text = if (formState.supplementText.isNotBlank()) "Replace" else "Attach Supp",
                  icon = Icons.Default.Attachment,
                  tintColor = CupertinoAmber,
                  onClick = {
                    supplementPickerLauncher.launch(
                      arrayOf(
                        "application/pdf",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "text/plain",
                        "text/csv",
                        "text/markdown",
                        "*/*"
                      )
                    )
                  },
                  modifier = Modifier.testTag("attach_supplement_button")
                )
              }
            }

            if (priorReviews.isNotEmpty()) {
              IosInsetDivider()
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Icon(
                    imageVector = Icons.Default.CompareArrows,
                    contentDescription = null,
                    tint = CupertinoIndigo,
                    modifier = Modifier.size(16.dp)
                  )
                  Text(
                    text = stringResource(R.string.label_prior_revision_link),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                }
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  val noneSelected = formState.linkedPriorReviewId == null
                  val chipShape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.88f)
                  Box(
                    modifier = Modifier
                      .then(
                        if (noneSelected) {
                          Modifier.neuRecessed(cornerRadius = 9.dp, depth = 3.dp, cavityColor = palette.surfaceRecessed, focusGlowColor = CupertinoIndigo)
                        } else {
                          Modifier.neuRaised(cornerRadius = 9.dp, elevation = 3.dp, surfaceColor = palette.surfaceRaised)
                        }
                      )
                      .clip(chipShape)
                      .clickable { onLinkPriorReview(null) }
                      .padding(horizontal = 12.dp, vertical = 10.dp)
                      .testTag("prior_revision_chip_none")
                  ) {
                    Text(
                      text = "New Paper (v1)",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = if (noneSelected) CupertinoIndigo else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                  }
                  priorReviews.take(6).forEach { prior ->
                    val isLinked = formState.linkedPriorReviewId == prior.id
                    Box(
                      modifier = Modifier
                        .then(
                          if (isLinked) {
                            Modifier.neuRecessed(cornerRadius = 9.dp, depth = 3.dp, cavityColor = palette.surfaceRecessed, focusGlowColor = CupertinoIndigo)
                          } else {
                            Modifier.neuRaised(cornerRadius = 9.dp, elevation = 3.dp, surfaceColor = palette.surfaceRaised)
                          }
                        )
                        .clip(chipShape)
                        .clickable { onLinkPriorReview(prior.id) }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("prior_revision_chip_${prior.id}")
                    ) {
                      Text(
                        text = "v${prior.revisionNumber} • ${prior.title.take(24)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isLinked) CupertinoIndigo else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }

      1 -> {
        IosGroupedCard(
          header = "2. Manuscript Metadata & Text Stream",
          footer = "Edit extracted paper metadata, equations, or replication code before running the 30-stage review."
        ) {
          val fieldShape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f)
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
              value = formState.title,
              onValueChange = onTitleChange,
              label = { Text(stringResource(R.string.label_manuscript_title)) },
              shape = fieldShape,
              singleLine = true,
              colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CupertinoBlue,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("manuscript_title_input")
            )

            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              OutlinedTextField(
                value = formState.authors,
                onValueChange = onAuthorsChange,
                label = { Text(stringResource(R.string.label_manuscript_authors)) },
                shape = fieldShape,
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = CupertinoBlue,
                  focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                  unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
                ),
                modifier = Modifier
                  .weight(1f)
                  .testTag("manuscript_authors_input")
              )
              OutlinedTextField(
                value = formState.year,
                onValueChange = onYearChange,
                label = { Text(stringResource(R.string.label_manuscript_year)) },
                shape = fieldShape,
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = CupertinoBlue,
                  focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                  unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
                ),
                modifier = Modifier
                  .width(98.dp)
                  .testTag("manuscript_year_input")
              )
            }

            OutlinedTextField(
              value = formState.venueOrCitation,
              onValueChange = onVenueChange,
              label = { Text(stringResource(R.string.label_manuscript_venue)) },
              shape = fieldShape,
              singleLine = true,
              colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CupertinoBlue,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("manuscript_venue_input")
            )

            OutlinedTextField(
              value = formState.manuscriptText,
              onValueChange = onManuscriptTextChange,
              label = { Text(stringResource(R.string.label_manuscript_body)) },
              shape = fieldShape,
              minLines = 8,
              maxLines = 16,
              colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CupertinoBlue,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("manuscript_body_input")
            )

            if (formState.replicationCodeText.isNotBlank()) {
              OutlinedTextField(
                value = formState.replicationCodeText,
                onValueChange = onReplicationCodeChange,
                label = { Text("Replication Scripts (Stage 00_prep_code -> 01i–01n Code Gonzo)") },
                shape = fieldShape,
                minLines = 4,
                maxLines = 9,
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = CupertinoGreen
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("replication_code_input")
              )
            }

            if (formState.supplementText.isNotBlank() && formState.supplementBoundDraftId == formState.draftId) {
              OutlinedTextField(
                value = formState.supplementText.take(6000),
                onValueChange = {},
                readOnly = true,
                label = {
                  Text(
                    "Supplementary Material Preview (${formState.supplementFileName ?: "Attachment"} • ${formState.supplementWordCount}w)"
                  )
                },
                shape = fieldShape,
                minLines = 3,
                maxLines = 7,
                colors = OutlinedTextFieldDefaults.colors(
                  focusedBorderColor = CupertinoAmber
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("supplement_text_preview")
              )
            }
          }
        }
      }

      2 -> {
        val quantDiag = resolvedPreFlight.quantForensics
        IosGroupedCard(
          header = "3. Deterministic Pre-Flight Forensic & Quantitative Scan (00a / 01e / 02a)",
          footer = "Computed off-main-thread. Exact statcheck, CI geometry, IQR skew & leakage findings are automatically injected into Pass 1 & Pass 2A."
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = "Domain: ${resolvedPreFlight.detectedDiscipline}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = CupertinoBlue,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Text(
                text = "${resolvedPreFlight.wordCount} words",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }

            // Detected Study Design Archetype pill
            val archetypeShape = SquircleShape(cornerRadius = 7.dp, smoothing = 0.88f)
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(archetypeShape)
                .background(CupertinoIndigo.copy(alpha = 0.10f))
                .border(0.6.dp, CupertinoIndigo.copy(alpha = 0.30f), archetypeShape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(
                text = "STUDY DESIGN",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoIndigo
              )
              Text(
                text = resolvedPreFlight.studyDesign.displayName,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
              )
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              ForensicStatTile(
                value = "${quantDiag.diagnosticTable.size}",
                label = "Quant Checks",
                tint = CupertinoIndigo,
                modifier = Modifier.weight(1f)
              )
              ForensicStatTile(
                value = "${resolvedPreFlight.extractedSampleSizes.size + resolvedPreFlight.statisticalClaims.size}",
                label = "Stats & N (02a)",
                tint = CupertinoBlue,
                modifier = Modifier.weight(1f)
              )
              ForensicStatTile(
                value = "$forensicAlertCount",
                label = "Forensic Flags",
                tint = if (forensicAlertCount > 0) CupertinoRed else CupertinoGreen,
                modifier = Modifier.weight(1f)
              )
            }

            IosSegmentedControl(
              items = listOf(
                "Quant (${quantDiag.diagnosticTable.size})",
                "Flags ($forensicAlertCount)",
                "Math (${resolvedPreFlight.extractedEquations.size})",
                "Refs"
              ),
              selectedIndex = activeForensicSubSegment.coerceIn(0, 3),
              onSelect = { activeForensicSubSegment = it }
            )

            when (activeForensicSubSegment.coerceIn(0, 3)) {
              0 -> {
                if (quantDiag.diagnosticTable.isEmpty()) {
                  Text(
                    text = "No inline test statistics, 95% CIs, or Median/IQR pairs matched yet. Full 8-pillar statistical audit will still execute during analysis.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                } else {
                  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    quantDiag.diagnosticTable.take(12).forEach { finding ->
                      val accent = when (finding.status) {
                        QuantFindingStatus.PASS -> CupertinoGreen
                        QuantFindingStatus.WARN -> CupertinoAmber
                        QuantFindingStatus.FAIL -> CupertinoRed
                        QuantFindingStatus.INFO -> CupertinoBlue
                      }
                      val cardShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
                      Column(
                        modifier = Modifier
                          .fillMaxWidth()
                          .clip(cardShape)
                          .background(accent.copy(alpha = 0.08f))
                          .border(0.6.dp, accent.copy(alpha = 0.30f), cardShape)
                          .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                      ) {
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                          modifier = Modifier.fillMaxWidth(),
                          horizontalArrangement = Arrangement.SpaceBetween,
                          verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                          Text(
                            text = "${finding.category} • ${finding.metricOrCheck}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                              .align(Alignment.CenterVertically)
                              .padding(end = 8.dp)
                          )
                          val pillShape = SquircleShape(cornerRadius = 4.dp, smoothing = 0.88f)
                          Box(
                            modifier = Modifier
                              .align(Alignment.CenterVertically)
                              .clip(pillShape)
                              .background(accent)
                              .padding(horizontal = 6.dp, vertical = 2.dp)
                          ) {
                            Text(
                              text = finding.status.name,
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
                        if (finding.reportedEvidence.isNotBlank()) {
                          Text(
                            text = finding.reportedEvidence,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFamily,
                            color = CupertinoBlue
                          )
                        }
                        Text(
                          text = finding.diagnosticDetail,
                          style = MaterialTheme.typography.bodySmall,
                          color = MaterialTheme.colorScheme.onSurface
                        )
                      }
                    }
                  }
                }
              }

              1 -> {
                val allFlags = resolvedPreFlight.proceduralLeakageAlerts +
                  resolvedPreFlight.grimAndNumericAlerts +
                  resolvedPreFlight.symbolAndNotationAlerts +
                  quantDiag.powerAndMultiplicityAlerts +
                  quantDiag.algebraicAndMetricAlerts
                if (allFlags.isEmpty()) {
                  Text(
                    text = "No deterministic pre-flight leakage or GRIM anomalies flagged.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CupertinoGreen
                  )
                } else {
                  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    allFlags.forEach { flag ->
                      Surface(
                        color = CupertinoRed.copy(alpha = 0.08f),
                        shape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.86f),
                        modifier = Modifier.fillMaxWidth()
                      ) {
                        Text(
                          text = "• $flag",
                          style = MaterialTheme.typography.bodySmall,
                          color = CupertinoRed,
                          fontWeight = FontWeight.Medium,
                          modifier = Modifier.padding(10.dp)
                        )
                      }
                    }
                  }
                }
              }

              2 -> {
                if (resolvedPreFlight.extractedEquations.isEmpty()) {
                  Text(
                    text = "No inline LaTeX or symbolic equations detected in current text.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                } else {
                  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    resolvedPreFlight.extractedEquations.forEachIndexed { idx, eq ->
                      Surface(
                        color = CupertinoIndigo.copy(alpha = 0.08f),
                        shape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.86f),
                        modifier = Modifier.fillMaxWidth()
                      ) {
                        Text(
                          text = "[EQ${idx + 1}] $eq",
                          style = MaterialTheme.typography.bodySmall,
                          fontFamily = JetBrainsMonoFamily,
                          color = MaterialTheme.colorScheme.onSurface,
                          modifier = Modifier.padding(10.dp)
                        )
                      }
                    }
                  }
                }
              }

              3 -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Text(
                    text = "Sample Sizes (N): ${resolvedPreFlight.extractedSampleSizes.joinToString(", ").ifBlank { "None explicitly declared" }}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = JetBrainsMonoFamily
                  )
                  Text(
                    text = "Statistical Claims: ${resolvedPreFlight.statisticalClaims.joinToString(" | ").ifBlank { "None extracted" }}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = JetBrainsMonoFamily
                  )
                  Text(
                    text = "Citations Detected: ~${resolvedPreFlight.citationCountEstimate} (${resolvedPreFlight.citationAlerts.joinToString("; ").ifBlank { "No citation anomalies" }})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
            }
          }
        }
      }

      3 -> {
        IosGroupedCard(
          header = "Appraisal Mode & Framing",
          footer = formState.options.reviewMode.description
        ) {
          val modes = com.example.data.model.ReviewMode.entries
          IosSegmentedControl(
            items = modes.map { it.shortLabel },
            selectedIndex = modes.indexOf(formState.options.reviewMode).coerceAtLeast(0),
            onSelect = { idx ->
              onOptionsChange { it.copy(reviewMode = modes[idx]) }
            },
            modifier = Modifier.testTag("review_mode_selector")
          )
        }

        IosGroupedCard(
          header = "4. Pipeline Stage Toggles (iOS Cupertino Switches)",
          footer = "Toggle individual Reviewer2 & PhD-Skills stages for this paper analysis."
        ) {
          Column {
            IosSettingToggleRow(
              icon = Icons.Default.Science,
              iconTint = CupertinoBlue,
              title = "Empirical Paper Track",
              subtitle = "Enable Breaker (01a), Butcher (01b) & Shredder (01c) empirical audits",
              checked = formState.options.isEmpirical,
              onCheckedChange = { checked -> onOptionsChange { it.copy(isEmpirical = checked) } },
              modifier = Modifier.testTag("chip_empirical_track")
            )
            IosInsetDivider()
            IosSettingToggleRow(
              icon = Icons.Default.Functions,
              iconTint = CupertinoIndigo,
              title = "Math & Equation Proofreader",
              subtitle = "Stage 01e–01fd Re-Deriver & Sober boundary condition check",
              checked = formState.options.enableMathAudit,
              onCheckedChange = { checked -> onOptionsChange { it.copy(enableMathAudit = checked) } },
              modifier = Modifier.testTag("chip_math_audit")
            )
            IosInsetDivider()
            IosSettingToggleRow(
              icon = Icons.Default.Code,
              iconTint = CupertinoGreen,
              title = "Code & Split Leakage X-Ray",
              subtitle = "Stage 01i–01n train/val/test leakage & replication audit",
              checked = formState.options.enableCodeAudit,
              onCheckedChange = { checked -> onOptionsChange { it.copy(enableCodeAudit = checked) } },
              modifier = Modifier.testTag("chip_code_audit")
            )
            IosInsetDivider()
            IosSettingToggleRow(
              icon = Icons.Default.Gavel,
              iconTint = CupertinoRed,
              title = "Senior Editor Decision Memo",
              subtitle = "Stage 08b 6-Axis Calibrated Scorecard & editorial verdict",
              checked = formState.options.enableEditorNote,
              onCheckedChange = { checked -> onOptionsChange { it.copy(enableEditorNote = checked) } },
              modifier = Modifier.testTag("chip_editor_note")
            )
            IosInsetDivider()
            IosSettingToggleRow(
              icon = Icons.Default.EditNote,
              iconTint = CupertinoAmber,
              title = "Academic Copyedit & De-Fluffer",
              subtitle = "Stage 09a–09c line-by-line academic prose tightening",
              checked = formState.options.enableCopyeditWriterMode,
              onCheckedChange = { checked ->
                onOptionsChange { it.copy(enableCopyeditWriterMode = checked) }
              },
              modifier = Modifier.testTag("chip_writer_mode")
            )
          }
        }
      }
    }

    // Persistent Docked Execution & Pipeline Status Card (Visible across all 4 Upload Sub-Tabs)
    IosGroupedCard(
      header = "Execute 30-Stage Adversarial Review"
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 4-Phase 30-Stage Pipeline Architecture Matrix Strip
        val runningStageCode = (pipelineState as? PipelineExecutionState.Running)?.stageCode.orEmpty()
        val activePhaseIdx = when {
          runningStageCode.startsWith("00") -> 0
          runningStageCode.startsWith("01") -> 1
          runningStageCode.startsWith("02") || runningStageCode.startsWith("03") -> 2
          runningStageCode.isNotBlank() -> 3
          else -> -1
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          listOf(
            Triple("I. PREP", "00a–00c", CupertinoBlue),
            Triple("II. RED", "01a–01n", CupertinoRed),
            Triple("III. BLUE", "02a–03c", CupertinoGreen),
            Triple("IV. EDIT", "04a–09c", CupertinoIndigo)
          ).forEachIndexed { idx, (phaseTitle, rangeTag, phaseColor) ->
            val isPhaseActive = activePhaseIdx == idx
            val phaseShape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.88f)
            Column(
              modifier = Modifier
                .weight(1f)
                .clip(phaseShape)
                .background(
                  if (isPhaseActive) phaseColor.copy(alpha = 0.18f)
                  else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                )
                .border(
                  width = if (isPhaseActive) 1.dp else 0.5.dp,
                  color = if (isPhaseActive) phaseColor else phaseColor.copy(alpha = 0.25f),
                  shape = phaseShape
                )
                .padding(vertical = 6.dp, horizontal = 4.dp),
              horizontalAlignment = Alignment.CenterHorizontally
            ) {
              Text(
                text = phaseTitle,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = phaseColor,
                maxLines = 1,
                softWrap = false
              )
              Text(
                text = rangeTag,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 7.8.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
              )
            }
          }
        }

        when (pipelineState) {
          is PipelineExecutionState.Running -> {
            var elapsedSeconds by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
              while (true) {
                kotlinx.coroutines.delay(1000L)
                elapsedSeconds++
              }
            }
            val cancelShape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f)
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .neuRecessed(
                  cornerRadius = 15.dp,
                  depth = 3.dp,
                  cavityColor = palette.surfaceRecessed,
                  focusGlowColor = CupertinoBlue
                )
                .padding(14.dp)
                .testTag("pipeline_progress_card"),
              verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
              ) {
                Text(
                  text = "STAGE [${pipelineState.stageCode}] • ${elapsedSeconds}s",
                  style = MaterialTheme.typography.labelMedium,
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoBlue
                )
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  Text(
                    text = "${(pipelineState.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                  Box(
                    modifier = Modifier
                      .neuRaised(
                        cornerRadius = 9.dp,
                        elevation = 2.5.dp,
                        surfaceColor = palette.surfaceElevated
                      )
                      .clip(cancelShape)
                      .clickable { onCancelPipeline() }
                      .padding(horizontal = 9.dp, vertical = 4.dp)
                      .testTag("cancel_pipeline_button")
                  ) {
                    Text(
                      text = "Cancel",
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = JetBrainsMonoFamily,
                      fontWeight = FontWeight.Bold,
                      color = CupertinoRed
                    )
                  }
                }
              }
              Text(
                text = pipelineState.stageLabel,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
              )
              com.example.ui.components.NeuProgressBar(
                progress = pipelineState.progress,
                height = 12.dp,
                fillColor = MaterialTheme.colorScheme.primary
              )
            }
          }

          is PipelineExecutionState.Error -> {
            Surface(
              color = CupertinoRed.copy(alpha = 0.12f),
              shape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("pipeline_error_banner")
            ) {
              Text(
                text = pipelineState.message,
                style = MaterialTheme.typography.bodySmall,
                color = CupertinoRed,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(12.dp)
              )
            }
          }

          is PipelineExecutionState.Completed -> {
            Surface(
              color = CupertinoGreen.copy(alpha = 0.12f),
              shape = SquircleShape(cornerRadius = 10.dp, smoothing = 0.86f),
              modifier = Modifier.fillMaxWidth()
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.padding(12.dp)
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  val completedScoreStatus = com.example.data.model.PaperReviewRubric.resolveScoreStatus(pipelineState.review)
                  val isCompletedUnassessed = pipelineState.review.isUnassessed()
                  Text(
                    text = when {
                      !isCompletedUnassessed && completedScoreStatus == com.example.data.model.ScoreStatus.CLIENT_DRAFT ->
                        "CLIENT DRAFT READY • PROVISIONAL ${pipelineState.review.credibilityScore}/100"
                      !isCompletedUnassessed && completedScoreStatus.isProvisionalOrDraft() ->
                        "OUTPUT READY • PROVISIONAL ${pipelineState.review.credibilityScore}/100"
                      !isCompletedUnassessed -> "OUTPUT READY • SCORE ${pipelineState.review.credibilityScore}/100"
                      completedScoreStatus == com.example.data.model.ScoreStatus.SCREENING_SIGNAL ->
                        "SCREENING COMPLETE • SCORE WITHHELD"
                      else -> "READINESS BLOCKED • NOT ASSESSED"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    color = if (isCompletedUnassessed) CupertinoAmber else CupertinoGreen,
                    fontWeight = FontWeight.Bold
                  )
                  Text(
                    text = pipelineState.review.title,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                }
                Spacer(modifier = Modifier.width(8.dp))
                IosSecondarySquircleButton(
                  text = "View Output",
                  onClick = { onOpenCompletedDossier(pipelineState.review) },
                  tintColor = CupertinoGreen,
                  modifier = Modifier.testTag("view_latest_dossier_button")
                )
              }
            }
          }

          PipelineExecutionState.Idle -> Unit
        }

        val engineModes = ExecutionEngineMode.entries
        IosSegmentedControl(
          items = engineModes.map { it.label },
          selectedIndex = engineModes.indexOf(executionEngineMode).coerceAtLeast(0),
          onSelect = { idx -> onExecutionEngineModeChange(engineModes[idx]) },
          modifier = Modifier.testTag("execution_engine_mode_selector")
        )
        Text(
          text = executionEngineMode.subtitle + if (!isSignedIn && executionEngineMode == ExecutionEngineMode.SERVER_VERIFIED) {
            " • Sign in with Google required"
          } else {
            ""
          },
          style = MaterialTheme.typography.labelSmall,
          color = if (!isSignedIn && executionEngineMode == ExecutionEngineMode.SERVER_VERIFIED) {
            CupertinoAmber
          } else {
            MaterialTheme.colorScheme.onSurfaceVariant
          }
        )

        when (val srv = serverVerificationState) {
          is ServerVerificationJobState.UploadingArtifacts,
          is ServerVerificationJobState.Queued,
          is ServerVerificationJobState.Running -> {
            val srvProgress = when (srv) {
              is ServerVerificationJobState.UploadingArtifacts -> srv.progress
              is ServerVerificationJobState.Queued -> 0.84f
              is ServerVerificationJobState.Running -> 0.92f
              else -> 0.5f
            }
            val srvLabel = when (srv) {
              is ServerVerificationJobState.UploadingArtifacts -> srv.detail
              is ServerVerificationJobState.Queued -> srv.detail
              is ServerVerificationJobState.Running -> srv.detail
              else -> ""
            }
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .neuRecessed(
                  cornerRadius = 15.dp,
                  depth = 3.dp,
                  cavityColor = palette.surfaceRecessed,
                  focusGlowColor = CupertinoGreen
                )
                .padding(14.dp)
                .testTag("server_verification_progress_card"),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Text(
                  text = "TRUSTED SERVER ATTESTATION",
                  style = MaterialTheme.typography.labelMedium,
                  fontFamily = JetBrainsMonoFamily,
                  fontWeight = FontWeight.Bold,
                  color = CupertinoGreen
                )
                TextButton(
                  onClick = onCancelServerVerification,
                  modifier = Modifier.testTag("cancel_server_verification_button")
                ) {
                  Text("Cancel", color = CupertinoRed, fontWeight = FontWeight.Bold)
                }
              }
              Text(
                text = srvLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
              )
              com.example.ui.components.NeuProgressBar(
                progress = srvProgress,
                height = 10.dp,
                fillColor = CupertinoGreen
              )
            }
          }

          is ServerVerificationJobState.Error -> {
            Surface(
              color = CupertinoRed.copy(alpha = 0.12f),
              shape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("server_verification_error_banner")
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Text(
                  text = srv.message,
                  style = MaterialTheme.typography.bodySmall,
                  color = CupertinoRed,
                  modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismissServerPrompt) {
                  Text("Dismiss", color = CupertinoRed)
                }
              }
            }
          }

          is ServerVerificationJobState.Completed -> {
            Surface(
              color = CupertinoGreen.copy(alpha = 0.12f),
              shape = SquircleShape(cornerRadius = 10.dp, smoothing = 0.86f),
              modifier = Modifier.fillMaxWidth()
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.padding(12.dp)
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = "SERVER ATTESTED DOSSIER READY",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFamily,
                    color = CupertinoGreen,
                    fontWeight = FontWeight.Bold
                  )
                  Text(
                    text = srv.review.title,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                }
                Spacer(modifier = Modifier.width(8.dp))
                IosSecondarySquircleButton(
                  text = "View Attested",
                  onClick = { onOpenCompletedDossier(srv.review) },
                  tintColor = CupertinoGreen,
                  modifier = Modifier.testTag("view_server_attested_dossier_button")
                )
              }
            }
          }

          ServerVerificationJobState.Idle,
          is ServerVerificationJobState.AwaitingConsentConfirmation -> Unit
        }

        if (confidentialLocalOnly) {
          Surface(
            color = CupertinoAmber.copy(alpha = 0.12f),
            shape = SquircleShape(10.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("confidential_local_only_inference_disclosure")
          ) {
            Text(
              text = "Local-Only Storage active (reports stay on-device; zero Firestore upload). " +
                "AI analysis still transmits manuscript text to: $activeAiProviderSummary.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
            )
          }
        }

        val isAnyPipelineRunning = pipelineState is PipelineExecutionState.Running ||
          serverVerificationState is ServerVerificationJobState.UploadingArtifacts ||
          serverVerificationState is ServerVerificationJobState.Queued ||
          serverVerificationState is ServerVerificationJobState.Running

        IosSquircleButton(
          text = if (executionEngineMode == ExecutionEngineMode.SERVER_VERIFIED) {
            stringResource(R.string.btn_trusted_server_verify)
          } else {
            stringResource(R.string.btn_quick_client_preview)
          },
          icon = if (executionEngineMode == ExecutionEngineMode.SERVER_VERIFIED) {
            Icons.Default.Verified
          } else {
            Icons.Default.Gavel
          },
          containerColor = if (executionEngineMode == ExecutionEngineMode.SERVER_VERIFIED) {
            CupertinoGreen
          } else {
            MaterialTheme.colorScheme.primary
          },
          enabled = !isAnyPipelineRunning,
          onClick = {
            if (executionEngineMode == ExecutionEngineMode.SERVER_VERIFIED) {
              onRunServerVerification(false)
            } else {
              triggerRunPipeline()
            }
          },
          cornerRadius = 10.dp,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("run_reviewer2_pipeline_button")
        )
      }
    }
  }
}

@Composable
private fun ForensicStatTile(
  value: String,
  label: String,
  tint: Color,
  modifier: Modifier = Modifier
) {
  val palette = LocalNeumorphicPalette.current
  Column(
    modifier = modifier
      .neuRecessed(
        cornerRadius = 13.dp,
        depth = 2.6.dp,
        cavityColor = palette.surfaceRecessed
      )
      .padding(vertical = 10.dp, horizontal = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Text(
      text = value,
      style = MaterialTheme.typography.titleMedium,
      fontFamily = JetBrainsMonoFamily,
      fontWeight = FontWeight.ExtraBold,
      color = tint
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontSize = 9.5.sp,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
  }
}

@Composable
private fun FormatUploadSquircleTile(
  title: String,
  subtitle: String,
  icon: ImageVector,
  accentColor: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val palette = LocalNeumorphicPalette.current
  val tileRadius = 18.dp
  val tileShape = SquircleShape(cornerRadius = tileRadius, smoothing = 0.86f)
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(7.dp),
    modifier = modifier
      .padding(vertical = 3.dp)
      .neuRaised(
        cornerRadius = tileRadius,
        elevation = 6.dp,
        surfaceColor = palette.surfaceRaised
      )
      .clip(tileShape)
      .clickable(onClick = onClick)
      .padding(vertical = 15.dp, horizontal = 6.dp)
  ) {
    IosSquircleIconBadge(
      icon = icon,
      tint = accentColor,
      size = 44.dp,
      cornerRadius = 22.dp
    )
    Text(
      text = title,
      style = MaterialTheme.typography.labelLarge,
      fontWeight = FontWeight.Bold,
      letterSpacing = (-0.15).sp,
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
    Text(
      text = subtitle,
      style = MaterialTheme.typography.labelSmall,
      fontSize = 10.sp,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 1
    )
  }
}

@Composable
private fun HeroTelemetryMetric(
  label: String,
  value: String,
  tint: Color
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(1.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontFamily = JetBrainsMonoFamily,
      fontSize = 8.5.sp,
      letterSpacing = 0.6.sp,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
      text = value,
      style = MaterialTheme.typography.labelSmall,
      fontFamily = JetBrainsMonoFamily,
      fontSize = 10.5.sp,
      fontWeight = FontWeight.ExtraBold,
      color = tint
    )
  }
}

