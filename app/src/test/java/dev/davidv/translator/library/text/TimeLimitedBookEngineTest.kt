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

private class SlowEngine(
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
    } finally {
      release.countDown()
    }
    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2_000)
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
    }
    // The caller frees its bitmap as soon as the call returns, as PageTextSource does.
    page.recycle()
    assertNotSame(page, slow.ocrBitmap)
    release.countDown()
    assertTrue(slow.ocrDone.await(5, TimeUnit.SECONDS))
    assertFalse(slow.recycledWhileReading)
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
}
