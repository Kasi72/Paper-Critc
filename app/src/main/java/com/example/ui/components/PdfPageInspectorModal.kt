package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.ui.theme.CupertinoAmber
import com.example.ui.theme.CupertinoBlue
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.util.NormalizedHighlightBox
import com.example.util.PdfPageRenderer
import com.example.util.RenderedPdfPageResult
import java.io.File

/**
 * Interactive pinch-to-zoom (1x–4x) PDF page inspector with page scrubber, normalized PDFBox
 * quote highlight overlay, and Neumorphic chrome.
 */
@Composable
fun PdfPageInspectorModal(
  pdfFile: File,
  initialPage: Int,
  documentTitle: String,
  highlightQuote: String = "",
  explicitBoundingBox: List<Float>? = null,
  onDismiss: () -> Unit
) {
  val context = LocalContext.current
  val palette = LocalNeumorphicPalette.current

  var currentPage by remember(pdfFile.absolutePath, initialPage) {
    mutableIntStateOf(initialPage.coerceAtLeast(1))
  }
  var zoomScale by remember(currentPage) { mutableFloatStateOf(1f) }
  var panOffset by remember(currentPage) { mutableStateOf(Offset.Zero) }
  var renderedResult by remember { mutableStateOf<RenderedPdfPageResult?>(null) }
  var isLoading by remember { mutableStateOf(true) }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(pdfFile.absolutePath, currentPage, highlightQuote) {
    isLoading = true
    errorMessage = null
    val res = PdfPageRenderer.renderPage(
      context = context,
      pdfFile = pdfFile,
      pageNumber = currentPage,
      highlightQuote = if (currentPage == initialPage) highlightQuote else "",
      explicitBoundingBox = if (currentPage == initialPage) explicitBoundingBox else null
    )
    res.onSuccess { result ->
      renderedResult = result
      if (currentPage != result.pageNumber) {
        currentPage = result.pageNumber
      }
    }.onFailure { err ->
      errorMessage = err.localizedMessage ?: "Failed to render PDF page."
    }
    isLoading = false
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    BackHandler { onDismiss() }

    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(palette.canvas)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("pdf_page_inspector_modal")
    ) {
      // Top Inspector Header
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        IconButton(
          onClick = onDismiss,
          modifier = Modifier
            .size(48.dp)
            .testTag("pdf_inspector_close_button")
        ) {
          Icon(
            imageVector = Icons.Default.Close,
            contentDescription = stringResource(R.string.cd_close_pdf_inspector),
            tint = MaterialTheme.colorScheme.onSurface
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.pdf_inspector_title),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            color = CupertinoBlue,
            fontWeight = FontWeight.Bold
          )
          Text(
            text = documentTitle.ifBlank { pdfFile.name },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface
          )
        }
        // Preset Zoom Pill (tap toggles 1x -> 2x -> 3x -> 1x)
        val zoomShape = SquircleShape(cornerRadius = 10.dp, smoothing = 0.86f)
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier
            .neuRaised(cornerRadius = 10.dp, elevation = 3.dp, surfaceColor = palette.surfaceRaised)
            .clip(zoomShape)
            .clickable {
              val nextScale = when {
                zoomScale < 1.6f -> 2.0f
                zoomScale < 2.6f -> 3.0f
                else -> 1.0f
              }
              zoomScale = nextScale
              if (nextScale == 1f) panOffset = Offset.Zero
            }
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("pdf_inspector_zoom_toggle")
        ) {
          Icon(
            imageVector = if (zoomScale > 1.05f) Icons.Default.ZoomOut else Icons.Default.ZoomIn,
            contentDescription = stringResource(R.string.cd_toggle_pdf_zoom),
            tint = CupertinoBlue,
            modifier = Modifier.size(16.dp)
          )
          Text(
            text = "${"%.1f".format(zoomScale)}x",
            style = MaterialTheme.typography.labelMedium,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.Bold,
            color = CupertinoBlue
          )
        }
      }

      // Main Interactive Zoomable PDF Canvas
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(horizontal = 12.dp)
          .neuRecessed(cornerRadius = 18.dp, depth = 4.dp, cavityColor = palette.surfaceRecessed)
          .clip(SquircleShape(cornerRadius = 18.dp, smoothing = 0.88f))
          .clipToBounds()
          .pointerInput(currentPage) {
            detectTransformGestures { _, pan, zoom, _ ->
              val updatedScale = (zoomScale * zoom).coerceIn(1f, 4f)
              zoomScale = updatedScale
              if (updatedScale <= 1.02f) {
                panOffset = Offset.Zero
              } else {
                val maxPanX = (size.width * (updatedScale - 1f)) / 2f
                val maxPanY = (size.height * (updatedScale - 1f)) / 2f
                panOffset = Offset(
                  x = (panOffset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                  y = (panOffset.y + pan.y).coerceIn(-maxPanY, maxPanY)
                )
              }
            }
          }
          .pointerInput(currentPage) {
            detectTapGestures(
              onDoubleTap = {
                if (zoomScale > 1.2f) {
                  zoomScale = 1f
                  panOffset = Offset.Zero
                } else {
                  zoomScale = 2.4f
                }
              }
            )
          }
      ) {
        when {
          isLoading && renderedResult == null -> {
            CircularProgressIndicator(color = CupertinoBlue)
          }
          errorMessage != null -> {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.padding(24.dp)
            ) {
              Text(
                text = errorMessage ?: "Unable to open PDF page",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
              )
            }
          }
          renderedResult != null -> {
            val res = renderedResult!!
            val aspect = res.bitmap.width.toFloat() / res.bitmap.height.coerceAtLeast(1).toFloat()
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect.coerceIn(0.45f, 1.8f))
                .graphicsLayer(
                  scaleX = zoomScale,
                  scaleY = zoomScale,
                  translationX = panOffset.x,
                  translationY = panOffset.y
                )
            ) {
              Image(
                bitmap = res.bitmap.asImageBitmap(),
                contentDescription = "PDF Page ${res.pageNumber} of ${res.totalPages}",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
              )
              if (res.highlights.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                  res.highlights.forEach { box ->
                    val rectLeft = box.left * size.width
                    val rectTop = (box.top * size.height - 4f).coerceAtLeast(0f)
                    val rectW = ((box.right - box.left) * size.width + 6f).coerceAtLeast(12f)
                    val rectH = ((box.bottom - box.top) * size.height + 8f).coerceAtLeast(12f)
                    drawRect(
                      color = CupertinoAmber.copy(alpha = 0.28f),
                      topLeft = Offset(rectLeft, rectTop),
                      size = Size(rectW, rectH)
                    )
                    drawRect(
                      color = CupertinoAmber,
                      topLeft = Offset(rectLeft, rectTop),
                      size = Size(rectW, rectH),
                      style = Stroke(width = 2.5f)
                    )
                  }
                }
              }
            }
          }
        }
      }

      // Quote Anchor Callout Strip (when inspecting a finding)
      if (highlightQuote.isNotBlank()) {
        val boxCount = renderedResult?.highlights?.size ?: 0
        Surface(
          color = CupertinoAmber.copy(alpha = 0.12f),
          shape = SquircleShape(cornerRadius = 12.dp, smoothing = 0.88f),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag("pdf_inspector_quote_banner")
        ) {
          Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = if (boxCount > 0) {
                "MATCHED EVIDENCE ON P$initialPage ($boxCount region(s) highlighted)"
              } else {
                "ANCHORED QUOTE (P$initialPage)"
              },
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontSize = 9.5.sp,
              fontWeight = FontWeight.Bold,
              color = CupertinoAmber
            )
            Text(
              text = "\"$highlightQuote\"",
              style = MaterialTheme.typography.bodySmall,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }
      } else {
        Spacer(modifier = Modifier.height(8.dp))
      }

      // Bottom Page Scrubber Bar (48dp touch targets)
      val totalPages = renderedResult?.totalPages ?: 1
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        IosSecondarySquircleButton(
          text = "Prev",
          icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
          enabled = currentPage > 1,
          onClick = {
            if (currentPage > 1) {
              currentPage--
              zoomScale = 1f
              panOffset = Offset.Zero
            }
          },
          modifier = Modifier.testTag("pdf_inspector_prev_page")
        )

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Text(
            text = "PAGE $currentPage / $totalPages",
            style = MaterialTheme.typography.labelLarge,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("pdf_inspector_page_indicator")
          )
          Text(
            text = "Pinch or double-tap to zoom (1x–4x)",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }

        IosSecondarySquircleButton(
          text = "Next",
          icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
          enabled = currentPage < totalPages,
          onClick = {
            if (currentPage < totalPages) {
              currentPage++
              zoomScale = 1f
              panOffset = Offset.Zero
            }
          },
          modifier = Modifier.testTag("pdf_inspector_next_page")
        )
      }
    }
  }
}
