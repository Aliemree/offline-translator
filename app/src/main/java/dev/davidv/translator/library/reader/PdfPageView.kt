package dev.davidv.translator.library.reader

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfPageSize
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

/** True once the page's base bitmap is available for drawing; tests wait on it. */
val PageRenderedKey = SemanticsPropertyKey<Boolean>("PageRendered")

private val HIGHLIGHT_COLOR = Color(0xFF1E88E5)
private const val HIGHLIGHT_FILL_ALPHA = 0.15f

/** Narration's color, apart from the selection's blue, so both can be on a page at once. */
private val NARRATION_COLOR = Color(0xFFF57C00)
private const val NARRATION_FILL_ALPHA = 0.25f
private val NIGHT_PLACEHOLDER = Color(0xFF202020)

/** Inverts RGB and keeps alpha, so a white page becomes black with light text. */
private val INVERT_FILTER =
  ColorFilter.colorMatrix(
    ColorMatrix().apply {
      setToScale(-1f, -1f, -1f, 1f)
      for (row in 0..2) this[row, 4] = 255f
    },
  )

private class RegionBitmap(
  val region: PageRegion,
  val image: ImageBitmap,
)

/**
 * One PDF page laid out exactly [pageWidthPx] wide, with the height that keeps its aspect ratio.
 *
 * The base bitmap is rendered [baseWidthPx] wide and scaled to the layout size, so zooming never
 * re-renders the whole page. When [highRes] is set, that part of the page is rendered at
 * [highResSizePx] (screen resolution) and drawn over the base bitmap at the same page position;
 * the previous region stays visible until the new one is ready.
 *
 * [highlights] (the selection) and [narrationHighlights] (the sentence being read, in its own
 * color, tagged `narration-highlight-*`) are boxes in PDF points drawn in page-local pixels above
 * the bitmaps; night mode inverts only the bitmaps, so highlight colours stay as given.
 *
 * Rendering runs in effects keyed by what it depends on, so a page that leaves composition
 * cancels its pending work. A document closed under a running render yields no bitmap.
 */
@Composable
fun PdfPageView(
  document: PdfDocumentHandle,
  pageIndex: Int,
  size: PdfPageSize,
  pageWidthPx: Int,
  cache: PageBitmapCache,
  highRes: PageRegion?,
  highResSizePx: IntSize?,
  highlights: List<PdfRect>,
  nightMode: Boolean,
  baseWidthPx: Int = pageWidthPx,
  modifier: Modifier = Modifier,
  narrationHighlights: List<PdfRect> = emptyList(),
) {
  val key = PageBitmapKey(pageIndex, baseWidthPx)
  var base by remember(document, key) { mutableStateOf(cache.get(key)) }
  LaunchedEffect(document, key) {
    if (base == null) {
      val bitmap = renderOrNull { document.renderPage(pageIndex, baseWidthPx) }
      if (bitmap != null) {
        cache.put(key, bitmap)
        base = bitmap
      }
    }
  }

  var region by remember(document, pageIndex) { mutableStateOf<RegionBitmap?>(null) }
  LaunchedEffect(document, pageIndex, highRes, highResSizePx) {
    if (highRes == null || highResSizePx == null) {
      region = null
    } else {
      val bitmap = renderOrNull { document.renderRegion(pageIndex, highRes, highResSizePx.width, highResSizePx.height) }
      if (bitmap != null) region = RegionBitmap(highRes, bitmap.asImageBitmap())
    }
  }

  val baseImage = remember(base) { base?.asImageBitmap() }
  val heightPx = pageHeightPx(size, pageWidthPx.toFloat()).roundToInt()
  val filter = if (nightMode) INVERT_FILTER else null
  Box(
    modifier =
      modifier
        .layout { measurable, _ ->
          val placeable = measurable.measure(Constraints.fixed(pageWidthPx, heightPx))
          layout(pageWidthPx, heightPx) { placeable.place(0, 0) }
        }.testTag("page-$pageIndex")
        .semantics { this[PageRenderedKey] = baseImage != null }
        .drawBehind {
          if (baseImage == null) {
            drawRect(if (nightMode) NIGHT_PLACEHOLDER else Color.White)
          } else {
            drawImage(
              image = baseImage,
              dstSize = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()),
              colorFilter = filter,
              filterQuality = FilterQuality.Low,
            )
          }
          region?.let { drawRegion(it, filter) }
        },
  ) {
    narrationHighlights.forEachIndexed { i, rect ->
      HighlightBox(
        pdfRectToPagePx(rect, size, pageWidthPx.toFloat()),
        "narration-highlight-$pageIndex-$i",
        NARRATION_COLOR,
        NARRATION_FILL_ALPHA,
      )
    }
    highlights.forEachIndexed { i, rect ->
      HighlightBox(pdfRectToPagePx(rect, size, pageWidthPx.toFloat()), "highlight-$pageIndex-$i")
    }
  }
}

private fun DrawScope.drawRegion(
  region: RegionBitmap,
  filter: ColorFilter?,
) {
  val r = region.region
  val left = (r.left * size.width).roundToInt()
  val top = (r.top * size.height).roundToInt()
  val right = (r.right * size.width).roundToInt()
  val bottom = (r.bottom * size.height).roundToInt()
  if (right <= left || bottom <= top) return
  drawImage(
    image = region.image,
    dstOffset = IntOffset(left, top),
    dstSize = IntSize(right - left, bottom - top),
    colorFilter = filter,
    filterQuality = FilterQuality.Low,
  )
}

/**
 * A box placed at whole pixels inside the page. Edges are rounded independently, so the box
 * matches the rounded page coordinates of both corners.
 */
@Composable
private fun HighlightBox(
  rectPx: Rect,
  tag: String,
  color: Color = HIGHLIGHT_COLOR,
  fillAlpha: Float = HIGHLIGHT_FILL_ALPHA,
) {
  val left = rectPx.left.roundToInt()
  val top = rectPx.top.roundToInt()
  val width = (rectPx.right.roundToInt() - left).coerceAtLeast(0)
  val height = (rectPx.bottom.roundToInt() - top).coerceAtLeast(0)
  // The offset comes first so the tagged node's reported position includes it.
  Box(
    modifier =
      Modifier
        .offset { IntOffset(left, top) }
        .layout { measurable, _ ->
          val placeable = measurable.measure(Constraints.fixed(width, height))
          layout(width, height) { placeable.place(0, 0) }
        }.testTag(tag)
        .background(color.copy(alpha = fillAlpha))
        .border(2.dp, color),
  )
}

/**
 * Null when the document was closed while the render was queued or running
 * ([IllegalStateException]) or the requested size or page is invalid ([IllegalArgumentException]).
 * [CancellationException] extends [IllegalStateException], so it is rethrown first: a cancelled
 * caller stops instead of continuing with a missing bitmap.
 */
internal suspend fun renderOrNull(render: suspend () -> Bitmap): Bitmap? =
  try {
    render()
  } catch (e: CancellationException) {
    throw e
  } catch (e: IllegalStateException) {
    null
  } catch (e: IllegalArgumentException) {
    null
  }
