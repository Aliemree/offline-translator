package dev.davidv.translator.library.translate

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OttomanDetector
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.TextLine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.OtaLabel

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BookLanguageResolverTest {
  private lateinit var db: OkumaHaneDatabase
  private lateinit var dao: BookSettingsDao

  /** Page index to what the page holds; a missing page is empty. */
  private val pages = HashMap<Int, FakePage>()
  private val pageCalls = mutableListOf<Pair<Int, String?>>()

  /** What a page reads as when it is read as Ottoman Turkish (the Ottoman recognizer), by index. */
  private val ottomanReadings = HashMap<Int, String>()
  private val detectCalls = mutableListOf<String>()
  private var onDetect: suspend () -> Unit = {}

  private sealed interface FakePage

  /** A page whose body has [letters] letters and is detected as [language] (null: undetectable). */
  private data class Body(
    val origin: PageOrigin,
    val language: String?,
    val letters: Int,
  ) : FakePage

  private data class Fails(
    val error: Exception,
  ) : FakePage

  /** A text page that holds [text] as its body. */
  private data class Written(
    val text: String,
  ) : FakePage

  /** A scanned page whose short text layer ([text]) was kept because no OCR engine is installed. */
  private data class ScanWithoutOcr(
    val text: String,
  ) : FakePage

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    dao = db.bookSettingsDao()
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun insertBook(pageCount: Int) {
    db.bookDao().insert(BookEntity(BOOK, "Title", "$BOOK.pdf", "sha-$BOOK", 1024, pageCount, 0, null, null))
  }

  private fun text(
    index: Int,
    language: String?,
    letters: Int = 200,
  ) {
    pages[index] = Body(PageOrigin.TEXT, language, letters)
  }

  private fun ocr(
    index: Int,
    language: String?,
    letters: Int = 200,
  ) {
    pages[index] = Body(PageOrigin.OCR, language, letters)
  }

  private fun line(text: String) = TextLine(text, PdfRect(0f, 0f, 1f, 1f), 10f, 1f, 0, emptyList(), emptyList())

  private fun resolver(
    detect: (suspend (String) -> String?)? = null,
    catalog: Set<String> = CATALOG,
  ) = BookLanguageResolver(
    dao = dao,
    pageText = { index, language ->
      pageCalls += index to language
      val ottoman = ottomanReadings[index]?.takeIf { language == AppLanguages.OTTOMAN }
      when (val page = if (ottoman != null) Written(ottoman) else pages[index]) {
        null -> PageText(index, PageOrigin.EMPTY, emptyList(), emptyList())
        is Fails -> throw page.error
        is Written -> PageText(index, PageOrigin.TEXT, listOf(line(page.text)), emptyList())
        is ScanWithoutOcr -> PageText(index, PageOrigin.TEXT, listOf(line(page.text)), emptyList(), ocrRecommended = true)
        is Body -> {
          // The language travels in a tag that the fake detector reads; its two letters are
          // added to the page's letters.
          val tag = page.language ?: "?"
          val half = page.letters / 2
          val lines = listOf(line("<$tag> " + "a".repeat(half)), line("b".repeat(page.letters - half)))
          PageText(index, page.origin, lines, listOf(line("Running head with letters")))
        }
      }
    },
    detect = { text ->
      detectCalls += text
      onDetect()
      if (detect != null) {
        detect(text)
      } else {
        text.substringAfter('<').substringBefore('>').takeIf { it != "?" }
      }
    },
    catalog = { catalog },
  )

  /**
   * CLD2 reads every Arabic-script page as Persian; the wrapped rule detector names Ottoman and
   * Persian pages by their cues and leaves any other page undecided.
   */
  private val ottomanAwareDetect: suspend (String) -> String? =
    OttomanDetector { text ->
      when {
        text.contains(OTTOMAN_CUE) -> OtaLabel.OTTOMAN
        text.contains(PERSIAN_CUE) -> OtaLabel.PERSIAN
        else -> OtaLabel.UNDECIDED
      }
    }.wrap { "fa" }

  @Test
  fun majorityOfSampledTextPages() =
    runTest {
      insertBook(15)
      for (i in 0 until 15) text(i, "tr")
      text(1, "en")
      text(3, "en")
      text(5, null)

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 15))
      assertEquals(15, detectCalls.size)
      assertEquals(BookSettingsEntity(BOOK, "tr", false, null), dao.get(BOOK))
    }

  @Test
  fun englishBookTranslates() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "en")

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 20))
      assertEquals(BookSettingsEntity(BOOK, "en", true, null), dao.get(BOOK))
    }

  @Test
  fun detectedRegionTagIsReducedToPrimarySubtag() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "tr-TR")

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 20))
    }

  @Test
  fun samplesAtMostFifteenTextPages() =
    runTest {
      insertBook(100)
      // Alternating languages never agree, so sampling runs to its cap.
      for (i in 0 until 100) text(i, if (i % 2 == 0) "tr" else "en")

      resolver().resolve(BOOK, 100)

      // 15 front pages, then the body pages at 1/5, 1/3 and 1/2.
      assertEquals(18, detectCalls.size)
      assertEquals((0 until 15).toList() + listOf(20, 33, 50), pageCalls.map { it.first })
    }

  @Test
  fun stopsEarlyWhenSampledPagesAgree() =
    runTest {
      insertBook(100)
      for (i in 0 until 100) text(i, "tr")

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 100))
      // 8 agreeing front pages, then the 3 body pages.
      assertEquals(8 + 3, detectCalls.size)
    }

  @Test
  fun foreignFrontMatterDoesNotDecideTheBook() =
    runTest {
      insertBook(100)
      for (i in 0 until 100) text(i, if (i < 10) "en" else "tr")

      val language = resolver().resolve(BOOK, 100)

      assertTrue(language == BookLanguage("tr", false) || language == BookLanguage(null, false))
      assertTrue(dao.get(BOOK)?.sourceLanguage != "en")
    }

  @Test
  fun turkishIntroductionDoesNotHideAForeignBody() =
    runTest {
      insertBook(100)
      for (i in 0 until 100) text(i, if (i < 10) "tr" else "he")

      val language = resolver().resolve(BOOK, 100)

      assertTrue(language == BookLanguage("he", true) || language == BookLanguage(null, false))
      assertTrue(dao.get(BOOK)?.sourceLanguage != "tr")
    }

  @Test
  fun catalogScriptVariantIsKept() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "zh-Hant")

      assertEquals(BookLanguage("zh_hant", true), resolver().resolve(BOOK, 20))
      assertEquals("zh_hant", dao.get(BOOK)?.sourceLanguage)
    }

  @Test
  fun catalogCodesAreUsedAsTheyAre() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "zh_hant")

      assertEquals(BookLanguage("zh_hant", true), resolver().resolve(BOOK, 20))
    }

  @Test
  fun retiredHebrewCodeIsRenamed() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "iw")

      assertEquals(BookLanguage("he", true), resolver().resolve(BOOK, 20))
    }

  @Test
  fun brazilianPortugueseIsPortuguese() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "pt-BR")

      assertEquals(BookLanguage("pt", true), resolver().resolve(BOOK, 20))
    }

  @Test
  fun languageOutsideTheCatalogIsUnknown() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "xx")

      assertEquals(BookLanguage(null, false), resolver().resolve(BOOK, 20))
      assertNull(dao.get(BOOK))
    }

  @Test
  fun turkishReadAsAzerbaijaniIsTurkish() =
    runTest {
      insertBook(15)
      for (i in 0 until 15) text(i, if (i % 3 == 0) "tr" else "az")

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 15))
    }

  @Test
  fun azerbaijaniBookTranslates() =
    runTest {
      insertBook(15)
      for (i in 0 until 15) text(i, "az")

      assertEquals(BookLanguage("az", true), resolver().resolve(BOOK, 15))
    }

  @Test
  fun choiceDuringSamplingIsKept() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "en")
      val resolver = resolver()
      var chosen = false
      onDetect = {
        if (!chosen) {
          chosen = true
          resolver.setChoice(BOOK, "de", true)
        }
      }

      assertEquals(BookLanguage("de", true), resolver.resolve(BOOK, 20))
      assertEquals("de", dao.get(BOOK)?.sourceLanguage)
    }

  @Test
  fun emptyBookIsUnknown() =
    runTest {
      insertBook(0)

      assertEquals(BookLanguage(null, false), resolver().resolve(BOOK, 0))
      assertTrue(pageCalls.isEmpty())
    }

  @Test
  fun singleShortPageIsReturnedButNotStored() =
    runTest {
      insertBook(1)
      text(0, "en")

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 1))
      assertNull(dao.get(BOOK))
    }

  @Test
  fun singleLongPageIsStored() =
    runTest {
      insertBook(1)
      text(0, "en", letters = 400)

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 1))
      assertEquals("en", dao.get(BOOK)?.sourceLanguage)
    }

  @Test
  fun twoPagesAreStored() =
    runTest {
      insertBook(2)
      text(0, "en")
      text(1, "en")

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 2))
      assertEquals("en", dao.get(BOOK)?.sourceLanguage)
    }

  @Test
  fun shortPagesSkipped() =
    runTest {
      insertBook(13)
      for (i in 0 until 10) text(i, "en", letters = 40)
      for (i in 10 until 13) text(i, "tr", letters = 60)

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 13))
      assertEquals(3, detectCalls.size)
    }

  @Test
  fun textPagesAreSampledOnlyWithinTheFirstFortyPages() =
    runTest {
      insertBook(100)
      for (i in 40 until 100) text(i, "en")
      text(45, "de")

      resolver().resolve(BOOK, 100)

      // The first 40 pages hold no text, so only the fixed fallback pages are read beyond them.
      assertEquals((0 until 40).toList() + listOf(50), pageCalls.map { it.first }.distinct().sorted())
      // A page is read once, whether the scanned-book probe or the front scan reached it first.
      assertEquals(pageCalls.map { it.first }.distinct(), pageCalls.map { it.first })
    }

  @Test
  fun longPagesWeighMoreThanShortOnes() =
    runTest {
      insertBook(15)
      for (i in 0 until 9) text(i, "tr", letters = 300)
      for (i in 9 until 15) text(i, "en", letters = 60)

      // 9 of 15 pages is no clear majority by count; by letters Turkish holds 88 %.
      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 15))
    }

  @Test
  fun noClearMajorityIsUnknown() =
    runTest {
      insertBook(15)
      for (i in 0 until 15) text(i, if (i % 2 == 0) "he" else "en")

      assertEquals(BookLanguage(null, false), resolver().resolve(BOOK, 15))
      assertNull(dao.get(BOOK))
    }

  @Test
  fun storedChoiceWins() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, "tr")
      val resolver = resolver()
      resolver.setChoice(BOOK, "de", true)

      assertEquals(BookLanguage("de", true), resolver.resolve(BOOK, 20))
      assertTrue(detectCalls.isEmpty())
      assertTrue(pageCalls.isEmpty())
    }

  @Test
  fun turkishIsNeverTranslated() =
    runTest {
      insertBook(20)
      val resolver = resolver()
      resolver.setChoice(BOOK, "TR", true)

      assertEquals(BookLanguage("tr", false), resolver.resolve(BOOK, 20))
      assertEquals("tr", dao.get(BOOK)?.sourceLanguage)
      assertEquals(false, dao.get(BOOK)?.translate)
    }

  @Test
  fun scannedBookSamplesOcrPages() =
    runTest {
      insertBook(100)
      for (i in 0 until 100) ocr(i, "en")

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 100))
      // The visible page and two body pages need OCR and none has a text layer: they alone vote.
      assertEquals(listOf(0, 33, 50), pageCalls.map { it.first })
      assertTrue(pageCalls.all { it.second == null })
    }

  @Test
  fun scannedBookSamplesTheVisiblePageFirst() =
    runTest {
      insertBook(100)
      for (i in 0 until 100) ocr(i, "en")

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 100, visiblePage = 70))
      assertEquals(listOf(70, 33, 50), pageCalls.map { it.first })
    }

  @Test
  fun scannedPagesBesideATextLayerFallBackToTextSampling() =
    runTest {
      insertBook(100)
      ocr(0, "en")
      for (i in 1 until 100) text(i, "tr")

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 100))
      // A probed page is read once, even when the front scan reaches it again.
      assertEquals(pageCalls.map { it.first }.distinct(), pageCalls.map { it.first })
    }

  @Test
  fun scannedCoverDoesNotStopTextSampling() =
    runTest {
      insertBook(30)
      ocr(0, "en")
      for (i in 1 until 30) text(i, "tr")

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 30))
    }

  @Test
  fun missingOcrOnCoverDoesNotStopTextSampling() =
    runTest {
      insertBook(30)
      pages[0] = Fails(MissingPackException(MissingPackKind.OCR, null))
      for (i in 1 until 30) text(i, "tr")

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 30))
    }

  @Test
  fun scannedBookWithoutOcrPackPropagatesMissingPack() =
    runTest {
      insertBook(100)
      for (i in 0 until 100) pages[i] = Fails(MissingPackException(MissingPackKind.OCR, null))

      try {
        resolver().resolve(BOOK, 100)
        fail("expected MissingPackException")
      } catch (e: MissingPackException) {
        assertEquals(MissingPackKind.OCR, e.kind)
      }
      assertNull(dao.get(BOOK))
    }

  /**
   * A book scanned in the app keeps a short text layer (its title, a page number) when it was
   * saved without OCR. Its pages are read without OCR and no language is found; the pane then
   * asks for the OCR pack rather than for a language the reader cannot judge from the page.
   */
  @Test
  fun scannedBookWithOnlyShortTextLayersAsksForTheOcrPack() =
    runTest {
      insertBook(40)
      for (i in 0 until 40) pages[i] = ScanWithoutOcr("<?> 12")

      try {
        resolver().resolve(BOOK, 40)
        fail("expected MissingPackException")
      } catch (e: MissingPackException) {
        assertEquals(MissingPackKind.OCR, e.kind)
      }
      assertNull(dao.get(BOOK))
    }

  @Test
  fun aDetectedLanguageWinsOverPagesThatRecommendOcr() =
    runTest {
      insertBook(30)
      pages[0] = ScanWithoutOcr("<?> Kapak")
      for (i in 1 until 30) text(i, "tr")

      assertEquals(BookLanguage("tr", false), resolver().resolve(BOOK, 30))
    }

  @Test
  fun scannedBookWhoseOcrFailsStopsAfterTheFrontScan() =
    runTest {
      insertBook(100)
      for (i in 0 until 100) pages[i] = Fails(PageExtractionException("OCR failed", reason = FailureReason.OCR_FAILED))

      assertEquals(BookLanguage(null, false), resolver().resolve(BOOK, 100))
      // Pages that needed OCR mark the book as scanned even when OCR could not read them.
      assertEquals(listOf(0, 33, 50), pageCalls.map { it.first })
      assertNull(dao.get(BOOK))
    }

  @Test
  fun unreadablePageIsSkipped() =
    runTest {
      insertBook(20)
      pages[0] = Fails(PageExtractionException("broken"))
      for (i in 1 until 20) text(i, "en")

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 20))
    }

  @Test
  fun undetectableBookNotStored() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) text(i, null)

      assertEquals(BookLanguage(null, false), resolver().resolve(BOOK, 20))
      assertNull(dao.get(BOOK))
    }

  @Test
  fun detectionKeepsExistingSettings() =
    runTest {
      insertBook(20)
      dao.upsert(BookSettingsEntity(BOOK, null, false, "DUAL", voiceName = "v", speechSpeed = 1.5f))
      for (i in 0 until 20) text(i, "en")

      assertEquals(BookLanguage("en", true), resolver().resolve(BOOK, 20))
      assertEquals(BookSettingsEntity(BOOK, "en", true, "DUAL", voiceName = "v", speechSpeed = 1.5f), dao.get(BOOK))
    }

  @Test
  fun setChoiceKeepsViewMode() =
    runTest {
      insertBook(20)
      dao.upsert(BookSettingsEntity(BOOK, "en", true, "DUAL", voiceName = "v", speechSpeed = 1.25f, readMode = "ORIGINAL"))

      resolver().setChoice(BOOK, "tr", false)

      assertEquals(
        BookSettingsEntity(BOOK, "tr", false, "DUAL", voiceName = "v", speechSpeed = 1.25f, readMode = "ORIGINAL"),
        dao.get(BOOK),
      )
    }

  @Test
  fun ottomanBookResolvesToOta() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) pages[i] = Written(OTTOMAN_PAGE)

      val language = resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).resolve(BOOK, 20)

      // Ottoman Turkish is read through its layers, never sent to a translator.
      assertEquals(BookLanguage(AppLanguages.OTTOMAN, false), language)
      assertEquals(BookSettingsEntity(BOOK, "ota", false, null), dao.get(BOOK))
    }

  @Test
  fun undecidedPagesAreNotStoredAsPersian() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) pages[i] = Written(UNDECIDED_PAGE)

      assertEquals(BookLanguage(null, false), resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).resolve(BOOK, 20))
      assertNull(dao.get(BOOK))
    }

  @Test
  fun ottomanBookOfMostlyUndecidedPagesResolvesToOta() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) pages[i] = Written(if (i % 5 == 0) OTTOMAN_PAGE else UNDECIDED_PAGE)

      assertEquals(BookLanguage(AppLanguages.OTTOMAN, false), resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).resolve(BOOK, 20))
      assertEquals("ota", dao.get(BOOK)?.sourceLanguage)
    }

  @Test
  fun oneOttomanPageIsReturnedButNotStored() =
    runTest {
      insertBook(20)
      // A long page of a Persian book that the rules label Ottoman; every other page is undecided.
      val longOttomanPage = List(5) { OTTOMAN_PAGE }.joinToString(" ")
      assertTrue(longOttomanPage.count(Char::isLetter) >= BookLanguageResolver.MIN_STORED_LETTERS)
      pages[0] = Written(longOttomanPage)
      for (i in 1 until 20) pages[i] = Written(UNDECIDED_PAGE)

      assertEquals(BookLanguage(AppLanguages.OTTOMAN, false), resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).resolve(BOOK, 20))
      assertNull(dao.get(BOOK))
    }

  @Test
  fun persianBookStaysPersian() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) pages[i] = Written(PERSIAN_PAGE)

      assertEquals(BookLanguage("fa", true), resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).resolve(BOOK, 20))
    }

  @Test
  fun storedChoiceBeatsOttomanDetection() =
    runTest {
      insertBook(20)
      for (i in 0 until 20) pages[i] = Written(OTTOMAN_PAGE)
      // Detection alone names these pages Ottoman.
      assertEquals(AppLanguages.OTTOMAN, ottomanAwareDetect(OTTOMAN_PAGE))
      val resolver = resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL)
      resolver.setChoice(BOOK, "fa", true)

      assertEquals(BookLanguage("fa", true), resolver.resolve(BOOK, 20))
      assertTrue(detectCalls.isEmpty())
      assertEquals("fa", dao.get(BOOK)?.sourceLanguage)
    }

  @Test
  fun setChoiceAcceptsOta() =
    runTest {
      insertBook(20)
      val resolver = resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL)
      resolver.setChoice(BOOK, "ota", true)

      assertEquals(BookLanguage(AppLanguages.OTTOMAN, false), resolver.resolve(BOOK, 20))
      assertEquals(BookSettingsEntity(BOOK, "ota", false, null), dao.get(BOOK))
    }

  @Test
  fun storedOttomanTranslationIsReadAsLayers() =
    runTest {
      insertBook(20)
      dao.upsert(BookSettingsEntity(BOOK, "ota", true, null))

      assertEquals(BookLanguage(AppLanguages.OTTOMAN, false), resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).resolve(BOOK, 20))
    }

  @Test
  fun probeReadsAnUndecidedScannedPageAsOttoman() =
    runTest {
      insertBook(20)
      // A newspaper page that general OCR cannot read well; the Ottoman recognizer can.
      ocr(7, null)
      ottomanReadings[7] = OTTOMAN_PAGE

      assertEquals(AppLanguages.OTTOMAN, resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).probePage(7))
      assertEquals(listOf(7 to null, 7 to AppLanguages.OTTOMAN), pageCalls)
      // A probe only suggests: nothing is stored.
      assertNull(dao.get(BOOK))
    }

  @Test
  fun probeReadsABrokenArabicScriptLayerAgainAsOttoman() =
    runTest {
      insertBook(20)
      // An embedded OCR layer that reads as undecided Arabic script, over an Ottoman page.
      pages[3] = Written(UNDECIDED_PAGE)
      ottomanReadings[3] = OTTOMAN_PAGE

      assertEquals(AppLanguages.OTTOMAN, resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).probePage(3))
    }

  @Test
  fun probeNamesALatinPageWithoutReadingItAsOttoman() =
    runTest {
      insertBook(20)
      text(4, "en")

      assertEquals("en", resolver(catalog = CATALOG + AppLanguages.ALL).probePage(4))
      assertEquals(listOf(4 to null), pageCalls)
    }

  @Test
  fun probeOfAnEmptyPageNamesNothing() =
    runTest {
      insertBook(20)

      assertNull(resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).probePage(5))
      assertEquals(listOf(5 to null), pageCalls)
    }

  @Test
  fun probeKeepsAPersianPage() =
    runTest {
      insertBook(20)
      pages[6] = Written(PERSIAN_PAGE)
      ottomanReadings[6] = PERSIAN_PAGE

      assertEquals("fa", resolver(ottomanAwareDetect, CATALOG + AppLanguages.ALL).probePage(6))
    }

  private companion object {
    const val BOOK = "A"
    val CATALOG = setOf("tr", "az", "en", "de", "he", "pt", "zh", "zh_hant", "fa", "ar", "ur")

    const val OTTOMAN_CUE = "ایسه"
    const val PERSIAN_CUE = "منت"

    // Opening words of the Kanun-ı Esasi (1876), public domain.
    const val OTTOMAN_PAGE = "دولت عثمانیه هر نه صورتله اولور ایسه اولسون هیچ بر وقتده تفریقی قابل اولمیان ممالک"

    // Opening of the Fatiha, public domain: Arabic script that the test rules leave undecided.
    const val UNDECIDED_PAGE = "بسم الله الرحمن الرحيم الحمد لله رب العالمين الرحمن الرحيم مالك يوم الدين اياك نعبد واياك نستعين"

    // Opening of the Gulistan preface (Saadi), public domain.
    const val PERSIAN_PAGE = "منت خدای را عز و جل که طاعتش موجب قربت است و به شکر اندرش مزید نعمت هر نفسی که فرو می رود"
  }
}
