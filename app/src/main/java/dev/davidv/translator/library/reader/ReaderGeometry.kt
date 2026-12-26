package dev.davidv.translator.library.reader

import androidx.compose.ui.geometry.Rect
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.translate.PaneSegment
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

const val MIN_ZOOM = 1f
const val MAX_ZOOM = 3f
const val PAGE_GAP_DP = 8

private const val MIN_CACHE_BYTES = 16 * 1024 * 1024
private const val MAX_CACHE_BYTES = 64 * 1024 * 1024
private const val CACHE_MEMORY_DIVISOR = 6L

/** Rectangle in PDF points with the origin at the top-left corner of the page. */
@Serializable
data class PdfRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

/** How pages are sized at zoom 1. */
enum class FitMode {
  /** Every page is as wide as the viewport. */
  Width,

  /** Every page is as large as it can be while still fitting the viewport whole. */
  Page,
}

/** Keeps [z] between [MIN_ZOOM] and [maxZoom]; a [maxZoom] below [MIN_ZOOM] means no zoom. */
fun clampZoom(
  z: Float,
  maxZoom: Float = MAX_ZOOM,
): Float = z.coerceIn(MIN_ZOOM, maxZoom.coerceAtLeast(MIN_ZOOM))

/**
 * Page width in pixels at zoom 1. In [FitMode.Page] the width is rounded down, so the page height
 * derived from it never exceeds the viewport height, and it never exceeds the viewport width.
 */
fun fitWidthPx(
  mode: FitMode,
  size: PdfPageSize,
  viewportWidthPx: Int,
  viewportHeightPx: Int,
): Int =
  when (mode) {
    FitMode.Width -> viewportWidthPx
    FitMode.Page -> floor(viewportHeightPx * size.widthPt / size.heightPt).toInt().coerceIn(1, viewportWidthPx.coerceAtLeast(1))
  }

/**
 * Widest a page is laid out. Up to 8191 px wide, Compose constraints allow a page 262 143 px
 * tall, which a page within [dev.davidv.translator.library.MAX_PAGE_ASPECT] never exceeds; a
 * wider page would leave room for only 65 535 px.
 */
const val MAX_LAYOUT_WIDTH_PX = 8000

/**
 * Largest zoom at which the widest page, [widestFitWidthPx] wide at zoom 1, is at most [MAX_ZOOM]
 * viewport widths and [MAX_LAYOUT_WIDTH_PX] wide. Fit-width pages give [MAX_ZOOM] on any viewport
 * up to 2666 px wide; smaller fit-page pages give more.
 */
fun maxZoomFor(
  widestFitWidthPx: Int,
  viewportWidthPx: Int,
): Float {
  if (widestFitWidthPx <= 0) return MAX_ZOOM
  val widest = minOf(MAX_ZOOM * viewportWidthPx, MAX_LAYOUT_WIDTH_PX.toFloat())
  return (widest / widestFitWidthPx).coerceAtLeast(MIN_ZOOM)
}

/** Width of the scrollable document: the widest page at [zoom], and never less than the viewport. */
fun documentWidthPx(
  widestFitWidthPx: Int,
  zoom: Float,
  viewportWidthPx: Int,
): Int = maxOf(viewportWidthPx, (widestFitWidthPx * zoom).roundToInt())

/** Left edge of a page centred in the document, rounded the same way Compose centres a child. */
fun centeredLeftPx(
  documentWidthPx: Int,
  pageWidthPx: Int,
): Int = ((documentWidthPx - pageWidthPx) / 2f).roundToInt().coerceAtLeast(0)

/** Height of a page rendered [pageWidthPx] wide; the page aspect ratio is preserved. */
fun pageHeightPx(
  size: PdfPageSize,
  pageWidthPx: Float,
): Float = pageWidthPx * size.heightPt / size.widthPt

/** Maps a PDF-point rectangle to page-local pixels using one uniform scale. */
fun pdfRectToPagePx(
  rect: PdfRect,
  size: PdfPageSize,
  pageWidthPx: Float,
): Rect {
  val scale = pageWidthPx / size.widthPt
  return Rect(rect.left * scale, rect.top * scale, rect.right * scale, rect.bottom * scale)
}

/**
 * Part of the page inside the viewport as fractions of the page, or null when no part is visible.
 * [pageTopPx] is the page top relative to the viewport top; [horizontalScrollPx] is how far the
 * page is scrolled to the left.
 */
fun visibleRegion(
  pageTopPx: Float,
  pageHeightPx: Float,
  pageWidthPx: Float,
  viewportWidthPx: Float,
  viewportHeightPx: Float,
  horizontalScrollPx: Float,
): PageRegion? {
  if (pageHeightPx <= 0f || pageWidthPx <= 0f) return null
  val top = (-pageTopPx).coerceAtLeast(0f)
  val bottom = (viewportHeightPx - pageTopPx).coerceAtMost(pageHeightPx)
  val left = horizontalScrollPx.coerceAtLeast(0f)
  val right = (horizontalScrollPx + viewportWidthPx).coerceAtMost(pageWidthPx)
  if (bottom <= top || right <= left) return null
  return PageRegion(
    left = left / pageWidthPx,
    top = top / pageHeightPx,
    right = right / pageWidthPx,
    bottom = bottom / pageHeightPx,
  )
}

/** Scroll offset inside the first visible page as a fraction of its height, clamped to 0..1. */
fun pageOffsetFraction(
  firstVisibleItemScrollOffsetPx: Int,
  pageHeightPx: Float,
): Float {
  if (pageHeightPx <= 0f) return 0f
  return (firstVisibleItemScrollOffsetPx / pageHeightPx).coerceIn(0f, 1f)
}

/** Inverse of [pageOffsetFraction]. */
fun scrollOffsetFor(
  fraction: Float,
  pageHeightPx: Float,
): Int = (fraction.coerceIn(0f, 1f) * pageHeightPx).toInt()

/** New scroll position that keeps the content under the focus point fixed on screen. */
fun zoomAnchoredScroll(
  oldZoom: Float,
  newZoom: Float,
  focusX: Float,
  focusY: Float,
  scrollX: Float,
  scrollY: Float,
): Pair<Float, Float> {
  val ratio = newZoom / oldZoom
  return Pair((scrollX + focusX) * ratio - focusX, (scrollY + focusY) * ratio - focusY)
}

/**
 * Horizontal scroll after a zoom that keeps the page point under [focusX] fixed on screen, for a
 * page centred in its document. The point is anchored in page coordinates because a centred
 * page's left edge does not scale with the zoom. The result is clamped to the new scroll range.
 */
fun centredZoomScrollX(
  scrollX: Float,
  focusX: Float,
  oldDocumentWidthPx: Int,
  oldPageWidthPx: Int,
  newDocumentWidthPx: Int,
  newPageWidthPx: Int,
  viewportWidthPx: Int,
): Float {
  if (oldPageWidthPx <= 0) return 0f
  val pointOnPage = scrollX + focusX - centeredLeftPx(oldDocumentWidthPx, oldPageWidthPx)
  val ratio = newPageWidthPx.toFloat() / oldPageWidthPx
  val target = centeredLeftPx(newDocumentWidthPx, newPageWidthPx) + pointOnPage * ratio - focusX
  return target.coerceIn(0f, (newDocumentWidthPx - viewportWidthPx).coerceAtLeast(0).toFloat())
}

/** Width at or above which the reader shows the page and the text pane side by side. */
const val SIDE_BY_SIDE_MIN_WIDTH_DP = 840f

/**
 * Whether the page and the text pane sit side by side rather than stacked: on a wide window, or
 * on any window wider than tall, where stacking would leave each panel only a strip.
 */
fun splitsSideBySide(
  widthDp: Float,
  heightDp: Float,
): Boolean = widthDp >= SIDE_BY_SIDE_MIN_WIDTH_DP || widthDp > heightDp

/** A box on one page that the reader should bring into view. */
data class FocusTarget(
  val pageIndex: Int,
  val rect: PdfRect,
)

/**
 * The box to scroll to for a sentence with boxes [rectsByPage]: its first box on [panePage] when
 * it has one there, so a sentence that starts on the previous page does not move the reader back
 * a page; otherwise its first box on its earliest page. Null when it has no box.
 */
fun focusTarget(
  rectsByPage: Map<Int, List<PdfRect>>,
  panePage: Int,
): FocusTarget? {
  rectsByPage[panePage]?.firstOrNull()?.let { return FocusTarget(panePage, it) }
  return rectsByPage.entries
    .filter { it.value.isNotEmpty() }
    .minByOrNull { it.key }
    ?.let { FocusTarget(it.key, it.value.first()) }
}

/** Scroll that shows a box: the offset into its page item and the horizontal scroll of the page. */
data class FocusScroll(
  val itemOffsetPx: Int,
  val horizontalPx: Int,
)

/**
 * Scroll that puts [rect] a third of the way down the viewport and centres it horizontally, on a
 * page laid out [pageWidthPx] wide. The vertical offset is never negative; the horizontal scroll
 * stays inside the page, so a page as wide as the viewport is never scrolled sideways.
 */
fun focusScroll(
  rect: PdfRect,
  size: PdfPageSize,
  pageWidthPx: Float,
  viewportWidthPx: Float,
  viewportHeightPx: Float,
): FocusScroll {
  val scale = pageWidthPx / size.widthPt
  val offset = (rect.top * scale - viewportHeightPx / 3f).roundToInt().coerceAtLeast(0)
  val maxHorizontal = (pageWidthPx - viewportWidthPx).roundToInt().coerceAtLeast(0)
  val horizontal = (rect.left * scale - (viewportWidthPx - (rect.right - rect.left) * scale) / 2f).roundToInt()
  return FocusScroll(offset, horizontal.coerceIn(0, maxHorizontal))
}

/**
 * Whether [rect] lies wholly inside the viewport for a page [pageWidthPx] wide whose top-left
 * corner is at ([pageLeftPx], [pageTopPx]) relative to the viewport.
 */
fun rectInViewport(
  rect: PdfRect,
  size: PdfPageSize,
  pageWidthPx: Float,
  pageTopPx: Float,
  pageLeftPx: Float,
  viewportWidthPx: Float,
  viewportHeightPx: Float,
): Boolean {
  val scale = pageWidthPx / size.widthPt
  return pageLeftPx + rect.left * scale >= 0f &&
    pageTopPx + rect.top * scale >= 0f &&
    pageLeftPx + rect.right * scale <= viewportWidthPx &&
    pageTopPx + rect.bottom * scale <= viewportHeightPx
}

/**
 * The point in PDF points on a page laid out [pageWidthPx] wide that a tap at ([tapX], [tapY]) in
 * the document viewport hits. The page item starts [itemTopPx] below the viewport top, its left
 * edge is [pageLeftPx] into the document and the document is scrolled [horizontalScrollPx]
 * sideways.
 */
fun pagePointAt(
  tapX: Float,
  tapY: Float,
  itemTopPx: Int,
  pageLeftPx: Int,
  horizontalScrollPx: Int,
  pageWidthPx: Int,
  size: PdfPageSize,
): Pair<Float, Float> {
  val scale = pageWidthPx / size.widthPt
  return (tapX + horizontalScrollPx - pageLeftPx) / scale to (tapY - itemTopPx) / scale
}

/**
 * The sentence of [segments] whose line box on [pageIndex] holds the point ([x], [y]) in PDF
 * points. A point between lines takes the line whose box, grown by half its height above and
 * below, holds it and whose centre is nearest; a point far from every line takes none.
 */
fun sentenceAtPagePoint(
  segments: List<PaneSegment>,
  pageIndex: Int,
  x: Float,
  y: Float,
): String? {
  var best: String? = null
  var bestDistance = Float.MAX_VALUE
  for (segment in segments) {
    for (span in segment.pageSpans) {
      if (span.pageIndex != pageIndex) continue
      for (rect in span.rects) {
        val grow = (rect.bottom - rect.top) / 2f
        if (x < rect.left || x > rect.right || y < rect.top - grow || y > rect.bottom + grow) continue
        val distance = abs(y - (rect.top + rect.bottom) / 2f)
        if (distance < bestDistance) {
          bestDistance = distance
          best = segment.id
        }
      }
    }
  }
  return best
}

/** One sixth of the app memory class, kept between 16 MiB and 64 MiB. */
fun pageCacheBudgetBytes(memoryClassMb: Int): Int {
  val bytes = memoryClassMb.toLong() * 1024L * 1024L / CACHE_MEMORY_DIVISOR
  return bytes.coerceIn(MIN_CACHE_BYTES.toLong(), MAX_CACHE_BYTES.toLong()).toInt()
}
