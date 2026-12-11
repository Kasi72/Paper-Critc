package com.example.util

import com.example.data.ai.referee.RefereeCoverageMetrics
import com.example.data.model.FindingStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import com.example.data.model.RevisionDiffItem
import com.example.data.model.RevisionDiffReport
import com.example.data.model.RevisionMatchStatus
import java.util.Locale

/**
 * Deterministic `v1 -> v2` finding matching and rubric/coverage delta engine.
 * Matches findings across manuscript revisions using:
 * 1. Exact `propositionId` equality
 * 2. Quote word Jaccard similarity (>= 0.55)
 * 3. Title + section + category token overlap (>= 0.45)
 */
object RevisionDiffEngine {

  private val TOKEN_REGEX = Regex("""[a-z0-9]{3,}""")

  fun compareVersions(
    priorV1: PaperReview,
    revisedV2: PaperReview
  ): RevisionDiffReport {
    val v1Findings = priorV1.parsedFindings()
    val v2Findings = revisedV2.parsedFindings()

    data class CandidatePair(
      val v1Idx: Int,
      val v2Idx: Int,
      val score: Double,
      val basis: String
    )

    val candidates = mutableListOf<CandidatePair>()
    for (i in v1Findings.indices) {
      val f1 = v1Findings[i]
      for (j in v2Findings.indices) {
        val f2 = v2Findings[j]
        val scored = computeFindingMatchScore(f1, f2)
        if (scored != null) {
          candidates.add(CandidatePair(i, j, scored.first, scored.second))
        }
      }
    }

    candidates.sortByDescending { it.score }
    val matchedV1 = mutableSetOf<Int>()
    val matchedV2 = mutableSetOf<Int>()
    val resolvedItems = mutableListOf<RevisionDiffItem>()
    val persistingItems = mutableListOf<RevisionDiffItem>()
    val severityChangedItems = mutableListOf<RevisionDiffItem>()

    for (pair in candidates) {
      if (pair.v1Idx in matchedV1 || pair.v2Idx in matchedV2) continue
      matchedV1.add(pair.v1Idx)
      matchedV2.add(pair.v2Idx)
      val f1 = v1Findings[pair.v1Idx]
      val f2 = v2Findings[pair.v2Idx]

      val f2ResolvedByStatus = (f2.status == FindingStatus.CONTRADICTED || f2.status == FindingStatus.NOT_APPLICABLE) &&
        f1.status != FindingStatus.CONTRADICTED && f1.status != FindingStatus.NOT_APPLICABLE

      val v1Rank = severityRank(f1.severity)
      val v2Rank = severityRank(f2.severity)
      val sevDelta = v2Rank - v1Rank

      when {
        f2ResolvedByStatus -> {
          resolvedItems.add(
            RevisionDiffItem(
              matchStatus = RevisionMatchStatus.RESOLVED,
              v1Finding = f1,
              v2Finding = f2,
              matchConfidence = pair.score,
              matchBasis = "${pair.basis} (resolved in v2: ${f2.status.displayBadge})",
              severityDelta = -v1Rank
            )
          )
        }
        sevDelta != 0 -> {
          severityChangedItems.add(
            RevisionDiffItem(
              matchStatus = RevisionMatchStatus.SEVERITY_CHANGED,
              v1Finding = f1,
              v2Finding = f2,
              matchConfidence = pair.score,
              matchBasis = pair.basis,
              severityDelta = sevDelta
            )
          )
        }
        else -> {
          persistingItems.add(
            RevisionDiffItem(
              matchStatus = RevisionMatchStatus.PERSISTING,
              v1Finding = f1,
              v2Finding = f2,
              matchConfidence = pair.score,
              matchBasis = pair.basis,
              severityDelta = 0
            )
          )
        }
      }
    }

    for (i in v1Findings.indices) {
      if (i !in matchedV1) {
        val f1 = v1Findings[i]
        resolvedItems.add(
          RevisionDiffItem(
            matchStatus = RevisionMatchStatus.RESOLVED,
            v1Finding = f1,
            v2Finding = null,
            matchConfidence = 1.0,
            matchBasis = "Not re-flagged in v2",
            severityDelta = -severityRank(f1.severity)
          )
        )
      }
    }

    val newlyFlaggedItems = mutableListOf<RevisionDiffItem>()
    for (j in v2Findings.indices) {
      if (j !in matchedV2) {
        val f2 = v2Findings[j]
        newlyFlaggedItems.add(
          RevisionDiffItem(
            matchStatus = RevisionMatchStatus.NEWLY_FLAGGED,
            v1Finding = null,
            v2Finding = f2,
            matchConfidence = 1.0,
            matchBasis = "New finding introduced or detected in v2",
            severityDelta = severityRank(f2.severity)
          )
        )
      }
    }

    val v1Rubric = priorV1.toRubric()
    val v2Rubric = revisedV2.toRubric()
    val credibilityDelta = if (v1Rubric.isAssessed && v2Rubric.isAssessed) {
      v2Rubric.overallCredibilityScore.toLong() - v1Rubric.overallCredibilityScore.toLong()
    } else {
      0L
    }
    val axisDeltas = if (v1Rubric.isAssessed && v2Rubric.isAssessed) {
      mapOf(
        "Methodology" to (v2Rubric.methodology - v1Rubric.methodology),
        "Significance" to (v2Rubric.significance - v1Rubric.significance),
        "Clarity" to (v2Rubric.clarity - v1Rubric.clarity),
        "Originality" to (v2Rubric.originality - v1Rubric.originality),
        "Math Rigor" to (v2Rubric.mathematicalRigor - v1Rubric.mathematicalRigor),
        "Reproducibility" to (v2Rubric.reproducibility - v1Rubric.reproducibility)
      )
    } else {
      emptyMap()
    }

    val coverageUpgradeNote = buildCoverageUpgradeNote(priorV1, revisedV2)

    return RevisionDiffReport(
      v1ReviewId = priorV1.id,
      v2ReviewId = revisedV2.id,
      v1Title = DossierFormattingEngine.normalizeTitle(priorV1.title),
      v2Title = DossierFormattingEngine.normalizeTitle(revisedV2.title),
      credibilityDelta = credibilityDelta,
      axisDeltas = axisDeltas,
      coverageUpgradeNote = coverageUpgradeNote,
      resolvedItems = resolvedItems,
      persistingItems = persistingItems,
      severityChangedItems = severityChangedItems,
      newlyFlaggedItems = newlyFlaggedItems
    )
  }

  private fun computeFindingMatchScore(
    f1: ReviewFinding,
    f2: ReviewFinding
  ): Pair<Double, String>? {
    if (f1.propositionId.isNotBlank() && f1.propositionId.equals(f2.propositionId, ignoreCase = true)) {
      return 1.0 to "Proposition ID (${f1.propositionId})"
    }

    val q1 = tokenize(f1.supportingEvidence.firstOrNull()?.exactQuote.orEmpty())
    val q2 = tokenize(f2.supportingEvidence.firstOrNull()?.exactQuote.orEmpty())
    if (q1.size >= 4 && q2.size >= 4) {
      val quoteSim = jaccard(q1, q2)
      if (quoteSim >= 0.55) {
        return (0.70 + 0.30 * quoteSim) to "Evidence quote (${(quoteSim * 100).toInt()}%)"
      }
    }

    val meta1 = tokenize(
      listOf(
        f1.title,
        f1.category,
        f1.supportingEvidence.firstOrNull()?.section.orEmpty()
      ).joinToString(" ")
    )
    val meta2 = tokenize(
      listOf(
        f2.title,
        f2.category,
        f2.supportingEvidence.firstOrNull()?.section.orEmpty()
      ).joinToString(" ")
    )
    if (meta1.size >= 2 && meta2.size >= 2) {
      val metaSim = jaccard(meta1, meta2)
      if (metaSim >= 0.45) {
        return (0.45 + 0.35 * metaSim) to "Title & section (${(metaSim * 100).toInt()}%)"
      }
    }

    return null
  }

  private fun buildCoverageUpgradeNote(priorV1: PaperReview, revisedV2: PaperReview): String {
    val parts = mutableListOf<String>()
    val v1Supp = priorV1.supplementSha256.isNotBlank()
    val v2Supp = revisedV2.supplementSha256.isNotBlank()
    when {
      !v1Supp && v2Supp -> parts.add("Supplement added in v2 (${revisedV2.supplementFileName.ifBlank { "attached" }})")
      v1Supp && v2Supp && priorV1.supplementSha256 != revisedV2.supplementSha256 -> parts.add("Supplement updated in v2")
      v1Supp && !v2Supp -> parts.add("Supplement omitted in v2")
    }
    val cov1 = RefereeCoverageMetrics.fromJson(priorV1.refereeCoverageJson)
    val cov2 = RefereeCoverageMetrics.fromJson(revisedV2.refereeCoverageJson)
    if (cov1 != null && cov2 != null) {
      if (cov1.standardizedLabel != cov2.standardizedLabel) {
        parts.add("Coverage: ${cov1.standardizedLabel} → ${cov2.standardizedLabel}")
      } else {
        parts.add("Pages analyzed: ${cov1.pagesAnalyzed}/${cov1.totalPages} → ${cov2.pagesAnalyzed}/${cov2.totalPages}")
      }
    }
    if (priorV1.validationStatus != revisedV2.validationStatus) {
      parts.add("Validation: ${priorV1.validationStatus} → ${revisedV2.validationStatus}")
    }
    return parts.joinToString(" • ").ifBlank {
      "Revision v${revisedV2.revisionNumber} compared against v${priorV1.revisionNumber}."
    }
  }

  fun severityRank(severity: String): Int = when (severity.trim().uppercase(Locale.US)) {
    "CRITICAL" -> 4
    "MAJOR" -> 3
    "MINOR" -> 2
    else -> 1
  }

  private fun tokenize(text: String): Set<String> =
    TOKEN_REGEX.findAll(text.lowercase(Locale.US)).map { it.value }.toSet()

  private fun jaccard(a: Set<String>, b: Set<String>): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val inter = a.count { it in b }
    val union = a.size + b.size - inter
    return if (union <= 0) 0.0 else inter.toDouble() / union.toDouble()
  }
}
