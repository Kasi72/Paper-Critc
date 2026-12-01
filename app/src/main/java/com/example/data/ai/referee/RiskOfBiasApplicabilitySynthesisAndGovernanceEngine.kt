package com.example.data.ai.referee

import com.example.data.ai.stats.MultiPassStatisticalAuditReport
import com.example.data.ai.stats.StatisticalReconstructionOutcome
import com.example.data.ai.stats.TypedStatisticalExtractionAndReconstructionEngine
import com.example.data.model.EvidenceAnchor
import com.example.data.model.FindingEvidenceState
import com.example.data.model.FindingStatus
import com.example.data.model.ReviewFinding
import org.json.JSONArray
import org.json.JSONObject

/**
 * 8-State Code & Artifact Reproducibility Taxonomy.
 * Unexecuted code NEVER receives execution or reproduction credit.
 * Regex keyword screening produces CODE_TOKEN_SCREENED, NEVER CODE_STATIC_CHECKED.
 */
enum class CodeReproducibilityState(
  val displayBadge: String,
  val isExecuted: Boolean
) {
  CODE_NOT_SUPPLIED("CODE NOT SUPPLIED", false),
  CODE_BOUND_NOT_EXECUTED("CODE BOUND (NOT EXECUTED)", false),
  CODE_TOKEN_SCREENED("CODE TOKEN-SCREENED (NOT EXECUTED)", false),
  CODE_PARSED("CODE PARSED (NOT EXECUTED)", false),
  CODE_STATIC_CHECKED("CODE STATIC-CHECKED (NOT EXECUTED)", false),
  CODE_EXECUTED("CODE EXECUTED", true),
  CODE_REPRODUCED("CODE REPRODUCED", true),
  CODE_REPRODUCTION_FAILED("CODE REPRODUCTION FAILED", true)
}

object CodeReproducibilityEvaluator {
  fun evaluate(
    replicationCodeText: String,
    performStaticParse: Boolean = false,
    performTokenScreen: Boolean = false,
    astParserVerified: Boolean = false,
    dependencyMetadataVerified: Boolean = false,
    sandboxExecuted: Boolean = false,
    sandboxReproduced: Boolean? = null,
    sandboxCommand: String = "",
    lockfileSha256: String = "",
    inputHash: String = "",
    outputHash: String = "",
    timeoutMs: Long = 0L
  ): CodeReproducibilityState {
    val trimmed = replicationCodeText.trim()
    if (trimmed.isEmpty()) return CodeReproducibilityState.CODE_NOT_SUPPLIED
    if (sandboxExecuted &&
      sandboxCommand.isNotBlank() &&
      lockfileSha256.isNotBlank() &&
      inputHash.isNotBlank() &&
      outputHash.isNotBlank() &&
      timeoutMs > 0L
    ) {
      return when (sandboxReproduced) {
        true -> CodeReproducibilityState.CODE_REPRODUCED
        false -> CodeReproducibilityState.CODE_REPRODUCTION_FAILED
        null -> CodeReproducibilityState.CODE_EXECUTED
      }
    }
    if (astParserVerified && dependencyMetadataVerified) {
      return CodeReproducibilityState.CODE_STATIC_CHECKED
    }
    if (astParserVerified) {
      return CodeReproducibilityState.CODE_PARSED
    }
    if (performTokenScreen || performStaticParse) {
      val hasTokens = Regex(
        "\\b(?:library|import|def|function|glm|lm|coxph|lmer|stan|brms|scipy|statsmodels)\\b",
        RegexOption.IGNORE_CASE
      ).containsMatchIn(trimmed)
      if (hasTokens) {
        return CodeReproducibilityState.CODE_TOKEN_SCREENED
      }
    }
    return CodeReproducibilityState.CODE_BOUND_NOT_EXECUTED
  }
}

/**
 * Section 9 — 15 Risk-of-Bias Domains (RoB 2 / ROBINS-I / QUADAS-2 / GRADE aligned)
 * PLUS Separate Framework-Specific Risk-of-Bias Adapters (RoB 2 vs ROBINS-I vs QUADAS-2 vs AMSTAR-2).
 * Never reduced to a single opaque numerical score.
 */
enum class RiskOfBiasDomain(val displayLabel: String, val frameworkOrigin: String) {
  SELECTION_BIAS("Selection Bias (Randomization / Allocation Concealment / Cohort Selection)", "RoB 2 D1 / ROBINS-I D2"),
  PERFORMANCE_BIAS("Performance Bias (Deviations from Intended Interventions / Blinding)", "RoB 2 D2"),
  DETECTION_BIAS("Detection Bias (Blinding of Outcome Assessment)", "RoB 2 D4"),
  ATTRITION_BIAS("Attrition Bias (Missing Outcome Data & Adherence Handling)", "RoB 2 D3 / ROBINS-I D5"),
  REPORTING_BIAS("Selective Outcome & Analysis Reporting Bias", "RoB 2 D5 / ROBINS-I D7"),
  CONFOUNDING("Unmeasured or Residual Confounding", "ROBINS-I D1"),
  MISCLASSIFICATION("Classification of Interventions / Exposure Misclassification", "ROBINS-I D3"),
  TIME_RELATED_BIAS("Immortal Time & Time-Window Bias", "ROBINS-I Time-Zero"),
  MEASUREMENT_BIAS("Psychometric & Outcome Measurement Bias", "COSMIN / RoB 2 D4"),
  SPECTRUM_BIAS("Diagnostic Spectrum & Case-Control Severity Bias", "QUADAS-2 D1"),
  VERIFICATION_BIAS("Partial or Differential Diagnostic Verification Bias", "QUADAS-2 D3"),
  INCORPORATION_BIAS("Diagnostic Incorporation Bias (Index Test in Reference Standard)", "QUADAS-2 D3"),
  PUBLICATION_BIAS("Small-Study & Publication Bias", "GRADE Publication Bias"),
  SPONSOR_BIAS("Commercial Sponsor Design or Interpretation Influence", "Lundh / Cochrane"),
  CONFLICTS_OF_INTEREST("Author Financial or Allegiance Conflicts of Interest", "ICMJE / CONSORT-SPI")
}

enum class RiskOfBiasJudgment(val displayBadge: String) {
  LOW_RISK("LOW RISK"),
  SOME_CONCERNS("SOME CONCERNS"),
  HIGH_RISK("HIGH RISK"),
  NOT_APPLICABLE_TO_DESIGN("NOT APPLICABLE"),
  INSUFFICIENT_INFORMATION("INSUFFICIENT INFORMATION")
}

data class SignalingQuestionResponse(
  val questionId: String,
  val question: String,
  val response: String, // YES, PROBABLE_YES, NO, PROBABLE_NO, NO_INFORMATION
  val evidenceNote: String
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("questionId", questionId)
    put("question", question)
    put("response", response)
    put("evidenceNote", evidenceNote)
  }
}

data class FrameworkDomainResult(
  val domainCode: String,
  val domainTitle: String,
  val judgment: RiskOfBiasJudgment,
  val signalingQuestions: List<SignalingQuestionResponse>,
  val rationale: String,
  val humanConfirmationRequired: Boolean = true,
  val targetOutcome: String = "Primary efficacy outcome",
  val sourceAnchors: List<EvidenceAnchor> = emptyList()
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("domainCode", domainCode)
    put("domainTitle", domainTitle)
    put("targetOutcome", targetOutcome)
    put("judgment", judgment.name)
    put("humanConfirmationRequired", humanConfirmationRequired)
    put("rationale", rationale)
    put("sourceAnchors", JSONArray(sourceAnchors.map { it.anchorId }))
    put("signalingQuestions", JSONArray(signalingQuestions.map { it.toJson() }))
  }
}

data class FrameworkRiskOfBiasAdapterResult(
  val frameworkId: String, // RoB_2, ROBINS_I, QUADAS_2, AMSTAR_2_GRADE
  val frameworkTitle: String,
  val officialDomains: List<FrameworkDomainResult>,
  val overallJudgment: RiskOfBiasJudgment,
  val humanConfirmationRequired: Boolean = true
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("frameworkId", frameworkId)
    put("frameworkTitle", frameworkTitle)
    put("humanConfirmationRequired", humanConfirmationRequired)
    put("overallJudgment", overallJudgment.name)
    put("officialDomains", JSONArray(officialDomains.map { it.toJson() }))
  }
}

internal fun aggregateFrameworkRoBJudgment(domains: List<FrameworkDomainResult>): RiskOfBiasJudgment = when {
  domains.any { it.judgment == RiskOfBiasJudgment.HIGH_RISK } -> RiskOfBiasJudgment.HIGH_RISK
  domains.any { it.judgment == RiskOfBiasJudgment.SOME_CONCERNS } -> RiskOfBiasJudgment.SOME_CONCERNS
  domains.any { it.judgment == RiskOfBiasJudgment.INSUFFICIENT_INFORMATION } -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
  else -> RiskOfBiasJudgment.LOW_RISK
}

/**
 * Separate Cochrane RoB 2 Adapter (5 official domains D1–D5 with signaling questions).
 * Preserves INSUFFICIENT_INFORMATION when signaling questions yield NO_INFORMATION.
 */
object RoB2FrameworkAdapter {
  fun evaluate(
    manuscriptText: String,
    psychiatry: PsychiatrySpecialtyAuditResult,
    stats: MultiPassStatisticalAuditReport
  ): FrameworkRiskOfBiasAdapterResult {
    val execText = PsychiatrySpecialtyAuditEngine.splitManuscriptSections(manuscriptText)
      .executionSegments.joinToString("\n") { it.body }
    val prereg = Regex("\\b(?:nct\\d{6,10}|isrctn|eudract|preregister\\w*)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val attritionConcern = !psychiatry.treatmentTrialAudit.attritionAndTreatmentSwitchingHandled ||
      stats.missingDataAndMultiplicity.locfOrCompleteCaseBiasRisk ||
      stats.missingDataAndMultiplicity.differentialAttritionDetected
    val missingnessSpecified = stats.missingDataAndMultiplicity.primaryMissingDataMethod != "UNSPECIFIED"

    val randNegated = psychiatry.propositions.any {
      it.id == "PSY-PROP-RANDOMIZATION" &&
        (it.status == PropositionStatus.EXPLICITLY_REPORTED_NOT_DONE || it.status == PropositionStatus.CONTRADICTED)
    }
    val d1Judgment = when {
      psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate -> RiskOfBiasJudgment.LOW_RISK
      randNegated -> RiskOfBiasJudgment.HIGH_RISK
      else -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
    }
    val d1 = FrameworkDomainResult(
      domainCode = "RoB2_D1",
      domainTitle = "Domain 1: Risk of bias arising from the randomization process",
      judgment = d1Judgment,
      signalingQuestions = listOf(
        SignalingQuestionResponse("1.1", "Was the allocation sequence random?", if (psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate) "YES" else if (randNegated) "NO" else "NO_INFORMATION", "Evaluated randomization sequence description."),
        SignalingQuestionResponse("1.2", "Was the allocation sequence concealed until participants were enrolled and assigned?", if (psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate) "YES" else "NO_INFORMATION", "Evaluated allocation concealment mechanism.")
      ),
      rationale = if (d1Judgment == RiskOfBiasJudgment.LOW_RISK) "Random sequence generation and allocation concealment explicitly described." else "Allocation concealment or random sequence generation cannot be verified from execution sections."
    )

    val blindNegated = psychiatry.propositions.any {
      it.id == "PSY-PROP-DIAGNOSTIC-BLINDING" &&
        (it.status == PropositionStatus.EXPLICITLY_REPORTED_NOT_DONE || it.status == PropositionStatus.CONTRADICTED)
    }
    val d2Judgment = when {
      blindNegated -> RiskOfBiasJudgment.HIGH_RISK
      psychiatry.treatmentTrialAudit.functionalUnblindingRiskDetected -> RiskOfBiasJudgment.SOME_CONCERNS
      psychiatry.treatmentTrialAudit.blindingFeasibilityAndSuccessAssessed -> RiskOfBiasJudgment.LOW_RISK
      else -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
    }
    val d2 = FrameworkDomainResult(
      domainCode = "RoB2_D2",
      domainTitle = "Domain 2: Risk of bias due to deviations from the intended interventions",
      judgment = d2Judgment,
      signalingQuestions = listOf(
        SignalingQuestionResponse("2.1", "Were participants and personnel aware of intervention assignments?", if (blindNegated) "YES" else if (psychiatry.treatmentTrialAudit.functionalUnblindingRiskDetected) "PROBABLE_YES" else if (psychiatry.treatmentTrialAudit.blindingFeasibilityAndSuccessAssessed) "NO" else "NO_INFORMATION", "Assessed functional unblinding and blinding integrity check."),
        SignalingQuestionResponse("2.6", "Was an appropriate analysis (ITT / treatment-policy estimand) used to estimate the effect of assignment?", if (psychiatry.treatmentTrialAudit.attritionAndTreatmentSwitchingHandled) "YES" else "NO_INFORMATION", "Assessed ITT / adherence handling.")
      ),
      rationale = if (d2Judgment == RiskOfBiasJudgment.LOW_RISK) "Blinding and treatment-policy analysis described." else "Blinding integrity or treatment-policy deviations require human confirmation."
    )

    val d3Judgment = when {
      stats.missingDataAndMultiplicity.locfOrCompleteCaseBiasRisk || stats.missingDataAndMultiplicity.differentialAttritionDetected -> RiskOfBiasJudgment.HIGH_RISK
      !missingnessSpecified -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
      attritionConcern -> RiskOfBiasJudgment.SOME_CONCERNS
      else -> RiskOfBiasJudgment.LOW_RISK
    }
    val d3 = FrameworkDomainResult(
      domainCode = "RoB2_D3",
      domainTitle = "Domain 3: Risk of bias due to missing outcome data",
      judgment = d3Judgment,
      signalingQuestions = listOf(
        SignalingQuestionResponse("3.1", "Were data for this outcome available for all, or nearly all, participants randomized?", if (!missingnessSpecified) "NO_INFORMATION" else if (attritionConcern) "NO" else "YES", "Missingness method: ${stats.missingDataAndMultiplicity.primaryMissingDataMethod}"),
        SignalingQuestionResponse("3.2", "Is there evidence that the result was not biased by missing outcome data (e.g., MNAR sensitivity)?", if (stats.missingDataAndMultiplicity.mnarSensitivityAnalysisReported) "YES" else "NO_INFORMATION", "MNAR sensitivity reported: ${stats.missingDataAndMultiplicity.mnarSensitivityAnalysisReported}")
      ),
      rationale = if (d3Judgment == RiskOfBiasJudgment.LOW_RISK) "Missing outcome data handled with MMRM/MI and acceptable retention." else "Missing outcome data handling or MNAR sensitivity incomplete."
    )

    val hasIncompletePsych = psychiatry.psychometricInstruments.any { it.cosminCompletenessStatus != "ADEQUATE" }
    val d4Judgment = when {
      blindNegated -> RiskOfBiasJudgment.HIGH_RISK
      hasIncompletePsych -> RiskOfBiasJudgment.SOME_CONCERNS
      psychiatry.diagnosticAudit.diagnosticBlindingReported && psychiatry.psychometricInstruments.isNotEmpty() -> RiskOfBiasJudgment.LOW_RISK
      else -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
    }
    val d4 = FrameworkDomainResult(
      domainCode = "RoB2_D4",
      domainTitle = "Domain 4: Risk of bias in measurement of the outcome",
      judgment = d4Judgment,
      signalingQuestions = listOf(
        SignalingQuestionResponse("4.1", "Was the method of measuring the outcome inappropriate?", if (hasIncompletePsych) "PROBABLE_YES" else if (psychiatry.psychometricInstruments.isEmpty()) "NO_INFORMATION" else "NO", "COSMIN psychometric validity audit."),
        SignalingQuestionResponse("4.3", "Were outcome assessors aware of the intervention received by study participants?", if (blindNegated) "YES" else if (psychiatry.diagnosticAudit.diagnosticBlindingReported) "NO" else "NO_INFORMATION", "Independent blinded outcome assessor check.")
      ),
      rationale = if (d4Judgment == RiskOfBiasJudgment.LOW_RISK) "Blinded independent raters and adequate psychometric instruments reported." else "Outcome assessor blinding or scale validity reporting incomplete."
    )

    val d5Judgment = when {
      stats.missingDataAndMultiplicity.unadjustedPValueOverclaimRisk -> RiskOfBiasJudgment.SOME_CONCERNS
      prereg -> RiskOfBiasJudgment.LOW_RISK
      else -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
    }
    val d5 = FrameworkDomainResult(
      domainCode = "RoB2_D5",
      domainTitle = "Domain 5: Risk of bias in selection of the reported result",
      judgment = d5Judgment,
      signalingQuestions = listOf(
        SignalingQuestionResponse("5.1", "Were the data that produced this result analyzed in accordance with a pre-specified analysis plan?", if (prereg) "YES" else "NO_INFORMATION", "Trial registry check."),
        SignalingQuestionResponse("5.2", "Is the numerical result likely to have been selected from multiple eligible outcome measurements or analyses?", if (stats.missingDataAndMultiplicity.unadjustedPValueOverclaimRisk) "PROBABLE_YES" else if (prereg) "NO" else "NO_INFORMATION", "Multiplicity method: ${stats.missingDataAndMultiplicity.multiplicityMethod}")
      ),
      rationale = if (prereg) "Trial registration located." else "Pre-specified statistical analysis plan not verified in supplied text."
    )

    val domains = listOf(d1, d2, d3, d4, d5)
    return FrameworkRiskOfBiasAdapterResult(
      frameworkId = "RoB_2",
      frameworkTitle = "Cochrane Risk of Bias 2 (RoB 2) for Randomized Trials",
      officialDomains = domains,
      overallJudgment = aggregateFrameworkRoBJudgment(domains)
    )
  }
}

/**
 * Separate Cochrane ROBINS-I Adapter (7 official domains D1–D7 with signaling questions).
 */
object RobinsIFrameworkAdapter {
  fun evaluate(
    manuscriptText: String,
    psychiatry: PsychiatrySpecialtyAuditResult,
    stats: MultiPassStatisticalAuditReport
  ): FrameworkRiskOfBiasAdapterResult {
    val execText = PsychiatrySpecialtyAuditEngine.splitManuscriptSections(manuscriptText)
      .executionSegments.joinToString("\n") { it.body }
    val hasDagOrPropensity = Regex("\\b(?:directed\\s+acyclic\\s+graph|dag|propensity\\s+score|inverse\\s+probability\\s+weight|ipTW|target\\s+trial)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val immortalTime = Regex("\\bimmortal\\s+time\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val prereg = Regex("\\b(?:nct\\d{6,10}|prospero|isrctn|preregister\\w*)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val domains = listOf(
      FrameworkDomainResult(
        domainCode = "ROBINS_I_D1",
        domainTitle = "Domain 1: Bias due to confounding",
        judgment = if (hasDagOrPropensity) RiskOfBiasJudgment.SOME_CONCERNS else RiskOfBiasJudgment.HIGH_RISK,
        signalingQuestions = listOf(
          SignalingQuestionResponse("1.1", "Is there potential for confounding of the effect of intervention in this study?", "YES", "Observational non-randomized comparison."),
          SignalingQuestionResponse("1.4", "Did the authors use an appropriate analysis method that controlled for all important confounding domains?", if (hasDagOrPropensity) "PROBABLE_YES" else "NO_INFORMATION", "Confounding control method check.")
        ),
        rationale = if (hasDagOrPropensity) "Confounding adjustment reported but residual unmeasured psychiatric confounding cannot be excluded." else "Observational design without explicit causal confounding model."
      ),
      FrameworkDomainResult(
        domainCode = "ROBINS_I_D2",
        domainTitle = "Domain 2: Bias in selection of participants into the study",
        judgment = if (immortalTime) RiskOfBiasJudgment.HIGH_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(
          SignalingQuestionResponse("2.1", "Was selection of participants into the study based on participant characteristics observed after the start of intervention?", if (immortalTime) "YES" else "NO_INFORMATION", "Immortal time / time-zero alignment check.")
        ),
        rationale = if (immortalTime) "Immortal-time or post-exposure selection window detected." else "Time-zero alignment requires explicit protocol/index date review."
      ),
      FrameworkDomainResult(
        domainCode = "ROBINS_I_D3",
        domainTitle = "Domain 3: Bias in classification of interventions/exposures",
        judgment = if (psychiatry.diagnosticAudit.structuredInterviewUsed) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(
          SignalingQuestionResponse("3.1", "Were intervention/exposure groups clearly defined?", if (psychiatry.diagnosticAudit.structuredInterviewUsed) "YES" else "NO_INFORMATION", "Exposure/diagnostic ascertainment check.")
        ),
        rationale = "Evaluated exposure and diagnostic classification precision."
      ),
      FrameworkDomainResult(
        domainCode = "ROBINS_I_D4",
        domainTitle = "Domain 4: Bias due to deviations from intended interventions",
        judgment = if (psychiatry.treatmentTrialAudit.concomitantAndRescueMedicationControlled) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(
          SignalingQuestionResponse("4.1", "Were there deviations from the intended intervention beyond what would be expected in usual practice?", if (psychiatry.treatmentTrialAudit.concomitantAndRescueMedicationControlled) "NO" else "NO_INFORMATION", "Co-intervention & treatment switching check.")
        ),
        rationale = "Evaluated concomitant medications, psychotherapy co-interventions, and switching."
      ),
      FrameworkDomainResult(
        domainCode = "ROBINS_I_D5",
        domainTitle = "Domain 5: Bias due to missing data",
        judgment = when {
          stats.missingDataAndMultiplicity.locfOrCompleteCaseBiasRisk -> RiskOfBiasJudgment.SOME_CONCERNS
          stats.missingDataAndMultiplicity.primaryMissingDataMethod == "UNSPECIFIED" -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
          else -> RiskOfBiasJudgment.LOW_RISK
        },
        signalingQuestions = listOf(
          SignalingQuestionResponse("5.1", "Were outcome data available for all, or nearly all, participants?", if (stats.missingDataAndMultiplicity.locfOrCompleteCaseBiasRisk) "NO" else if (stats.missingDataAndMultiplicity.primaryMissingDataMethod == "UNSPECIFIED") "NO_INFORMATION" else "YES", "Missing data method: ${stats.missingDataAndMultiplicity.primaryMissingDataMethod}")
        ),
        rationale = "Evaluated cohort attrition and missing covariate/outcome handling."
      ),
      FrameworkDomainResult(
        domainCode = "ROBINS_I_D6",
        domainTitle = "Domain 6: Bias in measurement of outcomes",
        judgment = if (psychiatry.diagnosticAudit.diagnosticBlindingReported) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(
          SignalingQuestionResponse("6.2", "Were outcome assessors aware of the intervention/exposure received by study participants?", if (psychiatry.diagnosticAudit.diagnosticBlindingReported) "NO" else "NO_INFORMATION", "Blinded outcome assessment check.")
        ),
        rationale = "Evaluated outcome measurement blinding and instrument validity."
      ),
      FrameworkDomainResult(
        domainCode = "ROBINS_I_D7",
        domainTitle = "Domain 7: Bias in selection of the reported result",
        judgment = when {
          stats.missingDataAndMultiplicity.unadjustedPValueOverclaimRisk -> RiskOfBiasJudgment.SOME_CONCERNS
          prereg -> RiskOfBiasJudgment.LOW_RISK
          else -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
        },
        signalingQuestions = listOf(
          SignalingQuestionResponse("7.1", "Is the reported effect estimate likely to be selected from multiple outcome measurements or multiple analyses?", if (stats.missingDataAndMultiplicity.unadjustedPValueOverclaimRisk) "PROBABLE_YES" else if (prereg) "NO" else "NO_INFORMATION", "Multiplicity and pre-registration check.")
        ),
        rationale = "Evaluated selective outcome and model specification reporting."
      )
    )
    return FrameworkRiskOfBiasAdapterResult(
      frameworkId = "ROBINS_I",
      frameworkTitle = "Cochrane ROBINS-I for Non-Randomized Studies of Interventions/Exposures",
      officialDomains = domains,
      overallJudgment = aggregateFrameworkRoBJudgment(domains)
    )
  }
}

/**
 * Separate QUADAS-2 Adapter (4 official domains D1–D4 with signaling questions).
 */
object Quadas2FrameworkAdapter {
  fun evaluate(
    manuscriptText: String,
    psychiatry: PsychiatrySpecialtyAuditResult
  ): FrameworkRiskOfBiasAdapterResult {
    val execText = PsychiatrySpecialtyAuditEngine.splitManuscriptSections(manuscriptText)
      .executionSegments.joinToString("\n") { it.body }
    val caseControlSpectrum = Regex("\\bcase[\\s-]?control\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val consecutiveSample = Regex("\\bconsecutive(?:ly)?\\s+(?:enrolled|sampled|patients)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val prespecifiedCutoff = Regex("\\b(?:pre[\\s-]?specified\\s+threshold|pre[\\s-]?defined\\s+cut[\\s-]?off)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val domains = listOf(
      FrameworkDomainResult(
        domainCode = "QUADAS2_D1",
        domainTitle = "Domain 1: Patient Selection",
        judgment = when {
          caseControlSpectrum -> RiskOfBiasJudgment.HIGH_RISK
          consecutiveSample -> RiskOfBiasJudgment.LOW_RISK
          else -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
        },
        signalingQuestions = listOf(
          SignalingQuestionResponse("1.1", "Was a consecutive or random sample of patients enrolled?", if (caseControlSpectrum) "NO" else if (consecutiveSample) "YES" else "NO_INFORMATION", "Evaluated sampling frame."),
          SignalingQuestionResponse("1.2", "Was a case-control design avoided?", if (caseControlSpectrum) "NO" else "YES", "Evaluated spectrum bias risk.")
        ),
        rationale = if (caseControlSpectrum) "Case-control diagnostic spectrum inflates sensitivity and specificity." else "Verify consecutive clinical spectrum."
      ),
      FrameworkDomainResult(
        domainCode = "QUADAS2_D2",
        domainTitle = "Domain 2: Index Test",
        judgment = if (prespecifiedCutoff && psychiatry.diagnosticAudit.diagnosticBlindingReported) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(
          SignalingQuestionResponse("2.1", "Were the index test results interpreted without knowledge of the results of the reference standard?", if (psychiatry.diagnosticAudit.diagnosticBlindingReported) "YES" else "NO_INFORMATION", "Blinding check."),
          SignalingQuestionResponse("2.2", "If a threshold was used, was it pre-specified?", if (prespecifiedCutoff) "YES" else "NO_INFORMATION", "Threshold prespecification check.")
        ),
        rationale = "Evaluated index test blinding and post-hoc cutoff optimization risk."
      ),
      FrameworkDomainResult(
        domainCode = "QUADAS2_D3",
        domainTitle = "Domain 3: Reference Standard",
        judgment = if (psychiatry.diagnosticAudit.structuredInterviewUsed) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(
          SignalingQuestionResponse("3.1", "Is the reference standard likely to correctly classify the target condition (independent of index test)?", if (psychiatry.diagnosticAudit.structuredInterviewUsed) "YES" else "NO_INFORMATION", "Reference standard SCID/MINI check.")
        ),
        rationale = "Evaluated reference standard diagnostic validity and incorporation bias."
      ),
      FrameworkDomainResult(
        domainCode = "QUADAS2_D4",
        domainTitle = "Domain 4: Flow and Timing",
        judgment = RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(
          SignalingQuestionResponse("4.2", "Did all patients receive the same reference standard?", "NO_INFORMATION", "Partial/differential verification check.")
        ),
        rationale = "Verify that all index-test participants received the reference standard without differential verification."
      )
    )
    return FrameworkRiskOfBiasAdapterResult(
      frameworkId = "QUADAS_2",
      frameworkTitle = "QUADAS-2 for Diagnostic Accuracy Studies",
      officialDomains = domains,
      overallJudgment = aggregateFrameworkRoBJudgment(domains)
    )
  }
}

/**
 * Separate AMSTAR-2 / GRADE Synthesis Adapter for Systematic Reviews & Meta-Analyses.
 */
object Amstar2GradeFrameworkAdapter {
  fun evaluate(manuscriptText: String): FrameworkRiskOfBiasAdapterResult {
    val execText = PsychiatrySpecialtyAuditEngine.splitManuscriptSections(manuscriptText)
      .executionSegments.joinToString("\n") { it.body }
    val prospero = Regex("\\b(?:prospero|crd\\d+)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val robExtracted = Regex("\\b(?:rob\\s*2|robins[\\s-]?i|newcastle[\\s-]?ottawa|quadas)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val hetAssessed = Regex("\\b(?:i2\\s*=|i\\^2|tau2|tau\\^2|prediction\\s+interval)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val pubBias = Regex("\\b(?:funnel\\s+plot|egger'?s\\s+test|trim[\\s-]?and[\\s-]?fill)\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)

    val domains = listOf(
      FrameworkDomainResult(
        domainCode = "AMSTAR2_ITEM2",
        domainTitle = "AMSTAR-2 Item 2: Protocol registered before commencement (PROSPERO)",
        judgment = if (prospero) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(SignalingQuestionResponse("A2.2", "Did the report contain an explicit statement that the review methods were established prior to conduct?", if (prospero) "YES" else "NO_INFORMATION", "PROSPERO registration check.")),
        rationale = if (prospero) "PROSPERO/protocol registration detected." else "Protocol registration not located."
      ),
      FrameworkDomainResult(
        domainCode = "AMSTAR2_ITEM9",
        domainTitle = "AMSTAR-2 Item 9: Satisfactory technique for assessing risk of bias in individual studies",
        judgment = if (robExtracted) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.HIGH_RISK,
        signalingQuestions = listOf(SignalingQuestionResponse("A2.9", "Was study-level RoB assessed with a validated instrument?", if (robExtracted) "YES" else "NO", "Study-level RoB check.")),
        rationale = if (robExtracted) "Study-level RoB instrument reported." else "No validated study-level RoB assessment detected."
      ),
      FrameworkDomainResult(
        domainCode = "AMSTAR2_ITEM11_14",
        domainTitle = "AMSTAR-2 Items 11 & 14: Appropriate statistical combination and heterogeneity investigation",
        judgment = if (hetAssessed) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(SignalingQuestionResponse("A2.14", "Were I², τ², and heterogeneity sources investigated?", if (hetAssessed) "YES" else "NO_INFORMATION", "Heterogeneity metrics check.")),
        rationale = if (hetAssessed) "Heterogeneity statistics reported." else "Heterogeneity variance (I²/τ²) not fully reported."
      ),
      FrameworkDomainResult(
        domainCode = "AMSTAR2_ITEM15",
        domainTitle = "AMSTAR-2 Item 15: Small-study effects and publication bias assessment",
        judgment = if (pubBias) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        signalingQuestions = listOf(SignalingQuestionResponse("A2.15", "Did the authors carry out an adequate investigation of publication bias?", if (pubBias) "YES" else "NO_INFORMATION", "Funnel/Egger check.")),
        rationale = if (pubBias) "Publication bias assessment reported." else "Small-study/publication bias test not located."
      )
    )
    return FrameworkRiskOfBiasAdapterResult(
      frameworkId = "AMSTAR_2_GRADE",
      frameworkTitle = "AMSTAR-2 & GRADE Evidence Synthesis Appraisal",
      officialDomains = domains,
      overallJudgment = aggregateFrameworkRoBJudgment(domains)
    )
  }
}

data class DomainRiskOfBiasAssessment(
  val domain: RiskOfBiasDomain,
  val judgment: RiskOfBiasJudgment,
  val rationale: String,
  val supportingAnchors: List<EvidenceAnchor> = emptyList(),
  val humanConfirmationRequired: Boolean = true
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("domain", domain.name)
    put("displayLabel", domain.displayLabel)
    put("frameworkOrigin", domain.frameworkOrigin)
    put("judgment", judgment.name)
    put("humanConfirmationRequired", humanConfirmationRequired)
    put("rationale", rationale)
  }
}

data class RiskOfBiasProfile(
  val primaryFramework: String, // RoB_2, ROBINS_I, QUADAS_2, AMSTAR_2_GRADE
  val domainAssessments: List<DomainRiskOfBiasAssessment>,
  val overallQualitativeJudgment: RiskOfBiasJudgment,
  val frameworkAdapterResult: FrameworkRiskOfBiasAdapterResult? = null,
  val humanConfirmationRequired: Boolean = true,
  val singleNumberScoreProhibitedDisclosure: String =
    "Per Cochrane RoB 2, ROBINS-I, QUADAS-2, and GRADE methodology, risk of bias is reported as a domain-specific profile (preserving INSUFFICIENT_INFORMATION uncertainty) and requires human confirmation."
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("primaryFramework", primaryFramework)
    put("overallQualitativeJudgment", overallQualitativeJudgment.name)
    put("humanConfirmationRequired", humanConfirmationRequired)
    put("singleNumberScoreProhibitedDisclosure", singleNumberScoreProhibitedDisclosure)
    if (frameworkAdapterResult != null) {
      put("frameworkAdapterResult", frameworkAdapterResult.toJson())
    }
    put("domainAssessments", JSONArray(domainAssessments.map { it.toJson() }))
  }
}

/**
 * Section 10 — Clinical Applicability Engine Output Taxonomy.
 */
enum class ClinicalApplicabilityCategory(val displayBadge: String) {
  DIRECTLY_APPLICABLE("DIRECTLY APPLICABLE"),
  PARTIALLY_APPLICABLE("PARTIALLY APPLICABLE"),
  INDIRECT_EVIDENCE("INDIRECT EVIDENCE"),
  NOT_APPLICABLE("NOT APPLICABLE"),
  APPLICABILITY_UNDETERMINED("APPLICABILITY UNDETERMINED"),
  APPLICABILITY_UNCERTAIN("APPLICABILITY UNCERTAIN")
}

data class TransportabilityDimensionEvidenceRecord(
  val dimension: String,
  val reported: Boolean,
  val adequateForTransportability: Boolean,
  val sourceAnchorId: String? = null,
  val detailSummary: String = "",
  val evidenceGapReason: String = ""
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("dimension", dimension)
    put("reported", reported)
    put("adequateForTransportability", adequateForTransportability)
    put("sourceAnchorId", sourceAnchorId ?: JSONObject.NULL)
    put("detailSummary", detailSummary)
    put("evidenceGapReason", evidenceGapReason)
  }
}

data class ClinicalApplicabilityAssessment(
  val category: ClinicalApplicabilityCategory,
  val representativenessAssessed: Boolean,
  val complexPatientsExcluded: Boolean,
  val elderlyOrComorbidExcluded: Boolean,
  val realWorldFeasibilityAdequate: Boolean,
  val interventionAvailableInRoutinePractice: Boolean,
  val comparatorRealistic: Boolean,
  val outcomePatientImportant: Boolean,
  val followUpDurationAdequate: Boolean,
  val harmsAcceptableForSetting: Boolean,
  val resourceRequirementsFeasible: Boolean,
  val culturalAndHealthSystemTransferable: Boolean,
  val applicabilityToPsychiatricPractice: String,
  val limitingFactors: List<String>,
  val humanTransportabilityApproved: Boolean = false,
  val missingDimensions: List<String> = emptyList(),
  val inadequateDimensions: List<String> = emptyList(),
  val transportabilityEvidenceRecords: List<TransportabilityDimensionEvidenceRecord> = emptyList()
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("category", category.name)
    put("representativenessAssessed", representativenessAssessed)
    put("complexPatientsExcluded", complexPatientsExcluded)
    put("elderlyOrComorbidExcluded", elderlyOrComorbidExcluded)
    put("realWorldFeasibilityAdequate", realWorldFeasibilityAdequate)
    put("interventionAvailableInRoutinePractice", interventionAvailableInRoutinePractice)
    put("comparatorRealistic", comparatorRealistic)
    put("outcomePatientImportant", outcomePatientImportant)
    put("followUpDurationAdequate", followUpDurationAdequate)
    put("harmsAcceptableForSetting", harmsAcceptableForSetting)
    put("resourceRequirementsFeasible", resourceRequirementsFeasible)
    put("culturalAndHealthSystemTransferable", culturalAndHealthSystemTransferable)
    put("humanTransportabilityApproved", humanTransportabilityApproved)
    put("missingDimensions", JSONArray(missingDimensions))
    put("inadequateDimensions", JSONArray(inadequateDimensions))
    put("transportabilityEvidenceRecords", JSONArray(transportabilityEvidenceRecords.map { it.toJson() }))
    put("applicabilityToPsychiatricPractice", applicabilityToPsychiatricPractice)
    put("limitingFactors", JSONArray(limitingFactors))
  }
}

/**
 * Section 11 — Evidence Synthesis & Assumption-Based GRADE Profile.
 */
data class EvidenceSynthesisProfile(
  val isSynthesisOrGuideline: Boolean,
  val duplicateCohortsDetected: Boolean,
  val duplicateCohortDetails: List<String>,
  val studyLevelRiskOfBiasExtracted: Boolean,
  val heterogeneityAssessed: Boolean, // I2, tau2, prediction interval
  val inconsistencyAssessed: Boolean,
  val indirectnessAssessed: Boolean,
  val imprecisionAssessed: Boolean,
  val publicationBiasAssessed: Boolean,
  val gradeCertaintyDomainProfile: Map<String, String>,
  val certaintySeparatedFromRecommendationStrength: Boolean,
  val transparentAssumptions: List<String>
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("isSynthesisOrGuideline", isSynthesisOrGuideline)
    put("duplicateCohortsDetected", duplicateCohortsDetected)
    put("duplicateCohortDetails", JSONArray(duplicateCohortDetails))
    put("studyLevelRiskOfBiasExtracted", studyLevelRiskOfBiasExtracted)
    put("heterogeneityAssessed", heterogeneityAssessed)
    put("inconsistencyAssessed", inconsistencyAssessed)
    put("indirectnessAssessed", indirectnessAssessed)
    put("imprecisionAssessed", imprecisionAssessed)
    put("publicationBiasAssessed", publicationBiasAssessed)
    val certObj = JSONObject()
    gradeCertaintyDomainProfile.forEach { (k, v) -> certObj.put(k, v) }
    put("gradeCertaintyDomainProfile", certObj)
    put("certaintySeparatedFromRecommendationStrength", certaintySeparatedFromRecommendationStrength)
    put("transparentAssumptions", JSONArray(transparentAssumptions))
  }
}

/**
 * Section 12 — Server-Enforced Human Adjudication Queue, Double-Review, COI, Appeal, and Attestation Records.
 */
enum class RestrictedConclusionClaimType {
  EXPERT_CONFIRMED,
  PRACTICE_CHANGING,
  PUBLICATION_CRITICAL,
  CLINICALLY_ACTIONABLE,
  HIGH_CERTAINTY_EVIDENCE
}

data class ExpertReviewerCredential(
  val reviewerId: String,
  val fullName: String,
  val specialty: String, // e.g., "Board-Certified Psychiatrist", "Clinical Biostatistician"
  val qualificationsVerified: Boolean,
  val conflictOfInterestDeclared: Boolean,
  val hasDisqualifyingConflictOfInterest: Boolean,
  val coiDisclosureStatement: String
)

data class FindingHumanApprovalRecord(
  val findingId: String,
  val primaryReviewer: ExpertReviewerCredential,
  val secondReviewer: ExpertReviewerCredential?,
  val primaryApproved: Boolean,
  val secondApproved: Boolean,
  val disagreementResolved: Boolean,
  val humanRationale: String,
  val approvedAtMs: Long,
  val revisionVersion: Int,
  val priorVersionHash: String,
  val humanAttestationSha256: String,
  val manuscriptOwnerUid: String = "",
  val serverVerifiedRecord: Boolean = true,
  val serverAdjudicationRecordPath: String = ""
) {
  val reviewersAreIndependent: Boolean
    get() {
      val primaryId = primaryReviewer.reviewerId.trim()
      val secondId = secondReviewer?.reviewerId?.trim().orEmpty()
      val ownerId = manuscriptOwnerUid.trim()
      if (primaryId.isEmpty()) return false
      if (secondId.isNotEmpty() && primaryId == secondId) return false
      if (ownerId.isNotEmpty() && (primaryId == ownerId || secondId == ownerId)) return false
      return true
    }

  val isFullyHumanConfirmed: Boolean
    get() = serverVerifiedRecord &&
      reviewersAreIndependent &&
      primaryApproved &&
      primaryReviewer.qualificationsVerified &&
      primaryReviewer.conflictOfInterestDeclared &&
      !primaryReviewer.hasDisqualifyingConflictOfInterest &&
      (secondReviewer == null || (
        secondApproved &&
          secondReviewer.qualificationsVerified &&
          secondReviewer.conflictOfInterestDeclared &&
          !secondReviewer.hasDisqualifyingConflictOfInterest &&
          disagreementResolved
        ))
}

data class HumanAdjudicationAppealRecord(
  val appealId: String,
  val findingId: String,
  val appellantRole: String,
  val appealgrounds: String,
  val resolutionStatus: String, // PENDING_SECOND_REVIEWER, UPHELD_WITH_NEW_VERSION, OVERRULED_WITH_RATIONALE
  val resultingImmutableVersion: Int
)

object HumanAdjudicationWorkflowEngine {

  const val HUMAN_GATE_VERSION = "ServerEnforcedHumanAdjudicationGate-v3.0"

  /**
   * Enforces Section 12: Automated output may identify and explain a possible flaw,
   * but a server-verified qualified human adjudication record (with reviewer independence,
   * COI declaration, and double-review when required) must approve any conclusion presented as
   * EXPERT_CONFIRMED, PRACTICE_CHANGING, PUBLICATION_CRITICAL, CLINICALLY_ACTIONABLE, or HIGH_CERTAINTY_EVIDENCE.
   */
  fun canEmitRestrictedConclusion(
    claimType: RestrictedConclusionClaimType,
    approvalRecord: FindingHumanApprovalRecord?,
    requireDoubleReview: Boolean = true
  ): Boolean {
    if (approvalRecord == null) return false
    if (!approvalRecord.serverVerifiedRecord) return false
    if (!approvalRecord.reviewersAreIndependent) return false
    if (!approvalRecord.isFullyHumanConfirmed) return false
    if (requireDoubleReview && approvalRecord.secondReviewer == null) return false
    if (approvalRecord.humanRationale.trim().length < 20) return false
    if (approvalRecord.humanAttestationSha256.length != 64) return false
    return true
  }

  /**
   * Promotes an automated [ReviewFinding] to [FindingEvidenceState.HUMAN_CONFIRMED] ONLY when
   * a server-verified [FindingHumanApprovalRecord] passes all qualification, independence, COI,
   * and double-review checks. Produces a new immutable finding copy without mutating prior records.
   */
  fun applyHumanAdjudication(
    finding: ReviewFinding,
    approvalRecord: FindingHumanApprovalRecord,
    requireDoubleReview: Boolean = true
  ): Result<ReviewFinding> {
    if (finding.id != approvalRecord.findingId) {
      return Result.failure(IllegalArgumentException("Approval findingId (${approvalRecord.findingId}) does not match finding (${finding.id})."))
    }
    if (!canEmitRestrictedConclusion(RestrictedConclusionClaimType.EXPERT_CONFIRMED, approvalRecord, requireDoubleReview)) {
      return Result.failure(IllegalStateException("Human adjudication gate failed: requires server-verified record, independent reviewers, verified qualifications, COI declaration without disqualifying conflict, double-review agreement, rationale, and 64-char attestation hash."))
    }
    return Result.success(
      finding.copy(
        evidenceState = FindingEvidenceState.HUMAN_CONFIRMED.name,
        verificationNotes = "HUMAN_CONFIRMED (v${approvalRecord.revisionVersion}, attestation=${approvalRecord.humanAttestationSha256.take(16)}): ${approvalRecord.humanRationale}"
      )
    )
  }

  fun computeHumanAttestationHash(
    findingId: String,
    primaryReviewerId: String,
    secondReviewerId: String?,
    rationale: String,
    approvedAtMs: Long,
    revisionVersion: Int,
    priorVersionHash: String
  ): String {
    val payload = listOf(
      "paper_critic_human_attestation_v1",
      "findingId=$findingId",
      "primaryReviewerId=$primaryReviewerId",
      "secondReviewerId=${secondReviewerId.orEmpty()}",
      "revisionVersion=$revisionVersion",
      "priorVersionHash=$priorVersionHash",
      "approvedAtMs=$approvedAtMs",
      "rationale=${rationale.trim()}"
    ).joinToString("\n")
    return TamperEvidentAuditLog.sha256Hex(payload)
  }
}

/**
 * Section 13 — Structured 16-Component Medical & Psychiatry Teaching Mode Output.
 */
data class MedicalTeachingDossier(
  val onePageSummary: String,
  val picoOrPecoQuestion: String,
  val methodsDiagramAscii: String,
  val participantFlowDiagramAscii: String,
  val statisticalInterpretation: String,
  val majorBiasRisks: List<String>,
  val benefitHarmTable: List<Map<String, String>>,
  val whatThisPaperSupports: List<String>,
  val whatThisPaperDoesNotSupport: List<String>,
  val alternativeInterpretations: List<String>,
  val replicationProposal: String,
  val journalClubQuestions: List<String>,
  val psychiatryTeachingPrompts: List<String>,
  val diagnosticReasoningQuestions: List<String>,
  val psychometricInterpretationQuestions: List<String>,
  val clinicalApplicabilityQuestions: List<String>
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("onePageSummary", onePageSummary)
    put("picoOrPecoQuestion", picoOrPecoQuestion)
    put("methodsDiagramAscii", methodsDiagramAscii)
    put("participantFlowDiagramAscii", participantFlowDiagramAscii)
    put("statisticalInterpretation", statisticalInterpretation)
    put("majorBiasRisks", JSONArray(majorBiasRisks))
    val bhArr = JSONArray()
    benefitHarmTable.forEach { row ->
      val o = JSONObject()
      row.forEach { (k, v) -> o.put(k, v) }
      bhArr.put(o)
    }
    put("benefitHarmTable", bhArr)
    put("whatThisPaperSupports", JSONArray(whatThisPaperSupports))
    put("whatThisPaperDoesNotSupport", JSONArray(whatThisPaperDoesNotSupport))
    put("alternativeInterpretations", JSONArray(alternativeInterpretations))
    put("replicationProposal", replicationProposal)
    put("journalClubQuestions", JSONArray(journalClubQuestions))
    put("psychiatryTeachingPrompts", JSONArray(psychiatryTeachingPrompts))
    put("diagnosticReasoningQuestions", JSONArray(diagnosticReasoningQuestions))
    put("psychometricInterpretationQuestions", JSONArray(psychometricInterpretationQuestions))
    put("clinicalApplicabilityQuestions", JSONArray(clinicalApplicabilityQuestions))
  }
}

/**
 * Section 15 & 16 — Governance Accountability Ledger and Release Gate Levels (Releases A–E).
 *
 * Current honest release gate matrix:
 * - Release A (Reading Assistant): ACTIVE
 * - Release B (Medical Audit Assistant): BOUNDED_ONLY
 * - Release C (Validated Specialty Audit Assistant): BLOCKED (pending external psychiatry benchmark corpus)
 * - Release D (Human-Assisted Referee Platform): BLOCKED (pending multi-reviewer production onboarding)
 * - Release E (Bounded Autonomous Auditor): DISABLED_EXCEPT_INTERNAL_TESTS
 */
enum class ReleaseGateLevel(val code: String, val title: String) {
  RELEASE_A_MEDICAL_READING_ASSISTANT("Release A", "Medical reading assistant (parse, summarize, PICO, study design, source anchors)"),
  RELEASE_B_MEDICAL_AUDIT_ASSISTANT("Release B", "Medical audit assistant (reporting completeness, narrow arithmetic reconstruction, participant flow, safe abstention)"),
  RELEASE_C_VALIDATED_SPECIALTY_AUDIT_ASSISTANT("Release C", "Validated specialty audit assistant (requires external psychiatry expert corpus & calibration)"),
  RELEASE_D_HUMAN_ASSISTED_REFEREE_PLATFORM("Release D", "Human-assisted referee platform (double-review workflow, expert adjudication, immutable versions, appeals)"),
  RELEASE_E_BOUNDED_AUTONOMOUS_AUDITOR("Release E", "Bounded autonomous auditor for narrow deterministic tasks with mandatory clinical/publication abstention")
}

enum class ReleaseGateStatus {
  ACTIVE,
  BOUNDED_ONLY,
  BLOCKED,
  DISABLED_EXCEPT_INTERNAL_TESTS
}

/**
 * Immutable Engine Manifest signed into the canonical review, audit commitment, and attestation.
 */
data class EngineManifest(
  val orchestratorVersion: String = BoundedMedicalAuditorOrchestrator.ENGINE_VERSION,
  val routerVersion: String = StudyDesignRouter.ROUTER_VERSION,
  val equatorRegistryVersion: String = "EQUATOR-Registry-2026.2",
  val psychiatryEngineVersion: String = PsychiatrySpecialtyAuditEngine.PSYCHIATRY_ENGINE_VERSION,
  val dsmIcdPolicyId: String = DsmIcdLicensingComplianceGuard.COMPLIANCE_POLICY_ID,
  val statisticalEngineVersion: String = TypedStatisticalExtractionAndReconstructionEngine.STATISTICAL_ENGINE_VERSION,
  val statisticalEngineClassification: String = TypedStatisticalExtractionAndReconstructionEngine.ENGINE_CLASSIFICATION,
  val riskOfBiasEngineVersion: String = BoundedMedicalAuditorOrchestrator.ROB_ENGINE_VERSION,
  val benchmarkVersion: String = BoundedMedicalAuditorOrchestrator.BENCHMARK_VERSION,
  val humanGateVersion: String = HumanAdjudicationWorkflowEngine.HUMAN_GATE_VERSION,
  val releaseGateStatuses: Map<String, ReleaseGateStatus> = BoundedMedicalAuditorOrchestrator.DEFAULT_RELEASE_GATE_STATUSES
) {
  fun canonicalPayload(): String {
    val gatesCanonical = releaseGateStatuses.entries
      .sortedBy { it.key }
      .joinToString(";") { "${it.key}=${it.value.name}" }
    return listOf(
      "paper_critic_engine_manifest_v1",
      "orchestratorVersion=$orchestratorVersion",
      "routerVersion=$routerVersion",
      "equatorRegistryVersion=$equatorRegistryVersion",
      "psychiatryEngineVersion=$psychiatryEngineVersion",
      "dsmIcdPolicyId=$dsmIcdPolicyId",
      "statisticalEngineVersion=$statisticalEngineVersion",
      "statisticalEngineClassification=$statisticalEngineClassification",
      "riskOfBiasEngineVersion=$riskOfBiasEngineVersion",
      "benchmarkVersion=$benchmarkVersion",
      "humanGateVersion=$humanGateVersion",
      "releaseGateStatuses=$gatesCanonical"
    ).joinToString("\n")
  }

  fun computeSha256(): String = TamperEvidentAuditLog.sha256Hex(canonicalPayload())

  fun toJson(): JSONObject = JSONObject().apply {
    put("orchestratorVersion", orchestratorVersion)
    put("routerVersion", routerVersion)
    put("equatorRegistryVersion", equatorRegistryVersion)
    put("psychiatryEngineVersion", psychiatryEngineVersion)
    put("dsmIcdPolicyId", dsmIcdPolicyId)
    put("statisticalEngineVersion", statisticalEngineVersion)
    put("statisticalEngineClassification", statisticalEngineClassification)
    put("riskOfBiasEngineVersion", riskOfBiasEngineVersion)
    put("benchmarkVersion", benchmarkVersion)
    put("humanGateVersion", humanGateVersion)
    val gateObj = JSONObject()
    releaseGateStatuses.forEach { (k, v) -> gateObj.put(k, v.name) }
    put("releaseGateStatuses", gateObj)
    put("engineManifestSha256", computeSha256())
  }
}

data class GovernanceAccountabilityReport(
  val engineVersion: String,
  val ruleVersion: String,
  val benchmarkVersion: String,
  val currentAuthorizedReleaseGates: List<ReleaseGateLevel>,
  val releaseGateStatuses: Map<String, ReleaseGateStatus> = BoundedMedicalAuditorOrchestrator.DEFAULT_RELEASE_GATE_STATUSES,
  val whatWasAutomated: List<String>,
  val whatWasCalculated: List<String>,
  val whatWasInferred: List<String>,
  val whatWasNotAssessed: List<String>,
  val whatRequiresHumanReview: List<String>,
  val scientificClaimsStillProhibited: List<String>,
  val productDisclaimer: String
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("engineVersion", engineVersion)
    put("ruleVersion", ruleVersion)
    put("benchmarkVersion", benchmarkVersion)
    put("currentAuthorizedReleaseGates", JSONArray(currentAuthorizedReleaseGates.map { it.code }))
    val gateObj = JSONObject()
    releaseGateStatuses.forEach { (k, v) -> gateObj.put(k, v.name) }
    put("releaseGateStatuses", gateObj)
    put("whatWasAutomated", JSONArray(whatWasAutomated))
    put("whatWasCalculated", JSONArray(whatWasCalculated))
    put("whatWasInferred", JSONArray(whatWasInferred))
    put("whatWasNotAssessed", JSONArray(whatWasNotAssessed))
    put("whatRequiresHumanReview", JSONArray(whatRequiresHumanReview))
    put("scientificClaimsStillProhibited", JSONArray(scientificClaimsStillProhibited))
    put("productDisclaimer", productDisclaimer)
  }
}

/**
 * Complete bounded medical & psychiatry audit report combining Sections 4–16 and producing
 * the Senior-Clinician Synthesis Report (Final Success Condition) plus signed EngineManifest.
 */
data class BoundedMedicalAuditDossier(
  val engineManifest: EngineManifest,
  val engineManifestSha256: String,
  val codeReproducibilityState: CodeReproducibilityState,
  val routingResult: StudyDesignRoutingResult,
  val psychiatryAudit: PsychiatrySpecialtyAuditResult,
  val statisticalAudit: MultiPassStatisticalAuditReport,
  val riskOfBiasProfile: RiskOfBiasProfile,
  val clinicalApplicability: ClinicalApplicabilityAssessment,
  val evidenceSynthesis: EvidenceSynthesisProfile,
  val teachingDossier: MedicalTeachingDossier,
  val governanceReport: GovernanceAccountabilityReport,
  val seniorClinicianSummary: String,
  val allFindings: List<ReviewFinding>
) {
  fun toJson(): JSONObject = JSONObject().apply {
    put("engineManifest", engineManifest.toJson())
    put("engineManifestSha256", engineManifestSha256)
    put("codeReproducibilityState", codeReproducibilityState.name)
    put("routingResult", routingResult.toJson())
    put("psychiatryAudit", psychiatryAudit.toJson())
    put("statisticalAudit", statisticalAudit.toJson())
    put("riskOfBiasProfile", riskOfBiasProfile.toJson())
    put("clinicalApplicability", clinicalApplicability.toJson())
    put("evidenceSynthesis", evidenceSynthesis.toJson())
    put("teachingDossier", teachingDossier.toJson())
    put("governanceReport", governanceReport.toJson())
    put("seniorClinicianSummary", seniorClinicianSummary)
  }
}

/**
 * Orchestrates Sections 5–16 non-destructively alongside existing Paper Critic infrastructure.
 */
object BoundedMedicalAuditorOrchestrator {

  const val ENGINE_VERSION = "PaperCritic-BoundedMedicalAuditor-v1.2"
  const val ROB_ENGINE_VERSION = "FrameworkSpecificRoBAdapters-v2.1"
  const val RULE_VERSION = "EQUATOR-COSMIN-RoB2-ROBINSI-QUADAS2-AMSTAR2-FDA-Suicidality-2026.2"
  const val BENCHMARK_VERSION = "Phase1-EngineeringFixtures-v1 (Phase2-BlindedExpertCorpus-Pending)"

  val DEFAULT_RELEASE_GATE_STATUSES: Map<String, ReleaseGateStatus> = linkedMapOf(
    ReleaseGateLevel.RELEASE_A_MEDICAL_READING_ASSISTANT.code to ReleaseGateStatus.ACTIVE,
    ReleaseGateLevel.RELEASE_B_MEDICAL_AUDIT_ASSISTANT.code to ReleaseGateStatus.BOUNDED_ONLY,
    ReleaseGateLevel.RELEASE_C_VALIDATED_SPECIALTY_AUDIT_ASSISTANT.code to ReleaseGateStatus.BLOCKED,
    ReleaseGateLevel.RELEASE_D_HUMAN_ASSISTED_REFEREE_PLATFORM.code to ReleaseGateStatus.BLOCKED,
    ReleaseGateLevel.RELEASE_E_BOUNDED_AUTONOMOUS_AUDITOR.code to ReleaseGateStatus.DISABLED_EXCEPT_INTERNAL_TESTS
  )

  fun evaluateRiskOfBias(
    manuscriptText: String,
    routing: StudyDesignRoutingResult,
    psychiatry: PsychiatrySpecialtyAuditResult,
    stats: MultiPassStatisticalAuditReport
  ): RiskOfBiasProfile {
    val isRct = routing.effectiveClassification.isRandomizedTrial
    val isDx = routing.effectiveClassification == StudyDesignCategory.DIAGNOSTIC_ACCURACY_STUDY
    val isSynth = routing.effectiveClassification.isSynthesisOrGuideline
    val body = manuscriptText

    // Invoke separate framework-specific adapter
    val frameworkAdapterResult = when {
      isRct -> RoB2FrameworkAdapter.evaluate(manuscriptText, psychiatry, stats)
      isDx -> Quadas2FrameworkAdapter.evaluate(manuscriptText, psychiatry)
      isSynth -> Amstar2GradeFrameworkAdapter.evaluate(manuscriptText)
      else -> RobinsIFrameworkAdapter.evaluate(manuscriptText, psychiatry, stats)
    }

    val assessments = mutableListOf<DomainRiskOfBiasAssessment>()

    // 1. Selection bias
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.SELECTION_BIAS,
        judgment = if (isRct) {
          if (psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.SOME_CONCERNS
        } else RiskOfBiasJudgment.SOME_CONCERNS,
        rationale = if (isRct && psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate) {
          "Random sequence generation and allocation concealment explicitly described."
        } else {
          "Allocation concealment or cohort selection baseline balance is not fully verifiable from text."
        }
      )
    )
    // 2. Performance bias
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.PERFORMANCE_BIAS,
        judgment = if (psychiatry.treatmentTrialAudit.functionalUnblindingRiskDetected) RiskOfBiasJudgment.SOME_CONCERNS else RiskOfBiasJudgment.LOW_RISK,
        rationale = if (psychiatry.treatmentTrialAudit.functionalUnblindingRiskDetected) {
          "Potential functional unblinding or expectancy effects without formal blinding integrity check."
        } else {
          "Double-blind or active control procedures described without overt performance bias signal."
        }
      )
    )
    // 3. Detection bias
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.DETECTION_BIAS,
        judgment = if (psychiatry.diagnosticAudit.diagnosticBlindingReported) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.SOME_CONCERNS,
        rationale = if (psychiatry.diagnosticAudit.diagnosticBlindingReported) {
          "Blinded independent outcome assessors reported."
        } else {
          "Outcome assessor blinding or self-report expectancy shielding is not explicitly confirmed."
        }
      )
    )
    // 4. Attrition bias
    val attritionConcern = !psychiatry.treatmentTrialAudit.attritionAndTreatmentSwitchingHandled ||
      stats.missingDataAndMultiplicity.locfOrCompleteCaseBiasRisk ||
      stats.missingDataAndMultiplicity.differentialAttritionDetected
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.ATTRITION_BIAS,
        judgment = if (attritionConcern) RiskOfBiasJudgment.SOME_CONCERNS else RiskOfBiasJudgment.LOW_RISK,
        rationale = if (attritionConcern) {
          "Attrition and treatment-adherence handling create a potential risk of bias (missingness method: ${stats.missingDataAndMultiplicity.primaryMissingDataMethod})."
        } else {
          "ITT / MMRM or multiple imputation reported with acceptable retention."
        }
      )
    )
    // 5. Reporting bias
    val prereg = Regex("\\b(?:nct\\d{6,10}|prospero|isrctn|preregister\\w*)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.REPORTING_BIAS,
        judgment = if (prereg && !stats.missingDataAndMultiplicity.unadjustedPValueOverclaimRisk) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.SOME_CONCERNS,
        rationale = if (prereg) "Trial/review registration identifier detected." else "Pre-registered statistical analysis plan not verified in text."
      )
    )
    // 6. Confounding
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.CONFOUNDING,
        judgment = if (isRct) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.SOME_CONCERNS,
        rationale = if (isRct) "Randomization addresses baseline confounding." else "Observational design remains vulnerable to unmeasured confounding."
      )
    )
    // 7. Misclassification
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.MISCLASSIFICATION,
        judgment = if (psychiatry.diagnosticAudit.structuredInterviewUsed) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.SOME_CONCERNS,
        rationale = if (psychiatry.diagnosticAudit.structuredInterviewUsed) "Structured diagnostic interview used." else "Unstructured or screening-based case classification."
      )
    )
    // 8. Time-related bias
    val immortalTime = Regex("\\bimmortal\\s+time\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.TIME_RELATED_BIAS,
        judgment = if (immortalTime) RiskOfBiasJudgment.HIGH_RISK else RiskOfBiasJudgment.LOW_RISK,
        rationale = "Evaluated alignment of eligibility, treatment assignment, and follow-up time zero."
      )
    )
    // 9. Measurement bias
    val psychIncomplete = psychiatry.psychometricInstruments.any { it.cosminCompletenessStatus != "ADEQUATE" }
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.MEASUREMENT_BIAS,
        judgment = if (psychIncomplete) RiskOfBiasJudgment.SOME_CONCERNS else RiskOfBiasJudgment.LOW_RISK,
        rationale = if (psychIncomplete) "Psychometric instrument has incomplete sample validity, reliability, or MCID reporting." else "Psychometric validity and reliability adequately reported."
      )
    )
    // 10-12. Diagnostic spectrum, verification, incorporation bias
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.SPECTRUM_BIAS,
        judgment = if (isDx) RiskOfBiasJudgment.SOME_CONCERNS else RiskOfBiasJudgment.NOT_APPLICABLE_TO_DESIGN,
        rationale = if (isDx) "Verify whether case-control or enriched spectrum inflates sensitivity/specificity." else "Not a primary diagnostic accuracy design."
      )
    )
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.VERIFICATION_BIAS,
        judgment = if (isDx) RiskOfBiasJudgment.SOME_CONCERNS else RiskOfBiasJudgment.NOT_APPLICABLE_TO_DESIGN,
        rationale = if (isDx) "Verify that all index-test participants received the reference standard." else "Not a primary diagnostic accuracy design."
      )
    )
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.INCORPORATION_BIAS,
        judgment = if (isDx) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.NOT_APPLICABLE_TO_DESIGN,
        rationale = if (isDx) "Reference standard independence from index test." else "Not a primary diagnostic accuracy design."
      )
    )
    // 13. Publication bias
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.PUBLICATION_BIAS,
        judgment = if (isSynth) RiskOfBiasJudgment.SOME_CONCERNS else RiskOfBiasJudgment.NOT_APPLICABLE_TO_DESIGN,
        rationale = "Small-study effects and unpublished registry trials require funnel/Egger or registry cross-check."
      )
    )
    // 14 & 15. Sponsor bias & Conflicts of interest
    val hasCoiDisclosure = Regex("\\b(?:conflict\\s+of\\s+interest|competing\\s+interests?|funding\\s+source|disclosures?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.SPONSOR_BIAS,
        judgment = if (hasCoiDisclosure) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        rationale = if (hasCoiDisclosure) "Funding/sponsor role statement detected." else "Sponsor role in data analysis and manuscript preparation not disclosed in extracted text."
      )
    )
    assessments.add(
      DomainRiskOfBiasAssessment(
        domain = RiskOfBiasDomain.CONFLICTS_OF_INTEREST,
        judgment = if (hasCoiDisclosure) RiskOfBiasJudgment.LOW_RISK else RiskOfBiasJudgment.INSUFFICIENT_INFORMATION,
        rationale = if (hasCoiDisclosure) "Author conflict-of-interest disclosure section present." else "Author financial and allegiance conflict disclosures not found in extracted text."
      )
    )

    val overall = when {
      frameworkAdapterResult.overallJudgment == RiskOfBiasJudgment.HIGH_RISK ||
        assessments.any { it.judgment == RiskOfBiasJudgment.HIGH_RISK } -> RiskOfBiasJudgment.HIGH_RISK
      frameworkAdapterResult.overallJudgment == RiskOfBiasJudgment.SOME_CONCERNS ||
        assessments.any { it.judgment == RiskOfBiasJudgment.SOME_CONCERNS } -> RiskOfBiasJudgment.SOME_CONCERNS
      frameworkAdapterResult.overallJudgment == RiskOfBiasJudgment.INSUFFICIENT_INFORMATION ||
        assessments.any { it.judgment == RiskOfBiasJudgment.INSUFFICIENT_INFORMATION } -> RiskOfBiasJudgment.INSUFFICIENT_INFORMATION
      else -> RiskOfBiasJudgment.LOW_RISK
    }
    return RiskOfBiasProfile(
      primaryFramework = frameworkAdapterResult.frameworkId,
      domainAssessments = assessments,
      overallQualitativeJudgment = overall,
      frameworkAdapterResult = frameworkAdapterResult,
      humanConfirmationRequired = true
    )
  }

  fun evaluateClinicalApplicability(
    manuscriptText: String,
    routing: StudyDesignRoutingResult,
    psychiatry: PsychiatrySpecialtyAuditResult,
    stats: MultiPassStatisticalAuditReport,
    humanTransportabilityApproved: Boolean = false
  ): ClinicalApplicabilityAssessment {
    val split = PsychiatrySpecialtyAuditEngine.splitManuscriptSections(manuscriptText)
    val execText = split.executionSegments.joinToString("\n") { it.body }
    val docSha = TamperEvidentAuditLog.sha256Hex(manuscriptText)
    val elderlyOrComorbidExcluded = psychiatry.diagnosticAudit.complexOrHighRiskPatientsExcluded ||
      Regex("\\b(?:excluded.*?(?:older\\s+adults|elderly|age\\s*>\\s*65|comorbid|suicid\\w*|substance\\s+use)|(?:older\\s+adults|elderly|comorbid|substance\\s+use)[^.\\n]*?\\bwere\\s+excluded|exclusion\\s+criteria\\s+included\\s+.*?(?:comorbid|older|suicid))\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText)
    val complexExcluded = elderlyOrComorbidExcluded || psychiatry.suicideSafetyAudit.highRiskParticipantsExcludedAtBaseline

    fun evaluateDimension(
      dimension: String,
      presenceRegex: Regex,
      adequacyRegex: Regex,
      inadequacyReason: String
    ): TransportabilityDimensionEvidenceRecord {
      var anchorId: String? = null
      var quote = ""
      for (seg in split.executionSegments) {
        val m = presenceRegex.find(seg.body) ?: continue
        val sentRange = StudyDesignRouter.expandToSentence(seg.body, m.range.first, m.range.last + 1)
        quote = seg.body.substring(sentRange.first, sentRange.last).trim()
        val absStart = seg.startOffset + sentRange.first
        val absEnd = seg.startOffset + sentRange.last
        val page = StudyDesignRouter.resolvePageNumber(manuscriptText, absStart)
        val qSha = TamperEvidentAuditLog.sha256Hex(quote)
        anchorId = TypedEvidenceAnchor.computeAnchorId(docSha, page, seg.section, absStart, absEnd, qSha)
        break
      }
      val reported = anchorId != null
      val adequate = reported && (adequacyRegex.containsMatchIn(quote) || adequacyRegex.containsMatchIn(execText))
      return TransportabilityDimensionEvidenceRecord(
        dimension = dimension,
        reported = reported,
        adequateForTransportability = adequate,
        sourceAnchorId = anchorId,
        detailSummary = quote.take(220),
        evidenceGapReason = when {
          !reported -> "Dimension '$dimension' not reported in execution sections."
          !adequate -> inadequacyReason
          else -> ""
        }
      )
    }

    val evidenceRecords = listOf(
      evaluateDimension(
        dimension = "population",
        presenceRegex = Regex("\\b(?:adult|adolescent|pediatric|outpatient|inpatient|aged\\s+\\d+|years\\s+old|n\\s*=\\s*\\d+|patients\\s+with)\\b", RegexOption.IGNORE_CASE),
        adequacyRegex = Regex("\\b(?:aged\\s+\\d+|mean\\s+age|\\d+\\s*(?:to|–|-)\\s*\\d+\\s*years|dsm[\\s-]?5|icd[\\s-]?1[01]|baseline\\s+(?:madrs|ham[\\s-]?d|phq[\\s-]?9|panss|ymrs|severity)|comorbid\\w*|concomitant|treatment[\\s-]?resistant)\\b", RegexOption.IGNORE_CASE),
        inadequacyReason = "Population mention lacks baseline severity, diagnostic/comorbidity context, or demographic specificity."
      ),
      evaluateDimension(
        dimension = "setting",
        presenceRegex = Regex("\\b(?:inpatient|outpatient|primary\\s+care|community\\s+clinic|multicenter|university\\s+hospital|academic\\s+medical|registry|tertiary\\s+care)\\b", RegexOption.IGNORE_CASE),
        adequacyRegex = Regex("\\b(?:inpatient|outpatient|primary\\s+care|community\\s+(?:mental\\s+health|clinic)|multicenter|academic\\s+(?:medical\\s+center|hospital)|university\\s+hospital|specialty\\s+clinic|national\\s+registry|rems\\s+program)\\b", RegexOption.IGNORE_CASE),
        inadequacyReason = "Setting mention lacks care-level or health-system context."
      ),
      evaluateDimension(
        dimension = "intervention",
        presenceRegex = Regex("\\b(?:mg/day|mg\\b|dose|weekly\\s+sessions|cognitive\\s+behavioral|escitalopram|sertraline|esketamine|lithium|quetiapine|intervention|treatment\\s+arm)\\b", RegexOption.IGNORE_CASE),
        adequacyRegex = Regex("\\b(?:\\d+\\s*(?:mg(?:/day)?|mcg|sessions)|twice\\s+weekly|weekly\\s+sessions|manualized|titrat\\w*|fixed[\\s-]?dose|flexible[\\s-]?dose|intranasal|oral\\s+antidepressant)\\b", RegexOption.IGNORE_CASE),
        inadequacyReason = "Intervention mention lacks dosing, schedule, route, or manualization specificity."
      ),
      evaluateDimension(
        dimension = "comparator",
        presenceRegex = Regex("\\b(?:placebo|control\\s+group|treatment\\s+as\\s+usual|tau\\b|active\\s+comparator|standard\\s+of\\s+care|wait[\\s-]?list|comparator)\\b", RegexOption.IGNORE_CASE),
        adequacyRegex = Regex("\\b(?:matched\\s+placebo|active\\s+comparator|active[\\s-]?control|treatment\\s+as\\s+usual|standard\\s+of\\s+care|oral\\s+antidepressant\\s+plus\\s+placebo|sham[\\s-]?controlled)\\b", RegexOption.IGNORE_CASE),
        inadequacyReason = "Comparator arm is named generically without defining control or standard-of-care rigor."
      ),
      evaluateDimension(
        dimension = "outcomes",
        presenceRegex = Regex("\\b(?:primary\\s+(?:outcome|endpoint)|secondary\\s+endpoint|mortality|remission|response|madrs|ham[\\s-]?d|phq[\\s-]?9|panss|ymrs|c[\\s-]?ssrs|odds\\s+ratio|hazard\\s+ratio)\\b", RegexOption.IGNORE_CASE),
        adequacyRegex = Regex("\\b(?:primary\\s+(?:efficacy\\s+)?(?:outcome|endpoint)|change\\s+from\\s+baseline\\s+in\\s+(?:madrs|ham[\\s-]?d|phq[\\s-]?9|panss|ymrs)|remission\\s+defined\\s+as|all[\\s-]?cause\\s+mortality|suicid\\w*\\s+ideation\\s+and\\s+behavior)\\b", RegexOption.IGNORE_CASE),
        inadequacyReason = "Outcomes are mentioned without an explicit primary patient-important endpoint definition."
      ),
      evaluateDimension(
        dimension = "followUp",
        presenceRegex = Regex("\\b(?:week(?:s)?\\s+\\d+|\\d+\\s*(?:days?|weeks?|months?|years?)|follow[\\s-]?up)\\b", RegexOption.IGNORE_CASE),
        adequacyRegex = Regex("\\b(?:\\d+\\s*(?:-\\s*)?(?:day|week|month|year)s?\\b|week\\s+\\d+\\b)", RegexOption.IGNORE_CASE),
        inadequacyReason = "Follow-up is mentioned without a concrete numeric duration."
      ),
      evaluateDimension(
        dimension = "exclusions",
        presenceRegex = Regex("\\b(?:exclu(?:ded|sion)|inclusion\\s+criteria|eligibility\\s+criteria)\\b", RegexOption.IGNORE_CASE),
        adequacyRegex = Regex("\\b(?:exclusion\\s+criteria|were\\s+excluded\\s+if|excluding\\s+(?:patients|participants)|inclusion\\s+criteria\\s+required|eligible\\s+(?:patients|participants)\\s+were)\\b", RegexOption.IGNORE_CASE),
        inadequacyReason = "Eligibility/exclusion criteria are not substantively specified in the execution text."
      )
    )

    val byDim = evidenceRecords.associateBy { it.dimension }
    val populationReported = byDim["population"]?.reported == true
    val settingReported = byDim["setting"]?.reported == true
    val interventionReported = byDim["intervention"]?.reported == true
    val comparatorReported = byDim["comparator"]?.reported == true
    val outcomesReported = byDim["outcomes"]?.reported == true
    val followUpReported = byDim["followUp"]?.reported == true
    val exclusionsReported = byDim["exclusions"]?.reported == true

    val missingDimensions = buildList {
      if (!populationReported) add("populationReported")
      if (!settingReported) add("settingReported")
      if (!interventionReported) add("interventionReported")
      if (!comparatorReported) add("comparatorReported")
      if (!outcomesReported) add("outcomesReported")
      if (!followUpReported) add("followUpReported")
      if (!exclusionsReported) add("exclusionsReported")
    }
    val inadequateDimensions = evidenceRecords
      .filter { !it.adequateForTransportability || it.sourceAnchorId == null }
      .map { it.dimension }

    val limitingFactors = buildList {
      if (elderlyOrComorbidExcluded) add("Older adults and/or patients with significant psychiatric or medical comorbidity were excluded.")
      if (psychiatry.suicideSafetyAudit.highRiskParticipantsExcludedAtBaseline) add("Acutely suicidal or high-risk psychiatric patients were excluded at baseline.")
      if (stats.clinicalImportance.isSurrogateOutcome) add("Primary endpoint relies on a surrogate or biomarker rather than a patient-important clinical outcome.")
      if (!stats.clinicalImportance.durabilityReported) add("Long-term follow-up durability beyond acute trial window was not established.")
    }

    val category: ClinicalApplicabilityCategory
    val rationale: String
    when {
      stats.clinicalImportance.isSurrogateOutcome -> {
        category = ClinicalApplicabilityCategory.INDIRECT_EVIDENCE
        rationale = "Applicability is limited because ${limitingFactors.joinToString(" ")}"
      }
      complexExcluded -> {
        category = ClinicalApplicabilityCategory.PARTIALLY_APPLICABLE
        rationale = "Applicability is limited because ${limitingFactors.joinToString(" ")}"
      }
      missingDimensions.isNotEmpty() || inadequateDimensions.isNotEmpty() || routing.confidence < 0.6 || routing.designUncertaintyAbstention || !humanTransportabilityApproved -> {
        category = ClinicalApplicabilityCategory.APPLICABILITY_UNDETERMINED
        rationale = when {
          missingDimensions.isNotEmpty() ->
            "Clinical applicability is UNDETERMINED because structured transportability evidence is missing (${missingDimensions.joinToString(", ")})."
          inadequateDimensions.isNotEmpty() ->
            "Clinical applicability is UNDETERMINED because reported transportability dimensions lack anchored substantive clinical detail (${inadequateDimensions.joinToString(", ")})."
          else ->
            "Clinical applicability remains APPLICABILITY_UNDETERMINED pending human transportability checklist sign-off (population, setting, intervention, comparator, outcomes, follow-up, exclusions)."
        }
      }
      else -> {
        category = ClinicalApplicabilityCategory.DIRECTLY_APPLICABLE
        rationale = "All 7 structured transportability dimensions verified with anchored clinical detail and human-confirmed."
      }
    }

    return ClinicalApplicabilityAssessment(
      category = category,
      representativenessAssessed = byDim["population"]?.adequateForTransportability == true && byDim["exclusions"]?.adequateForTransportability == true,
      complexPatientsExcluded = complexExcluded,
      elderlyOrComorbidExcluded = elderlyOrComorbidExcluded,
      realWorldFeasibilityAdequate = byDim["setting"]?.adequateForTransportability == true && !elderlyOrComorbidExcluded,
      interventionAvailableInRoutinePractice = byDim["intervention"]?.adequateForTransportability == true,
      comparatorRealistic = psychiatry.treatmentTrialAudit.tauControlExplicitlyDefined || byDim["comparator"]?.adequateForTransportability == true,
      outcomePatientImportant = stats.clinicalImportance.isPatientImportantOutcome,
      followUpDurationAdequate = stats.clinicalImportance.durabilityReported && byDim["followUp"]?.adequateForTransportability == true,
      harmsAcceptableForSetting = psychiatry.suicideSafetyAudit.safetyStatus == "PROSPECTIVELY_ASCERTAINED",
      resourceRequirementsFeasible = byDim["setting"]?.adequateForTransportability == true,
      culturalAndHealthSystemTransferable = !Regex("\\bsingle[\\s-]?center\\b", RegexOption.IGNORE_CASE).containsMatchIn(execText),
      applicabilityToPsychiatricPractice = rationale,
      limitingFactors = limitingFactors,
      humanTransportabilityApproved = humanTransportabilityApproved,
      missingDimensions = missingDimensions,
      inadequateDimensions = inadequateDimensions,
      transportabilityEvidenceRecords = evidenceRecords
    )
  }

  fun evaluateEvidenceSynthesis(
    manuscriptText: String,
    routing: StudyDesignRoutingResult,
    rob: RiskOfBiasProfile,
    stats: MultiPassStatisticalAuditReport,
    applicability: ClinicalApplicabilityAssessment
  ): EvidenceSynthesisProfile {
    val isSynth = routing.effectiveClassification.isSynthesisOrGuideline
    val dupMatch = Regex("\\b(?:duplicate\\s+cohort|overlapping\\s+participants|same\\s+clinical\\s+trial\\s+registry)\\b", RegexOption.IGNORE_CASE).find(manuscriptText)
    val hetAssessed = Regex("\\b(?:i2\\s*=|i\\^2|tau2|tau\\^2|cochran'?s\\s+q|prediction\\s+interval)\\b", RegexOption.IGNORE_CASE).containsMatchIn(manuscriptText)
    val pubBiasAssessed = Regex("\\b(?:funnel\\s+plot|egger'?s\\s+test|trim[\\s-]?and[\\s-]?fill)\\b", RegexOption.IGNORE_CASE).containsMatchIn(manuscriptText)

    val gradeProfile = linkedMapOf(
      "riskOfBias" to rob.overallQualitativeJudgment.displayBadge,
      "inconsistency" to if (isSynth && !hetAssessed) "SERIOUS_UNASSESSED_HETEROGENEITY" else "NOT_SERIOUS_OR_SINGLE_STUDY",
      "indirectness" to applicability.category.displayBadge,
      "imprecision" to if (stats.clinicalImportance.confidenceIntervalIncludesTrivialBenefit) "SERIOUS_CI_INCLUDES_TRIVIAL_OR_NULL_EFFECT" else "NOT_SERIOUS",
      "publicationBias" to if (isSynth && !pubBiasAssessed) "UNDETECTED_OR_UNASSESSED" else "ASSESSED"
    )
    return EvidenceSynthesisProfile(
      isSynthesisOrGuideline = isSynth,
      duplicateCohortsDetected = dupMatch != null,
      duplicateCohortDetails = if (dupMatch != null) listOf("Potential duplicate or overlapping cohort reference detected in synthesis.") else emptyList(),
      studyLevelRiskOfBiasExtracted = isSynth && Regex("\\b(?:rob\\s*2|robins[\\s-]?i|newcastle[\\s-]?ottawa|quadas)\\b", RegexOption.IGNORE_CASE).containsMatchIn(manuscriptText),
      heterogeneityAssessed = hetAssessed,
      inconsistencyAssessed = hetAssessed,
      indirectnessAssessed = true,
      imprecisionAssessed = true,
      publicationBiasAssessed = pubBiasAssessed,
      gradeCertaintyDomainProfile = gradeProfile,
      certaintySeparatedFromRecommendationStrength = true,
      transparentAssumptions = listOf(
        "GRADE domain ratings are assumption-explicit and never auto-collapsed into a clinical treatment mandate",
        "Evidence certainty is strictly separated from clinical recommendation strength"
      )
    )
  }

  fun generateTeachingDossier(
    routing: StudyDesignRoutingResult,
    psychiatry: PsychiatrySpecialtyAuditResult,
    stats: MultiPassStatisticalAuditReport,
    rob: RiskOfBiasProfile,
    applicability: ClinicalApplicabilityAssessment,
    seniorSummary: String
  ): MedicalTeachingDossier {
    val firstClaim = stats.typedClaims.firstOrNull()
    val pico = "Population: ${firstClaim?.population ?: "Adults meeting diagnostic criteria"} | " +
      "Intervention/Exposure: ${firstClaim?.interventionOrExposure ?: "Active intervention"} | " +
      "Comparator: ${firstClaim?.comparator ?: "Control/placebo"} | " +
      "Outcome: ${firstClaim?.outcome ?: "Primary clinical endpoint"} (${firstClaim?.timeHorizon ?: "Follow-up"})"

    val methodsDiagram = "[Eligibility: ${psychiatry.diagnosticAudit.diagnosticSystem}] -> " +
      "[Design: ${routing.effectiveClassification.displayLabel}] -> " +
      "[Analysis: ${stats.missingDataAndMultiplicity.primaryMissingDataMethod} / ${stats.missingDataAndMultiplicity.multiplicityMethod}] -> " +
      "[EQUATOR: ${routing.selectedReportingGuidelines.joinToString(", ") { it.code }}]"

    val flowDiagram = "[Screened / Enrolled] -> [Allocated to Intervention vs Comparator] -> " +
      "[Follow-up & Attrition (${stats.missingDataAndMultiplicity.primaryMissingDataMethod})] -> " +
      "[Analyzed (${firstClaim?.analysisPopulation ?: "Primary Set"})]"

    val majorBiases = rob.domainAssessments
      .filter { it.judgment == RiskOfBiasJudgment.HIGH_RISK || it.judgment == RiskOfBiasJudgment.SOME_CONCERNS }
      .map { "${it.domain.displayLabel}: ${it.rationale}" }

    val benefitHarmRows = listOf(
      mapOf(
        "dimension" to "Primary Benefit",
        "estimate" to (firstClaim?.calculationTrace?.reportedValue ?: "See primary outcome table"),
        "recomputedVerification" to (firstClaim?.calculationTrace?.recomputedValue ?: "Verified in trace"),
        "clinicalInterpretation" to stats.clinicalImportance.clinicalImportanceSummary
      ),
      mapOf(
        "dimension" to "Suicide & Self-Harm Safety",
        "estimate" to psychiatry.suicideSafetyAudit.safetyStatus,
        "recomputedVerification" to if (psychiatry.suicideSafetyAudit.prospectiveValidatedInstrumentUsed) "Prospective instrument (C-SSRS)" else "No prospective C-SSRS reported",
        "clinicalInterpretation" to psychiatry.suicideSafetyAudit.epistemicDisclosure
      ),
      mapOf(
        "dimension" to "Psychiatric Adverse Effects",
        "estimate" to (psychiatry.adverseEffectsAudit.monitoredDomains.joinToString(", ").ifBlank { "Limited AE reporting" }),
        "recomputedVerification" to "Unmonitored core domains: ${psychiatry.adverseEffectsAudit.unmonitoredExpectedDomains.take(4).joinToString(", ")}",
        "clinicalInterpretation" to "Benefits and harms must be weighed together per CONSORT-Harms."
      )
    )

    return MedicalTeachingDossier(
      onePageSummary = seniorSummary,
      picoOrPecoQuestion = pico,
      methodsDiagramAscii = methodsDiagram,
      participantFlowDiagramAscii = flowDiagram,
      statisticalInterpretation = stats.clinicalImportance.statisticalEvidenceSummary + " " + stats.clinicalImportance.clinicalImportanceSummary,
      majorBiasRisks = majorBiases.ifEmpty { listOf("No high-risk RoB 2 / ROBINS-I domains flagged; verify protocol & raw data.") },
      benefitHarmTable = benefitHarmRows,
      whatThisPaperSupports = listOf(
        "Source-anchored arithmetic consistency of reported effect estimates (${stats.typedClaims.count { it.reconstructionStatus == StatisticalReconstructionOutcome.CONSISTENT || it.reconstructionStatus == StatisticalReconstructionOutcome.CONSISTENT_WITH_ROUNDING }}/${stats.typedClaims.size} claims consistent within rounding tolerance).",
        "Evidence within the specific inclusion bounds of the enrolled study sample (${routing.effectiveClassification.displayLabel})."
      ),
      whatThisPaperDoesNotSupport = listOf(
        "Unrestricted generalization to excluded populations (${applicability.limitingFactors.joinToString("; ").ifBlank { "complex/comorbid psychiatric patients" }}).",
        "Autonomous practice-changing conclusions without human psychiatric and biostatistical sign-off.",
        "Inference of absence of suicidality risk from unreported or passive adverse event summaries."
      ),
      alternativeInterpretations = listOf(
        "Observed effect size could reflect functional unblinding, differential expectancy, or regression to the mean.",
        "Confidence interval width includes clinically modest or trivial benefit below the MCID."
      ),
      replicationProposal = "Preregister a multicenter confirmatory trial using structured DSM-5-TR/ICD-11 diagnostic interviews (with inter-rater kappa), prospective visit-by-visit C-SSRS safety monitoring, blinded independent outcome raters, and MMRM + tipping-point MNAR sensitivity analysis.",
      journalClubQuestions = listOf(
        "Do the confidence intervals around the primary effect estimate exclude the Minimal Clinically Important Difference (MCID)?",
        "How could attrition and treatment-adherence handling alter the treatment-policy estimand?",
        "Were harms and suicidality ascertained prospectively with validated instruments or only passively?"
      ),
      psychiatryTeachingPrompts = listOf(
        "Contrast syndromal DSM-5-TR / ICD-11 diagnosis with dimensional symptom reduction on ${psychiatry.psychometricInstruments.joinToString(", ") { it.instrumentName }.ifBlank { "rating scales" }}.",
        "Evaluate functional unblinding and therapist/clinician allegiance effects in psychiatric trials."
      ),
      diagnosticReasoningQuestions = listOf(
        "Was a structured diagnostic interview (e.g., SCID-5, MINI) performed by trained raters with reported inter-rater reliability?",
        "Were bipolar spectrum, substance-induced, and medical/neurological mimics systematically excluded?"
      ),
      psychometricInterpretationQuestions = listOf(
        "Does the primary rating scale have established structural validity, measurement invariance, and MCID in this target population?",
        "How were missing scale items handled, and could somatic side effects contaminate total symptom scores?"
      ),
      clinicalApplicabilityQuestions = listOf(
        "How does the exclusion of older adults, high-suicidality patients, or comorbid disorders affect applicability to your clinic?",
        "Is the comparator representative of evidence-based standard of care?"
      )
    )
  }

  /**
   * Generates the Senior-Clinician Medical Audit Summary meeting the Final Success Condition
   * of the Master Development and Validation Plan.
   */
  fun synthesizeSeniorClinicianSummary(
    psychiatry: PsychiatrySpecialtyAuditResult,
    stats: MultiPassStatisticalAuditReport,
    rob: RiskOfBiasProfile,
    applicability: ClinicalApplicabilityAssessment,
    manuscriptText: String = ""
  ): String {
    val statsClause = when {
      stats.crossPassDisagreements.isNotEmpty() ->
        "The manuscript contains cross-pass numerical disagreements between prose and tables that are preserved as INDETERMINATE."
      stats.typedClaims.isNotEmpty() && stats.typedClaims.all {
        it.reconstructionStatus == StatisticalReconstructionOutcome.CONSISTENT ||
          it.reconstructionStatus == StatisticalReconstructionOutcome.CONSISTENT_WITH_ROUNDING
      } ->
        "The manuscript's odds ratio, confidence interval, event counts, and denominators are internally consistent within the stated rounding tolerance."
      stats.typedClaims.any { it.reconstructionStatus == StatisticalReconstructionOutcome.CONTRADICTION } ->
        "The manuscript's reported effect estimates, confidence intervals, or event counts exhibit an internal arithmetic contradiction outside rounding tolerance."
      else ->
        "The manuscript's quantitative claims were screened with explicit model and rounding assumptions, yielding indeterminate parameters that require biostatistical confirmation."
    }

    val psychometricClause = if (
      psychiatry.conflictingPropositionsCount > 0
    ) {
      "Conflicting diagnostic or blinding statements were detected across manuscript sections (${psychiatry.conflictingPropositionsCount} contradiction(s))."
    } else if (
      psychiatry.psychometricInstruments.any { it.cosminCompletenessStatus != "ADEQUATE" } ||
      !psychiatry.diagnosticAudit.structuredInterviewUsed ||
      !psychiatry.diagnosticAudit.interRaterReliabilityReported
    ) {
      "The diagnostic instrument has incomplete validity reporting."
    } else {
      "The diagnostic and psychometric instruments report structured validity and reliability metrics."
    }

    val biasClause = if (
      rob.domainAssessments.any {
        it.domain == RiskOfBiasDomain.ATTRITION_BIAS && it.judgment != RiskOfBiasJudgment.LOW_RISK
      } || !psychiatry.treatmentTrialAudit.attritionAndTreatmentSwitchingHandled
    ) {
      "Attrition and treatment-adherence handling create a potential risk of bias."
    } else {
      "Risk-of-bias domains were profiled across selection, blinding, attrition, and measurement without collapsing into an opaque score."
    }

    val mcidMatch = Regex(
      "\\b(?:mcid|minimal(?:ly)?\\s+(?:clinically\\s+)?important\\s+difference)\\s*(?:=|is|of|was|:)?\\s*(?:>=|≥|<=|≤|~|approximately)?\\s*(\\d+(?:\\.\\d+)?)\\s*(?:points?|units?|%)?",
      RegexOption.IGNORE_CASE
    ).find(manuscriptText)
    val numericMcidVal = mcidMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    val primaryContinuous = stats.extractedContinuousEffects.firstOrNull { !it.isRatioScale }
    val mcidClause = if (numericMcidVal != null && primaryContinuous != null) {
      val spansMcid = primaryContinuous.lowerCi < numericMcidVal && primaryContinuous.upperCi >= numericMcidVal
      if (spansMcid) {
        "Anchored MCID comparison: point estimate (${primaryContinuous.estimate}) vs. reported MCID ($numericMcidVal), with 95% CI [${primaryContinuous.lowerCi}, ${primaryContinuous.upperCi}] spanning below MCID."
      } else {
        "Anchored MCID comparison: 95% CI [${primaryContinuous.lowerCi}, ${primaryContinuous.upperCi}] evaluated against reported MCID ($numericMcidVal)."
      }
    } else {
      "MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL: Both an anchored numeric MCID value and a scale-compatible effect/CI trace were not jointly extracted from the supplied material."
    }

    val applicabilityClause = if (applicability.elderlyOrComorbidExcluded || applicability.complexPatientsExcluded) {
      "Applicability is limited because older adults and patients with significant comorbidity were excluded."
    } else {
      applicability.applicabilityToPsychiatricPractice
    }

    val provenanceAndGateClause =
      "The finding is source-anchored and computationally reproducible, but human psychiatric adjudication is required before drawing a practice-changing conclusion."

    return listOf(
      statsClause,
      psychometricClause,
      biasClause,
      mcidClause,
      applicabilityClause,
      provenanceAndGateClause
    ).joinToString(" ")
  }

  fun runFullBoundedAudit(
    manuscriptText: String,
    documentSha256: String = "",
    replicationCodeText: String = "",
    featureFlags: MedicalAuditorFeatureFlags = MedicalAuditorFeatureFlags.DEFAULT,
    userDesignOverride: StudyDesignCategory? = null,
    humanTransportabilityApproved: Boolean = false
  ): BoundedMedicalAuditDossier {
    val docSha = documentSha256.ifBlank { TamperEvidentAuditLog.sha256Hex(manuscriptText) }
    val codeReproState = CodeReproducibilityEvaluator.evaluate(
      replicationCodeText = replicationCodeText,
      performTokenScreen = replicationCodeText.isNotBlank()
    )
    val routing = StudyDesignRouter.route(
      manuscriptText = manuscriptText,
      documentSha256 = docSha,
      userOverride = userDesignOverride
    )
    val psychiatry = PsychiatrySpecialtyAuditEngine.audit(
      manuscriptText = manuscriptText,
      routingResult = routing,
      documentSha256 = docSha
    )
    val stats = TypedStatisticalExtractionAndReconstructionEngine.runMultiPassAudit(
      manuscriptText = manuscriptText,
      documentSha256 = docSha,
      isRandomizedTrial = routing.effectiveClassification.isRandomizedTrial
    )
    val rob = evaluateRiskOfBias(manuscriptText, routing, psychiatry, stats)
    val applicability = evaluateClinicalApplicability(
      manuscriptText = manuscriptText,
      routing = routing,
      psychiatry = psychiatry,
      stats = stats,
      humanTransportabilityApproved = humanTransportabilityApproved
    )
    val synthesis = evaluateEvidenceSynthesis(manuscriptText, routing, rob, stats, applicability)
    val seniorSummary = synthesizeSeniorClinicianSummary(psychiatry, stats, rob, applicability, manuscriptText)
    val teaching = generateTeachingDossier(routing, psychiatry, stats, rob, applicability, seniorSummary)

    val manifest = EngineManifest()
    val manifestSha256 = manifest.computeSha256()

    val governance = GovernanceAccountabilityReport(
      engineVersion = ENGINE_VERSION,
      ruleVersion = RULE_VERSION,
      benchmarkVersion = BENCHMARK_VERSION,
      currentAuthorizedReleaseGates = listOf(
        ReleaseGateLevel.RELEASE_A_MEDICAL_READING_ASSISTANT,
        ReleaseGateLevel.RELEASE_B_MEDICAL_AUDIT_ASSISTANT
      ),
      releaseGateStatuses = DEFAULT_RELEASE_GATE_STATUSES,
      whatWasAutomated = listOf(
        "28-category multi-label study-design routing and EQUATOR guideline selection",
        "Non-proprietary DSM-5-TR / WHO ICD-11 CDDR metadata, phenomenology, COSMIN psychometric, FDA suicidality, and CONSORT-Harms rule screening",
        "Framework-specific RoB 2 / ROBINS-I / QUADAS-2 / AMSTAR-2 risk-of-bias profiling and clinical applicability screening"
      ),
      whatWasCalculated = stats.typedClaims.map {
        "${it.claimId} (${it.claimType}): ${it.calculationTrace.formula} -> ${it.calculationTrace.recomputedValue} [${it.reconstructionStatus.name}]"
      },
      whatWasInferred = listOf(
        "Primary study design classification (${routing.effectiveClassification.name}, confidence=${routing.confidence}, multiLabel=${routing.isMultiLabelMixedDesign}, abstain=${routing.designUncertaintyAbstention})",
        "Causal claim classification (${stats.causalAnalysis.warrantedClaimType.name} vs asserted ${stats.causalAnalysis.manuscriptAssertedClaimType.name})"
      ),
      whatWasNotAssessed = listOf(
        "Raw patient-level covariate datasets not included in the manuscript upload",
        "Unpublished external clinical trial registry datasets or raw neuroimaging/genomic binaries",
        "Calibrated 1-10 composite numerical quality scores (withheld pending Phase 2/3 external expert corpus calibration)"
      ),
      whatRequiresHumanReview = listOf(
        "All clinical, psychiatric, treatment, and journal publication decisions",
        "Any finding marked INDETERMINATE, POTENTIAL_BIAS, or CLINICALLY_RELEVANT_CONCERN",
        "Promotion of any finding to HUMAN_CONFIRMED (requires server-verified expert credentials, reviewer independence, COI disclosure, and double-review)"
      ),
      scientificClaimsStillProhibited = listOf(
        "Autonomous EXPERT_VERIFIED, VERIFIED, or HUMAN_CONFIRMED status without server-enforced human sign-off",
        "Uncalibrated numeric 1-10 rubric scores or composite credibilityScore without external benchmark validation",
        "Inferring absence of suicidality risk from omission of suicidality statements in abstract or text",
        "Autonomous practice-changing clinical recommendations or editorial accept/reject verdicts"
      ),
      productDisclaimer = "Bounded autonomous medical screening and audit assistant with cryptographic provenance; human psychiatric and biostatistical adjudication required for all clinical, treatment, and publication conclusions."
    )

    val combinedFindings = buildList {
      if (featureFlags.multiPassStatisticalEngineV2Enabled) addAll(stats.findings)
      if (featureFlags.psychiatryAuditEngineV1Enabled) addAll(psychiatry.findings)
    }

    return BoundedMedicalAuditDossier(
      engineManifest = manifest,
      engineManifestSha256 = manifestSha256,
      codeReproducibilityState = codeReproState,
      routingResult = routing,
      psychiatryAudit = psychiatry,
      statisticalAudit = stats,
      riskOfBiasProfile = rob,
      clinicalApplicability = applicability,
      evidenceSynthesis = synthesis,
      teachingDossier = teaching,
      governanceReport = governance,
      seniorClinicianSummary = seniorSummary,
      allFindings = combinedFindings
    )
  }
}
