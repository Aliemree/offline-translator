package dev.davidv.translator.library.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import dev.davidv.translator.library.MAX_BITMAP_EDGE
import dev.davidv.translator.library.MAX_PAGE_ASPECT
import dev.davidv.translator.library.MAX_PAGE_COUNT
import dev.davidv.translator.library.OPEN_TIMEOUT_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/** A page could not be drawn, for example because its bitmap did not fit in memory; the page shows that it could not be drawn. */
class PageRenderFailedException(
  message: String,
  cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * [widthPx] x [heightPx] scaled down, keeping the aspect ratio, so neither edge exceeds
 * [MAX_BITMAP_EDGE]; each edge stays at least 1 px.
 */
fun cappedBitmapSize(
  widthPx: Int,
  heightPx: Int,
): Pair<Int, Int> {
  val longest = max(widthPx, heightPx)
  if (longest <= MAX_BITMAP_EDGE) return widthPx to heightPx
  val scale = MAX_BITMAP_EDGE.toDouble() / longest
  return (widthPx * scale).roundToInt().coerceIn(1, MAX_BITMAP_EDGE) to (heightPx * scale).roundToInt().coerceIn(1, MAX_BITMAP_EDGE)
}

/**
 * The page size the renderer reported, or A4 when it is zero, negative or not finite. A damaged
 * page box must not turn layout arithmetic into a division by zero or an endless page, so a page
 * more than [MAX_PAGE_ASPECT] times longer than wide (or wider than long) has its short edge
 * widened to that ratio; the page is then drawn stretched along its short edge.
 */
fun sanitizedPageSize(
  widthPt: Float,
  heightPt: Float,
): PdfPageSize {
  val valid = widthPt.isFinite() && heightPt.isFinite() && widthPt > 0f && heightPt > 0f
  if (!valid) return PdfPageSize(A4_WIDTH_PT, A4_HEIGHT_PT)
  return when {
    heightPt > widthPt * MAX_PAGE_ASPECT -> PdfPageSize(heightPt / MAX_PAGE_ASPECT, heightPt)
    widthPt > heightPt * MAX_PAGE_ASPECT -> PdfPageSize(widthPt, widthPt / MAX_PAGE_ASPECT)
    else -> PdfPageSize(widthPt, heightPt)
  }
}

private const val A4_WIDTH_PT = 595f
private const val A4_HEIGHT_PT = 842f

/**
 * Opens PDFs with the platform [PdfRenderer]. A file with more than [maxPageCount] pages, or
 * whose page sizes take longer than [openTimeoutMs] to read, is [PdfOpenResult.Unreadable].
 */
class AndroidPdfOpener(
  private val maxPageCount: Int = MAX_PAGE_COUNT,
  private val openTimeoutMs: Long = OPEN_TIMEOUT_MS,
) : PdfOpener {
  override suspend fun open(file: File): PdfOpenResult {
    var pfd: ParcelFileDescriptor? = null
    var renderer: PdfRenderer? = null
    var handle: AndroidPdfDocument? = null
    val executor = Executors.newSingleThreadExecutor()
    val dispatcher = executor.asCoroutineDispatcher()
    // Set only once the caller holds the opened document; until then this function owns the resources.
    var transferred = false
    try {
      // The renderer is created, read and later used on the same single thread.
      val result =
        withContext(dispatcher) {
          val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
          pfd = descriptor
          val pdfRenderer = PdfRenderer(descriptor)
          renderer = pdfRenderer
          val pageCount = pdfRenderer.pageCount
          if (pageCount == 0) return@withContext PdfOpenResult.Empty
          // A page tree can declare millions of pages, or share one subtree many times; reading
          // every page size of such a file would hold the import and the reader indefinitely.
          if (pageCount > maxPageCount) return@withContext PdfOpenResult.Unreadable
          val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(openTimeoutMs)
          val sizes = ArrayList<PdfPageSize>(pageCount)
          for (index in 0 until pageCount) {
            if (System.nanoTime() > deadline) return@withContext PdfOpenResult.Unreadable
            sizes += pdfRenderer.openPage(index).use { sanitizedPageSize(it.width.toFloat(), it.height.toFloat()) }
          }
          val opened = AndroidPdfDocument(descriptor, pdfRenderer, sizes, executor, dispatcher)
          handle = opened
          PdfOpenResult.Opened(opened)
        }
      if (result is PdfOpenResult.Opened) transferred = true
      return result
    } catch (e: CancellationException) {
      // CancellationException is an IllegalStateException; it must not be reported as Unreadable.
      throw e
    } catch (e: SecurityException) {
      return PdfOpenResult.PasswordProtected
    } catch (e: IOException) {
      return PdfOpenResult.Unreadable
    } catch (e: RuntimeException) {
      // Any other failure of the platform parser on a damaged file is an unreadable file.
      return PdfOpenResult.Unreadable
    } catch (e: OutOfMemoryError) {
      return PdfOpenResult.Unreadable
    } finally {
      if (!transferred) {
        // Release on the worker thread, queued behind any open still running after a cancellation,
        // so the variables are read on the thread that wrote them.
        executor.execute {
          val opened = handle
          if (opened != null) {
            opened.close()
          } else {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            executor.shutdown()
          }
        }
      }
    }
  }
}

/**
 * [PdfRenderer] allows a single open page and is not thread-safe, so every native call runs on
 * one dedicated thread. Callers on any thread are queued in order instead of failing.
 */
internal class AndroidPdfDocument(
  private val pfd: ParcelFileDescriptor,
  private val renderer: PdfRenderer,
  override val pageSizes: List<PdfPageSize>,
  private val executor: ExecutorService,
  private val dispatcher: CoroutineDispatcher,
) : PdfDocumentHandle {
  private val closed = AtomicBoolean(false)

  override val pageCount: Int = pageSizes.size

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap {
    require(widthPx > 0) { "widthPx must be positive" }
    val size = sizeOf(pageIndex)
    val heightPx = (widthPx * size.heightPt / size.widthPt).roundToInt().coerceAtLeast(1)
    return renderOnWorker(pageIndex, widthPx, heightPx, null)
  }

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap {
    require(outWidthPx > 0 && outHeightPx > 0) { "output size must be positive" }
    require(region.right > region.left && region.bottom > region.top) { "region must not be empty" }
    val size = sizeOf(pageIndex)
    val sx = outWidthPx / ((region.right - region.left) * size.widthPt)
    val sy = outHeightPx / ((region.bottom - region.top) * size.heightPt)
    // The matrix maps page points to bitmap pixels, so the region's top-left lands on (0, 0).
    val matrix =
      Matrix().apply {
        setScale(sx, sy)
        postTranslate(-region.left * size.widthPt * sx, -region.top * size.heightPt * sy)
      }
    return renderOnWorker(pageIndex, outWidthPx, outHeightPx, matrix)
  }

  private fun sizeOf(pageIndex: Int): PdfPageSize {
    check(!closed.get()) { "Document is closed" }
    require(pageIndex in pageSizes.indices) { "Page $pageIndex is out of range 0..${pageSizes.lastIndex}" }
    return pageSizes[pageIndex]
  }

  private suspend fun renderOnWorker(
    pageIndex: Int,
    widthPx: Int,
    heightPx: Int,
    matrix: Matrix?,
  ): Bitmap =
    withContext(dispatcher) {
      // A close queued behind this call may already have released the renderer.
      check(!closed.get()) { "Document is closed" }
      // A huge page box or zoom asks for more pixels than any screen shows; the bitmap is
      // scaled down to the cap and the caller draws it stretched to the requested size. Without
      // a matrix the renderer fills the bitmap with the whole page, so only a region matrix is
      // scaled.
      val (cappedWidth, cappedHeight) = cappedBitmapSize(widthPx, heightPx)
      val fit =
        if (matrix == null || (cappedWidth == widthPx && cappedHeight == heightPx)) {
          matrix
        } else {
          Matrix(matrix).apply { postScale(cappedWidth.toFloat() / widthPx, cappedHeight.toFloat() / heightPx) }
        }
      val bitmap =
        try {
          Bitmap.createBitmap(cappedWidth, cappedHeight, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
          throw PageRenderFailedException("page $pageIndex bitmap ${cappedWidth}x$cappedHeight does not fit in memory", e)
        }
      // PdfRenderer leaves untouched pixels transparent; pages need an opaque white sheet.
      bitmap.eraseColor(Color.WHITE)
      try {
        // The page is closed before returning, which keeps the one-open-page rule.
        renderer.openPage(pageIndex).use { page ->
          page.render(bitmap, null, fit, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
      } catch (e: OutOfMemoryError) {
        bitmap.recycle()
        throw PageRenderFailedException("page $pageIndex could not be drawn", e)
      } catch (t: Throwable) {
        bitmap.recycle()
        throw t
      }
      bitmap
    }

  /**
   * Idempotent. Release runs on the worker thread after any in-flight render, so the native
   * renderer is never closed under a running call. Renders queued afterwards fail with
   * [IllegalStateException].
   */
  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    executor.execute {
      runCatching { renderer.close() }
      runCatching { pfd.close() }
    }
    executor.shutdown()
  }
}
