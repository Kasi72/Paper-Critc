package com.example.data.ai.referee

import com.example.util.DocumentCoverageReport
import com.example.util.PdfVisionHasher
import java.util.Locale

/**
 * Phase 2 Document Completeness & Readiness Gate.
 * Determines whether the uploaded manuscript is sufficiently complete and verified before
 * allowing a full referee verdict vs restricting output to a preliminary appraisal or abstention.
 */
object DocumentReadinessEvaluator {

  private val SUPPORTED_FORMATS = setOf("PDF", "DOCX", "DOC", "TEXT", "TXT", "MD", "DIRECT_TEXT")
  private val STRUCTURAL_SECTION_HEADER_REGEX = Regex(
    """(?im)^\s*(?:\[\s*PAGE\s+\d+\s*\]\s*)?(?:\d+(?:\.\d+)*\.?\s+)?(abstract|introduction|background|methods?|materials?\s+and\s+methods?|methodology|study\s+design|patients?\s+and\s+methods?|experimental\s+setup|search\s+strategy|results?|findings?|outcomes?|empirical\s+results?|statistical\s+analysis|primary\s+outcomes?|discussion|conclusions?|references|bibliography|works\s+cited|literature\s+cited)\b(?:\s*[:.\-\u2014]+.*|\s*)$"""
  )
  private val METHODS_CANONICAL_SET = setOf(
    "method", "methods", "material and method", "materials and methods", "methodology",
    "study design", "patient and methods", "patients and methods", "experimental setup", "search strategy"
  )
  private val RESULTS_CANONICAL_SET = setOf(
    "result", "results", "finding", "findings", "outcome", "outcomes",
    "empirical results", "statistical analysis", "primary outcome", "primary outcomes"
  )
  private val TABLE_OR_FIGURE_REGEX = Regex(
    """(?i)\b(?:table\s*\d+|figure\s*\d+|fig\.\s*\d+|eTable\s*\d+|sTable\s*\d+)\b"""
  )
  private val REFERENCES_HEADER_REGEX = Regex(
    """(?im)^\s*(?:\d+(?:\.\d+)*\.?\s+)?(?:references|bibliography|works\s+cited|literature\s+cited)\s*$"""
  )
  private val SUPPLEMENT_REFERENCE_REGEX = Regex(
    """(?i)\b(?:supplement(?:ary)?(?:\s+(?:material|appendix|table|figure|file|data))?|online\s+appendix|eTable|eFigure|Table\s+S\d+|Figure\s+S\d+)\b"""
  )
  private val SUPPLEMENT_CONTENT_HEADER_REGEX = Regex(
    """(?im)^\s*(?:supplementary\s+(?:material|appendix|methods|tables?|results)|appendix\s+[a-z0-9])\b"""
  )

  private fun normalizeHeaderCanonical(rawHeader: String): String {
    val cleaned = rawHeader
      .lowercase(Locale.US)
      .replace(Regex("""^\s*(?:\[\s*page\s+\d+\s*\]\s*)?(?:\d+(?:\.\d+)*\.?\s+)?"""), "")
      .trim()
    return when {
      cleaned in METHODS_CANONICAL_SET -> "METHODS"
      cleaned in RESULTS_CANONICAL_SET -> "RESULTS"
      cleaned.startsWith("reference") || cleaned.startsWith("bibliography") || cleaned.contains("cited") -> "REFERENCES"
      cleaned == "abstract" -> "ABSTRACT"
      cleaned == "introduction" || cleaned == "background" -> "INTRODUCTION"
      cleaned == "discussion" -> "DISCUSSION"
      cleaned.startsWith("conclusion") -> "CONCLUSION"
      else -> cleaned.uppercase(Locale.US)
    }
  }

  /**
   * Detects structural section headers and measures non-empty body word spans between consecutive
   * section boundaries (or References cutoff). Inline headers like `Methods: text...` also count as
   * their own structural header ONLY when positioned at line start and followed by substantive text.
   */
  internal fun detectSectionAnchorRanges(trimmed: String): List<SectionAnchorRange> {
    if (trimmed.isBlank()) return emptyList()
    val matches = STRUCTURAL_SECTION_HEADER_REGEX.findAll(trimmed).toList()
    if (matches.isEmpty()) return emptyList()

    val ranges = mutableListOf<SectionAnchorRange>()
    for (i in matches.indices) {
      val m = matches[i]
      val headerKeyword = m.groupValues[1]
      val canonical = normalizeHeaderCanonical(headerKeyword)
      val startOffset = m.range.first
      val endOffset = if (i + 1 < matches.size) matches[i + 1].range.first else trimmed.length

      // Body starts immediately after the matched header keyword + delimiter punctuation on the header line
      val lineEnd = m.range.last + 1
      val matchedLine = m.value
      val colonOrDashIdx = matchedLine.indexOf(':')
      val bodyStartOffset = if (colonOrDashIdx >= 0) {
        (startOffset + colonOrDashIdx + 1).coerceAtMost(endOffset)
      } else {
        // Standalone heading line: body begins after this line
        lineEnd.coerceAtMost(endOffset)
      }
      val rawBody = trimmed.substring(bodyStartOffset, endOffset)
        .replace(Regex("""\[\s*PAGE\s+\d+\s*\]""", RegexOption.IGNORE_CASE), " ")
        .trim()
      val bodyWords = if (rawBody.isBlank()) 0 else rawBody.split(Regex("""\s+""")).size
      ranges.add(
        SectionAnchorRange(
          sectionName = canonical,
          headerText = headerKeyword.trim(),
          startOffset = startOffset,
          endOffset = endOffset,
          bodyWordCount = bodyWords
        )
      )
    }
    return ranges
  }

  private val METHODS_SUBSTANTIVE_INDICATOR_REGEX = Regex(
    """(?i)\b(?:randomiz\w*|randomis\w*|cohort|case[\s-]?control|cross[\s-]?sectional|meta[\s-]?analys\w*|systematic\s+review|regression|cox|kaplan|anova|t[\s-]?test|chi[\s-]?square|fisher|bayesian|model|sample|participants?|patients?|subjects?|enrolled|recruited|inclusion|exclusion|intervention|exposure|control|placebo|comparator|blinding|blinded|protocol|eligibility|database|search|outcomes?\s+were\s+(?:measured|defined|assessed)|statistical\s+analys\w*|data\s+collection|experimental|assay|measure\w*|dataset|benchmark|training|validation)\b"""
  )
  private val RESULTS_SUBSTANTIVE_INDICATOR_REGEX = Regex(
    """(?i)(?:\b\d+(?:\.\d+)?\s*%|\bp\s*[<=>≤≥]\s*0?\.\d+|\b(?:95%|90%|99%)\s*(?:ci|cri|confidence\s+interval)|\b(?:hr|or|rr|irr|smd|wmd|auc|beta|β)\s*[=:]?\s*-?\d+(?:\.\d+)?|\bn\s*=\s*\d+|\b(?:mortality|survival|incidence|prevalence|rate|score|mean|median|sd|iqr|effect|difference|reduction|increase|table\s*\d+|figure\s*\d+|fig\.\s*\d+|significant(?:ly)?|primary\s+outcome|secondary\s+outcome|accuracy|f1|rmse|mae)\b)"""
  )
  private val STUB_OR_ABSENT_SECTION_REGEX = Regex(
    """(?i)^\s*(?:none|n/?a|absent|not\s+applicable|not\s+reported|missing|tbd|placeholder|pending|see\s+supplement|omitted)[.\s]*$"""
  )

  private fun extractSectionBody(trimmed: String, range: SectionAnchorRange): String {
    val slice = trimmed.substring(range.startOffset.coerceAtLeast(0), range.endOffset.coerceAtMost(trimmed.length))
    val firstNewline = slice.indexOf('\n')
    val firstLine = if (firstNewline >= 0) slice.substring(0, firstNewline) else slice
    val colonIdx = firstLine.indexOf(':')
    val bodyStartInSlice = when {
      colonIdx >= 0 -> colonIdx + 1
      firstNewline >= 0 -> firstNewline + 1
      else -> slice.length
    }
    return slice.substring(bodyStartInSlice.coerceAtMost(slice.length))
      .replace(Regex("""\[\s*PAGE\s+\d+\s*\]""", RegexOption.IGNORE_CASE), " ")
      .trim()
  }

  private fun isSubstantiveMethodsSection(trimmed: String, range: SectionAnchorRange): Boolean {
    if (range.bodyWordCount < 8) return false
    val body = extractSectionBody(trimmed, range)
    if (body.isBlank() || STUB_OR_ABSENT_SECTION_REGEX.matches(body)) return false
    return METHODS_SUBSTANTIVE_INDICATOR_REGEX.findAll(body).count() >= 1
  }

  private fun isSubstantiveResultsSection(trimmed: String, range: SectionAnchorRange): Boolean {
    if (range.bodyWordCount < 8) return false
    val body = extractSectionBody(trimmed, range)
    if (body.isBlank() || STUB_OR_ABSENT_SECTION_REGEX.matches(body)) return false
    val hasQuantNumber = Regex("""\b\d+(?:\.\d+)?%?\b""").containsMatchIn(body)
    return RESULTS_SUBSTANTIVE_INDICATOR_REGEX.findAll(body).count() >= 1 &&
      (hasQuantNumber || range.bodyWordCount >= 12)
  }

  fun assess(
    manuscriptText: String,
    coverageReport: DocumentCoverageReport?,
    attachedBitmapCount: Int,
    pdfVisionDigestSha256: String = "",
    useExternalTextOnlyProvider: Boolean = false,
    supplementAttachedText: String = "",
    sourceFormat: String = "",
    recomputedVisionDigestSha256: String = "",
    recomputedVisionManifest: com.example.util.PdfVisionManifestResult? = null
  ): DocumentReadinessAssessment {
    val trimmed = manuscriptText.trim()
    val words = if (trimmed.isBlank()) 0 else trimmed.split(Regex("""\s+""")).size
    val formatUpper = sourceFormat.trim().uppercase(Locale.US)
    val engineLabel = coverageReport?.extractionEngine.orEmpty()

    if (engineLabel.contains("Unsupported", ignoreCase = true) ||
      (formatUpper.isNotBlank() && formatUpper !in SUPPORTED_FORMATS)
    ) {
      return DocumentReadinessAssessment(
        readiness = DocumentReadiness.UNSUPPORTED_FORMAT,
        searchableTextExists = false,
        pageCountPlausible = false,
        methodsPresent = false,
        resultsPresent = false,
        tablesAndFiguresDetectable = false,
        referencesSeparated = false,
        extractionQualityAcceptable = false,
        visionPagesBound = false,
        supplementStatus = SupplementStatus.UNKNOWN,
        reasons = listOf("Unsupported document format '${sourceFormat.ifBlank { engineLabel.ifBlank { "unknown" } }}'."),
        requestedActions = listOf("Convert and upload the manuscript as a text-searchable PDF, Word (.docx), or plain text file."),
        visionDigestVerified = false
      )
    }

    val isScannedVisionOnly = engineLabel.contains("Vision-Only", ignoreCase = true) ||
      trimmed.startsWith("PDF MANUSCRIPT (SCANNED / IMAGE-BASED)")
    val searchableTextExists = !isScannedVisionOnly && words >= 15
    val totalPages = coverageReport?.totalPages ?: 1
    val extractedPages = coverageReport?.extractedPages ?: if (trimmed.isNotBlank()) 1 else 0
    val pageCountPlausible = totalPages >= 1 &&
      ((isScannedVisionOnly && attachedBitmapCount >= totalPages) ||
        (extractedPages >= 1 && (isScannedVisionOnly || words >= maxOf(10, extractedPages * 12))))

    // Detect garbled/replacement-char text corruption
    val replacementCharCount = trimmed.count { it == '\uFFFD' }
    val nonReadableRatio = if (trimmed.isEmpty()) 1.0 else replacementCharCount.toDouble() / trimmed.length.toDouble()
    val lowTextPenalty = coverageReport?.lowTextPages?.size ?: 0
    val extractionQualityAcceptable = when {
      trimmed.isBlank() && attachedBitmapCount == 0 -> false
      nonReadableRatio > 0.02 -> false
      isScannedVisionOnly && useExternalTextOnlyProvider -> false
      isScannedVisionOnly && attachedBitmapCount < totalPages -> false
      !isScannedVisionOnly && totalPages >= 4 && words < 60 && attachedBitmapCount == 0 -> false
      !isScannedVisionOnly && coverageReport != null && coverageReport.omittedPages.isNotEmpty() -> false
      !isScannedVisionOnly && totalPages > 0 && lowTextPenalty > totalPages / 2 && words < 120 -> false
      else -> true
    }

    val sectionRanges = detectSectionAnchorRanges(trimmed)
    val refOffset = REFERENCES_HEADER_REGEX.findAll(trimmed).lastOrNull()?.range?.first ?: trimmed.length

    val methodsPresent = sectionRanges.any {
      it.sectionName == "METHODS" &&
        it.startOffset < refOffset &&
        isSubstantiveMethodsSection(trimmed, it)
    }
    val resultsPresent = sectionRanges.any {
      it.sectionName == "RESULTS" &&
        it.startOffset < refOffset &&
        isSubstantiveResultsSection(trimmed, it)
    }
    val tablesAndFiguresDetectable = TABLE_OR_FIGURE_REGEX.containsMatchIn(trimmed)
    val refMatch = REFERENCES_HEADER_REGEX.findAll(trimmed).lastOrNull()
    val referencesSeparated = refMatch != null && refMatch.range.first >= (trimmed.length * 0.25).toInt()

    // PDF vision pages MUST be cryptographically bound via a non-null recomputed
    // PdfVisionManifestResult whenever attachedBitmapCount > 0. Bare caller-supplied
    // recomputedVisionDigestSha256 strings without a structured manifest NEVER verify bitmaps.
    val normalizedProvidedDigest = pdfVisionDigestSha256.trim().lowercase(Locale.US)
    val coverageDigest = coverageReport?.pdfVisionDigestSha256?.trim()?.lowercase(Locale.US).orEmpty()
    val normalizedExplicitRecomputedString = recomputedVisionDigestSha256.trim().lowercase(Locale.US)
    val manifestDigest = recomputedVisionManifest?.sha256Hex?.trim()?.lowercase(Locale.US).orEmpty()
    val manifestRecordsValid = if (attachedBitmapCount <= 0) {
      true
    } else if (recomputedVisionManifest == null) {
      false
    } else {
      val orderedPageNums = recomputedVisionManifest.pageRecords.map { it.pageNumber }
      val expectedPages = coverageReport?.visionPageNumbers.orEmpty()
      val uniquePageNums = orderedPageNums.distinct().size == orderedPageNums.size
      val explicitStringMatches = normalizedExplicitRecomputedString.isBlank() ||
        normalizedExplicitRecomputedString == manifestDigest
      recomputedVisionManifest.visionEnabled &&
        recomputedVisionManifest.bitmapCount == attachedBitmapCount &&
        recomputedVisionManifest.pageRecords.size == attachedBitmapCount &&
        uniquePageNums &&
        explicitStringMatches &&
        PdfVisionHasher.isValidSha256Hex(manifestDigest) &&
        recomputedVisionManifest.pageRecords.all { rec ->
          rec.pageNumber > 0 &&
            rec.width > 0 &&
            rec.height > 0 &&
            PdfVisionHasher.isValidSha256Hex(rec.sha256Hex)
        } &&
        (expectedPages.isEmpty() || orderedPageNums == expectedPages)
    }
    val visionDigestVerified = if (attachedBitmapCount <= 0) {
      true
    } else {
      val validProvided = PdfVisionHasher.isValidSha256Hex(normalizedProvidedDigest)
      val recomputedMatches = manifestRecordsValid && manifestDigest == normalizedProvidedDigest
      val coverageMatches = coverageDigest.isBlank() ||
        (PdfVisionHasher.isValidSha256Hex(coverageDigest) && coverageDigest == normalizedProvidedDigest)
      validProvided && recomputedMatches && coverageMatches
    }
    val visionPagesBound = if (attachedBitmapCount <= 0) {
      true
    } else {
      visionDigestVerified &&
        (coverageReport == null || coverageReport.visionPageNumbers.isEmpty() || coverageReport.visionPageNumbers.size == attachedBitmapCount)
    }

    val supplementReferenced = SUPPLEMENT_REFERENCE_REGEX.containsMatchIn(trimmed)
    val supplementInline = SUPPLEMENT_CONTENT_HEADER_REGEX.containsMatchIn(trimmed)
    val supplementStatus = when {
      supplementAttachedText.isNotBlank() || supplementInline -> SupplementStatus.PRESENT
      supplementReferenced -> SupplementStatus.ABSENT
      else -> SupplementStatus.UNKNOWN
    }

    val reasons = mutableListOf<String>()
    val actions = mutableListOf<String>()

    if (trimmed.isBlank() && attachedBitmapCount == 0) {
      reasons.add("No searchable manuscript text or rendered document pages were extracted.")
      actions.add("Upload a text-searchable PDF, Word (.docx), or paste the full manuscript.")
      return DocumentReadinessAssessment(
        readiness = DocumentReadiness.EXTRACTION_FAILURE,
        searchableTextExists = false,
        pageCountPlausible = false,
        methodsPresent = false,
        resultsPresent = false,
        tablesAndFiguresDetectable = false,
        referencesSeparated = false,
        extractionQualityAcceptable = false,
        visionPagesBound = visionPagesBound,
        supplementStatus = supplementStatus,
        reasons = reasons,
        requestedActions = actions,
        detectedSectionAnchors = sectionRanges,
        visionDigestVerified = visionDigestVerified
      )
    }

    if (nonReadableRatio > 0.02 || (!isScannedVisionOnly && totalPages >= 4 && words < 60 && attachedBitmapCount == 0)) {
      reasons.add("Text extraction appears corrupted or lacked a valid Unicode font map ($words words across $totalPages page(s)).")
      actions.add("Run OCR or export a clean text-searchable PDF / Word (.docx) copy.")
      return DocumentReadinessAssessment(
        readiness = DocumentReadiness.EXTRACTION_FAILURE,
        searchableTextExists = false,
        pageCountPlausible = pageCountPlausible,
        methodsPresent = methodsPresent,
        resultsPresent = resultsPresent,
        tablesAndFiguresDetectable = tablesAndFiguresDetectable,
        referencesSeparated = referencesSeparated,
        extractionQualityAcceptable = false,
        visionPagesBound = visionPagesBound,
        supplementStatus = supplementStatus,
        reasons = reasons,
        requestedActions = actions,
        detectedSectionAnchors = sectionRanges,
        visionDigestVerified = visionDigestVerified
      )
    }

    if (!visionPagesBound) {
      reasons.add("Attached PDF vision pages ($attachedBitmapCount) lack a cryptographically verified SHA-256 bitmap digest.")
      actions.add("Re-render and bind PDF page bitmaps with a verified SHA-256 vision digest before audit.")
    }
    if (isScannedVisionOnly && attachedBitmapCount < totalPages) {
      reasons.add("Scanned PDF requires full-page coverage ($attachedBitmapCount/$totalPages page images attached).")
      actions.add("Provide OCR text or attach all rendered pages.")
    }
    if (isScannedVisionOnly && useExternalTextOnlyProvider) {
      reasons.add("Scanned image-only PDF cannot be inspected by a text-only external API provider.")
      actions.add("Provide OCR text or switch to a multimodal vision provider.")
    }
    if (!methodsPresent) {
      reasons.add("Structured Methods section with substantive content could not be reliably identified.")
      actions.add("Include the complete Methods section before requesting a verified referee verdict.")
    }
    if (!resultsPresent) {
      reasons.add("Structured Results section with substantive content could not be reliably identified.")
      actions.add("Include the complete Results section and primary outcome tables.")
    }
    if (coverageReport != null && coverageReport.omittedPages.isNotEmpty()) {
      reasons.add("Extraction omitted ${coverageReport.omittedPages.size} page(s): ${coverageReport.omittedPages.joinToString(",")}.")
      actions.add("Ensure 100% of manuscript pages are extracted before final adjudication.")
    }

    val isIncomplete = !visionPagesBound ||
      !extractionQualityAcceptable ||
      !pageCountPlausible ||
      (!isScannedVisionOnly && (!methodsPresent || !resultsPresent))

    if (isIncomplete) {
      return DocumentReadinessAssessment(
        readiness = DocumentReadiness.INCOMPLETE,
        searchableTextExists = searchableTextExists,
        pageCountPlausible = pageCountPlausible,
        methodsPresent = methodsPresent,
        resultsPresent = resultsPresent,
        tablesAndFiguresDetectable = tablesAndFiguresDetectable,
        referencesSeparated = referencesSeparated,
        extractionQualityAcceptable = extractionQualityAcceptable,
        visionPagesBound = visionPagesBound,
        supplementStatus = supplementStatus,
        reasons = reasons,
        requestedActions = actions.ifEmpty { listOf("Upload the complete manuscript with Methods, Results, and tables.") },
        lowTextPageCount = lowTextPenalty,
        detectedSectionAnchors = sectionRanges,
        visionDigestVerified = visionDigestVerified
      )
    }

    val limitationReasons = mutableListOf<String>()
    val limitationActions = mutableListOf<String>()
    if (isScannedVisionOnly) {
      limitationReasons.add("Scanned image-only PDF lacks a searchable text layer; deterministic text/table checks cannot verify quotes without OCR.")
      limitationActions.add("Provide an OCR-processed PDF so exact source anchors and numerical tables can be verified.")
    }
    if (supplementStatus == SupplementStatus.ABSENT) {
      limitationReasons.add("Manuscript references supplementary material that is not attached.")
      limitationActions.add("Attach supplementary tables/appendices if verification depends on supplement-only models.")
    }
    if (!tablesAndFiguresDetectable) {
      limitationReasons.add("No explicit Table/Figure markers were detected in extracted text.")
      limitationActions.add("Verify primary numerical tables directly if figures/tables were embedded as images.")
    }
    if (!referencesSeparated) {
      limitationReasons.add("References/Bibliography boundary could not be clearly separated from body text.")
      limitationActions.add("Verify citation separation manually so reference items do not affect claim extraction.")
    }
    if (lowTextPenalty > 0) {
      limitationReasons.add("$lowTextPenalty page(s) had sparse text (possibly figure-heavy).")
    }

    val finalReadiness = if (limitationReasons.isNotEmpty()) {
      DocumentReadiness.READY_WITH_LIMITATIONS
    } else {
      DocumentReadiness.READY
    }

    return DocumentReadinessAssessment(
      readiness = finalReadiness,
      searchableTextExists = searchableTextExists,
      pageCountPlausible = pageCountPlausible,
      methodsPresent = methodsPresent,
      resultsPresent = resultsPresent,
      tablesAndFiguresDetectable = tablesAndFiguresDetectable,
      referencesSeparated = referencesSeparated,
      extractionQualityAcceptable = extractionQualityAcceptable,
      visionPagesBound = visionPagesBound,
      supplementStatus = supplementStatus,
      reasons = limitationReasons,
      requestedActions = limitationActions,
      lowTextPageCount = lowTextPenalty,
      detectedSectionAnchors = sectionRanges,
      visionDigestVerified = visionDigestVerified
    )
  }
}
