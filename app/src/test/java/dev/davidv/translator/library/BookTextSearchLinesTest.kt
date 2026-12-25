package dev.davidv.translator.library

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.reader.BookSearch
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.FakeBookEngine
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.RawBlock
import dev.davidv.translator.library.text.RawLine
import dev.davidv.translator.library.text.RawPageLayout
import dev.davidv.translator.library.text.TextLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The in-book search reads the text the pane shows: a page read by OCR or by the Ottoman
 * recognizer is searched in that reading, and only a page with no stored text falls back to the
 * PDF's own text layer.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BookTextSearchLinesTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var services: BookTextServices
  private val engine = FakeBookEngine()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private class FakeHandle : PdfDocumentHandle {
    override val pageCount = PAGES
    override val pageSizes = List(PAGES) { PdfPageSize(595f, 842f) }

    override suspend fun renderPage(
      pageIndex: Int,
      widthPx: Int,
    ): Bitmap = Bitmap.createBitmap(widthPx, widthPx, Bitmap.Config.ARGB_8888)

    override suspend fun renderRegion(
      pageIndex: Int,
      region: PageRegion,
      outWidthPx: Int,
      outHeightPx: Int,
    ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

    override fun close() = Unit
  }

  @Before
  fun setUp() {
    val booksDir = folder.newFolder("books")
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val opener =
      object : PdfOpener {
        override suspend fun open(file: File): PdfOpenResult = PdfOpenResult.Opened(FakeHandle())
      }
    val library = LibraryRepository(booksDir, db, opener)
    services =
      BookTextServices(
        library = library,
        engine = engine,
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { null },
        catalogLanguages = { setOf("tr") },
        scope = scope,
      )
    runBlocking {
      File(booksDir, "b.pdf").writeText("%PDF-1.4\n%%EOF")
      db.bookDao().insert(BookEntity("b", "Kitap", "b.pdf", "sha-b", 1, PAGES, 0, null, null))
    }
    engine.layouts[0] = layout(0, "Katmandaki metin.")
    // A scanned page: no text layer, read by OCR in the reader.
    engine.layouts[1] = RawPageLayout(1, 595f, 842f, imageCoverage = 1f, imagePxPerPt = 2f, blocks = emptyList())
    // A page whose layer the Ottoman gate rejected: the pane shows the recognizer's reading.
    engine.layouts[2] = layout(2, "bozuk katman")
    runBlocking {
      store(1, "Taranmış sayfada kütüphane geçiyor.")
      store(2, "Doğru okunan satır.")
    }
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
  }

  @Test
  fun storedPaneTextComesFirstAndOnlyUnreadPagesUseTheLayer() =
    runBlocking {
      val lines = services.pageLines("b", listOf(0, 1, 2))

      assertEquals(listOf(listOf("Katmandaki metin."), listOf("Taranmış sayfada kütüphane geçiyor."), listOf("Doğru okunan satır.")), lines)
      assertEquals(listOf(0), engine.layoutCalls.flatten())
    }

  @Test
  fun aWordOnARecognizedScanIsFound() =
    runBlocking {
      val result = BookSearch(PAGES) { services.pageLines("b", it) }.search("kutuphane").last()

      assertEquals(listOf(1), result.hits.map { it.page })
      assertEquals(0, result.skipped)
    }

  private suspend fun store(
    page: Int,
    text: String,
  ) {
    val line = TextLine(text, PdfRect(72f, 100f, 400f, 112f), 10f, 110f, 0, emptyList(), emptyList())
    val json = Json.encodeToString(PageText.serializer(), PageText(page, PageOrigin.OCR, listOf(line), emptyList()))
    db.pageTextDao().upsert(PageTextEntity("b", page, PageOrigin.OCR.name, json, "ocr-test"))
  }

  private fun layout(
    page: Int,
    text: String,
  ) = RawPageLayout(
    page,
    595f,
    842f,
    imageCoverage = 0f,
    imagePxPerPt = 0f,
    blocks =
      listOf(
        RawBlock(
          listOf(
            RawLine(
              text = text,
              x0 = 72f,
              y0 = 100f,
              x1 = 72f + text.length * 6f,
              y1 = 112f,
              fontSize = 10f,
              baseline = 110f,
              charX0 = List(text.length) { 72f + it * 6f },
              charX1 = List(text.length) { 72f + (it + 1) * 6f },
            ),
          ),
        ),
      ),
  )

  private companion object {
    const val PAGES = 3
  }
}
