package com.example.data.ai.referee

import com.example.data.model.EvidenceAnchor
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Feature flags for incremental, non-destructive rollout of the validated medical & psychiatry
 * audit subsystems (Master Development Plan Section 1.6).
 */
data class MedicalAuditorFeatureFlags(
  val studyDesignRouterV2Enabled: Boolean = true,
  val psychiatryAuditEngineV1Enabled: Boolean = true,
  val multiPassStatisticalEngineV2Enabled: Boolean = true,
  val riskOfBiasEngineV1Enabled: Boolean = true,
  val clinicalApplicabilityEngineV1Enabled: Boolean = true,
  val evidenceSynthesisEngineV1Enabled: Boolean = true,
  val humanAdjudicationQueueV1Enabled: Boolean = true,
  val teachingModeGeneratorV1Enabled: Boolean = true,
  val allowStage2BroaderMedicalScope: Boolean = true,
  val allowStage3AdvancedMethodsScope: Boolean = true
) {
  companion object {
    val DEFAULT = MedicalAuditorFeatureFlags()
    val LEGACY_SCREENING_ONLY = MedicalAuditorFeatureFlags(
      studyDesignRouterV2Enabled = false,
      psychiatryAuditEngineV1Enabled = false,
      multiPassStatisticalEngineV2Enabled = false,
      riskOfBiasEngineV1Enabled = false,
      clinicalApplicabilityEngineV1Enabled = false,
      evidenceSynthesisEngineV1Enabled = false,
      humanAdjudicationQueueV1Enabled = false,
      teachingModeGeneratorV1Enabled = false
    )
  }
}

/**
 * Staged validation scope strategy (Master Development Plan Section 4).
 */
enum class ValidationScopeStage(
  val displayTitle: String,
  val definedCapabilities: List<String>,
  val definedExclusions: List<String>,
  val definedAbstentionConditions: List<String>,
  val requiredExpertReviewers: List<String>
) {
  STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS(
    displayTitle = "Stage 1: Psychiatry and General Clinical Trials",
    definedCapabilities = listOf(
      "Psychiatric randomized controlled trials (pharmacotherapy, neuromodulation, combination)",
      "Psychotherapy trials (manualization, fidelity, allegiance, therapist clustering, control credibility)",
      "Psychiatric observational cohorts and case-control studies",
      "Psychiatric diagnostic and psychometric instrument validation studies (DSM-5-TR / ICD-11 / COSMIN)",
      "Psychiatric systematic reviews and pairwise meta-analyses",
      "Prospective suicide and self-harm safety ascertainment (FDA / C-SSRS)",
      "Psychiatric adverse effects and CONSORT-Harms benefit-harm balance"
    ),
    definedExclusions = listOf(
      "Autonomous clinical treatment recommendations or patient-level prescribing decisions",
      "Autonomous journal accept/reject editorial decisions without human peer review",
      "Inference of absence of suicidality risk from omission in abstract or prose"
    ),
    definedAbstentionConditions = listOf(
      "Disagreement between prose, table, and figure extraction passes",
      "Crude 2x2 counts compared against multivariable/stratified adjusted models without covariate access",
      "Confidence intervals or p-values within published rounding tolerance of null/threshold",
      "Unvalidated or modified psychiatric rating scales lacking reliability/MCID data",
      "Missing suicide/self-harm prospective safety ascertainment in psychiatric intervention trials"
    ),
    requiredExpertReviewers = listOf(
      "Board-certified Academic Psychiatrist / Clinical Trialist",
      "Biostatistician / Psychometrician (COSMIN & clinical trials)"
    )
  ),
  STAGE_2_BROADER_MEDICAL_RESEARCH(
    displayTitle = "Stage 2: Broader Medical Research",
    definedCapabilities = listOf(
      "Internal medicine, neurology, oncology, pediatrics, public health, and surgical trials/cohorts",
      "Diagnostic accuracy (STARD) and prognostic factor studies",
      "Clinical prediction models (TRIPOD+AI)"
    ),
    definedExclusions = listOf(
      "Direct clinical guideline endorsement without specialty panel sign-off",
      "Raw patient-level EHR re-identification"
    ),
    definedAbstentionConditions = listOf(
      "Surrogate endpoint extrapolation to mortality/patient-important benefit without validated bridge",
      "External validation cohort absent for clinical prediction models"
    ),
    requiredExpertReviewers = listOf(
      "Domain Subspecialty Clinician-Scientist",
      "Clinical Epidemiologist / Biostatistician"
    )
  ),
  STAGE_3_ADVANCED_METHODS(
    displayTitle = "Stage 3: Advanced Methods",
    definedCapabilities = listOf(
      "Neuroimaging (fMRI/PET/EEG COBIDAS compliance, cluster-inference & multiple-comparison screening)",
      "Psychiatric genetics & molecular studies (GWAS/PRS STREGA, ancestry stratification, replication)",
      "Digital psychiatry & EMA/passive sensing studies",
      "Machine learning & AI clinical benchmarks (leakage, calibration, dataset shift)",
      "Health economic evaluations (CHEERS), qualitative/mixed-methods, NMA, and IPD meta-analysis"
    ),
    definedExclusions = listOf(
      "Re-executing raw neuroimaging voxel pipelines or full genomic imputation on-device"
    ),
    definedAbstentionConditions = listOf(
      "Unshared weight/code pipelines for complex ML or neuroimaging models",
      "Network meta-analysis transitivity/inconsistency assumptions not verifiable from summary tables"
    ),
    requiredExpertReviewers = listOf(
      "Statistical Geneticist / Neuroimaging Methodologist / ML Biostatistician",
      "Domain Clinical Specialist"
    )
  )
}

/**
 * Typed 28-category study-design classification taxonomy (Master Development Plan Section 5).
 */
enum class StudyDesignCategory(
  val displayLabel: String,
  val defaultScopeStage: ValidationScopeStage,
  val isRandomizedTrial: Boolean = false,
  val isObservational: Boolean = false,
  val isSynthesisOrGuideline: Boolean = false
) {
  PARALLEL_RANDOMIZED_TRIAL(
    "Parallel Randomized Trial",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  CLUSTER_RANDOMIZED_TRIAL(
    "Cluster Randomized Trial",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  CROSSOVER_TRIAL(
    "Crossover Trial",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  FACTORIAL_TRIAL(
    "Factorial Trial",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  NON_INFERIORITY_TRIAL(
    "Non-Inferiority Trial",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  EQUIVALENCE_TRIAL(
    "Equivalence Trial",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  PRAGMATIC_TRIAL(
    "Pragmatic Trial",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  PILOT_OR_FEASIBILITY_STUDY(
    "Pilot or Feasibility Study",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  N_OF_1_STUDY(
    "N-of-1 Study",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isRandomizedTrial = true
  ),
  COHORT_STUDY(
    "Cohort Study",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isObservational = true
  ),
  CASE_CONTROL_STUDY(
    "Case-Control Study",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isObservational = true
  ),
  CROSS_SECTIONAL_STUDY(
    "Cross-Sectional Study",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isObservational = true
  ),
  REGISTRY_OR_EHR_STUDY(
    "Registry or EHR Study",
    ValidationScopeStage.STAGE_2_BROADER_MEDICAL_RESEARCH,
    isObservational = true
  ),
  DIAGNOSTIC_ACCURACY_STUDY(
    "Diagnostic Accuracy Study",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS
  ),
  PROGNOSTIC_STUDY(
    "Prognostic Study",
    ValidationScopeStage.STAGE_2_BROADER_MEDICAL_RESEARCH,
    isObservational = true
  ),
  PREDICTION_MODEL_STUDY(
    "Prediction-Model Study",
    ValidationScopeStage.STAGE_2_BROADER_MEDICAL_RESEARCH
  ),
  SYSTEMATIC_REVIEW(
    "Systematic Review",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isSynthesisOrGuideline = true
  ),
  PAIRWISE_META_ANALYSIS(
    "Pairwise Meta-Analysis",
    ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS,
    isSynthesisOrGuideline = true
  ),
  NETWORK_META_ANALYSIS(
    "Network Meta-Analysis",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS,
    isSynthesisOrGuideline = true
  ),
  QUALITATIVE_STUDY(
    "Qualitative Study",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS
  ),
  MIXED_METHODS_STUDY(
    "Mixed-Methods Study",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS
  ),
  CASE_REPORT_OR_CASE_SERIES(
    "Case Report or Case Series",
    ValidationScopeStage.STAGE_2_BROADER_MEDICAL_RESEARCH
  ),
  ECONOMIC_EVALUATION(
    "Economic Evaluation",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS
  ),
  NEUROIMAGING_STUDY(
    "Neuroimaging Study",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS
  ),
  GENETIC_OR_MOLECULAR_STUDY(
    "Genetic or Molecular Study",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS
  ),
  MACHINE_LEARNING_STUDY(
    "Machine-Learning Study",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS
  ),
  DIGITAL_HEALTH_STUDY(
    "Digital-Health Study",
    ValidationScopeStage.STAGE_3_ADVANCED_METHODS
  ),
  GUIDELINE_OR_CONSENSUS_DOCUMENT(
    "Guideline or Consensus Document",
    ValidationScopeStage.STAGE_2_BROADER_MEDICAL_RESEARCH,
    isSynthesisOrGuideline = true
  )
}

/**
 * EQUATOR Network reporting guideline descriptor.
 */
data class EquatorReportingGuideline(
  val code: String,
  val fullName: String,
  val mandatoryItems: List<String>
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("code", code)
    put("fullName", fullName)
    put("mandatoryItems", JSONArray(mandatoryItems))
  }
}

/**
 * EQUATOR library registry for study-specific reporting standards and extensions (Section 5).
 */
object EquatorGuidelineRegistry {
  val CONSORT_2025 = EquatorReportingGuideline(
    code = "CONSORT-2025",
    fullName = "Consolidated Standards of Reporting Trials (CONSORT)",
    mandatoryItems = listOf(
      "Random sequence generation and allocation concealment",
      "Blinding of participants, personnel, and outcome assessors",
      "Participant flow diagram (screened, randomized, allocated, analyzed)",
      "Pre-specified primary outcome, time point, and analysis population (ITT)",
      "Trial registration number and protocol access"
    )
  )
  val CONSORT_HARMS = EquatorReportingGuideline(
    code = "CONSORT-Harms",
    fullName = "CONSORT Extension for Better Reporting of Harms in Randomized Trials",
    mandatoryItems = listOf(
      "Explicit adverse event and suicidality definitions and standardized instruments",
      "Active prospective vs passive ascertainment timing and frequency",
      "Discontinuations and dose reductions due to adverse events by arm",
      "Denominators and time-at-risk for serious and treatment-emergent harms"
    )
  )
  val CONSORT_SPI = EquatorReportingGuideline(
    code = "CONSORT-SPI",
    fullName = "CONSORT Extension for Social and Psychological Interventions (Psychotherapy)",
    mandatoryItems = listOf(
      "Intervention manualization, session dose, and delivery setting",
      "Therapist qualifications, training, supervision, and fidelity monitoring",
      "Control condition rationale, credibility, and treatment-as-usual specification",
      "Therapist clustering and allegiance handling"
    )
  )
  val CONSORT_CLUSTER = EquatorReportingGuideline(
    code = "CONSORT-Cluster",
    fullName = "CONSORT Extension for Cluster Randomized Trials",
    mandatoryItems = listOf(
      "Intracluster correlation coefficient (ICC) and design effect in sample size and analysis",
      "Cluster-level vs individual-level flow and attrition"
    )
  )
  val CONSORT_NON_INFERIORITY = EquatorReportingGuideline(
    code = "CONSORT-NonInferiority",
    fullName = "CONSORT Extension for Non-Inferiority and Equivalence Randomized Trials",
    mandatoryItems = listOf(
      "Pre-specified non-inferiority/equivalence margin (delta) and historical assay sensitivity justification",
      "Both Intention-to-Treat (ITT) and Per-Protocol (PP) consistency analysis"
    )
  )
  val CONSORT_CROSSOVER = EquatorReportingGuideline(
    code = "CONSORT-Crossover",
    fullName = "CONSORT Extension for Randomized Crossover Trials",
    mandatoryItems = listOf(
      "Washout period duration and physiological/pharmacokinetic justification",
      "Carryover and period-effect testing and within-participant pairing"
    )
  )
  val CONSORT_PILOT = EquatorReportingGuideline(
    code = "CONSORT-Pilot",
    fullName = "CONSORT Extension for Pilot and Feasibility Trials",
    mandatoryItems = listOf(
      "Feasibility objectives and progression criteria rather than underpowered efficacy testing"
    )
  )
  val CENT_N_OF_1 = EquatorReportingGuideline(
    code = "CENT-2015",
    fullName = "CONSORT Extension for Reporting N-of-1 Trials (CENT)",
    mandatoryItems = listOf(
      "Series sequence, block repetition, washout, and individual vs aggregated hierarchical analysis"
    )
  )
  val STROBE = EquatorReportingGuideline(
    code = "STROBE",
    fullName = "Strengthening the Reporting of Observational Studies in Epidemiology",
    mandatoryItems = listOf(
      "Eligibility criteria, sources and methods of participant selection, and follow-up time zero",
      "Confounder identification, adjustment set rationale, and unadjusted vs adjusted estimates",
      "Missing data extent by variable/group and handling method"
    )
  )
  val RECORD_EHR = EquatorReportingGuideline(
    code = "RECORD",
    fullName = "Reporting of Studies Conducted Using Observational Routinely-Collected Health Data",
    mandatoryItems = listOf(
      "Diagnostic/medication code algorithms (ICD/CPT/ATC) and validation metrics",
      "Database linkage, immortal time bias prevention, and data cleaning rules"
    )
  )
  val STARD_2015 = EquatorReportingGuideline(
    code = "STARD-2015",
    fullName = "Standards for Reporting of Diagnostic Accuracy Studies",
    mandatoryItems = listOf(
      "Index test cut-off pre-specification vs data-driven selection",
      "Reference standard independence (avoidance of incorporation and verification bias)",
      "2x2 cross-tabulation with sensitivity, specificity, PPV, NPV, and likelihood ratios with CIs"
    )
  )
  val REMARK_PROGNOSTIC = EquatorReportingGuideline(
    code = "REMARK",
    fullName = "Reporting Recommendations for Tumor/Clinical Prognostic Marker Studies",
    mandatoryItems = listOf(
      "Time zero definition, event counts, censoring, and incremental value over standard prognostic factors"
    )
  )
  val TRIPOD_AI = EquatorReportingGuideline(
    code = "TRIPOD+AI",
    fullName = "Transparent Reporting of a Multivariable Prediction Model for Individual Prognosis or Diagnosis",
    mandatoryItems = listOf(
      "Strict separation of training/tuning folds from validation (zero pre-split preprocessing leakage)",
      "Calibration plot/slope/intercept alongside discrimination (AUROC/C-index)",
      "Out-of-sample / external validation performance and decision-curve clinical utility"
    )
  )
  val PRISMA_2020 = EquatorReportingGuideline(
    code = "PRISMA-2020",
    fullName = "Preferred Reporting Items for Systematic Reviews and Meta-Analyses",
    mandatoryItems = listOf(
      "Full search strategy, date bounds, and study selection PRISMA flow",
      "Study-level risk of bias (RoB 2 / ROBINS-I) and duplicate-cohort de-duplication",
      "Between-study heterogeneity (I2, tau2, 95% prediction interval) and publication bias assessment"
    )
  )
  val PRISMA_NMA = EquatorReportingGuideline(
    code = "PRISMA-NMA",
    fullName = "PRISMA Extension for Network Meta-Analyses",
    mandatoryItems = listOf(
      "Network geometry diagram, transitivity assessment across common comparators",
      "Global and local loop inconsistency testing (node-splitting / design-by-treatment)"
    )
  )
  val COSMIN_PSYCHOMETRICS = EquatorReportingGuideline(
    code = "COSMIN",
    fullName = "COnsensus-based Standards for the Selection of Health Measurement INstruments",
    mandatoryItems = listOf(
      "Content and structural validity (CFA/EFA/IRT) and measurement invariance",
      "Internal consistency (alpha/omega), test-retest/inter-rater reliability (ICC/kappa)",
      "Measurement error, responsiveness, and Minimal Clinically Important Difference (MCID)"
    )
  )
  val SRQR_COREQ = EquatorReportingGuideline(
    code = "SRQR/COREQ",
    fullName = "Standards for Reporting Qualitative Research & Consolidated Criteria for Qualitative Studies",
    mandatoryItems = listOf(
      "Researcher reflexivity, sampling saturation, coding triangulation, and quotation grounding"
    )
  )
  val GRAMMS_MIXED = EquatorReportingGuideline(
    code = "GRAMMS",
    fullName = "Good Reporting of A Mixed Methods Study",
    mandatoryItems = listOf(
      "Integration point of qualitative and quantitative strands and divergence resolution"
    )
  )
  val CARE_CASE_REPORT = EquatorReportingGuideline(
    code = "CARE",
    fullName = "CAse REport Guidelines",
    mandatoryItems = listOf(
      "Timeline, diagnostic workup, differential diagnosis, intervention adherence, and patient consent"
    )
  )
  val CHEERS_2022 = EquatorReportingGuideline(
    code = "CHEERS-2022",
    fullName = "Consolidated Health Economic Evaluation Reporting Standards",
    mandatoryItems = listOf(
      "Perspective, time horizon, discount rate, ICER, and probabilistic sensitivity analysis"
    )
  )
  val COBIDAS_NEUROIMAGING = EquatorReportingGuideline(
    code = "COBIDAS",
    fullName = "Committee on Best Practices in Data Analysis and Sharing in Neuroimaging",
    mandatoryItems = listOf(
      "Scanner acquisition parameters, motion scrubbing exclusion counts",
      "Whole-brain multiple comparison correction (FWE/FDR cluster threshold) vs circular ROI selection"
    )
  )
  val STREGA_GENETICS = EquatorReportingGuideline(
    code = "STREGA",
    fullName = "Strengthening the Reporting of Genetic Association Studies",
    mandatoryItems = listOf(
      "Genotyping QC, Hardy-Weinberg equilibrium, population stratification (PCs), and independent replication"
    )
  )
  val CONSORT_EHEALTH = EquatorReportingGuideline(
    code = "CONSORT-EHEALTH",
    fullName = "CONSORT-EHEALTH for Digital Health & Digital Psychiatry Interventions",
    mandatoryItems = listOf(
      "App engagement/adherence decay metrics, digital placebo/sham design, and differential dropout"
    )
  )
  val AGREE_II_GUIDELINE = EquatorReportingGuideline(
    code = "AGREE-II/RIGHT",
    fullName = "Appraisal of Guidelines for Research & Evaluation II",
    mandatoryItems = listOf(
      "Explicit separation of GRADE evidence certainty from recommendation strength and panel COI management"
    )
  )

  fun guidelinesFor(
    primary: StudyDesignCategory,
    alternatives: List<StudyDesignCategory>,
    isPsychiatryFocused: Boolean,
    isPsychotherapyFocused: Boolean
  ): List<EquatorReportingGuideline> {
    val selected = linkedSetOf<EquatorReportingGuideline>()
    fun registerFor(cat: StudyDesignCategory) {
      when (cat) {
        StudyDesignCategory.PARALLEL_RANDOMIZED_TRIAL,
        StudyDesignCategory.FACTORIAL_TRIAL,
        StudyDesignCategory.PRAGMATIC_TRIAL -> {
          selected.add(CONSORT_2025)
          selected.add(CONSORT_HARMS)
        }
        StudyDesignCategory.CLUSTER_RANDOMIZED_TRIAL -> {
          selected.add(CONSORT_2025)
          selected.add(CONSORT_CLUSTER)
          selected.add(CONSORT_HARMS)
        }
        StudyDesignCategory.CROSSOVER_TRIAL -> {
          selected.add(CONSORT_2025)
          selected.add(CONSORT_CROSSOVER)
          selected.add(CONSORT_HARMS)
        }
        StudyDesignCategory.NON_INFERIORITY_TRIAL,
        StudyDesignCategory.EQUIVALENCE_TRIAL -> {
          selected.add(CONSORT_2025)
          selected.add(CONSORT_NON_INFERIORITY)
          selected.add(CONSORT_HARMS)
        }
        StudyDesignCategory.PILOT_OR_FEASIBILITY_STUDY -> {
          selected.add(CONSORT_PILOT)
          selected.add(CONSORT_HARMS)
        }
        StudyDesignCategory.N_OF_1_STUDY -> {
          selected.add(CENT_N_OF_1)
          selected.add(CONSORT_HARMS)
        }
        StudyDesignCategory.COHORT_STUDY,
        StudyDesignCategory.CASE_CONTROL_STUDY,
        StudyDesignCategory.CROSS_SECTIONAL_STUDY -> selected.add(STROBE)
        StudyDesignCategory.REGISTRY_OR_EHR_STUDY -> {
          selected.add(STROBE)
          selected.add(RECORD_EHR)
        }
        StudyDesignCategory.DIAGNOSTIC_ACCURACY_STUDY -> selected.add(STARD_2015)
        StudyDesignCategory.PROGNOSTIC_STUDY -> selected.add(REMARK_PROGNOSTIC)
        StudyDesignCategory.PREDICTION_MODEL_STUDY,
        StudyDesignCategory.MACHINE_LEARNING_STUDY -> selected.add(TRIPOD_AI)
        StudyDesignCategory.SYSTEMATIC_REVIEW,
        StudyDesignCategory.PAIRWISE_META_ANALYSIS -> selected.add(PRISMA_2020)
        StudyDesignCategory.NETWORK_META_ANALYSIS -> {
          selected.add(PRISMA_2020)
          selected.add(PRISMA_NMA)
        }
        StudyDesignCategory.QUALITATIVE_STUDY -> selected.add(SRQR_COREQ)
        StudyDesignCategory.MIXED_METHODS_STUDY -> selected.add(GRAMMS_MIXED)
        StudyDesignCategory.CASE_REPORT_OR_CASE_SERIES -> selected.add(CARE_CASE_REPORT)
        StudyDesignCategory.ECONOMIC_EVALUATION -> selected.add(CHEERS_2022)
        StudyDesignCategory.NEUROIMAGING_STUDY -> selected.add(COBIDAS_NEUROIMAGING)
        StudyDesignCategory.GENETIC_OR_MOLECULAR_STUDY -> selected.add(STREGA_GENETICS)
        StudyDesignCategory.DIGITAL_HEALTH_STUDY -> selected.add(CONSORT_EHEALTH)
        StudyDesignCategory.GUIDELINE_OR_CONSENSUS_DOCUMENT -> selected.add(AGREE_II_GUIDELINE)
      }
    }
    registerFor(primary)
    alternatives.take(2).forEach(::registerFor)
    if (isPsychotherapyFocused) {
      selected.add(CONSORT_SPI)
    }
    if (isPsychiatryFocused) {
      selected.add(COSMIN_PSYCHOMETRICS)
      if (primary.isRandomizedTrial) selected.add(CONSORT_HARMS)
    }
    return selected.toList()
  }
}

data class StudyDesignRoutingResult(
  val primaryClassification: StudyDesignCategory,
  val alternativeClassifications: List<StudyDesignCategory>,
  val confidence: Double,
  val supportingEvidence: List<EvidenceAnchor>,
  val selectedReportingGuidelines: List<EquatorReportingGuideline>,
  val validationStage: ValidationScopeStage,
  val isPsychiatryFocused: Boolean,
  val isPsychotherapyFocused: Boolean,
  val userOverrideClassification: StudyDesignCategory? = null,
  val detectedDesigns: List<StudyDesignCategory> = listOf(primaryClassification),
  val isMultiLabelMixedDesign: Boolean = detectedDesigns.size > 1,
  val designUncertaintyAbstention: Boolean = false,
  val abstentionReason: String? = null
) {
  val effectiveClassification: StudyDesignCategory
    get() = userOverrideClassification ?: primaryClassification

  val effectiveDesigns: List<StudyDesignCategory>
    get() = if (userOverrideClassification != null) {
      (listOf(userOverrideClassification) + detectedDesigns).distinct()
    } else {
      detectedDesigns.ifEmpty { listOf(primaryClassification) }
    }

  fun toJson(): JSONObject = JSONObject().apply {
    put("primaryClassification", primaryClassification.name)
    put("effectiveClassification", effectiveClassification.name)
    put("alternativeClassifications", JSONArray(alternativeClassifications.map { it.name }))
    put("detectedDesigns", JSONArray(effectiveDesigns.map { it.name }))
    put("isMultiLabelMixedDesign", isMultiLabelMixedDesign)
    put("designUncertaintyAbstention", designUncertaintyAbstention)
    if (abstentionReason != null) {
      put("abstentionReason", abstentionReason)
    }
    put("confidence", confidence)
    put("validationStage", validationStage.name)
    put("isPsychiatryFocused", isPsychiatryFocused)
    put("isPsychotherapyFocused", isPsychotherapyFocused)
    if (userOverrideClassification != null) {
      put("userOverrideClassification", userOverrideClassification.name)
    }
    val guidelinesArr = JSONArray()
    selectedReportingGuidelines.forEach { guidelinesArr.put(it.toJson()) }
    put("selectedReportingGuidelines", guidelinesArr)
  }
}

/**
 * Typed Multi-Label Study-Design Router (Master Development Plan Section 5 & Gemini Review P1 Fix).
 * Classifies each manuscript into one or more of the 28 canonical design categories with
 * multi-label mixed-design support, low-confidence abstention (`DESIGN_UNCERTAIN_ABSTAIN`),
 * source-anchored evidence, confidence, EQUATOR guidelines, and manual override support.
 */
object StudyDesignRouter {
  const val ROUTER_VERSION = "StudyDesignRouter-v2.1-MultiLabel"
  const val MULTI_LABEL_CONFIDENCE_THRESHOLD = 0.80
  const val UNCERTAINTY_ABSTENTION_THRESHOLD = 0.60

  private data class PatternRule(
    val category: StudyDesignCategory,
    val regex: Regex,
    val weight: Double
  )

  private val RULES: List<PatternRule> = listOf(
    PatternRule(
      StudyDesignCategory.NETWORK_META_ANALYSIS,
      Regex("\\b(?:network\\s+meta[\\s-]?analys\\w*|mixed\\s+treatment\\s+comparison|node[\\s-]?splitting|sucra)\\b", RegexOption.IGNORE_CASE),
      0.95
    ),
    PatternRule(
      StudyDesignCategory.PAIRWISE_META_ANALYSIS,
      Regex("\\b(?:meta[\\s-]?analys\\w*|forest\\s+plot|dersimonian|random[\\s-]?effects\\s+pooling|cochran'?s\\s+q|i2\\s*=|i\\^2)\\b", RegexOption.IGNORE_CASE),
      0.88
    ),
    PatternRule(
      StudyDesignCategory.SYSTEMATIC_REVIEW,
      Regex("\\b(?:systematic\\s+review|prisma\\s+flow|prospero|electronic\\s+databases\\s+were\\s+searched)\\b", RegexOption.IGNORE_CASE),
      0.82
    ),
    PatternRule(
      StudyDesignCategory.CLUSTER_RANDOMIZED_TRIAL,
      Regex("\\b(?:cluster[\\s-]?randomi[sz]\\w*|intracluster\\s+correlation|clinics\\s+were\\s+randomi[sz]ed|wards\\s+were\\s+randomi[sz]ed)\\b", RegexOption.IGNORE_CASE),
      0.94
    ),
    PatternRule(
      StudyDesignCategory.CROSSOVER_TRIAL,
      Regex("\\b(?:crossover\\s+trial|cross[\\s-]?over\\s+randomi[sz]\\w*|washout\\s+period|two[\\s-]?period\\s+crossover)\\b", RegexOption.IGNORE_CASE),
      0.92
    ),
    PatternRule(
      StudyDesignCategory.FACTORIAL_TRIAL,
      Regex("\\b(?:2\\s*x\\s*2\\s+factorial|factorial\\s+randomi[sz]\\w*\\s+trial|factorial\\s+design)\\b", RegexOption.IGNORE_CASE),
      0.91
    ),
    PatternRule(
      StudyDesignCategory.NON_INFERIORITY_TRIAL,
      Regex("\\b(?:non[\\s-]?inferiority\\s+margin|non[\\s-]?inferiority\\s+trial|non[\\s-]?inferior\\s+to)\\b", RegexOption.IGNORE_CASE),
      0.93
    ),
    PatternRule(
      StudyDesignCategory.EQUIVALENCE_TRIAL,
      Regex("\\b(?:equivalence\\s+margin|equivalence\\s+trial|two\\s+one[\\s-]?sided\\s+tests|tost)\\b", RegexOption.IGNORE_CASE),
      0.91
    ),
    PatternRule(
      StudyDesignCategory.PRAGMATIC_TRIAL,
      Regex("\\b(?:pragmatic\\s+randomi[sz]ed|pragmatic\\s+clinical\\s+trial|precis[\\s-]?2)\\b", RegexOption.IGNORE_CASE),
      0.89
    ),
    PatternRule(
      StudyDesignCategory.PILOT_OR_FEASIBILITY_STUDY,
      Regex("\\b(?:pilot\\s+randomi[sz]ed|feasibility\\s+trial|pilot\\s+and\\s+feasibility\\s+study)\\b", RegexOption.IGNORE_CASE),
      0.87
    ),
    PatternRule(
      StudyDesignCategory.N_OF_1_STUDY,
      Regex("\\b(?:n[\\s-]?of[\\s-]?1\\s+trial|single[\\s-]?patient\\s+multi[\\s-]?crossover)\\b", RegexOption.IGNORE_CASE),
      0.94
    ),
    PatternRule(
      StudyDesignCategory.PARALLEL_RANDOMIZED_TRIAL,
      Regex("\\b(?:randomi[sz]ed\\s+controlled\\s+trial|double[\\s-]?blind\\s+randomi[sz]ed|placebo[\\s-]?controlled|randomly\\s+assigned\\s+\\(1:1\\)|consort)\\b", RegexOption.IGNORE_CASE),
      0.89
    ),
    PatternRule(
      StudyDesignCategory.REGISTRY_OR_EHR_STUDY,
      Regex(
        "\\b(?:electronic\\s+health\\s+record\\w*|national\\s+patient\\s+registry|claims\\s+database|routinely\\s+collected\\s+health\\s+data|postmarketing\\s+(?:safety|surveillance|data|experience|analysis|monitoring)|postapproval\\s+(?:safety|surveillance|data)|pharmacovigilance|risk\\s+evaluation\\s+and\\s+mitigation\\s+strategy|\\brems\\s+(?:program|database|data|registry)\\b|spontaneous(?:ly)?\\s+reported\\s+adverse|global\\s+medical\\s+safety\\s+database|patient\\s+monitoring\\s+forms?|real[\\s-]world\\s+safety\\s+(?:of|data|analysis))\\b",
        RegexOption.IGNORE_CASE
      ),
      0.91
    ),
    PatternRule(
      StudyDesignCategory.CASE_CONTROL_STUDY,
      Regex("\\b(?:case[\\s-]?control\\s+study|matched\\s+controls|nested\\s+case[\\s-]?control)\\b", RegexOption.IGNORE_CASE),
      0.88
    ),
    PatternRule(
      StudyDesignCategory.CROSS_SECTIONAL_STUDY,
      Regex("\\b(?:cross[\\s-]?sectional\\s+study|cross[\\s-]?sectional\\s+survey)\\b", RegexOption.IGNORE_CASE),
      0.86
    ),
    PatternRule(
      StudyDesignCategory.COHORT_STUDY,
      Regex("\\b(?:prospective\\s+cohort|retrospective\\s+cohort|longitudinal\\s+cohort|propensity\\s+score[\\s-]?matched\\s+cohort|strobe)\\b", RegexOption.IGNORE_CASE),
      0.84
    ),
    PatternRule(
      StudyDesignCategory.DIAGNOSTIC_ACCURACY_STUDY,
      Regex("\\b(?:diagnostic\\s+accuracy|index\\s+test\\s+and\\s+reference\\s+standard|stard|sensitivity\\s+and\\s+specificity\\s+against\\s+structured\\s+clinical\\s+interview)\\b", RegexOption.IGNORE_CASE),
      0.88
    ),
    PatternRule(
      StudyDesignCategory.PROGNOSTIC_STUDY,
      Regex("\\b(?:prognostic\\s+factor|prognostic\\s+biomarker|independent\\s+prognostic\\s+value)\\b", RegexOption.IGNORE_CASE),
      0.83
    ),
    PatternRule(
      StudyDesignCategory.PREDICTION_MODEL_STUDY,
      Regex("\\b(?:clinical\\s+prediction\\s+model|risk\\s+prediction\\s+score|tripod|calibration\\s+slope\\s+and\\s+c[\\s-]?statistic)\\b", RegexOption.IGNORE_CASE),
      0.88
    ),
    PatternRule(
      StudyDesignCategory.NEUROIMAGING_STUDY,
      Regex("\\b(?:functional\\s+magnetic\\s+resonance\\s+imaging|fmri|bold\\s+signal|voxel[\\s-]?wise|dti\\s+tractography|pet\\s+radiotracer)\\b", RegexOption.IGNORE_CASE),
      0.90
    ),
    PatternRule(
      StudyDesignCategory.GENETIC_OR_MOLECULAR_STUDY,
      Regex("\\b(?:genome[\\s-]?wide\\s+association|gwas|polygenic\\s+risk\\s+score|single\\s+nucleotide\\s+polymorphism|hardy[\\s-]?weinberg)\\b", RegexOption.IGNORE_CASE),
      0.90
    ),
    PatternRule(
      StudyDesignCategory.MACHINE_LEARNING_STUDY,
      Regex("\\b(?:machine\\s+learning|deep\\s+neural\\s+network|gradient\\s+boosting|random\\s+forest|cross[\\s-]?validation\\s+folds|holdout\\s+test\\s+set)\\b", RegexOption.IGNORE_CASE),
      0.85
    ),
    PatternRule(
      StudyDesignCategory.DIGITAL_HEALTH_STUDY,
      Regex("\\b(?:smartphone\\s+intervention|ecological\\s+momentary\\s+assessment|digital\\s+therapeutic|mobile\\s+health\\s+app|passive\\s+sensing)\\b", RegexOption.IGNORE_CASE),
      0.86
    ),
    PatternRule(
      StudyDesignCategory.ECONOMIC_EVALUATION,
      Regex("\\b(?:cost[\\s-]?effectiveness\\s+analysis|incremental\\s+cost[\\s-]?effectiveness\\s+ratio|quality[\\s-]?adjusted\\s+life\\s+year|qaly|cheers)\\b", RegexOption.IGNORE_CASE),
      0.91
    ),
    PatternRule(
      StudyDesignCategory.QUALITATIVE_STUDY,
      Regex("\\b(?:thematic\\s+analysis|semi[\\s-]?structured\\s+interviews|grounded\\s+theory|interpretative\\s+phenomenological|coreq|srqr)\\b", RegexOption.IGNORE_CASE),
      0.88
    ),
    PatternRule(
      StudyDesignCategory.MIXED_METHODS_STUDY,
      Regex("\\b(?:mixed[\\s-]?methods\\s+study|convergent\\s+parallel\\s+design|explanatory\\s+sequential\\s+mixed)\\b", RegexOption.IGNORE_CASE),
      0.89
    ),
    PatternRule(
      StudyDesignCategory.CASE_REPORT_OR_CASE_SERIES,
      Regex("\\b(?:case\\s+report|case\\s+series\\s+of\\s+\\d+\\s+patients)\\b", RegexOption.IGNORE_CASE),
      0.87
    ),
    PatternRule(
      StudyDesignCategory.GUIDELINE_OR_CONSENSUS_DOCUMENT,
      Regex("\\b(?:clinical\\s+practice\\s+guideline|delphi\\s+consensus\\s+panel|expert\\s+consensus\\s+statement|agree\\s+ii)\\b", RegexOption.IGNORE_CASE),
      0.90
    )
  )

  private val PSYCHIATRY_REGEX = Regex(
    "\\b(?:psychiatr\\w*|depress\\w*|bipolar|schizophren\\w*|psychos(?:is|es)|suicid\\w*|self[\\s-]?harm|anhedoni\\w*|anxiety|ptsd|obsessive[\\s-]?compulsive|ocd|adhd|autism|antidepressant|antipsychotic|lithium|clozapine|ketamine|esketamine|dsm[\\s-]?5|icd[\\s-]?1[01]|madrs|ham[\\s-]?d|hdrs|phq[\\s-]?9|panss|ymrs|c[\\s-]?ssrs|scid|mini\\s+international)\\b",
    RegexOption.IGNORE_CASE
  )

  private val PSYCHOTHERAPY_REGEX = Regex(
    "\\b(?:psychotherap\\w*|cognitive\\s+behavio[u]?ral\\s+therapy|\\bcbt\\b|dialectical\\s+behavio[u]?r\\s+therapy|\\bdbt\\b|interpersonal\\s+therapy|exposure\\s+and\\s+response\\s+prevention|mindfulness[\\s-]?based|therapist\\s+fidelity|treatment\\s+manual|waitlist\\s+control|therapist\\s+allegiance)\\b",
    RegexOption.IGNORE_CASE
  )

  fun route(
    manuscriptText: String,
    documentSha256: String = "",
    userOverride: StudyDesignCategory? = null
  ): StudyDesignRoutingResult {
    val refBoundary = Regex("(?im)^\\s*(?:references|bibliography)\\b").find(manuscriptText)?.range?.first
      ?: manuscriptText.length
    val body = manuscriptText.substring(0, refBoundary)
    val docSha = documentSha256.ifBlank { TamperEvidentAuditLog.sha256Hex(manuscriptText) }

    // Restrict design routing to Title/Abstract/Methods/Results (excluding Discussion citations & References)
    // and skip sentences that cite prior clinical trials or prior meta-analyses.
    val primaryScopeRaw = com.example.data.ai.semantic.SemanticValidityEngine.extractPrimaryDesignScopeText(manuscriptText)
    val priorWorkSentenceRegex = Regex(
      "\\b(?:based\\s+on\\s+a\\s+meta[\\s-]?analysis|in\\s+(?:a\\s+)?(?:previous|prior|earlier|long[\\s-]term)\\s+(?:clinical\\s+)?(?:trials?|stud(?:y|ies)|meta[\\s-]?analys\\w*)|recent\\s+(?:study|meta[\\s-]?analysis|trial)\\s+(?:found|reported|estimated)|controlled\\s+(?:clinical\\s+)?trials?\\b[^.\\n]{0,60}\\b(?:lacking|limited|needed)|et\\s+al\\.?\\s*\\(?\\d{4}\\)?|\\(\\d{1,2}(?:[–,-]\\d{1,2})*\\)\\s*\\.?)\\b",
      RegexOption.IGNORE_CASE
    )

    val matchedCategories = mutableListOf<Pair<StudyDesignCategory, Double>>()
    val anchors = mutableListOf<EvidenceAnchor>()

    for (rule in RULES) {
      val hit = rule.regex.findAll(primaryScopeRaw).firstOrNull { candidate ->
        val sentBounds = expandToSentence(primaryScopeRaw, candidate.range.first, candidate.range.last + 1)
        val sent = primaryScopeRaw.substring(sentBounds.first, sentBounds.last)
        !priorWorkSentenceRegex.containsMatchIn(sent)
      } ?: continue
      matchedCategories.add(rule.category to rule.weight)
      val sentenceRange = expandToSentence(primaryScopeRaw, hit.range.first, hit.range.last + 1)
      val quote = primaryScopeRaw.substring(sentenceRange.first, sentenceRange.last).trim()
      if (quote.length >= 8) {
        val rawOffset = body.indexOf(quote).takeIf { it >= 0 } ?: sentenceRange.first.coerceAtMost(body.length)
        val rawEnd = (rawOffset + quote.length).coerceAtMost(body.length)
        val page = resolvePageNumber(body, rawOffset)
        val quoteSha = TamperEvidentAuditLog.sha256Hex(quote)
        val anchorId = TypedEvidenceAnchor.computeAnchorId(
          documentSha256 = docSha,
          pageNumber = page,
          section = "METHODS",
          startOffset = rawOffset,
          endOffset = rawEnd,
          exactQuoteSha256 = quoteSha
        )
        anchors.add(
          EvidenceAnchor(
            documentId = docSha.take(16),
            pageNumber = page,
            section = "METHODS",
            exactQuote = quote,
            startOffset = rawOffset,
            endOffset = rawEnd,
            extractionMethod = "StudyDesignRouterV2",
            sourceChecksum = quoteSha,
            anchorId = anchorId,
            documentSha256 = docSha,
            exactQuoteSha256 = quoteSha
          )
        )
      }
    }

    val sorted = matchedCategories
      .groupBy({ it.first }, { it.second })
      .mapValues { (_, weights) -> weights.maxOrNull() ?: 0.5 }
      .entries
      .sortedByDescending { it.value }

    val primary = sorted.firstOrNull()?.key ?: StudyDesignCategory.COHORT_STUDY
    val primaryConfidence = if (userOverride != null) {
      1.0
    } else if (sorted.isEmpty()) {
      0.45
    } else {
      sorted.first().value
    }
    val multiLabelDesigns = sorted
      .filter { it.value >= MULTI_LABEL_CONFIDENCE_THRESHOLD }
      .map { it.key }
      .ifEmpty { listOf(primary) }
    val alternatives = sorted.drop(1).map { it.key }
    val isPsychiatry = PSYCHIATRY_REGEX.containsMatchIn(body)
    val isPsychotherapy = PSYCHOTHERAPY_REGEX.containsMatchIn(body)

    val effective = userOverride ?: primary
    val shouldAbstainForDesignUncertainty = userOverride == null && primaryConfidence < UNCERTAINTY_ABSTENTION_THRESHOLD
    val abstentionReason = if (shouldAbstainForDesignUncertainty) {
      "DESIGN_UNCERTAIN_ABSTAIN: Study design classification confidence ($primaryConfidence) is below ${UNCERTAINTY_ABSTENTION_THRESHOLD}; manual study-design confirmation or override is required before applying design-specific verdict thresholds."
    } else {
      null
    }

    val validationStage = if (isPsychiatry && effective.defaultScopeStage == ValidationScopeStage.STAGE_2_BROADER_MEDICAL_RESEARCH) {
      ValidationScopeStage.STAGE_1_PSYCHIATRY_AND_CLINICAL_TRIALS
    } else {
      effective.defaultScopeStage
    }
    val guidelines = EquatorGuidelineRegistry.guidelinesFor(
      primary = effective,
      alternatives = (multiLabelDesigns + alternatives).distinct().filter { it != effective },
      isPsychiatryFocused = isPsychiatry,
      isPsychotherapyFocused = isPsychotherapy
    )

    return StudyDesignRoutingResult(
      primaryClassification = primary,
      alternativeClassifications = alternatives,
      confidence = primaryConfidence,
      supportingEvidence = anchors.distinctBy { it.anchorId }.take(6),
      selectedReportingGuidelines = guidelines,
      validationStage = validationStage,
      isPsychiatryFocused = isPsychiatry,
      isPsychotherapyFocused = isPsychotherapy,
      userOverrideClassification = userOverride,
      detectedDesigns = multiLabelDesigns,
      isMultiLabelMixedDesign = multiLabelDesigns.size > 1,
      designUncertaintyAbstention = shouldAbstainForDesignUncertainty,
      abstentionReason = abstentionReason
    )
  }

  internal fun resolvePageNumber(text: String, offset: Int): Int {
    val prefix = text.substring(0, offset.coerceIn(0, text.length))
    val matches = Regex("\\[\\s*PAGE\\s+(\\d+)\\s*\\]", RegexOption.IGNORE_CASE).findAll(prefix).toList()
    return matches.lastOrNull()?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
  }

  internal fun expandToSentence(text: String, start: Int, end: Int): IntRange {
    var s = start.coerceIn(0, text.length)
    while (s > 0 && text[s - 1] != '\n' && !(text[s - 1] == '.' && s < text.length && text[s].isWhitespace())) {
      s--
    }
    var e = end.coerceIn(s, text.length)
    while (e < text.length && text[e] != '\n' && !(text[e] == '.' && (e + 1 == text.length || text[e + 1].isWhitespace()))) {
      e++
    }
    if (e < text.length && text[e] == '.') e++
    return s..e
  }
}
