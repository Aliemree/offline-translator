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
import dev.davidv.translator.library.narration.NarrationPreferences
import dev.davidv.translator.library.narration.NarrationSession
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationSynth
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.NarrationVoice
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
import java.util.Collections

/**
 * Narration of an Ottoman book through the app's real session, page pipeline and transliteration
 * engine, on the synthetic typeset page `assets/ota/ota_digital.pdf` (public-domain text, no lexicon
 * pack installed, so the readings are the engine's spelling rules). Speech is [FakeNarrationSynth]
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
    show(book)
    play()
    waitUntil { heard(book)?.index?.let { it >= 1 } == true }
    val before = heard(book)!!

    runBlocking { session.setReadMode(book, ReadMode.ORIGINAL) }

    assertEquals(OtaLayer.LATN, ottomanPrefs.narrationLayer)
    assertEquals(ReadMode.ORIGINAL, session.state.value.readMode)
    // The switch applies after the sentence being heard; narration goes on from there.
    waitUntil { heard(book)?.let { it.index > before.index } == true }
    val after = heard(book)!!
    assertEquals(before.pageIndex, after.pageIndex)
    assertFalse("narration went back to the first sentence", after.index == 0)
    assertTrue(session.state.value.snapshot.status != NarrationStatus.ERROR)
  }

  @Test
  fun quoteSentenceIsSilentWithNote() {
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

  private fun importBook(): String =
    runBlocking {
      val assets = instrumentation.context.assets
      // Each import is a new copy of the page, so the library does not refuse it as already there.
      val bytes = assets.open("ota/ota_digital.pdf").use { it.readBytes() } + "\n%${System.nanoTime()}\n".toByteArray()
      val result = app.library.import({ bytes.inputStream() }, "Osmanlica.pdf", bytes.size.toLong(), "Başlıksız")
      assertTrue("import failed: $result", result is ImportResult.Imported)
      val id = (result as ImportResult.Imported).bookId
      books += id
      OkumaHaneDatabase
        .get(context)
        .bookSettingsDao()
        .upsert(BookSettingsEntity(id, AppLanguages.OTTOMAN, translate = false, viewMode = ViewMode.BOTH.name))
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
    const val TIMEOUT_MS = 30_000L
    const val POLL_MS = 50L
    const val SINK_SECONDS = 10
    const val SAMPLE_RATE = 22050
    val LANDSCAPE = DpSize(1005.dp, 628.dp)
    val PLAYING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)
  }
}
