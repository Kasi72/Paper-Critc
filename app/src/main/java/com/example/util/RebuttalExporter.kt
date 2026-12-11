package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import com.example.data.model.FindingRebuttalItem
import com.example.data.model.FindingResolutionStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Formats and exports finding-linked Response-to-Reviewers packages as:
 * 1. Markdown (`.md`)
 * 2. Clipboard plain text
 * 3. Multi-page paginated A4 PDF appendix saved under `cacheDir/exports/`
 */
object RebuttalExporter {

  private const val PAGE_WIDTH_PT = 595
  private const val PAGE_HEIGHT_PT = 842
  private const val MARGIN_PT = 46f
  private const val CONTENT_WIDTH_PT = 503

  fun mergeFindingsWithRebuttals(
    findings: List<ReviewFinding>,
    rebuttals: List<FindingRebuttalItem>
  ): List<Pair<ReviewFinding, FindingRebuttalItem>> {
    val byId = rebuttals.associateBy { it.findingId }
    val severityOrder = mapOf("CRITICAL" to 0, "MAJOR" to 1, "MINOR" to 2, "INFO" to 3)
    return findings
      .sortedBy { severityOrder[it.severity.uppercase(Locale.US)] ?: 4 }
      .map { f -> f to (byId[f.id] ?: FindingRebuttalItem(findingId = f.id)) }
  }

  fun toMarkdown(
    review: PaperReview,
    rebuttals: List<FindingRebuttalItem>
  ): String {
    val cleanTitle = DossierFormattingEngine.normalizeTitle(review.title)
    val findings = review.parsedFindings()
    val merged = mergeFindingsWithRebuttals(findings, rebuttals)
    val addressedCount = merged.count { (_, item) ->
      item.resolutionStatus == FindingResolutionStatus.ADDRESSED_IN_REVISION ||
        item.resolutionStatus == FindingResolutionStatus.REBUTTAL_DRAFTED
    }
    val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    return buildString {
      appendLine("# Response to Reviewers & Revision Checklist")
      appendLine()
      appendLine("- **Manuscript:** $cleanTitle")
      if (review.authors.isNotBlank()) appendLine("- **Authors:** ${review.authors}")
      if (review.venueOrCitation.isNotBlank()) appendLine("- **Venue:** ${review.venueOrCitation}")
      appendLine("- **Revision:** v${review.revisionNumber} • **Date:** $dateStr")
      appendLine("- **Checklist Readiness:** $addressedCount / ${merged.size} finding(s) addressed or drafted")
      appendLine()
      appendLine("---")
      appendLine()

      if (merged.isEmpty()) {
        appendLine("_No structured findings were recorded in this dossier._")
      } else {
        merged.forEachIndexed { idx, (finding, item) ->
          val anchor = finding.supportingEvidence.firstOrNull()
          val anchorText = buildString {
            if (anchor != null && anchor.pageNumber > 0) append("Page ${anchor.pageNumber}")
            anchor?.section?.takeIf { it.isNotBlank() }?.let {
              if (isNotEmpty()) append(", ")
              append(it)
            }
          }.ifBlank { "Manuscript body" }

          appendLine("## ${idx + 1}. [${finding.id}] ${finding.title} (${finding.severity})")
          appendLine()
          appendLine("- **Resolution Status:** `${item.resolutionStatus.label}`")
          appendLine("- **Source Anchor:** $anchorText")
          if (anchor != null && anchor.exactQuote.isNotBlank()) {
            appendLine("> \"${anchor.exactQuote.trim()}\"")
            appendLine()
          }
          appendLine("**Reviewer Comment:**")
          appendLine(DossierFormattingEngine.humanizeInternalEnums(finding.allegation))
          appendLine()
          if (finding.recommendedCorrection.isNotBlank()) {
            appendLine("**Required Action:** ${DossierFormattingEngine.humanizeInternalEnums(finding.recommendedCorrection)}")
            appendLine()
          }
          if (item.manuscriptChangeLocation.isNotBlank()) {
            appendLine("**Manuscript Revision Location:** ${item.manuscriptChangeLocation.trim()}")
            appendLine()
          }
          val responseBody = item.authorResponseText.trim().ifBlank { item.aiDraftedRebuttalText.trim() }
          appendLine("**Author Response:**")
          appendLine(
            responseBody.ifBlank { "[Pending author verification / response]" }
          )
          if (item.authorResponseText.isNotBlank() && item.aiDraftedRebuttalText.isNotBlank() &&
            item.authorResponseText.trim() != item.aiDraftedRebuttalText.trim()
          ) {
            appendLine()
            appendLine("<details><summary>AI-Assisted Draft Reference</summary>")
            appendLine()
            appendLine(item.aiDraftedRebuttalText.trim())
            appendLine()
            appendLine("</details>")
          }
          appendLine()
          appendLine("---")
          appendLine()
        }
      }
    }
  }

  fun toClipboardPlainText(
    review: PaperReview,
    rebuttals: List<FindingRebuttalItem>
  ): String {
    val cleanTitle = DossierFormattingEngine.normalizeTitle(review.title)
    val merged = mergeFindingsWithRebuttals(review.parsedFindings(), rebuttals)
    val addressedCount = merged.count { (_, item) ->
      item.resolutionStatus == FindingResolutionStatus.ADDRESSED_IN_REVISION ||
        item.resolutionStatus == FindingResolutionStatus.REBUTTAL_DRAFTED
    }
    return buildString {
      appendLine("RESPONSE TO REVIEWERS & REVISION CHECKLIST")
      appendLine("Manuscript: $cleanTitle")
      appendLine("Readiness : $addressedCount / ${merged.size} addressed or drafted")
      appendLine("=".repeat(64))
      merged.forEachIndexed { idx, (finding, item) ->
        appendLine()
        appendLine("${idx + 1}. [${finding.id} | ${finding.severity}] ${finding.title}")
        appendLine("   Status   : ${item.resolutionStatus.label}")
        if (item.manuscriptChangeLocation.isNotBlank()) {
          appendLine("   Location : ${item.manuscriptChangeLocation.trim()}")
        }
        appendLine("   Critique : ${DossierFormattingEngine.humanizeInternalEnums(finding.allegation)}")
        val responseBody = item.authorResponseText.trim().ifBlank { item.aiDraftedRebuttalText.trim() }
        appendLine("   Response : ${responseBody.ifBlank { "[Pending author response]" }}")
      }
    }
  }

  suspend fun writeMarkdownToUri(
    context: Context,
    uri: Uri,
    review: PaperReview,
    rebuttals: List<FindingRebuttalItem>
  ): Result<Unit> = withContext(Dispatchers.IO) {
    try {
      val md = toMarkdown(review, rebuttals)
      context.contentResolver.openOutputStream(uri)?.use { out ->
        out.write(md.toByteArray(Charsets.UTF_8))
      } ?: return@withContext Result.failure(IllegalStateException("Unable to open destination file."))
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      Result.failure(e)
    }
  }

  suspend fun exportRebuttalPdf(
    context: Context,
    review: PaperReview,
    rebuttals: List<FindingRebuttalItem>
  ): Result<File> = withContext(Dispatchers.IO) {
    try {
      val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
      val slug = review.title
        .lowercase(Locale.US)
        .replace(Regex("""[^a-z0-9]+"""), "_")
        .trim('_')
        .take(32)
        .ifBlank { "manuscript" }
      val outFile = File(exportsDir, "response_to_reviewers_${slug}.pdf")

      val nativeOutcome = runCatching {
        writeRebuttalPdfNative(outFile, review, rebuttals)
      }
      if (nativeOutcome.isFailure) {
        writeRebuttalPdfWithPdfBox(context, outFile, review, rebuttals)
      }
      Result.success(outFile)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      Result.failure(e)
    }
  }

  private fun writeRebuttalPdfNative(
    outFile: File,
    review: PaperReview,
    rebuttals: List<FindingRebuttalItem>
  ) {
    val pdfDoc = PdfDocument()
    try {
      val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(20, 34, 56)
        textSize = 15f
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
      }
      val subHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(80, 92, 110)
        textSize = 9.5f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
      }
      val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(18, 28, 45)
        textSize = 11f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
      }
      val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(34, 42, 54)
        textSize = 9.8f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
      }
      val monoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(15, 92, 168)
        textSize = 8.8f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      }
      val dividerPaint = Paint().apply {
        color = Color.rgb(210, 216, 224)
        strokeWidth = 0.8f
      }

      var pageNum = 1
      var currentPage = pdfDoc.startPage(
        PdfDocument.PageInfo.Builder(PAGE_WIDTH_PT, PAGE_HEIGHT_PT, pageNum).create()
      )
      var y = MARGIN_PT

      fun startNewPage() {
        pdfDoc.finishPage(currentPage)
        pageNum++
        currentPage = pdfDoc.startPage(
          PdfDocument.PageInfo.Builder(PAGE_WIDTH_PT, PAGE_HEIGHT_PT, pageNum).create()
        )
        y = MARGIN_PT
      }

      fun drawStaticText(text: String, paint: TextPaint, extraSpaceAfter: Float = 6f) {
        if (text.isBlank()) return
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, CONTENT_WIDTH_PT)
          .setAlignment(Layout.Alignment.ALIGN_NORMAL)
          .setLineSpacing(2f, 1.15f)
          .build()
        if (y + layout.height > PAGE_HEIGHT_PT - MARGIN_PT) {
          startNewPage()
        }
        val canvas = currentPage.canvas
        canvas.save()
        canvas.translate(MARGIN_PT, y)
        layout.draw(canvas)
        canvas.restore()
        y += layout.height + extraSpaceAfter
      }

      val cleanTitle = DossierFormattingEngine.normalizeTitle(review.title)
      drawStaticText("Response to Reviewers & Revision Checklist", headerPaint, 4f)
      drawStaticText(
        "$cleanTitle • Revision v${review.revisionNumber}",
        subHeaderPaint,
        6f
      )

      val merged = mergeFindingsWithRebuttals(review.parsedFindings(), rebuttals)
      val addressedCount = merged.count { (_, item) ->
        item.resolutionStatus == FindingResolutionStatus.ADDRESSED_IN_REVISION ||
          item.resolutionStatus == FindingResolutionStatus.REBUTTAL_DRAFTED
      }
      drawStaticText(
        "CHECKLIST READINESS: $addressedCount / ${merged.size} ADDRESSED OR DRAFTED",
        monoPaint,
        8f
      )
      currentPage.canvas.drawLine(MARGIN_PT, y, PAGE_WIDTH_PT - MARGIN_PT, y, dividerPaint)
      y += 12f

      if (merged.isEmpty()) {
        drawStaticText("No structured findings recorded in this dossier.", bodyPaint, 8f)
      } else {
        merged.forEachIndexed { idx, (finding, item) ->
          drawStaticText(
            "${idx + 1}. [${finding.id}] ${finding.title}",
            titlePaint,
            3f
          )
          drawStaticText(
            "SEVERITY: ${finding.severity} • STATUS: ${item.resolutionStatus.label.uppercase(Locale.US)}" +
              if (item.manuscriptChangeLocation.isNotBlank()) " • LOCATION: ${item.manuscriptChangeLocation.trim()}" else "",
            monoPaint,
            4f
          )
          drawStaticText(
            "Reviewer Critique: ${DossierFormattingEngine.humanizeInternalEnums(finding.allegation)}",
            bodyPaint,
            4f
          )
          val responseBody = item.authorResponseText.trim().ifBlank { item.aiDraftedRebuttalText.trim() }
          drawStaticText(
            "Author Response: ${responseBody.ifBlank { "[Pending author verification / response]" }}",
            bodyPaint,
            8f
          )
          currentPage.canvas.drawLine(MARGIN_PT, y, PAGE_WIDTH_PT - MARGIN_PT, y, dividerPaint)
          y += 10f
        }
      }

      pdfDoc.finishPage(currentPage)
      FileOutputStream(outFile).use { fos ->
        pdfDoc.writeTo(fos)
      }
    } finally {
      runCatching { pdfDoc.close() }
    }
  }

  private fun writeRebuttalPdfWithPdfBox(
    context: Context,
    outFile: File,
    review: PaperReview,
    rebuttals: List<FindingRebuttalItem>
  ) {
    com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
    com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
      val cleanTitle = DossierFormattingEngine.normalizeTitle(review.title)
      val merged = mergeFindingsWithRebuttals(review.parsedFindings(), rebuttals)
      val addressedCount = merged.count { (_, item) ->
        item.resolutionStatus == FindingResolutionStatus.ADDRESSED_IN_REVISION ||
          item.resolutionStatus == FindingResolutionStatus.REBUTTAL_DRAFTED
      }

      val allLines = mutableListOf<Pair<String, Boolean>>()
      allLines += "Response to Reviewers & Revision Checklist" to true
      allLines += "$cleanTitle | Revision v${review.revisionNumber}" to false
      allLines += "CHECKLIST READINESS: $addressedCount / ${merged.size} ADDRESSED OR DRAFTED" to true
      allLines += "-".repeat(72) to false

      if (merged.isEmpty()) {
        allLines += "No structured findings recorded in this dossier." to false
      } else {
        merged.forEachIndexed { idx, (finding, item) ->
          allLines += "${idx + 1}. [${finding.id}] ${finding.title}" to true
          val loc = item.manuscriptChangeLocation.trim().takeIf { it.isNotBlank() }?.let { " | LOCATION: $it" }.orEmpty()
          allLines += "SEVERITY: ${finding.severity} | STATUS: ${item.resolutionStatus.label.uppercase(Locale.US)}$loc" to false
          wrapAsciiLines(
            "Reviewer Critique: ${DossierFormattingEngine.humanizeInternalEnums(finding.allegation)}",
            86
          ).forEach { allLines += it to false }
          val responseBody = item.authorResponseText.trim().ifBlank { item.aiDraftedRebuttalText.trim() }
          wrapAsciiLines(
            "Author Response: ${responseBody.ifBlank { "[Pending author verification / response]" }}",
            86
          ).forEach { allLines += it to false }
          allLines += "" to false
        }
      }

      var lineIdx = 0
      while (lineIdx < allLines.size || doc.numberOfPages == 0) {
        val page = com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle.A4)
        doc.addPage(page)
        com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
          var y = page.mediaBox.height - 50f
          while (lineIdx < allLines.size && y > 48f) {
            val (raw, isBold) = allLines[lineIdx++]
            val safe = raw.replace(Regex("[^\\x20-\\x7E]"), " ")
            if (safe.isNotBlank()) {
              cs.beginText()
              cs.setFont(
                if (isBold) com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD
                else com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,
                if (isBold) 10.5f else 9.5f
              )
              cs.newLineAtOffset(46f, y)
              cs.showText(safe)
              cs.endText()
            }
            y -= 14f
          }
        }
      }
      FileOutputStream(outFile).use { fos ->
        doc.save(fos)
      }
    }
  }

  private fun wrapAsciiLines(text: String, maxChars: Int): List<String> {
    val words = text.replace(Regex("\\s+"), " ").trim().split(" ")
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    for (w in words) {
      if (cur.isEmpty()) {
        cur.append(w)
      } else if (cur.length + 1 + w.length <= maxChars) {
        cur.append(' ').append(w)
      } else {
        out.add(cur.toString())
        cur.clear()
        cur.append(w)
      }
    }
    if (cur.isNotEmpty()) out.add(cur.toString())
    return out
  }

  suspend fun shareRebuttalPdf(
    context: Context,
    review: PaperReview,
    rebuttals: List<FindingRebuttalItem>
  ): Result<Unit> {
    val pdfRes = exportRebuttalPdf(context, review, rebuttals)
    return pdfRes.map { file ->
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(
          Intent.EXTRA_SUBJECT,
          "Response to Reviewers: ${DossierFormattingEngine.normalizeTitle(review.title)}"
        )
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      context.startActivity(Intent.createChooser(intent, "Share Response to Reviewers PDF"))
    }
  }
}
