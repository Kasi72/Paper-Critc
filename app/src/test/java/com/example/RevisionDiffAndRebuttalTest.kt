package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.EvidenceAnchor
import com.example.data.model.FindingRebuttalCodec
import com.example.data.model.FindingRebuttalItem
import com.example.data.model.FindingResolutionStatus
import com.example.data.model.FindingStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import com.example.data.model.ReviewFindingCodec
import com.example.data.model.RevisionMatchStatus
import com.example.data.model.ScoreStatus
import com.example.util.RebuttalExporter
import com.example.util.RevisionDiffEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RevisionDiffAndRebuttalTest {

  private fun sampleFinding(
    id: String,
    propositionId: String,
    title: String,
    severity: String,
    status: FindingStatus,
    quote: String
  ) = ReviewFinding(
    id = id,
    propositionId = propositionId,
    title = title,
    allegation = "Detailed finding allegation for $id.",
    severity = severity,
    status = status,
    supportingEvidence = listOf(
      EvidenceAnchor(
        pageNumber = 3,
        section = "Results",
        exactQuote = quote
      )
    ),
    recommendedCorrection = "Clarify calculation and attach supplementary sensitivity table."
  )

  @Test
  fun `RevisionDiffEngine classifies resolved, persisting, severity changed, and newly flagged findings with deltas`() {
    val v1Findings = listOf(
      sampleFinding(
        id = "V1-01",
        propositionId = "PROP-CI-BOUNDS",
        title = "Point Estimate Outside Confidence Interval",
        severity = "CRITICAL",
        status = FindingStatus.VERIFIED,
        quote = "Long-stay estimate 9 (95% CI 1.26 to 2.35) reported in Results text."
      ),
      sampleFinding(
        id = "V1-02",
        propositionId = "PROP-DENOM-MATCH",
        title = "Consort Flow Denominator Discrepancy",
        severity = "MAJOR",
        status = FindingStatus.PARTIALLY_SUPPORTED,
        quote = "Enrolled 400 participants across twelve centers and excluded forty cases."
      ),
      sampleFinding(
        id = "V1-03",
        propositionId = "",
        title = "Subgroup Sensitivity Disclosure Missing",
        severity = "CRITICAL",
        status = FindingStatus.VERIFIED,
        quote = "Subgroup forest plot omits interaction p-value and heterogeneity tau squared estimate."
      ),
      sampleFinding(
        id = "V1-04",
        propositionId = "PROP-CODE-AVAIL",
        title = "Replication Script Unverified",
        severity = "MAJOR",
        status = FindingStatus.PARTIALLY_SUPPORTED,
        quote = "Analysis code repository link omitted from Methods section."
      )
    )

    val v2Findings = listOf(
      // V1-01 absent in v2 -> RESOLVED
      // V1-02 matched by propositionId and marked CONTRADICTED -> RESOLVED
      sampleFinding(
        id = "V2-02",
        propositionId = "PROP-DENOM-MATCH",
        title = "Consort Flow Denominator Reconciled",
        severity = "MAJOR",
        status = FindingStatus.CONTRADICTED,
        quote = "Table 1 now reconciles all 400 enrolled participants."
      ),
      // V1-03 matched by quote overlap and downgraded CRITICAL -> MINOR -> SEVERITY_CHANGED
      sampleFinding(
        id = "V2-03",
        propositionId = "",
        title = "Subgroup Interaction Precision Minor Caveat",
        severity = "MINOR",
        status = FindingStatus.PARTIALLY_SUPPORTED,
        quote = "Subgroup forest plot omits interaction p-value and heterogeneity tau squared estimate."
      ),
      // V1-04 persisting at MAJOR
      sampleFinding(
        id = "V2-04",
        propositionId = "PROP-CODE-AVAIL",
        title = "Replication Script Unverified",
        severity = "MAJOR",
        status = FindingStatus.PARTIALLY_SUPPORTED,
        quote = "Analysis code repository link omitted from Methods section."
      ),
      // Brand new finding -> NEWLY_FLAGGED
      sampleFinding(
        id = "V2-05",
        propositionId = "PROP-NEW-CHECKLIST",
        title = "PRISMA 2020 Supplement Formatting Drift",
        severity = "MINOR",
        status = FindingStatus.PARTIALLY_SUPPORTED,
        quote = "Supplementary eTable 2 numbering skips item 14b."
      )
    )

    val priorV1 = PaperReview(
      id = "rev-v1",
      title = "Psychiatric Bed Needs Meta-Analysis",
      revisionNumber = 1,
      scoreStatus = ScoreStatus.EXPERT_CALIBRATED.name,
      credibilityScore = 62L,
      methodologyScore = 6,
      significanceScore = 8,
      clarityScore = 6,
      originalityScore = 7,
      mathRigorScore = 5,
      reproducibilityScore = 4,
      validationStatus = "PROVISIONAL",
      structuredFindingsJson = ReviewFindingCodec.encode(v1Findings)
    )

    val revisedV2 = priorV1.copy(
      id = "rev-v2",
      supersedesReviewId = "rev-v1",
      revisionNumber = 2,
      credibilityScore = 78L,
      methodologyScore = 8,
      significanceScore = 8,
      clarityScore = 8,
      originalityScore = 7,
      mathRigorScore = 8,
      reproducibilityScore = 7,
      supplementFileName = "appendix_v2.pdf",
      supplementSha256 = "e".repeat(64),
      validationStatus = "AUTOMATED_SCREENING_ONLY",
      structuredFindingsJson = ReviewFindingCodec.encode(v2Findings)
    )

    val report = RevisionDiffEngine.compareVersions(priorV1, revisedV2)
    assertEquals(2, report.resolvedItems.size)
    assertTrue(report.resolvedItems.all { it.matchStatus == RevisionMatchStatus.RESOLVED })
    assertEquals(1, report.severityChangedItems.size)
    assertTrue(report.severityChangedItems.first().severityDelta < 0)
    assertEquals(1, report.persistingItems.size)
    assertEquals(1, report.newlyFlaggedItems.size)
    assertEquals(50, report.resolutionRatePercent) // 2 resolved out of 4 v1 issues
    assertTrue(report.credibilityDelta > 0L)
    assertEquals(3, report.axisDeltas["Math Rigor"])
    assertEquals(3, report.axisDeltas["Reproducibility"])
    assertTrue(report.coverageUpgradeNote.contains("Supplement added in v2"))
    assertTrue(report.coverageUpgradeNote.contains("appendix_v2.pdf"))
  }

  @Test
  fun `FindingRebuttalCodec and RebuttalExporter serialize markdown, plain text, and real A4 PDF`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val findings = listOf(
      sampleFinding(
        id = "F-MINOR",
        propositionId = "P-M",
        title = "Table Caption Typo",
        severity = "MINOR",
        status = FindingStatus.PARTIALLY_SUPPORTED,
        quote = "Table 2 caption misspells confidence interval."
      ),
      sampleFinding(
        id = "F-CRIT",
        propositionId = "P-C",
        title = "Impossible Confidence Interval",
        severity = "CRITICAL",
        status = FindingStatus.VERIFIED,
        quote = "HR 0.65 (95% CI 0.80 to 1.25)."
      )
    )

    val rebuttals = listOf(
      FindingRebuttalItem(
        findingId = "F-CRIT",
        resolutionStatus = FindingResolutionStatus.ADDRESSED_IN_REVISION,
        authorResponseText = "Corrected typo to HR 0.95 (95% CI 0.80 to 1.25) using exact Cox regression output.",
        aiDraftedRebuttalText = "AI draft baseline response.",
        manuscriptChangeLocation = "Page 3, Results, Line 14",
        updatedAtMs = 1_750_000_000_000L
      )
    )

    val encoded = FindingRebuttalCodec.encode(rebuttals)
    val decoded = FindingRebuttalCodec.decode(encoded)
    assertEquals(1, decoded.size)
    assertEquals(FindingResolutionStatus.ADDRESSED_IN_REVISION, decoded.first().resolutionStatus)
    assertEquals("Page 3, Results, Line 14", decoded.first().manuscriptChangeLocation)

    val review = PaperReview(
      id = "rev-reb-1",
      title = "Rebuttal Export Test Study",
      authors = "Elena Vance, Marcus Chen",
      venueOrCitation = "Lancet Digital Health",
      revisionNumber = 2,
      structuredFindingsJson = ReviewFindingCodec.encode(findings),
      rebuttalsJson = encoded
    )

    val md = RebuttalExporter.toMarkdown(review, rebuttals)
    assertTrue(md.contains("# Response to Reviewers & Revision Checklist"))
    assertTrue(md.contains("1 / 2 finding(s) addressed or drafted"))
    assertTrue(md.indexOf("[F-CRIT]") < md.indexOf("[F-MINOR]")) // CRITICAL sorted ahead of MINOR
    assertTrue(md.contains("Page 3, Results, Line 14"))
    assertTrue(md.contains("<details><summary>AI-Assisted Draft Reference</summary>"))

    val clipboard = RebuttalExporter.toClipboardPlainText(review, rebuttals)
    assertTrue(clipboard.contains("RESPONSE TO REVIEWERS & REVISION CHECKLIST"))
    assertTrue(clipboard.contains("1 / 2 addressed or drafted"))

    val pdfRes = RebuttalExporter.exportRebuttalPdf(context, review, rebuttals)
    assertTrue(
      "Expected A4 rebuttal PDF export to succeed, got: ${pdfRes.exceptionOrNull()?.stackTraceToString()}",
      pdfRes.isSuccess
    )
    val pdfFile = pdfRes.getOrThrow()
    assertTrue(pdfFile.exists() && pdfFile.length() > 100L)
    val header = pdfFile.inputStream().use { ins ->
      ByteArray(5).also { ins.read(it) }
    }
    assertEquals("%PDF-", String(header))
    assertFalse(RebuttalExporter.mergeFindingsWithRebuttals(findings, rebuttals).isEmpty())
  }
}
