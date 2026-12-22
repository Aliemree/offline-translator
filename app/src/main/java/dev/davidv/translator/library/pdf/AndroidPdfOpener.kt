package dev.davidv.translator.library.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** Opens PDFs with the platform [PdfRenderer]. */
class AndroidPdfOpener : PdfOpener {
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
          if (pdfRenderer.pageCount == 0) return@withContext PdfOpenResult.Empty
          val sizes =
            List(pdfRenderer.pageCount) { index ->
              pdfRenderer.openPage(index).use { PdfPageSize(it.width.toFloat(), it.height.toFloat()) }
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
    } catch (e: IllegalArgumentException) {
      return PdfOpenResult.Unreadable
    } catch (e: IllegalStateException) {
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
      val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
      // PdfRenderer leaves untouched pixels transparent; pages need an opaque white sheet.
      bitmap.eraseColor(Color.WHITE)
      try {
        // The page is closed before returning, which keeps the one-open-page rule.
        renderer.openPage(pageIndex).use { page ->
          page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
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
