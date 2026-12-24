package dev.davidv.translator.library.text

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.roundToInt

/**
 * A scanned page of a book stored as Ottoman Turkish ("ota") is read by OCR with the Arabic
 * recognizer, because the catalog has no Ottoman OCR pack; a missing OCR engine is reported as
 * the Arabic OCR pack.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OttomanPageOcrTest {
  private lateinit var db: OkumaHaneDatabase
  private val engine = FakeBookEngine()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    runBlocking { db.bookDao().insert(BookEntity(BOOK, "Kitap", "$BOOK.pdf", "sha", 1, PAGES, 0, null, null)) }
    for (i in 0 until PAGES) {
      engine.layouts[i] = RawPageLayout(i, A4.widthPt, A4.heightPt, 0.9f, 300f / 72f, listOf(RawBlock(emptyList())))
    }
    engine.ocrResult = {
      listOf(
        OcrTextLine("دولت عثمانیه هر نه صورتله اولور ایسه اولسون هیچ بر وقتده", 200f, 800f, 1400f, 850f, 0.95f),
        OcrTextLine("تفریقی قابل اولمیان ممالک و اقطاع حاضره", 200f, 870f, 1450f, 920f, 0.94f),
      )
    }
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
  }

  private fun source() =
    PageTextSource(
      bookId = BOOK,
      bookFile = File("$BOOK.pdf"),
      rendererSizes = List(PAGES) { A4 },
      engine = engine,
      dao = db.pageTextDao(),
      queue = HeavyWorkQueue(),
      render = { page, width ->
        engine.ocrPage = page
        Bitmap.createBitmap(width, (width * A4.heightPt / A4.widthPt).roundToInt(), Bitmap.Config.ARGB_8888)
      },
      ocrModels = { null },
      scope = scope,
    )

  private fun pageText(
    source: PageTextSource,
    page: Int,
  ): PageText = runBlocking { source.pageText(page, AppLanguages.OTTOMAN, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }

  @Test
  fun uncachedPageOfAnOttomanBookIsReadWithTheArabicRecognizer() {
    val text = pageText(source(), 1)

    assertEquals(PageOrigin.OCR, text.origin)
    assertTrue(text.lines.isNotEmpty())
    assertEquals(listOf<Pair<String?, OcrModelPaths?>>("ar" to null), engine.ocrCalls)
  }

  @Test
  fun missingOcrEngineOfAnOttomanBookAsksForTheArabicOcrPack() {
    engine.ocrReady = false
    try {
      pageText(source(), 1)
      fail("a scanned page without an OCR engine must report the missing OCR pack")
    } catch (e: MissingPackException) {
      assertEquals(MissingPackKind.OCR, e.kind)
      assertEquals("ar", e.sourceLanguage)
    }
    assertNull(engine.ocrCalls.firstOrNull())
  }

  @Test
  fun ocrLanguageMapsOnlyOttoman() {
    assertEquals("ar", AppLanguages.ocrLanguage("ota"))
    assertEquals("ar", AppLanguages.ocrLanguage("OTA"))
    assertEquals("fa", AppLanguages.ocrLanguage("fa"))
    assertEquals("tr", AppLanguages.ocrLanguage("tr"))
    assertNull(AppLanguages.ocrLanguage(null))
  }

  private companion object {
    const val BOOK = "ota-scan"
    const val PAGES = 5
    val A4 = PdfPageSize(595f, 842f)
  }
}
