package com.example.data.remote

import android.content.Context
import android.net.Uri
import com.example.data.ai.ExternalApiGatewayClient
import com.example.util.ExtractedManuscriptFile
import com.example.util.ManuscriptExtractor
import com.example.util.ManuscriptInputFormat
import com.example.util.PdfSourceCache
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

sealed interface ScholarlyIdentifier {
  data class Doi(val normalizedDoi: String) : ScholarlyIdentifier
  data class Arxiv(val normalizedId: String) : ScholarlyIdentifier
}

data class FetchedScholarlyMetadata(
  val identifier: ScholarlyIdentifier,
  val title: String,
  val authors: String,
  val year: String,
  val venueOrCitation: String,
  val abstractText: String = "",
  val pdfCandidateUrls: List<String> = emptyList(),
  val sourceLabel: String = ""
)

data class FetchedScholarlyDocument(
  val metadata: FetchedScholarlyMetadata,
  val extractedManuscript: ExtractedManuscriptFile?,
  val cachedPdfFile: File?,
  val pdfDownloaded: Boolean,
  val notice: String
)

/**
 * SSRF-pinned HTTPS resolver for Crossref (DOI) and arXiv APIs + open-access PDF downloads.
 * Every origin host and every HTTP redirect hop is verified via
 * [ExternalApiGatewayClient.validateAndPinEndpoint] + [ExternalApiGatewayClient.PinnedPublicSSLSocketFactory].
 */
object ScholarlyDocumentFetcher {
  private const val MAX_JSON_OR_XML_BYTES = 2 * 1024 * 1024 // 2 MB metadata cap
  internal const val MAX_PDF_DOWNLOAD_BYTES = 25 * 1024 * 1024 // 25 MB strict PDF stream cap
  private const val MAX_REDIRECT_HOPS = 5

  private val ARXIV_MODERN_REGEX = Regex("""(?i)^(?:arxiv:)?(\d{4}\.\d{4,5}(?:v\d+)?)$""")
  private val ARXIV_LEGACY_REGEX = Regex("""(?i)^(?:arxiv:)?([a-z\-]+(?:\.[a-z\-]+)?/\d{7}(?:v\d+)?)$""")
  private val DOI_REGEX = Regex("""(?i)\b(10\.\d{4,9}/[^\s"<>]+)\b""")

  internal fun parseIdentifier(rawInput: String): ScholarlyIdentifier? {
    val trimmed = rawInput.trim()
      .removePrefix("https://doi.org/")
      .removePrefix("http://doi.org/")
      .removePrefix("https://dx.doi.org/")
      .removePrefix("http://dx.doi.org/")
      .removePrefix("doi:")
      .trim()
    if (trimmed.isBlank()) return null

    // Check arXiv URLs first (including https://arxiv.org/abs/2301.12345 or /pdf/2301.12345v2.pdf)
    val arxivUrlMatch = Regex("""(?i)^https?://(?:export\.)?arxiv\.org/(?:abs|pdf)/([a-z0-9._/\-]+?)(?:\.pdf)?(?:\?.*)?$""")
      .matchEntire(rawInput.trim())
    if (arxivUrlMatch != null) {
      return ScholarlyIdentifier.Arxiv(arxivUrlMatch.groupValues[1].trim())
    }

    val arxivMod = ARXIV_MODERN_REGEX.matchEntire(trimmed)
    if (arxivMod != null) {
      return ScholarlyIdentifier.Arxiv(arxivMod.groupValues[1].trim())
    }

    val arxivLeg = ARXIV_LEGACY_REGEX.matchEntire(trimmed)
    if (arxivLeg != null) {
      return ScholarlyIdentifier.Arxiv(arxivLeg.groupValues[1].trim())
    }

    val doiMatch = DOI_REGEX.find(trimmed)
    if (doiMatch != null) {
      val cleanDoi = doiMatch.groupValues[1].trim().trimEnd('.', ',', ';', ')')
      return ScholarlyIdentifier.Doi(cleanDoi)
    }

    return null
  }

  suspend fun fetchScholarlyDocument(
    context: Context,
    rawQuery: String,
    ownerScope: String,
    renderPdfBitmaps: Boolean = true
  ): Result<FetchedScholarlyDocument> = withContext(Dispatchers.IO) {
    try {
      val id = parseIdentifier(rawQuery)
        ?: return@withContext Result.failure(
          IllegalArgumentException("Enter a valid DOI (e.g. 10.1038/...) or arXiv ID (e.g. 2301.12345).")
        )

      val metadata = when (id) {
        is ScholarlyIdentifier.Arxiv -> fetchArxivMetadata(id.normalizedId)
        is ScholarlyIdentifier.Doi -> fetchCrossrefMetadata(id.normalizedDoi)
      }

      var downloadedPdfBytes: ByteArray? = null
      var downloadFailureNote: String? = null
      for (pdfUrl in metadata.pdfCandidateUrls.distinct()) {
        val candidate = runCatching {
          downloadValidatedBytes(
            url = pdfUrl,
            acceptHeader = "application/pdf,application/octet-stream;q=0.9,*/*;q=0.5",
            maxBytes = MAX_PDF_DOWNLOAD_BYTES
          )
        }
        val bytes = candidate.getOrNull()
        if (bytes != null && isPdfHeader(bytes)) {
          downloadedPdfBytes = bytes
          break
        } else if (bytes != null) {
          downloadFailureNote = "Publisher returned a non-PDF landing page (likely paywalled)."
        } else {
          downloadFailureNote = candidate.exceptionOrNull()?.localizedMessage
        }
      }

      if (downloadedPdfBytes != null) {
        val docKey = when (id) {
          is ScholarlyIdentifier.Arxiv -> "arxiv_${id.normalizedId}"
          is ScholarlyIdentifier.Doi -> "doi_${id.normalizedDoi}"
        }
        val cachedFile = PdfSourceCache.saveBytesToCache(
          context = context,
          ownerScope = ownerScope,
          documentKey = docKey,
          bytes = downloadedPdfBytes
        ) ?: throw IllegalStateException("Failed to cache downloaded PDF on device.")

        val extracted = ManuscriptExtractor.extractFromUri(
          context = context,
          uri = Uri.fromFile(cachedFile),
          renderPdfBitmaps = renderPdfBitmaps
        ).getOrThrow()

        val displayTitle = metadata.title.ifBlank { extracted.inferredTitle }
        val updatedExtracted = extracted.copy(
          inferredTitle = displayTitle,
          summaryNotice = "Fetched ${metadata.sourceLabel} PDF (${extracted.pageCount} pages, ${extracted.wordCount} words)"
        )
        return@withContext Result.success(
          FetchedScholarlyDocument(
            metadata = metadata.copy(title = displayTitle),
            extractedManuscript = updatedExtracted,
            cachedPdfFile = cachedFile,
            pdfDownloaded = true,
            notice = updatedExtracted.summaryNotice
          )
        )
      }

      // Paywall or metadata-only fallback: still populate bibliographic metadata + abstract cleanly
      val fallbackBody = buildString {
        if (metadata.abstractText.isNotBlank()) {
          appendLine("[PAGE 1]")
          appendLine(metadata.title)
          if (metadata.authors.isNotBlank()) appendLine(metadata.authors)
          appendLine()
          appendLine("Abstract")
          appendLine(metadata.abstractText)
        }
      }.trim()

      val extractedFallback = if (fallbackBody.isNotBlank()) {
        ManuscriptExtractor.extractPlainTextFromString(
          rawText = fallbackBody,
          fileName = when (id) {
            is ScholarlyIdentifier.Arxiv -> "${id.normalizedId}_metadata.txt"
            is ScholarlyIdentifier.Doi -> "${id.normalizedDoi.replace('/', '_')}_metadata.txt"
          }
        ).copy(
          format = ManuscriptInputFormat.TEXT,
          inferredTitle = metadata.title.ifBlank { "Fetched DOI Metadata" },
          summaryNotice = "Metadata + Abstract imported (${metadata.sourceLabel}); open-access PDF unavailable — attach local PDF if you have institutional access."
        )
      } else {
        null
      }

      val reason = downloadFailureNote?.let { " ($it)" }.orEmpty()
      Result.success(
        FetchedScholarlyDocument(
          metadata = metadata,
          extractedManuscript = extractedFallback,
          cachedPdfFile = null,
          pdfDownloaded = false,
          notice = if (extractedFallback != null) {
            extractedFallback.summaryNotice + reason
          } else {
            "Imported bibliographic metadata from ${metadata.sourceLabel}; open-access PDF unavailable$reason."
          }
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      Result.failure(e)
    }
  }

  private fun fetchArxivMetadata(arxivId: String): FetchedScholarlyMetadata {
    val encoded = URLEncoder.encode(arxivId, "UTF-8")
    val apiUrl = "https://export.arxiv.org/api/query?id_list=$encoded"
    val xmlBytes = downloadValidatedBytes(
      url = apiUrl,
      acceptHeader = "application/atom+xml,application/xml;q=0.9",
      maxBytes = MAX_JSON_OR_XML_BYTES
    )
    return parseArxivAtomXml(xmlBytes.toString(Charsets.UTF_8), arxivId)
  }

  private fun fetchCrossrefMetadata(doi: String): FetchedScholarlyMetadata {
    val encoded = URLEncoder.encode(doi, "UTF-8").replace("%2F", "/")
    val apiUrl = "https://api.crossref.org/works/$encoded"
    val jsonBytes = downloadValidatedBytes(
      url = apiUrl,
      acceptHeader = "application/json",
      maxBytes = MAX_JSON_OR_XML_BYTES
    )
    return parseCrossrefWorkJson(jsonBytes.toString(Charsets.UTF_8), doi)
  }

  internal fun parseCrossrefWorkJson(rawJson: String, doi: String): FetchedScholarlyMetadata {
    val root = JSONObject(rawJson)
    val msg = root.optJSONObject("message")
      ?: throw IllegalStateException("Crossref returned an unexpected payload for DOI $doi.")

    val titleArr = msg.optJSONArray("title")
    val title = (0 until (titleArr?.length() ?: 0))
      .mapNotNull { titleArr?.optString(it)?.trim()?.takeIf { t -> t.isNotBlank() } }
      .firstOrNull()
      ?.replace(Regex("""\s+"""), " ")
      .orEmpty()

    val authorArr = msg.optJSONArray("author")
    val authorsList = buildList {
      if (authorArr != null) {
        for (i in 0 until authorArr.length()) {
          val a = authorArr.optJSONObject(i) ?: continue
          val given = a.optString("given", "").trim()
          val family = a.optString("family", "").trim()
          val name = a.optString("name", "").trim()
          val full = when {
            given.isNotBlank() && family.isNotBlank() -> "$given $family"
            family.isNotBlank() -> family
            name.isNotBlank() -> name
            else -> ""
          }
          if (full.isNotBlank()) add(full)
        }
      }
    }
    val authors = when {
      authorsList.size <= 4 -> authorsList.joinToString(", ")
      else -> authorsList.take(3).joinToString(", ") + " et al."
    }

    val year = extractCrossrefYear(msg)
    val containerArr = msg.optJSONArray("container-title")
    val journal = containerArr?.optString(0, "")?.trim().orEmpty()
    val venueOrCitation = listOfNotNull(
      journal.takeIf { it.isNotBlank() },
      "DOI: $doi"
    ).joinToString(" • ")

    val rawAbstract = msg.optString("abstract", "")
      .replace(Regex("""<[^>]+>"""), " ")
      .replace(Regex("""\s+"""), " ")
      .trim()

    val pdfLinks = buildList {
      val linkArr = msg.optJSONArray("link")
      if (linkArr != null) {
        for (i in 0 until linkArr.length()) {
          val linkObj = linkArr.optJSONObject(i) ?: continue
          val ct = linkObj.optString("content-type", "").lowercase(Locale.US)
          val url = linkObj.optString("URL", "").trim()
          if (url.startsWith("https://", ignoreCase = true) &&
            (ct.contains("pdf") || url.lowercase(Locale.US).endsWith(".pdf"))
          ) {
            add(url)
          }
        }
      }
      // If publisher URL is an arXiv DOI (10.48550/arXiv.XXXX), synthesize arXiv direct PDF
      if (doi.lowercase(Locale.US).startsWith("10.48550/arxiv.")) {
        val arxivId = doi.trim().lowercase(Locale.US).substringAfter("10.48550/arxiv.", "")
        if (arxivId.isNotBlank()) {
          add("https://arxiv.org/pdf/$arxivId.pdf")
        }
      }
    }

    return FetchedScholarlyMetadata(
      identifier = ScholarlyIdentifier.Doi(doi),
      title = title,
      authors = authors,
      year = year,
      venueOrCitation = venueOrCitation,
      abstractText = rawAbstract,
      pdfCandidateUrls = pdfLinks,
      sourceLabel = "Crossref DOI"
    )
  }

  private fun extractCrossrefYear(msg: JSONObject): String {
    for (field in listOf("published-print", "published-online", "issued", "created")) {
      val obj = msg.optJSONObject(field) ?: continue
      val parts = obj.optJSONArray("date-parts")?.optJSONArray(0) ?: continue
      val y = parts.optInt(0, 0)
      if (y in 1800..2100) return y.toString()
    }
    return ""
  }

  internal fun parseArxivAtomXml(rawXml: String, arxivId: String): FetchedScholarlyMetadata {
    val factory = XmlPullParserFactory.newInstance().apply {
      isNamespaceAware = true
    }
    runCatching { factory.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
    val parser = factory.newPullParser()
    parser.setInput(ByteArrayInputStream(rawXml.toByteArray(Charsets.UTF_8)), "UTF-8")

    var insideEntry = false
    var currentTag = ""
    var title = ""
    var summary = ""
    var published = ""
    var primaryCategory = ""
    val authors = mutableListOf<String>()
    val pdfLinks = mutableListOf<String>()

    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
      when (event) {
        XmlPullParser.START_TAG -> {
          currentTag = parser.name.orEmpty().lowercase(Locale.US)
          if (currentTag == "entry") {
            insideEntry = true
          } else if (insideEntry && currentTag == "link") {
            val linkTitle = parser.getAttributeValue(null, "title")?.lowercase(Locale.US).orEmpty()
            val linkType = parser.getAttributeValue(null, "type")?.lowercase(Locale.US).orEmpty()
            val href = parser.getAttributeValue(null, "href")?.trim().orEmpty()
            if (href.isNotBlank() && (linkTitle == "pdf" || linkType == "application/pdf")) {
              val httpsHref = if (href.startsWith("http://arxiv.org/")) {
                "https://" + href.removePrefix("http://")
              } else {
                href
              }
              if (httpsHref.startsWith("https://")) {
                pdfLinks.add(httpsHref)
              }
            }
          } else if (insideEntry && (currentTag == "primary_category" || currentTag.endsWith(":primary_category"))) {
            primaryCategory = parser.getAttributeValue(null, "term")?.trim().orEmpty()
          }
        }
        XmlPullParser.TEXT -> {
          if (insideEntry) {
            val text = parser.text?.trim().orEmpty()
            if (text.isNotEmpty()) {
              when (currentTag) {
                "title" -> title = (title + " " + text).trim()
                "summary" -> summary = (summary + " " + text).trim()
                "published" -> if (published.isBlank()) published = text
                "name" -> authors.add(text)
              }
            }
          }
        }
        XmlPullParser.END_TAG -> {
          val tag = parser.name.orEmpty().lowercase(Locale.US)
          if (tag == "entry") {
            insideEntry = false
          }
          currentTag = ""
        }
      }
      event = parser.next()
    }

    if (title.isBlank() && authors.isEmpty()) {
      throw IllegalStateException("No matching arXiv entry found for ID '$arxivId'.")
    }
    val year = Regex("""\b(19|20)\d{2}\b""").find(published)?.value.orEmpty()
    val authorLine = when {
      authors.size <= 4 -> authors.joinToString(", ")
      else -> authors.take(3).joinToString(", ") + " et al."
    }
    val cleanId = arxivId.removePrefix("arXiv:").removePrefix("arxiv:")
    pdfLinks.add("https://arxiv.org/pdf/$cleanId.pdf")

    val venue = listOfNotNull(
      "arXiv:$cleanId",
      primaryCategory.takeIf { it.isNotBlank() }
    ).joinToString(" • ")

    return FetchedScholarlyMetadata(
      identifier = ScholarlyIdentifier.Arxiv(cleanId),
      title = title.replace(Regex("""\s+"""), " ").trim(),
      authors = authorLine,
      year = year,
      venueOrCitation = venue,
      abstractText = summary.replace(Regex("""\s+"""), " ").trim(),
      pdfCandidateUrls = pdfLinks.distinct(),
      sourceLabel = "arXiv"
    )
  }

  internal fun isPdfHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 5) return false
    return bytes[0] == '%'.code.toByte() &&
      bytes[1] == 'P'.code.toByte() &&
      bytes[2] == 'D'.code.toByte() &&
      bytes[3] == 'F'.code.toByte() &&
      bytes[4] == '-'.code.toByte()
  }

  internal fun resolveAndValidateRedirectUrl(
    currentUrl: String,
    locationHeader: String
  ): String {
    val resolved = java.net.URI(currentUrl).resolve(locationHeader.trim()).toString()
    ExternalApiGatewayClient.validateAndPinEndpoint(resolved, resolveDns = false)
    return resolved
  }

  private fun downloadValidatedBytes(
    url: String,
    acceptHeader: String,
    maxBytes: Int
  ): ByteArray {
    var currentUrl = url
    for (hop in 0..MAX_REDIRECT_HOPS) {
      val validated = ExternalApiGatewayClient.validateAndPinEndpoint(currentUrl, resolveDns = true)
      val connection = (validated.url.openConnection() as HttpURLConnection).apply {
        if (this is HttpsURLConnection && validated.pinnedAddress != null) {
          val baseFactory = sslSocketFactory ?: HttpsURLConnection.getDefaultSSLSocketFactory()
          sslSocketFactory = ExternalApiGatewayClient.PinnedPublicSSLSocketFactory(
            delegate = baseFactory,
            expectedHost = validated.host,
            pinnedAddress = validated.pinnedAddress
          )
        }
        requestMethod = "GET"
        instanceFollowRedirects = false // Mandatory: re-validate every redirect hop for SSRF protection
        connectTimeout = 20_000
        readTimeout = 45_000
        setRequestProperty("Accept", acceptHeader)
        setRequestProperty("User-Agent", "PaperCritic/1.0 (mailto:support@papercritic.app)")
      }
      try {
        val code = connection.responseCode
        if (code in listOf(301, 302, 303, 307, 308)) {
          val location = connection.getHeaderField("Location")?.trim().orEmpty()
          if (location.isBlank()) {
            throw IllegalStateException("Redirect $code missing Location header.")
          }
          currentUrl = resolveAndValidateRedirectUrl(currentUrl, location)
          continue
        }
        if (code !in 200..299) {
          val errBody = connection.errorStream?.use { readStreamBoundedBytes(it, 8192).toString(Charsets.UTF_8) }.orEmpty()
          throw IllegalStateException("HTTP $code from ${validated.host}: ${errBody.take(180)}")
        }
        return connection.inputStream.use { readStreamBoundedBytes(it, maxBytes) }
      } finally {
        connection.disconnect()
      }
    }
    throw IllegalStateException("Exceeded maximum redirect hops ($MAX_REDIRECT_HOPS).")
  }

  private fun readStreamBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var totalRead = 0
    while (true) {
      val toRead = minOf(buffer.size, (maxBytes + 1) - totalRead)
      if (toRead <= 0) break
      val read = input.read(buffer, 0, toRead)
      if (read <= 0) break
      if (totalRead + read > maxBytes) {
        throw IllegalStateException(
          "Downloaded scholarly artifact exceeded ${maxBytes / (1024 * 1024)} MB safety limit."
        )
      }
      out.write(buffer, 0, read)
      totalRead += read
    }
    return out.toByteArray()
  }
}
