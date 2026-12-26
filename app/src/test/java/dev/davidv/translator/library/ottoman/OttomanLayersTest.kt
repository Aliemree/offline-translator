package dev.davidv.translator.library.ottoman

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.OtaFixEntity
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segmenter
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.translate.TranslatedSegment
import dev.davidv.translator.library.translate.TranslationStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.OtaLayerKind
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.OtaToken
import uniffi.bindings.QuoteKind
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry
import uniffi.bindings.WordLevel
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** A fake engine: each word reads as its length in letters; it counts its calls. */
private class FakeSentences(
  override var lexiconVersion: String = "v1",
) : OtaSentences {
  var calls = 0
  var lastOverrides: List<TokenOverride> = emptyList()
  var lastQuoteOff = false
  var userEntries: List<UserLexEntry> = emptyList()

  override fun sentence(
    text: String,
    ocr: List<OcrWordSpan>,
    overrides: List<TokenOverride>,
    quoteOff: Boolean,
  ): OtaSentence {
    calls++
    lastOverrides = overrides
    lastQuoteOff = quoteOff
    var start = 0
    val tokens =
      text.split(' ').mapIndexed { i, word ->
        val token =
          OtaToken(i.toUInt(), start.toUInt(), (start + word.length).toUInt(), word, emptyList(), 0u, OtaSource.RULE, OtaLevel.GUESS, WordLevel.OK)
        start += word.length + 1
        token
      }
    val latin =
      tokens.joinToString(" ") { t ->
        overrides.firstOrNull { it.token == t.index && it.layer == OtaLayerKind.LATIN }?.text ?: "w${t.form.length}"
      }
    return OtaSentence(tokens, latin, emptyList(), "modern:$latin", emptyList(), emptyList(), QuoteKind.NONE)
  }

  override fun setUserLexicon(entries: List<UserLexEntry>) {
    userEntries = entries
  }

  override fun hitRate(words: List<String>): Float = 0f
}

/** An engine whose first sentence call waits for [gate], so a test can hold a page mid-reading. */
private class BlockingSentences : OtaSentences {
  private val inner = FakeSentences()
  val entered = CountDownLatch(1)
  val gate = CountDownLatch(1)

  @Volatile var userEntries: List<UserLexEntry> = emptyList()
  private val first = AtomicBoolean(true)

  override val lexiconVersion: String = "v1"

  override fun sentence(
    text: String,
    ocr: List<OcrWordSpan>,
    overrides: List<TokenOverride>,
    quoteOff: Boolean,
  ): OtaSentence {
    if (first.getAndSet(false)) {
      entered.countDown()
      gate.await(5, TimeUnit.SECONDS)
    }
    return synchronized(inner) { inner.sentence(text, ocr, overrides, quoteOff) }
  }

  override fun setUserLexicon(entries: List<UserLexEntry>) {
    userEntries = entries
  }

  override fun hitRate(words: List<String>): Float = 0f
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OttomanLayersTest {
  private lateinit var db: OkumaHaneDatabase
  private lateinit var fixes: OttomanFixes
  private val engine = FakeSentences()
  private var installed: OtaSentences? = engine

  @Before
  fun setUp() =
    runTest {
      db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
      db.bookDao().insert(BookEntity("b1", "K", "b.pdf", "sha", 1, 1, 1, null, null))
      fixes = OttomanFixes(db.otaFixDao(), db.otaUserLexiconDao()) { 1L }
    }

  @After
  fun tearDown() {
    db.close()
  }

  private fun line(text: String): TextLine {
    val x0 = text.indices.map { (text.length - it - 1) * 10f }
    return TextLine(text, PdfRect(0f, 0f, text.length * 10f, 12f), 12f, 10f, 0, x0, x0.map { it + 10f })
  }

  private val page = PageText(0, PageOrigin.OCR, listOf(line("بو کتاب غایت گوزلدر.")), emptyList())
  private val window = listOf(page)
  private val segments = Segmenter.paneSegments(window, 0, Locale.forLanguageTag("ota"), keepSources = true)
  private val views = segments.map { OttomanSegmentView.of(it, window, QuoteKind.NONE) }

  private fun layers() = OttomanLayers({ installed }, fixes, Dispatchers.Unconfined)

  @Test
  fun latinLayerTextForPipeline() =
    runTest {
      val layers = layers()
      val page = layers.sentences("b1", segments, views, window)!!

      assertEquals("w2 w4 w4 w7", page.sentences.single()!!.latin)
      assertFalse(page.lexiconMissing)
      assertEquals(
        listOf(TranslatedSegment("w2 w4 w4 w7", TranslationStatus.TRANSLATED)),
        layers.translated(segments, page, OtaLayer.LATN),
      )
      assertEquals("modern:w2 w4 w4 w7", layers.translated(segments, page, OtaLayer.MODERN).single()!!.text)
    }

  @Test
  fun originalLayerHasNoTranslation() =
    runTest {
      val layers = layers()
      val page = layers.sentences("b1", segments, views, window)!!

      assertEquals(listOf<TranslatedSegment?>(null), layers.translated(segments, page, OtaLayer.ORIG))
    }

  @Test
  fun sentenceWithoutOriginalGetsNoReading() =
    runTest {
      val page = layers().sentences("b1", segments, listOf(null), window)!!

      assertNull(page.sentences.single())
      assertEquals(0, engine.calls)
    }

  @Test
  fun cacheKeyChangesWithFixVersion() =
    runTest {
      val layers = layers()
      layers.sentences("b1", segments, views, window)
      layers.sentences("b1", segments, views, window)
      assertEquals(1, engine.calls)

      val sentence = engine.sentence(segments[0].text, emptyList(), emptyList(), false)
      engine.calls = 0
      fixes.saveReading("b1", segments[0], window, sentence.tokens[1], OtaLayer.LATN, "kitâb", everywhere = false)
      val again = layers.sentences("b1", segments, views, window)!!

      // Read once plain, then again with the user's reading.
      assertEquals(2, engine.calls)
      assertEquals(listOf(TokenOverride(1u, OtaLayerKind.LATIN, "kitâb")), engine.lastOverrides)
      assertEquals("w2 kitâb w4 w7", again.sentences.single()!!.latin)
    }

  @Test
  fun everywhereReadingReachesTheEngine() =
    runTest {
      val layers = layers()
      val sentence = engine.sentence(segments[0].text, emptyList(), emptyList(), false)
      fixes.saveReading("b1", segments[0], window, sentence.tokens[1], OtaLayer.LATN, "kitâb", everywhere = true)

      layers.sentences("b1", segments, views, window)

      assertEquals(listOf(UserLexEntry("کتاب", "kitâb", null)), engine.userEntries)
    }

  @Test
  fun aSecondPageWaitsWhileTheEngineReadsAPageWithItsUserLexicon() =
    runBlocking {
      val blocking = BlockingSentences()
      val layers = OttomanLayers({ blocking }, fixes, Dispatchers.Default)
      val first = async(Dispatchers.Default) { layers.sentences("b1", segments, views, window) }
      assertTrue(blocking.entered.await(5, TimeUnit.SECONDS))
      val token = FakeSentences().sentence(segments[0].text, emptyList(), emptyList(), false).tokens[1]
      fixes.saveReading("b1", segments[0], window, token, OtaLayer.LATN, "kitâb", everywhere = true)

      val second = async(Dispatchers.Default) { layers.sentences("b1", segments, views, window) }
      val finishedEarly = withTimeoutOrNull(500) { second.await() }

      assertNull(finishedEarly)
      assertEquals(emptyList<UserLexEntry>(), blocking.userEntries)
      blocking.gate.countDown()
      first.await()
      second.await()
      assertEquals(listOf(UserLexEntry("کتاب", "kitâb", null)), blocking.userEntries)
    }

  @Test
  fun quoteOffReachesTheEngine() =
    runTest {
      fixes.setQuoteOff("b1", segments[0], window)

      layers().sentences("b1", segments, views, window)

      assertTrue(engine.lastQuoteOff)
    }

  @Test
  fun noLexiconIsMarked() =
    runTest {
      engine.lexiconVersion = ""

      val page = layers().sentences("b1", segments, views, window)!!

      assertTrue(page.lexiconMissing)
      assertEquals("w2 w4 w4 w7", page.sentences.single()!!.latin)
    }

  @Test
  fun narrationMarksRuleReadingsAsGuessedWithoutTheLexicon() =
    runTest {
      val pipeline = OttomanPipelineText(layers(), fixes, { OtaLayer.LATN }, { QuoteKind.NONE })
      val withPack = pipeline.spoken("b1", segments, window, OtaLayer.LATN)!!
      assertEquals(listOf<OtaSpoken?>(OtaSpoken.Text("w2 w4 w4 w7", guessed = false)), withPack)

      engine.lexiconVersion = ""
      val rulesOnly = pipeline.spoken("b1", segments, window, OtaLayer.LATN)!!

      assertEquals(listOf<OtaSpoken?>(OtaSpoken.Text("w2 w4 w4 w7", guessed = true)), rulesOnly)
    }

  @Test
  fun noEngineReturnsNull() =
    runTest {
      installed = null

      assertNull(layers().sentences("b1", segments, views, window))
    }

  @Test
  fun lexiconVersionIsPartOfTheKey() =
    runTest {
      val layers = layers()
      layers.sentences("b1", segments, views, window)
      engine.lexiconVersion = "v2"
      layers.sentences("b1", segments, views, window)

      assertEquals(2, engine.calls)
    }

  @Test
  fun trimEmptiesCache() =
    runTest {
      val layers = layers()
      layers.sentences("b1", segments, views, window)
      assertEquals(1, layers.cachedPages)

      layers.trim()

      assertEquals(0, layers.cachedPages)
      layers.sentences("b1", segments, views, window)
      assertEquals(2, engine.calls)
    }

  @Test
  fun cacheKeepsAtMost64Pages() =
    runTest {
      val layers = layers()
      for (i in 0 until 70) {
        val other = segments.map { it.copy(id = "p$i:s0") }
        layers.sentences("b1", other, views, window)
      }

      assertEquals(OttomanLayers.CACHE_PAGES, layers.cachedPages)
    }

  @Test
  fun engineIsOpenedAndGivenTheUserLexiconOnTheLayerDispatcher() =
    runTest {
      // Opening the engine reads the pack and the user lexicon rebuilds a native map: neither may
      // run on the caller's (main) thread, only inside the layer dispatcher.
      var inside = false
      val dispatcher =
        object : CoroutineDispatcher() {
          override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
          ) {
            inside = true
            try {
              block.run()
            } finally {
              inside = false
            }
          }
        }
      val seen = ArrayList<Boolean>()
      val recording =
        object : OtaSentences by engine {
          override fun setUserLexicon(entries: List<UserLexEntry>) {
            seen += inside
            engine.setUserLexicon(entries)
          }
        }
      val layers =
        OttomanLayers(
          {
            seen += inside
            recording
          },
          fixes,
          dispatcher,
        )

      assertTrue(layers.sentences("b1", segments, views, window) != null)

      assertEquals(listOf(true, true), seen)
    }

  @Test
  fun newWordMarksOfTheSameTextAreReadAgain() =
    runTest {
      val layers = layers()
      layers.sentences("b1", segments, views, window)
      val marked = views.map { it.copy(originalMarks = listOf(OtaWordMark(3, 7, WordLevel.CHECK))) }

      layers.sentences("b1", segments, marked, window)
      layers.sentences("b1", segments, views.map { it.copy(quote = QuoteKind.ARABIC) }, window)

      assertEquals(3, engine.calls)
    }

  @Test
  fun neverWritesSegmentTranslations() =
    runTest {
      var cacheReads = 0
      var engineCalls = 0
      val pipeline =
        bookPagePipeline(
          bookId = "b1",
          pageCount = 1,
          pageText = { _, _, _, _ -> page },
          cached = { s, _ ->
            cacheReads++
            List(s.size) { null }
          },
          translate = { s, _, _ ->
            engineCalls++
            s.map { TranslatedSegment("x", TranslationStatus.TRANSLATED) }
          },
          ottoman = OttomanPipelineText(layers(), fixes, { OtaLayer.LATN }, { QuoteKind.NONE }),
        )
      val shown = pipeline.pageSegments(0, "ota", 2).segments

      val result = pipeline.translatedPageSegments(shown, "ota", 2)

      assertEquals(listOf(TranslatedSegment("w2 w4 w4 w7", TranslationStatus.TRANSLATED)), result)
      // The translation cache (segment_translations) and the engine are never asked.
      assertEquals(0, cacheReads)
      assertEquals(0, engineCalls)
      // Any other book still goes through them.
      pipeline.translatedPageSegments(shown, "fr", 2)
      assertEquals(1, cacheReads)
      assertEquals(1, engineCalls)
    }

  @Test
  fun pipelineGivesTheOriginalForTheOriginalLayer() =
    runTest {
      val pipeline =
        bookPagePipeline(
          bookId = "b1",
          pageCount = 1,
          pageText = { _, _, _, _ -> page },
          cached = { s, _ -> List(s.size) { null } },
          translate = { _, _, _ -> error("not called") },
          ottoman = OttomanPipelineText(layers(), fixes, { OtaLayer.ORIG }, { QuoteKind.NONE }),
        )
      val shown = pipeline.pageSegments(0, "ota", 2).segments

      assertEquals(shown.map { it.text }, pipeline.translatedPageSegments(shown, "ota", 2).map { it.text })
      assertEquals(0, engine.calls)
    }

  @Test
  fun pipelineAppliesOriginalFixesAndCountsTheRest() =
    runTest {
      // "کتاب" at body offset 3 corrected to "کتب"; a second correction no longer fits.
      db.otaFixDao().insert(
        OtaFixEntity(bookId = "b1", pageIndex = 0, charStart = 3, layer = "ORIG", source = "کتاب", corrected = "کتب", updatedAt = 1),
      )
      db.otaFixDao().insert(
        OtaFixEntity(bookId = "b1", pageIndex = 0, charStart = 8, layer = "ORIG", source = "اوراق", corrected = "x", updatedAt = 1),
      )
      val pipeline =
        bookPagePipeline(
          bookId = "b1",
          pageCount = 1,
          pageText = { _, _, _, _ -> page },
          cached = { s, _ -> List(s.size) { null } },
          translate = { _, _, _ -> error("not called") },
          ottoman = OttomanPipelineText(layers(), fixes, { OtaLayer.LATN }, { QuoteKind.NONE }),
        )

      val shown = pipeline.pageSegments(0, "ota", 2).segments

      assertEquals("بو کتب غایت گوزلدر.", shown.single().text)
      assertEquals(1, fixes.unmatched("b1", 0))
    }

  @Test
  fun aLocaleChangeOpensTheLexiconWithTheNewPlaceholderAndEmptiesTheLayers() =
    runTest {
      var placeholder = "okunamadı"
      val opened = mutableListOf<String>()
      val lexicon =
        OttomanLexicon(
          File("unused"),
          LexiconOpener {
            opened += placeholder
            FakeSentences() to LexiconState.MISSING
          },
        )
      val layers = layers()
      val refresh = OttomanLocaleRefresh({ lexicon }, { layers })
      refresh.onLocale(Locale.forLanguageTag("tr"))
      lexicon.engine()
      layers.sentences("b1", segments, views, window)

      refresh.onLocale(Locale.forLanguageTag("tr"))
      lexicon.engine()
      assertEquals(listOf("okunamadı"), opened)
      assertEquals(1, layers.cachedPages)

      placeholder = "unreadable"
      refresh.onLocale(Locale.ENGLISH)
      lexicon.engine()

      assertEquals(listOf("okunamadı", "unreadable"), opened)
      assertEquals(0, layers.cachedPages)
    }

  @Test
  fun aLocaleRefreshSkipsObjectsNotMadeYet() {
    var asked = 0
    val refresh =
      OttomanLocaleRefresh(
        lexicon = {
          asked++
          null
        },
        layers = {
          asked++
          null
        },
      )

    refresh.onLocale(Locale.forLanguageTag("tr"))
    refresh.onLocale(Locale.ENGLISH)

    assertEquals(2, asked)
  }
}
