package dev.davidv.translator.library.text

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal class SlowEngine(
  private val release: CountDownLatch,
) : BookEngine {
  @Volatile var ocrBitmap: Bitmap? = null

  @Volatile var recycledWhileReading = false
  val ocrDone = CountDownLatch(1)

  override fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout> {
    release.await(10, TimeUnit.SECONDS)
    return emptyList()
  }

  override fun outline(file: File): List<BookOutlineEntry> {
    release.await(10, TimeUnit.SECONDS)
    return emptyList()
  }

  override fun ocrReady() = true

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> {
    ocrBitmap = bitmap
    release.await(10, TimeUnit.SECONDS)
    // Reads the pixels after the caller gave up, as a native recognizer still running would.
    recycledWhileReading = bitmap.isRecycled
    if (!bitmap.isRecycled) bitmap.getPixel(0, 0)
    ocrDone.countDown()
    return emptyList()
  }

  override fun detectLanguage(text: String): String? = null

  override fun canTranslate(
    from: String,
    to: String,
  ) = false

  override fun translateOrdered(
    from: String,
    to: String,
    texts: List<String>,
  ): List<String> = texts

  override fun modelVersion(
    from: String,
    to: String,
  ) = "v"

  override fun releaseOcr() = Unit
}

/** A native reader that hangs: every call blocks until [release] opens, counting calls in flight. */
internal class HangingEngine(
  private val release: CountDownLatch,
  private val workMs: Long = 0,
) : BookEngine by SlowEngine(release) {
  val started = AtomicInteger()
  val inFlight = AtomicInteger()
  val maxInFlight = AtomicInteger()

  private fun <T> hang(result: T): T {
    started.incrementAndGet()
    maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
    try {
      if (workMs > 0) Thread.sleep(workMs) else release.await(30, TimeUnit.SECONDS)
      return result
    } finally {
      inFlight.decrementAndGet()
    }
  }

  override fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout> = hang(emptyList())

  override fun outline(file: File): List<BookOutlineEntry> = hang(emptyList())

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> = hang(emptyList())
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TimeLimitedBookEngineTest {
  private val release = CountDownLatch(1)
  private val slow = SlowEngine(release)
  private val engine = TimeLimitedBookEngine(slow, extractTimeoutMs = 100, ocrTimeoutMs = 150)

  @Test
  fun extractionOverLimitFailsThePageInTime() {
    val start = System.nanoTime()
    try {
      engine.pageLayouts(File("x.pdf"), listOf(0))
      fail("expected a time-out")
    } catch (e: PageExtractionException) {
      assertEquals(FailureReason.FILE_UNREADABLE, e.reason)
      assertTrue(e.timedOut)
    } finally {
      release.countDown()
    }
    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2_000)
  }

  @Test
  fun theLimitCountsFromTheStartOfTheCallNotFromTheRequest() {
    // Three OCR requests at once share the single OCR worker: 3 x 120 ms of work, each within 250 ms.
    val limited = TimeLimitedBookEngine(HangingEngine(release, workMs = 120), extractTimeoutMs = 250, ocrTimeoutMs = 250)
    val failures = AtomicInteger()
    val threads =
      List(3) {
        Thread {
          val page = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
          try {
            limited.ocrLines(page, "tr", null)
          } catch (e: PageExtractionException) {
            failures.incrementAndGet()
          }
        }.apply { start() }
      }
    threads.forEach { it.join(5_000) }
    assertEquals(0, failures.get())
  }

  @Test
  fun callsForOneFileRunOneAtATime() {
    val hanging = HangingEngine(release, workMs = 100)
    val limited = TimeLimitedBookEngine(hanging, extractTimeoutMs = 300, ocrTimeoutMs = 300)
    val failures = AtomicInteger()
    val threads =
      List(2) { page ->
        Thread {
          try {
            limited.pageLayouts(File("a.pdf"), listOf(page))
          } catch (e: PageExtractionException) {
            failures.incrementAndGet()
          }
        }.apply { start() }
      }
    threads.forEach { it.join(5_000) }
    assertEquals(0, failures.get())
    assertEquals(2, hanging.started.get())
    assertEquals(1, hanging.maxInFlight.get())
  }

  @Test
  fun anInterruptedCallerStopsWaitingAtOnce() {
    val limited = TimeLimitedBookEngine(HangingEngine(release), extractTimeoutMs = 20_000, ocrTimeoutMs = 20_000)
    val thrown = java.util.concurrent.atomic.AtomicReference<Throwable?>()
    val caller =
      Thread {
        try {
          limited.pageLayouts(File("a.pdf"), listOf(0))
        } catch (t: Throwable) {
          thrown.set(t)
        }
      }.apply { start() }
    try {
      Thread.sleep(100)
      val start = System.nanoTime()
      caller.interrupt()
      caller.join(2_000)
      assertFalse(caller.isAlive)
      assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1_000)
      assertTrue("thrown: ${thrown.get()}", thrown.get() is InterruptedException)
    } finally {
      release.countDown()
    }
  }

  @Test
  fun outlineOverLimitFails() {
    try {
      engine.outline(File("x.pdf"))
      fail("expected a time-out")
    } catch (e: PageExtractionException) {
      assertEquals(FailureReason.FILE_UNREADABLE, e.reason)
    } finally {
      release.countDown()
    }
  }

  @Test
  fun ocrOverLimitFailsAndNeverReadsARecycledBitmap() {
    val page = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
    try {
      engine.ocrLines(page, "tr", null)
      fail("expected a time-out")
    } catch (e: PageExtractionException) {
      assertEquals(FailureReason.OCR_FAILED, e.reason)
      assertTrue("a slow page is not called unreadable", e.retryable)
    }
    // The caller frees its bitmap as soon as the call returns, as PageTextSource does.
    page.recycle()
    assertNotSame(page, slow.ocrBitmap)
    release.countDown()
    assertTrue(slow.ocrDone.await(5, TimeUnit.SECONDS))
    assertFalse(slow.recycledWhileReading)
  }

  @Test
  fun recycledBitmapIsARetryableFailureNotAnUnreadablePage() {
    val page = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { recycle() }
    release.countDown()
    try {
      engine.ocrLines(page, "tr", null)
      fail("expected a failure")
    } catch (e: PageExtractionException) {
      assertEquals(FailureReason.OCR_FAILED, e.reason)
      assertTrue(e.retryable)
    }
  }

  @Test
  fun fastCallsPassThrough() {
    release.countDown()
    assertEquals(emptyList<RawPageLayout>(), engine.pageLayouts(File("x.pdf"), listOf(0)))
    val page = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
    assertEquals(emptyList<OcrTextLine>(), engine.ocrLines(page, null, null))
    assertFalse(page.isRecycled)
  }

  @Test
  fun defaultsAreTheSpecLimits() {
    assertEquals(10_000L, dev.davidv.translator.library.EXTRACT_TIMEOUT_MS)
    assertEquals(30_000L, dev.davidv.translator.library.OCR_TIMEOUT_MS)
  }

  @Test
  fun aHangingReaderNeverGrowsTheWorkInFlight() {
    val hanging = HangingEngine(release)
    val limited = TimeLimitedBookEngine(hanging, extractTimeoutMs = 50, ocrTimeoutMs = 50)
    try {
      // Every page of one book and of several books is visited and retried while the reader hangs.
      repeat(10) { visit ->
        listOf("a.pdf", "b.pdf", "c.pdf").forEach {
            name ->
          expectRefused { limited.pageLayouts(File(name), listOf(visit)) }
        }
      }
      repeat(10) { expectRefused { limited.outline(File("a.pdf")) } }
      assertTrue("native calls started: ${hanging.started.get()}", hanging.started.get() <= EXTRACT_WORKERS)
      assertTrue("calls in flight: ${hanging.maxInFlight.get()}", hanging.maxInFlight.get() <= EXTRACT_WORKERS)
    } finally {
      release.countDown()
    }
  }

  @Test
  fun aRetryOfAnOverduePageFailsAtOnce() {
    val hanging = HangingEngine(release)
    val limited = TimeLimitedBookEngine(hanging, extractTimeoutMs = 300, ocrTimeoutMs = 300)
    try {
      expectUnreadable { limited.pageLayouts(File("a.pdf"), listOf(0)) }
      val start = System.nanoTime()
      expectUnreadable { limited.pageLayouts(File("a.pdf"), listOf(0)) }
      assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 300)
      assertEquals(1, hanging.started.get())
    } finally {
      release.countDown()
    }
  }

  @Test
  fun aFileIsReadAgainOnceItsOverdueCallReturns() {
    val hanging = HangingEngine(release)
    val limited = TimeLimitedBookEngine(hanging, extractTimeoutMs = 50, ocrTimeoutMs = 50)
    expectUnreadable { limited.pageLayouts(File("a.pdf"), listOf(0)) }
    release.countDown()
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    var read = false
    while (!read && System.nanoTime() < deadline) {
      read = runCatching { limited.pageLayouts(File("a.pdf"), listOf(1)) }.isSuccess
      if (!read) Thread.sleep(20)
    }
    assertTrue(read)
  }

  @Test
  fun overdueOcrBlocksFurtherOcrWithoutCopyingThePage() {
    val hanging = HangingEngine(release)
    val limited = TimeLimitedBookEngine(hanging, extractTimeoutMs = 50, ocrTimeoutMs = 50)
    val page = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    try {
      // The call past its limit is an OCR failure; every call it blocks asks for a restart.
      repeat(5) { attempt ->
        try {
          limited.ocrLines(page, "tr", null)
          fail("expected OCR to fail")
        } catch (e: PageExtractionException) {
          assertEquals(if (attempt == 0) FailureReason.OCR_FAILED else FailureReason.ENGINE_STUCK, e.reason)
        }
      }
      assertEquals(1, hanging.started.get())
    } finally {
      release.countDown()
    }
  }

  @Test
  fun extractionLimitCoversEachRequestedPage() {
    // 150 ms of work for five pages stays within five 50 ms page limits.
    val limited = TimeLimitedBookEngine(HangingEngine(release, workMs = 150), extractTimeoutMs = 50, ocrTimeoutMs = 50)
    assertEquals(emptyList<RawPageLayout>(), limited.pageLayouts(File("a.pdf"), listOf(0, 1, 2, 3, 4)))
  }

  @Test
  fun aTimedOutCallKeepsItsWatchUntilTheNativeCallReturns() {
    val hanging = HangingEngine(release)
    val limited = TimeLimitedBookEngine(hanging, extractTimeoutMs = 50, ocrTimeoutMs = 50)
    val watch = RecordingWatch()
    try {
      expectUnreadable { limited.pageLayouts(File("a.pdf"), listOf(0), watch) }
      assertEquals(listOf("started"), watch.events)
    } finally {
      release.countDown()
    }
    assertTrue(watch.ended.await(5, TimeUnit.SECONDS))
    assertEquals(listOf("started", "ended completed=true"), watch.events)
  }

  @Test
  fun anInterruptedCallerLeavesTheWatchToTheRunningCall() {
    val limited = TimeLimitedBookEngine(HangingEngine(release), extractTimeoutMs = 20_000, ocrTimeoutMs = 20_000)
    val watch = RecordingWatch()
    val caller = Thread { runCatching { limited.outline(File("a.pdf"), watch) } }.apply { start() }
    try {
      assertTrue(watch.started.await(5, TimeUnit.SECONDS))
      caller.interrupt()
      caller.join(2_000)
      assertFalse(caller.isAlive)
      assertEquals(listOf("started"), watch.events)
    } finally {
      release.countDown()
    }
    assertTrue(watch.ended.await(5, TimeUnit.SECONDS))
  }

  @Test
  fun anOcrCallPastItsLimitKeepsItsWatch() {
    val limited = TimeLimitedBookEngine(HangingEngine(release), extractTimeoutMs = 50, ocrTimeoutMs = 50)
    val watch = RecordingWatch()
    val page = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    try {
      runCatching { limited.ocrLines(page, "tr", null, watch) }
      assertEquals(listOf("started"), watch.events)
    } finally {
      release.countDown()
    }
    assertTrue(watch.ended.await(5, TimeUnit.SECONDS))
  }

  @Test
  fun aRefusedCallNeverStartsItsWatch() {
    val limited = TimeLimitedBookEngine(HangingEngine(release), extractTimeoutMs = 50, ocrTimeoutMs = 50)
    val refused = RecordingWatch()
    try {
      expectUnreadable { limited.pageLayouts(File("a.pdf"), listOf(0)) }
      expectUnreadable { limited.pageLayouts(File("a.pdf"), listOf(0), refused) }
      assertEquals(emptyList<String>(), refused.events)
    } finally {
      release.countDown()
    }
  }

  @Test
  fun aFailedNativeCallEndsItsWatchAsNotCompleted() {
    val failing =
      object : BookEngine by SlowEngine(release) {
        override fun outline(file: File): List<BookOutlineEntry> = throw PageExtractionException("bad outline")
      }
    val watch = RecordingWatch()
    runCatching { TimeLimitedBookEngine(failing).outline(File("a.pdf"), watch) }
    assertTrue(watch.ended.await(5, TimeUnit.SECONDS))
    assertEquals(listOf("started", "ended completed=false"), watch.events)
  }

  @Test
  fun ocrLimitGrowsWithPageArea() {
    assertEquals(30_000L, ocrTimeoutFor(30_000L, 1000, 1000))
    assertEquals(30_000L, ocrTimeoutFor(30_000L, 2000, 2000))
    assertEquals(120_000L, ocrTimeoutFor(30_000L, 4000, 4000))
  }

  @Test
  fun everyWorkerHeldAsksForARestart() {
    val hanging = HangingEngine(release)
    val limited = TimeLimitedBookEngine(hanging, extractTimeoutMs = 50, ocrTimeoutMs = 50)
    try {
      // Each file's own call runs past its limit: a page failure, not yet a stuck reader.
      repeat(EXTRACT_WORKERS) { expectUnreadable { limited.pageLayouts(File("held-$it.pdf"), listOf(0)) } }
      try {
        limited.pageLayouts(File("other.pdf"), listOf(0))
        fail("a lane with every worker held must refuse")
      } catch (e: PageExtractionException) {
        assertEquals(FailureReason.ENGINE_STUCK, e.reason)
      }
    } finally {
      release.countDown()
    }
  }

  // Refused for the file or for the whole lane; which one depends on how many workers are held.
  private fun expectRefused(block: () -> Unit) {
    try {
      block()
      fail("expected the call to be refused")
    } catch (e: PageExtractionException) {
      assertTrue("${e.reason}", e.reason == FailureReason.FILE_UNREADABLE || e.reason == FailureReason.ENGINE_STUCK)
    }
  }

  private fun expectUnreadable(block: () -> Unit) {
    try {
      block()
      fail("expected the page to be unreadable")
    } catch (e: PageExtractionException) {
      assertEquals(FailureReason.FILE_UNREADABLE, e.reason)
    }
  }
}

/** Records the watch events of one native call, from whichever thread reports them. */
private class RecordingWatch : NativeCallWatch {
  val events: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
  val started = CountDownLatch(1)
  val ended = CountDownLatch(1)

  override fun started() {
    events += "started"
    started.countDown()
  }

  override fun ended(completed: Boolean) {
    events += "ended completed=$completed"
    ended.countDown()
  }
}
