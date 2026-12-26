package dev.davidv.translator.library

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.text.FakeBookEngine
import dev.davidv.translator.library.text.RawBlock
import dev.davidv.translator.library.text.RawLine
import dev.davidv.translator.library.text.RawPageLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.io.File

/**
 * [BookTextServices.bookLanguage] samples the book from the page the reader opens at: the stored
 * reading position is the first page read (with the pages around it, read together), and a book
 * never opened starts at its first page.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BookTextServicesLanguageTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var library: LibraryRepository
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
    library = LibraryRepository(booksDir, db, opener)
    services =
      BookTextServices(
        library = library,
        engine = engine,
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { null },
        catalogLanguages = { setOf("en", "tr") },
        scope = scope,
      )
    runBlocking {
      File(booksDir, "b.pdf").writeText("%PDF-1.4\n%%EOF")
      db.bookDao().insert(BookEntity("b", "Kitap", "b.pdf", "sha-b", 1, PAGES, 0, null, null))
    }
    for (page in 0 until PAGES) engine.layouts[page] = layout(page, "The quick brown fox jumps over the lazy dog on page $page.")
    engine.detect = { "en" }
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
  }

  @Test
  fun storedReadingPositionIsTheFirstPageRead() =
    runBlocking {
      library.savePosition("b", 7, 0f)

      services.bookLanguage("b")

      // Layouts are read in a small window around the page asked for.
      val first = engine.layoutCalls.first()
      assertTrue("$first", 7 in first && 0 !in first)
    }

  @Test
  fun bookNeverOpenedIsReadFromItsFirstPage() =
    runBlocking {
      services.bookLanguage("b")

      assertEquals(0, engine.layoutCalls.first().first())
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
    const val PAGES = 12
  }
}
