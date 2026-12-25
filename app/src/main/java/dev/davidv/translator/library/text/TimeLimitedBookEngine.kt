package dev.davidv.translator.library.text

import android.graphics.Bitmap
import dev.davidv.translator.library.EXTRACT_TIMEOUT_MS
import dev.davidv.translator.library.OCR_TIMEOUT_MS
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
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
 * [PageExtractionException] ([PageExtractionException.timedOut] set), so the page is reported
 * unreadable and the book stays open.
 *
 * A limit counts from the moment the native call starts on a worker, not from the request: a
 * call that waits for a free worker, or for an earlier call on the same file, is not charged for
 * that wait. Calls for one file (and every OCR call) run one at a time; a later one waits for the
 * earlier one to end or pass its limit.
 *
 * Native code cannot be interrupted, so a call over its limit keeps running on its worker thread
 * until it returns, and its result is dropped. The work in flight is therefore bounded:
 * - extraction runs on at most [EXTRACT_WORKERS] threads and OCR on one, so a hostile book never
 *   grows the thread count, however often its pages are visited or retried;
 * - while an overdue call for a file still runs, every new extraction of that file fails at once,
 *   so the native reader never runs a second call beside a stuck one on the same document and a
 *   retry adds no work; the file becomes readable again when the stuck call returns;
 * - once every worker of a lane holds an overdue call, the lane refuses all calls, queued ones
 *   included, until one of them returns;
 * - while an overdue OCR call still runs, new OCR fails at once, before the page bitmap is copied.
 *
 * An interrupted caller stops waiting at once with [InterruptedException] (a coroutine caller
 * uses `runInterruptible`, so cancelling it frees its thread); a call that already started keeps
 * its limit and is watched by the lane until it ends.
 *
 * A [NativeCallWatch] passed with a call is reported on the worker thread right around the native
 * call, so it stays open while an overdue or abandoned call still runs; a call that never starts
 * reports nothing.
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
  ): List<RawPageLayout> = pageLayouts(file, indices, null)

  /** [pageLayouts] with [watch] reported on the worker thread around the native call. */
  fun pageLayouts(
    file: File,
    indices: List<Int>,
    watch: NativeCallWatch?,
  ): List<RawPageLayout> =
    extraction.run(
      key = file.path,
      // Neighbouring pages are read in the same call, so each requested page brings its own limit.
      timeoutMs = extractTimeoutMs * indices.size.coerceAtLeast(1),
      reason = FailureReason.FILE_UNREADABLE,
      what = "text extraction",
      watch = watch,
    ) { delegate.pageLayouts(file, indices) }

  override fun outline(file: File): List<BookOutlineEntry> = outline(file, null)

  /** [outline] with [watch] reported on the worker thread around the native call. */
  fun outline(
    file: File,
    watch: NativeCallWatch?,
  ): List<BookOutlineEntry> =
    extraction.run(file.path, extractTimeoutMs, FailureReason.FILE_UNREADABLE, "outline", watch = watch) { delegate.outline(file) }

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> = ocrLines(bitmap, languageCode, models, null)

  /** [ocrLines] with [watch] reported on the worker thread around the native call. */
  fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
    watch: NativeCallWatch?,
  ): List<OcrTextLine> {
    if (bitmap.isRecycled) throw PageExtractionException("OCR bitmap is recycled", reason = FailureReason.OCR_FAILED, retryable = true)
    ocr.requireFree(OCR_KEY, FailureReason.OCR_FAILED, "OCR")
    val copy =
      try {
        bitmap.copy(Bitmap.Config.ARGB_8888, false)
      } catch (e: OutOfMemoryError) {
        null
      } ?: throw PageExtractionException("OCR bitmap could not be copied", reason = FailureReason.OCR_FAILED, retryable = true)
    return ocr.run(
      key = OCR_KEY,
      timeoutMs = ocrTimeoutFor(ocrTimeoutMs, bitmap.width, bitmap.height),
      reason = FailureReason.OCR_FAILED,
      what = "OCR",
      onEnd = { copy.recycle() },
      watch = watch,
    ) { delegate.ocrLines(copy, languageCode, models) }
  }

  /**
   * A fixed set of worker threads. Every call of a key waits until no other call of that key is
   * queued or running within its limit; a call past its limit is overdue until it returns. A key
   * with an overdue call is refused, and so is every key once all workers hold one.
   *
   * All state is guarded by [lock]; every state change wakes the waiting callers, and a waiting
   * caller wakes by itself at the nearest deadline of a running call, so overdue calls are found
   * even when their own caller has left.
   */
  private class Lane(
    private val name: String,
    private val workers: Int,
  ) {
    private val lock = Object()

    // The call of each key that is queued or running within its limit.
    private val active = HashMap<String, Call>()
    private val running = HashSet<Call>()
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
        sweep()
        refuseIfStuck(key, reason, what)
      }
    }

    fun <T> run(
      key: String,
      timeoutMs: Long,
      reason: FailureReason,
      what: String,
      onEnd: () -> Unit = {},
      watch: NativeCallWatch? = null,
      block: () -> T,
    ): T {
      val call = Call(key, TimeUnit.MILLISECONDS.toNanos(timeoutMs), onEnd, watch, block)
      try {
        synchronized(lock) {
          while (true) {
            sweep()
            refuseIfStuck(key, reason, what)
            if (key !in active) break
            waitForChange()
          }
          active[key] = call
        }
      } catch (e: Throwable) {
        onEnd()
        throw e
      }
      executor.execute(call)
      var dropped = false
      try {
        synchronized(lock) {
          while (call.state != DONE) {
            sweep()
            if (call.late) {
              throw PageExtractionException("$what took longer than $timeoutMs ms", reason = reason, timedOut = true)
            }
            if (call.state == QUEUED && overdueTotal >= workers) {
              dropped = drop(call)
              throw PageExtractionException("$what: every worker is held by an overdue call", reason = reason)
            }
            waitForChange()
          }
        }
      } catch (e: InterruptedException) {
        // A queued call never starts; a running one keeps its limit and is swept like any other.
        synchronized(lock) { if (call.state == QUEUED) dropped = drop(call) }
        throw e
      } finally {
        if (dropped) onEnd()
      }
      call.error?.let { throw it }
      @Suppress("UNCHECKED_CAST")
      return call.value as T
    }

    private fun refuseIfStuck(
      key: String,
      reason: FailureReason,
      what: String,
    ) {
      // OCR has one key, so an overdue OCR call holds OCR as a whole, like a lane whose every
      // worker is held: neither frees up before the native calls return, which may be never, so
      // the reader is asked to restart the app.
      if (key in overdue) {
        val stuck = if (key == OCR_KEY) FailureReason.ENGINE_STUCK else reason
        throw PageExtractionException("$what: an earlier call for this file is still running", reason = stuck)
      }
      if (overdueTotal >= workers) {
        throw PageExtractionException("$what: every worker is held by an overdue call", reason = FailureReason.ENGINE_STUCK)
      }
    }

    // Marks every running call past its deadline as overdue.
    private fun sweep() {
      val now = System.nanoTime()
      for (call in running) {
        if (!call.late && now - call.deadline >= 0) {
          call.late = true
          if (active[call.key] === call) active.remove(call.key)
          overdue[call.key] = (overdue[call.key] ?: 0) + 1
          overdueTotal++
          lock.notifyAll()
        }
      }
    }

    // Waits for a state change, or until the nearest deadline of a running call.
    private fun waitForChange() {
      val now = System.nanoTime()
      val nearest = running.filter { !it.late }.minOfOrNull { it.deadline - now }
      if (nearest == null) {
        lock.wait()
      } else {
        lock.wait(TimeUnit.NANOSECONDS.toMillis(nearest).coerceAtLeast(1))
      }
    }

    // Removes a queued call before it starts; returns true so the caller runs its onEnd.
    private fun drop(call: Call): Boolean {
      call.state = DONE
      if (active[call.key] === call) active.remove(call.key)
      lock.notifyAll()
      return true
    }

    private inner class Call(
      val key: String,
      private val timeoutNanos: Long,
      private val onEnd: () -> Unit,
      private val watch: NativeCallWatch?,
      private val block: () -> Any?,
    ) : Runnable {
      var state = QUEUED
      var late = false
      var deadline = 0L
      var value: Any? = null
      var error: Throwable? = null

      override fun run() {
        synchronized(lock) {
          if (state != QUEUED) return
          state = RUNNING
          deadline = System.nanoTime() + timeoutNanos
          running += this
          lock.notifyAll()
        }
        var completed = false
        try {
          // Reported here, on the worker, so the watch spans the native call itself: a caller
          // that timed out or was interrupted leaves it open until the call returns.
          watch?.started()
          value = block()
          completed = true
        } catch (t: Throwable) {
          // The delegate's own typed failures (missing pack, unreadable page) reach the caller unchanged.
          error = t
        } finally {
          runCatching { watch?.ended(completed) }
          synchronized(lock) {
            state = DONE
            running -= this
            if (late) {
              val left = (overdue[key] ?: 1) - 1
              if (left == 0) overdue.remove(key) else overdue[key] = left
              overdueTotal--
            } else if (active[key] === this) {
              active.remove(key)
            }
            lock.notifyAll()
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
