package dev.davidv.translator.library.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import dev.davidv.translator.library.HEAVY_PAGE_MS
import dev.davidv.translator.library.MAX_BITMAP_EDGE
import dev.davidv.translator.library.MAX_PAGE_ASPECT
import dev.davidv.translator.library.MAX_PAGE_COUNT
import dev.davidv.translator.library.OPEN_MS_PER_PAGE
import dev.davidv.translator.library.OPEN_TIMEOUT_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

private const val TAG = "PdfRender"

// Whole pages kept per document after their caller stopped waiting (see renderOnWorker).
private const val MAX_LATE_RENDERS = 2

private const val A4_WIDTH_PT = 595f
private const val A4_HEIGHT_PT = 842f

/**
 * Opens PDFs with the platform [PdfRenderer]. A file with more than [maxPageCount] pages is
 * [PdfOpenResult.Unreadable], and so is a file the renderer does not open and measure within
 * [openTimeoutMs] plus [openMsPerPage] for each page.
 *
 * The limit holds even while one native call hangs: the caller stops waiting at the deadline and
 * the worker thread, still inside the renderer, releases it when that call returns. The page-size
 * loop also stops at the deadline, so an abandoned open ends after the page it is reading.
 */
class AndroidPdfOpener(
  private val maxPageCount: Int = MAX_PAGE_COUNT,
  private val openTimeoutMs: Long = OPEN_TIMEOUT_MS,
  private val openMsPerPage: Long = OPEN_MS_PER_PAGE,
) : PdfOpener {
  private fun budgetMs(pageCount: Int): Long = openTimeoutMs + openMsPerPage * pageCount

  override suspend fun open(file: File): PdfOpenResult {
    var pfd: ParcelFileDescriptor? = null
    var renderer: PdfRenderer? = null
    var handle: AndroidPdfDocument? = null
    val executor = Executors.newSingleThreadExecutor()
    val started = System.nanoTime()
    // Set only once the caller holds the opened document; until then this function owns the resources.
    var transferred = false
    try {
      // The renderer is created, read and later used on the same single thread. The caller waits
      // [openTimeoutMs] for the page count, then for the rest of the budget of that count.
      val counted = CompletableDeferred<Int>()
      val outcome = CompletableDeferred<PdfOpenResult>()
      executor.execute {
        try {
          outcome.completeWith(
            runCatching {
              run open@{
                val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                pfd = descriptor
                val pdfRenderer = PdfRenderer(descriptor)
                renderer = pdfRenderer
                val pageCount = pdfRenderer.pageCount
                counted.complete(pageCount)
                if (pageCount == 0) return@open PdfOpenResult.Empty
                // A page tree can declare millions of pages, or share one subtree many times;
                // reading every page size of such a file would hold the import and the reader.
                if (pageCount > maxPageCount) return@open PdfOpenResult.Unreadable
                val deadline = started + TimeUnit.MILLISECONDS.toNanos(budgetMs(pageCount))
                val sizes = ArrayList<PdfPageSize>(pageCount)
                for (index in 0 until pageCount) {
                  if (System.nanoTime() > deadline) return@open PdfOpenResult.Unreadable
                  sizes += pdfRenderer.openPage(index).use { sanitizedPageSize(it.width.toFloat(), it.height.toFloat()) }
                }
                val opened = AndroidPdfDocument(descriptor, pdfRenderer, sizes, executor)
                handle = opened
                PdfOpenResult.Opened(opened)
              }
            },
          )
        } finally {
          // A failure before the count is known ends the first wait at once.
          counted.complete(0)
        }
      }
      val pageCount = withTimeoutOrNull(openTimeoutMs) { counted.await() } ?: return PdfOpenResult.Unreadable
      val leftMs = budgetMs(pageCount.coerceAtMost(maxPageCount)) - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
      val result = if (outcome.isCompleted) outcome.await() else withTimeoutOrNull(leftMs) { outcome.await() } ?: PdfOpenResult.Unreadable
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
 * one dedicated thread. Callers on any thread wait in a [RenderQueue] instead of failing: visible
 * pages before pages out of view, and a caller that stops waiting leaves the queue. A page that
 * takes longer than [HEAVY_PAGE_MS] marks the document heavy, which stops drawing pages ahead.
 */
internal class AndroidPdfDocument(
  private val pfd: ParcelFileDescriptor,
  private val renderer: PdfRenderer,
  override val pageSizes: List<PdfPageSize>,
  private val executor: ExecutorService,
  private val clock: () -> Long = SystemClock::elapsedRealtime,
) : PdfDocumentHandle {
  private val closed = AtomicBoolean(false)

  /** The render order of this document; exposed for the reader's heavy-page state and tests. */
  val queue = RenderQueue()

  // Text recognition of a newly opened book waits for the reader's first picture, see FirstPictureGate.
  private val firstPicture = FirstPictureGate(clock)

  override val pageCount: Int = pageSizes.size

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = renderPage(pageIndex, widthPx, RenderKind.FULL_BASE, visible = true)

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
    kind: RenderKind,
    visible: Boolean,
  ): Bitmap {
    require(widthPx > 0) { "widthPx must be positive" }
    val size = sizeOf(pageIndex)
    val heightPx = (widthPx * size.heightPt / size.widthPt).roundToInt().coerceAtLeast(1)
    return renderOnWorker(pageIndex, widthPx, heightPx, null, kind, visible)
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
    return renderOnWorker(pageIndex, outWidthPx, outHeightPx, matrix, RenderKind.REGION, visible = true)
  }

  private fun sizeOf(pageIndex: Int): PdfPageSize {
    check(!closed.get()) { "Document is closed" }
    require(pageIndex in pageSizes.indices) { "Page $pageIndex is out of range 0..${pageSizes.lastIndex}" }
    return pageSizes[pageIndex]
  }

  /**
   * Queues the render and waits for it (see [RenderQueue.render]). A reader's whole page finished
   * after its caller stopped waiting, for example because the page scrolled out of view mid-render,
   * is kept in [lateRenders]. The next request for the same page and width takes it, both before
   * queueing and again on the document's thread, so a request queued while that render still ran
   * does not draw the page a second time. A quick picture of such a page is scaled from it.
   */
  private suspend fun renderOnWorker(
    pageIndex: Int,
    widthPx: Int,
    heightPx: Int,
    matrix: Matrix?,
    kind: RenderKind,
    visible: Boolean,
  ): Bitmap {
    // Text recognition and other background readers neither keep nor take the reader's pictures.
    val forReader = matrix == null && (kind != RenderKind.FULL_BASE || visible)
    try {
      if (forReader) takeLateRender(pageIndex, widthPx)?.let { return it }
      if (matrix == null && !forReader) firstPicture.awaitFirstPicture()
      return queueRender(pageIndex, widthPx, heightPx, matrix, kind, visible, forReader)
    } finally {
      // The reader's visible page ends the wait of text recognition however its request ends:
      // drawn, taken from a late picture, failed or left.
      if (matrix == null && visible) firstPicture.pictureShown()
    }
  }

  private suspend fun queueRender(
    pageIndex: Int,
    widthPx: Int,
    heightPx: Int,
    matrix: Matrix?,
    kind: RenderKind,
    visible: Boolean,
    forReader: Boolean,
  ): Bitmap =
    queue.render(
      pageIndex,
      kind,
      visible,
      execute = executor::execute,
      onAbandoned = { bitmap -> if (forReader) keepLateRender(pageIndex, widthPx, bitmap) },
    ) {
      reusedOnWorker(pageIndex, widthPx, heightPx, kind, forReader) ?: run {
        val started = clock()
        drawn.incrementAndGet()
        val bitmap = drawOnWorker(pageIndex, widthPx, heightPx, matrix)
        val tookMs = clock() - started
        // Page number, kind and time only: the log never carries book content or names.
        Log.d(TAG, "page $pageIndex $kind visible=$visible ${widthPx}x$heightPx in $tookMs ms")
        if (matrix == null && tookMs > HEAVY_PAGE_MS) queue.markHeavy()
        bitmap
      }
    }

  /**
   * A late picture for a reader's whole-page request that reached the document's thread: the same page and
   * width as it is, or, for a [RenderKind.LOW_RES_BASE], a scaled copy of a wider late picture of
   * the page, which stays kept for the full-size request that follows.
   */
  private fun reusedOnWorker(
    pageIndex: Int,
    widthPx: Int,
    heightPx: Int,
    kind: RenderKind,
    forReader: Boolean,
  ): Bitmap? {
    if (!forReader) return null
    takeLateRender(pageIndex, widthPx)?.let { return it }
    if (kind != RenderKind.LOW_RES_BASE) return null
    val wider =
      synchronized(lateRenders) {
        lateRenders.entries.firstOrNull { (key, _) -> key.first == pageIndex && key.second > widthPx }?.value
      } ?: return null
    return try {
      Bitmap.createScaledBitmap(wider, widthPx, heightPx, true)
    } catch (e: OutOfMemoryError) {
      null
    }
  }

  /** Pages drawn by the platform renderer so far; a picture reused from [lateRenders] is not counted. */
  val drawnPages: Int get() = drawn.get()

  private val drawn = AtomicInteger()

  private val lateRenders = LinkedHashMap<Pair<Int, Int>, Bitmap>()

  private fun takeLateRender(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap? = synchronized(lateRenders) { lateRenders.remove(pageIndex to widthPx) }

  /** Drops a late picture of the page at [widthPx]; the reader calls this once it holds the page elsewhere. */
  override fun forgetLateRender(
    pageIndex: Int,
    widthPx: Int,
  ) {
    takeLateRender(pageIndex, widthPx)
  }

  private fun keepLateRender(
    pageIndex: Int,
    widthPx: Int,
    bitmap: Bitmap,
  ) {
    if (closed.get()) return
    synchronized(lateRenders) {
      lateRenders[pageIndex to widthPx] = bitmap
      // A few pictures at most: the ones a reader scrolling back and forth may ask for again.
      while (lateRenders.size > MAX_LATE_RENDERS) lateRenders.remove(lateRenders.keys.first())
    }
  }

  private fun drawOnWorker(
    pageIndex: Int,
    widthPx: Int,
    heightPx: Int,
    matrix: Matrix?,
  ): Bitmap =
    run {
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
    synchronized(lateRenders) { lateRenders.clear() }
    executor.execute {
      runCatching { renderer.close() }
      runCatching { pfd.close() }
    }
    executor.shutdown()
  }
}
