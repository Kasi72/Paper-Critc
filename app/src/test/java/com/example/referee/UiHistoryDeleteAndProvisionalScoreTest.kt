package com.example.referee

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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
@Config(manifest = Config.NONE)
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
      scoreValue = null,
      compositeScore = null,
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

    // Scroll to the history card in archive_screen_list and verify the Delete button renders visibly
    composeTestRule.onNodeWithTag("archive_screen_list")
      .performScrollToNode(hasTestTag("archive_card_${review.id}"))

    val deleteNode = composeTestRule.onNodeWithTag("archive_delete_${review.id}")
    deleteNode.assertExists()

    // Verify numeric score is shown on the card (70/100 rather than N/A or SIGNAL)
    composeTestRule.onNodeWithText("70/100").assertExists()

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
      scoreValue = null,
      compositeScore = null,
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
    composeTestRule.onNodeWithText("METHODOLOGY").assertExists()
    composeTestRule.onNodeWithText("SIGNIFICANCE").assertExists()
    composeTestRule.onNodeWithText("CLARITY").assertExists()
    composeTestRule.onNodeWithText("ORIGINALITY").assertExists()
    composeTestRule.onNodeWithText("MATH RIGOR").assertExists()
    composeTestRule.onNodeWithText("REPRODUCIBILITY").assertExists()
    assertTrue(composeTestRule.onAllNodesWithText("6/10").fetchSemanticsNodes().isNotEmpty())
    assertTrue(composeTestRule.onAllNodesWithText("8/10").fetchSemanticsNodes().isNotEmpty())
    assertTrue(composeTestRule.onAllNodesWithText("7/10").fetchSemanticsNodes().isNotEmpty())

    // Scroll to rubric card and verify AI PROVISIONAL composite score and rubric status are displayed (not N/A or SCREENING SIGNAL)
    composeTestRule.onNodeWithTag("dossier_detail_list")
      .performScrollToNode(hasTestTag("rubric_score_status_label"))
    composeTestRule.onNodeWithTag("rubric_score_status_label")
      .assertTextContains("AI PROVISIONAL 70/100")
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
    // AI_PROVISIONAL keeps calibrated scoreValue and compositeScore strictly null and populates aiProvisionalScorecard
    assertNull(rubric.scoreValue)
    assertNull(rubric.compositeScore)
    assertNotNull(rubric.aiProvisionalScorecard)
    assertNull(rubric.expertCalibratedScorecard)
    assertEquals(70, rubric.aiProvisionalScorecard?.provisionalComposite)
    assertTrue(rubric.criteriaList().all { it.score in 1..10 })

    // Verify ReviewRepository.buildFirestorePayload emits CLIENT_DRAFT with cryptographic scoreProvenanceJson and keeps calibrated scoreValue/compositeScore null
    val payload = ReviewRepository.buildFirestorePayload(
      review = aiProvisionalReview,
      uid = "u1",
      createdAtValue = "ts",
      updatedAtValue = "ts"
    )
    assertEquals("CLIENT_DRAFT", payload["scoreStatus"])
    assertEquals(70L, payload["credibilityScore"])
    assertNull(payload["scoreValue"])
    assertNull(payload["compositeScore"])
    assertEquals(6, payload["methodologyScore"])
    assertEquals(8, payload["significanceScore"])
    val provenanceRaw = payload["scoreProvenanceJson"] as? String
    assertNotNull(provenanceRaw)
    val provenanceJson = org.json.JSONObject(provenanceRaw!!)
    assertEquals("CLIENT_DRAFT", provenanceJson.getString("scoreTier"))
    assertEquals(false, provenanceJson.getBoolean("serverVerified"))
    assertEquals(64, provenanceJson.getString("sourceResponseSha256").length)
    assertEquals(64, provenanceJson.getString("engineManifestSha256").length)

    // Verify EXPERT_CALIBRATED populates expertCalibratedScorecard and calibrated scoreValue/compositeScore
    val calibratedReview = aiProvisionalReview.copy(
      scoreStatus = ScoreStatus.EXPERT_CALIBRATED.name,
      validationStatus = "ADJUDICATED_WITH_CAVEATS",
      serverAttestationJson = """{"signatureBase64":"sig","keyId":"k1"}""",
      scoreValue = 70,
      compositeScore = 70
    )
    val calibratedRubric = calibratedReview.toRubric()
    assertEquals(ScoreStatus.EXPERT_CALIBRATED.name, calibratedRubric.scoreStatus)
    assertEquals(Integer.valueOf(70), calibratedRubric.scoreValue)
    assertEquals(Integer.valueOf(70), calibratedRubric.compositeScore)
    assertNull(calibratedRubric.aiProvisionalScorecard)
    assertNotNull(calibratedRubric.expertCalibratedScorecard)
    assertEquals(70, calibratedRubric.expertCalibratedScorecard?.calibratedComposite)

    // Verify PDF exporter renders provisional numeric scores cleanly
    val renderedPdf = PdfReportExporter.renderAndInspectPdf(aiProvisionalReview)
    assertTrue(renderedPdf.renderedText.contains("70"))
    assertTrue(renderedPdf.renderedText.contains("PROVISIONAL", ignoreCase = true))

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

  @Test
  fun parseAndValidateModelScorecard_neverInventsDefaultScoresWhenFieldsAreOmitted() {
    // 1. Empty JSON object must NOT invent novelty=7, methodology=7, clarity=8, reproducibility=6
    val emptyJson = org.json.JSONObject("{}")
    val emptyRes = com.example.data.ai.Reviewer2PipelineService.parseAndValidateModelScorecard(emptyJson)
    assertFalse(emptyRes.isComplete)
    assertEquals(ScoreStatus.NOT_ASSESSED, emptyRes.resolvedScoreStatus)
    assertNull(emptyRes.noveltyScore)
    assertNull(emptyRes.methodologyScore)
    assertNull(emptyRes.clarityScore)
    assertNull(emptyRes.reproducibilityScore)
    assertTrue(emptyRes.missingFields.containsAll(listOf("noveltyScore", "methodologyScore", "mathRigorScore", "reproducibilityScore", "clarityScore", "significanceScore", "refereeConfidence")))

    // 2. Partial JSON missing even a single axis score (e.g., reproducibilityScore omitted) must reject and set NOT_ASSESSED
    val partialJson = org.json.JSONObject(
      """
      {
        "noveltyScore": 8,
        "methodologyScore": 7,
        "mathRigorScore": 7,
        "clarityScore": 8,
        "significanceScore": 8,
        "refereeConfidence": 4,
        "rubricRationaleSummary": "[RUBRIC:Methodology] Solid design.\n[RUBRIC:Significance] Important."
      }
      """.trimIndent()
    )
    val partialRes = com.example.data.ai.Reviewer2PipelineService.parseAndValidateModelScorecard(partialJson)
    assertFalse(partialRes.isComplete)
    assertEquals(ScoreStatus.NOT_ASSESSED, partialRes.resolvedScoreStatus)
    assertNull(partialRes.reproducibilityScore)
    assertTrue(partialRes.missingFields.contains("reproducibilityScore"))

    // 3. Complete JSON with all 6 scores, confidence, and rationales succeeds as CLIENT_DRAFT
    val completeJson = org.json.JSONObject(
      """
      {
        "noveltyScore": 7,
        "methodologyScore": 6,
        "mathRigorScore": 7,
        "reproducibilityScore": 6,
        "clarityScore": 8,
        "significanceScore": 8,
        "refereeConfidence": 4,
        "rubricRationaleSummary": "[RUBRIC:Methodology] Defined cohort.\n[RUBRIC:Significance] Large registry.\n[RUBRIC:Clarity] Clear tables.\n[RUBRIC:Originality] 5-year surveillance.\n[RUBRIC:Math] Descriptive counts.\n[RUBRIC:Reproducibility] REMS protocol."
      }
      """.trimIndent()
    )
    val completeRes = com.example.data.ai.Reviewer2PipelineService.parseAndValidateModelScorecard(completeJson)
    assertTrue(completeRes.isComplete)
    assertEquals(ScoreStatus.CLIENT_DRAFT, completeRes.resolvedScoreStatus)
    assertEquals(Integer.valueOf(6), completeRes.methodologyScore)
    assertEquals(Integer.valueOf(8), completeRes.significanceScore)
  }
}
