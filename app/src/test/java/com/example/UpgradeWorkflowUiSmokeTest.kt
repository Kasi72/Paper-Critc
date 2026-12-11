package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.data.model.EvidenceAnchor
import com.example.data.model.FindingRebuttalItem
import com.example.data.model.FindingResolutionStatus
import com.example.data.model.FindingStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import com.example.data.model.ReviewFindingCodec
import com.example.data.model.ReviewMode
import com.example.data.model.RevisionDiffItem
import com.example.data.model.RevisionDiffReport
import com.example.data.model.RevisionMatchStatus
import com.example.data.model.ScoreStatus
import com.example.ui.screens.DossierDetailView
import com.example.ui.screens.StructuredReportBlocksColumn
import com.example.ui.screens.WorkbenchScreen
import com.example.ui.screens.resolveAuditTableRow
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.AttestationKeyringUiState
import com.example.ui.viewmodel.ExecutionEngineMode
import com.example.ui.viewmodel.FollowUpQaState
import com.example.ui.viewmodel.PipelineExecutionState
import com.example.ui.viewmodel.ServerVerificationJobState
import com.example.ui.viewmodel.WorkbenchFormState
import com.example.util.ReportBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UpgradeWorkflowUiSmokeTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun workbenchScreen_rendersEngineToggleServerConsentDialogSupplementDockAndDoiInput() {
    var selectedEngineMode = ExecutionEngineMode.CLIENT_PREVIEW
    var serverVerifyConfirmed: Boolean? = null
    var linkedPriorId: String? = null
    val priorSample = PaperReview(
      id = "prior-v1",
      title = "Baseline Trial Draft",
      revisionNumber = 1
    )

    var serverState by mutableStateOf<ServerVerificationJobState>(
      ServerVerificationJobState.AwaitingConsentConfirmation(
        title = "Baseline Trial Draft",
        manuscriptSha256 = "a".repeat(64),
        codeSha256 = "",
        supplementSha256 = "b".repeat(64),
        visionDigestSha256 = "",
        reviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
        providerSummary = "Trusted Cloud Functions"
      )
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        WorkbenchScreen(
          formState = WorkbenchFormState(
            inputModeIndex = 3,
            doiOrArxivQuery = "arXiv:1706.03762",
            supplementFileName = "prisma_supplement.pdf",
            supplementWordCount = 620,
            supplementSha256 = "f".repeat(64)
          ),
          pipelineState = PipelineExecutionState.Idle,
          priorReviews = listOf(priorSample),
          onInputModeChange = {},
          onTitleChange = {},
          onAuthorsChange = {},
          onYearChange = {},
          onVenueChange = {},
          onManuscriptTextChange = {},
          onOptionsChange = {},
          onSelectBenchmark = {},
          onClearForm = {},
          onImportDocumentUri = {},
          onLinkPriorReview = { linkedPriorId = it },
          onRunPipeline = {},
          onOpenCompletedDossier = {},
          executionEngineMode = ExecutionEngineMode.CLIENT_PREVIEW,
          serverVerificationState = serverState,
          isSignedIn = true,
          onExecutionEngineModeChange = { selectedEngineMode = it },
          onRunServerVerification = { confirmed ->
            serverVerifyConfirmed = confirmed
            serverState = ServerVerificationJobState.Idle
          }
        )
      }
    }
    composeTestRule.waitForIdle()

    // Server verification consent dialog renders and triggers confirmation
    composeTestRule.onNodeWithTag("server_verification_consent_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_server_verification_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals(true, serverVerifyConfirmed)

    // DOI/arXiv input dock is visible on inputModeIndex = 3
    composeTestRule.onNodeWithTag("doi_arxiv_input").assertExists()
    composeTestRule.onNodeWithTag("fetch_doi_arxiv_button").assertExists()

    // Supplement dock & prior revision linker chip
    composeTestRule.onNodeWithTag("attach_supplement_button").assertExists()
    composeTestRule.onNodeWithText("Execute 30-Stage Adversarial Review", ignoreCase = true).performScrollTo()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("prior_revision_chip_prior-v1")
      .performScrollTo()
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals("prior-v1", linkedPriorId)

    // Scroll back up to Sub-Tab bar, switch to Stages sub-tab (index 3), and toggle Trusted Server engine mode
    composeTestRule.onNodeWithText("STAGES", ignoreCase = false).performScrollTo()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("workbench_sub_tab_3")
      .performScrollTo()
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("execution_engine_mode_selector").performScrollTo().assertExists()
    composeTestRule.onNodeWithText("Trusted Server (Attested)")
      .performScrollTo()
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals(ExecutionEngineMode.SERVER_VERIFIED, selectedEngineMode)
  }

  @Test
  fun dossierDetailView_rendersRebuttalChecklistKeyringRefreshAndRevisionDiffModal() {
    val finding = ReviewFinding(
      id = "F-1",
      title = "Confidence Interval Bound Mismatch",
      allegation = "Narrative reports HR 0.72 outside interval bounds.",
      severity = "CRITICAL",
      status = FindingStatus.VERIFIED,
      supportingEvidence = listOf(
        EvidenceAnchor(
          pageNumber = 2,
          section = "Results",
          exactQuote = "HR 0.72 (95% CI 0.80 to 1.15)"
        )
      )
    )
    val review = PaperReview(
      id = "rev-v2-ui",
      title = "Revised Clinical Trial Dossier",
      supersedesReviewId = "rev-v1-ui",
      revisionNumber = 2,
      supplementFileName = "eTables_v2.pdf",
      supplementSha256 = "e".repeat(64),
      structuredFindingsJson = ReviewFindingCodec.encode(listOf(finding))
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        DossierDetailView(
          review = review,
          followUpState = FollowUpQaState.Idle,
          onBackToAnalyze = {},
          onToggleBookmark = {},
          onSavePersonalNotes = {},
          onDelete = {},
          onAskFollowUp = {},
          rebuttals = listOf(
            FindingRebuttalItem(
              findingId = "F-1",
              resolutionStatus = FindingResolutionStatus.IN_PROGRESS,
              authorResponseText = "Verified against source regression output."
            )
          ),
          attestationKeyringState = AttestationKeyringUiState(
            manifestVersion = 3,
            activeKeyId = "pc-attest-2026-p256-v1"
          ),
          activeRevisionDiff = RevisionDiffReport(
            v1ReviewId = "rev-v1-ui",
            v2ReviewId = "rev-v2-ui",
            v1Title = "Baseline Draft",
            v2Title = "Revised Clinical Trial Dossier",
            credibilityDelta = 12L,
            axisDeltas = mapOf("Methodology" to 2),
            coverageUpgradeNote = "Supplement added in v2",
            resolvedItems = listOf(
              RevisionDiffItem(
                matchStatus = RevisionMatchStatus.RESOLVED,
                v1Finding = finding,
                v2Finding = null,
                matchConfidence = 1.0,
                matchBasis = "Not re-flagged in v2"
              )
            ),
            persistingItems = emptyList(),
            severityChangedItems = emptyList(),
            newlyFlaggedItems = emptyList()
          ),
          onRefreshAttestationKeyring = {},
          onUpdateFindingRebuttal = {},
          onOpenRevisionDiff = {},
          onDismissRevisionDiff = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Revision diff modal opens when activeRevisionDiff is non-null
    composeTestRule.onNodeWithTag("revision_diff_modal").assertIsDisplayed()
    composeTestRule.onNodeWithTag("close_revision_diff_button").assertIsDisplayed()
  }

  @Test
  fun dossierDetailView_rebuttalTabAndKeyringButtonsInvokeCallbacks() {
    val finding = ReviewFinding(
      id = "F-1",
      title = "Confidence Interval Bound Mismatch",
      allegation = "Narrative reports HR 0.72 outside interval bounds.",
      severity = "CRITICAL",
      status = FindingStatus.VERIFIED
    )
    val review = PaperReview(
      id = "rev-v2-cb",
      title = "Revised Clinical Trial Dossier",
      supersedesReviewId = "rev-v1-cb",
      revisionNumber = 2,
      structuredFindingsJson = ReviewFindingCodec.encode(listOf(finding))
    )
    var refreshed = false
    var openedDiffPrior: String? = null
    var savedItem: FindingRebuttalItem? = null

    composeTestRule.setContent {
      MyApplicationTheme {
        DossierDetailView(
          review = review,
          followUpState = FollowUpQaState.Idle,
          onBackToAnalyze = {},
          onToggleBookmark = {},
          onSavePersonalNotes = {},
          onDelete = {},
          onAskFollowUp = {},
          onRefreshAttestationKeyring = { refreshed = true },
          onOpenRevisionDiff = { openedDiffPrior = it },
          onUpdateFindingRebuttal = { savedItem = it }
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(hasTestTag("refresh_attestation_keyring_button"))
    composeTestRule.onNodeWithTag("refresh_attestation_keyring_button").performClick()
    composeTestRule.onNodeWithTag("compare_revision_diff_button").performClick()
    composeTestRule.waitForIdle()
    assertTrue(refreshed)
    assertEquals("rev-v1-cb", openedDiffPrior)

    // Switch to Rebuttal sub-tab (index 4)
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(hasTestTag("dossier_tab_4"))
    composeTestRule.onNodeWithTag("dossier_tab_4")
      .performScrollTo()
      .performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(hasTestTag("rebuttal_checklist_section"))
    composeTestRule.onNodeWithTag("rebuttal_checklist_section").assertExists()

    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(hasTestTag("save_rebuttal_F-1"))
    composeTestRule.onNodeWithTag("save_rebuttal_F-1")
      .performScrollTo()
      .performClick()
    composeTestRule.waitForIdle()
    assertEquals("F-1", savedItem?.findingId)
  }

  @Test
  fun resolveAuditTableRow_correctlyMapsStudyIdentityAndSixColumnFragilityTables() {
    val identityResolved = resolveAuditTableRow(
      headers = listOf("Study Dimension", "Extracted Identity", "Reporting Status"),
      cells = listOf(
        "Unit of Analysis",
        "Published studies / trials (aggregate study-level; not independent patient-level rows)",
        "Reported and adequate"
      )
    )
    assertEquals("Unit of Analysis", identityResolved.primaryTitle)
    assertEquals("Reporting Status", identityResolved.statusHeader)
    assertEquals("Reported and adequate", identityResolved.statusText)
    assertEquals(1, identityResolved.detailCells.size)
    assertEquals("Extracted Identity", identityResolved.detailCells[0].headerLabel)
    assertTrue(identityResolved.detailCells[0].valueText.startsWith("Published studies / trials"))

    val fragilityResolved = resolveAuditTableRow(
      headers = listOf(
        "Major Finding",
        "Key Assumption",
        "Plausible Violation",
        "Likely Bias Direction",
        "Minimum Sensitivity Analysis",
        "Headline Survival"
      ),
      cells = listOf(
        "Primary headline estimate (pooled global prevalence 14.2%)",
        "Random-effects pooling holds across heterogeneous clinics",
        "Unmodeled heterogeneity, domain shift, or informative censoring",
        "May inflate or reverse pooled effect",
        "Leave-one-out sensitivity & prediction interval check",
        "FRAGILE"
      )
    )
    assertEquals("Primary headline estimate (pooled global prevalence 14.2%)", fragilityResolved.primaryTitle)
    assertEquals("Headline Survival", fragilityResolved.statusHeader)
    assertEquals("FRAGILE", fragilityResolved.statusText)
    assertEquals(4, fragilityResolved.detailCells.size)
    assertEquals("Key Assumption", fragilityResolved.detailCells[0].headerLabel)
    assertEquals("Plausible Violation", fragilityResolved.detailCells[1].headerLabel)
    assertEquals("Likely Bias Direction", fragilityResolved.detailCells[2].headerLabel)
    assertEquals("Minimum Sensitivity Analysis", fragilityResolved.detailCells[3].headerLabel)
  }

  @Test
  fun auditTables_renderAllColumnsCleanlyWithoutVerticalCrushingOnNarrowScaledScreen() {
    val tables = listOf(
      ReportBlock.AuditTable(
        headers = listOf("Study Dimension", "Extracted Identity", "Reporting Status"),
        rows = listOf(
          listOf(
            "Study Design",
            "Systematic Review & Quantitative Meta-Analysis",
            "Reported and adequate"
          )
        )
      ),
      ReportBlock.AuditTable(
        headers = listOf(
          "Major Finding",
          "Key Assumption",
          "Plausible Violation",
          "Likely Bias Direction",
          "Minimum Sensitivity Analysis",
          "Headline Survival"
        ),
        rows = listOf(
          listOf(
            "Primary headline estimate",
            "Between-study heterogeneity modeled accurately",
            "Unmodeled heterogeneity, domain shift, or informative bias",
            "Uncertain shift across subgroups",
            "Leave-one-study-out and prediction interval",
            "FRAGILE"
          )
        )
      )
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        val currentDensity = LocalDensity.current
        CompositionLocalProvider(
          LocalDensity provides Density(currentDensity.density, fontScale = 1.3f)
        ) {
          Box(
            modifier = Modifier
              .width(320.dp)
              .verticalScroll(rememberScrollState())
          ) {
            StructuredReportBlocksColumn(blocks = tables, textScale = 1.0f)
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    // Grammar check + both tables render all columns cleanly without vertical crushing
    composeTestRule.onNodeWithText("Systematic Review & Quantitative Meta-Analysis")
      .performScrollTo()
      .assertIsDisplayed()
    composeTestRule.onNodeWithText("REPORTED AND ADEQUATE")
      .performScrollTo()
      .assertIsDisplayed()
    val fragilityTitleNode = composeTestRule.onNodeWithText("Primary headline estimate")
    fragilityTitleNode.performScrollTo().assertIsDisplayed()
    val bounds = fragilityTitleNode.fetchSemanticsNode().boundsInRoot
    assertTrue(
      "Expected Primary headline estimate not to crush vertically across 25 lines; width=${bounds.width}, height=${bounds.height}",
      bounds.width > 0f && bounds.height < 60f
    )
    composeTestRule.onNodeWithText("Leave-one-study-out and prediction interval")
      .performScrollTo()
      .assertIsDisplayed()
    composeTestRule.onNodeWithText("FRAGILE")
      .performScrollTo()
      .assertIsDisplayed()
  }

  @Test
  fun dossierDetailView_readinessBlockedBadgesAndBlankOptionalTabsRenderCleanly() {
    val review = PaperReview(
      id = "rev-blocked-1",
      title = "Meta-Analysis of Global Biomarkers",
      verdict = "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT",
      scoreStatus = ScoreStatus.NOT_ASSESSED.name,
      credibilityScore = 0,
      abstractSummary = "",
      copyeditSuggestions = "",
      reviewerQuestions = "",
      structuredFindingsJson = ReviewFindingCodec.encode(
        listOf(
          ReviewFinding(
            id = "R-01",
            title = "Omitted Protocol Registration",
            allegation = "No PROSPERO registration number is stated.",
            severity = "MAJOR",
            status = FindingStatus.VERIFIED,
            recommendedCorrection = "Report PROSPERO ID or protocol deviation log."
          )
        )
      )
    )

    composeTestRule.setContent {
      MyApplicationTheme {
        val currentDensity = LocalDensity.current
        CompositionLocalProvider(
          LocalDensity provides Density(currentDensity.density, fontScale = 1.3f)
        ) {
          Box(modifier = Modifier.width(320.dp)) {
            DossierDetailView(
              review = review,
              followUpState = FollowUpQaState.Idle,
              onBackToAnalyze = {},
              onToggleBookmark = {},
              onSavePersonalNotes = {},
              onDelete = {},
              onAskFollowUp = {}
            )
          }
        }
      }
    }
    composeTestRule.waitForIdle()

    // Ensure SCI & EXT badges in Rubric card aren't crushed to vertical characters
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(hasTestTag("rubric_score_status_label"))
    // Check all EXT badges stay compact and never crush vertically
    val extNodes = composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("EXT ", substring = true))
      .fetchSemanticsNodes()
    assertTrue("Expected at least one EXT badge", extNodes.isNotEmpty())
    extNodes.forEach { node ->
      assertTrue(
        "EXT badge must stay single-line compact (height=${node.boundsInRoot.height})",
        node.boundsInRoot.height < 90f
      )
    }

    // Verify Summary & RQ inner segment and Editor sub-tabs have non-empty fallback text
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(androidx.compose.ui.test.hasText("Summary & RQ"))
    composeTestRule.onNodeWithText("Summary & RQ").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(androidx.compose.ui.test.hasText("Screening record for \"Meta-Analysis of Global Biomarkers\"", substring = true))
    composeTestRule.onNodeWithText("Screening record for \"Meta-Analysis of Global Biomarkers\"", substring = true).assertIsDisplayed()

    // Switch to Editor tab (index 3) where copyeditSuggestions and reviewerQuestions were blank
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(hasTestTag("dossier_tab_3"))
    composeTestRule.onNodeWithTag("dossier_tab_3").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(androidx.compose.ui.test.hasText("Manuscript & Reporting Hygiene Actions", substring = true))
    composeTestRule.onNodeWithText("Manuscript & Reporting Hygiene Actions", substring = true).assertIsDisplayed()

    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(androidx.compose.ui.test.hasText("Mandatory Author Questions"))
    composeTestRule.onNodeWithText("Mandatory Author Questions").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(androidx.compose.ui.test.hasText("R-01", substring = true))
    composeTestRule.onNodeWithText("R-01", substring = true).assertIsDisplayed()
  }
}
