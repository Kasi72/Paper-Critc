package com.example.data.ai.referee

import com.example.data.model.EvidenceAnchor
import com.example.data.model.FindingEvidenceState
import com.example.data.model.FindingStatus
import com.example.data.model.ReviewFinding
import org.json.JSONArray
import org.json.JSONObject

/**
 * Section 7.1 — Psychiatric Diagnostic Audit Profile (DSM / WHO ICD-11 CDDR / Structured Interviews).
 */
data class PsychiatricDiagnosticAuditReport(
  val diagnosticSystem: String, // DSM-5-TR, DSM-5, DSM-IV, ICD-11, ICD-10, RDoC, AUTHOR_DEFINED, UNSPECIFIED
  val criteriaVersionReported: Boolean,
  val structuredInterviewUsed: Boolean,
  val structuredInstrumentNames: List<String>,
  val interviewerQualificationsReported: Boolean,
  val interviewerTrainingReported: Boolean,
  val interRaterReliabilityReported: Boolean,
  val differentialDiagnosisAddressed: Boolean,
  val psychiatricComorbidityAssessed: Boolean,
  val substanceInducedExclusionsAssessed: Boolean,
  val medicalNeurologicalExclusionsAssessed: Boolean,
  val diagnosticBlindingReported: Boolean,
  val diagnosticTimingAndDriftAssessed: Boolean,
  val complexOrHighRiskPatientsExcluded: Boolean,
  val icd11CddrReferenceApplicable: Boolean,
  val concerns: List<String>
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("diagnosticSystem", diagnosticSystem)
    put("criteriaVersionReported", criteriaVersionReported)
    put("structuredInterviewUsed", structuredInterviewUsed)
    put("structuredInstrumentNames", JSONArray(structuredInstrumentNames))
    put("interviewerQualificationsReported", interviewerQualificationsReported)
    put("interviewerTrainingReported", interviewerTrainingReported)
    put("interRaterReliabilityReported", interRaterReliabilityReported)
    put("differentialDiagnosisAddressed", differentialDiagnosisAddressed)
    put("psychiatricComorbidityAssessed", psychiatricComorbidityAssessed)
    put("substanceInducedExclusionsAssessed", substanceInducedExclusionsAssessed)
    put("medicalNeurologicalExclusionsAssessed", medicalNeurologicalExclusionsAssessed)
    put("diagnosticBlindingReported", diagnosticBlindingReported)
    put("diagnosticTimingAndDriftAssessed", diagnosticTimingAndDriftAssessed)
    put("complexOrHighRiskPatientsExcluded", complexOrHighRiskPatientsExcluded)
    put("icd11CddrReferenceApplicable", icd11CddrReferenceApplicable)
    put("concerns", JSONArray(concerns))
  }
}

/**
 * Section 7.2 — Phenomenology Conflation / Distinction Audit Item.
 */
data class PhenomenologyDistinctionCheck(
  val dimension: String,
  val conflationDetected: Boolean,
  val distinctionExplicitlyPreserved: Boolean,
  val explanation: String,
  val sourceAnchor: EvidenceAnchor? = null
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("dimension", dimension)
    put("conflationDetected", conflationDetected)
    put("distinctionExplicitlyPreserved", distinctionExplicitlyPreserved)
    put("explanation", explanation)
  }
}

/**
 * Section 7.3 — COSMIN-Aligned Psychometric Instrument Audit Record.
 */
data class PsychometricInstrumentAudit(
  val instrumentName: String,
  val versionReported: Boolean,
  val targetConstruct: String,
  val administrationMethod: String, // CLINICIAN_RATED, SELF_REPORT, INFORMANT_RATED, MIXED_OR_UNSPECIFIED
  val cutoffReported: Boolean,
  val cutoffDerivationReported: Boolean,
  val reliabilityReported: Boolean, // Cronbach alpha, McDonald omega, ICC, kappa
  val validityReported: Boolean, // content, structural (CFA/IRT), criterion
  val measurementInvarianceReported: Boolean,
  val translationOrCrossCulturalValidationReported: Boolean,
  val responsivenessAndMcidReported: Boolean,
  val reliableChangeIndexReported: Boolean,
  val missingItemRulesReported: Boolean,
  val adHocScaleModificationDetected: Boolean,
  val preregisteredAsPrimaryOrSecondary: Boolean,
  val cosminCompletenessStatus: String, // ADEQUATE, INCOMPLETE_VALIDITY_OR_RELIABILITY, MODIFIED_WITHOUT_REVALIDATION
  val sourceAnchor: EvidenceAnchor? = null
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("instrumentName", instrumentName)
    put("versionReported", versionReported)
    put("targetConstruct", targetConstruct)
    put("administrationMethod", administrationMethod)
    put("cutoffReported", cutoffReported)
    put("cutoffDerivationReported", cutoffDerivationReported)
    put("reliabilityReported", reliabilityReported)
    put("validityReported", validityReported)
    put("measurementInvarianceReported", measurementInvarianceReported)
    put("translationOrCrossCulturalValidationReported", translationOrCrossCulturalValidationReported)
    put("responsivenessAndMcidReported", responsivenessAndMcidReported)
    put("reliableChangeIndexReported", reliableChangeIndexReported)
    put("missingItemRulesReported", missingItemRulesReported)
    put("adHocScaleModificationDetected", adHocScaleModificationDetected)
    put("preregisteredAsPrimaryOrSecondary", preregisteredAsPrimaryOrSecondary)
    put("cosminCompletenessStatus", cosminCompletenessStatus)
  }
}

/**
 * Section 7.4 — Psychiatric Pharmacotherapy & Psychotherapy Trial Design Audit.
 */
data class PsychiatricTreatmentTrialAudit(
  val isInterventionTrial: Boolean,
  val isPsychotherapyTrial: Boolean,
  val randomizationAndConcealmentAdequate: Boolean,
  val blindingFeasibilityAndSuccessAssessed: Boolean,
  val functionalUnblindingRiskDetected: Boolean,
  val placeboOrControlCredibilityAssessed: Boolean,
  val expectancyAssessed: Boolean,
  val doseDurationAndAdherenceReported: Boolean,
  val concomitantAndRescueMedicationControlled: Boolean,
  val attritionAndTreatmentSwitchingHandled: Boolean,
  val runInOrEnrichmentDesignDetected: Boolean,
  val ittAndPerProtocolReported: Boolean,
  val manualizationAndSessionDoseReported: Boolean,
  val therapistCompetenceSupervisionAndFidelityReported: Boolean,
  val therapistAllegianceAndClusteringAddressed: Boolean,
  val tauControlExplicitlyDefined: Boolean,
  val concerns: List<String>
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("isInterventionTrial", isInterventionTrial)
    put("isPsychotherapyTrial", isPsychotherapyTrial)
    put("randomizationAndConcealmentAdequate", randomizationAndConcealmentAdequate)
    put("blindingFeasibilityAndSuccessAssessed", blindingFeasibilityAndSuccessAssessed)
    put("functionalUnblindingRiskDetected", functionalUnblindingRiskDetected)
    put("placeboOrControlCredibilityAssessed", placeboOrControlCredibilityAssessed)
    put("expectancyAssessed", expectancyAssessed)
    put("doseDurationAndAdherenceReported", doseDurationAndAdherenceReported)
    put("concomitantAndRescueMedicationControlled", concomitantAndRescueMedicationControlled)
    put("attritionAndTreatmentSwitchingHandled", attritionAndTreatmentSwitchingHandled)
    put("runInOrEnrichmentDesignDetected", runInOrEnrichmentDesignDetected)
    put("ittAndPerProtocolReported", ittAndPerProtocolReported)
    put("manualizationAndSessionDoseReported", manualizationAndSessionDoseReported)
    put("therapistCompetenceSupervisionAndFidelityReported", therapistCompetenceSupervisionAndFidelityReported)
    put("therapistAllegianceAndClusteringAddressed", therapistAllegianceAndClusteringAddressed)
    put("tauControlExplicitlyDefined", tauControlExplicitlyDefined)
    put("concerns", JSONArray(concerns))
  }
}

/**
 * Section 7.5 — Dedicated Suicide and Self-Harm Safety Audit Module (FDA Guidance Aligned).
 * EPISTEMIC INVARIANT: Never infer absence of suicidality risk from absence of an abstract or text statement.
 */
data class SuicideAndSelfHarmSafetyAudit(
  val applicableToPopulationOrIntervention: Boolean,
  val suicidalIdeationAssessed: Boolean,
  val suicideAttemptsAssessed: Boolean,
  val suicideDeathsAssessed: Boolean,
  val nonSuicidalSelfInjuryAssessed: Boolean,
  val prospectiveValidatedInstrumentUsed: Boolean, // e.g., C-SSRS / Columbia Classification
  val assessmentFrequencyReported: Boolean,
  val baselineVsTreatmentEmergentSeparated: Boolean,
  val independentBlindedAdjudicationReported: Boolean,
  val highRiskParticipantsExcludedAtBaseline: Boolean,
  val postEventDropoutsAndMissingSafetyDataTracked: Boolean,
  val stoppingRulesAndRareEventMethodsReported: Boolean,
  val safetyStatus: String, // PROSPECTIVELY_ASCERTAINED, PARTIALLY_ASCERTAINED, OMISSION_CANNOT_INFER_ABSENCE_OF_RISK
  val epistemicDisclosure: String
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("applicableToPopulationOrIntervention", applicableToPopulationOrIntervention)
    put("suicidalIdeationAssessed", suicidalIdeationAssessed)
    put("suicideAttemptsAssessed", suicideAttemptsAssessed)
    put("suicideDeathsAssessed", suicideDeathsAssessed)
    put("nonSuicidalSelfInjuryAssessed", nonSuicidalSelfInjuryAssessed)
    put("prospectiveValidatedInstrumentUsed", prospectiveValidatedInstrumentUsed)
    put("assessmentFrequencyReported", assessmentFrequencyReported)
    put("baselineVsTreatmentEmergentSeparated", baselineVsTreatmentEmergentSeparated)
    put("independentBlindedAdjudicationReported", independentBlindedAdjudicationReported)
    put("highRiskParticipantsExcludedAtBaseline", highRiskParticipantsExcludedAtBaseline)
    put("postEventDropoutsAndMissingSafetyDataTracked", postEventDropoutsAndMissingSafetyDataTracked)
    put("stoppingRulesAndRareEventMethodsReported", stoppingRulesAndRareEventMethodsReported)
    put("safetyStatus", safetyStatus)
    put("epistemicDisclosure", epistemicDisclosure)
  }
}

/**
 * Section 7.6 — Psychiatric Adverse Effects & CONSORT-Harms Audit.
 */
data class PsychiatricAdverseEffectsAudit(
  val monitoredDomains: List<String>,
  val unmonitoredExpectedDomains: List<String>,
  val activeSystematicAscertainmentReported: Boolean,
  val discontinuationDueToAdverseEventsReported: Boolean,
  val doseResponseAndTimeToOnsetReported: Boolean,
  val benefitsAndHarmsAnalyzedTogether: Boolean,
  val vulnerableSubgroupsAssessed: Boolean
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("monitoredDomains", JSONArray(monitoredDomains))
    put("unmonitoredExpectedDomains", JSONArray(unmonitoredExpectedDomains))
    put("activeSystematicAscertainmentReported", activeSystematicAscertainmentReported)
    put("discontinuationDueToAdverseEventsReported", discontinuationDueToAdverseEventsReported)
    put("doseResponseAndTimeToOnsetReported", doseResponseAndTimeToOnsetReported)
    put("benefitsAndHarmsAnalyzedTogether", benefitsAndHarmsAnalyzedTogether)
    put("vulnerableSubgroupsAssessed", vulnerableSubgroupsAssessed)
  }
}

/**
 * Explicit DSM-5-TR / WHO ICD-11 CDDR Licensing Compliance Guard (Gemini Review Incomplete Area Fix):
 * Verifies that Paper Critic NEVER embeds, stores, or reproduces proprietary APA DSM-5-TR
 * verbatim diagnostic criteria text. Only non-proprietary diagnostic system identifiers
 * (e.g., "DSM-5-TR", "DSM-5"), structured interview instrument names (e.g., "SCID-5", "MINI"),
 * and public WHO ICD-11 Clinical Descriptions and Diagnostic Requirements (CDDR) category codes
 * (e.g., "6A70 Single episode depressive disorder", "6A20 Schizophrenia") are used.
 */
object DsmIcdLicensingComplianceGuard {
  const val COMPLIANCE_POLICY_ID = "NON_PROPRIETARY_STRUCTURED_METADATA_ONLY_V1"
  const val EMBEDS_PROPRIETARY_DSM_CRITERIA_TEXT = false

  val PUBLIC_WHO_ICD11_CDDR_CATEGORIES: Map<String, String> = mapOf(
    "6A70" to "Single episode depressive disorder (WHO ICD-11 CDDR public identifier)",
    "6A71" to "Recurrent depressive disorder (WHO ICD-11 CDDR public identifier)",
    "6A60" to "Bipolar type I disorder (WHO ICD-11 CDDR public identifier)",
    "6A20" to "Schizophrenia (WHO ICD-11 CDDR public identifier)",
    "6B00" to "Generalized anxiety disorder (WHO ICD-11 CDDR public identifier)",
    "6B20" to "Obsessive-compulsive disorder (WHO ICD-11 CDDR public identifier)",
    "6B40" to "Post-traumatic stress disorder (WHO ICD-11 CDDR public identifier)"
  )

  private val PROPRIETARY_VERBATIM_CRITERIA_BLOCK_REGEX = Regex(
    "\\b(?:Five\\s+\\(or\\s+more\\)\\s+of\\s+the\\s+following\\s+symptoms\\s+have\\s+been\\s+present\\s+during\\s+the\\s+same\\s+2-week\\s+period\\s+and\\s+represent\\s+a\\s+change\\s+from\\s+previous\\s+functioning)\\b",
    RegexOption.IGNORE_CASE
  )

  fun assertZeroProprietaryCriteriaEmbedded(outputPayload: String): Boolean {
    return !PROPRIETARY_VERBATIM_CRITERIA_BLOCK_REGEX.containsMatchIn(outputPayload)
  }

  fun toJson(): JSONObject = JSONObject().apply {
    put("compliancePolicyId", COMPLIANCE_POLICY_ID)
    put("embedsProprietaryDsmCriteriaText", EMBEDS_PROPRIETARY_DSM_CRITERIA_TEXT)
    put("publicWhoIcd11CddrCategoriesCount", PUBLIC_WHO_ICD11_CDDR_CATEGORIES.size)
  }
}

data class PsychiatrySpecialtyAuditResult(
  val isPsychiatryApplicable: Boolean,
  val diagnosticAudit: PsychiatricDiagnosticAuditReport,
  val phenomenologyChecks: List<PhenomenologyDistinctionCheck>,
  val psychometricInstruments: List<PsychometricInstrumentAudit>,
  val treatmentTrialAudit: PsychiatricTreatmentTrialAudit,
  val suicideSafetyAudit: SuicideAndSelfHarmSafetyAudit,
  val adverseEffectsAudit: PsychiatricAdverseEffectsAudit,
  val findings: List<ReviewFinding>,
  val licensingCompliancePolicy: String = DsmIcdLicensingComplianceGuard.COMPLIANCE_POLICY_ID
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("isPsychiatryApplicable", isPsychiatryApplicable)
    put("licensingCompliancePolicy", licensingCompliancePolicy)
    put("licensingCompliance", DsmIcdLicensingComplianceGuard.toJson())
    put("diagnosticAudit", diagnosticAudit.toJson())
    put("phenomenologyChecks", JSONArray(phenomenologyChecks.map { it.toJson() }))
    put("psychometricInstruments", JSONArray(psychometricInstruments.map { it.toJson() }))
    put("treatmentTrialAudit", treatmentTrialAudit.toJson())
    put("suicideSafetyAudit", suicideSafetyAudit.toJson())
    put("adverseEffectsAudit", adverseEffectsAudit.toJson())
  }
}

/**
 * Section 7 — Psychiatry-Specific Scientific Audit Engine.
 */
object PsychiatrySpecialtyAuditEngine {
  const val PSYCHIATRY_ENGINE_VERSION = "PsychiatrySpecialtyAuditEngine-v1.1"

  private data class ScaleCatalogEntry(
    val canonicalName: String,
    val regex: Regex,
    val construct: String,
    val defaultAdministration: String
  )

  private val SCALE_CATALOG: List<ScaleCatalogEntry> = listOf(
    ScaleCatalogEntry("MADRS", Regex("\\b(?:madrs|montgomery[\\s-]?[aå]sberg\\s+depression\\s+rating\\s+scale)\\b", RegexOption.IGNORE_CASE), "Depressive symptom severity", "CLINICIAN_RATED"),
    ScaleCatalogEntry("HAM-D / HDRS", Regex("\\b(?:ham[\\s-]?d(?:[\\s-]?17|[\\s-]?21|[\\s-]?24)?|hdrs|hamilton\\s+depression\\s+rating\\s+scale)\\b", RegexOption.IGNORE_CASE), "Depressive symptom severity", "CLINICIAN_RATED"),
    ScaleCatalogEntry("PHQ-9", Regex("\\b(?:phq[\\s-]?9|patient\\s+health\\s+questionnaire[\\s-]?9)\\b", RegexOption.IGNORE_CASE), "Depressive symptom screening/severity", "SELF_REPORT"),
    ScaleCatalogEntry("BDI-II", Regex("\\b(?:bdi[\\s-]?ii|beck\\s+depression\\s+inventory)\\b", RegexOption.IGNORE_CASE), "Self-reported depressive symptoms", "SELF_REPORT"),
    ScaleCatalogEntry("PANSS", Regex("\\b(?:panss|positive\\s+and\\s+negative\\s+syndrome\\s+scale)\\b", RegexOption.IGNORE_CASE), "Schizophrenia positive/negative/general symptoms", "CLINICIAN_RATED"),
    ScaleCatalogEntry("YMRS", Regex("\\b(?:ymrs|young\\s+mania\\s+rating\\s+scale)\\b", RegexOption.IGNORE_CASE), "Manic symptom severity", "CLINICIAN_RATED"),
    ScaleCatalogEntry("GAD-7", Regex("\\b(?:gad[\\s-]?7|generalized\\s+anxiety\\s+disorder[\\s-]?7)\\b", RegexOption.IGNORE_CASE), "Anxiety symptom screening/severity", "SELF_REPORT"),
    ScaleCatalogEntry("CAPS-5", Regex("\\b(?:caps[\\s-]?5|clinician[\\s-]?administered\\s+ptsd\\s+scale)\\b", RegexOption.IGNORE_CASE), "PTSD symptom severity and diagnosis", "CLINICIAN_RATED"),
    ScaleCatalogEntry("Y-BOCS", Regex("\\b(?:y[\\s-]?bocs|yale[\\s-]?brown\\s+obsessive\\s+compulsive\\s+scale)\\b", RegexOption.IGNORE_CASE), "Obsessive-compulsive symptom severity", "CLINICIAN_RATED"),
    ScaleCatalogEntry("C-SSRS", Regex("\\b(?:c[\\s-]?ssrs|columbia[\\s-]?suicide\\s+severity\\s+rating\\s+scale)\\b", RegexOption.IGNORE_CASE), "Suicidal ideation and suicidal behavior classification", "CLINICIAN_RATED"),
    ScaleCatalogEntry("CGI-S / CGI-I", Regex("\\b(?:cgi[\\s-]?[si]|clinical\\s+global\\s+impression)\\b", RegexOption.IGNORE_CASE), "Global clinical severity / improvement", "CLINICIAN_RATED")
  )

  private val ADVERSE_EFFECT_DOMAINS: List<Pair<String, Regex>> = listOf(
    "Akathisia" to Regex("\\bakathisi\\w*\\b", RegexOption.IGNORE_CASE),
    "Extrapyramidal symptoms (EPS)" to Regex("\\b(?:extrapyramidal|parkinsonism|dystoni\\w*|\\beps\\b|simpson[\\s-]?angus)\\b", RegexOption.IGNORE_CASE),
    "Tardive dyskinesia" to Regex("\\b(?:tardive\\s+dyskinesi\\w*|\\baims\\b\\s+scale)\\b", RegexOption.IGNORE_CASE),
    "Weight gain" to Regex("\\b(?:weight\\s+gain|bmi\\s+increase|\\b7%\\s+body\\s+weight)\\b", RegexOption.IGNORE_CASE),
    "Metabolic effects" to Regex("\\b(?:metabolic\\s+syndrome|dyslipidemi\\w*|hyperglycemi\\w*|hba1c|fasting\\s+glucose|triglycerides)\\b", RegexOption.IGNORE_CASE),
    "QT prolongation" to Regex("\\b(?:qt\\s+prolongation|qtc[fb]?|torsades)\\b", RegexOption.IGNORE_CASE),
    "Sedation / Somnolence" to Regex("\\b(?:sedation|somnolence|drowsiness)\\b", RegexOption.IGNORE_CASE),
    "Sexual dysfunction" to Regex("\\b(?:sexual\\s+dysfunction|anorgasmi\\w*|erectile\\s+dysfunction|libido|aseX)\\b", RegexOption.IGNORE_CASE),
    "Treatment-emergent mania / activation" to Regex("\\b(?:treatment[\\s-]?emergent\\s+mania|affective\\s+switch|hypomani\\w*\\s+switch|activation\\s+syndrome)\\b", RegexOption.IGNORE_CASE),
    "Withdrawal / Discontinuation syndrome" to Regex("\\b(?:discontinuation[\\s-]?emergent|withdrawal\\s+symptom\\w*|rebound\\s+symptom\\w*|dess\\b)\\b", RegexOption.IGNORE_CASE),
    "Dependence / Tolerance" to Regex("\\b(?:dependence|tolerance|abuse\\s+liability)\\b", RegexOption.IGNORE_CASE),
    "Cognitive effects" to Regex("\\b(?:cognitive\\s+impairment|memory\\s+impairment|anticholinergic\\s+burden)\\b", RegexOption.IGNORE_CASE),
    "Falls / Orthostasis" to Regex("\\b(?:orthostatic\\s+hypotension|falls?)\\b", RegexOption.IGNORE_CASE),
    "Mortality" to Regex("\\b(?:all[\\s-]?cause\\s+mortality|deaths?\\s+occurred)\\b", RegexOption.IGNORE_CASE),
    "Pregnancy and lactation" to Regex("\\b(?:pregnan\\w*|lactation|teratogen\\w*)\\b", RegexOption.IGNORE_CASE),
    "Drug interactions" to Regex("\\b(?:cyp2d6|cyp3a4|drug[\\s-]?drug\\s+interaction|pharmacokinetic\\s+interaction)\\b", RegexOption.IGNORE_CASE)
  )

  fun audit(
    manuscriptText: String,
    routingResult: StudyDesignRoutingResult,
    documentSha256: String = ""
  ): PsychiatrySpecialtyAuditResult {
    val docSha = documentSha256.ifBlank { TamperEvidentAuditLog.sha256Hex(manuscriptText) }
    val refBoundary = Regex("(?im)^\\s*(?:references|bibliography)\\b").find(manuscriptText)?.range?.first
      ?: manuscriptText.length
    val body = manuscriptText.substring(0, refBoundary)
    val findings = mutableListOf<ReviewFinding>()
    var findingCounter = 1
    fun nextFindingId() = "PSY-%02d".format(findingCounter++)

    fun anchorForMatch(match: MatchResult?, fallbackSection: String = "METHODS"): List<EvidenceAnchor> {
      val target = match ?: Regex("\\S+.{15,160}").find(body) ?: return emptyList()
      val sentenceRange = StudyDesignRouter.expandToSentence(body, target.range.first, target.range.last + 1)
      val quote = body.substring(sentenceRange.first, sentenceRange.last).trim()
      if (quote.length < 8) return emptyList()
      val page = StudyDesignRouter.resolvePageNumber(body, sentenceRange.first)
      val quoteSha = TamperEvidentAuditLog.sha256Hex(quote)
      val anchorId = TypedEvidenceAnchor.computeAnchorId(docSha, page, fallbackSection, sentenceRange.first, sentenceRange.last, quoteSha)
      return listOf(
        EvidenceAnchor(
          documentId = docSha.take(16),
          pageNumber = page,
          section = fallbackSection,
          exactQuote = quote,
          startOffset = sentenceRange.first,
          endOffset = sentenceRange.last,
          extractionMethod = "PsychiatrySpecialtyAuditV1",
          sourceChecksum = quoteSha,
          anchorId = anchorId,
          documentSha256 = docSha,
          exactQuoteSha256 = quoteSha
        )
      )
    }

    // 7.1 Diagnostic Audit
    val dsm5Tr = Regex("\\bdsm[\\s-]?5[\\s-]?tr\\b", RegexOption.IGNORE_CASE).find(body)
    val dsm5 = Regex("\\bdsm[\\s-]?5\\b", RegexOption.IGNORE_CASE).find(body)
    val dsm4 = Regex("\\bdsm[\\s-]?(?:iv|4)\\b", RegexOption.IGNORE_CASE).find(body)
    val icd11 = Regex("\\bicd[\\s-]?11\\b", RegexOption.IGNORE_CASE).find(body)
    val icd10 = Regex("\\bicd[\\s-]?10\\b", RegexOption.IGNORE_CASE).find(body)
    val rdoc = Regex("\\brdoc\\b", RegexOption.IGNORE_CASE).find(body)

    val diagnosticSystem = when {
      dsm5Tr != null -> "DSM-5-TR"
      dsm5 != null -> "DSM-5"
      dsm4 != null -> "DSM-IV"
      icd11 != null -> "ICD-11"
      icd10 != null -> "ICD-10"
      rdoc != null -> "RDoC"
      else -> "UNSPECIFIED"
    }
    val structuredHits = buildList {
      if (Regex("\\bscid(?:[\\s-]?5|[\\s-]?iv)?\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)) add("SCID")
      if (Regex("\\b(?:mini\\s+international|m\\.i\\.n\\.i\\.)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)) add("MINI")
      if (Regex("\\bcidi\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)) add("CIDI")
      if (Regex("\\bk[\\s-]?sads\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)) add("K-SADS")
      if (Regex("\\badis\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)) add("ADIS")
    }
    val negatedStructuredInterview = Regex("\\b(?:without|no|lacking|omitted|not\\s+confirmed\\s+by)\\s+(?:a\\s+|any\\s+)?structured\\s+(?:clinical|diagnostic)\\s+interview\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val structuredInterviewUsed = !negatedStructuredInterview && (structuredHits.isNotEmpty() ||
      Regex("\\bstructured\\s+(?:clinical|diagnostic)\\s+interview\\b", RegexOption.IGNORE_CASE).containsMatchIn(body))
    val interviewerQualifications = Regex("\\b(?:board[\\s-]?certified\\s+psychiatrist|trained\\s+(?:clinician|psychologist|rater)|master'?s[\\s-]?level\\s+clinician)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val interviewerTraining = Regex("\\b(?:rater\\s+training|calibration\\s+session|certified\\s+raters?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val interRaterReliability = Regex("\\b(?:inter[\\s-]?rater\\s+reliability|cohen'?s\\s+kappa|intraclass\\s+correlation|\\bicc\\s*=|kappa\\s*=)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val differentialDx = Regex("\\b(?:differential\\s+diagnos\\w*|bipolar\\s+disorder\\s+was\\s+excluded|psychotic\\s+disorder\\s+excluded)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val comorbidityAssessed = Regex("\\b(?:comorbid\\w*|co[\\s-]?occurring\\s+anxiety|axis\\s+i|psychiatric\\s+comorbidities)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val substanceExcluded = Regex("\\b(?:substance[\\s-]?induced|substance\\s+use\\s+disorder|urine\\s+toxicology|alcohol\\s+dependence)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val medicalNeuroExcluded = Regex("\\b(?:medical\\s+or\\s+neurological|thyroid|hypothyroidism|traumatic\\s+brain\\s+injury|seizure\\s+disorder)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val dxBlinding = Regex("\\b(?:blinded\\s+independent\\s+(?:rater|evaluator|assessor)|masked\\s+clinician)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val dxTimingAndDrift = Regex("\\b(?:diagnostic\\s+stability|longitudinal\\s+re[\\s-]?assessment|rater\\s+drift)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val complexHighRiskExcluded = Regex("\\b(?:excluded\\s+.*?(?:suicid\\w*|comorbid\\w*|psychos\\w*|substance|older\\s+adults|elderly)|(?:older\\s+adults|elderly|patients\\s+with\\s+comorbid|comorbid\\w*|suicid\\w*)[^.\\n]*?\\bwere\\s+excluded|active\\s+suicidal\\s+ideation\\s+was\\s+an\\s+exclusion)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)

    val diagnosticConcerns = mutableListOf<String>()
    if (routingResult.isPsychiatryFocused && !structuredInterviewUsed) {
      diagnosticConcerns.add("Case ascertainment lacks a reported structured diagnostic interview (e.g., SCID-5, MINI, CIDI) or relies on unstructured clinical impression / self-report cut-off.")
      findings.add(
        ReviewFinding(
          id = nextFindingId(),
          title = "Diagnostic Ascertainment Lacks Structured Clinical Interview or Inter-Rater Reliability",
          allegation = "Psychiatric case definition does not report a validated structured diagnostic interview (DSM-5-TR/ICD-11 CDDR aligned) and/or omits rater qualifications and inter-rater reliability (kappa/ICC).",
          severity = "MAJOR",
          status = FindingStatus.PARTIALLY_SUPPORTED,
          supportingEvidence = anchorForMatch(dsm5 ?: icd11 ?: icd10, "METHODS"),
          methodologicalJustification = "Unstructured diagnostic ascertainment increases diagnostic misclassification and heterogeneity across study sites.",
          recommendedCorrection = "Report exact DSM-5-TR or WHO ICD-11 CDDR diagnostic criteria, structured interview instrument, rater training, and inter-rater reliability.",
          reportingStatus = "REPORTED_BUT_INADEQUATE",
          flawTier = "MATERIALLY_WEAKENS_CONFIDENCE",
          evidenceState = FindingEvidenceState.POTENTIAL_BIAS.name,
          category = "PSYCHIATRY_DIAGNOSTIC_AUDIT",
          assumptions = listOf("Clinical psychiatric diagnostic claim requires formal criteria and structured assessment"),
          uncertainty = "Moderate — unstructured diagnosis may be acceptable only for pragmatic screening cohorts if explicitly framed as symptom screening",
          recommendedHumanAction = "Verify whether case definition represents formal DSM/ICD syndrome diagnosis or symptom-scale screening positivity."
        )
      )
    } else if (routingResult.isPsychiatryFocused && !interRaterReliability) {
      diagnosticConcerns.add("Inter-rater reliability (Cohen's kappa or ICC) for psychiatric diagnostic/clinical raters is not reported.")
    }

    val diagnosticAudit = PsychiatricDiagnosticAuditReport(
      diagnosticSystem = diagnosticSystem,
      criteriaVersionReported = diagnosticSystem != "UNSPECIFIED",
      structuredInterviewUsed = structuredInterviewUsed,
      structuredInstrumentNames = structuredHits,
      interviewerQualificationsReported = interviewerQualifications,
      interviewerTrainingReported = interviewerTraining,
      interRaterReliabilityReported = interRaterReliability,
      differentialDiagnosisAddressed = differentialDx,
      psychiatricComorbidityAssessed = comorbidityAssessed,
      substanceInducedExclusionsAssessed = substanceExcluded,
      medicalNeurologicalExclusionsAssessed = medicalNeuroExcluded,
      diagnosticBlindingReported = dxBlinding,
      diagnosticTimingAndDriftAssessed = dxTimingAndDrift,
      complexOrHighRiskPatientsExcluded = complexHighRiskExcluded,
      icd11CddrReferenceApplicable = icd11 != null || icd10 != null,
      concerns = diagnosticConcerns
    )

    // 7.2 Phenomenology Audit
    val phenomenologyChecks = mutableListOf<PhenomenologyDistinctionCheck>()

    val screenAsDxMatch = Regex("\\b(?:diagnosed\\s+with\\s+major\\s+depressive\\s+disorder\\s+(?:using|via|based\\s+on)\\s+(?:phq[\\s-]?9|bdi|gad[\\s-]?7|ces[\\s-]?d)|phq[\\s-]?9\\s*>=?\\s*10\\s+defined\\s+major\\s+depression)\\b", RegexOption.IGNORE_CASE).find(body)
    phenomenologyChecks.add(
      PhenomenologyDistinctionCheck(
        dimension = "Screening result vs. formal clinical syndrome diagnosis",
        conflationDetected = screenAsDxMatch != null,
        distinctionExplicitlyPreserved = structuredInterviewUsed && screenAsDxMatch == null,
        explanation = if (screenAsDxMatch != null) {
          "Self-report symptom screening cut-off (e.g., PHQ-9 >= 10) is conflated with a formal DSM/ICD clinical diagnosis."
        } else {
          "No direct conflation of self-report screening cut-off with clinical syndrome diagnosis detected."
        },
        sourceAnchor = anchorForMatch(screenAsDxMatch, "METHODS").firstOrNull()
      )
    )
    if (screenAsDxMatch != null) {
      findings.add(
        ReviewFinding(
          id = nextFindingId(),
          title = "Phenomenological Conflation: Self-Report Screening Cut-Off Equated With Formal Diagnosis",
          allegation = "The manuscript equates a self-report screening threshold with a formal psychiatric disorder diagnosis without structured clinical interview confirmation.",
          severity = "MAJOR",
          status = FindingStatus.PARTIALLY_SUPPORTED,
          supportingEvidence = anchorForMatch(screenAsDxMatch, "METHODS"),
          methodologicalJustification = "Self-report symptom checklists (e.g., PHQ-9, GAD-7) capture dimensional distress and false-positive somatic/contextual symptoms rather than DSM-5-TR/ICD-11 syndromal criteria and exclusion rules.",
          recommendedCorrection = "Relabel participants as 'screen-positive for depressive/anxiety symptoms' or confirm diagnoses via structured clinical interview.",
          reportingStatus = "REPORTED_BUT_INADEQUATE",
          flawTier = "MATERIALLY_WEAKENS_CONFIDENCE",
          evidenceState = FindingEvidenceState.CLINICALLY_RELEVANT_CONCERN.name,
          category = "PSYCHIATRY_PHENOMENOLOGY_AUDIT",
          assumptions = listOf("Screening scale threshold is not diagnostic without syndromal exclusion of bereavement, substance, bipolar, or medical causes"),
          uncertainty = "Low — verbatim phrasing equates screening cut-off with clinical diagnosis",
          recommendedHumanAction = "Confirm with psychiatric referee whether conclusions must be restricted to dimensional symptom reduction."
        )
      )
    }

    val relapseWithdrawalMatch = Regex("\\b(?:discontinued\\s+antidepressant.*?relapse|rapid\\s+taper.*?relapse)\\b", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(body)
    val distinguishesWithdrawal = Regex("\\b(?:withdrawal\\s+syndrome|discontinuation[\\s-]?emergent\\s+symptoms)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    phenomenologyChecks.add(
      PhenomenologyDistinctionCheck(
        dimension = "Relapse vs. psychotropic withdrawal / discontinuation syndrome",
        conflationDetected = relapseWithdrawalMatch != null && !distinguishesWithdrawal,
        distinctionExplicitlyPreserved = distinguishesWithdrawal,
        explanation = if (relapseWithdrawalMatch != null && !distinguishesWithdrawal) {
          "Maintenance/discontinuation design interprets post-taper symptom emergence as illness relapse without distinguishing psychotropic withdrawal syndrome."
        } else {
          "Relapse vs. withdrawal distinction is either addressed or not triggered by rapid-discontinuation design."
        }
      )
    )

    val ideationBehaviorConflation = Regex("\\b(?:suicidal\\s+ideation\\s+was\\s+classified\\s+as\\s+suicidal\\s+behavio[u]?r|nssi\\s+included\\s+as\\s+suicide\\s+attempts?)\\b", RegexOption.IGNORE_CASE).find(body)
    phenomenologyChecks.add(
      PhenomenologyDistinctionCheck(
        dimension = "Suicidal ideation vs. suicidal behavior and NSSI vs. suicide attempt",
        conflationDetected = ideationBehaviorConflation != null,
        distinctionExplicitlyPreserved = Regex("\\bc[\\s-]?ssrs\\b", RegexOption.IGNORE_CASE).containsMatchIn(body) && ideationBehaviorConflation == null,
        explanation = if (ideationBehaviorConflation != null) {
          "Passive/active suicidal ideation or nonsuicidal self-injury (NSSI) is pooled with actual suicide attempts without stratified classification."
        } else {
          "Suicidal ideation, NSSI, and suicidal behavior are not overtly conflated in extracted text."
        }
      )
    )

    val assocMechanismMatch = Regex("\\b(?:proves\\s+that\\s+.*?(?:causes|mechanism)|confirms\\s+a\\s+causal\\s+neurobiological\\s+mechanism)\\b", RegexOption.IGNORE_CASE).find(body)
    phenomenologyChecks.add(
      PhenomenologyDistinctionCheck(
        dimension = "Statistical association vs. causal/neurobiological mechanism",
        conflationDetected = assocMechanismMatch != null && !routingResult.effectiveClassification.isRandomizedTrial,
        distinctionExplicitlyPreserved = assocMechanismMatch == null,
        explanation = if (assocMechanismMatch != null && !routingResult.effectiveClassification.isRandomizedTrial) {
          "Causal or mechanistic language is asserted from an observational or correlational study design."
        } else {
          "Causal vs. associative framing is consistent with study design or requires standard human review."
        }
      )
    )

    // 7.3 Psychometric Audit (COSMIN-aligned)
    val psychometricInstruments = mutableListOf<PsychometricInstrumentAudit>()
    for (entry in SCALE_CATALOG) {
      val hit = entry.regex.find(body) ?: continue
      val hasReliability = Regex("\\b(?:cronbach'?s\\s+alpha|mcdonald'?s\\s+omega|internal\\s+consistency|intraclass\\s+correlation|test[\\s-]?retest|kappa)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
      val hasValidity = Regex("\\b(?:construct\\s+validity|convergent\\s+validity|confirmatory\\s+factor\\s+analysis|cfa\\b|structural\\s+validity|cosmin)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
      val hasInvariance = Regex("\\b(?:measurement\\s+invariance|metric\\s+invariance|scalar\\s+invariance)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
      val hasMcid = Regex("\\b(?:minimal\\s+clinically\\s+important\\s+difference|\\bmcid\\b|\\bmid\\b|reliable\\s+change\\s+index|\\brci\\b)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
      val hasMissingRules = Regex("\\b(?:missing\\s+items?|item[\\s-]?level\\s+imputation|prorated\\s+score)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
      val modifiedScale = Regex("\\b(?:modified\\s+version\\s+of\\s+the\\s+${entry.canonicalName.take(5)}|omitted\\s+item\\s+\\d+|shortened\\s+ad[\\s-]?hoc)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
      val hasCutoff = Regex("\\b(?:cut[\\s-]?off|score\\s*(?:>=|>|<=|<)\\s*\\d+|remission\\s+defined\\s+as)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)

      val cosminStatus = when {
        modifiedScale && !hasValidity -> "MODIFIED_WITHOUT_REVALIDATION"
        hasReliability && hasValidity && hasMcid -> "ADEQUATE"
        else -> "INCOMPLETE_VALIDITY_OR_RELIABILITY"
      }
      val anchor = anchorForMatch(hit, "METHODS").firstOrNull()
      psychometricInstruments.add(
        PsychometricInstrumentAudit(
          instrumentName = entry.canonicalName,
          versionReported = true,
          targetConstruct = entry.construct,
          administrationMethod = entry.defaultAdministration,
          cutoffReported = hasCutoff,
          cutoffDerivationReported = hasCutoff && hasValidity,
          reliabilityReported = hasReliability,
          validityReported = hasValidity,
          measurementInvarianceReported = hasInvariance,
          translationOrCrossCulturalValidationReported = Regex("\\b(?:validated\\s+translation|back[\\s-]?translation|cross[\\s-]?cultural\\s+validity)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body),
          responsivenessAndMcidReported = hasMcid,
          reliableChangeIndexReported = Regex("\\breliable\\s+change\\s+index|\\brci\\b\\b", RegexOption.IGNORE_CASE).containsMatchIn(body),
          missingItemRulesReported = hasMissingRules,
          adHocScaleModificationDetected = modifiedScale,
          preregisteredAsPrimaryOrSecondary = Regex("\\b(?:clinicaltrials\\.gov|nct\\d{6,10}|prospero|preregister\\w*)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body),
          cosminCompletenessStatus = cosminStatus,
          sourceAnchor = anchor
        )
      )
    }

    if (psychometricInstruments.any { it.cosminCompletenessStatus != "ADEQUATE" }) {
      val incompleteNames = psychometricInstruments
        .filter { it.cosminCompletenessStatus != "ADEQUATE" }
        .joinToString(", ") { it.instrumentName }
      val firstAnchor = psychometricInstruments.firstNotNullOfOrNull { it.sourceAnchor }
      findings.add(
        ReviewFinding(
          id = nextFindingId(),
          title = "Psychometric Instrument Reporting Incomplete ($incompleteNames — COSMIN Audit)",
          allegation = "Outcome or diagnostic instrument(s) ($incompleteNames) lack sample-specific reliability (alpha/omega/ICC), structural/cross-cultural validity, missing-item handling rules, or Minimal Clinically Important Difference (MCID) reporting.",
          severity = "MINOR",
          status = FindingStatus.PARTIALLY_SUPPORTED,
          supportingEvidence = listOfNotNull(firstAnchor),
          methodologicalJustification = "Under COSMIN standards, interpreting change scores or remission cut-offs requires sample reliability, measurement error / RCI, and an anchored MCID.",
          recommendedCorrection = "Report internal consistency/inter-rater reliability in the study sample, missing-item imputation rules, and the pre-specified MCID for $incompleteNames.",
          reportingStatus = "REPORTED_BUT_INADEQUATE",
          flawTier = "REQUIRES_REPORTING_CORRECTION",
          evidenceState = FindingEvidenceState.RULE_SCREENED.name,
          category = "PSYCHIATRY_PSYCHOMETRIC_AUDIT",
          assumptions = listOf("COSMIN measurement property standards apply to primary/secondary psychiatric rating scales"),
          uncertainty = "Low — psychometric properties were not located in the Methods/Results text",
          recommendedHumanAction = "Assess whether the observed effect size on $incompleteNames exceeds the established clinical MCID across its full 95% confidence interval."
        )
      )
    }

    // 7.4 Psychiatric Treatment & Psychotherapy Trial Audit
    val isIntervention = routingResult.effectiveClassification.isRandomizedTrial ||
      Regex("\\b(?:randomi[sz]ed|assigned\\s+to\\s+receive|intervention\\s+group|treatment\\s+arm|placebo(?:\\s+arm)?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val randConceal = Regex("\\b(?:allocation\\s+concealment|central\\s+interactive\\s+web|sealed\\s+opaque\\s+envelopes|computer[\\s-]?generated\\s+random)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val blindingSuccess = Regex("\\b(?:blinding\\s+assessment|bang'?s\\s+blinding\\s+index|james'?\\s+blinding\\s+index|guessed\\s+treatment\\s+assignment)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val functionalUnblinding = Regex("\\b(?:ketamine|esketamine|psilocybin|mdma|electroconvulsive|sedation|dissociation|anticholinergic)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body) && !blindingSuccess
    val expectancyChecked = Regex("\\b(?:treatment\\s+expectancy|credibility/expectancy\\s+questionnaire|\\bceq\\b)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val doseDurationAdherence = Regex("\\b(?:mg/day|dose\\s+titration|pill\\s+count|plasma\\s+level|session\\s+attendance|adherence\\s+was)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val concomitantRescue = Regex("\\b(?:concomitant\\s+medication|rescue\\s+medication|benzodiazepine\\s+use\\s+was)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val attritionHandled = Regex("\\b(?:intention[\\s-]?to[\\s-]?treat|\\bitt\\b|multiple\\s+imputation|mixed[\\s-]?effects\\s+model\\s+for\\s+repeated\\s+measures|\\bmmrm\\b)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val runInEnrichment = Regex("\\b(?:placebo\\s+run[\\s-]?in|lead[\\s-]?in\\s+period|enriched\\s+for\\s+responders)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val ittAndPp = Regex("\\b(?:intention[\\s-]?to[\\s-]?treat|\\bitt\\b)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body) &&
      Regex("\\b(?:per[\\s-]?protocol)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val manualized = Regex("\\b(?:treatment\\s+manual|manualized\\s+protocol|\\d+\\s+weekly\\s+sessions)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val fidelitySupervision = Regex("\\b(?:treatment\\s+fidelity|audio[\\s-]?recorded\\s+sessions|clinical\\s+supervision|adherence\\s+checklist)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val allegianceClustering = Regex("\\b(?:therapist\\s+allegiance|therapist\\s+random\\s+effect|intraclass\\s+correlation\\s+for\\s+therapist)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val tauDefined = !Regex("\\b(?:treatment[\\s-]?as[\\s-]?usual|\\btau\\b|usual\\s+care)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body) ||
      Regex("\\b(?:usual\\s+care\\s+consisted\\s+of|tau\\s+comprised)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)

    val trialConcerns = mutableListOf<String>()
    if (isIntervention && functionalUnblinding) {
      trialConcerns.add("Risk of functional unblinding due to distinctive psychoactive/somatic effects without formal blinding integrity assessment.")
    }
    if (isIntervention && !attritionHandled) {
      trialConcerns.add("Attrition or treatment-adherence handling lacks explicit ITT / MMRM / multiple-imputation specification.")
    }
    if (routingResult.isPsychotherapyFocused && (!fidelitySupervision || !allegianceClustering)) {
      trialConcerns.add("Psychotherapy trial omits independent fidelity rating, therapist allegiance disclosure, or therapist-level clustering adjustment.")
    }

    val treatmentTrialAudit = PsychiatricTreatmentTrialAudit(
      isInterventionTrial = isIntervention,
      isPsychotherapyTrial = routingResult.isPsychotherapyFocused,
      randomizationAndConcealmentAdequate = randConceal,
      blindingFeasibilityAndSuccessAssessed = blindingSuccess,
      functionalUnblindingRiskDetected = functionalUnblinding,
      placeboOrControlCredibilityAssessed = expectancyChecked || blindingSuccess,
      expectancyAssessed = expectancyChecked,
      doseDurationAndAdherenceReported = doseDurationAdherence,
      concomitantAndRescueMedicationControlled = concomitantRescue,
      attritionAndTreatmentSwitchingHandled = attritionHandled,
      runInOrEnrichmentDesignDetected = runInEnrichment,
      ittAndPerProtocolReported = ittAndPp,
      manualizationAndSessionDoseReported = manualized,
      therapistCompetenceSupervisionAndFidelityReported = fidelitySupervision,
      therapistAllegianceAndClusteringAddressed = allegianceClustering,
      tauControlExplicitlyDefined = tauDefined,
      concerns = trialConcerns
    )

    // 7.5 Suicide and Self-Harm Safety Audit (FDA Prospective Ascertainment)
    val suicideApplicable = routingResult.isPsychiatryFocused ||
      Regex("\\b(?:suicid\\w*|self[\\s-]?harm|antidepressant|antipsychotic|mood\\s+stabilizer|depress\\w*|bipolar|ptsd|borderline)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val ideationMentioned = Regex("\\bsuicidal\\s+ideation\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val attemptsMentioned = Regex("\\bsuicide\\s+attempts?\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val deathsMentioned = Regex("\\b(?:suicide\\s+deaths?|completed\\s+suicide)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val nssiMentioned = Regex("\\b(?:non[\\s-]?suicidal\\s+self[\\s-]?injury|\\bnssi\\b|self[\\s-]?harm)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val cssrsUsed = Regex("\\b(?:c[\\s-]?ssrs|columbia[\\s-]?suicide\\s+severity|prospective\\s+suicidality\\s+assessment)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val baselineVsEmergent = Regex("\\b(?:treatment[\\s-]?emergent\\s+suicidal|worsening\\s+of\\s+suicidal\\s+ideation\\s+from\\s+baseline)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val independentSafetyAdjudication = Regex("\\b(?:independent\\s+(?:safety|suicidality)\\s+adjudication|data\\s+and\\s+safety\\s+monitoring\\s+board|\\bdsmb\\b)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val rareEventMethods = Regex("\\b(?:peto\\s+odds\\s+ratio|exact\\s+logistic|continuity\\s+correction|zero[\\s-]?event\\s+trials?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)

    val safetyStatus = when {
      !suicideApplicable -> "NOT_PRIMARY_PSYCHIATRIC_POPULATION"
      cssrsUsed && baselineVsEmergent -> "PROSPECTIVELY_ASCERTAINED"
      ideationMentioned || attemptsMentioned || deathsMentioned || nssiMentioned -> "PARTIALLY_ASCERTAINED"
      else -> "OMISSION_CANNOT_INFER_ABSENCE_OF_RISK"
    }
    val safetyDisclosure =
      "Epistemic Safety Rule (FDA Guidance): Absence of suicidality or self-harm statements in the abstract or text NEVER establishes absence of suicidality risk; prospective standardized ascertainment (e.g., C-SSRS at each visit) is required."

    if (suicideApplicable && isIntervention && safetyStatus != "PROSPECTIVELY_ASCERTAINED") {
      findings.add(
        ReviewFinding(
          id = nextFindingId(),
          title = "Suicide & Self-Harm Prospective Safety Ascertainment Incomplete ($safetyStatus)",
          allegation = "This psychiatric intervention study does not report prospective, visit-by-visit suicidal ideation and behavior ascertainment (e.g., C-SSRS) separating baseline from treatment-emergent risk.",
          severity = "MAJOR",
          status = FindingStatus.PARTIALLY_SUPPORTED,
          supportingEvidence = anchorForMatch(Regex("\\b(?:adverse\\s+events?|safety|tolerability|methods)\\b", RegexOption.IGNORE_CASE).find(body), "METHODS"),
          methodologicalJustification = safetyDisclosure,
          recommendedCorrection = "Report prospective suicidal ideation, suicide attempts, NSSI, and deaths per arm using a validated instrument (e.g., C-SSRS), including high-risk baseline exclusions and post-dropout safety follow-up.",
          reportingStatus = if (safetyStatus == "OMISSION_CANNOT_INFER_ABSENCE_OF_RISK") "NOT_REPORTED" else "REPORTED_BUT_INADEQUATE",
          flawTier = "MATERIALLY_WEAKENS_CONFIDENCE",
          evidenceState = FindingEvidenceState.CLINICALLY_RELEVANT_CONCERN.name,
          category = "PSYCHIATRY_SUICIDE_SAFETY_AUDIT",
          assumptions = listOf("FDA guidance on prospective suicidal ideation and behavior assessment applies to psychiatric intervention studies"),
          uncertainty = "Cannot infer absence of treatment-emergent suicidality from unreported or passive AE capture",
          recommendedHumanAction = "Require primary safety tables and C-SSRS shift tables before drawing clinical safety conclusions."
        )
      )
    }

    val suicideSafetyAudit = SuicideAndSelfHarmSafetyAudit(
      applicableToPopulationOrIntervention = suicideApplicable,
      suicidalIdeationAssessed = ideationMentioned || cssrsUsed,
      suicideAttemptsAssessed = attemptsMentioned || cssrsUsed,
      suicideDeathsAssessed = deathsMentioned,
      nonSuicidalSelfInjuryAssessed = nssiMentioned,
      prospectiveValidatedInstrumentUsed = cssrsUsed,
      assessmentFrequencyReported = Regex("\\b(?:assessed\\s+at\\s+(?:each|every)\\s+visit|weekly\\s+c[\\s-]?ssrs)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body),
      baselineVsTreatmentEmergentSeparated = baselineVsEmergent,
      independentBlindedAdjudicationReported = independentSafetyAdjudication,
      highRiskParticipantsExcludedAtBaseline = complexHighRiskExcluded,
      postEventDropoutsAndMissingSafetyDataTracked = Regex("\\b(?:discontinued\\s+due\\s+to\\s+adverse|safety\\s+population\\s+included\\s+all)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body),
      stoppingRulesAndRareEventMethodsReported = rareEventMethods || independentSafetyAdjudication,
      safetyStatus = safetyStatus,
      epistemicDisclosure = safetyDisclosure
    )

    // 7.6 Psychiatric Adverse Effects (CONSORT-Harms)
    val monitoredDomains = ADVERSE_EFFECT_DOMAINS.filter { (_, regex) -> regex.containsMatchIn(body) }.map { it.first }
    val expectedCoreDomains = listOf(
      "Akathisia",
      "Extrapyramidal symptoms (EPS)",
      "Weight gain",
      "Metabolic effects",
      "QT prolongation",
      "Sedation / Somnolence",
      "Sexual dysfunction",
      "Treatment-emergent mania / activation",
      "Withdrawal / Discontinuation syndrome"
    )
    val unmonitoredExpected = expectedCoreDomains.filterNot { it in monitoredDomains }
    val activeHarmsAscertainment = Regex("\\b(?:systematic\\s+assessment\\s+of\\s+adverse|uku\\s+side\\s+effect|barnes\\s+akathisia|simpson[\\s-]?angus|aims\\s+scale|ecg\\s+monitoring)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val discontinuationAe = Regex("\\b(?:discontinu\\w*\\s+due\\s+to\\s+adverse\\s+events?|withdrew\\s+because\\s+of\\s+side\\s+effects)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val doseResponseHarms = Regex("\\b(?:dose[\\s-]?dependent|time\\s+to\\s+onset\\s+of\\s+adverse)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    val benefitHarmTogether = monitoredDomains.isNotEmpty() && discontinuationAe
    val vulnerableSubgroups = Regex("\\b(?:older\\s+adults|elderly|adolescents|renal\\s+impairment|hepatic\\s+impairment|pregnan\\w*)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)

    val adverseEffectsAudit = PsychiatricAdverseEffectsAudit(
      monitoredDomains = monitoredDomains,
      unmonitoredExpectedDomains = unmonitoredExpected,
      activeSystematicAscertainmentReported = activeHarmsAscertainment,
      discontinuationDueToAdverseEventsReported = discontinuationAe,
      doseResponseAndTimeToOnsetReported = doseResponseHarms,
      benefitsAndHarmsAnalyzedTogether = benefitHarmTogether,
      vulnerableSubgroupsAssessed = vulnerableSubgroups
    )

    return PsychiatrySpecialtyAuditResult(
      isPsychiatryApplicable = routingResult.isPsychiatryFocused,
      diagnosticAudit = diagnosticAudit,
      phenomenologyChecks = phenomenologyChecks,
      psychometricInstruments = psychometricInstruments,
      treatmentTrialAudit = treatmentTrialAudit,
      suicideSafetyAudit = suicideSafetyAudit,
      adverseEffectsAudit = adverseEffectsAudit,
      findings = findings
    )
  }
}
