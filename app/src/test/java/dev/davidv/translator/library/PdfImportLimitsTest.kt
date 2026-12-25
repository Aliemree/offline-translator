package dev.davidv.translator.library

import android.graphics.Bitmap
import androidx.compose.ui.unit.Constraints
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.cappedBitmapSize
import dev.davidv.translator.library.pdf.sanitizedPageSize
import dev.davidv.translator.library.reader.FitMode
import dev.davidv.translator.library.reader.fitWidthPx
import dev.davidv.translator.library.reader.maxZoomFor
import dev.davidv.translator.library.reader.pageHeightPx
import dev.davidv.translator.library.ui.messageFor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.InputStream
import kotlin.math.roundToInt

private class CountHandle(
  override val pageCount: Int,
) : PdfDocumentHandle {
  override val pageSizes = List(pageCount) { PdfPageSize(595f, 842f) }

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

  override fun close() = Unit
}

/** A PDF header followed by [length] - 5 zero bytes, produced without holding them in memory. */
private class SizedPdfStream(
  private val length: Long,
) : InputStream() {
  private var position = 0L
  private val head = "%PDF-".toByteArray()

  override fun read(): Int {
    if (position >= length) return -1
    val b = if (position < head.size) head[position.toInt()].toInt() else 0
    position++
    return b
  }

  override fun read(
    b: ByteArray,
    off: Int,
    len: Int,
  ): Int {
    if (position >= length) return -1
    val n = minOf(len.toLong(), length - position).toInt()
    for (i in 0 until n) b[off + i] = if (position + i < head.size) head[(position + i).toInt()] else 0
    position += n
    return n
  }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PdfImportLimitsTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private var pages = 3
  private lateinit var repo: LibraryRepository

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = LibraryRepository(folder.newFolder("books"), db, PdfOpener { PdfOpenResult.Opened(CountHandle(pages)) })
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun declaredSizeOverLimitIsRefusedBeforeCopying() =
    runBlocking {
      var opened = false
      val result =
        repo.import({
          opened = true
          SizedPdfStream(10)
        }, "big.pdf", MAX_IMPORT_BYTES + 1, "x")

      assertEquals(ImportResult.TooLarge, result)
      assertTrue("the stream is never opened", !opened)
      assertEquals(R.string.library_error_too_large, messageFor(result))
    }

  @Test
  fun streamGrowingPastLimitIsRefusedAndLeavesNoFile() =
    runBlocking {
      val booksDir = folder.newFolder("small")
      val small = LibraryRepository(booksDir, db, PdfOpener { PdfOpenResult.Opened(CountHandle(1)) }, importLimitBytes = 64 * 1024L)
      val result = small.import({ SizedPdfStream(64 * 1024L + 1) }, null, null, "x")

      assertEquals(ImportResult.TooLarge, result)
      assertTrue(booksDir.listFiles().orEmpty().isEmpty())
      assertTrue(small.observeBooks().first().isEmpty())
    }

  @Test
  fun bookAtLimitIsImported() =
    runBlocking {
      val small =
        LibraryRepository(folder.newFolder("edge"), db, PdfOpener { PdfOpenResult.Opened(CountHandle(1)) }, importLimitBytes = 64 * 1024L)
      val result = small.import({ SizedPdfStream(64 * 1024L) }, null, null, "x")

      assertTrue(result is ImportResult.Imported)
    }

  @Test
  fun manyPagesImportWithWarning() =
    runBlocking {
      pages = PAGE_WARN_COUNT + 1
      val result = repo.import({ SizedPdfStream(100) }, null, null, "x") as ImportResult.Imported

      assertTrue(result.manyPages)
      assertEquals(R.string.library_warn_many_pages, messageFor(result))
    }

  @Test
  fun ordinaryPageCountHasNoWarning() =
    runBlocking {
      pages = PAGE_WARN_COUNT
      val result = repo.import({ SizedPdfStream(100) }, null, null, "x") as ImportResult.Imported

      assertTrue(!result.manyPages)
      assertEquals(null, messageFor(result))
    }

  @Test
  fun bitmapEdgeIsCappedKeepingAspect() {
    assertEquals(1000 to 2000, cappedBitmapSize(1000, 2000))
    assertEquals(MAX_BITMAP_EDGE to MAX_BITMAP_EDGE / 2, cappedBitmapSize(8192, 4096))
    assertEquals(1 to MAX_BITMAP_EDGE, cappedBitmapSize(1, 100_000))
    assertEquals(MAX_BITMAP_EDGE to 1, cappedBitmapSize(100_000, 3))
  }

  @Test
  fun brokenPageSizesFallBackToA4() {
    assertEquals(PdfPageSize(612f, 792f), sanitizedPageSize(612f, 792f))
    assertEquals(PdfPageSize(595f, 842f), sanitizedPageSize(0f, 792f))
    assertEquals(PdfPageSize(595f, 842f), sanitizedPageSize(Float.NaN, 10f))
    assertEquals(PdfPageSize(595f, 842f), sanitizedPageSize(-5f, 10f))
    assertEquals(PdfPageSize(595f, 842f), sanitizedPageSize(Float.POSITIVE_INFINITY, 10f))
  }

  @Test
  fun extremePageBoxesAreWidenedToTheAspectLimit() {
    assertEquals(PdfPageSize(14400f / MAX_PAGE_ASPECT, 14400f), sanitizedPageSize(3f, 14400f))
    assertEquals(PdfPageSize(14400f, 14400f / MAX_PAGE_ASPECT), sanitizedPageSize(14400f, 3f))
    assertEquals(PdfPageSize(100f, 100f * MAX_PAGE_ASPECT), sanitizedPageSize(100f, 100f * MAX_PAGE_ASPECT))
  }

  @Test
  fun theNarrowestPageFitsComposeConstraintsAtFullZoom() {
    val page = sanitizedPageSize(3f, 14400f)
    // Phone and tablet viewports up to a 2800 px landscape tablet, at the largest zoom.
    for (viewport in listOf(720, 1080, 1600, 2800)) {
      for (mode in FitMode.entries) {
        val fit = fitWidthPx(mode, page, viewport, viewport)
        val width = (fit * maxZoomFor(fit, viewport)).roundToInt()
        val height = pageHeightPx(page, width.toFloat()).roundToInt()
        Constraints.fixed(width, height)
      }
    }
  }

  @Test
  fun aFileOverTheLimitIsTooLargeEvenWithoutSpace() =
    runBlocking {
      // The limit is far beyond the free space of any test machine, so the space check would refuse it first.
      val result = repo.import({ SizedPdfStream(10) }, "big.pdf", Long.MAX_VALUE / 2, "x")
      assertEquals(ImportResult.TooLarge, result)
    }
}
