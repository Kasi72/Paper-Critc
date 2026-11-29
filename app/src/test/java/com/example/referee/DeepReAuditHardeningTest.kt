package com.example.referee

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.ai.QuantFindingStatus
import com.example.data.ai.Reviewer2PipelineService
import com.example.data.ai.StudyDesignArchetype
import com.example.data.ai.referee.AnalysisManifest
import com.example.data.ai.referee.AssessmentScope
import com.example.data.ai.referee.AttestationKeyRegistry
import com.example.data.ai.referee.AttestationKeyRegistryLoader
import com.example.data.ai.referee.AttestationPublicKey
import com.example.data.ai.referee.AttestationVerificationState
import com.example.data.ai.referee.ChannelInspectionEvidence
import com.example.data.ai.referee.ChannelInspectionOutcome
import com.example.data.ai.referee.DiscrepancyCrossCheckChecklist
import com.example.data.ai.referee.DocumentReadiness
import com.example.data.ai.referee.DocumentReadinessAssessment
import com.example.data.ai.referee.DocumentReadinessEvaluator
import com.example.data.ai.referee.DomainAppraisalAdapters
import com.example.data.ai.referee.DomainCriterionRating
import com.example.data.ai.referee.EntailmentStatus
import com.example.data.ai.referee.ExpectedAttestationBinding
import com.example.data.ai.referee.ExternalBenchmarkAuditCriteria
import com.example.data.ai.referee.InspectionChannel
import com.example.data.ai.referee.QuantitativeFindingStatus
import com.example.data.ai.referee.RefereeBenchmarkHarness
import com.example.data.ai.referee.RefereeDecision
import com.example.data.ai.referee.ReleaseReadinessEvaluator
import com.example.data.ai.referee.ServerAttestation
import com.example.data.ai.referee.SupplementStatus
import com.example.data.ai.referee.TamperEvidentAuditLog
import com.example.data.ai.referee.TypedEvidenceAnchor
import com.example.data.ai.referee.TypedPropositionEntailmentEngine
import com.example.data.ai.stats.AuditSubDesign
import com.example.data.ai.stats.NumericalReconstructionResult
import com.example.data.ai.stats.StatisticalAuditReport
import com.example.data.ai.stats.StatisticalFindingType
import com.example.data.model.EvidenceAnchor
import com.example.data.model.FindingStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import com.example.data.model.ReviewMode
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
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

  private fun generateEcdsaP256KeyPair(): KeyPair =
    KeyPairGenerator.getInstance("EC").apply {
      initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

  private fun signAttestationWithKey(draft: ServerAttestation, keyPair: KeyPair): ServerAttestation {
    val sig = Signature.getInstance("SHA256withECDSA").apply {
      initSign(keyPair.private)
      update(draft.canonicalSigningPayload().toByteArray(Charsets.UTF_8))
    }.sign()
    return draft.copy(signatureHex = ServerAttestation.encodeHex(sig))
  }

  @Test
  fun serverAttestation_enforcesCryptographicTrustBoundaryOnValidationStatusPdfAndDossierUi() {
    val verifiedFinding = ReviewFinding(
      id = "V-01",
      title = "Verified sample size",
      allegation = "Sample N=400 matches Table 1.",
      severity = "MINOR",
      status = FindingStatus.VERIFIED
    )
    val keyPair = generateEcdsaP256KeyPair()
    val wrongKeyPair = generateEcdsaP256KeyPair()
    val spkiBase64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)
    val nowMs = System.currentTimeMillis()
    val issuer = "paper-critic-backend"
    val keyId = "pc-attest-2026-p256-v1"
    val ownerUid = "uid-researcher-1"
    val jobId = "job-trust-01"
    val analysisId = "ana-trust-01"
    val manuscriptHash = "a".repeat(64)
    val auditCommit = "b".repeat(64)

    val activeKey = AttestationPublicKey(
      keyId = keyId,
      issuer = issuer,
      spkiPublicKeyBase64 = spkiBase64
    )
    val keyRegistry = AttestationKeyRegistry.fromPublicKeys(listOf(activeKey))
    val revokedRegistry = AttestationKeyRegistry.fromPublicKeys(listOf(activeKey.copy(revoked = true)))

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
        expectedAuditCommitment = auditCommit,
        keyRegistry = keyRegistry,
        nowMs = nowMs
      )
    )

    val validAttestation = signAttestationWithKey(
      ServerAttestation(
        issuer = issuer,
        keyId = keyId,
        ownerUid = ownerUid,
        jobId = jobId,
        analysisId = analysisId,
        manuscriptSha256 = manuscriptHash,
        auditCommitment = auditCommit,
        refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS.name,
        verdict = "HIGH_CREDIBILITY",
        validationStatus = "VERIFIED",
        schemaVersion = 5,
        attestedAtMs = nowMs - 5_000L,
        expiresAtMs = nowMs + 60_000L,
        signatureHex = ""
      ),
      keyPair
    )

    // Matching ECDSA-signed attestation allows VERIFIED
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
        expectedAuditCommitment = auditCommit,
        keyRegistry = keyRegistry,
        nowMs = nowMs
      )
    )

    // Forged signature, wrong key, revoked key, expired timestamp, or tampered verdict MUST all fail closed
    assertFalse("Forged hex must fail", validAttestation.copy(signatureHex = "c".repeat(142)).verify(ExpectedAttestationBinding(), keyRegistry, nowMs))
    val wrongKeySigned = signAttestationWithKey(validAttestation.copy(signatureHex = ""), wrongKeyPair)
    assertFalse("Wrong private key must fail", wrongKeySigned.verify(ExpectedAttestationBinding(), keyRegistry, nowMs))
    assertFalse("Revoked key must fail", validAttestation.verify(ExpectedAttestationBinding(), revokedRegistry, nowMs))
    assertFalse("Expired attestation must fail", validAttestation.verify(ExpectedAttestationBinding(), keyRegistry, nowMs + 120_000L))
    assertFalse("Empty default registry must fail closed", validAttestation.verify(ExpectedAttestationBinding(), AttestationKeyRegistry.fromPublicKeys(emptyList()), nowMs))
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
        expectedAuditCommitment = auditCommit,
        keyRegistry = keyRegistry,
        nowMs = nowMs
      )
    )

    // Full review binding (owner, manifest, findings checksum, narrative checksum, verdict, decision)
    val manifest = AnalysisManifest(
      analysisId = analysisId,
      manuscriptSha256 = manuscriptHash,
      replicationCodeSha256 = TamperEvidentAuditLog.sha256Hex(""),
      pdfVisionDigest = "",
      providerRoute = "PaperCriticBackendWorker",
      modelId = "server-referee-v2",
      fallbackHistory = emptyList(),
      promptVersion = "v5-server",
      rulesetVersion = "referee-v5",
      appVersion = "1.0.0",
      startedAtMs = nowMs - 10_000L,
      completedAtMs = nowMs - 5_000L,
      consentDigestAtApproval = "d".repeat(64),
      consentVerified = true
    )
    val unattestedReview = PaperReview(
      id = "rev_unattested_01",
      userId = ownerUid,
      title = "Client-Side Trial Appraisal",
      authors = "Doe et al.",
      verdict = "PROVISIONAL_APPRAISAL",
      refereeDecision = RefereeDecision.PROVISIONAL_APPRAISAL.name,
      validationStatus = "PROVISIONAL",
      schemaVersion = 5,
      credibilityScore = 72L,
      auditCommitment = auditCommit,
      analysisManifestJson = manifest.toJson(),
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

    val narrativeChecksum = ServerAttestation.computeNarrativeChecksum(
      abstractSummary = unattestedReview.abstractSummary,
      blueTeamVerification = unattestedReview.blueTeamVerification,
      redTeamCritique = unattestedReview.redTeamCritique,
      mathAuditReport = unattestedReview.mathAuditReport,
      editorNote = unattestedReview.editorNote
    )
    val reviewBoundAttestation = signAttestationWithKey(
      ServerAttestation(
        issuer = issuer,
        keyId = keyId,
        ownerUid = ownerUid,
        jobId = jobId,
        analysisId = analysisId,
        manuscriptSha256 = manuscriptHash,
        replicationCodeSha256 = manifest.replicationCodeSha256,
        pdfVisionDigestSha256 = "",
        auditCommitment = auditCommit,
        findingsChecksum = "",
        narrativeChecksum = narrativeChecksum,
        refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS.name,
        verdict = "HIGH_CREDIBILITY",
        validationStatus = "VERIFIED",
        schemaVersion = 5,
        attestedAtMs = nowMs - 5_000L,
        expiresAtMs = nowMs + 60_000L,
        signatureHex = ""
      ),
      keyPair
    )
    val attestedReview = unattestedReview.copy(
      verdict = "HIGH_CREDIBILITY",
      refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS.name,
      validationStatus = "VERIFIED",
      serverAttestationJson = reviewBoundAttestation.toJson()
    )

    // Tampering verdict or owner on attested review MUST invalidate verifyForReview
    assertTrue(ServerAttestation.verifyForReview(attestedReview, keyRegistry, nowMs))
    assertFalse(ServerAttestation.verifyForReview(attestedReview.copy(verdict = "SOUND_WITH_CAVEATS"), keyRegistry, nowMs))
    assertFalse(ServerAttestation.verifyForReview(attestedReview.copy(userId = "attacker-uid"), keyRegistry, nowMs))
    assertFalse(ServerAttestation.verifyForReview(attestedReview.copy(abstractSummary = "Tampered summary"), keyRegistry, nowMs))

    // Configure default registry temporarily for PdfReportExporter test, then restore fail-closed empty registry
    try {
      AttestationKeyRegistry.configureDefault(listOf(activeKey))
      val attestedPdf = PdfReportExporter.renderAndInspectPdf(
        review = attestedReview,
        scope = PdfExportScope.SCIENTIFIC_APPRAISAL_REPORT
      )
      assertTrue(attestedPdf.diagnostics.isClean)
      assertFalse(
        "Cryptographically attested PDF should not display unattested client warning",
        attestedPdf.renderedText.contains("CLIENT-GENERATED APPRAISAL — NO SERVER ATTESTATION")
      )
    } finally {
      AttestationKeyRegistry.configureDefault(emptyList())
    }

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

    // 2. Mere SupplementStatus.PRESENT / bare flags / missing sourceDigest CANNOT satisfy DiscrepancyCrossCheckChecklist
    val bareSupplementsNotInspected = DiscrepancyCrossCheckChecklist.fromEvidence(
      InspectionChannel.entries.map { ch ->
        if (ch == InspectionChannel.SUPPLEMENTS) {
          ChannelInspectionEvidence(ch, ChannelInspectionOutcome.NOT_INSPECTED, "", "Supplement present but not inspected", "")
        } else {
          ChannelInspectionEvidence(ch, ChannelInspectionOutcome.RULED_OUT_BY_EVIDENCE, "ART-${ch.name}", "Checked", "f".repeat(64))
        }
      }
    )
    assertFalse(bareSupplementsNotInspected.allChannelsChecked)
    assertTrue(bareSupplementsNotInspected.uncheckedChannels().contains("supplements"))

    // 3. Missing or non-hex sourceDigest MUST fail closed even when all 8 channels report RULED_OUT_BY_EVIDENCE
    val missingDigestChecklist = DiscrepancyCrossCheckChecklist.fromEvidence(
      InspectionChannel.entries.map { ch ->
        ChannelInspectionEvidence(ch, ChannelInspectionOutcome.RULED_OUT_BY_EVIDENCE, "ART-${ch.name}", "Checked", sourceDigest = "")
      }
    )
    assertFalse("Missing 64-hex sourceDigest must fail closed", missingDigestChecklist.allChannelsChecked)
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
  fun documentReadinessEvaluator_rejectsStubMethodsAndResultsSections() {
    val stubPaper = """
      [PAGE 1]
      Methods: absent.
      Results: none.
      References
      1. Placeholder.
    """.trimIndent()
    val assessment = DocumentReadinessEvaluator.assess(
      manuscriptText = stubPaper,
      coverageReport = DocumentCoverageReport.forCompleteText(stubPaper),
      attachedBitmapCount = 0
    )
    assertEquals(DocumentReadiness.INCOMPLETE, assessment.readiness)
    assertFalse("Stub 'Methods: absent.' must not pass methodsPresent", assessment.methodsPresent)
    assertFalse("Stub 'Results: none.' must not pass resultsPresent", assessment.resultsPresent)
    assertFalse(assessment.allowsVerifiedVerdict)
  }

  @Test
  fun spanAwareMultiCandidateEntailment_returnsUnresolvedOnAmbiguousClauseAndResolvesExplicitModel() {
    val multiEstimateClause =
      "In hospitalized adults (N = 400), Drug A vs placebo had adjusted HR 0.72 (95% CI 0.50 to 0.90, p = 0.01) and unadjusted HR 0.80 (95% CI 0.60 to 1.05, p = 0.09)."

    // Claim omitting adjustment status when clause contains two distinct HR estimates -> UNRESOLVED (never false ENTAILED)
    val ambiguousResult = TypedPropositionEntailmentEngine.evaluateEntailment(
      claimText = "In hospitalized adults, Drug A vs placebo showed HR 0.72 (95% CI 0.50 to 0.90).",
      matchedQuote = multiEstimateClause,
      surroundingWindow = multiEstimateClause,
      exactQuoteMatched = true
    )
    assertEquals(
      "Ambiguous multi-estimate clause must return UNRESOLVED instead of guessing: ${ambiguousResult.reason}",
      EntailmentStatus.UNRESOLVED,
      ambiguousResult.status
    )

    // Explicit adjusted claim binds uniquely to the adjusted candidate -> ENTAILED
    val explicitAdjusted = TypedPropositionEntailmentEngine.evaluateEntailment(
      claimText = "In hospitalized adults, Drug A vs placebo showed adjusted HR 0.72 (95% CI 0.50 to 0.90, p = 0.01).",
      matchedQuote = multiEstimateClause,
      surroundingWindow = multiEstimateClause,
      exactQuoteMatched = true
    )
    assertEquals(EntailmentStatus.ENTAILED, explicitAdjusted.status)

    // Explicit adjusted claim quoting the unadjusted number -> NOT_ENTAILED / CONTRADICTED (never ENTAILED)
    val swappedEstimate = TypedPropositionEntailmentEngine.evaluateEntailment(
      claimText = "In hospitalized adults, Drug A vs placebo showed adjusted HR 0.80 (95% CI 0.60 to 1.05, p = 0.09).",
      matchedQuote = multiEstimateClause,
      surroundingWindow = multiEstimateClause,
      exactQuoteMatched = true
    )
    assertNotEquals(EntailmentStatus.ENTAILED, swappedEstimate.status)
  }

  @Test
  fun duplicateSourceQuoteAmbiguity_rejectsUnqualifiedAnchorAndPopulatesImmutableAnchorIdWhenUnique() {
    val repeatedQuote = "Drug A reduced adult mortality by 15% at 12 months (adjusted HR 0.85, 95% CI 0.74 to 0.97)."
    val duplicatedManuscript = """
      [PAGE 1]
      Methods
      $repeatedQuote
      [PAGE 3]
      Results
      $repeatedQuote
      References
      1. Ref.
    """.trimIndent()

    // No page or section specified -> ambiguous duplicate occurrence MUST be flagged and fail VERIFIED adjudication
    val ambiguousCheck = Reviewer2PipelineService.verifyQuoteInManuscript(
      quote = repeatedQuote,
      manuscriptText = duplicatedManuscript,
      claimedPage = 0,
      claimedSection = null
    )
    assertTrue("Repeated quote without page/section must flag isAmbiguousDuplicate", ambiguousCheck.isAmbiguousDuplicate)

    val unanchoredFinding = ReviewFinding(
      id = "DUP-01",
      title = "Ambiguous repeated quote",
      allegation = repeatedQuote,
      severity = "MAJOR",
      status = FindingStatus.VERIFIED,
      supportingEvidence = listOf(
        EvidenceAnchor(
          pageNumber = 0,
          section = null,
          exactQuote = repeatedQuote
        )
      )
    )
    val adjudicatedAmbiguous = Reviewer2PipelineService.adjudicateFindingsAndScores(
      rawFindings = listOf(unanchoredFinding),
      manuscriptText = duplicatedManuscript,
      forensicReport = null,
      methodologyScore = 7,
      significanceScore = 7,
      clarityScore = 7,
      originalityScore = 7,
      mathRigorScore = 7,
      reproducibilityScore = 7,
      rawVerdict = "SOUND_WITH_CAVEATS",
      reviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
      extractionConfidence = 5
    )
    assertNotEquals(
      "Ambiguous duplicate quote must NEVER stay VERIFIED",
      FindingStatus.VERIFIED,
      adjudicatedAmbiguous.adjudicatedFindings.single().status
    )

    // Providing exact page 3 + section Results disambiguates uniquely and stamps immutable SHA-256 anchorId
    val uniqueCheck = Reviewer2PipelineService.verifyQuoteInManuscript(
      quote = repeatedQuote,
      manuscriptText = duplicatedManuscript,
      claimedPage = 3,
      claimedSection = "Results"
    )
    assertEquals(Reviewer2PipelineService.QuoteMatchKind.EXACT, uniqueCheck.matchKind)
    assertFalse(uniqueCheck.isAmbiguousDuplicate)
    assertEquals(3, uniqueCheck.resolvedPage)
    assertTrue("Expected ANC-<16-hex> anchorId, got ${uniqueCheck.anchorId}", uniqueCheck.anchorId.startsWith("ANC-") && uniqueCheck.anchorId.length == 20)
    assertEquals(64, uniqueCheck.exactQuoteSha256.length)
    assertTrue(
      TypedEvidenceAnchor(
        documentId = "doc-1",
        pageNumber = 3,
        section = "Results",
        startOffset = uniqueCheck.startOffset,
        endOffset = uniqueCheck.endOffset,
        exactQuote = repeatedQuote,
        boundingBox = null,
        extractionMethod = "PDFBox-Android",
        sourceChecksum = uniqueCheck.exactQuoteSha256,
        anchorId = uniqueCheck.anchorId,
        documentSha256 = TamperEvidentAuditLog.sha256Hex(duplicatedManuscript),
        exactQuoteSha256 = uniqueCheck.exactQuoteSha256
      ).hasImmutableCoordinateBinding()
    )
  }

  @Test
  fun externalBenchmarkAuditCriteria_failsClosedWithoutBlindedExpertLabeledCorpus() {
    assertFalse("Null criteria must fail closed", RefereeBenchmarkHarness.evaluateExternalCorpusValidation(null))

    val internalOnly = RefereeBenchmarkHarness.evaluateExternalCorpusValidation(
      criteria = ExternalBenchmarkAuditCriteria(
        corpusVersion = "internal-synthetic-v1",
        blindedExpertLabeled = false,
        unseenExternalManuscriptCount = 120,
        cohensKappaInterRater = 0.90,
        falsePositiveRate = 0.01,
        falseNegativeRate = 0.02,
        expectedCalibrationError = 0.03,
        abstentionRate = 0.12,
        minSubgroupPrecision = 0.92,
        minSubgroupRecall = 0.88
      )
    )
    assertFalse("Non-blinded internal fixture suite must fail closed", internalOnly)

    val insufficientN = RefereeBenchmarkHarness.evaluateExternalCorpusValidation(
      criteria = ExternalBenchmarkAuditCriteria(
        corpusVersion = "external-pilot-v1",
        blindedExpertLabeled = true,
        unseenExternalManuscriptCount = 25,
        cohensKappaInterRater = 0.82,
        falsePositiveRate = 0.02,
        falseNegativeRate = 0.04,
        expectedCalibrationError = 0.04,
        abstentionRate = 0.15,
        minSubgroupPrecision = 0.90,
        minSubgroupRecall = 0.85
      )
    )
    assertFalse("External corpus below minimum N=100 must fail closed", insufficientN)

    val qualifiedExternal = RefereeBenchmarkHarness.evaluateExternalCorpusValidation(
      criteria = ExternalBenchmarkAuditCriteria(
        corpusVersion = "blinded-multicenter-2026.1",
        blindedExpertLabeled = true,
        unseenExternalManuscriptCount = 140,
        cohensKappaInterRater = 0.81,
        falsePositiveRate = 0.02,
        falseNegativeRate = 0.05,
        expectedCalibrationError = 0.04,
        abstentionRate = 0.14,
        minSubgroupPrecision = 0.91,
        minSubgroupRecall = 0.86
      )
    )
    assertTrue("Blinded external corpus passing all thresholds should qualify", qualifiedExternal)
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

  @Test
  fun productionKeyringLoader_initializesAtStartupSupportsRotationAndRevocation() {
    val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()
    val rotatedKeyPair = generateEcdsaP256KeyPair()
    val rotatedSpki = Base64.getEncoder().encodeToString(rotatedKeyPair.public.encoded)
    val nowMs = System.currentTimeMillis()
    try {
      AttestationKeyRegistryLoader.resetForTesting()
      val registry = AttestationKeyRegistryLoader.initializeProductionRegistry(
        context = appContext,
        buildConfigPublicKeySpkiB64 = rotatedSpki,
        buildConfigKeyId = "pc-attest-2026-p256-rotated-test",
        buildConfigIssuer = "paper-critic-backend",
        buildConfigRevokedKeyIds = "pc-attest-2026-p256-v1"
      )
      assertTrue("Production keyring should load bundled + override keys", registry.allKeys().size >= 3)
      assertFalse("DEFAULT registry must be non-empty after startup initialization", AttestationKeyRegistry.DEFAULT.isEmpty())
      assertTrue("Bundled revoked key must remain revoked", AttestationKeyRegistry.DEFAULT.isKeyRevoked("paper-critic-backend", "pc-attest-2025-p256-revoked"))
      assertTrue("CSV-revoked v1 key must be marked revoked", AttestationKeyRegistry.DEFAULT.isKeyRevoked("paper-critic-backend", "pc-attest-2026-p256-v1"))
      assertNotNull("Bundled v2 rotation key must be active", AttestationKeyRegistry.DEFAULT.findValidKey("paper-critic-backend", "pc-attest-2026-p256-v2", nowMs))
      assertNotNull("BuildConfig override key must be active", AttestationKeyRegistry.DEFAULT.findValidKey("paper-critic-backend", "pc-attest-2026-p256-rotated-test", nowMs))

      // Runtime revocation must immediately invalidate a previously active key
      AttestationKeyRegistry.applyDefaultRotationAndRevocation(
        rotatedKeys = emptyList(),
        revokedKeyIds = setOf("pc-attest-2026-p256-rotated-test")
      )
      assertTrue(AttestationKeyRegistry.DEFAULT.isKeyRevoked("paper-critic-backend", "pc-attest-2026-p256-rotated-test"))
      assertEquals(null, AttestationKeyRegistry.DEFAULT.findValidKey("paper-critic-backend", "pc-attest-2026-p256-rotated-test", nowMs))
    } finally {
      AttestationKeyRegistryLoader.resetForTesting()
    }
  }

  @Test
  fun expiredAndRevokedAttestations_renderDistinctStatesUiBannersRevalidateActionAndPdfStaleWarnings() {
    val keyPair = generateEcdsaP256KeyPair()
    val spkiBase64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)
    val nowMs = System.currentTimeMillis()
    val issuer = "paper-critic-backend"
    val keyId = "pc-attest-2026-p256-exp-test"
    val ownerUid = "uid-exp-1"
    val analysisId = "ana-exp-1"
    val manuscriptHash = "a".repeat(64)
    val auditCommit = "b".repeat(64)

    val manifest = AnalysisManifest(
      analysisId = analysisId,
      manuscriptSha256 = manuscriptHash,
      replicationCodeSha256 = TamperEvidentAuditLog.sha256Hex(""),
      pdfVisionDigest = "",
      providerRoute = "PaperCriticBackendWorker",
      modelId = "server-referee-v2",
      fallbackHistory = emptyList(),
      promptVersion = "v5-server",
      rulesetVersion = "referee-v5",
      appVersion = "1.0.0",
      startedAtMs = nowMs - 100_000L,
      completedAtMs = nowMs - 90_000L,
      consentDigestAtApproval = "d".repeat(64),
      consentVerified = true
    )
    val baseReview = PaperReview(
      id = "rev_expired_01",
      userId = ownerUid,
      title = "Previously Attested Trial",
      authors = "Smith et al.",
      verdict = "HIGH_CREDIBILITY",
      refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS.name,
      validationStatus = "VERIFIED",
      schemaVersion = 5,
      credibilityScore = 88L,
      auditCommitment = auditCommit,
      analysisManifestJson = manifest.toJson(),
      abstractSummary = "Verified trial summary."
    )
    val narrativeChecksum = ServerAttestation.computeNarrativeChecksum(
      abstractSummary = baseReview.abstractSummary,
      blueTeamVerification = baseReview.blueTeamVerification,
      redTeamCritique = baseReview.redTeamCritique,
      mathAuditReport = baseReview.mathAuditReport,
      editorNote = baseReview.editorNote
    )

    // Cryptographically valid signature, but expiresAtMs is in the past -> EXPIRED_ATTESTATION (NOT generic unattested!)
    val expiredAttestation = signAttestationWithKey(
      ServerAttestation(
        issuer = issuer,
        keyId = keyId,
        ownerUid = ownerUid,
        jobId = "job-exp-1",
        analysisId = analysisId,
        manuscriptSha256 = manuscriptHash,
        replicationCodeSha256 = manifest.replicationCodeSha256,
        pdfVisionDigestSha256 = "",
        auditCommitment = auditCommit,
        findingsChecksum = "",
        narrativeChecksum = narrativeChecksum,
        refereeDecision = RefereeDecision.VERIFIED_NO_MAJOR_CONCERNS.name,
        verdict = "HIGH_CREDIBILITY",
        validationStatus = "VERIFIED",
        schemaVersion = 5,
        attestedAtMs = nowMs - 86_400_000L,
        expiresAtMs = nowMs - 60_000L,
        signatureHex = ""
      ),
      keyPair
    )
    val expiredReview = baseReview.copy(serverAttestationJson = expiredAttestation.toJson())

    val activeKey = AttestationPublicKey(keyId = keyId, issuer = issuer, spkiPublicKeyBase64 = spkiBase64)
    val activeRegistry = AttestationKeyRegistry.fromPublicKeys(listOf(activeKey))
    val revokedRegistry = AttestationKeyRegistry.fromPublicKeys(listOf(activeKey.copy(revoked = true)))

    val expState = ServerAttestation.evaluateVerificationStateForReview(expiredReview, activeRegistry, nowMs)
    assertEquals(AttestationVerificationState.EXPIRED_ATTESTATION, expState.state)
    assertFalse("Expired attestation must not pass active boolean verifyForReview", ServerAttestation.verifyForReview(expiredReview, activeRegistry, nowMs))

    val revState = ServerAttestation.evaluateVerificationStateForReview(expiredReview, revokedRegistry, nowMs)
    assertEquals(AttestationVerificationState.REVOKED_KEY, revState.state)

    var revalidationRequested = false
    try {
      AttestationKeyRegistry.configureDefault(listOf(activeKey))

      // PDF export must stamp distinct EXPIRED stale warning and NEVER "SERVER-ATTESTED (ACTIVE)"
      val expiredPdf = PdfReportExporter.renderAndInspectPdf(
        review = expiredReview,
        scope = PdfExportScope.SCIENTIFIC_APPRAISAL_REPORT
      )
      assertTrue(expiredPdf.diagnostics.isClean)
      assertTrue(
        "Expired PDF must stamp EXPIRED SERVER ATTESTATION — REVALIDATION REQUIRED (STALE)",
        expiredPdf.renderedText.contains("EXPIRED SERVER ATTESTATION — REVALIDATION REQUIRED (STALE)")
      )
      assertFalse(
        "Expired PDF must NOT claim SERVER-ATTESTED (ACTIVE)",
        expiredPdf.renderedText.contains("SERVER-ATTESTED (ACTIVE)")
      )

      // Compose UI must display distinct expired banner + clickable Revalidate on Server button
      composeTestRule.setContent {
        MyApplicationTheme {
          DossierDetailView(
            review = expiredReview,
            followUpState = FollowUpQaState.Idle,
            onBackToAnalyze = {},
            onToggleBookmark = {},
            onSavePersonalNotes = {},
            onDelete = {},
            onAskFollowUp = {},
            onRequestServerRevalidation = { revalidationRequested = true }
          )
        }
      }
      composeTestRule.onNodeWithTag("dossier_expired_attestation_banner").assertIsDisplayed()
      composeTestRule.onNodeWithTag("dossier_revalidate_attestation_button").assertIsDisplayed().performClick()
      assertTrue("Clicking Revalidate on Server button must invoke callback", revalidationRequested)
    } finally {
      AttestationKeyRegistryLoader.resetForTesting()
    }
  }

  @Test
  fun quantitativeChannelEvidence_rejectsSyntheticDigestsAndKeywordOnlyHeuristics() {
    val quote = "Table 1 and Figure 1 summarize OR 1.50 (95% CI 1.10 to 2.05, p = 0.01) in adults."
    val manuscriptWithWeakSupplementAndCasualMentions = """
      Methods
      Randomized trial evaluating Drug A versus placebo in 400 adults over 12 months.
      Results
      $quote
      Supplementary Appendix
      Additional study notes covering recruitment site addresses and investigator disclosures without numerical tables.
      References
      1. Ref.
    """.trimIndent()

    val readiness = DocumentReadinessEvaluator.assess(
      manuscriptText = manuscriptWithWeakSupplementAndCasualMentions,
      coverageReport = DocumentCoverageReport.forCompleteText(manuscriptWithWeakSupplementAndCasualMentions),
      attachedBitmapCount = 0
    )
    assertEquals(SupplementStatus.PRESENT, readiness.supplementStatus)

    val rec = NumericalReconstructionResult(
      checkId = "REC-HEURISTIC-01",
      calculatorName = "CI-Symmetry",
      reportedValue = "OR 1.50 (95% CI 1.10 to 2.05, p = 0.01) in adults",
      recomputedValue = "OR 1.50 (1.08 to 2.08)",
      tolerance = "0.02",
      sourceEvidence = quote,
      pageNumber = 1,
      assumptions = listOf("Normal approximation"),
      status = QuantFindingStatus.FAIL,
      findingType = StatisticalFindingType.ARITHMETIC_ERROR,
      scientificConsequence = "Interval check",
      detail = "Check"
    )
    val statAudit = StatisticalAuditReport(
      subDesign = AuditSubDesign.RCT,
      claims = emptyList(),
      twoByTwoTables = emptyList(),
      metaStudyEffects = emptyList(),
      sampleFlowRecords = emptyList(),
      crossLinks = emptyList(),
      reconstructions = listOf(rec),
      domainFindings = emptyList(),
      unsupportedDisclosures = emptyList()
    )

    // Unrelated imagesSentCount = 2 + casual "Figure 1" / "Table 1" mentions + 40-char non-quantitative supplement
    val (checklist, statuses) = Reviewer2PipelineService.evaluateQuantitativeFindingStatuses(
      manuscriptText = manuscriptWithWeakSupplementAndCasualMentions,
      readiness = readiness,
      statAudit = statAudit,
      extractionConfidence = 5,
      imagesSentCount = 2,
      recomputedVisionManifest = null
    )
    assertFalse("Casual Table 1 mention without structured table data must remain NOT_INSPECTED", checklist.primaryTablesChecked)
    assertFalse("Unrelated image + casual Figure 1 text mention must remain NOT_INSPECTED", checklist.figuresChecked)
    assertFalse("40+ char supplement lacking 'sensitivity analysis'/'alternative model' must remain NOT_INSPECTED", checklist.supplementsChecked)
    assertEquals(QuantitativeFindingStatus.REQUIRES_SOURCE_RECONCILIATION, statuses.single())

    // Synthetic channel_v1 wrapper digest MUST be rejected by isPositiveVerifiedRecord even with coordinates populated
    val docSha = TamperEvidentAuditLog.sha256Hex(manuscriptWithWeakSupplementAndCasualMentions)
    val quoteSha = TamperEvidentAuditLog.sha256Hex(quote)
    val syntheticRecord = ChannelInspectionEvidence(
      channel = InspectionChannel.PRIMARY_TABLES,
      outcome = ChannelInspectionOutcome.RULED_OUT_BY_EVIDENCE,
      artifactRef = "REC#PRIMARY_TABLES",
      summary = "Attempted synthetic digest",
      sourceDigest = TamperEvidentAuditLog.sha256Hex("channel_v1|REC|PRIMARY_TABLES|$quote"),
      documentSha256 = docSha,
      pageNumber = 1,
      section = "Results",
      startOffset = 10,
      endOffset = 10 + quote.length,
      exactQuoteSha256 = quoteSha,
      comparisonBasis = "Synthetic wrapper hash"
    )
    assertFalse("Synthetic channel_v1 wrapper hash MUST fail closed", syntheticRecord.isPositiveVerifiedRecord())

    // Real artifact-bound digest matching exactQuoteSha256 succeeds
    val realBoundRecord = syntheticRecord.copy(sourceDigest = quoteSha)
    assertTrue("Artifact-bound digest matching exactQuoteSha256 should validate", realBoundRecord.isPositiveVerifiedRecord())
  }

  @Test
  fun documentReadinessEvaluator_blocksBareStringVisionBypassWithoutStructuredManifest() {
    val completePaper = """
      [PAGE 1]
      Methods
      Randomized trial enrolling 200 adult patients assigned 1:1 to Drug A or placebo with Cox regression.
      [PAGE 2]
      Results
      Table 1 summarizes primary mortality: HR 0.72 (95% CI 0.56 to 0.92, p = 0.008).
      References
      1. Trial Paper 2026.
    """.trimIndent()
    val fakeMatchingSha = "e".repeat(64)
    val coverage = DocumentCoverageReport(
      totalPages = 2,
      extractedPages = 2,
      totalChars = completePaper.length,
      totalWords = completePaper.split(Regex("\\s+")).size,
      visionPagesAttached = 2,
      visionPageNumbers = listOf(1, 2),
      pdfVisionDigestSha256 = fakeMatchingSha,
      extractionEngine = "PDFBox-Android",
      extractionConfidence = 5
    )

    val bypassAttempt = DocumentReadinessEvaluator.assess(
      manuscriptText = completePaper,
      coverageReport = coverage,
      attachedBitmapCount = 2,
      pdfVisionDigestSha256 = fakeMatchingSha,
      recomputedVisionDigestSha256 = fakeMatchingSha,
      recomputedVisionManifest = null
    )
    assertEquals(DocumentReadiness.INCOMPLETE, bypassAttempt.readiness)
    assertFalse("Bare caller strings without PdfVisionManifestResult MUST fail visionDigestVerified", bypassAttempt.visionDigestVerified)
    assertFalse("Bare caller strings without PdfVisionManifestResult MUST fail visionPagesBound", bypassAttempt.visionPagesBound)
    assertFalse(bypassAttempt.allowsVerifiedVerdict)
  }

  @Test
  fun canonicalConsentPayload_evidenceStates_andVisionVerificationState_enforceHardeningInvariants() {
    // 1. Canonical consent payload matches backend `functions/src/consentVerifier.js` byte-for-byte (including reviewMode)
    val payload = com.example.data.repository.ReviewRepository.buildCanonicalConsentPayload(
      userId = "uid-parity-1",
      uploadId = "up-parity-1",
      manuscriptUploadPath = "users/uid-parity-1/manuscript_uploads/up-parity-1",
      manuscriptSha256 = "A".repeat(64),
      replicationCodeSha256 = "",
      pdfVisionDigestSha256 = "",
      reviewMode = ReviewMode.POST_PUBLICATION_APPRAISAL,
      purpose = "SERVER_REFEREE_ANALYSIS",
      providerRoute = "PaperCriticAutomatedScreeningV3",
      modelId = "automated-screening-engine-v3",
      policyVersion = "privacy-v1",
      termsVersion = "terms-v1",
      approvedAtMs = 1750000000000L
    )
    val expected = listOf(
      "paper_critic_consent_v1",
      "userId=uid-parity-1",
      "uploadId=up-parity-1",
      "manuscriptUploadPath=users/uid-parity-1/manuscript_uploads/up-parity-1",
      "manuscriptSha256=${"a".repeat(64)}",
      "replicationCodeSha256=",
      "pdfVisionDigestSha256=",
      "reviewMode=POST_PUBLICATION_APPRAISAL",
      "purpose=SERVER_REFEREE_ANALYSIS",
      "providerRoute=PaperCriticAutomatedScreeningV3",
      "modelId=automated-screening-engine-v3",
      "policyVersion=privacy-v1",
      "termsVersion=terms-v1",
      "approvedAtMs=1750000000000"
    ).joinToString("\n")
    assertEquals(expected, payload)

    // 1b. Streamed chunk hashing computes exact UTF-8 byte count and SHA-256 across chunk boundaries
    val largeManuscript = "Methods: Randomized trial of 400 adults.\nResults: HR 0.72 (95% CI 0.56 to 0.92, p = 0.01).\n".repeat(900)
    val streamed = com.example.data.repository.ReviewRepository.streamAndHashUtf8Chunks(
      inputStream = java.io.ByteArrayInputStream(largeManuscript.toByteArray(Charsets.UTF_8)),
      maxChunkChars = 16_384
    )
    assertEquals(largeManuscript.toByteArray(Charsets.UTF_8).size, streamed.byteSize)
    assertEquals(TamperEvidentAuditLog.sha256Hex(largeManuscript), streamed.sha256Hex)
    assertTrue("Expected multi-chunk stream for >64KB payload", streamed.chunks.size >= 4)
    assertEquals(largeManuscript, streamed.chunks.joinToString("") { it.payloadUtf8 })

    // 1c. Metadata-only PRIVATE_OBJECT_STORE without verified uploadSessionId/receipt MUST be rejected
    val metadataOnlyReject = runCatching {
      com.example.data.repository.ReviewRepository.buildManuscriptUploadPayload(
        uid = "uid-1",
        uploadId = "up-meta-only",
        storageMode = com.example.data.repository.UploadStorageMode.PRIVATE_OBJECT_STORE,
        declaredManuscriptSha256 = "a".repeat(64),
        privateUploadReceipt = null
      )
    }
    assertTrue("PRIVATE_OBJECT_STORE without real PrivateArtifactUploadReceipt must fail", metadataOnlyReject.isFailure)

    // 1d. CLINICAL_EVIDENCE_APPRAISAL consent without CLINICAL_EVIDENCE_SCREENING + clinical-privacy-v1 MUST be rejected
    val dummyUploadRef = com.example.data.repository.ManuscriptUploadRef(
      userId = "uid-1",
      uploadId = "up-1",
      uploadPath = "users/uid-1/manuscript_uploads/up-1",
      storageMode = com.example.data.repository.UploadStorageMode.INLINE_BOUNDED,
      manuscriptSha256 = "a".repeat(64),
      replicationCodeSha256 = "",
      pdfVisionDigestSha256 = ""
    )
    val clinicalBypassReject = runCatching {
      com.example.data.repository.ReviewRepository.buildConsentRecordPayload(
        uid = "uid-1",
        consentId = "c-1",
        uploadRef = dummyUploadRef,
        reviewMode = ReviewMode.CLINICAL_EVIDENCE_APPRAISAL,
        purpose = "SERVER_REFEREE_ANALYSIS",
        providerRoute = "PaperCriticAutomatedScreeningV3",
        modelId = "automated-screening-engine-v3",
        policyVersion = "privacy-v1",
        termsVersion = "terms-v1",
        approvedAtMs = 1750000000000L,
        approvedAt = com.google.firebase.Timestamp(1750000000L, 0)
      )
    }
    assertTrue("CLINICAL_EVIDENCE_APPRAISAL without clinical consent policy must fail", clinicalBypassReject.isFailure)

    // 2. FindingEvidenceState blocks EXPERT_VERIFIED for automated screening and round-trips cleanly
    assertFalse(com.example.data.model.FindingEvidenceState.EXPERT_VERIFIED.allowedForAutomatedScreening)
    assertTrue(com.example.data.model.FindingEvidenceState.ARITHMETIC_RECONSTRUCTED.allowedForAutomatedScreening)
    assertTrue(com.example.data.model.FindingEvidenceState.RULE_SCREENED.allowedForAutomatedScreening)
    assertTrue(com.example.data.model.FindingEvidenceState.SOURCE_LOCATED.allowedForAutomatedScreening)
    assertTrue(com.example.data.model.FindingEvidenceState.UNVERIFIED.allowedForAutomatedScreening)

    val finding = ReviewFinding(
      id = "EV-01",
      title = "Arithmetic check",
      allegation = "CI bounds checked",
      severity = "MINOR",
      status = FindingStatus.PARTIALLY_SUPPORTED,
      evidenceState = com.example.data.model.FindingEvidenceState.ARITHMETIC_RECONSTRUCTED.name
    )
    val encoded = com.example.data.model.ReviewFindingCodec.encode(listOf(finding))
    val decoded = com.example.data.model.ReviewFindingCodec.decode(encoded)
    assertEquals(1, decoded.size)
    assertEquals(com.example.data.model.FindingEvidenceState.ARITHMETIC_RECONSTRUCTED.name, decoded.single().evidenceState)

    // 3. PdfVisionVerificationState fail-closed JSON decoding
    val omittedVision = DocumentReadinessAssessment.fromJson("""{"readiness":"READY"}""")
    assertNotNull(omittedVision)
    assertEquals(com.example.data.ai.referee.PdfVisionVerificationState.NOT_SUPPLIED, omittedVision!!.visionVerificationState)
    assertFalse(omittedVision.visionDigestVerified)
    assertFalse(omittedVision.allowsVerifiedVerdict)
  }
}

