package dev.davidv.translator.library.reader

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.HEAVY_PAGE_MS
import dev.davidv.translator.library.LOW_RES_FRACTION
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PageRenderFailedException
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.RenderKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** True once the page's base bitmap is available for drawing; tests wait on it. */
val PageRenderedKey = SemanticsPropertyKey<Boolean>("PageRendered")

/** True once any picture of the page is drawn: the quick low-resolution one or the full one. */
val PageShownKey = SemanticsPropertyKey<Boolean>("PageShown")

/** Time a page may stay empty before a progress indicator appears; quick pages never flash it. */
private const val PROGRESS_DELAY_MS = 400L

/**
 * How a text highlight tints the page. [day] multiplies the page, so white paper takes the color
 * and black glyphs stay black; [night] is screened onto the inverted page, so black paper takes
 * the color and light glyphs stay light. Neither covers a glyph with an opaque mark or a stroke.
 */
internal class TextHighlightStyle(
  val day: Color,
  val night: Color,
)

/**
 * The narrated sentence. Day amber #D17B22 is 3.2:1 against white paper with black text at 6.6:1
 * on it; night amber #8C5500 is 3.4:1 against black paper with white text at 6.2:1 on it. The
 * contrast comes from lightness, not hue, so the band is visible without telling colors apart.
 */
internal val NARRATION_HIGHLIGHT = TextHighlightStyle(day = Color(0xFFD17B22), night = Color(0xFF8C5500))

/** The selected sentence: lighter than narration by day and darker by night, so both read apart. */
internal val SELECTION_HIGHLIGHT = TextHighlightStyle(day = Color(0xFF9CC9F5), night = Color(0xFF1F4E7A))

/**
 * Text line boxes can be tight around the glyph outlines, so the dots of i, İ, ö and ü and the
 * marks of Â, Î and Ü sit on the top edge or above it, and ç, ş, g and y on or below the bottom
 * edge. The band grows by these fractions of the line height, so its edges stay clear of them.
 */
internal const val HIGHLIGHT_ASCENT_FRACTION = 0.35f
internal const val HIGHLIGHT_DESCENT_FRACTION = 0.2f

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
 * re-renders the whole page. A [visible] page is drawn in stages: first a quick picture
 * [LOW_RES_FRACTION] as wide, then the full base. A page with no picture after
 * [PROGRESS_DELAY_MS] shows a progress indicator, and one whose full base is not ready after
 * [HEAVY_PAGE_MS] also says it is being drawn. A page composed but not [visible] is drawn ahead
 * as a [RenderKind.PREFETCH], which a heavy document refuses until the page comes into view. When [highRes] is set, that part of the page is rendered at
 * [highResSizePx] (screen resolution) and drawn over the base bitmap at the same page position;
 * the previous region stays visible until the new one is ready.
 *
 * [highlights] (the selection) and [narrationHighlights] (the sentence being read, in its own
 * color) are line boxes in PDF points. Each is painted as a band over the page bitmap with
 * [drawTextHighlight], which tints the paper and leaves the glyphs at full contrast. Tagged nodes
 * (`highlight-*`, `narration-highlight-*`) mark each line box in page-local pixels for tests and
 * accessibility and draw nothing themselves.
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
  visible: Boolean = true,
  onRendered: () -> Unit = {},
) {
  val key = PageBitmapKey(pageIndex, baseWidthPx)
  val previewKey = PageBitmapKey(pageIndex, (baseWidthPx * LOW_RES_FRACTION).roundToInt().coerceAtLeast(1))
  var base by remember(document, key) { mutableStateOf(cache.get(key)) }
  var preview by remember(document, previewKey) { mutableStateOf(cache.get(previewKey)) }
  var failed by remember(document, key) { mutableStateOf(false) }
  var waiting by remember(document, key) { mutableStateOf(false) }
  var slow by remember(document, key) { mutableStateOf(false) }
  val rendered by rememberUpdatedState(onRendered)
  LaunchedEffect(document, key, visible) {
    if (base == null) {
      suspend fun draw(
        at: PageBitmapKey,
        kind: RenderKind,
      ): Bitmap? =
        renderOrNull {
          try {
            document.renderPage(pageIndex, at.widthPx, kind, visible)
          } catch (e: PageRenderFailedException) {
            // The page says it could not be drawn instead of staying blank.
            failed = true
            throw e
          }
        }?.also { cache.put(at, it) }
      if (visible) {
        // The waits run on the wall clock, not the frame clock, so they measure what the reader
        // sees even while no frame is drawn.
        val timers =
          launch {
            withContext(Dispatchers.Default) { delay(PROGRESS_DELAY_MS) }
            waiting = true
            withContext(Dispatchers.Default) { delay(HEAVY_PAGE_MS - PROGRESS_DELAY_MS) }
            slow = true
          }
        try {
          coroutineScope {
            // Both stages are queued at once, the quick picture first, whatever the dispatcher:
            // an undispatched start runs each request up to its queueing before the next line. The
            // document's thread then goes from one to the other and never starts a page ahead in
            // between.
            val quick =
              if (preview == null && previewKey.widthPx < key.widthPx) {
                async(start = CoroutineStart.UNDISPATCHED) { draw(previewKey, RenderKind.LOW_RES_BASE) }
              } else {
                null
              }
            val full = async(start = CoroutineStart.UNDISPATCHED) { draw(key, RenderKind.FULL_BASE) }
            quick?.await()?.let { if (base == null) preview = it }
            if (failed) {
              // A page that cannot be drawn small cannot be drawn full size either.
              full.cancel()
            } else {
              base = full.await()
            }
          }
        } finally {
          timers.cancel()
          waiting = false
          slow = false
        }
      } else {
        // A refused prefetch (RenderSkippedException) leaves the page for when it comes into view.
        base = draw(key, RenderKind.PREFETCH)
      }
    }
    if (base != null) {
      // The page cache holds the page now; a copy kept from an abandoned render is only extra memory.
      document.forgetLateRender(pageIndex, key.widthPx)
      rendered()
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
  val previewImage = remember(preview) { preview?.asImageBitmap() }
  val shownImage = baseImage ?: previewImage
  val heightPx = pageHeightPx(size, pageWidthPx.toFloat()).roundToInt()
  val filter = if (nightMode) INVERT_FILTER else null
  Box(
    modifier =
      modifier
        .layout { measurable, _ ->
          val placeable = measurable.measure(Constraints.fixed(pageWidthPx, heightPx))
          layout(pageWidthPx, heightPx) { placeable.place(0, 0) }
        }.testTag("page-$pageIndex")
        .semantics {
          this[PageRenderedKey] = baseImage != null
          this[PageShownKey] = shownImage != null
        }.drawBehind {
          if (shownImage == null) {
            drawRect(if (nightMode) NIGHT_PLACEHOLDER else Color.White)
          } else {
            drawImage(
              image = shownImage,
              dstSize = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()),
              colorFilter = filter,
              filterQuality = FilterQuality.Low,
            )
          }
          region?.let { drawRegion(it, filter) }
          val width = pageWidthPx.toFloat()
          drawTextHighlight(narrationHighlights.map { pdfRectToPagePx(it, size, width) }, NARRATION_HIGHLIGHT, nightMode)
          drawTextHighlight(highlights.map { pdfRectToPagePx(it, size, width) }, SELECTION_HIGHLIGHT, nightMode)
        },
  ) {
    if ((waiting || slow) && baseImage == null && !failed) {
      PageProgress(
        slow = slow,
        modifier =
          Modifier
            // At the top, so it is on screen even when the page is taller than the viewport.
            .align(Alignment.TopCenter)
            .padding(16.dp)
            .testTag("page-progress-$pageIndex"),
      )
    }
    if (failed && baseImage == null) {
      Text(
        text = stringResource(R.string.reader_page_render_failed),
        modifier = Modifier.align(Alignment.Center).padding(16.dp),
        color = if (nightMode) Color.White else Color.Black,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge,
      )
    }
    narrationHighlights.forEachIndexed { i, rect ->
      HighlightMarker(pdfRectToPagePx(rect, size, pageWidthPx.toFloat()), "narration-highlight-$pageIndex-$i")
    }
    highlights.forEachIndexed { i, rect ->
      HighlightMarker(pdfRectToPagePx(rect, size, pageWidthPx.toFloat()), "highlight-$pageIndex-$i")
    }
  }
}

/**
 * A spinner over a page still being drawn; once the page counts as heavy it also says so, as a
 * polite live region so a screen reader announces it once.
 */
@Composable
private fun PageProgress(
  slow: Boolean,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier,
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = MaterialTheme.colorScheme.onSurface,
    tonalElevation = 2.dp,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
      if (slow) {
        Text(
          text = stringResource(R.string.error_page_heavy),
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
      }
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

/** The band a highlight paints for the line box [linePx]: the box grown to the line's ascent and descent. */
internal fun highlightBand(linePx: Rect): Rect {
  val height = linePx.height
  return Rect(
    linePx.left,
    linePx.top - height * HIGHLIGHT_ASCENT_FRACTION,
    linePx.right,
    linePx.bottom + height * HIGHLIGHT_DESCENT_FRACTION,
  )
}

/**
 * Paints the bands of the line boxes [linesPx] (page-local pixels) over the page bitmap already
 * drawn. All bands form one path filled once, so where bands of neighbouring lines overlap the
 * tint is not doubled. By day the color is multiplied into the page; at night, over the inverted
 * page, it is screened. Either way glyph pixels keep their contrast and no outline crosses them.
 */
internal fun DrawScope.drawTextHighlight(
  linesPx: List<Rect>,
  style: TextHighlightStyle,
  nightMode: Boolean,
) {
  if (linesPx.isEmpty()) return
  val path = Path()
  for (line in linesPx) {
    val band = highlightBand(line)
    if (band.width > 0f && band.height > 0f) path.addRect(band)
  }
  // Modulate (not Multiply) maps to PorterDuff MULTIPLY on every API level down to minSdk 23; over
  // an opaque page with an opaque color it is the multiply of the two.
  if (nightMode) {
    drawPath(path, style.night, blendMode = BlendMode.Screen)
  } else {
    drawPath(path, style.day, blendMode = BlendMode.Modulate)
  }
}

/**
 * An empty node at whole pixels over a highlighted line box; edges are rounded independently, so
 * it matches the rounded page coordinates of both corners.
 */
@Composable
private fun HighlightMarker(
  rectPx: Rect,
  tag: String,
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
        }.testTag(tag),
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
