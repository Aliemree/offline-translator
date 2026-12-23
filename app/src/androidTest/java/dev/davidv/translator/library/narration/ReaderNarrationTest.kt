package dev.davidv.translator.library.narration

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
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
import dev.davidv.translator.library.TestPdfs
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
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
import dev.davidv.translator.library.reader.PaneSentenceRanges
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.reader.TranslationPane
import dev.davidv.translator.library.reader.clickFlowSentence
import dev.davidv.translator.library.reader.flowSentences
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The reader with the app's real narration session, media session and page text pipeline on a
 * generated three-page Turkish book. Speech is [FakeNarrationSynth] and the audio output is a
 * [VirtualClockAudioSink] that plays 50 ms per poll, so no voice pack or audio device is needed;
 * the installed-voice check is replaced for the same reason. The last sentence of the first page
 * continues on the second.
 */
@RunWith(AndroidJUnit4::class)
class ReaderNarrationTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val stores = mutableListOf<ViewModelStore>()
  private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val books = mutableListOf<String>()
  private val tempFiles = mutableListOf<File>()
  private lateinit var session: NarrationSession

  @Before
  fun setUp() {
    app.narrationHost()
    session = app.narration
    session.stop()
    app.narrationSynthOverride = FakeNarrationSynth()
    app.narrationSinkOverride = AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate * SINK_SECONDS, PollSteppedClock(POLL_MS)) }
    app.narrationHasVoiceOverride = { true }
    NarrationPreferences(context).autoPageTurn = true
    ReaderPreferences(context).apply {
      nightMode = false
      fitMode = FitMode.Width
    }
  }

  @After
  fun tearDown() {
    session.stop()
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    app.narrationHasVoiceOverride = null
    stores.forEach { it.clear() }
    runBlocking { books.forEach { app.library.delete(it) } }
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun playHighlightsBothPanels() {
    val book = importBook()
    show(book)

    play()
    waitUntil { heard(book) != null }

    waitForTag("highlight-0-0", unmerged = true)
    waitUntil { narratedPaneNodes(active = true).isNotEmpty() }
  }

  @Test
  fun crossPageSentenceHighlightedOnBothPages() {
    val book = importBook()
    val (reader, text) = show(book)
    val crossing = sentenceStartingWith(CROSSING_START)

    readFrom(crossing)
    waitUntil { heard(book)?.segmentId == crossing }
    // Paused, the sentence stays narrated while both pages are checked.
    rule.onNodeWithTag("narration-play").performClick()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    waitForTag("highlight-0-0", unmerged = true)
    reader.requestPage(1)
    waitForTag("highlight-1-0", unmerged = true)
    text.showPanePage(0)
    waitUntil { narratedPaneIds().contains(crossing) }
    text.showPanePage(1)
    waitUntil { narratedPaneIds().contains(crossing) }
  }

  @Test
  fun autoPageTurnFollowsNarration() {
    val book = importBook()
    val (reader, _) = show(book)
    val crossing = sentenceStartingWith(CROSSING_START)

    readFrom(crossing)
    waitUntil { heard(book)?.pageIndex == 1 }

    waitUntil { reader.currentPage.value == 1 }
    waitForText(context.getString(R.string.reader_page_indicator, 2, PAGES.size))
  }

  @Test
  fun userScrollStopsFollowAndChipResumes() {
    val book = importBook()
    val (reader, _) = show(book)
    readFrom(sentenceStartingWith(LAST_FULL_START))
    waitUntil { heard(book) != null }

    rule.onNodeWithTag("reader-original").performTouchInput { swipeUp() }
    waitForTag("narration-chip")
    rule.onNodeWithTag("narration-chip").assert(hasText(context.getString(R.string.narration_follow)))
    val page = settledPage(reader)

    waitUntil { (heard(book)?.pageIndex ?: 0) >= 1 && heard(book)?.pageIndex != page }
    rule.waitForIdle()
    assertEquals("following stopped, so the page must not turn by itself", page, reader.currentPage.value)

    rule.onNodeWithTag("narration-chip").performClick()
    waitUntil { reader.currentPage.value == heard(book)?.pageIndex }
  }

  @Test
  fun readFromSelectedSentence() {
    val book = importBook()
    show(book)
    val third = flowIds()[2]

    rule.clickFlowSentence(third)
    waitForTag("narration-read-here")
    rule.onNodeWithTag("narration-read-here").performClick()

    waitUntil { heard(book) != null }
    assertEquals(third, heard(book)?.segmentId)
  }

  @Test
  fun rotationDuringNarrationKeepsPlayingAndHighlight() {
    val book = importBook()
    val (reader, text) = show(book)
    val first = flowIds().first()
    play()
    waitUntil { heard(book).let { it != null && it.segmentId != first } }

    rule.activityRule.scenario.recreate()
    setActivityContent(reader, text, LANDSCAPE)

    waitForTag("narration-bar")
    assertTrue(session.state.value.snapshot.status in PLAYING)
    assertNotEquals("narration must not restart from the first sentence", first, heard(book)?.segmentId)
    waitUntil { highlightNodes().isNotEmpty() }
  }

  @Test
  fun otherBookShowsNoNarrationHighlight() {
    val bookA = importBook()
    val bookB = importBook()
    runBlocking { session.startBook(bookA) }
    waitUntil { heard(bookA) != null }
    val (reader, _) = show(bookB)
    waitForTag("narration-bar")

    // Narration of the first book moves on while the second is open.
    val start = heard(bookA)?.segmentId
    waitUntil { heard(bookA)?.segmentId != start }
    rule.waitForIdle()
    assertTrue(highlightNodes().isEmpty())
    assertTrue(narratedPaneNodes(active = true).isEmpty() && narratedPaneNodes(active = false).isEmpty())
    assertEquals(0, reader.currentPage.value)

    play()
    waitUntil { session.state.value.bookId == bookB }
  }

  @Test
  fun missingVoiceShowsDownloadDialog() {
    app.narrationHasVoiceOverride = { false }
    val book = importBook()
    show(book)

    play()

    waitUntil { session.state.value.snapshot.error is NarrationError.NoVoice }
    if (app.catalogRepository.catalog.value.defaultTtsPackIdForLanguage("tr") != null) {
      waitForTag("missing-voice-dialog")
    } else {
      // Without a pack in the catalog nothing can be downloaded; the bar names the problem.
      waitForTag("narration-error")
    }
  }

  @Test
  fun sleepChapterHiddenWithoutOutline() {
    val book = importBook()
    show(book)
    play()
    waitUntil { heard(book) != null }

    rule.onNodeWithTag("narration-sleep").performClick()
    waitForTag("sleep-15")
    listOf("sleep-30", "sleep-45", "sleep-60", "sleep-page", "sleep-off").forEach { rule.onNodeWithTag(it).assertIsDisplayed() }
    assertTrue(nodes("sleep-chapter").isEmpty())
  }

  @Test
  fun barReachableAtLargeFontOnPhone() {
    val book = importBook()
    show(book, PHONE, fontScale = 2f)

    waitForTag("narration-play")
    for (tag in listOf("narration-play", "narration-next-sentence")) {
      rule
        .onNodeWithTag(tag)
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .assertWidthIsAtLeast(48.dp)
    }
  }

  @Test
  fun turkishBookPlaysOriginal() {
    val synth = FakeNarrationSynth()
    app.narrationSynthOverride = synth
    val book = importBook()
    show(book)

    play()
    waitUntil { heard(book) != null }

    assertEquals("tr", session.state.value.voiceLanguage)
    assertTrue(synth.calls.any { (text, _) -> text.contains(FIRST_SENTENCE) })
  }

  @Test
  fun preparingSentenceIsMarkedPendingNotSpoken() {
    var preparing by mutableStateOf(true)
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state =
            PaneState.Ready(
              0,
              listOf(paneSegment(0, "Birinci cümle."), paneSegment(1, "İkinci cümle.")),
              translating = false,
              ocrQualityLow = false,
            ),
          panePage = 0,
          readerPage = 0,
          pageCount = 1,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = {},
          narratedId = "p0:s1",
          narrationPreparing = preparing,
        )
      }
    }

    waitUntil { narratedPaneNodes(active = false).isNotEmpty() }
    assertTrue(narratedPaneNodes(active = true).isEmpty())
    preparing = false
    waitUntil { narratedPaneNodes(active = true).isNotEmpty() }
    assertTrue(narratedPaneNodes(active = false).isEmpty())
  }

  @Test
  fun skippedPageNoteIsShown() {
    val snapshot =
      NarrationSnapshot(
        status = NarrationStatus.PLAYING,
        notes = listOf(NarrationNote.PageSkipped(2, NarrationError.TranslationFailed(2))),
        skipped = listOf(SkippedSegment("p3:s0", 3, SkipReason.SYNTHESIS)),
      )
    bar(NarrationUiState(bookId = "b", voiceLanguage = "tr", snapshot = snapshot))

    val expected =
      context.getString(R.string.narration_note_page_skipped, 3, context.getString(R.string.narration_reason_translation)) +
        " · " + context.getString(R.string.narration_note_skipped, 1)
    rule.onNodeWithTag("narration-note").assert(hasText(expected))
  }

  @Test
  fun unknownLanguageShowsLanguageLink() {
    var chosen = false
    bar(NarrationUiState(bookId = "b", voiceLanguage = null), onChooseLanguage = { chosen = true })

    rule.onNodeWithTag("narration-language").assertIsDisplayed()
    rule.onNodeWithTag("narration-choose-language").performClick()
    assertTrue(chosen)
    rule.onNodeWithTag("narration-play").assertIsDisplayed()
  }

  private fun bar(
    state: NarrationUiState,
    onChooseLanguage: () -> Unit = {},
  ) {
    rule.setContent {
      MaterialTheme {
        NarrationBar(
          state = state,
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
          errorActions = NarrationErrorActions(onChooseLanguage = onChooseLanguage),
        )
      }
    }
  }

  private fun paneSegment(
    index: Int,
    source: String,
  ) = PaneSegment("p0:s$index", source, null, 0, emptyList())

  private fun play() {
    waitForTag("narration-play")
    rule.onNodeWithTag("narration-play").performClick()
  }

  /** Selects sentence [id] in the pane and starts narration there with "Read from this sentence". */
  private fun readFrom(id: String) {
    rule.clickFlowSentence(id)
    waitForTag("narration-read-here")
    rule.onNodeWithTag("narration-read-here").performClick()
  }

  /** The sentence being heard in [bookId], or null while none is or another book is narrated. */
  private fun heard(bookId: String): NarrationItem? =
    session.state.value
      .takeIf { it.bookId == bookId && it.snapshot.status in PLAYING + NarrationStatus.PAUSED }
      ?.snapshot
      ?.active

  /** The reader page once a fling from a swipe has come to rest. */
  private fun settledPage(reader: ReaderViewModel): Int {
    while (true) {
      rule.waitForIdle()
      val page = reader.currentPage.value
      Thread.sleep(SETTLE_MS)
      rule.waitForIdle()
      if (reader.currentPage.value == page) return page
    }
  }

  private fun flowIds(): List<String> {
    waitUntil { rule.flowSentences().size >= 3 }
    return rule.flowSentences().map { it.id }
  }

  private fun sentenceStartingWith(prefix: String): String {
    waitUntil { rule.flowSentences().any { it.text.trim().startsWith(prefix) } }
    return rule.flowSentences().first { it.text.trim().startsWith(prefix) }.id
  }

  private fun highlightNodes() =
    rule
      .onAllNodes(
        SemanticsMatcher("highlight box") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("highlight-") == true },
        useUnmergedTree = true,
      ).fetchSemanticsNodes()

  private fun narratedPaneNodes(active: Boolean) =
    rule
      .onAllNodes(SemanticsMatcher.expectValue(NarrationActiveKey, active), useUnmergedTree = true)
      .fetchSemanticsNodes()

  /** Ids of the sentences in the pane items that carry the narration mark. */
  private fun narratedPaneIds(): List<String> =
    (narratedPaneNodes(active = true) + narratedPaneNodes(active = false)).flatMap { node ->
      node.config.getOrNull(PaneSentenceRanges)?.map { it.first }.orEmpty()
    }

  private fun importBook(): String =
    runBlocking {
      val pdf = TestPdfs.textPages(context, PAGES).also { tempFiles += it }
      val result = app.library.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "Başlıksız")
      val id = (result as ImportResult.Imported).bookId
      books += id
      OkumaHaneDatabase.get(context).bookSettingsDao().upsert(BookSettingsEntity(id, "tr", translate = false, viewMode = null))
      id
    }

  private fun show(
    bookId: String,
    size: DpSize = LANDSCAPE,
    fontScale: Float? = null,
  ): Pair<ReaderViewModel, BookTextViewModel> {
    val reader = readerViewModel(bookId)
    val text = textViewModel(bookId)
    rule.setContent { Reader(reader, text, size, fontScale) }
    return reader to text
  }

  /** Sets the content on the current activity directly, so it can be set again after a recreation. */
  private fun setActivityContent(
    reader: ReaderViewModel,
    text: BookTextViewModel,
    size: DpSize,
  ) {
    rule.activityRule.scenario.onActivity { activity -> activity.setContent { Reader(reader, text, size, null) } }
  }

  @Composable
  private fun Reader(
    reader: ReaderViewModel,
    text: BookTextViewModel,
    size: DpSize,
    fontScale: Float?,
  ) {
    ForcedSize(size) {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
        MaterialTheme {
          ReaderScreen(
            reader,
            onBack = {},
            onRemoveFromLibrary = {},
            onOpenLanguageManager = {},
            narration = rememberReaderNarration(),
            textViewModel = { _, _, _ -> text },
          )
        }
      }
    }
  }

  private fun readerViewModel(bookId: String): ReaderViewModel =
    provide { ReaderViewModel(bookId, app.library, app.bookText.documents, ReaderPreferences(context), SavedStateHandle(), persistScope) }

  private fun textViewModel(bookId: String): BookTextViewModel =
    provide {
      BookTextViewModel(
        bookId = bookId,
        pageCount = PAGES.size,
        text = app.bookText.access(bookId),
        settingsDao = OkumaHaneDatabase.get(context).bookSettingsDao(),
        enqueueOcrQualityPack = {},
        ocrQualityInstalled = { false },
        ocrEngineReady = { false },
        ocrPromptDone = { true },
        markOcrPromptDone = {},
        savedStateHandle = SavedStateHandle(),
      )
    }

  private inline fun <reified T : ViewModel> provide(crossinline build: () -> T): T {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
      }
    val store = ViewModelStore().also { stores += it }
    return ViewModelProvider(store, factory)[T::class.java]
  }

  private fun nodes(
    tag: String,
    unmerged: Boolean = false,
  ) = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag), useUnmergedTree = unmerged).fetchSemanticsNodes()

  private fun waitForTag(
    tag: String,
    unmerged: Boolean = false,
  ) = waitUntil { nodes(tag, unmerged).isNotEmpty() }

  private fun waitForText(text: String) = waitUntil { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

  private fun waitUntil(condition: () -> Boolean) = rule.waitUntil(TIMEOUT_MS, condition)

  private companion object {
    const val TIMEOUT_MS = 20_000L
    const val POLL_MS = 50L
    const val SINK_SECONDS = 10
    const val SETTLE_MS = 500L
    val LANDSCAPE = DpSize(1005.dp, 628.dp)
    val PHONE = DpSize(400.dp, 800.dp)
    val PLAYING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

    const val FIRST_SENTENCE = "Sabah erkenden liman sessizdi."
    const val LAST_FULL_START = "Yaşlı deniz feneri"
    const val CROSSING_START = "Martılar"
    val PAGES =
      listOf(
        "Sabah erkenden liman sessizdi. Balıkçılar ağlarını sessizce topladı.\n\n" +
          "Yaşlı deniz feneri tepede duruyordu. Martılar fenerin üstünde dönüp duruyor, kuzeyden gelen serin rüzgâr da",
        "akşama kadar hiç durmadan kıyı boyunca esiyordu. Pazar meydanına sabah ışığı vurdu.\n\n" +
          "Fırıncı sıcak ekmeği erken gelenlere sattı.",
        "Kuzey tepelerine yağmur yağmaya başladı. Çobanlar sürülerini vadiye indirdi.\n\n" +
          "Nehir öğleden sonra yavaşça yükseldi.",
      )
  }
}
