package dev.davidv.translator.library.pdf

import android.graphics.Bitmap
import java.io.Closeable
import java.io.File

/** Page dimensions in PDF points (1/72 inch). */
data class PdfPageSize(
  val widthPt: Float,
  val heightPt: Float,
)

/** Sub-rectangle of a page expressed as fractions (0..1) of the page width and height. */
data class PageRegion(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
)

/**
 * An open PDF document.
 *
 * Implementations serialize all native rendering, so every function can be called concurrently
 * from any coroutine. After [close] the render functions throw [IllegalStateException].
 */
interface PdfDocumentHandle : Closeable {
  val pageCount: Int

  /** Size of every page, read once when the document is opened. */
  val pageSizes: List<PdfPageSize>

  /**
   * Renders the whole page at [widthPx] pixels wide. The height keeps the page aspect ratio.
   * The bitmap is ARGB_8888 with an opaque white background.
   */
  suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap

  /**
   * Renders only [region] of the page into an [outWidthPx] x [outHeightPx] bitmap, at the scale
   * that makes the region fill the bitmap. The bitmap is ARGB_8888 with an opaque white background.
   */
  suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap
}

sealed interface PdfOpenResult {
  data class Opened(
    val document: PdfDocumentHandle,
  ) : PdfOpenResult

  /** The file is encrypted and needs a password, which is not supported. */
  data object PasswordProtected : PdfOpenResult

  /** The file is missing, damaged or not a PDF. */
  data object Unreadable : PdfOpenResult

  /** The file is a valid PDF without pages. */
  data object Empty : PdfOpenResult
}

fun interface PdfOpener {
  suspend fun open(file: File): PdfOpenResult
}
