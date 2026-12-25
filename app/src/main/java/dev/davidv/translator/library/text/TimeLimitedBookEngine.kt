package dev.davidv.translator.library.text

import android.graphics.Bitmap
import dev.davidv.translator.library.EXTRACT_TIMEOUT_MS
import dev.davidv.translator.library.OCR_TIMEOUT_MS
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Worker threads for text extraction and outlines; OCR has a single worker of its own. */
internal const val EXTRACT_WORKERS = 2

/** Page area, in pixels, that OCR reads within [OCR_TIMEOUT_MS]; a larger page gets proportionally more time. */
internal const val OCR_TIMEOUT_BASE_PIXELS = 4_000_000L

/** OCR time limit for a [widthPx] x [heightPx] page: [baseTimeoutMs], scaled up for pages above [OCR_TIMEOUT_BASE_PIXELS]. */
internal fun ocrTimeoutFor(
  baseTimeoutMs: Long,
  widthPx: Int,
  heightPx: Int,
): Long {
  val pixels = widthPx.toLong() * heightPx.toLong()
  if (pixels <= OCR_TIMEOUT_BASE_PIXELS) return baseTimeoutMs
  return (baseTimeoutMs * (pixels.toDouble() / OCR_TIMEOUT_BASE_PIXELS)).toLong()
}

/**
 * Bounds the time a page may spend in text extraction ([extractTimeoutMs] per requested page) or
 * OCR ([ocrTimeoutMs], scaled by [ocrTimeoutFor]). A call over its limit fails with
 * [PageExtractionException], so the page is reported unreadable and the book stays open.
 *
 * Native code cannot be interrupted, so a call over its limit keeps running on its worker thread
 * until it returns, and its result is dropped. The work in flight is therefore bounded:
 * - extraction runs on at most [EXTRACT_WORKERS] threads and OCR on one, so a hostile book never
 *   grows the thread count, however often its pages are visited or retried;
 * - while an overdue call for a file still runs, every new extraction of that file fails at once,
 *   so the native reader never runs a second call beside a stuck one on the same document and a
 *   retry adds no work; the file becomes readable again when the stuck call returns;
 * - while an overdue OCR call still runs, new OCR fails at once, before the page bitmap is copied.
 *
 * OCR reads a private copy of the bitmap, which the worker frees when the native call ends: the
 * caller may recycle its own bitmap as soon as this call returns. An overdue OCR call still
 * counts as running in the engine memory governor, so the governor never releases the OCR engine
 * under it; nothing waits for that release.
 */
class TimeLimitedBookEngine(
  private val delegate: BookEngine,
  private val extractTimeoutMs: Long = EXTRACT_TIMEOUT_MS,
  private val ocrTimeoutMs: Long = OCR_TIMEOUT_MS,
) : BookEngine by delegate {
  private val extraction = Lane("book-extract", EXTRACT_WORKERS)
  private val ocr = Lane("book-ocr", 1)

  override fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout> =
    extraction.run(
      key = file.path,
      // Neighbouring pages are read in the same call, so each requested page brings its own limit.
      timeoutMs = extractTimeoutMs * indices.size.coerceAtLeast(1),
      reason = FailureReason.FILE_UNREADABLE,
      what = "text extraction",
    ) { delegate.pageLayouts(file, indices) }

  override fun outline(file: File): List<BookOutlineEntry> =
    extraction.run(file.path, extractTimeoutMs, FailureReason.FILE_UNREADABLE, "outline") { delegate.outline(file) }

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> {
    if (bitmap.isRecycled) throw PageExtractionException("OCR bitmap is recycled", reason = FailureReason.OCR_FAILED)
    ocr.requireFree(OCR_KEY, FailureReason.OCR_FAILED, "OCR")
    val copy =
      try {
        bitmap.copy(Bitmap.Config.ARGB_8888, false)
      } catch (e: OutOfMemoryError) {
        null
      } ?: throw PageExtractionException("OCR bitmap could not be copied", reason = FailureReason.OCR_FAILED)
    return ocr.run(
      key = OCR_KEY,
      timeoutMs = ocrTimeoutFor(ocrTimeoutMs, bitmap.width, bitmap.height),
      reason = FailureReason.OCR_FAILED,
      what = "OCR",
      onEnd = { copy.recycle() },
    ) { delegate.ocrLines(copy, languageCode, models) }
  }

  /**
   * A fixed set of worker threads plus the keys of calls that passed their limit and still run.
   * A key with such a call is refused, and so is every key once all workers hold one.
   */
  private class Lane(
    private val name: String,
    private val workers: Int,
  ) {
    private val lock = Any()
    private val overdue = HashMap<String, Int>()
    private var overdueTotal = 0
    private val executor =
      ThreadPoolExecutor(workers, workers, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "$name-${threadCount.incrementAndGet()}").apply { isDaemon = true }
      }.apply { allowCoreThreadTimeOut(true) }

    fun requireFree(
      key: String,
      reason: FailureReason,
      what: String,
    ) {
      synchronized(lock) {
        if (key in overdue) throw PageExtractionException("$what: an earlier call for this file is still running", reason = reason)
        if (overdueTotal >= workers) throw PageExtractionException("$what: every worker is held by an overdue call", reason = reason)
      }
    }

    fun <T> run(
      key: String,
      timeoutMs: Long,
      reason: FailureReason,
      what: String,
      onEnd: () -> Unit = {},
      block: () -> T,
    ): T {
      try {
        requireFree(key, reason, what)
      } catch (e: PageExtractionException) {
        onEnd()
        throw e
      }
      val call = Call(key, onEnd, block)
      executor.execute(call.task)
      return try {
        // Null only for a call abandoned before it started, which never reaches this line.
        @Suppress("UNCHECKED_CAST")
        call.task.get(timeoutMs, TimeUnit.MILLISECONDS) as T
      } catch (e: TimeoutException) {
        abandon(call)
        throw PageExtractionException("$what took longer than $timeoutMs ms", e, reason)
      } catch (e: InterruptedException) {
        abandon(call)
        Thread.currentThread().interrupt()
        throw PageExtractionException("$what was interrupted", e, reason)
      } catch (e: ExecutionException) {
        // The delegate's own typed failures (missing pack, unreadable page) reach the caller unchanged.
        throw e.cause ?: e
      }
    }

    // A call still queued never starts; a running one is recorded as overdue until it returns.
    private fun abandon(call: Call<*>) {
      val neverStarted =
        synchronized(lock) {
          when (call.state) {
            QUEUED -> {
              call.state = DONE
              true
            }
            RUNNING -> {
              call.late = true
              overdue[call.key] = (overdue[call.key] ?: 0) + 1
              overdueTotal++
              false
            }
            else -> false
          }
        }
      if (neverStarted) call.onEnd()
    }

    private inner class Call<T>(
      val key: String,
      val onEnd: () -> Unit,
      block: () -> T,
    ) {
      var state = QUEUED
      var late = false

      val task: FutureTask<T?> =
        FutureTask {
          val start =
            synchronized(lock) {
              (state == QUEUED).also { if (it) state = RUNNING }
            }
          if (!start) return@FutureTask null
          try {
            block()
          } finally {
            synchronized(lock) {
              state = DONE
              if (late) {
                val left = (overdue[key] ?: 1) - 1
                if (left == 0) overdue.remove(key) else overdue[key] = left
                overdueTotal--
              }
            }
            onEnd()
          }
        }
    }
  }

  private companion object {
    const val OCR_KEY = "ocr"
    const val IDLE_SECONDS = 30L
    const val QUEUED = 0
    const val RUNNING = 1
    const val DONE = 2
    val threadCount = AtomicInteger()
  }
}
