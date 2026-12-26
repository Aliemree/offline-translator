package dev.davidv.translator.library.text

import dev.davidv.translator.library.pdf.PdfPageSize
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** Scale from text-layer points to renderer points, per axis. */
data class PageTransform(
  val scaleX: Float,
  val scaleY: Float,
)

data class PixelSize(
  val width: Int,
  val height: Int,
)

/**
 * Matches the page size the text extractor reports with the size the platform renderer draws, and
 * picks the bitmap size for OCR.
 */
object PageGeometry {
  const val MIN_OCR_DPI = 200f
  const val MAX_OCR_LONG_EDGE_PX = 2600

  /** Resolution at which pages are drawn for the Ottoman recognizer; see [ottomanOcrRenderSize]. */
  const val OTTOMAN_OCR_DPI = 150f
  const val SIZE_TOLERANCE = 0.005f

  private const val POINTS_PER_INCH = 72f
  private val IDENTITY = PageTransform(1f, 1f)

  /**
   * Returns the identity when both sides agree within [SIZE_TOLERANCE], the per-axis scale when
   * they differ, and null when the orientation differs (one page portrait, the other landscape):
   * a rotation cannot be expressed as a scale, so the line boxes cannot be placed on the page.
   */
  fun reconcile(
    layoutWidthPt: Float,
    layoutHeightPt: Float,
    renderer: PdfPageSize,
  ): PageTransform? {
    val sizes = listOf(layoutWidthPt, layoutHeightPt, renderer.widthPt, renderer.heightPt)
    if (sizes.any { !it.isFinite() || it <= 0f }) return null
    val scaleX = renderer.widthPt / layoutWidthPt
    val scaleY = renderer.heightPt / layoutHeightPt
    if (abs(scaleX - 1f) <= SIZE_TOLERANCE && abs(scaleY - 1f) <= SIZE_TOLERANCE) return IDENTITY
    // The layout aspect is compared with the renderer aspect and with its inverse; being closer
    // to the inverse means the page is turned by a quarter.
    val layoutAspect = ln(layoutWidthPt / layoutHeightPt)
    val rendererAspect = ln(renderer.widthPt / renderer.heightPt)
    if (abs(layoutAspect + rendererAspect) < abs(layoutAspect - rendererAspect)) return null
    return PageTransform(scaleX, scaleY)
  }

  /**
   * Bitmap size for OCR of a page of [size]: the resolution of the page image ([imagePxPerPt]),
   * at least [MIN_OCR_DPI], with the long edge scaled down to [MAX_OCR_LONG_EDGE_PX] so one page
   * bitmap stays within the memory budget.
   */
  fun ocrRenderSize(
    size: PdfPageSize,
    imagePxPerPt: Float,
  ): PixelSize {
    val minimum = MIN_OCR_DPI / POINTS_PER_INCH
    return capped(size, if (imagePxPerPt.isFinite()) maxOf(imagePxPerPt, minimum) else minimum)
  }

  /**
   * Bitmap size for the Ottoman recognizer: the page at [OTTOMAN_OCR_DPI] whatever the resolution
   * of the page image, with the long edge held to [MAX_OCR_LONG_EDGE_PX]. Both Ottoman recognizers
   * (the Kraken pack and the Arabic strip fallback) read clean printed pages best near this
   * resolution; at 200 dpi and above the measured clean pages read worse overall and take more
   * time and memory. A line printed very faint (about 15 % contrast) gets no detector box below
   * 200 dpi and is not shown; DECISIONS records the measurement and this accepted limit.
   */
  fun ottomanOcrRenderSize(size: PdfPageSize): PixelSize = capped(size, OTTOMAN_OCR_DPI / POINTS_PER_INCH)

  private fun capped(
    size: PdfPageSize,
    pxPerPt: Float,
  ): PixelSize {
    var width = size.widthPt * pxPerPt
    var height = size.heightPt * pxPerPt
    val longEdge = maxOf(width, height)
    if (longEdge > MAX_OCR_LONG_EDGE_PX) {
      val scale = MAX_OCR_LONG_EDGE_PX / longEdge
      width *= scale
      height *= scale
    }
    return PixelSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1))
  }
}
