package dev.davidv.translator.library.text

import android.graphics.Bitmap
import dev.davidv.translator.library.EXTRACT_TIMEOUT_MS
import dev.davidv.translator.library.OCR_TIMEOUT_MS
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounds the time a single page may spend in text extraction ([extractTimeoutMs]) or OCR
 * ([ocrTimeoutMs]). A call over its limit fails with [PageExtractionException], so the page is
 * reported unreadable and the book stays open.
 *
 * Native code cannot be interrupted, so a call over its limit keeps running on its worker thread
 * until it returns, and its result is dropped. OCR therefore reads a private copy of the bitmap,
 * which the worker frees when the native call ends: the caller may recycle its own bitmap as
 * soon as this call returns without the native reader touching freed pixels.
 */
class TimeLimitedBookEngine(
  private val delegate: BookEngine,
  private val extractTimeoutMs: Long = EXTRACT_TIMEOUT_MS,
  private val ocrTimeoutMs: Long = OCR_TIMEOUT_MS,
) : BookEngine by delegate {
  private val workers: ExecutorService =
    Executors.newCachedThreadPool { task ->
      Thread(task, "book-engine-${threadCount.incrementAndGet()}").apply { isDaemon = true }
    }

  override fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout> =
    limited(
      extractTimeoutMs,
      FailureReason.FILE_UNREADABLE,
      "text extraction",
    ) { delegate.pageLayouts(file, indices) }

  override fun outline(file: File): List<BookOutlineEntry> =
    limited(extractTimeoutMs, FailureReason.FILE_UNREADABLE, "outline") { delegate.outline(file) }

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> {
    if (bitmap.isRecycled) throw PageExtractionException("OCR bitmap is recycled", reason = FailureReason.OCR_FAILED)
    val copy =
      try {
        bitmap.copy(Bitmap.Config.ARGB_8888, false)
      } catch (e: OutOfMemoryError) {
        null
      } ?: throw PageExtractionException("OCR bitmap could not be copied", reason = FailureReason.OCR_FAILED)
    return limited(ocrTimeoutMs, FailureReason.OCR_FAILED, "OCR", onEnd = { copy.recycle() }) {
      delegate.ocrLines(copy, languageCode, models)
    }
  }

  private fun <T> limited(
    timeoutMs: Long,
    reason: FailureReason,
    what: String,
    onEnd: () -> Unit = {},
    block: () -> T,
  ): T {
    val future =
      workers.submit<T> {
        try {
          block()
        } finally {
          onEnd()
        }
      }
    return try {
      future.get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
      throw PageExtractionException("$what took longer than $timeoutMs ms", e, reason)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw PageExtractionException("$what was interrupted", e, reason)
    } catch (e: ExecutionException) {
      // The delegate's own typed failures (missing pack, unreadable page) reach the caller unchanged.
      throw e.cause ?: e
    }
  }

  private companion object {
    val threadCount = AtomicInteger()
  }
}
