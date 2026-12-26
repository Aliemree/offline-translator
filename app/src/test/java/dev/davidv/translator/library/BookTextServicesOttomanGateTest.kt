package dev.davidv.translator.library

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.LexiconOpener
import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.library.ottoman.OtaSentences
import dev.davidv.translator.library.ottoman.OttomanLexicon
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.scan.testing.FakeCancelToken
import dev.davidv.translator.library.text.FakeBookEngine
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.RawBlock
import dev.davidv.translator.library.text.RawLine
import dev.davidv.translator.library.text.RawPageLayout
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.CancelToken
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.OtaSentence
import uniffi.bindings.QuoteKind
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.util.Collections

/**
 * [BookTextServices] gives the Ottoman text gate the hit rate of the app's lexicon: a text layer of
 * valid Arabic letters that form words the installed lexicon pack does not know is rejected and
 * read by the recognizer; without a pack the same layer passes on its letters alone.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BookTextServicesOttomanGateTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var library: LibraryRepository
  private val engine = FakeBookEngine()
  private val recognizer = FakeRecognizer()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @Volatile private var lexiconState = LexiconState.INSTALLED

  // A lexicon that knows one word in ten, below the gate's minimum share.
  private val lexicon = OttomanLexicon(File("unused"), LexiconOpener { StubSentences(hit = 0.1f) to lexiconState })

  @Before
  fun setUp() {
    val booksDir = folder.newFolder("books")
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val opener =
      object : PdfOpener {
        override suspend fun open(file: File): PdfOpenResult = PdfOpenResult.Opened(FakeHandle())
      }
    library = LibraryRepository(booksDir, db, opener)
    runBlocking {
      File(booksDir, "b.pdf").writeText("%PDF-1.4\n%%EOF")
      db.bookDao().insert(BookEntity("b", "Kitap", "b.pdf", "sha-b", 1, 1, 0, null, null))
    }
    engine.layouts[0] = scrambledLayer()
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
  }

  @Test
  fun aLayerTheInstalledLexiconDoesNotKnowIsReadByTheRecognizer() {
    val page = pageText(services(lexicon))

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, recognizer.calls.size)
    assertEquals(false, page.gate!!.passed)
    assertEquals(0.1f, page.gate!!.lexiconHit!!, 1e-6f)
  }

  @Test
  fun withoutALexiconPackTheLayerPassesOnItsLetters() {
    lexiconState = LexiconState.MISSING

    val page = pageText(services(lexicon))

    assertEquals(PageOrigin.TEXT, page.origin)
    assertTrue(recognizer.calls.isEmpty())
    assertTrue(page.gate!!.passed)
    assertNull(page.gate!!.lexiconHit)
  }

  @Test
  fun withoutALexiconTheLayerPassesOnItsLetters() {
    val page = pageText(services(null))

    assertEquals(PageOrigin.TEXT, page.origin)
    assertTrue(recognizer.calls.isEmpty())
    assertTrue(page.gate!!.passed)
    assertNull(page.gate!!.lexiconHit)
  }

  private fun services(lexicon: OttomanLexicon?) =
    BookTextServices(
      library = library,
      engine = engine,
      pageTextDao = db.pageTextDao(),
      bookSettingsDao = db.bookSettingsDao(),
      segmentTranslationDao = db.segmentTranslationDao(),
      ocrModels = { null },
      catalogLanguages = { setOf("en", "tr") },
      scope = scope,
      ottomanRecognizer = recognizer,
      ottomanImageDir = folder.newFolder("ota"),
      newCancelToken = { FakeCancelToken() },
      ottomanLexicon = lexicon,
    )

  private fun pageText(services: BookTextServices): PageText =
    runBlocking { services.pageTextSource("b").pageText(0, AppLanguages.OTTOMAN, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }

  // Valid Arabic letters in words of several letters, with no image under them: the letters alone pass the gate.
  private fun scrambledLayer(): RawPageLayout {
    val texts =
      listOf(
        "دولت عثمانیه هر نه صورتله اولور ایسه اولسون",
        "هیچ بر وقتده تفریقی قابل اولمیان ممالک",
        "و اقطاع حاضره سی ایله بر کل اولوب",
      )
    val lines =
      texts.mapIndexed { i, text ->
        val y = 200f + i * 14f
        RawLine(
          text = text,
          x0 = 72f,
          y0 = y,
          x1 = 72f + text.length * 6f,
          y1 = y + 12f,
          fontSize = 10f,
          baseline = y + 10f,
          charX0 = List(text.length) { 72f + it * 6f },
          charX1 = List(text.length) { 72f + (it + 1) * 6f },
        )
      }
    return RawPageLayout(0, 595f, 842f, imageCoverage = 0f, imagePxPerPt = 300f / 72f, blocks = listOf(RawBlock(lines)))
  }

  private class FakeHandle : PdfDocumentHandle {
    override val pageCount = 1
    override val pageSizes = listOf(PdfPageSize(595f, 842f))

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

  /** Reads every page as one Ottoman word. */
  private class FakeRecognizer : PageRecognizer {
    val calls: MutableList<ProcessedPage> = Collections.synchronizedList(mutableListOf())

    override val id: String = "ottoman-print"
    override val version: String = "arabic-v5:1"

    override fun availability(): Availability = Availability.Ready

    override suspend fun recognize(
      page: ProcessedPage,
      cancel: CancelToken,
    ): RecognizedPage {
      calls += page
      val w = page.width.toFloat()
      val left = 0.3f * w
      val right = 0.9f * w
      val quad = DocumentQuad(DocumentPoint(left, 100f), DocumentPoint(right, 100f), DocumentPoint(right, 160f), DocumentPoint(left, 160f))
      val line = RecognizedLine(listOf(RecognizedWord("دولت", quad, 0.95f, WordLevel.OK)), TextDirection.RTL, "Arab", 0.95f, quad)
      return RecognizedPage(id, version, page.width.toUInt(), page.height.toUInt(), listOf(line))
    }
  }

  /** An engine that reads nothing and knows [hit] of every page's words. */
  private class StubSentences(
    private val hit: Float,
  ) : OtaSentences {
    override fun sentence(
      text: String,
      ocr: List<OcrWordSpan>,
      overrides: List<TokenOverride>,
      quoteOff: Boolean,
    ): OtaSentence = OtaSentence(emptyList(), "", emptyList(), "", emptyList(), emptyList(), QuoteKind.NONE)

    override fun setUserLexicon(entries: List<UserLexEntry>) = Unit

    override val lexiconVersion: String = ""

    override fun hitRate(words: List<String>): Float = hit
  }
}
