package dev.davidv.translator.library.ottoman

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.narration.NarrationExitChoice
import dev.davidv.translator.library.narration.NarrationItem
import dev.davidv.translator.library.narration.NarrationPreferences
import dev.davidv.translator.library.narration.NarrationScript
import dev.davidv.translator.library.narration.NarrationSession
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationSourceResolver
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationSynth
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.NarrationVoice
import dev.davidv.translator.library.narration.PageScript
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.narration.SkipReason
import dev.davidv.translator.library.narration.SkippedSegment
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import dev.davidv.translator.library.narration.ui.NarrationBar
import dev.davidv.translator.library.narration.ui.NarrationErrorActions
import dev.davidv.translator.library.narration.ui.rememberReaderNarration
import dev.davidv.translator.library.reader.FitMode
import dev.davidv.translator.library.reader.ForcedSize
import dev.davidv.translator.library.reader.NarrationActiveKey
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.translate.BookLanguage
import dev.davidv.translator.library.translate.ViewMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.OtaSource
import java.io.File
import java.util.Collections

/**
 * Narration of an Ottoman book through the app's real session, page pipeline and transliteration
 * engine, on the synthetic typeset pages `assets/ota/ota_digital.pdf` (public-domain text) and
 * `assets/ota/ota_quote.pdf` (an Arabic quotation between two Ottoman sentences), with no lexicon
 * pack installed, so the readings are the engine's spelling rules. Speech is [FakeNarrationSynth]
 * and the output is a [VirtualClockAudioSink] that plays 50 ms per poll, so no voice pack is needed.
 */
@RunWith(AndroidJUnit4::class)
class OttomanNarrationTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val stores = mutableListOf<ViewModelStore>()
  private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val books = mutableListOf<String>()
  private lateinit var session: NarrationSession
  private lateinit var ottomanPrefs: OttomanPreferences
  private var layerBefore = OttomanPreferences.DEFAULT_NARRATION_LAYER

  // Every synthesized text with its language, in call order.
  private val spoken: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
  private val synth =
    object : NarrationSynth {
      private val inner = FakeNarrationSynth(framesFor = { text, speed -> ((0.4 + 0.02 * text.length) * SAMPLE_RATE / speed).toInt() })

      override suspend fun synthesize(
        text: String,
        language: String,
        voice: NarrationVoice,
        speed: Float,
      ) = inner.synthesize(text, language, voice, speed).also { spoken += text to language }
    }

  @Before
  fun setUp() {
    app.narrationHost()
    session = app.narration
    session.stop()
    app.narrationSynthOverride = synth
    app.narrationSinkOverride = AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate * SINK_SECONDS, PollSteppedClock(POLL_MS)) }
    app.narrationHasVoiceOverride = { true }
    NarrationPreferences(context).apply {
      autoPageTurn = true
      exitChoice = NarrationExitChoice.ASK
    }
    ReaderPreferences(context).apply {
      nightMode = false
      fitMode = FitMode.Width
    }
    ottomanPrefs = OttomanPreferences.of(context)
    layerBefore = ottomanPrefs.narrationLayer
    ottomanPrefs.narrationLayer = OtaLayer.MODERN
  }

  @After
  fun tearDown() {
    session.stop()
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    app.narrationHasVoiceOverride = null
    ottomanPrefs.narrationLayer = layerBefore
    instrumentation.runOnMainSync { stores.forEach { it.clear() } }
    runBlocking { books.forEach { app.library.delete(it) } }
  }

  @Test
  fun playReadsModernAndHighlightsSourceSentence() {
    val book = importBook()
    show(book)

    play()
    waitUntil { heard(book) != null }

    // The page image marks the Arabic-script sentence being heard, and so does the pane.
    waitForTag("narration-highlight-0-0")
    waitUntil { activePaneNodes().isNotEmpty() }
    assertEquals(ReadMode.TRANSLATION, session.state.value.readMode)
    assertEquals("tr", session.state.value.voiceLanguage)
    val said = synchronized(spoken) { spoken.toList() }
    assertTrue("nothing spoken", said.isNotEmpty())
    assertTrue("only the Turkish voice speaks: $said", said.all { it.second == "tr" })
    assertTrue("Arabic script spoken: $said", said.none { (text, _) -> text.any(::isArabicLetter) })
    assertTrue("circumflex spoken: $said", said.none { (text, _) -> text.any { it in "âîûÂÎÛ" } })
    val active = heard(book)!!
    assertTrue("the heard sentence keeps its source boxes", active.spans.isNotEmpty())
  }

  @Test
  fun switchToLatinKeepsPosition() {
    val book = importBook()
    // Without the lexicon pack both layers of this page read alike once circumflexes are folded;
    // a reading of one word per later sentence in each layer tells them apart.
    giveLayersOwnReadings(book, fromIndex = 3)
    // Audio already written plays out after a switch; a one-second buffer, as on a device, keeps
    // that to the sentence being heard and the next.
    app.narrationSinkOverride = AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate, PollSteppedClock(POLL_MS)) }
    show(book)
    play()
    waitUntil { heard(book)?.index?.let { it >= 1 } == true }
    val before = heard(book)!!

    val modern = pageScript(book, ReadMode.TRANSLATION)
    val latin = pageScript(book, ReadMode.ORIGINAL)
    val differing = latin.filter { (id, text) -> modern[id] != text }.keys
    assertTrue("the two layers read the same on this page: $latin", differing.isNotEmpty())
    assertEquals("heard before the switch: present-day layer", modern[before.segmentId], before.spokenText)

    runBlocking { session.setReadMode(book, ReadMode.ORIGINAL) }

    assertEquals(OtaLayer.LATN, ottomanPrefs.narrationLayer)
    assertEquals(ReadMode.ORIGINAL, session.state.value.readMode)
    // The switch applies after the sentence being heard; narration goes on from there.
    waitUntil { heard(book)?.let { it.index > before.index } == true }
    val after = heard(book)!!
    assertEquals(before.pageIndex, after.pageIndex)
    assertFalse("narration went back to the first sentence", after.index == 0)
    assertTrue(session.state.value.snapshot.status != NarrationStatus.ERROR)
    // A sentence already written to the output may still play in the present-day layer; from the
    // first Latin sentence on, every sentence is Latin, and one whose two layers differ is heard.
    val later = mutableListOf<NarrationItem>()
    waitUntil {
      heard(book)?.takeIf { it.index > before.index }?.let { if (later.lastOrNull() != it) later += it }
      later.any { it.segmentId in differing && it.spokenText == latin[it.segmentId] }
    }
    val firstLatin = later.indexOfFirst { it.segmentId in differing && it.spokenText == latin[it.segmentId] }
    for (item in later.take(firstLatin)) assertEquals("sentence ${item.segmentId} played out", modern[item.segmentId], item.spokenText)
    assertTrue(
      "more than the next sentence played out in the old layer: $later",
      later.take(firstLatin).count {
        it.segmentId in differing
      } <= 1,
    )
    for (item in later.drop(firstLatin)) assertEquals("sentence ${item.segmentId} after the switch", latin[item.segmentId], item.spokenText)
  }

  @Test
  fun latinNarrationWithoutTheLexiconKeepsThePaneInStepAndSaysReadingsAreGuessed() {
    // The lexicon pack is set aside for this test, so the readings come from the spelling rules.
    val pack = OttomanPacks.lexiconDir(context.filesDir)
    val aside = pack?.let { File(it.parentFile, it.name + ".aside") }
    if (pack != null) assertTrue("could not set the lexicon pack aside", pack.renameTo(aside!!))
    app.ottomanLexicon.reload()
    try {
      assertEquals("", app.ottomanLexicon.engine()!!.lexiconVersion)
      val book = importBook(latinPane = true)
      ottomanPrefs.narrationLayer = OtaLayer.LATN
      val latin = paneLatinTexts(book)
      show(book)
      play()

      // Each sentence heard is the one marked in the pane, the marked pane text is its Latin
      // reading, and it is marked as a guess; the page image marks its source boxes.
      val checked = mutableListOf<String>()
      waitUntil {
        val active = heard(book) ?: return@waitUntil false
        if (active.segmentId !in checked) {
          // The pane adds a "?" after each guessed word.
          val row =
            rule
              .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "pane-segment-${active.segmentId}"))
              .fetchSemanticsNodes()
              .singleOrNull()
          val rowText = row?.config?.getOrElse(SemanticsProperties.Text) { emptyList() }?.joinToString(" ") { it.text }.orEmpty()
          val marked =
            row != null &&
              row.config.getOrElse(NarrationActiveKey) { false } &&
              latin.getValue(active.segmentId).replace("?", "") in rowText.replace("?", "")
          if (marked && heard(book)?.segmentId == active.segmentId) {
            assertTrue("the heard sentence keeps its source boxes", active.spans.isNotEmpty())
            assertTrue("reading of ${active.segmentId} not marked as a guess", active.guessedReading)
            checked += active.segmentId
          }
        }
        checked.size >= 3
      }
      waitForTag("narration-highlight-0-0")
      rule
        .onNodeWithTag("narration-guessed-note", useUnmergedTree = true)
        .assert(hasText(context.getString(R.string.narration_note_guessed_readings)))
    } finally {
      session.stop()
      if (pack != null) aside!!.renameTo(pack)
      app.ottomanLexicon.reload()
    }
  }

  @Test
  fun quotationOnTheRealPageIsSilentWithNotes() {
    val book = importBook(QUOTE_ASSET)
    show(book)
    play()

    // The page reads: an Ottoman sentence, the Arabic quotation, an Ottoman sentence.
    waitUntil { heard(book)?.index == 2 || session.state.value.snapshot.status == NarrationStatus.ENDED }
    val snapshot = session.state.value.snapshot
    assertEquals(listOf(SkipReason.QUOTE), snapshot.skipped.map { it.reason })
    val quoteId = snapshot.skipped.single().segmentId
    val said = synchronized(spoken) { spoken.map { it.first } }
    assertEquals("two Ottoman sentences spoken, the quotation never: $said", 2, said.distinct().size)
    assertTrue("Arabic script spoken: $said", said.none { text -> text.any(::isArabicLetter) })
    assertFalse("the quotation reached the script", pageScript(book, ReadMode.TRANSLATION).containsKey(quoteId))
    // The bar counts it as a quotation, and the pane marks the sentence as an Arabic quotation.
    waitForTag("narration-note")
    rule
      .onNodeWithTag("narration-note", useUnmergedTree = true)
      .assert(hasText(context.resources.getQuantityString(R.plurals.narration_note_quotes, 1, 1)))
    waitUntil {
      rule
        .onAllNodes(hasText(context.getString(R.string.ota_quote_arabic_plain), substring = true), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
  }

  @Test
  fun quoteNoteIsCountedApartFromUnreadSentences() {
    val snapshot =
      NarrationSnapshot(
        status = NarrationStatus.PLAYING,
        skipped =
          listOf(
            SkippedSegment("p0:s2", 0, SkipReason.QUOTE),
            SkippedSegment("p0:s4", 0, SkipReason.SYNTHESIS),
          ),
      )
    rule.setContent {
      MaterialTheme {
        NarrationBar(
          state = NarrationUiState(bookId = "b", voiceLanguage = "tr", snapshot = snapshot),
          chip = null,
          canReadFromSelection = false,
          chaptersAvailable = false,
          autoPageTurn = true,
          onAutoPageTurn = {},
          onPlayPause = {},
          onPreviousSentence = {},
          onNextSentence = {},
          onPreviousPage = {},
          onNextPage = {},
          onSpeed = {},
          onVoiceMenu = {},
          onSleep = {},
          onChip = {},
          onReadFromSelection = {},
          errorActions = NarrationErrorActions(),
        )
      }
    }

    // A quotation is not counted among the sentences that could not be read; it has its own note.
    val expected =
      context.getString(R.string.narration_note_skipped, 1) + " · " +
        context.resources.getQuantityString(R.plurals.narration_note_quotes, 1, 1)
    rule.onNodeWithTag("narration-note").assert(hasText(expected))
  }

  private fun isArabicLetter(c: Char) = c.code in 0x0600..0x06FF || c.code in 0xFB50..0xFDFF || c.code in 0xFE70..0xFEFF

  /**
   * Stores a Latin and a different present-day reading of the first word of each sentence of page
   * 0 of [bookId] from [fromIndex] on, through the pane's correction path.
   */
  private fun giveLayersOwnReadings(
    bookId: String,
    fromIndex: Int,
  ) = runBlocking {
    val page = app.bookText.access(bookId).pageSegments(0, AppLanguages.OTTOMAN, 0)
    val engine = app.ottomanLexicon.engine()!!
    for (segment in page.segments.filter { it.index >= fromIndex }) {
      val token =
        engine.sentence(segment.text, emptyList(), emptyList(), false).tokens.first {
          it.source != OtaSource.PUNCT && it.source != OtaSource.NUMBER && it.source != OtaSource.QUOTE
        }
      app.ottomanFixes.saveReading(bookId, segment, page.window, token, OtaLayer.LATN, "Latinokuma", everywhere = false)
      app.ottomanFixes.saveReading(bookId, segment, page.window, token, OtaLayer.MODERN, "Bugünokuma", everywhere = false)
    }
  }

  /** The spoken text of each sentence of page 0 of [bookId] in [mode], as narration builds it. */
  private fun pageScript(
    bookId: String,
    mode: ReadMode,
  ): Map<String, String> =
    runBlocking {
      val source = NarrationSourceResolver.resolve(BookLanguage(AppLanguages.OTTOMAN, false), mode)!!
      val pageCount = app.library.book(bookId)!!.pageCount
      val page = NarrationScript(app.bookText.access(bookId), pageCount, source, ottoman = app.ottomanPipeline.narration(bookId)).page(0, 0)
      (page as PageScript.Items).items.associate { it.segmentId to it.spokenText }
    }

  /** The Latin-letter text the pane shows for each sentence of page 0 of [bookId]. */
  private fun paneLatinTexts(bookId: String): Map<String, String> =
    runBlocking {
      val access = app.bookText.access(bookId)
      val segments = access.pageSegments(0, AppLanguages.OTTOMAN, 0).segments.filter { it.pageIndex == 0 }
      val texts = access.translatedPageSegments(segments, AppLanguages.OTTOMAN, 0)
      segments.indices.associate { segments[it].id to texts[it].text }
    }

  private fun importBook(
    asset: String = DIGITAL_ASSET,
    latinPane: Boolean = false,
  ): String =
    runBlocking {
      val assets = instrumentation.context.assets
      // Each import is a new copy of the page, so the library does not refuse it as already there.
      val bytes = assets.open(asset).use { it.readBytes() } + "\n%${System.nanoTime()}\n".toByteArray()
      val result = app.library.import({ bytes.inputStream() }, "Osmanlica.pdf", bytes.size.toLong(), "Başlıksız")
      assertTrue("import failed: $result", result is ImportResult.Imported)
      val id = (result as ImportResult.Imported).bookId
      books += id
      OkumaHaneDatabase
        .get(context)
        .bookSettingsDao()
        .upsert(
          BookSettingsEntity(
            id,
            AppLanguages.OTTOMAN,
            translate = false,
            viewMode = ViewMode.BOTH.name,
            otaLayer = if (latinPane) OtaLayer.LATN.name else null,
          ),
        )
      id
    }

  private fun show(bookId: String) {
    val reader =
      provide { ReaderViewModel(bookId, app.library, app.bookText.documents, ReaderPreferences(context), SavedStateHandle(), persistScope) }
    rule.setContent {
      ForcedSize(LANDSCAPE) {
        MaterialTheme {
          ReaderScreen(
            reader,
            onBack = {},
            onRemoveFromLibrary = {},
            onOpenLanguageManager = {},
            narration = rememberReaderNarration(),
          )
        }
      }
    }
  }

  private fun play() {
    waitForTag("narration-play", merged = true)
    rule.onNodeWithTag("narration-play").performClick()
  }

  private fun heard(bookId: String) =
    session.state.value
      .takeIf { it.bookId == bookId && it.snapshot.status in PLAYING }
      ?.snapshot
      ?.active

  private fun activePaneNodes() =
    rule.onAllNodes(SemanticsMatcher.expectValue(NarrationActiveKey, true), useUnmergedTree = true).fetchSemanticsNodes()

  private fun waitForTag(
    tag: String,
    merged: Boolean = false,
  ) = waitUntil {
    rule.onAllNodes(
      SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag),
      useUnmergedTree = !merged,
    ).fetchSemanticsNodes().isNotEmpty()
  }

  private fun waitUntil(condition: () -> Boolean) = rule.waitUntil(TIMEOUT_MS, condition)

  private inline fun <reified T : ViewModel> provide(crossinline build: () -> T): T {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
      }
    val store = ViewModelStore().also { stores += it }
    return ViewModelProvider(store, factory)[T::class.java]
  }

  private companion object {
    const val DIGITAL_ASSET = "ota/ota_digital.pdf"
    const val QUOTE_ASSET = "ota/ota_quote.pdf"
    const val TIMEOUT_MS = 30_000L
    const val POLL_MS = 50L
    const val SINK_SECONDS = 10
    const val SAMPLE_RATE = 22050
    val LANDSCAPE = DpSize(1005.dp, 628.dp)
    val PLAYING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)
  }
}
