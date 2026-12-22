package dev.davidv.translator.library.reader

import androidx.compose.ui.geometry.Rect
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfPageSize

const val MIN_ZOOM = 1f
const val MAX_ZOOM = 3f
const val PAGE_GAP_DP = 8

private const val MIN_CACHE_BYTES = 16 * 1024 * 1024
private const val MAX_CACHE_BYTES = 64 * 1024 * 1024
private const val CACHE_MEMORY_DIVISOR = 6L

/** Rectangle in PDF points with the origin at the top-left corner of the page. */
data class PdfRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

fun clampZoom(z: Float): Float = z.coerceIn(MIN_ZOOM, MAX_ZOOM)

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

/** One sixth of the app memory class, kept between 16 MiB and 64 MiB. */
fun pageCacheBudgetBytes(memoryClassMb: Int): Int {
  val bytes = memoryClassMb.toLong() * 1024L * 1024L / CACHE_MEMORY_DIVISOR
  return bytes.coerceIn(MIN_CACHE_BYTES.toLong(), MAX_CACHE_BYTES.toLong()).toInt()
}
