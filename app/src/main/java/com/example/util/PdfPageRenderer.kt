package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Normalized [0f..1f] rectangle in top-left image coordinates (`left, top, right, bottom`).
 */
data class NormalizedHighlightBox(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float
) {
  fun clamped(): NormalizedHighlightBox = NormalizedHighlightBox(
    left = left.coerceIn(0f, 1f),
    top = top.coerceIn(0f, 1f),
    right = right.coerceIn(0f, 1f),
    bottom = bottom.coerceIn(0f, 1f)
  )
}

data class RenderedPdfPageResult(
  val pageNumber: Int,
  val totalPages: Int,
  val bitmap: Bitmap,
  val highlights: List<NormalizedHighlightBox> = emptyList()
)

/**
 * Owner-scoped on-device PDF source file cache so the visual PDF Page Zoom Inspector works for
 * imported PDFs, DOI/arXiv downloads, and reopened dossiers without cross-account leakage.
 */
object PdfSourceCache {
  private const val DIR_NAME = "pdf_sources"
  private const val MAX_CACHED_FILES_PER_OWNER = 8
  private const val MAX_CACHE_FILE_BYTES = 40L * 1024L * 1024L

  private fun safeToken(raw: String): String {
    val clean = raw.trim().replace(Regex("""[^a-zA-Z0-9_-]"""), "_").take(40)
    return clean.ifBlank { "anon" }
  }

  fun fileForKey(context: Context, ownerScope: String, documentKey: String): File {
    val dir = File(context.cacheDir, DIR_NAME)
    if (!dir.exists()) dir.mkdirs()
    val scopeTok = safeToken(ownerScope)
    val docDigest = MessageDigest.getInstance("SHA-256")
      .digest(documentKey.ifBlank { "default_pdf" }.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
      .take(24)
    return File(dir, "${scopeTok}_$docDigest.pdf")
  }

  suspend fun saveUriToCache(
    context: Context,
    ownerScope: String,
    documentKey: String,
    uri: Uri
  ): File? = withContext(Dispatchers.IO) {
    runCatching {
      context.contentResolver.openInputStream(uri)?.use { stream ->
        saveStreamToCache(context, ownerScope, documentKey, stream)
      }
    }.getOrNull()
  }

  suspend fun saveBytesToCache(
    context: Context,
    ownerScope: String,
    documentKey: String,
    bytes: ByteArray
  ): File? = withContext(Dispatchers.IO) {
    if (bytes.size < 8) return@withContext null
    runCatching {
      bytes.inputStream().use { stream ->
        saveStreamToCache(context, ownerScope, documentKey, stream)
      }
    }.getOrNull()
  }

  private fun saveStreamToCache(
    context: Context,
    ownerScope: String,
    documentKey: String,
    input: InputStream
  ): File? {
    val target = fileForKey(context, ownerScope, documentKey)
    val temp = File(target.parentFile, "${target.name}.tmp")
    var totalBytes = 0L
    FileOutputStream(temp).use { fos ->
      val buf = ByteArray(8192)
      while (true) {
        val read = input.read(buf)
        if (read <= 0) break
        totalBytes += read
        if (totalBytes > MAX_CACHE_FILE_BYTES) {
          temp.delete()
          return null
        }
        fos.write(buf, 0, read)
      }
      fos.flush()
    }
    if (totalBytes < 8) {
      temp.delete()
      return null
    }
    if (target.exists()) target.delete()
    if (!temp.renameTo(target)) {
      temp.copyTo(target, overwrite = true)
      temp.delete()
    }
    target.setLastModified(System.currentTimeMillis())
    pruneOwnerFiles(target.parentFile, safeToken(ownerScope))
    return target
  }

  private fun pruneOwnerFiles(dir: File?, scopePrefix: String) {
    if (dir == null || !dir.isDirectory) return
    val owned = dir.listFiles { file ->
      file.isFile && file.name.startsWith("${scopePrefix}_") && file.name.endsWith(".pdf")
    }?.sortedByDescending { it.lastModified() } ?: return
    owned.drop(MAX_CACHED_FILES_PER_OWNER).forEach { runCatching { it.delete() } }
  }

  fun clearOwnerCache(context: Context, ownerScope: String) {
    val dir = File(context.cacheDir, DIR_NAME)
    if (!dir.isDirectory) return
    val prefix = "${safeToken(ownerScope)}_"
    dir.listFiles { f -> f.isFile && f.name.startsWith(prefix) }?.forEach {
      runCatching { it.delete() }
    }
  }
}

/**
 * Bounded LRU single-page high-DPI renderer (Android `PdfRenderer`) + PDFBox `TextPosition`
 * normalized bounding-box locator for verbatim quote highlighting inside `PdfPageInspectorModal`.
 */
object PdfPageRenderer {
  private const val DEFAULT_RENDER_WIDTH_PX = 1440
  private const val MAX_RENDER_HEIGHT_PX = 2400
  private val renderMutex = Mutex()

  private val bitmapCache = object : LruCache<String, Bitmap>(24 * 1024) { // 24 MB in KB
    override fun sizeOf(key: String, value: Bitmap): Int =
      (value.allocationByteCount / 1024).coerceAtLeast(1)
  }

  fun clearMemoryCache() {
    bitmapCache.evictAll()
  }

  suspend fun getPageCount(pdfFile: File): Int = withContext(Dispatchers.IO) {
    if (!pdfFile.exists() || !pdfFile.isFile) return@withContext 0
    renderMutex.withLock {
      runCatching {
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
          PdfRenderer(pfd).use { renderer ->
            renderer.pageCount.coerceAtLeast(0)
          }
        }
      }.getOrDefault(0)
    }
  }

  suspend fun renderPage(
    context: Context,
    pdfFile: File,
    pageNumber: Int,
    highlightQuote: String = "",
    explicitBoundingBox: List<Float>? = null,
    targetWidthPx: Int = DEFAULT_RENDER_WIDTH_PX
  ): Result<RenderedPdfPageResult> = withContext(Dispatchers.IO) {
    if (!pdfFile.exists() || !pdfFile.isFile) {
      return@withContext Result.failure(IllegalStateException("PDF source file is not available locally."))
    }
    try {
      val pageIdx = (pageNumber - 1).coerceAtLeast(0)
      val cacheKey = "${pdfFile.absolutePath}:${pdfFile.lastModified()}:p$pageIdx:w$targetWidthPx"
      val (totalPages, bitmap) = renderMutex.withLock {
        val count = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
          PdfRenderer(pfd).use { renderer ->
            val pages = renderer.pageCount.coerceAtLeast(1)
            val safeIdx = pageIdx.coerceIn(0, pages - 1)
            val cached = bitmapCache.get(cacheKey)
            if (cached != null && !cached.isRecycled) {
              return@use pages to cached
            }
            renderer.openPage(safeIdx).use { page ->
              val safeWidth = targetWidthPx.coerceIn(720, 1800)
              val scale = safeWidth.toFloat() / page.width.coerceAtLeast(1).toFloat()
              val targetHeight = (page.height * scale).toInt().coerceIn(480, MAX_RENDER_HEIGHT_PX)
              val bmp = Bitmap.createBitmap(safeWidth, targetHeight, Bitmap.Config.ARGB_8888)
              bmp.eraseColor(Color.WHITE)
              page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
              bitmapCache.put(cacheKey, bmp)
              pages to bmp
            }
          }
        }
        count
      }

      val resolvedPageNumber = pageNumber.coerceIn(1, totalPages.coerceAtLeast(1))
      val explicitBoxes = parseExplicitBoundingBox(explicitBoundingBox)
      val computedBoxes = if (explicitBoxes.isNotEmpty()) {
        explicitBoxes
      } else if (highlightQuote.isNotBlank()) {
        findQuoteHighlightsOnPage(
          context = context,
          pdfFile = pdfFile,
          pageNumber = resolvedPageNumber,
          quote = highlightQuote
        )
      } else {
        emptyList()
      }

      Result.success(
        RenderedPdfPageResult(
          pageNumber = resolvedPageNumber,
          totalPages = totalPages,
          bitmap = bitmap,
          highlights = computedBoxes
        )
      )
    } catch (e: Throwable) {
      Result.failure(e)
    }
  }

  internal fun parseExplicitBoundingBox(raw: List<Float>?): List<NormalizedHighlightBox> {
    if (raw == null || raw.size < 4) return emptyList()
    val l = raw[0]
    val t = raw[1]
    val r = raw[2]
    val b = raw[3]
    if (l !in 0f..1f || t !in 0f..1f || r !in 0f..1f || b !in 0f..1f) return emptyList()
    if (r <= l || b <= t) return emptyList()
    return listOf(NormalizedHighlightBox(l, t, r, b).clamped())
  }

  internal fun normalizePdfBoxToFraction(
    xStart: Float,
    yTop: Float,
    width: Float,
    height: Float,
    pageWidth: Float,
    pageHeight: Float
  ): NormalizedHighlightBox? {
    if (pageWidth <= 0f || pageHeight <= 0f || width <= 0f || height <= 0f) return null
    val left = (xStart / pageWidth).coerceIn(0f, 1f)
    val top = ((yTop - height) / pageHeight).coerceIn(0f, 1f)
    val right = ((xStart + width) / pageWidth).coerceIn(0f, 1f)
    val bottom = ((yTop + height * 0.25f) / pageHeight).coerceIn(0f, 1f)
    if (right <= left || bottom <= top) return null
    return NormalizedHighlightBox(left, top, right, bottom).clamped()
  }

  suspend fun findQuoteHighlightsOnPage(
    context: Context,
    pdfFile: File,
    pageNumber: Int,
    quote: String
  ): List<NormalizedHighlightBox> = withContext(Dispatchers.Default) {
    if (quote.isBlank() || !pdfFile.exists()) return@withContext emptyList()
    runCatching {
      PDFBoxResourceLoader.init(context.applicationContext)
      PDDocument.load(pdfFile).use { doc ->
        findQuoteHighlightsInDocument(doc, pageNumber, quote)
      }
    }.getOrDefault(emptyList())
  }

  internal fun findQuoteHighlightsInDocument(
    doc: PDDocument,
    pageNumber: Int,
    quote: String
  ): List<NormalizedHighlightBox> {
    val total = doc.numberOfPages
    if (pageNumber !in 1..total) return emptyList()
    val page = doc.getPage(pageNumber - 1)
    val pageWidth = page.mediaBox?.width?.takeIf { it > 10f } ?: 612f
    val pageHeight = page.mediaBox?.height?.takeIf { it > 10f } ?: 792f

    val tokens = tokenizeWords(quote)
    if (tokens.isEmpty()) return emptyList()

    val charPositions = mutableListOf<TextPosition>()
    val stripper = object : PDFTextStripper() {
      init {
        sortByPosition = false
        startPage = pageNumber
        endPage = pageNumber
      }

      override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
        if (textPositions != null) {
          for (tp in textPositions) {
            if (!tp.unicode.isNullOrEmpty()) {
              charPositions.add(tp)
            }
          }
        }
        super.writeString(text, textPositions)
      }
    }
    stripper.getText(doc)
    if (charPositions.isEmpty()) return emptyList()

    data class WordBox(
      val normalized: String,
      val left: Float,
      val top: Float,
      val right: Float,
      val bottom: Float
    )

    val wordBoxes = mutableListOf<WordBox>()
    val currentWord = StringBuilder()
    val currentChars = mutableListOf<TextPosition>()

    fun flushWord() {
      val norm = currentWord.toString().lowercase(Locale.US).replace(Regex("""[^a-z0-9]"""), "")
      if (norm.isNotEmpty() && currentChars.isNotEmpty()) {
        val minX = currentChars.minOf { it.xDirAdj }
        val maxX = currentChars.maxOf { it.xDirAdj + it.widthDirAdj }
        val maxH = currentChars.maxOf { it.heightDir.coerceAtLeast(8f) }
        val baseY = currentChars.first().yDirAdj
        val box = normalizePdfBoxToFraction(
          xStart = minX,
          yTop = baseY,
          width = (maxX - minX).coerceAtLeast(4f),
          height = maxH,
          pageWidth = pageWidth,
          pageHeight = pageHeight
        )
        if (box != null) {
          wordBoxes.add(WordBox(norm, box.left, box.top, box.right, box.bottom))
        }
      }
      currentWord.clear()
      currentChars.clear()
    }

    var prevEndX = -1f
    var prevY = -1f
    for (tp in charPositions) {
      val ch = tp.unicode
      val isBreak = ch.isBlank() ||
        (prevY >= 0f && abs(tp.yDirAdj - prevY) > 6f) ||
        (prevEndX >= 0f && tp.xDirAdj - prevEndX > (tp.widthOfSpace.takeIf { it > 0.5f } ?: 3f) * 0.45f)
      if (isBreak) flushWord()
      if (!ch.isBlank()) {
        currentWord.append(ch)
        currentChars.add(tp)
      }
      prevEndX = tp.xDirAdj + tp.widthDirAdj
      prevY = tp.yDirAdj
    }
    flushWord()

    if (wordBoxes.isEmpty()) return emptyList()

    // Slide window of min(tokens.size, 6) words to find highest consecutive token match
    val needle = tokens.take(6)
    var bestScore = 0
    var bestRange: IntRange? = null
    for (start in wordBoxes.indices) {
      var hits = 0
      val windowEnd = minOf(wordBoxes.size - 1, start + needle.size + 2)
      var nIdx = 0
      var wIdx = start
      while (wIdx <= windowEnd && nIdx < needle.size) {
        if (wordBoxes[wIdx].normalized == needle[nIdx]) {
          hits++
          nIdx++
          wIdx++
        } else {
          nIdx++
        }
      }
      if (hits > bestScore) {
        bestScore = hits
        bestRange = start..minOf(wordBoxes.size - 1, start + hits + 1)
      }
    }

    val minRequired = if (needle.size >= 3) 2 else 1
    if (bestScore < minRequired || bestRange == null) return emptyList()

    // Merge consecutive matched word boxes by line row
    val matched = wordBoxes.slice(bestRange)
    val mergedLines = mutableListOf<NormalizedHighlightBox>()
    var cur: NormalizedHighlightBox? = null
    for (wb in matched) {
      val box = NormalizedHighlightBox(wb.left, wb.top, wb.right, wb.bottom)
      if (cur == null) {
        cur = box
      } else if (abs(box.top - cur.top) < 0.025f) {
        cur = NormalizedHighlightBox(
          left = minOf(cur.left, box.left),
          top = minOf(cur.top, box.top),
          right = maxOf(cur.right, box.right),
          bottom = maxOf(cur.bottom, box.bottom)
        )
      } else {
        mergedLines.add(cur.clamped())
        cur = box
      }
    }
    cur?.let { mergedLines.add(it.clamped()) }
    return mergedLines
  }

  private fun tokenizeWords(text: String): List<String> =
    text.lowercase(Locale.US)
      .split(Regex("""[^a-z0-9]+"""))
      .map { it.trim() }
      .filter { it.length >= 2 }
}
