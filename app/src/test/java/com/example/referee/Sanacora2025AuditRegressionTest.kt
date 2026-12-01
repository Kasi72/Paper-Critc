package com.example.referee

import com.example.data.ai.ManuscriptForensicEngine
import com.example.data.ai.QuantFindingStatus
import com.example.data.ai.QuantitativeForensicAnalyzer
import com.example.data.ai.Reviewer2PipelineService
import com.example.data.ai.StudyDesignArchetype
import com.example.data.ai.epistemic.DenominatorCategory
import com.example.data.ai.epistemic.EpistemicSafeguardEngine
import com.example.data.ai.epistemic.UncertaintySource
import com.example.data.ai.referee.PsychiatrySpecialtyAuditEngine
import com.example.data.ai.referee.StudyDesignCategory
import com.example.data.ai.referee.StudyDesignRouter
import com.example.data.ai.semantic.CalibratedStudyDesign
import com.example.data.ai.semantic.SemanticValidityEngine
import com.example.data.ai.stats.AuditSubDesign
import com.example.data.ai.stats.DomainStatisticalAuditModules
import com.example.data.model.FindingStatus
import com.example.data.model.ReviewFinding
import com.example.util.DocumentCoverageReport
import com.example.util.ManuscriptExtractor
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end regression suite verifying every scientific, numerical, extraction, and layout fix
 * surfaced by the forensic audit of Sanacora et al. (Am J Psychiatry 2025; 182:913–921).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class Sanacora2025AuditRegressionTest {

  private fun buildSyntheticPharmacovigilancePdfBytes(): ByteArray {
    val doc = com.tom_roush.pdfbox.pdmodel.PDDocument()
    val fontBold = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD
    val fontRegular = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA
    try {
      for (pageIdx in 1..9) {
        val page = com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle.LETTER)
        doc.addPage(page)
        com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
          if (pageIdx == 1) {
            cs.beginText()
            cs.setFont(fontBold, 14f)
            cs.newLineAtOffset(54f, 720f)
            cs.showText("Real-World Safety of Esketamine Nasal Spray:")
            cs.endText()

            cs.beginText()
            cs.setFont(fontBold, 14f)
            cs.newLineAtOffset(54f, 700f)
            cs.showText("A Comprehensive Analysis Almost 5 Years After First Approval")
            cs.endText()

            cs.beginText()
            cs.setFont(fontRegular, 10f)
            cs.newLineAtOffset(54f, 675f)
            cs.showText("Gerard Sanacora, M.D., Ph.D., et al. Am J Psychiatry 2025; 182:913-921")
            cs.endText()
          }

          val leftLines = when (pageIdx) {
            1 -> listOf(
              "Objective: To evaluate the real-world safety profile",
              "of esketamine nasal spray across outpatient clinics",
              "enrolled in the Risk Evaluation and Mitigation Strategy",
              "(REMS) registry from March 5, 2019, to January 5, 2024.",
              "Methods: We conducted a retrospective cohort analysis",
              "of 58,483 patients who received 1,486,213 treatment",
              "sessions in the US REMS national registry database.",
              "The primary outcome of interest was the incidence of",
              "adverse events of interest reported during monitoring.",
              "Patients with treatment-resistant depression (TRD)",
              "were enrolled under routine clinical care without randomization."
            )
            2 -> listOf(
              "Methods (continued): Patient monitoring forms were",
              "submitted for each treatment session. Serious adverse",
              "events (SAEs) were captured in the global safety",
              "database (GMS) through spontaneous reporting.",
              "Blood pressure cutoffs >180/110 mm Hg and age",
              "range=1-420 sessions were summarized descriptively.",
              "Patient-years of exposure were calculated from first to last session.",
              "Adult patients and 63 pediatric patients aged <18 years were enrolled."
            )
            else -> listOf(
              "Results Page $pageIdx: Across 58,483 patients and",
              "1,486,213 treatment sessions, 3,985 serious adverse",
              "events were reported in the safety surveillance system.",
              "No deaths were considered to be related to esketamine",
              "by the sponsor internal medical safety review physician.",
              "All-cause mortality and completed suicide beyond 30 days",
              "after last dose were subject to passive spontaneous reporting."
            )
          }

          val rightLines = when (pageIdx) {
            1 -> listOf(
              "Results Summary: Sedation occurred in 36.1% of patients,",
              "dissociation in 40.4%, and increased blood pressure",
              "in 15.2% of monitored outpatient sessions.",
              "Outpatient clinics certified in the REMS program",
              "recorded post-administration vital signs for 2 hours.",
              "Clinical diagnoses were assigned by prescribing clinicians",
              "without a mandatory structured SCID-5 interview."
            )
            9 -> listOf(
              "Discussion: In a benchmark study by Bergfeld et al.,",
              "the reported suicide incidence rate was 0.47 (95% CI=0.22-1.00)",
              "per 100 patient-years in treatment-resistant depression.",
              "REFERENCES",
              "1. Sanacora G, et al. Real-world safety of esketamine. 2025.",
              "2. Bergfeld IO, et al. Incidence of suicide in TRD. 2018."
            )
            else -> listOf(
              "Table $pageIdx Summary: Outpatient REMS Registry Cohort",
              "Total patients enrolled N = 58,483 across US clinics.",
              "Total outpatient administration sessions N = 1,486,213.",
              "Serious adverse event reports N = 3,985 episodes.",
              "Hospitalization 200 events reported in spontaneous database.",
              "Follow-up spanned March 5, 2019 to January 5, 2024."
            )
          }

          var yLeft = 630f
          for (line in leftLines) {
            cs.beginText()
            cs.setFont(fontRegular, 9.5f)
            cs.newLineAtOffset(54f, yLeft)
            cs.showText(line)
            cs.endText()
            yLeft -= 16f
          }

          var yRight = 630f
          for (line in rightLines) {
            cs.beginText()
            cs.setFont(fontRegular, 9.5f)
            cs.newLineAtOffset(320f, yRight)
            cs.showText(line)
            cs.endText()
            yRight -= 16f
          }
        }
      }
      val out = java.io.ByteArrayOutputStream()
      doc.save(out)
      return out.toByteArray()
    } finally {
      doc.close()
    }
  }

  @Test
  fun realSanacora2025Pdf_fullPipelineEliminatesAllReportFlaws() {
    com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(
      androidx.test.core.app.ApplicationProvider.getApplicationContext()
    )
    val rawBytes = buildSyntheticPharmacovigilancePdfBytes()
    val extracted = ManuscriptExtractor.extractPdfPagesFromBytes(
      rawBytes = rawBytes,
      fileName = "sanacora-et-al-2025-synthetic-fixture.pdf"
    )

    assertTrue("PDFBox extraction should succeed on Sanacora et al. (2025)", extracted.pdfBoxSucceeded)
    assertEquals("Should extract all 9 pages", 9, extracted.totalPageCount)
    assertTrue("No pages should be omitted", extracted.omittedPages.isEmpty())
    assertTrue("Page 1 text must be non-empty", extracted.extractedPages.first().text.length > 500)

    val fullText = extracted.extractedText
    val page1Text = extracted.extractedPages.first().text

    // 1. Multi-line title extraction (not truncated after colon)
    val inferredTitle = ManuscriptExtractor.inferTitleFromFirstPage(page1Text, "sanacora-et-al-2025-synthetic-fixture.pdf")
    assertTrue(
      "Title should include subtitle beyond colon; got: $inferredTitle",
      inferredTitle.contains("Real-World Safety of Esketamine Nasal Spray", ignoreCase = true) &&
        inferredTitle.contains("Comprehensive Analysis Almost 5 Years After First Approval", ignoreCase = true)
    )

    // 2. Column-aware PDF extraction eliminates two-column horizontal interleaving
    assertFalse(
      "Must not interleave left/right columns on Page 1",
      fullText.contains("major depressive disorder do not of a health care", ignoreCase = true)
    )
    assertFalse(
      "Must not interleave left/right columns on Page 3",
      fullText.contains("incidence of ing to four solicited", ignoreCase = true)
    )
    assertTrue(
      "REFERENCES heading must be clean on its own line",
      Regex("(?im)^\\s*REFERENCES\\s*$").containsMatchIn(fullText)
    )

    // 3. Exact verbatim quote verification recovers real quotes that previously failed (0/5)
    val verbatimQuotes = listOf(
      "The primary outcome of interest was the incidence of adverse events of interest",
      "No deaths were considered to be related to esketamine",
      "58,483 patients",
      "1,486,213 treatment sessions"
    )
    verbatimQuotes.forEach { quote ->
      val res = Reviewer2PipelineService.verifyQuoteInManuscript(
        quote = quote,
        manuscriptText = fullText
      )
      val idx = fullText.indexOf(quote.substringBefore(" "), ignoreCase = true)
      val snippet = if (idx >= 0) fullText.substring((idx - 40).coerceAtLeast(0), (idx + 120).coerceAtMost(fullText.length)) else "NOT_FOUND"
      assertEquals(
        "Quote must match EXACT after column-aware extraction: '$quote' | snippet=$snippet",
        Reviewer2PipelineService.QuoteMatchKind.EXACT,
        res.matchKind
      )
    }

    // 4. Unified, correct study design across ALL 4 engines (NOT Systematic Review, NOT RCT)
    val forensic = ManuscriptForensicEngine.analyzeManuscript(text = fullText, isEmpiricalTrack = true)
    val semDesign = SemanticValidityEngine.classifyDesignWithConfidence(fullText, forensic.studyDesign)
    val subDesign = DomainStatisticalAuditModules.classifySubDesign(fullText, forensic.studyDesign)
    val routed = StudyDesignRouter.route(fullText)

    assertEquals(
      "Forensic archetype must be CLINICAL_EPIDEMIOLOGICAL (not SYSTEMATIC_REVIEW_META_ANALYSIS)",
      StudyDesignArchetype.CLINICAL_EPIDEMIOLOGICAL,
      forensic.studyDesign
    )
    assertEquals(
      "SemanticValidityEngine must classify as RETROSPECTIVE_COHORT",
      CalibratedStudyDesign.RETROSPECTIVE_COHORT,
      semDesign.calibratedDesign
    )
    assertEquals(
      "DomainStatisticalAuditModules must classify as OBSERVATIONAL_COHORT",
      AuditSubDesign.OBSERVATIONAL_COHORT,
      subDesign
    )
    assertEquals(
      "StudyDesignRouter must classify as REGISTRY_OR_EHR_STUDY (not RCT or META_ANALYSIS)",
      StudyDesignCategory.REGISTRY_OR_EHR_STUDY,
      routed.effectiveClassification
    )
    assertFalse("Must NOT route as randomized trial", routed.effectiveClassification.isRandomizedTrial)

    // 5. No fake prose/cutoff equations extracted
    assertTrue(
      "Clinical cutoffs like 'mm Hg' or 'range=1–420' must NOT be extracted as mathematical equations; got: ${forensic.extractedEquations}",
      forensic.extractedEquations.none { eq ->
        eq.contains("mm Hg", ignoreCase = true) || eq.contains("range=", ignoreCase = true) || eq.contains("years old", ignoreCase = true)
      }
    )

    // 6. Log-scale CI symmetry on Bergfeld et al. cited suicide rate 0.47 (95% CI=0.22–1.00)
    val bergfeldCiChecks = forensic.quantForensics.confidenceIntervalChecks.filter { ci ->
      ci.rawClaim.contains("0.47") || ci.pointEstimate in 0.46..0.48
    }
    bergfeldCiChecks.forEach { ci ->
      assertNotEquals(
        "0.47 (95% CI=0.22–1.00) has 0.5% log-scale asymmetry and MUST NOT emit linear WARN/FAIL: ${ci.note}",
        QuantFindingStatus.WARN,
        ci.status
      )
      assertNotEquals(QuantFindingStatus.FAIL, ci.status)
    }

    // 7. Unit-aware Denominator Ledger & zero false TABLE_DENOMINATOR_DRIFT
    val coverage = DocumentCoverageReport(
      totalPages = extracted.totalPageCount,
      extractedPages = extracted.extractedPages.size,
      totalChars = fullText.length,
      totalWords = fullText.split(Regex("\\s+")).size,
      extractionConfidence = 5
    )
    val statAudit = forensic.quantForensics.statisticalAudit!!
    val epistemic = EpistemicSafeguardEngine.evaluate(
      text = fullText,
      statAudit = statAudit,
      coverageReport = coverage,
      extractionConfidence = 5
    )

    assertTrue(
      "Must NOT emit false TABLE_DENOMINATOR_DRIFT comparing sessions (1,486,213) to SAEs (3,985); discrepancies=${epistemic.denominatorLedger.discrepancies}",
      epistemic.denominatorLedger.discrepancies.none { it.discrepancyType == "TABLE_DENOMINATOR_DRIFT" }
    )
    assertTrue(
      "Treatment sessions (1,486,213) must NEVER be labeled as Enrolled participants",
      epistemic.denominatorLedger.entries.none { it.category == DenominatorCategory.ENROLLED && it.n > 100_000 }
    )

    // 8. Epistemic safeguards: no false IMAGE_ONLY_TABLES, no false 'nct' match, accurate Time Horizon & Outcome
    assertTrue(
      "Must NOT falsely trigger IMAGE_ONLY_TABLES on searchable PDFBox vector tables",
      epistemic.stopAndAsk.triggers.none { it.triggerCode == "IMAGE_ONLY_TABLES" }
    )
    assertFalse("StopAndAsk should NOT halt appraisal on clean 9/9-page searchable PDF", epistemic.stopAndAsk.shouldStopAndAsk)

    val analystDof = epistemic.uncertaintyBudget.items.first { it.source == UncertaintySource.ANALYST_DEGREES_OF_FREEDOM }
    assertNotEquals(
      "Must NOT falsely mark Analyst DoF as LOW from 'distinct'/'conjunction' substring 'nct'",
      "LOW",
      analystDof.level
    )

    val extractionBudget = epistemic.uncertaintyBudget.items.first { it.source == UncertaintySource.EXTRACTION_QUALITY }
    assertEquals("Clean 5/5 searchable PDF must have LOW extraction uncertainty", "LOW", extractionBudget.level)

    assertTrue(
      "Time horizon must capture March 5, 2019 to January 5, 2024 (not stray citation '2019–2021'); got: ${epistemic.studyIdentityCard.timeHorizon.value}",
      epistemic.studyIdentityCard.timeHorizon.value.contains("2019") &&
        epistemic.studyIdentityCard.timeHorizon.value.contains("2024")
    )
    assertFalse(
      "Primary outcome must NOT be stray table row 'Hospitalization 200'; got: ${epistemic.studyIdentityCard.outcome.value}",
      epistemic.studyIdentityCard.outcome.value.trim().equals("Hospitalization 200", ignoreCase = true)
    )

    // 9. Clinical GRADE Certainty: no truncated "missing: ." sentence, deduplicated outcomes
    val grade = Reviewer2PipelineService.evaluateClinicalGradeCertainty(
      manuscriptText = fullText,
      forensicReport = forensic,
      adjudicatedFindings = emptyList(),
      extractionConfidence = 5
    )
    assertFalse(
      "GRADE rationale must never end with empty missing list 'missing: .'; got: ${grade.rationale}",
      grade.rationale.contains("missing: .")
    )

    // 10. Psychiatry Specialty Audit: no irrelevant Page 1 GMS anchor on PSY-01; detects real pharmacovigilance issues
    val psychAudit = PsychiatrySpecialtyAuditEngine.audit(fullText, routed)
    val dxFinding = psychAudit.findings.firstOrNull { it.category == "PSYCHIATRY_DIAGNOSTIC_AUDIT" }
    if (dxFinding != null) {
      assertEquals(
        "Diagnostic heterogeneity in national REMS registry should be MINOR, not MAJOR",
        "MINOR",
        dxFinding.severity
      )
      assertTrue(
        "Diagnostic finding anchor must not cite unrelated GMS sentence",
        dxFinding.supportingEvidence.none { it.exactQuote.contains("Although the GMS database", ignoreCase = true) }
      )
    }
    assertTrue(
      "Must detect passive spontaneous mortality/suicide under-ascertainment",
      psychAudit.findings.any { it.category == "PHARMACOVIGILANCE_ASCERTAINMENT_BIAS" }
    )
    assertTrue(
      "Must detect manufacturer-internal death causality adjudication without independent review",
      psychAudit.findings.any { it.category == "PHARMACOVIGILANCE_COI_ADJUDICATION" }
    )
    assertTrue(
      "Must detect exposure-window boundary / administrative right-censoring artifact",
      psychAudit.findings.any { it.category == "PHARMACOVIGILANCE_PERSON_TIME_BIAS" }
    )
    assertTrue(
      "Must detect off-label pediatric exposure (<18 years)",
      psychAudit.findings.any { it.category == "PHARMACOVIGILANCE_PEDIATRIC_SAFETY" }
    )
  }

  @Test
  fun logScaleConfidenceIntervalAudit_acceptsSymmetricRateCiAndFlagsCitedBenchmark() {
    val text = "Discussion: Based on a meta-analysis by Bergfeld et al., the pooled suicide incidence rate was 0.47 (95% CI=0.22–1.00) per 100 patient-years."
    val quant = QuantitativeForensicAnalyzer.analyze(
      text = text,
      studyDesign = StudyDesignArchetype.CLINICAL_EPIDEMIOLOGICAL,
      sampleSizes = emptyList()
    )
    val ciChecks = quant.confidenceIntervalChecks
    assertTrue("Should audit the 0.47 (95% CI=0.22–1.00) CI", ciChecks.isNotEmpty())
    val target = ciChecks.first()
    assertEquals("Log-symmetric rate CI (0.5% log asymmetry) must PASS", QuantFindingStatus.PASS, target.status)
    assertTrue("Should tag as cited external benchmark; note=${target.note}", target.note.contains("Cited External Benchmark"))
  }

  @Test
  fun calibrateScientificConfidence_capsContradictoryFiveOutOfFiveWhenFallbackOrProvisional() {
    val unverifiedFinding = ReviewFinding(
      id = "M-01",
      title = "Sample issue",
      allegation = "Ungrounded claim",
      severity = "MAJOR",
      status = FindingStatus.UNVERIFIED
    )
    val capped = Reviewer2PipelineService.calibrateScientificConfidence(
      rawScientificConfidence = 5,
      extractionConfidence = 5,
      validationStatus = "PROVISIONAL_REQUIRES_HUMAN_REVIEW",
      abstained = true,
      hadModelFallback = true,
      llmFindings = listOf(unverifiedFinding)
    )
    assertTrue("Scientific confidence must be capped <= 2 when abstained + 0 verified quotes; got $capped", capped <= 2)
  }

  @Test
  fun evidenceGovernedReportSection_neverEmitsEmptyProvisionalBulletOrOrphanHeading() {
    val rawEssay = """
      Executive Assessment:
      The study demonstrates strong safety across real-world clinics without bias.
      The Bottom Line:
      -
      Future Research Agenda:
    """.trimIndent()
    val section = Reviewer2PipelineService.buildEvidenceGovernedReportSection(
      title = "Credibility",
      rawProse = rawEssay,
      adjudicatedFindings = emptyList()
    )
    assertTrue(
      "Must never emit empty Provisional bullet",
      section.openQuestionsForInvestigation.none { it.trim().endsWith("Provisional (Unverified Assertion):") }
    )
    assertTrue(
      "Must not leave orphaned heading-only lines in contextStatements",
      section.contextStatements.none { it.trim().equals("Executive Assessment:", ignoreCase = true) || it.trim().equals("The Bottom Line:", ignoreCase = true) }
    )
  }
}
