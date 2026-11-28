package com.example.data.ai.referee

import com.example.data.ai.QuantFindingStatus
import com.example.data.ai.semantic.CalculatorAssumptionContract
import com.example.data.ai.stats.DomainAuditFinding
import com.example.data.ai.stats.NumericalReconstructionResult
import com.example.data.ai.stats.StatisticalFindingType

/**
 * Canonical Phase 5 quantitative finding taxonomy.
 */
enum class QuantitativeFindingStatus(val displayLabel: String) {
  PASS("Verified Pass"),
  WARNING("Warning"),
  SCREENING_SIGNAL("Screening Signal"),
  REQUIRES_SOURCE_RECONCILIATION("Requires Source Reconciliation"),
  CONFIRMED_ERROR("Confirmed Error"),
  NOT_ASSESSABLE("Not Assessable")
}

/**
 * Canonical Phase 5 discrepancy inspection channels required before any discrepancy can be
 * promoted to [QuantitativeFindingStatus.CONFIRMED_ERROR].
 */
enum class InspectionChannel(val displayLabel: String) {
  PRIMARY_TABLES("primary tables"),
  FIGURES("figures"),
  SUPPLEMENTS("supplements"),
  SCALE_TRANSFORMATIONS("scale/unit transformations"),
  ROUNDING_TOLERANCE("rounding tolerance"),
  ADJUSTED_MODELS("adjusted vs unadjusted models"),
  SUBGROUP_SCOPE("subgroup vs overall scope"),
  ALTERNATIVE_METHODS("alternative statistical methods")
}

/**
 * Positive audit outcome for a specific [InspectionChannel]. Mere availability of supplements or
 * attached images NEVER satisfies [RULED_OUT_BY_EVIDENCE].
 */
enum class ChannelInspectionOutcome {
  RULED_OUT_BY_EVIDENCE,
  AMBIGUOUS_OR_INCOMPATIBLE,
  NOT_INSPECTED
}

data class ChannelInspectionEvidence(
  val channel: InspectionChannel,
  val outcome: ChannelInspectionOutcome,
  val artifactRef: String,
  val summary: String,
  val sourceDigest: String = "",
  val documentSha256: String = "",
  val pageNumber: Int = 0,
  val section: String = "",
  val startOffset: Int = -1,
  val endOffset: Int = -1,
  val exactQuoteSha256: String = "",
  val pdfPageRecordSha256: String = "",
  val comparisonBasis: String = ""
) {
  /**
   * Positive verification requires real artifact-bound digests and source coordinates:
   * - [documentSha256] MUST be a valid 64-hex SHA-256 of the inspected source manuscript.
   * - Either an exact verbatim quote anchor ([exactQuoteSha256], [pageNumber] >= 1, [section],
   *   [startOffset] >= 0, [endOffset] > [startOffset]) OR a verified PDF page record anchor
   *   ([pdfPageRecordSha256], [pageNumber] >= 1) MUST be present.
   * - [sourceDigest] MUST strictly equal a real artifact hash ([exactQuoteSha256],
   *   [pdfPageRecordSha256], or [documentSha256]) — synthetic wrapper digests (e.g.
   *   `sha256("channel_v1|...")`) fail closed.
   * - [comparisonBasis] MUST document the concrete structured comparison performed.
   */
  fun isPositiveVerifiedRecord(): Boolean {
    if (outcome != ChannelInspectionOutcome.RULED_OUT_BY_EVIDENCE) return false
    if (artifactRef.isBlank() || summary.isBlank() || comparisonBasis.isBlank()) return false
    val normalizedSource = sourceDigest.trim().lowercase(java.util.Locale.US)
    val normalizedDoc = documentSha256.trim().lowercase(java.util.Locale.US)
    val normalizedQuote = exactQuoteSha256.trim().lowercase(java.util.Locale.US)
    val normalizedPdfPage = pdfPageRecordSha256.trim().lowercase(java.util.Locale.US)
    if (!HEX64_REGEX.matches(normalizedSource) || !HEX64_REGEX.matches(normalizedDoc)) return false

    val hasQuoteAnchor = HEX64_REGEX.matches(normalizedQuote) &&
      pageNumber >= 1 &&
      section.isNotBlank() &&
      startOffset >= 0 &&
      endOffset > startOffset
    val hasPdfPageAnchor = HEX64_REGEX.matches(normalizedPdfPage) && pageNumber >= 1
    if (!hasQuoteAnchor && !hasPdfPageAnchor) return false

    val boundToRealArtifactDigest = (hasQuoteAnchor && normalizedSource == normalizedQuote) ||
      (hasPdfPageAnchor && normalizedSource == normalizedPdfPage) ||
      (hasQuoteAnchor && normalizedSource == normalizedDoc)
    if (!boundToRealArtifactDigest) return false

    if (channel == InspectionChannel.FIGURES && !hasPdfPageAnchor) {
      // Non-vision figure reconciliation still requires an explicit structured figure caption anchor.
      if (!hasQuoteAnchor || !comparisonBasis.contains("figure", ignoreCase = true)) return false
    }
    return true
  }

  companion object {
    private val HEX64_REGEX = Regex("^[0-9a-fA-F]{64}$")
  }
}

/**
 * Phase 5 explicit discrepancy cross-check contract: a detected numerical discrepancy cannot be
 * escalated to CONFIRMED_ERROR without positive evidence ruling out alternative explanations across
 * all 8 channels (primary tables, figures, supplements, scale transformations, rounding, adjusted
 * models, subgroups, and alternative methods).
 *
 * Security / epistemic invariant: bare boolean flags with empty [channelEvidence] NEVER satisfy
 * [allChannelsChecked]. Every channel must have exactly one positive [ChannelInspectionEvidence]
 * record with [ChannelInspectionOutcome.RULED_OUT_BY_EVIDENCE], non-blank [artifactRef], non-blank
 * [summary], non-blank [ChannelInspectionEvidence.comparisonBasis], valid artifact coordinates, and
 * a [ChannelInspectionEvidence.sourceDigest] matching a real artifact SHA-256 digest.
 */
data class DiscrepancyCrossCheckChecklist(
  val primaryTablesChecked: Boolean = false,
  val figuresChecked: Boolean = false,
  val supplementsChecked: Boolean = false,
  val scaleTransformationsChecked: Boolean = false,
  val roundingToleranceChecked: Boolean = false,
  val adjustedModelsChecked: Boolean = false,
  val subgroupScopeChecked: Boolean = false,
  val alternativeMethodsChecked: Boolean = false,
  val channelEvidence: List<ChannelInspectionEvidence> = emptyList()
) {
  private fun isChannelVerified(channel: InspectionChannel, flag: Boolean): Boolean {
    if (!flag || channelEvidence.isEmpty()) return false
    val matching = channelEvidence.filter { it.channel == channel }
    if (matching.size != 1) return false
    return matching.first().isPositiveVerifiedRecord()
  }

  val allChannelsChecked: Boolean
    get() = isChannelVerified(InspectionChannel.PRIMARY_TABLES, primaryTablesChecked) &&
      isChannelVerified(InspectionChannel.FIGURES, figuresChecked) &&
      isChannelVerified(InspectionChannel.SUPPLEMENTS, supplementsChecked) &&
      isChannelVerified(InspectionChannel.SCALE_TRANSFORMATIONS, scaleTransformationsChecked) &&
      isChannelVerified(InspectionChannel.ROUNDING_TOLERANCE, roundingToleranceChecked) &&
      isChannelVerified(InspectionChannel.ADJUSTED_MODELS, adjustedModelsChecked) &&
      isChannelVerified(InspectionChannel.SUBGROUP_SCOPE, subgroupScopeChecked) &&
      isChannelVerified(InspectionChannel.ALTERNATIVE_METHODS, alternativeMethodsChecked)

  fun uncheckedChannels(): List<String> = buildList {
    if (!isChannelVerified(InspectionChannel.PRIMARY_TABLES, primaryTablesChecked)) add(InspectionChannel.PRIMARY_TABLES.displayLabel)
    if (!isChannelVerified(InspectionChannel.FIGURES, figuresChecked)) add(InspectionChannel.FIGURES.displayLabel)
    if (!isChannelVerified(InspectionChannel.SUPPLEMENTS, supplementsChecked)) add(InspectionChannel.SUPPLEMENTS.displayLabel)
    if (!isChannelVerified(InspectionChannel.SCALE_TRANSFORMATIONS, scaleTransformationsChecked)) add(InspectionChannel.SCALE_TRANSFORMATIONS.displayLabel)
    if (!isChannelVerified(InspectionChannel.ROUNDING_TOLERANCE, roundingToleranceChecked)) add(InspectionChannel.ROUNDING_TOLERANCE.displayLabel)
    if (!isChannelVerified(InspectionChannel.ADJUSTED_MODELS, adjustedModelsChecked)) add(InspectionChannel.ADJUSTED_MODELS.displayLabel)
    if (!isChannelVerified(InspectionChannel.SUBGROUP_SCOPE, subgroupScopeChecked)) add(InspectionChannel.SUBGROUP_SCOPE.displayLabel)
    if (!isChannelVerified(InspectionChannel.ALTERNATIVE_METHODS, alternativeMethodsChecked)) add(InspectionChannel.ALTERNATIVE_METHODS.displayLabel)
  }

  companion object {
    fun fromEvidence(evidence: List<ChannelInspectionEvidence>): DiscrepancyCrossCheckChecklist {
      fun hasUniqueVerified(channel: InspectionChannel): Boolean {
        val matching = evidence.filter { it.channel == channel }
        return matching.size == 1 && matching.first().isPositiveVerifiedRecord()
      }
      return DiscrepancyCrossCheckChecklist(
        primaryTablesChecked = hasUniqueVerified(InspectionChannel.PRIMARY_TABLES),
        figuresChecked = hasUniqueVerified(InspectionChannel.FIGURES),
        supplementsChecked = hasUniqueVerified(InspectionChannel.SUPPLEMENTS),
        scaleTransformationsChecked = hasUniqueVerified(InspectionChannel.SCALE_TRANSFORMATIONS),
        roundingToleranceChecked = hasUniqueVerified(InspectionChannel.ROUNDING_TOLERANCE),
        adjustedModelsChecked = hasUniqueVerified(InspectionChannel.ADJUSTED_MODELS),
        subgroupScopeChecked = hasUniqueVerified(InspectionChannel.SUBGROUP_SCOPE),
        alternativeMethodsChecked = hasUniqueVerified(InspectionChannel.ALTERNATIVE_METHODS),
        channelEvidence = evidence
      )
    }
  }
}

object QuantitativeAdjudicationContracts {

  fun mapStatus(
    result: NumericalReconstructionResult,
    sourceAnchorsVerified: Boolean,
    estimandCompatible: Boolean,
    checklist: DiscrepancyCrossCheckChecklist = DiscrepancyCrossCheckChecklist()
  ): QuantitativeFindingStatus {
    if (result.findingType == StatisticalFindingType.UNSUPPORTED_TO_ASSESS) {
      return QuantitativeFindingStatus.NOT_ASSESSABLE
    }
    if (result.isScreeningSignal) {
      return QuantitativeFindingStatus.SCREENING_SIGNAL
    }
    return when (result.status) {
      QuantFindingStatus.PASS -> QuantitativeFindingStatus.PASS
      QuantFindingStatus.INFO -> QuantitativeFindingStatus.NOT_ASSESSABLE
      QuantFindingStatus.WARN -> {
        if (result.findingType == StatisticalFindingType.ASSUMPTION_UNCHECKED) {
          QuantitativeFindingStatus.SCREENING_SIGNAL
        } else {
          QuantitativeFindingStatus.WARNING
        }
      }
      QuantFindingStatus.FAIL -> {
        if (!result.findingType.isConfirmedError) {
          QuantitativeFindingStatus.WARNING
        } else if (sourceAnchorsVerified && estimandCompatible && checklist.allChannelsChecked) {
          QuantitativeFindingStatus.CONFIRMED_ERROR
        } else {
          QuantitativeFindingStatus.REQUIRES_SOURCE_RECONCILIATION
        }
      }
    }
  }

  fun mapDomainStatus(
    finding: DomainAuditFinding,
    sourceAnchorsVerified: Boolean,
    estimandCompatible: Boolean,
    checklist: DiscrepancyCrossCheckChecklist = DiscrepancyCrossCheckChecklist()
  ): QuantitativeFindingStatus {
    if (finding.findingType == StatisticalFindingType.UNSUPPORTED_TO_ASSESS) {
      return QuantitativeFindingStatus.NOT_ASSESSABLE
    }
    if (finding.isScreeningSignal) {
      return QuantitativeFindingStatus.SCREENING_SIGNAL
    }
    return when (finding.status) {
      QuantFindingStatus.PASS -> QuantitativeFindingStatus.PASS
      QuantFindingStatus.INFO -> QuantitativeFindingStatus.NOT_ASSESSABLE
      QuantFindingStatus.WARN -> QuantitativeFindingStatus.WARNING
      QuantFindingStatus.FAIL -> {
        if (finding.findingType.isConfirmedError &&
          sourceAnchorsVerified &&
          estimandCompatible &&
          checklist.allChannelsChecked
        ) {
          QuantitativeFindingStatus.CONFIRMED_ERROR
        } else {
          QuantitativeFindingStatus.REQUIRES_SOURCE_RECONCILIATION
        }
      }
    }
  }

  /**
   * Phase 5 invariant: quantitative scores and verified verdicts may ONLY be gated/penalized by
   * confirmed errors backed by verified source anchors and compatible typed estimands.
   */
  fun canGateScoreOrVerdict(
    status: QuantitativeFindingStatus,
    sourceAnchorsVerified: Boolean,
    estimandCompatible: Boolean
  ): Boolean = status == QuantitativeFindingStatus.CONFIRMED_ERROR &&
    sourceAnchorsVerified &&
    estimandCompatible

  fun enrichAssumptionContract(result: NumericalReconstructionResult): CalculatorAssumptionContract {
    val existing = result.assumptionContract
    val baseExplanations = listOf(
      "Reported values vs primary tables/figures/supplements",
      "Scale or log transformation differences",
      "Rounding of intermediate counts or SEs",
      "Adjusted vs unadjusted or subgroup model mismatch",
      "Alternative inference method (exact, bootstrap, HKSJ, robust SE)"
    )
    return if (existing != null) {
      existing.copy(
        inputs = existing.inputs.ifBlank { result.sourceEvidence.take(180) },
        formula = existing.formula.ifBlank { result.calculatorName },
        estimand = existing.estimand.ifBlank { result.section },
        scale = existing.scale.ifBlank { "As reported (${result.reportedValue})" },
        alternativeExplanations = existing.alternativeExplanations.ifEmpty { baseExplanations }
      )
    } else {
      CalculatorAssumptionContract(
        calculatorScope = result.calculatorName,
        assumptionsSatisfied = result.assumptions,
        assumptionsUnknown = listOf("Underlying raw individual-level covariates unless supplement provided"),
        alternativeValidInterpretations = baseExplanations,
        inputs = result.sourceEvidence.take(180),
        formula = result.calculatorName,
        estimand = result.section,
        scale = "Reported scale",
        confidenceLevel = "95%",
        nullValue = if (result.reportedValue.contains("OR", true) || result.reportedValue.contains("RR", true) || result.reportedValue.contains("HR", true)) "1.0" else "0.0",
        tailDirection = "Two-tailed",
        degreesOfFreedom = "Derived from reported inputs when available",
        multiplicityAdjustment = "Unadjusted unless explicitly declared",
        alternativeExplanations = baseExplanations
      )
    }
  }
}
