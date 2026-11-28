package com.example.referee

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.example.data.ai.QuantFindingStatus
import com.example.data.ai.Reviewer2PipelineService
import com.example.data.ai.StudyDesignArchetype
import com.example.data.ai.referee.AnalysisManifest
import com.example.data.ai.referee.AssessmentScope
import com.example.data.ai.referee.ChannelInspectionEvidence
import com.example.data.ai.referee.ChannelInspectionOutcome
import com.example.data.ai.referee.DiscrepancyCrossCheckChecklist
import com.example.data.ai.referee.DocumentReadiness
import com.example.data.ai.referee.DocumentReadinessAssessment
import com.example.data.ai.referee.DocumentReadinessEvaluator
import com.example.data.ai.referee.DomainAppraisalAdapters
import com.example.data.ai.referee.DomainCriterionRating
import com.example.data.ai.referee.EntailmentStatus
import com.example.data.ai.referee.InspectionChannel
import com.example.data.ai.referee.QuantitativeFindingStatus
import com.example.data.ai.referee.RefereeDecision
import com.example.data.ai.referee.ReleaseReadinessEvaluator
import com.example.data.ai.referee.ServerAttestation
import com.example.data.ai.referee.SupplementStatus
import com.example.data.ai.referee.TypedPropositionEntailmentEngine
import com.example.data.ai.stats.AuditSubDesign
import com.example.data.ai.stats.NumericalReconstructionResult
import com.example.data.ai.stats.StatisticalAuditReport
import com.example.data.ai.stats.StatisticalFindingType
import com.example.data.model.FindingStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import com.example.ui.screens.DossierDetailView
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.FollowUpQaState
import com.example.util.DocumentCoverageReport
import com.example.util.PdfExportScope
import com.example.util.PdfReportExporter
import com.example.util.PdfVisionHasher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class DeepReAuditHardeningTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun serverAttestation_enforcesTrustBoundaryOnValidationStatusPdfAndDossierUi() {
    val verifiedFinding = ReviewFinding(
      id = "V-01",
      title = "Verified sample size",
      allegation = "Sample N=400 matches Table 1.",
      severity = "MINOR",
      status = FindingStatus.VERIFIED
    )
    val analysisId = "ana-trust-01"
    val manuscriptHash = "a".repeat(64)
    val auditCommit = "b".repeat(64)

    // Client-only run (serverAttestation = null) NEVER emits VERIFIED or ADJUDICATED_WITH_CAVEATS
    assertEquals(
      "PROVISIONAL",
      Reviewer2PipelineService.computeValidationStatus(
        resolvedVerdict = "HIGH_CREDIBILITY",
        adjudicatedFindings = listOf(verifiedFinding),
        anyJsonRepaired = false,
        omittedOrPartialPromptPagesCount = 0,
        wasPromptTrimmed = false,
        extractionConfidence = 5,
        refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS,
        serverAttestation = null,
        expectedAnalysisId = analysisId,
        expectedManuscriptSha256 = manuscriptHash,
        expectedAuditCommitment = auditCommit
      )
    )
    assertEquals(
      "PROVISIONAL",
      Reviewer2PipelineService.computeValidationStatus(
        resolvedVerdict = "SOUND_WITH_CAVEATS",
        adjudicatedFindings = listOf(verifiedFinding),
        anyJsonRepaired = false,
        omittedOrPartialPromptPagesCount = 0,
        wasPromptTrimmed = false,
        extractionConfidence = 5,
        refereeDecision = RefereeDecision.MATERIAL_CONCERNS,
        serverAttestation = null,
        expectedAnalysisId = analysisId,
        expectedManuscriptSha256 = manuscriptHash,
        expectedAuditCommitment = auditCommit
      )
    )

    // Forged / mismatched analysisId fails attestation verification -> PROVISIONAL
    val validAttestation = ServerAttestation(
      issuer = "papercritic-referee-signer",
      keyId = "k-2026-11",
      analysisId = analysisId,
      manuscriptSha256 = manuscriptHash,
      auditCommitment = auditCommit,
      validationStatus = "VERIFIED",
      attestedAtMs = 1_700_000_000_000L,
      signatureHex = "c".repeat(64)
    )
    assertEquals(
      "PROVISIONAL",
      Reviewer2PipelineService.computeValidationStatus(
        resolvedVerdict = "HIGH_CREDIBILITY",
        adjudicatedFindings = listOf(verifiedFinding),
        anyJsonRepaired = false,
        omittedOrPartialPromptPagesCount = 0,
        wasPromptTrimmed = false,
        extractionConfidence = 5,
        refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS,
        serverAttestation = validAttestation.copy(analysisId = "different-id"),
        expectedAnalysisId = analysisId,
        expectedManuscriptSha256 = manuscriptHash,
        expectedAuditCommitment = auditCommit
      )
    )

    // Matching valid attestation allows VERIFIED
    assertEquals(
      "VERIFIED",
      Reviewer2PipelineService.computeValidationStatus(
        resolvedVerdict = "HIGH_CREDIBILITY",
        adjudicatedFindings = listOf(verifiedFinding),
        anyJsonRepaired = false,
        omittedOrPartialPromptPagesCount = 0,
        wasPromptTrimmed = false,
        extractionConfidence = 5,
        refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS,
        serverAttestation = validAttestation,
        expectedAnalysisId = analysisId,
        expectedManuscriptSha256 = manuscriptHash,
        expectedAuditCommitment = auditCommit
      )
    )

    // PDF export displays prominent client trust-boundary notice when unattested
    val unattestedReview = PaperReview(
      id = "rev_unattested_01",
      title = "Client-Side Trial Appraisal",
      authors = "Doe et al.",
      verdict = "PROVISIONAL_APPRAISAL",
      validationStatus = "PROVISIONAL",
      credibilityScore = 72L,
      serverAttestationJson = "",
      abstractSummary = "Summary."
    )
    val unattestedPdf = PdfReportExporter.renderAndInspectPdf(
      review = unattestedReview,
      scope = PdfExportScope.SCIENTIFIC_APPRAISAL_REPORT
    )
    assertTrue(unattestedPdf.diagnostics.isClean)
    assertTrue(
      "PDF export must display CLIENT-GENERATED APPRAISAL — NO SERVER ATTESTATION banner",
      unattestedPdf.renderedText.contains("CLIENT-GENERATED APPRAISAL — NO SERVER ATTESTATION")
    )

    val attestedPdf = PdfReportExporter.renderAndInspectPdf(
      review = unattestedReview.copy(
        validationStatus = "VERIFIED",
        serverAttestationJson = validAttestation.toJson()
      ),
      scope = PdfExportScope.SCIENTIFIC_APPRAISAL_REPORT
    )
    assertTrue(attestedPdf.diagnostics.isClean)
    assertFalse(
      "Attested PDF should not display unattested client warning",
      attestedPdf.renderedText.contains("CLIENT-GENERATED APPRAISAL — NO SERVER ATTESTATION")
    )

    // Compose UI surfaces unattested warning card with dedicated testTag
    composeTestRule.setContent {
      MyApplicationTheme {
        DossierDetailView(
          review = unattestedReview,
          followUpState = FollowUpQaState.Idle,
          onBackToAnalyze = {},
          onToggleBookmark = {},
          onSavePersonalNotes = {},
          onDelete = {},
          onAskFollowUp = {}
        )
      }
    }
    composeTestRule.onNodeWithTag("dossier_client_unattested_warning").assertIsDisplayed()
  }

  @Test
  fun pdfVisionHasher_detectsPixelTamperingReorderingAndRejectsTamperedBitmapsAtReadinessGate() {
    val bmp1 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
    val bmp2 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
    val manifestA = PdfVisionHasher.computeManifest(
      bitmaps = listOf(bmp1, bmp2),
      visionEnabled = true,
      selectedPageIndices = listOf(1, 2)
    )
    assertTrue(PdfVisionHasher.isValidSha256Hex(manifestA.sha256Hex))
    assertEquals(2, manifestA.pageRecords.size)

    // Reordering bitmaps alters canonical manifest SHA-256
    val reordered = PdfVisionHasher.computeManifest(
      bitmaps = listOf(bmp2, bmp1),
      visionEnabled = true,
      selectedPageIndices = listOf(1, 2)
    )
    assertNotEquals(manifestA.sha256Hex, reordered.sha256Hex)

    // Tampering a single pixel on page 2 alters manifest SHA-256 and fails gate
    val bmp2Tampered = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
      eraseColor(Color.LTGRAY)
      setPixel(3, 3, Color.BLACK)
    }
    val scannedText = "PDF MANUSCRIPT (SCANNED / IMAGE-BASED) - Page images attached."
    val coverage = DocumentCoverageReport(
      totalPages = 2,
      extractedPages = 2,
      totalChars = scannedText.length,
      totalWords = 8,
      visionPagesAttached = 2,
      visionPageNumbers = listOf(1, 2),
      extractionEngine = "PDFBox Vision-Only",
      extractionConfidence = 3,
      pdfVisionDigestSha256 = manifestA.sha256Hex
    )

    val validGate = Reviewer2PipelineService.evaluateDocumentReadinessGate(
      manuscriptText = scannedText,
      coverageReport = coverage,
      attachedBitmapCount = 2,
      useExternalTextOnlyProvider = false,
      pdfVisionDigestSha256 = manifestA.sha256Hex,
      pdfPageBitmaps = listOf(bmp1, bmp2)
    )
    assertTrue("Unmodified bitmaps matching manifest SHA-256 should pass", validGate.isReady)

    val tamperedGate = Reviewer2PipelineService.evaluateDocumentReadinessGate(
      manuscriptText = scannedText,
      coverageReport = coverage,
      attachedBitmapCount = 2,
      useExternalTextOnlyProvider = false,
      pdfVisionDigestSha256 = manifestA.sha256Hex,
      pdfPageBitmaps = listOf(bmp1, bmp2Tampered)
    )
    assertFalse("Single-pixel bitmap tamper MUST fail readiness gate", tamperedGate.isReady)
  }

  @Test
  fun entailmentEngine_evaluatesAllClausesSoLateContradictionsOverrideEarlyMatch() {
    val multiClauseEvidence = "Drug A reduced adult mortality by 20% at 12 months in intention-to-treat analysis. " +
      "However, Drug A did not reduce adult mortality and was not statistically significant in the updated dataset."
    val entailment = TypedPropositionEntailmentEngine.evaluateEntailment(
      claimText = "Drug A reduced adult mortality by 20% at 12 months.",
      matchedQuote = multiClauseEvidence,
      surroundingWindow = multiClauseEvidence,
      exactQuoteMatched = true
    )
    assertNotEquals(
      "Contradicting second clause on same subject must override first-match ENTAILED",
      EntailmentStatus.ENTAILED,
      entailment.status
    )
    assertEquals(EntailmentStatus.CONTRADICTED, entailment.status)
  }

  @Test
  fun quantitativeAdjudication_checksReconstructionPropositionsAndRequiresPositiveChannelEvidence() {
    val manuscript = """
      Methods
      Randomized trial evaluating Drug A in adults. Primary table and supplementary appendix present.
      Results
      Table 1 shows Drug A vs placebo in adults with adjusted OR 1.50 (95% CI 1.10 to 2.05, p = 0.01) at 12 months.
      Supplementary Appendix
      Supplementary Appendix Table S1 confirms consistent unrounded inputs across sensitivity strata without alternative models.
      References
      1. Ref.
    """.trimIndent()
    val readiness = DocumentReadinessEvaluator.assess(
      manuscriptText = manuscript,
      coverageReport = DocumentCoverageReport(
        totalPages = 2,
        extractedPages = 2,
        totalChars = manuscript.length,
        totalWords = manuscript.split(Regex("\\s+")).size,
        extractionConfidence = 5
      ),
      attachedBitmapCount = 0
    )

    // 1. Mismatch between reportedValue proposition (pediatric, 90% CI) and sourceEvidence (adults, 95% CI) blocks CONFIRMED_ERROR
    val mismatchedRec = NumericalReconstructionResult(
      checkId = "REC-MISMATCH",
      calculatorName = "CI-Symmetry",
      reportedValue = "Adjusted OR 1.50 (90% CI 1.10 to 2.05) in pediatric patients",
      recomputedValue = "OR 1.50 (1.08 to 2.08)",
      tolerance = "0.02",
      sourceEvidence = "Table 1 shows Drug A vs placebo in adults with adjusted OR 1.50 (95% CI 1.10 to 2.05, p = 0.01) at 12 months.",
      pageNumber = 1,
      assumptions = listOf("Normal approximation"),
      status = QuantFindingStatus.FAIL,
      findingType = StatisticalFindingType.ARITHMETIC_ERROR,
      scientificConsequence = "Interval asymmetry",
      detail = "Differs beyond rounding tolerance"
    )
    val statAudit = StatisticalAuditReport(
      subDesign = AuditSubDesign.RCT,
      claims = emptyList(),
      twoByTwoTables = emptyList(),
      metaStudyEffects = emptyList(),
      sampleFlowRecords = emptyList(),
      crossLinks = emptyList(),
      reconstructions = listOf(mismatchedRec),
      domainFindings = emptyList(),
      unsupportedDisclosures = emptyList()
    )
    val (checklist, statuses) = Reviewer2PipelineService.evaluateQuantitativeFindingStatuses(
      manuscriptText = manuscript,
      readiness = readiness,
      statAudit = statAudit,
      extractionConfidence = 5,
      imagesSentCount = 2
    )
    assertEquals(QuantitativeFindingStatus.REQUIRES_SOURCE_RECONCILIATION, statuses.single())
    assertFalse("Presence of images alone without Figure verification must not pass FIGURES channel", checklist.figuresChecked)

    // 2. Mere SupplementStatus.PRESENT / bare flags CANNOT satisfy DiscrepancyCrossCheckChecklist when channelEvidence says NOT_INSPECTED
    val bareSupplementsNotInspected = DiscrepancyCrossCheckChecklist.fromEvidence(
      InspectionChannel.entries.map { ch ->
        if (ch == InspectionChannel.SUPPLEMENTS) {
          ChannelInspectionEvidence(ch, ChannelInspectionOutcome.NOT_INSPECTED, "", "Supplement present but not inspected")
        } else {
          ChannelInspectionEvidence(ch, ChannelInspectionOutcome.RULED_OUT_BY_EVIDENCE, "ART-${ch.name}", "Checked")
        }
      }
    )
    assertFalse(bareSupplementsNotInspected.allChannelsChecked)
    assertTrue(bareSupplementsNotInspected.uncheckedChannels().contains("supplements"))
  }

  @Test
  fun failClosedJsonParsing_defaultsConsentVerifiedAndVisionPagesBoundToFalseWhenOmitted() {
    val manifest = AnalysisManifest.fromJson("""{"analysisId":"ana-99","manuscriptSha256":"${"a".repeat(64)}"}""")
    assertNotNull(manifest)
    assertFalse("Omitted consentVerified must fail closed to false", manifest!!.consentVerified)
    assertFalse(manifest.hasValidConsentBinding())

    val readiness = DocumentReadinessAssessment.fromJson("""{"readiness":"READY"}""")
    assertNotNull(readiness)
    assertFalse("Omitted visionPagesBound must fail closed to false", readiness!!.visionPagesBound)
    assertFalse("Omitted visionDigestVerified must fail closed to false", readiness.visionDigestVerified)
    assertFalse(readiness.allowsVerifiedVerdict)
  }

  @Test
  fun documentReadinessEvaluator_blocksKeywordStuffedNarrativeWithoutStructuredMethodsAndResultsSections() {
    val keywordStuffed = """
      [PAGE 1]
      Editorial Commentary
      Randomized controlled trials often report participants were randomized to Drug A or placebo,
      with HR 0.78 (95% CI 0.62 to 0.98) and Table 1 or Figure 2 summaries across multi-center cohorts.
      This opinion essay reviews broad policy lessons without presenting its own study protocol or empirical dataset.
    """.trimIndent()
    val assessment = DocumentReadinessEvaluator.assess(
      manuscriptText = keywordStuffed,
      coverageReport = DocumentCoverageReport.forCompleteText(keywordStuffed),
      attachedBitmapCount = 0
    )
    assertEquals(DocumentReadiness.INCOMPLETE, assessment.readiness)
    assertFalse(assessment.methodsPresent)
    assertFalse(assessment.resultsPresent)
    assertFalse(assessment.allowsVerifiedVerdict)

    // Empty section headers without body words must also fail section anchor check
    val emptyHeaders = """
      Methods
      Results
      References
      1. Placeholder.
    """.trimIndent()
    val emptyAssessment = DocumentReadinessEvaluator.assess(
      manuscriptText = emptyHeaders,
      coverageReport = DocumentCoverageReport.forCompleteText(emptyHeaders),
      attachedBitmapCount = 0
    )
    assertEquals(DocumentReadiness.INCOMPLETE, emptyAssessment.readiness)
    assertFalse(emptyAssessment.methodsPresent)
    assertFalse(emptyAssessment.resultsPresent)
  }

  @Test
  fun domainAppraisalAdapters_surfaceHeuristicLabelAndDowngradeContradictoryOrSecondaryMatches() {
    val contradictoryRct = """
      Methods
      Participants were randomized 1:1 to intervention or control using allocation concealment with sealed opaque envelopes.
      However, later sites ran an unblinded open-label protocol without allocation concealment.
      Discussion
      Subgroup analysis in elderly participants showed intention-to-treat sensitivity stability with minimal loss to follow-up.
      Results
      Mortality occurred in 12/100 vs 20/100 (OR 0.54, 95% CI 0.25 to 1.18).
    """.trimIndent()
    val report = DomainAppraisalAdapters.appraise(contradictoryRct, StudyDesignArchetype.CLINICAL_EPIDEMIOLOGICAL)
    assertTrue(report.instrumentName.endsWith("(Heuristic Screening)"))

    val d1 = report.rubricCriteria.first { it.domainKey == "ROB2_D1" }
    assertEquals(
      "Conflicting allocation concealment statements across Methods must resolve to NOT_ASSESSABLE",
      DomainCriterionRating.NOT_ASSESSABLE,
      d1.rating
    )
    assertEquals(AssessmentScope.MIXED_OR_AMBIGUOUS, d1.assessmentScope)

    val d2 = report.rubricCriteria.first { it.domainKey == "ROB2_D2" }
    assertEquals(DomainCriterionRating.NOT_ASSESSABLE, d2.rating)
    assertEquals(AssessmentScope.SECONDARY_OR_SUBGROUP, d2.assessmentScope)

    val d3 = report.rubricCriteria.first { it.domainKey == "ROB2_D3" }
    assertEquals(DomainCriterionRating.NOT_ASSESSABLE, d3.rating)
    assertEquals(AssessmentScope.SECONDARY_OR_SUBGROUP, d3.assessmentScope)

    val d4 = report.rubricCriteria.first { it.domainKey == "ROB2_D4" }
    assertEquals(
      "Explicit unblinded open-label protocol must produce HIGH_CONCERN, never LOW_CONCERN",
      DomainCriterionRating.HIGH_CONCERN,
      d4.rating
    )
  }

  @Test
  fun releaseReadinessEvaluator_passesAll12GatesHonestly() {
    val report = ReleaseReadinessEvaluator.evaluate(architectureDocPresent = true)
    assertEquals(12, report.totalGates)
    assertTrue(
      "Expected all 12 gates to pass; failed: ${report.gates.filter { !it.passed }}",
      report.allGatesPassed
    )
    assertFalse(report.externallyValidated)
  }
}
