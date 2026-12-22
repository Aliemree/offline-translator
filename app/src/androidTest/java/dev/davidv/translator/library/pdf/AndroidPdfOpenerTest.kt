package dev.davidv.translator.library.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.library.TestPdfs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AndroidPdfOpenerTest {
  private lateinit var context: Context
  private val opener = AndroidPdfOpener()
  private val opened = mutableListOf<PdfDocumentHandle>()

  @Before
  fun setUp() {
    context = InstrumentationRegistry.getInstrumentation().targetContext
  }

  @After
  fun tearDown() {
    opened.forEach { it.close() }
  }

  private fun openDoc(file: File): PdfDocumentHandle {
    val result = runBlocking { opener.open(file) }
    assertTrue("expected Opened but was $result", result is PdfOpenResult.Opened)
    return (result as PdfOpenResult.Opened).document.also { opened += it }
  }

  @Test
  fun opensAndReportsPageCount() {
    val doc = openDoc(TestPdfs.uniform(context, 3))
    assertEquals(3, doc.pageCount)
    assertEquals(3, doc.pageSizes.size)
  }

  @Test
  fun mixedPageSizesReported() {
    val landscape = PdfPageSize(842f, 595f)
    val doc = openDoc(TestPdfs.create(context, listOf(TestPdfs.A4, landscape, TestPdfs.A4)))
    assertEquals(landscape.widthPt, doc.pageSizes[1].widthPt, 1f)
    assertEquals(landscape.heightPt, doc.pageSizes[1].heightPt, 1f)
  }

  @Test
  fun renderPageUsesRequestedWidthAndAspect() {
    val doc = openDoc(TestPdfs.uniform(context, 1))
    val bitmap = runBlocking { doc.renderPage(0, 600) }
    assertEquals(600, bitmap.width)
    assertEquals(849.0, bitmap.height.toDouble(), 1.0)
    assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
    // The page is fully covered by content, so the corner must be opaque (never transparent).
    assertEquals(255, Color.alpha(bitmap.getPixel(0, 0)))
    assertEquals(255, Color.alpha(bitmap.getPixel(bitmap.width - 1, bitmap.height - 1)))
  }

  @Test
  fun hugePageRendersAtRequestedWidth() {
    val doc = openDoc(TestPdfs.create(context, listOf(PdfPageSize(2384f, 3370f))))
    val bitmap = runBlocking { doc.renderPage(0, 1340) }
    assertEquals(1340, bitmap.width)
    assertTrue(bitmap.byteCount <= 1340 * 1895 * 4 + 4096)
  }

  @Test
  fun renderRegionMatchesFullRenderCrop() {
    val doc = openDoc(TestPdfs.uniform(context, 2))
    val full = runBlocking { doc.renderPage(1, 1000) }
    val regionHeight = (full.height - full.height / 2)
    val region = runBlocking { doc.renderRegion(1, PageRegion(0.5f, 0.5f, 1f, 1f), 500, regionHeight) }
    val offsetX = 500
    val offsetY = full.height / 2
    val random = Random(42)
    repeat(10) {
      // Samples stay away from the edges to avoid sub-pixel boundary differences.
      val x = 10 + random.nextInt(480)
      val y = 10 + random.nextInt(regionHeight - 20)
      val a = region.getPixel(x, y)
      val b = full.getPixel(offsetX + x, offsetY + y)
      assertTrue("red differs at ($x,$y)", abs(Color.red(a) - Color.red(b)) <= 16)
      assertTrue("green differs at ($x,$y)", abs(Color.green(a) - Color.green(b)) <= 16)
      assertTrue("blue differs at ($x,$y)", abs(Color.blue(a) - Color.blue(b)) <= 16)
    }
  }

  @Test
  fun passwordProtectedDetected() {
    val file = File(context.cacheDir, "encrypted-${System.nanoTime()}.pdf")
    InstrumentationRegistry
      .getInstrumentation()
      .context.assets
      .open("library/encrypted.pdf")
      .use { input -> file.outputStream().use { input.copyTo(it) } }
    assertEquals(PdfOpenResult.PasswordProtected, runBlocking { opener.open(file) })
  }

  @Test
  fun corruptFileUnreadable() {
    val file = File(context.cacheDir, "corrupt-${System.nanoTime()}.pdf")
    val junk = ByteArray(2048).also { Random(7).nextBytes(it) }
    file.writeBytes("%PDF-1.4\n".toByteArray() + junk)
    assertEquals(PdfOpenResult.Unreadable, runBlocking { opener.open(file) })
  }

  @Test
  fun concurrentRendersAreSerialized() {
    val doc = openDoc(TestPdfs.uniform(context, 4))
    val bitmaps =
      runBlocking {
        List(20) { i -> async { doc.renderPage(i % 4, 300) } }.awaitAll()
      }
    assertEquals(20, bitmaps.size)
    assertTrue(bitmaps.all { it.width == 300 })
  }

  @Test
  fun closeIsIdempotent() {
    val doc = openDoc(TestPdfs.uniform(context, 1))
    doc.close()
    doc.close()
  }
}
