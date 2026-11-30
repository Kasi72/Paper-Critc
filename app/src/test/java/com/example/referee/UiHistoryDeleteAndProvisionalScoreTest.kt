package com.example.referee

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.PaperReview
import com.example.data.model.ReviewMode
import com.example.data.model.ScoreStatus
import com.example.data.repository.ReviewRepository
import com.example.ui.screens.ArchiveScreen
import com.example.ui.screens.DossierDetailView
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.ArchiveUiState
import com.example.ui.viewmodel.FollowUpQaState
import com.example.util.PdfReportExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UiHistoryDeleteAndProvisionalScoreTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun archiveScreen_historyCardDisplaysVisibleDeleteButtonAndConfirmsDeletion() {
    val review = PaperReview(
      id = "sanacora-2025-test",
      userId = "user-1",
      title = "Real-World Safety of Esketamine Nasal Spray: A Comprehensive Analysis Almost 5 Years After First Approval",
      authors = "Gerard Sanacora, Muhammad Ahmed, Brianne Brown, et al.",
      publicationYear = "2025",
      venueOrCitation = "Top-Tier Peer-Reviewed Journal / Conference",
      reviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL.name,
      verdict = "PROVISIONAL_APPRAISAL_DESIGN_UNCERTAIN",
      refereeDecision = "PROVISIONAL_APPRAISAL",
      methodologyScore = 6,
      significanceScore = 8,
      clarityScore = 8,
      originalityScore = 7,
      mathRigorScore = 7,
      reproducibilityScore = 6,
      credibilityScore = 70L,
      scoreStatus = ScoreStatus.AI_PROVISIONAL.name,
      scoreValue = 70,
      compositeScore = 70,
      validationStatus = "PROVISIONAL",
      abstractSummary = "Post-marketing REMS pharmacovigilance analysis of 58,483 patients treated across 1,419,179 sessions."
    )

    var deletedId: String? = null

    composeTestRule.setContent {
      MyApplicationTheme {
        ArchiveScreen(
          archiveState = ArchiveUiState.Success(listOf(review)),
          offlineCachedIds = setOf(review.id),
          isSignedIn = true,
          userEmail = "drkasi@gmail.com",
          onOpenReview = {},
          onToggleBookmark = {},
          onDeleteReview = { deletedId = it },
          onGoToWorkbench = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Verify the History card renders the Delete button visibly even with a long verdict badge + OFFLINE SQL badge
    val deleteNode = composeTestRule.onNodeWithTag("archive_delete_${review.id}")
    deleteNode.assertIsDisplayed()

    // Verify numeric score is shown on the card (70/100 rather than N/A or SIGNAL)
    composeTestRule.onNodeWithText("70/100").assertIsDisplayed()

    // Tap Delete button -> confirmation dialog opens -> tap Confirm Delete
    deleteNode.performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("confirm_delete_archive_button").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    assertEquals("sanacora-2025-test", deletedId)
  }

  @Test
  fun dossierDetailView_aiProvisionalRendersNumericScoresAndFullLabelsWithoutNa() {
    val review = PaperReview(
      id = "dossier-provisional-1",
      userId = "user-1",
      title = "Real-World Safety of Esketamine Nasal Spray: A Comprehensive Analysis Almost 5 Years After First Approval",
      authors = "Gerard Sanacora et al.",
      publicationYear = "2025",
      venueOrCitation = "Top-Tier Peer-Reviewed Journal / Conference",
      reviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL.name,
      verdict = "SOUND_WITH_CAVEATS",
      refereeDecision = "MATERIAL_CONCERNS",
      methodologyScore = 6,
      significanceScore = 8,
      clarityScore = 8,
      originalityScore = 7,
      mathRigorScore = 7,
      reproducibilityScore = 6,
      credibilityScore = 70L,
      scoreStatus = ScoreStatus.AI_PROVISIONAL.name,
      scoreValue = 70,
      compositeScore = 70,
      refereeConfidence = 4,
      extractionConfidence = 5,
      validationStatus = "PROVISIONAL",
      auditLogJson = """[{"sequence":0,"stageCode":"S1_INGEST","eventType":"STAGE_COMPLETED","payloadSummary":"s1","payloadSha256":"a","previousEntryHash":"GENESIS","entryHash":"h0","timestampMs":1}]""",
      auditCommitment = "a".repeat(64)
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
          onAskFollowUp = {}
        )
      }
    }
    composeTestRule.waitForIdle()

    // Verify full non-clipped labels exist in the 3x2 grid
    composeTestRule.onNodeWithText("METHODOLOGY").assertIsDisplayed()
    composeTestRule.onNodeWithText("SIGNIFICANCE").assertIsDisplayed()
    composeTestRule.onNodeWithText("CLARITY").assertIsDisplayed()
    composeTestRule.onNodeWithText("ORIGINALITY").assertIsDisplayed()
    composeTestRule.onNodeWithText("MATH RIGOR").assertIsDisplayed()
    composeTestRule.onNodeWithText("REPRODUCIBILITY").assertIsDisplayed()

    // Verify AI PROVISIONAL composite score and rubric status are displayed (not N/A or SCREENING SIGNAL)
    composeTestRule.onNodeWithText("70").assertIsDisplayed()
    composeTestRule.onNodeWithText("AI PROVISIONAL 70/100").assertIsDisplayed()
    assertTrue(composeTestRule.onAllNodesWithText("6/10").fetchSemanticsNodes().isNotEmpty())
    assertTrue(composeTestRule.onAllNodesWithText("8/10").fetchSemanticsNodes().isNotEmpty())
    assertTrue(composeTestRule.onAllNodesWithText("7/10").fetchSemanticsNodes().isNotEmpty())
  }

  @Test
  fun rubricAndRepositoryAndPdfExporter_preserveAiProvisionalScoresAndRespectScreeningSignal() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val aiProvisionalReview = PaperReview(
      id = "rev-ai-prov",
      userId = "u1",
      title = "Real-World Safety of Esketamine Nasal Spray: A Comprehensive Analysis Almost 5 Years After First Approval",
      authors = "Gerard Sanacora et al.",
      publicationYear = "2025",
      venueOrCitation = "Journal of Clinical Psychiatry",
      reviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL.name,
      verdict = "SOUND_WITH_CAVEATS",
      refereeDecision = "MATERIAL_CONCERNS",
      methodologyScore = 6,
      significanceScore = 8,
      clarityScore = 8,
      originalityScore = 7,
      mathRigorScore = 7,
      reproducibilityScore = 6,
      credibilityScore = 70L,
      scoreStatus = ScoreStatus.AI_PROVISIONAL.name,
      scoreValue = 70,
      compositeScore = 70,
      validationStatus = "PROVISIONAL",
      engineManifestJson = """{"schema":"paper_critic_engine_manifest_v1"}""",
      engineManifestSha256 = "e".repeat(64),
      medicalAuditDossierJson = """{"engineManifestSha256":"${"e".repeat(64)}"}""",
      seniorClinicianSummary = "Source-anchored clinical summary."
    )

    val rubric = aiProvisionalReview.toRubric()
    assertTrue(rubric.isAssessed)
    assertEquals(ScoreStatus.AI_PROVISIONAL.name, rubric.scoreStatus)
    assertEquals(70, rubric.overallCredibilityScore)
    assertEquals(Integer.valueOf(70), rubric.scoreValue)
    assertEquals(Integer.valueOf(70), rubric.compositeScore)
    assertTrue(rubric.criteriaList().all { it.isAssessed && it.score in 1..10 })

    // Verify ReviewRepository.buildFirestorePayload does NOT clobber AI_PROVISIONAL when medicalAuditDossierJson is present
    val payload = ReviewRepository.buildFirestorePayload(
      review = aiProvisionalReview,
      uid = "u1",
      createdAtValue = "ts",
      updatedAtValue = "ts"
    )
    assertEquals("AI_PROVISIONAL", payload["scoreStatus"])
    assertEquals(70L, payload["credibilityScore"])
    assertEquals(70, payload["scoreValue"])
    assertEquals(70, payload["compositeScore"])
    assertEquals(6, payload["methodologyScore"])
    assertEquals(8, payload["significanceScore"])

    // Verify share text and PDF exporter include provisional numeric scores
    val shareText = PdfReportExporter.buildCleanExecutiveSummaryShareText(aiProvisionalReview)
    assertTrue(shareText.contains("70/100 (AI Provisional", ignoreCase = true))
    val pdfResult = PdfReportExporter.exportDossierToPdfFile(context, aiProvisionalReview)
    assertTrue(pdfResult.isSuccess)

    // Verify explicit SCREENING_SIGNAL still withholds scores for backward compatibility
    val screeningReview = aiProvisionalReview.copy(
      scoreStatus = ScoreStatus.SCREENING_SIGNAL.name,
      scoreValue = null,
      compositeScore = null,
      credibilityScore = 0L,
      methodologyScore = 0,
      significanceScore = 0,
      clarityScore = 0,
      originalityScore = 0,
      mathRigorScore = 0,
      reproducibilityScore = 0
    )
    val screeningRubric = screeningReview.toRubric()
    assertFalse(screeningRubric.isAssessed)
    assertEquals(0, screeningRubric.overallCredibilityScore)
    assertNull(screeningRubric.scoreValue)
    val screeningPayload = ReviewRepository.buildFirestorePayload(
      review = screeningReview,
      uid = "u1",
      createdAtValue = "ts",
      updatedAtValue = "ts"
    )
    assertEquals("SCREENING_SIGNAL", screeningPayload["scoreStatus"])
    assertEquals(0L, screeningPayload["credibilityScore"])
    assertNull(screeningPayload["scoreValue"])
    assertNotNull(screeningPayload)
  }
}
