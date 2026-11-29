package com.example.referee

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import com.example.data.ai.referee.Amstar2GradeFrameworkAdapter
import com.example.data.ai.referee.BoundedMedicalAuditorOrchestrator
import com.example.data.ai.referee.ClinicalApplicabilityCategory
import com.example.data.ai.referee.CodeReproducibilityEvaluator
import com.example.data.ai.referee.CodeReproducibilityState
import com.example.data.ai.referee.DsmIcdLicensingComplianceGuard
import com.example.data.ai.referee.EngineManifest
import com.example.data.ai.referee.EquatorGuidelineRegistry
import com.example.data.ai.referee.ExpertReviewerCredential
import com.example.data.ai.referee.FindingHumanApprovalRecord
import com.example.data.ai.referee.HumanAdjudicationWorkflowEngine
import com.example.data.ai.referee.PropositionStatus
import com.example.data.ai.referee.PsychiatrySpecialtyAuditEngine
import com.example.data.ai.referee.Quadas2FrameworkAdapter
import com.example.data.ai.referee.ReleaseGateLevel
import com.example.data.ai.referee.ReleaseGateStatus
import com.example.data.ai.referee.RestrictedConclusionClaimType
import com.example.data.ai.referee.RiskOfBiasDomain
import com.example.data.ai.referee.RiskOfBiasJudgment
import com.example.data.ai.referee.RoB2FrameworkAdapter
import com.example.data.ai.referee.RobinsIFrameworkAdapter
import com.example.data.ai.referee.StudyDesignCategory
import com.example.data.ai.referee.StudyDesignRouter
import com.example.data.ai.stats.IndependentBiostatisticalCalculators
import com.example.data.ai.stats.StatisticalMethodValidationMatrix
import com.example.data.ai.stats.StatisticalReconstructionOutcome
import com.example.data.ai.stats.TypedStatisticalExtractionAndReconstructionEngine
import com.example.data.model.EvidenceAnchor
import com.example.data.model.FindingEvidenceState
import com.example.data.model.FindingStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import com.example.data.model.ReviewFindingCodec
import com.example.data.model.ScoreStatus
import com.example.ui.screens.DossierDetailView
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.FollowUpQaState
import com.example.util.PdfExportScope
import com.example.util.PdfReportExporter
import java.io.File
import org.json.JSONObject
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

/**
 * Comprehensive unit, psychiatry domain, statistical reconstruction, governance, and property-based
 * test suite validating Sections 4 through 16 of the Paper Critic Master Development & Validation Plan
 * and all P0/P1 requirements from the Gemini Implementation Review.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MedicalPsychiatryAuditorPlanTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val dummySha = "a".repeat(64)

    // =========================================================================================
    // SECTION 4 & 5: Validation Scope Policy, 28-Category Multi-Label Router & EQUATOR Registry
    // =========================================================================================

    @Test
    fun `Section 4 and 5 - all 28 study design categories have valid EQUATOR guidelines and validation stages`() {
        assertEquals(28, StudyDesignCategory.entries.size)
        for (category in StudyDesignCategory.entries) {
            val guidelines = EquatorGuidelineRegistry.guidelinesFor(
                primary = category,
                alternatives = emptyList(),
                isPsychiatryFocused = true,
                isPsychotherapyFocused = false
            )
            assertTrue("Category $category must map to at least 1 EQUATOR guideline", guidelines.isNotEmpty())
            val stage = category.defaultScopeStage
            assertTrue(stage.definedCapabilities.isNotEmpty())
            assertTrue(stage.definedExclusions.isNotEmpty())
            assertTrue(stage.definedAbstentionConditions.isNotEmpty())
            assertTrue(stage.requiredExpertReviewers.isNotEmpty())
        }
    }

    @Test
    fun `Section 5 - StudyDesignRouter supports multi-label mixed designs, low-confidence abstention, and user override`() {
        val mixedMethodText = """
            Title: Randomized Controlled Trial and Embedded Diagnostic Accuracy Validation of a Digital PHQ-9 Screener with Manualized CBT
            Methods: In Phase 1, we conducted a randomized controlled trial comparing 16 sessions of manualized CBT against waitlist control.
            In Phase 2, we evaluated sensitivity, specificity, and ROC curve AUC against a reference standard structured clinical interview.
            Therapist fidelity was monitored weekly.
            Results: PHQ-9 scores decreased in the CBT arm.
        """.trimIndent()
        val route1 = StudyDesignRouter.route(mixedMethodText, dummySha)
        assertEquals(StudyDesignCategory.PARALLEL_RANDOMIZED_TRIAL, route1.primaryClassification)
        assertTrue("Multi-label router must detect >= 2 designs for mixed RCT + diagnostic validation", route1.detectedDesigns.size >= 2)
        assertTrue(route1.isMultiLabelMixedDesign)
        assertFalse(route1.designUncertaintyAbstention)
        assertTrue(route1.isPsychiatryFocused)
        assertTrue(route1.isPsychotherapyFocused)
        assertTrue(route1.selectedReportingGuidelines.any { it.code == "CONSORT-SPI" })
        assertTrue(route1.selectedReportingGuidelines.any { it.code == "COSMIN" })
        assertTrue(route1.supportingEvidence.isNotEmpty())

        // Low-confidence ambiguous text -> must trigger DESIGN_UNCERTAIN_ABSTAIN
        val vagueText = "Brief commentary note on hospital administrative scheduling without methodology or patient data."
        val uncertainRoute = StudyDesignRouter.route(vagueText, dummySha)
        assertTrue("Ambiguous/unclassified text must trigger designUncertaintyAbstention", uncertainRoute.designUncertaintyAbstention)
        assertTrue(uncertainRoute.abstentionReason?.startsWith("DESIGN_UNCERTAIN_ABSTAIN:") == true)

        // User override clears uncertainty abstention and binds overridden design
        val overridden = StudyDesignRouter.route(
            manuscriptText = vagueText,
            documentSha256 = dummySha,
            userOverride = StudyDesignCategory.DIAGNOSTIC_ACCURACY_STUDY
        )
        assertEquals(StudyDesignCategory.DIAGNOSTIC_ACCURACY_STUDY, overridden.effectiveClassification)
        assertEquals(StudyDesignCategory.DIAGNOSTIC_ACCURACY_STUDY, overridden.userOverrideClassification)
        assertFalse(overridden.designUncertaintyAbstention)
        assertTrue(overridden.selectedReportingGuidelines.any { it.code == "STARD-2015" })
    }

    // =========================================================================================
    // SECTION 6: Expanded Evidence-State System & Backward-Compatible Finding Codec
    // =========================================================================================

    @Test
    fun `Section 6 - expanded evidence states block HUMAN_CONFIRMED and EXPERT_VERIFIED from automated screening`() {
        val automatedAllowed = FindingEvidenceState.entries.filter { it.allowedForAutomatedScreening }.toSet()
        assertTrue(automatedAllowed.contains(FindingEvidenceState.SOURCE_LOCATED))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.DATA_EXTRACTED))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.ARITHMETIC_RECONSTRUCTED))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.STATISTICALLY_CONSISTENT))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.RULE_SCREENED))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.POTENTIAL_BIAS))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.CLINICALLY_RELEVANT_CONCERN))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.INDETERMINATE))
        assertTrue(automatedAllowed.contains(FindingEvidenceState.UNVERIFIED))

        assertFalse(FindingEvidenceState.HUMAN_CONFIRMED.allowedForAutomatedScreening)
        assertFalse(FindingEvidenceState.EXPERT_VERIFIED.allowedForAutomatedScreening)
    }

    @Test
    fun `Section 6 - ReviewFindingCodec preserves calculationTraceJson, assumptions, uncertainty, and recommendedHumanAction`() {
        val anchor = EvidenceAnchor(
            documentId = "doc-1",
            anchorId = "ANC-test1234567890",
            pageNumber = 2,
            section = "RESULTS",
            startOffset = 10,
            endOffset = 50,
            exactQuote = "Remission occurred in 45/100 vs 30/100 patients.",
            exactQuoteSha256 = dummySha,
            documentSha256 = dummySha
        )
        val finding = ReviewFinding(
            id = "STAT-01",
            title = "2x2 Odds Ratio Reconstructed",
            allegation = "Crude OR reconstructed from 45/100 vs 30/100.",
            severity = "MINOR",
            status = FindingStatus.PARTIALLY_SUPPORTED,
            evidenceState = FindingEvidenceState.STATISTICALLY_CONSISTENT.name,
            supportingEvidence = listOf(anchor),
            category = "STATISTICAL_CONSISTENCY",
            calculationTraceJson = """{"claimId":"CLAIM-01","formula":"OR=(a*d)/(b*c)"}""",
            assumptions = listOf("Unadjusted 2x2 table", "Two-sided alpha=0.05"),
            uncertainty = "Rounding tolerance ±15%",
            recommendedHumanAction = "Confirm covariate adjustment in primary model."
        )
        val encoded = ReviewFindingCodec.encode(listOf(finding))
        val decoded = ReviewFindingCodec.decode(encoded)
        assertEquals(1, decoded.size)
        val roundTrip = decoded.first()
        assertEquals(FindingEvidenceState.STATISTICALLY_CONSISTENT.name, roundTrip.evidenceState)
        assertEquals("STATISTICAL_CONSISTENCY", roundTrip.category)
        assertTrue(roundTrip.calculationTraceJson.contains("OR=(a*d)/(b*c)"))
        assertEquals(2, roundTrip.assumptions.size)
        assertEquals("Rounding tolerance ±15%", roundTrip.uncertainty)
        assertEquals("Confirm covariate adjustment in primary model.", roundTrip.recommendedHumanAction)
    }

    // =========================================================================================
    // SECTION 7: Psychiatry Specialty Audit Engine & DSM-5-TR / ICD-11 Licensing Guard
    // =========================================================================================

    @Test
    fun `Section 7 - Psychiatry audit enforces non-proprietary DSM-5-TR licensing guard and detects phenomenology and safety omissions`() {
        assertEquals("NON_PROPRIETARY_STRUCTURED_METADATA_ONLY_V1", DsmIcdLicensingComplianceGuard.COMPLIANCE_POLICY_ID)
        assertFalse(DsmIcdLicensingComplianceGuard.EMBEDS_PROPRIETARY_DSM_CRITERIA_TEXT)
        assertTrue(DsmIcdLicensingComplianceGuard.PUBLIC_WHO_ICD11_CDDR_CATEGORIES.containsKey("6A70"))
        assertTrue(
            DsmIcdLicensingComplianceGuard.assertZeroProprietaryCriteriaEmbedded(
                "Audited DSM-5-TR framework identifier and WHO ICD-11 code 6A70 using non-proprietary structured metadata."
            )
        )

        val manuscript = """
            Title: Antidepressant Discontinuation and Relapse in Major Depressive Disorder
            Methods: Participants were diagnosed with major depressive disorder using PHQ-9 >= 10 without a structured clinical interview.
            Patients on long-term SSRIs were randomized to placebo after a 3-day rapid taper and evaluated for relapse on the MADRS scale at week 8.
            Results: Relapse occurred in 48/100 vs 22/100 patients (OR = 3.27, 95% CI 1.76 to 6.08, p = 0.0002).
            Adverse events were collected passively via spontaneous open-ended self-report.
        """.trimIndent()

        val routing = StudyDesignRouter.route(manuscript, dummySha)
        val result = PsychiatrySpecialtyAuditEngine.audit(
            manuscriptText = manuscript,
            routingResult = routing,
            documentSha256 = dummySha
        )

        assertTrue(result.isPsychiatryApplicable)
        assertFalse(result.diagnosticAudit.structuredInterviewUsed)
        assertTrue(result.phenomenologyChecks.any {
            it.dimension.contains("Screening result") && it.conflationDetected
        })
        assertTrue(result.phenomenologyChecks.any {
            it.dimension.contains("Relapse vs. psychotropic withdrawal") && it.conflationDetected
        })

        // Section 7.5: Never infer absence of suicidality risk from omission
        assertEquals("OMISSION_CANNOT_INFER_ABSENCE_OF_RISK", result.suicideSafetyAudit.safetyStatus)
        assertTrue(result.suicideSafetyAudit.epistemicDisclosure.contains("NEVER establishes absence of suicidality risk"))
        assertTrue(result.findings.any { it.category == "PSYCHIATRY_DIAGNOSTIC_AUDIT" })
        assertTrue(result.findings.any { it.category == "PSYCHIATRY_PHENOMENOLOGY_AUDIT" })
        assertTrue(result.findings.any { it.category == "PSYCHIATRY_SUICIDE_SAFETY_AUDIT" })
    }

    // =========================================================================================
    // SECTION 8: Typed Statistical Extraction, Method Validation Matrix & Bounded Prototype
    // =========================================================================================

    @Test
    fun `Section 8 - StatisticalMethodValidationMatrix executes all 10 reference test cases and labels engine as BOUNDED_RECONSTRUCTION_PROTOTYPE`() {
        assertEquals(
            "BOUNDED_RECONSTRUCTION_PROTOTYPE",
            TypedStatisticalExtractionAndReconstructionEngine.ENGINE_CLASSIFICATION
        )
        assertEquals(
            "ENGINEERING_VALIDATION_ONLY_NOT_CLINICAL_VALIDATION",
            TypedStatisticalExtractionAndReconstructionEngine.VALIDATION_TIER
        )

        val matrixResults = StatisticalMethodValidationMatrix.executeFullValidationMatrix()
        assertEquals(10, matrixResults.size)
        for (testCase in matrixResults) {
            assertTrue(
                "Statistical validation matrix case ${testCase.methodId} (${testCase.scenarioCategory} - ${testCase.description}) failed: expected ${testCase.expectedOutcome}, got ${testCase.actualOutcome}",
                testCase.passed
            )
        }
    }

    @Test
    fun `Section 8 - IndependentBiostatisticalCalculators accurately reconstruct 2x2 OR, RR, RD, Hedges g, Diagnostic Accuracy, Survival HR, Meta-Analysis, and Bayesian CrI`() {
        // 2x2 table: 40/100 vs 20/100 -> OR = (40*80)/(60*20) = 2.667, RR = 0.40/0.20 = 2.0, RD = 0.200
        val (outcome2x2, trace2x2) = IndependentBiostatisticalCalculators.reconstructTwoByTwo(
            a = 40,
            n1 = 100,
            c = 20,
            n2 = 100,
            reportedMeasure = "OR",
            reportedEstimate = 2.67,
            isAdjustedInText = false,
            hasMultiplicity = false
        )
        assertEquals(StatisticalReconstructionOutcome.CONSISTENT, outcome2x2)
        assertTrue(trace2x2.recomputedValue.contains("2.667"))
        assertTrue(trace2x2.recomputedValue.contains("RD = 0.200"))

        // Standardized mean difference (Cohen's d & Hedges' g)
        val (outcomeSmd, traceSmd) = IndependentBiostatisticalCalculators.reconstructMeanDifferenceAndHedgesG(
            mean1 = 12.0,
            sd1 = 4.0,
            n1 = 50,
            mean2 = 16.0,
            sd2 = 4.0,
            n2 = 50,
            reportedSmdOrG = -1.0
        )
        assertEquals(StatisticalReconstructionOutcome.CONSISTENT, outcomeSmd)
        assertTrue(traceSmd.recomputedValue.contains("Cohen's d = -1.000"))

        // Diagnostic 2x2: TP=80, FN=20 (Sens=0.80), FP=10, TN=90 (Spec=0.90, LR+=8.0)
        val diag = IndependentBiostatisticalCalculators.reconstructDiagnosticMetrics(
            tp = 80,
            fp = 10,
            fn = 20,
            tn = 90
        )
        assertEquals(0.80, diag["sensitivity"] ?: 0.0, 0.001)
        assertEquals(0.90, diag["specificity"] ?: 0.0, 0.001)
        assertEquals(8.0, diag["lrPositive"] ?: 0.0, 0.001)
    }

    @Test
    fun `Section 8_2 and 8_4 - Multi-pass extraction fails closed with INDETERMINATE when prose and table conflict`() {
        val conflictingManuscript = """
            Title: Trial of Ketamine Infusion in Treatment-Resistant Depression
            Methods: Double-blind randomized trial (N = 200).
            Results: For Remission at week 4, patients achieved OR = 2.40 (95% CI 1.40 to 4.10, p = 0.001).
            Table 2 Summary of Outcomes:
            Remission | 45/100 | OR 1.15 (0.72 to 1.84) | p = 0.55
        """.trimIndent()

        val report = TypedStatisticalExtractionAndReconstructionEngine.runMultiPassAudit(
            manuscriptText = conflictingManuscript,
            documentSha256 = dummySha,
            isRandomizedTrial = true
        )

        assertTrue(
            "Cross-pass disagreement between prose OR=2.40 and Table OR=1.15 must be detected",
            report.crossPassDisagreements.isNotEmpty()
        )
        val dis = report.crossPassDisagreements.first()
        assertEquals(StatisticalReconstructionOutcome.INDETERMINATE, dis.resolutionStatus)
        assertTrue(report.findings.any { it.evidenceState == FindingEvidenceState.INDETERMINATE.name })
    }

    @Test
    fun `Section 8 - Property-based invariants for 2x2 reconstruction across synthetic grid`() {
        val sampleCounts = listOf(
            intArrayOf(15, 50, 10, 50),
            intArrayOf(32, 80, 16, 80),
            intArrayOf(45, 120, 30, 120),
            intArrayOf(8, 40, 20, 40)
        )
        for (row in sampleCounts) {
            val a = row[0]
            val n1 = row[1]
            val c = row[2]
            val n2 = row[3]
            val b = n1 - a
            val d = n2 - c
            val orFwd = (a.toDouble() * d.toDouble()) / (b.toDouble() * c.toDouble())
            val orRev = (c.toDouble() * b.toDouble()) / (d.toDouble() * a.toDouble())
            val (outcomeFwd, _) = IndependentBiostatisticalCalculators.reconstructTwoByTwo(
                a = a, n1 = n1, c = c, n2 = n2,
                reportedMeasure = "OR", reportedEstimate = orFwd,
                isAdjustedInText = false, hasMultiplicity = false
            )
            val (outcomeRev, _) = IndependentBiostatisticalCalculators.reconstructTwoByTwo(
                a = c, n1 = n2, c = a, n2 = n1,
                reportedMeasure = "OR", reportedEstimate = orRev,
                isAdjustedInText = false, hasMultiplicity = false
            )
            assertEquals(StatisticalReconstructionOutcome.CONSISTENT, outcomeFwd)
            assertEquals(StatisticalReconstructionOutcome.CONSISTENT, outcomeRev)
            assertEquals("OR(A,B) * OR(B,A) must equal 1.0", 1.0, orFwd * orRev, 1e-6)
        }
    }

    // =========================================================================================
    // SECTION 9–16: Separate RoB Framework Adapters, 7-State Code Enum, Release Gates,
    // Server-Verified Human Adjudication, Explicit Score Semantics & Compatibility Matrix
    // =========================================================================================

    @Test
    fun `Section 9 - Separate Framework-Specific Risk-of-Bias Adapters (RoB 2, ROBINS-I, QUADAS-2, AMSTAR-2) produce framework-native domain structures`() {
        val rctText = "Randomized controlled trial with central randomization and double-blind placebo."
        val rctRoute = StudyDesignRouter.route(rctText, dummySha)
        val rctPsych = PsychiatrySpecialtyAuditEngine.audit(rctText, rctRoute, dummySha)
        val rctStats = TypedStatisticalExtractionAndReconstructionEngine.runMultiPassAudit(rctText, dummySha, isRandomizedTrial = true)
        val rob2 = RoB2FrameworkAdapter.evaluate(rctText, rctPsych, rctStats)
        assertEquals("RoB_2", rob2.frameworkId)
        assertEquals(5, rob2.officialDomains.size)

        val cohortText = "Retrospective cohort study of 1,500 outpatients with propensity score matching."
        val cohortRoute = StudyDesignRouter.route(cohortText, dummySha)
        val cohortPsych = PsychiatrySpecialtyAuditEngine.audit(cohortText, cohortRoute, dummySha)
        val cohortStats = TypedStatisticalExtractionAndReconstructionEngine.runMultiPassAudit(cohortText, dummySha, isRandomizedTrial = false)
        val robins = RobinsIFrameworkAdapter.evaluate(cohortText, cohortPsych, cohortStats)
        assertEquals("ROBINS_I", robins.frameworkId)
        assertEquals(7, robins.officialDomains.size)

        val diagText = "Diagnostic accuracy cross-sectional study evaluating index test sensitivity and specificity against reference standard."
        val diagRoute = StudyDesignRouter.route(diagText, dummySha)
        val diagPsych = PsychiatrySpecialtyAuditEngine.audit(diagText, diagRoute, dummySha)
        val quadas = Quadas2FrameworkAdapter.evaluate(diagText, diagPsych)
        assertEquals("QUADAS_2", quadas.frameworkId)
        assertEquals(4, quadas.officialDomains.size)

        val metaText = "Systematic review and meta-analysis with PROSPERO registration, comprehensive search, and funnel plot."
        val amstar = Amstar2GradeFrameworkAdapter.evaluate(metaText)
        assertEquals("AMSTAR_2_GRADE", amstar.frameworkId)
        assertEquals(4, amstar.officialDomains.size)
    }

    @Test
    fun `Section 9 and 12 - Risk of Bias preserves 15 domains plus frameworkAdapterResult and HumanAdjudicationWorkflow enforces server verification and reviewer independence`() {
        val manuscript = """
            Title: Observational Cohort of Antipsychotic Polypharmacy and Metabolic Syndrome
            Methods: Retrospective cohort of 1,200 outpatients followed for 12 months. Older adults and patients with comorbid substance use were excluded.
            Results: Metabolic events occurred in 60/200 vs 120/1000 patients (OR = 3.14, 95% CI 2.20 to 4.48, p = 0.0001).
        """.trimIndent()

        val dossier = BoundedMedicalAuditorOrchestrator.runFullBoundedAudit(
            manuscriptText = manuscript,
            documentSha256 = dummySha
        )

        // All 15 RoB domains + framework-specific ROBINS-I adapter result must be present
        assertEquals(15, dossier.riskOfBiasProfile.domainAssessments.size)
        assertNotNull(dossier.riskOfBiasProfile.frameworkAdapterResult)
        assertEquals("ROBINS_I", dossier.riskOfBiasProfile.frameworkAdapterResult?.frameworkId)
        val confoundingAssessment = dossier.riskOfBiasProfile.domainAssessments.first {
            it.domain == RiskOfBiasDomain.CONFOUNDING
        }
        assertEquals(RiskOfBiasJudgment.SOME_CONCERNS, confoundingAssessment.judgment)

        // Automated findings must NEVER contain HUMAN_CONFIRMED or EXPERT_VERIFIED
        assertTrue(dossier.allFindings.none {
            it.evidenceState == FindingEvidenceState.HUMAN_CONFIRMED.name ||
                it.evidenceState == FindingEvidenceState.EXPERT_VERIFIED.name
        })

        val firstFinding = dossier.allFindings.first()
        val unqualifiedReviewer = ExpertReviewerCredential(
            reviewerId = "rev-1",
            fullName = "Dr. A",
            specialty = "Board-Certified Psychiatrist",
            qualificationsVerified = true,
            conflictOfInterestDeclared = false,
            hasDisqualifyingConflictOfInterest = false,
            coiDisclosureStatement = ""
        )
        val validReviewer1 = ExpertReviewerCredential(
            reviewerId = "rev-1",
            fullName = "Dr. A",
            specialty = "Board-Certified Psychiatrist",
            qualificationsVerified = true,
            conflictOfInterestDeclared = true,
            hasDisqualifyingConflictOfInterest = false,
            coiDisclosureStatement = "No competing financial or allegiance interests."
        )
        val validReviewer2 = ExpertReviewerCredential(
            reviewerId = "rev-2",
            fullName = "Dr. B",
            specialty = "Clinical Biostatistician",
            qualificationsVerified = true,
            conflictOfInterestDeclared = true,
            hasDisqualifyingConflictOfInterest = false,
            coiDisclosureStatement = "No competing financial interests."
        )
        val rationale = "Independently verified raw 2x2 counts (60/200 vs 120/1000) and observational confounding risk."
        val attestationHash = HumanAdjudicationWorkflowEngine.computeHumanAttestationHash(
            findingId = firstFinding.id,
            primaryReviewerId = validReviewer1.reviewerId,
            secondReviewerId = validReviewer2.reviewerId,
            rationale = rationale,
            approvedAtMs = 1700000000000L,
            revisionVersion = 2,
            priorVersionHash = dummySha
        )

        // 1. Missing COI declaration -> blocked
        val blockedRecordNoCoi = FindingHumanApprovalRecord(
            findingId = firstFinding.id,
            primaryReviewer = unqualifiedReviewer,
            secondReviewer = validReviewer2,
            primaryApproved = true,
            secondApproved = true,
            disagreementResolved = true,
            humanRationale = rationale,
            approvedAtMs = 1700000000000L,
            revisionVersion = 2,
            priorVersionHash = dummySha,
            humanAttestationSha256 = attestationHash,
            serverVerifiedRecord = true,
            manuscriptOwnerUid = "owner-uid-999"
        )
        assertFalse(
            HumanAdjudicationWorkflowEngine.canEmitRestrictedConclusion(
                RestrictedConclusionClaimType.PRACTICE_CHANGING,
                blockedRecordNoCoi,
                requireDoubleReview = true
            )
        )
        assertTrue(HumanAdjudicationWorkflowEngine.applyHumanAdjudication(firstFinding, blockedRecordNoCoi).isFailure)

        // 2. Client-forged (serverVerifiedRecord = false) or self-approval by owner -> blocked
        val clientForgedRecord = blockedRecordNoCoi.copy(
            primaryReviewer = validReviewer1,
            secondReviewer = validReviewer2,
            serverVerifiedRecord = false
        )
        assertFalse(
            HumanAdjudicationWorkflowEngine.canEmitRestrictedConclusion(
                RestrictedConclusionClaimType.PRACTICE_CHANGING,
                clientForgedRecord,
                requireDoubleReview = true
            )
        )
        val selfApprovalRecord = blockedRecordNoCoi.copy(
            primaryReviewer = validReviewer1,
            secondReviewer = validReviewer2,
            serverVerifiedRecord = true,
            manuscriptOwnerUid = "rev-1"
        )
        assertFalse("Manuscript owner cannot self-approve as expert reviewer", selfApprovalRecord.reviewersAreIndependent)
        assertTrue(HumanAdjudicationWorkflowEngine.applyHumanAdjudication(firstFinding, selfApprovalRecord).isFailure)

        // 3. Both independent qualified reviewers with COI declared, serverVerifiedRecord = true, and valid 64-char attestation -> succeeds
        val validDoubleReviewRecord = blockedRecordNoCoi.copy(
            primaryReviewer = validReviewer1,
            secondReviewer = validReviewer2,
            serverVerifiedRecord = true,
            manuscriptOwnerUid = "owner-uid-999"
        )
        assertTrue(validDoubleReviewRecord.reviewersAreIndependent)
        assertTrue(
            HumanAdjudicationWorkflowEngine.canEmitRestrictedConclusion(
                RestrictedConclusionClaimType.PRACTICE_CHANGING,
                validDoubleReviewRecord,
                requireDoubleReview = true
            )
        )
        val promotedResult = HumanAdjudicationWorkflowEngine.applyHumanAdjudication(
            finding = firstFinding,
            approvalRecord = validDoubleReviewRecord,
            requireDoubleReview = true
        )
        assertTrue(promotedResult.isSuccess)
        assertEquals(FindingEvidenceState.HUMAN_CONFIRMED.name, promotedResult.getOrThrow().evidenceState)
    }

    @Test
    fun `Section 13 to 16 - Release Gates, 7-State Code Reproducibility, Signed EngineManifest, and Senior-Clinician Summary`() {
        val manuscript = """
            Title: Escitalopram Augmentation in Adolescents with Generalized Anxiety Disorder
            Methods: Double-blind randomized controlled trial (NCT09876543) in an inpatient university hospital.
            Older adults and patients with comorbid substance use were excluded.
            Primary outcome was HAM-D response at week 8.
            Results: Response occurred in 52/100 vs 34/100 patients (OR = 2.10, 95% CI 1.19 to 3.71, p = 0.011).
            Weight gain and akathisia were monitored systematically using a structured checklist.
        """.trimIndent()

        val dossier = BoundedMedicalAuditorOrchestrator.runFullBoundedAudit(
            manuscriptText = manuscript,
            documentSha256 = dummySha,
            replicationCodeText = "library(stats)\nglm(response ~ arm, family = binomial)"
        )

        // 8-state CodeReproducibilityState check (regex token scan yields CODE_TOKEN_SCREENED, NEVER CODE_STATIC_CHECKED)
        assertEquals(8, CodeReproducibilityState.entries.size)
        assertEquals(CodeReproducibilityState.CODE_TOKEN_SCREENED, dossier.codeReproducibilityState)
        assertEquals(
            CodeReproducibilityState.CODE_NOT_SUPPLIED,
            CodeReproducibilityEvaluator.evaluate("", performStaticParse = false)
        )
        assertEquals(
            CodeReproducibilityState.CODE_BOUND_NOT_EXECUTED,
            CodeReproducibilityEvaluator.evaluate("library(stats)", performStaticParse = false, performTokenScreen = false)
        )
        assertEquals(
            CodeReproducibilityState.CODE_PARSED,
            CodeReproducibilityEvaluator.evaluate("library(stats)", astParserVerified = true, dependencyMetadataVerified = false)
        )
        assertEquals(
            CodeReproducibilityState.CODE_STATIC_CHECKED,
            CodeReproducibilityEvaluator.evaluate("library(stats)", astParserVerified = true, dependencyMetadataVerified = true)
        )

        // Signed EngineManifest check
        assertEquals(64, dossier.engineManifestSha256.length)
        assertEquals(EngineManifest().computeSha256(), dossier.engineManifestSha256)
        assertTrue(dossier.engineManifest.canonicalPayload().contains("paper_critic_engine_manifest_v1"))

        // Honest Release Gate check (Release A = ACTIVE, Release B = BOUNDED_ONLY, Release C = BLOCKED, Release D = BLOCKED, Release E = DISABLED_EXCEPT_INTERNAL_TESTS)
        val gateMap = dossier.governanceReport.releaseGateStatuses
        assertEquals(ReleaseGateStatus.ACTIVE, gateMap[ReleaseGateLevel.RELEASE_A_MEDICAL_READING_ASSISTANT.code])
        assertEquals(ReleaseGateStatus.BOUNDED_ONLY, gateMap[ReleaseGateLevel.RELEASE_B_MEDICAL_AUDIT_ASSISTANT.code])
        assertEquals(ReleaseGateStatus.BLOCKED, gateMap[ReleaseGateLevel.RELEASE_C_VALIDATED_SPECIALTY_AUDIT_ASSISTANT.code])
        assertEquals(ReleaseGateStatus.BLOCKED, gateMap[ReleaseGateLevel.RELEASE_D_HUMAN_ASSISTED_REFEREE_PLATFORM.code])
        assertEquals(
            ReleaseGateStatus.DISABLED_EXCEPT_INTERNAL_TESTS,
            gateMap[ReleaseGateLevel.RELEASE_E_BOUNDED_AUTONOMOUS_AUDITOR.code]
        )

        // Verify all 16 Teaching Mode components are populated
        val teaching = dossier.teachingDossier
        assertTrue(teaching.onePageSummary.isNotBlank())
        assertTrue(teaching.picoOrPecoQuestion.isNotBlank())
        assertTrue(teaching.methodsDiagramAscii.isNotBlank())
        assertTrue(teaching.participantFlowDiagramAscii.isNotBlank())
        assertTrue(teaching.statisticalInterpretation.isNotBlank())
        assertTrue(teaching.majorBiasRisks.isNotEmpty())
        assertTrue(teaching.benefitHarmTable.isNotEmpty())
        assertTrue(teaching.whatThisPaperSupports.isNotEmpty())
        assertTrue(teaching.whatThisPaperDoesNotSupport.isNotEmpty())
        assertTrue(teaching.alternativeInterpretations.isNotEmpty())
        assertTrue(teaching.replicationProposal.isNotBlank())
        assertTrue(teaching.journalClubQuestions.isNotEmpty())
        assertTrue(teaching.psychiatryTeachingPrompts.isNotEmpty())
        assertTrue(teaching.diagnosticReasoningQuestions.isNotEmpty())
        assertTrue(teaching.psychometricInterpretationQuestions.isNotEmpty())
        assertTrue(teaching.clinicalApplicabilityQuestions.isNotEmpty())

        // Verify Senior-Clinician Summary meets Final Success Condition
        val summary = dossier.seniorClinicianSummary
        assertTrue(summary.contains("internally consistent within the stated rounding tolerance"))
        assertTrue(summary.contains("The diagnostic instrument has incomplete validity reporting."))
        assertTrue(summary.contains("Attrition and treatment-adherence handling create a potential risk of bias."))
        assertTrue(summary.contains("Applicability is limited because older adults and patients with significant comorbidity were excluded."))
        assertTrue(summary.contains("The finding is source-anchored and computationally reproducible, but human psychiatric adjudication is required before drawing a practice-changing conclusion."))
        assertEquals(ClinicalApplicabilityCategory.PARTIALLY_APPLICABLE, dossier.clinicalApplicability.category)
    }

    @Test
    fun `Explicit Score Semantics and Old-vs-New Document Compatibility Matrix never synthesize fake 3-to-10 scores for uncalibrated screening reviews`() {
        // 1. New server/client uncalibrated screening document (scoreStatus = SCREENING_SIGNAL, scoreValue = null, compositeScore = null, scores = 0)
        val newScreeningReview = PaperReview(
            id = "rev-new-screening",
            title = "Server Screening Review",
            credibilityScore = 0L,
            verdict = "PROVISIONAL_APPRAISAL",
            methodologyScore = 0,
            significanceScore = 0,
            clarityScore = 0,
            originalityScore = 0,
            mathRigorScore = 0,
            reproducibilityScore = 0,
            scoreStatus = ScoreStatus.SCREENING_SIGNAL.name,
            scoreValue = null,
            compositeScore = null,
            engineManifestSha256 = EngineManifest().computeSha256(),
            codeReproducibilityState = CodeReproducibilityState.CODE_NOT_SUPPLIED.name
        )
        val newRubric = newScreeningReview.toRubric()
        assertFalse("Uncalibrated screening review must NOT be marked isAssessed", newRubric.isAssessed)
        assertEquals(ScoreStatus.SCREENING_SIGNAL.name, newRubric.scoreStatus)
        assertNull("Uncalibrated screening review must have scoreValue == null", newRubric.scoreValue)
        assertNull("Uncalibrated screening review must have compositeScore == null", newRubric.compositeScore)
        assertEquals(0, newRubric.overallCredibilityScore)
        assertTrue(
            "Uncalibrated screening review must NEVER fabricate 3..10 fallback axis scores",
            newRubric.criteriaList().all { it.score == 0 && it.scoreValue == null }
        )

        // 2. Old unassessed document (verdict = UNASSESSED, all zeros, no scoreStatus field)
        val oldUnassessedReview = PaperReview(
            id = "rev-old-unassessed",
            title = "Legacy Unassessed Review",
            credibilityScore = 0L,
            verdict = "UNASSESSED"
        )
        val oldUnassessedRubric = oldUnassessedReview.toRubric()
        assertFalse(oldUnassessedRubric.isAssessed)
        assertEquals(ScoreStatus.NOT_ASSESSED.name, oldUnassessedRubric.scoreStatus)
        assertNull(oldUnassessedRubric.scoreValue)
        assertNull(oldUnassessedRubric.compositeScore)

        // 3. Legacy v1-v4 document with non-zero credibilityScore (72L) and zeroed 6-axis scores -> backward-compatibly synthesizes rubric
        val legacyScoredReview = PaperReview(
            id = "rev-legacy-72",
            title = "Legacy Scored Paper",
            credibilityScore = 72L,
            verdict = "CREDIBLE",
            redTeamCritique = "Methodology was well controlled."
        )
        val legacyRubric = legacyScoredReview.toRubric()
        assertTrue(legacyRubric.isAssessed)
        assertTrue(legacyRubric.overallCredibilityScore > 0)
    }

    @Test
    fun `Shared cross-engine golden medical audit fixtures enforce section-aware negation, contradictions, RoB INSUFFICIENT_INFORMATION, and unsupported method disclosure`() {
        val rawJson = javaClass.classLoader?.getResourceAsStream("golden_medical_audit_fixtures.json")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: File("src/test/resources/golden_medical_audit_fixtures.json").readText(Charsets.UTF_8)

        val root = JSONObject(rawJson)
        val fixtures = root.getJSONArray("fixtures")
        assertEquals(7, fixtures.length())

        for (i in 0 until fixtures.length()) {
            val fx = fixtures.getJSONObject(i)
            val id = fx.getString("id")
            val manuscriptText = fx.getString("manuscriptText")
            val codeText = fx.optString("replicationCodeText", "")
            val exp = fx.getJSONObject("expected")

            val dossier = BoundedMedicalAuditorOrchestrator.runFullBoundedAudit(
                manuscriptText = manuscriptText,
                documentSha256 = dummySha,
                replicationCodeText = codeText
            )

            if (exp.has("primaryStudyDesign")) {
                assertEquals("$id design mismatch", exp.getString("primaryStudyDesign"), dossier.routingResult.primaryClassification.name)
            }
            if (exp.has("primaryFramework")) {
                assertEquals("$id framework mismatch", exp.getString("primaryFramework"), dossier.riskOfBiasProfile.primaryFramework)
            }
            if (exp.has("structuredInterviewUsed")) {
                assertEquals("$id structuredInterviewUsed mismatch", exp.getBoolean("structuredInterviewUsed"), dossier.psychiatryAudit.diagnosticAudit.structuredInterviewUsed)
            }
            if (exp.has("diagnosticBlindingReported")) {
                assertEquals("$id diagnosticBlindingReported mismatch", exp.getBoolean("diagnosticBlindingReported"), dossier.psychiatryAudit.diagnosticAudit.diagnosticBlindingReported)
            }
            if (exp.has("conflictingPropositionsCount")) {
                assertEquals("$id conflicts mismatch", exp.getInt("conflictingPropositionsCount"), dossier.psychiatryAudit.conflictingPropositionsCount)
            }
            if (exp.has("minConflictingPropositionsCount")) {
                assertTrue("$id min conflicts mismatch", dossier.psychiatryAudit.conflictingPropositionsCount >= exp.getInt("minConflictingPropositionsCount"))
            }
            if (exp.has("structuredInterviewStatus")) {
                val expectedPropStatus = PropositionStatus.valueOf(exp.getString("structuredInterviewStatus"))
                val siProp = dossier.psychiatryAudit.propositions.firstOrNull { it.id == "structured_diagnostic_interview" }
                assertNotNull("$id missing structured_diagnostic_interview proposition", siProp)
                assertEquals("$id structuredInterviewStatus mismatch", expectedPropStatus, siProp!!.status)
                if (exp.optBoolean("structuredInterviewBackgroundMentionOnly", false)) {
                    assertEquals("BACKGROUND_OR_DISCUSSION_MENTION_ONLY_NOT_LOCATED_IN_METHODS", siProp.clarification)
                }
            }
            if (exp.has("blindingStatus")) {
                val expectedBlindStatus = PropositionStatus.valueOf(exp.getString("blindingStatus"))
                val blProp = dossier.psychiatryAudit.propositions.firstOrNull { it.id == "blinding_masking_assessment" }
                assertNotNull("$id missing blinding_masking_assessment proposition", blProp)
                assertEquals("$id blindingStatus mismatch", expectedBlindStatus, blProp!!.status)
            }
            if (exp.optBoolean("requiresInsufficientInfoDomain", false)) {
                val domains = dossier.riskOfBiasProfile.frameworkAdapterResult!!.officialDomains
                assertTrue(
                    "$id must preserve INSUFFICIENT_INFORMATION",
                    domains.any { it.judgment == RiskOfBiasJudgment.INSUFFICIENT_INFORMATION }
                )
            }
            if (exp.has("expectedApplicability")) {
                val expectedApp = ClinicalApplicabilityCategory.valueOf(exp.getString("expectedApplicability"))
                assertEquals("$id applicability mismatch", expectedApp, dossier.clinicalApplicability.category)
            }
            if (exp.has("mcidAssessable")) {
                val expectMcid = exp.getBoolean("mcidAssessable")
                val hasNotAssessableDisclosure = dossier.seniorClinicianSummary.contains("MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL")
                assertEquals("$id mcidAssessable mismatch", !expectMcid, hasNotAssessableDisclosure)
            }
            if (exp.has("codeReproducibilityState")) {
                assertEquals("$id codeReproducibilityState mismatch", exp.getString("codeReproducibilityState"), dossier.codeReproducibilityState.name)
            }
            if (exp.has("minNotAssessedMethodsCount")) {
                val coverage = dossier.statisticalAudit.statisticalMethodCoverage
                assertTrue("$id unsupportedNotAssessedCount mismatch", coverage.unsupportedNotAssessedCount >= exp.getInt("minNotAssessedMethodsCount"))
                val reqMethods = exp.getJSONArray("requiredNotAssessedMethods")
                for (mIdx in 0 until reqMethods.length()) {
                    val mName = reqMethods.getString(mIdx)
                    val entry = coverage.perMethodStatus.firstOrNull { it.method == mName }
                    assertNotNull("$id missing coverage entry for $mName", entry)
                    assertEquals("NOT_ASSESSED", entry!!.status)
                }
            }
        }
    }

    @Test
    fun `Automated screening UI and PDF render prominent NOT PEER REVIEWED BY A HUMAN banner and withhold numeric scores`() {
        val screeningReview = PaperReview(
            id = "rev-ui-screen-1",
            userId = "uid-owner",
            title = "Psychiatric Screening Trial",
            authors = "Patel et al.",
            credibilityScore = 0L,
            verdict = "PROVISIONAL_APPRAISAL",
            methodologyScore = 0,
            significanceScore = 0,
            clarityScore = 0,
            originalityScore = 0,
            mathRigorScore = 0,
            reproducibilityScore = 0,
            scoreStatus = ScoreStatus.SCREENING_SIGNAL.name,
            scoreValue = null,
            compositeScore = null,
            validationStatus = "AUTOMATED_SCREENING_ONLY",
            seniorClinicianSummary = "Odds ratio internally consistent; human psychiatric adjudication required.",
            codeReproducibilityState = CodeReproducibilityState.CODE_TOKEN_SCREENED.name
        )

        val renderedPdf = PdfReportExporter.renderAndInspectPdf(
            review = screeningReview,
            scope = PdfExportScope.SCIENTIFIC_APPRAISAL_REPORT
        )
        assertTrue(renderedPdf.diagnostics.isClean)
        assertTrue(
            "PDF must prominently disclose NOT PEER REVIEWED BY A HUMAN — AUTOMATED SCREENING ONLY",
            renderedPdf.renderedText.contains("NOT PEER REVIEWED BY A HUMAN — AUTOMATED SCREENING ONLY")
        )
        assertTrue(
            "PDF must label uncalibrated screening scores cleanly",
            renderedPdf.renderedText.contains("SCREENING ONLY") || renderedPdf.renderedText.contains("SCORE WITHHELD")
        )
        assertFalse("PDF must NEVER render fake 0/100 score", renderedPdf.renderedText.contains("0/100"))
        assertFalse("PDF must NEVER render fake 0/10 axis score", renderedPdf.renderedText.contains("0/10"))

        composeTestRule.setContent {
            MyApplicationTheme {
                DossierDetailView(
                    review = screeningReview,
                    followUpState = FollowUpQaState.Idle,
                    onBackToAnalyze = {},
                    onToggleBookmark = {},
                    onSavePersonalNotes = {},
                    onDelete = {},
                    onAskFollowUp = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("dossier_detail_list")
            .performScrollToNode(hasTestTag("dossier_human_review_required_banner"))
        composeTestRule.onNodeWithTag("dossier_human_review_required_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("dossier_detail_list")
            .performScrollToNode(hasTestTag("rubric_score_status_label"))
        composeTestRule.onNodeWithTag("rubric_score_status_label").assertTextContains("SCREENING SIGNAL (SCORE WITHHELD)")
        composeTestRule.onNodeWithTag("dossier_detail_list")
            .performScrollToNode(hasTestTag("dossier_senior_clinician_card"))
        composeTestRule.onNodeWithTag("dossier_senior_clinician_card").assertIsDisplayed()
    }
}
