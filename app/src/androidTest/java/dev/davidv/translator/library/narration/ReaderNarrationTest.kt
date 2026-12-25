package dev.davidv.translator.library.narration

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import dev.davidv.translator.library.narration.ui.MissingVoiceDialog
import dev.davidv.translator.library.narration.ui.NarrationBar
import dev.davidv.translator.library.narration.ui.NarrationErrorActions
import dev.davidv.translator.library.narration.ui.ReaderNarration
import dev.davidv.translator.library.narration.ui.VoicePackDownload
import dev.davidv.translator.library.narration.ui.rememberReaderNarration
import dev.davidv.translator.library.reader.FitMode
import dev.davidv.translator.library.reader.FollowChip
import dev.davidv.translator.library.reader.ForcedSize
import dev.davidv.translator.library.reader.NarrationActiveKey
import dev.davidv.translator.library.reader.PaneSentenceRanges
import dev.davidv.translator.library.reader.ReaderNarrationPorts
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.reader.ReaderVoiceOffer
import dev.davidv.translator.library.reader.TranslationPane
import dev.davidv.translator.library.reader.clickFlowSentence
import dev.davidv.translator.library.reader.flowSentences
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.PackOffer
import dev.davidv.translator.library.translate.PackPart
import dev.davidv.translator.library.translate.PackProgress
import dev.davidv.translator.library.translate.PanePacks
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.library.translate.ViewMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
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
import java.util.Collections
import java.util.UUID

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

  /** Sentences for which this is true last [LONG_SECONDS], so a test can rely on one being heard. */
  @Volatile private var longSentence: (String) -> Boolean = { false }
  private val synth =
    FakeNarrationSynth(framesFor = { text, speed ->
      val seconds = if (longSentence(text)) LONG_SECONDS.toDouble() else 0.4 + 0.02 * text.length
      (seconds * SAMPLE_RATE / speed).toInt()
    })

  /** How many times the reader asked to close. */
  @Volatile private var backs = 0

  /** The reader's narration when a test replaces parts of it; the app's otherwise. */
  private var ports: ReaderNarrationPorts? = null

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
  }

  @After
  fun tearDown() {
    // The media controller lives on the main thread.
    (ports as? FakeVoicePorts)?.let { InstrumentationRegistry.getInstrumentation().runOnMainSync(it::release) }
    session.stop()
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    app.narrationHasVoiceOverride = null
    NarrationPreferences(context).exitChoice = NarrationExitChoice.ASK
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

    waitForTag("narration-highlight-0-0", unmerged = true)
    waitUntil { narratedPaneNodes(active = true).isNotEmpty() }
  }

  @Test
  fun selectionWhileNarratingShowsBothBoxes() {
    longSentence = { it.startsWith(FIRST_SENTENCE) }
    val book = importBook()
    show(book)
    play()
    waitUntil { heard(book) != null }
    waitForTag("narration-highlight-0-0", unmerged = true)

    rule.clickFlowSentence(flowIds()[2])

    waitForTag("highlight-0-0", unmerged = true)
    assertTrue(nodes("narration-highlight-0-0", unmerged = true).isNotEmpty())
    waitForTag("narration-chip")
  }

  @Test
  fun crossPageSentenceHighlightedOnBothPages() {
    val book = importBook()
    val (reader, text) = show(book)
    val crossing = sentenceStartingWith(CROSSING_START)

    // The crossing sentence lasts a minute, so it is still heard while both pages are checked.
    longSentence = { it.startsWith(CROSSING_START) }

    readFrom(crossing)
    waitUntil { heard(book)?.segmentId == crossing }

    waitForTag("narration-highlight-0-0", unmerged = true)
    reader.requestPage(1)
    waitForTag("narration-highlight-1-0", unmerged = true)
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
    // Narration reaches page 2 and stays on its first sentence for a minute.
    longSentence = { it.startsWith(PAGE_TWO_START) }
    val book = importBook()
    val (reader, _) = show(book)
    readFrom(sentenceStartingWith(CROSSING_START))
    waitUntil { heard(book) != null }

    // A drag back up keeps the reader on page 1.
    rule.onNodeWithTag("reader-original").performTouchInput { swipeDown() }
    waitForTag("narration-chip")
    rule.onNodeWithTag("narration-chip").assert(hasText(context.getString(R.string.narration_follow)))

    waitUntil { heard(book)?.pageIndex == 1 }
    val page = settledPage(reader)
    assertEquals("following stopped, so the page must not turn by itself", 0, page)

    rule.onNodeWithTag("narration-chip").performClick()
    waitUntil { reader.currentPage.value == 1 }
  }

  @Test
  fun screenReaderScrollStopsFollow() {
    longSentence = { true }
    val book = importBook()
    show(book)
    play()
    waitUntil { heard(book) != null }
    rule.waitForIdle()
    assertTrue("following must not stop by itself", nodes("narration-chip").isEmpty())

    rule
      .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
      .filterToOne(hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "reader-document")))
      .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, SCROLL_PX) }

    waitForTag("narration-chip")
  }

  @Test
  fun pausedNarrationOfTheBookDoesNotMoveTheReader() {
    longSentence = { it.startsWith(PAGE_TWO_START) }
    val book = importBook()
    runBlocking { session.startBook(book, NarrationStart(1, null)) }
    waitUntil { heard(book)?.pageIndex == 1 }
    session.pause()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    // Narration saved page 2 as the reading position; the reader is opened on page 1 instead.
    val (reader, _) = show(book, openAt = 0)

    waitForTag("narration-chip")
    rule.waitForIdle()
    assertEquals(0, reader.currentPage.value)
    rule.onNodeWithTag("narration-chip").performClick()
    waitUntil { reader.currentPage.value == 1 }
  }

  @Test
  fun tocJumpWhileNarratingKeepsNarrationAndOffersToFollow() {
    longSentence = { true }
    val book = importBook()
    val (reader, _) = show(book)
    play()
    waitUntil { heard(book) != null }
    val narratedPage = heard(book)!!.pageIndex

    // A jump from the contents is the reader's own page change, like a bookmark.
    waitForTag("reader-toc-button")
    rule.onNodeWithTag("reader-toc-button").performClick()
    waitForTag("toc-go-to-page")
    rule.onNodeWithTag("toc-go-to-page").performClick()
    waitForTag("reader-goto")
    rule.onNodeWithTag("reader-goto").performTextReplacement("3")
    rule.onNodeWithTag("reader-goto-confirm").performClick()
    waitUntil { reader.currentPage.value == 2 }

    // Narration goes on where it was, and the bar offers to follow it again.
    waitForTag("narration-chip")
    rule.onNodeWithTag("narration-chip").assert(hasText(context.getString(R.string.narration_follow)))
    assertEquals(narratedPage, heard(book)?.pageIndex)
    assertTrue(session.state.value.snapshot.status in PLAYING)
    assertEquals("the reader must stay on the page chosen", 2, settledPage(reader))

    rule.onNodeWithTag("narration-chip").performClick()
    waitUntil { reader.currentPage.value == narratedPage }
  }

  @Test
  fun readFromSelectedSentence() {
    // Narration stays on the chosen sentence, so no page turn clears the selection meanwhile.
    longSentence = { true }
    val book = importBook()
    val (_, text) = show(book)
    val third = flowIds()[2]

    rule.clickFlowSentence(third)
    waitForTag("narration-read-here")
    rule.onNodeWithTag("narration-read-here").performClick()

    waitUntil { heard(book) != null }
    assertEquals(third, heard(book)?.segmentId)
    // The offer has done its job: it leaves with the selection.
    waitUntil { nodes("narration-read-here").isEmpty() }
    assertEquals(null, text.selection.value)
  }

  @Test
  fun readHereOfferLeavesWhenTheSelectionIsCleared() {
    val book = importBook()
    val (_, text) = show(book)

    rule.clickFlowSentence(flowIds()[1])
    waitForTag("narration-read-here")
    rule.runOnIdle { text.clearSelection() }

    waitUntil { nodes("narration-read-here").isEmpty() }
  }

  @Test
  fun moveWhilePausedKeepsTheBoxOnTheNewSentence() {
    longSentence = { true }
    val book = importBook()
    show(book)
    val ids = flowIds()
    readFrom(ids[2])
    waitUntil { heard(book)?.segmentId == ids[2] }
    rule.onNodeWithTag("narration-play").performClick()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    rule.onNodeWithTag("narration-prev-sentence").performClick()

    waitUntil { session.state.value.snapshot.seekTarget?.segmentId == ids[1] }
    assertEquals(NarrationStatus.PAUSED, session.state.value.snapshot.status)
    waitForTag("narration-highlight-0-0", unmerged = true)
    rule.waitForIdle()
    assertTrue("the moved-to sentence lost its box while paused", highlightNodes().isNotEmpty())
    assertTrue(narratedPaneIds().contains(ids[1]))
  }

  @Test
  fun endOfPageSleepStaysOnTheLastSentenceHeard() {
    // The first sentence lasts a minute, so the timer is set while page 1 is read; the next
    // sentence button then lets the rest of the page play.
    longSentence = { it.startsWith(FIRST_SENTENCE) }
    val book = importBook()
    val (reader, _) = show(book)
    val crossing = sentenceStartingWith(CROSSING_START)
    play()
    waitUntil { heard(book) != null }
    rule.onNodeWithTag("narration-sleep").performClick()
    waitForTag("sleep-page")
    rule.onNodeWithTag("sleep-page").performClick()
    waitForText(context.getString(R.string.narration_sleep_left_page))
    rule.onNodeWithTag("narration-next-sentence").performClick()

    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    assertEquals("${session.state.value.snapshot}", crossing, heard(book)?.segmentId)
    assertEquals("the reader must stay on the page heard last", 0, settledPage(reader))
    assertTrue(highlightNodes().isNotEmpty())
    assertTrue(narratedPaneIds().contains(crossing))
    assertTrue("held sentence shown: ${narratedPaneIds()}", narratedPaneIds().none { it.startsWith("p1:") })
    // The timer has run out: the bar no longer shows it.
    waitUntil { nodes("narration-sleep-status", unmerged = true).isEmpty() }
  }

  @Test
  fun sleepTimerShowsMinutesLeftAndMarksItsChoice() {
    val now = 1_000_000L
    val snapshot =
      NarrationSnapshot(status = NarrationStatus.PLAYING, sleep = SleepTimer.AtTime(now + 12 * 60_000L - 1_000, minutes = 15))
    rule.setContent { MaterialTheme { BarFor(NarrationUiState(bookId = "b", voiceLanguage = "tr", snapshot = snapshot), nowMs = { now }) } }

    waitForText(context.getString(R.string.narration_sleep_left, 12))
    rule.onNodeWithTag("narration-sleep").performClick()
    waitForTag("sleep-15-check", unmerged = true)
    assertTrue(nodes("sleep-off-check", unmerged = true).isEmpty())
    assertTrue(nodes("sleep-30-check", unmerged = true).isEmpty())
  }

  @Test
  fun sleepMenuMarksOffWithoutTimer() {
    bar(NarrationUiState(bookId = "b", voiceLanguage = "tr", snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING)))

    assertTrue(nodes("narration-sleep-status", unmerged = true).isEmpty())
    rule.onNodeWithTag("narration-sleep").performClick()
    waitForTag("sleep-off-check", unmerged = true)
    assertTrue(nodes("sleep-page-check", unmerged = true).isEmpty())
  }

  @Test
  fun errorLineIsOneLineInLandscapeWithFullTouchTargets() {
    for (state in listOf(
      NarrationUiState(bookId = "b", voiceLanguage = null),
      NarrationUiState(
        bookId = "b",
        voiceLanguage = "he",
        snapshot = NarrationSnapshot(status = NarrationStatus.ERROR, error = NarrationError.MissingPack(MissingPackKind.TRANSLATION, "he")),
      ),
    )) {
      rule.activityRule.scenario.onActivity { activity ->
        activity.setContent { ForcedSize(LANDSCAPE) { MaterialTheme { BarFor(state) } } }
      }
      val (messageTag, actionTag) =
        if (state.voiceLanguage == null) "narration-language" to "narration-choose-language" else "narration-error" to "narration-download-pack"
      waitForTag(actionTag)
      rule
        .onNodeWithTag(actionTag)
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .assertWidthIsAtLeast(48.dp)
      val message = rule.onNodeWithTag(messageTag).fetchSemanticsNode().boundsInRoot
      val action = rule.onNodeWithTag(actionTag).fetchSemanticsNode().boundsInRoot
      assertTrue("$actionTag wrapped under the message: $message / $action", action.top < message.bottom && message.top < action.bottom)
    }
  }

  @Test
  fun missingVoiceDialogButtonsAreFullTouchTargets() {
    rule.setContent {
      MaterialTheme {
        MissingVoiceDialog(
          languageName = "İngilizce",
          sizeBytes = PACK_BYTES,
          licenseRes = null,
          onDownload = {},
          onDismiss = {},
        )
      }
    }

    for (tag in listOf("missing-voice-download", "missing-voice-dismiss")) {
      waitForTag(tag)
      rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }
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
  fun firstPlayAfterOpeningStartsReading() {
    val bookA = importBook()
    val bookB = importBook()
    // Another book was heard and paused before this one is opened.
    runBlocking { session.startBook(bookA) }
    waitUntil { heard(bookA) != null }
    session.pause()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }
    show(bookB)
    waitForTag("narration-bar")
    val statuses = Collections.synchronizedList(mutableListOf<NarrationStatus>())
    val watch =
      persistScope.launch(Dispatchers.Unconfined) {
        session.state.collect { if (it.bookId == bookB) statuses += it.snapshot.status }
      }

    play()
    waitUntil { heard(bookB) != null && session.state.value.snapshot.status == NarrationStatus.PLAYING }
    Thread.sleep(SETTLE_MS)

    watch.cancel()
    val seen = statuses.toList()
    assertTrue("statuses $seen", session.state.value.bookId == bookB && session.state.value.snapshot.status in PLAYING)
    assertTrue("statuses $seen", seen.none { it == NarrationStatus.PAUSED || it == NarrationStatus.IDLE })
  }

  @Test
  fun pageButtonsTurnOnlyTheReaderWhileTheBookIsNotNarrated() {
    val bookA = importBook()
    val bookB = importBook()
    runBlocking { session.startBook(bookA) }
    waitUntil { heard(bookA) != null }
    session.pause()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }
    val (reader, _) = show(bookB, openAt = 0)
    waitForTag("narration-bar")

    rule.onNodeWithTag("narration-prev-sentence").assertIsNotEnabled()
    rule.onNodeWithTag("narration-next-sentence").assertIsNotEnabled()
    rule.onNodeWithTag("narration-next-page").performClick()

    waitUntil { reader.currentPage.value == 1 }
    rule.onNodeWithTag("narration-prev-page").performClick()
    waitUntil { reader.currentPage.value == 0 }
    Thread.sleep(SETTLE_MS)
    assertEquals(bookA, session.state.value.bookId)
    assertEquals(NarrationStatus.PAUSED, session.state.value.snapshot.status)
  }

  @Test
  fun playStartsAtTheReaderPageWhileTheBookIsNotNarrated() {
    val book = importBook()
    val (reader, _) = show(book, openAt = 0)
    waitForTag("narration-bar")
    rule.onNodeWithTag("narration-next-page").performClick()
    waitUntil { reader.currentPage.value == 1 }
    assertNotEquals(book, session.state.value.bookId)

    play()

    waitUntil { heard(book) != null }
    assertEquals(1, heard(book)?.pageIndex)
    rule.onNodeWithTag("narration-next-sentence").assertIsEnabled()
  }

  @Test
  fun languageDetectionIsShownOnTheBar() {
    bar(NarrationUiState(bookId = "b", resolvingLanguage = true, snapshot = NarrationSnapshot(status = NarrationStatus.PREPARING)))

    rule
      .onNodeWithTag("narration-resolving-language")
      .assertIsDisplayed()
      .assert(hasText(context.getString(R.string.narration_resolving_language)))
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
  fun missingVoiceDownloadsWithProgressRetryAndStartsOnceInstalled() {
    var installed = false
    app.narrationHasVoiceOverride = { installed }
    val voice = FakeVoicePorts(ReaderNarration(app)) { installed }
    ports = voice
    val book = importBook()
    show(book)

    play()
    waitUntil { session.state.value.snapshot.error is NarrationError.NoVoice }
    waitForTag("missing-voice-dialog")
    rule.onNodeWithTag("missing-voice-download").performClick()
    assertEquals(1, voice.enqueued)

    voice.download.value = VoicePackDownload.Running(30)
    waitForTag("narration-voice-progress")
    voice.download.value = VoicePackDownload.Failed
    waitForTag("narration-download-voice-retry")
    rule.onNodeWithTag("narration-download-voice-retry").performClick()
    assertEquals(2, voice.enqueued)
    voice.download.value = VoicePackDownload.Running(80)
    waitForTag("narration-voice-progress")

    installed = true
    voice.download.value = null
    waitUntil { heard(book) != null }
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
  fun narrationBarLeavesMostOfAPhoneToTheBookAtLargeFont() {
    val snapshot =
      NarrationSnapshot(
        status = NarrationStatus.ERROR,
        error = NarrationError.TranslationFailed(2),
        notes = listOf(NarrationNote.NoTextPages(3, 9), NarrationNote.PageSkipped(2, NarrationError.TranslationFailed(2))),
        skipped = listOf(SkippedSegment("p3:s0", 3, SkipReason.SYNTHESIS)),
      )
    rule.setContent {
      ForcedSize(PHONE) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
          MaterialTheme {
            BoxWithConstraints {
              val barMax = maxHeight * BAR_SHARE
              Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth().testTag("book-area"))
                BarFor(
                  NarrationUiState(bookId = "b", voiceLanguage = "tr", snapshot = snapshot),
                  chip = FollowChip.FOLLOW,
                  maxHeight = barMax,
                )
              }
            }
          }
        }
      }
    }

    rule.onNodeWithTag("book-area").assertHeightIsAtLeast(PHONE.height / 2)
    rule.onNodeWithTag("narration-play").assertIsDisplayed()
    rule.onNodeWithTag("narration-next-sentence").assertIsDisplayed()
  }

  @Test
  fun paneScrollFromAScreenReaderStopsFollowButFollowingDoesNot() {
    var userScrolls = 0
    val sentences = (0 until PANE_SENTENCES).map { paneSegment(it, "Cümle $it, okunan sayfanın uzun bir satırı.") }
    var narrated by mutableStateOf("p0:s0")
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = PaneState.Ready(0, sentences, translating = false, ocrQualityLow = false),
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
          narratedId = narrated,
          follow = true,
          onUserScroll = { userScrolls++ },
        )
      }
    }

    // Following the narrated sentence far down scrolls the pane by itself.
    narrated = "p0:s${PANE_SENTENCES - 1}"
    waitUntil { narratedPaneNodes(active = true).any { it.boundsInRoot.height > 0f } }
    rule.waitForIdle()
    assertEquals(0, userScrolls)

    rule
      .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
      .onFirst()
      .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -SCROLL_PX) }
    waitUntil { userScrolls > 0 }
  }

  @Test
  fun missingPackIsOfferedWithoutChangingThePanels() {
    val book = importBook(viewMode = ViewMode.ORIGINAL)
    val offer = PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("tr", PACK_BYTES)))
    val (_, text) = show(book, packs = OfferingPacks(offer))

    text.downloadPack(MissingPackKind.TRANSLATION, "en")

    waitForTag("pane-pack-dialog")
    val stored = runBlocking { OkumaHaneDatabase.get(context).bookSettingsDao().get(book)?.viewMode }
    assertEquals(ViewMode.ORIGINAL.name, stored)
  }

  @Test
  fun turkishBookPlaysOriginal() {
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

  @Test
  fun systemBackWhilePlayingAsksAndContinueKeepsNarrationPlaying() {
    longSentence = { true }
    val book = playingBook()

    systemBack()
    waitForTag("narration-exit-dialog")
    rule.onNodeWithText(context.getString(R.string.narration_exit_title)).assertIsDisplayed()
    for (tag in listOf("narration-exit-continue", "narration-exit-stop", "narration-exit-stay", "narration-exit-remember")) {
      rule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
    }
    assertEquals(0, backs)

    rule.onNodeWithTag("narration-exit-continue").performClick()

    waitUntil { backs == 1 }
    waitUntil { nodes("narration-exit-dialog").isEmpty() }
    assertTrue(session.state.value.bookId == book && session.state.value.snapshot.status in PLAYING)
    assertEquals(NarrationExitChoice.ASK, NarrationPreferences(context).exitChoice)
  }

  @Test
  fun backArrowWhilePlayingAsksAndStopPausesAtTheHeardSentence() {
    longSentence = { true }
    val book = playingBook()
    val heardId = heard(book)!!.segmentId

    topBarBack()
    waitForTag("narration-exit-dialog")
    rule.onNodeWithTag("narration-exit-stop").performClick()

    waitUntil { backs == 1 }
    // The session takes the pause before the reader closes and applies it a moment later.
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }
    waitUntil { runBlocking { app.library.position(book) }?.segmentId == heardId }
    assertEquals(NarrationExitChoice.ASK, NarrationPreferences(context).exitChoice)
  }

  @Test
  fun stayKeepsTheReaderAndNarration() {
    longSentence = { true }
    val book = playingBook()

    systemBack()
    waitForTag("narration-exit-dialog")
    rule.onNodeWithTag("narration-exit-stay").performClick()

    waitUntil { nodes("narration-exit-dialog").isEmpty() }
    rule.waitForIdle()
    assertEquals(0, backs)
    assertTrue(session.state.value.bookId == book && session.state.value.snapshot.status in PLAYING)
  }

  @Test
  fun dontAskAgainIsRemembered() {
    longSentence = { true }
    playingBook()

    systemBack()
    waitForTag("narration-exit-dialog")
    rule.onNodeWithTag("narration-exit-remember").performClick()
    val checked = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
    rule.onNodeWithTag("narration-exit-remember").assert(checked)
    rule.onNodeWithTag("narration-exit-stop").performClick()
    waitUntil { backs == 1 }
    assertEquals(NarrationExitChoice.STOP, NarrationPreferences(context).exitChoice)
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    // The next book opened and played: leaving pauses and closes without asking.
    reopenPlaying()
    systemBack()
    waitUntil { backs == 2 }
    assertTrue(nodes("narration-exit-dialog").isEmpty())
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    // "Keep playing" stored: leaving closes the reader and narration goes on.
    NarrationPreferences(context).exitChoice = NarrationExitChoice.CONTINUE
    reopenPlaying()
    topBarBack()
    waitUntil { backs == 3 }
    assertTrue(nodes("narration-exit-dialog").isEmpty())
    assertTrue(session.state.value.snapshot.status in PLAYING)
  }

  @Test
  fun rotationKeepsTheOpenPromptAndItsBox() {
    longSentence = { true }
    val book = importBook()
    val (reader, text) = show(book, size = PHONE)
    play()
    waitUntil { heard(book) != null && session.state.value.snapshot.status in PLAYING }
    systemBack()
    waitForTag("narration-exit-dialog")
    rule.onNodeWithTag("narration-exit-remember").performClick()

    rule.activityRule.scenario.recreate()
    setActivityContent(reader, text, LANDSCAPE)

    waitForTag("narration-exit-dialog")
    rule
      .onNodeWithTag("narration-exit-remember")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    assertEquals(0, backs)
    rule.onNodeWithTag("narration-exit-stop").performClick()
    waitUntil { backs == 1 }
    assertEquals(NarrationExitChoice.STOP, NarrationPreferences(context).exitChoice)
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }
  }

  @Test
  fun promptClosesWhenNarrationIsPausedElsewhere() {
    longSentence = { true }
    playingBook()
    systemBack()
    waitForTag("narration-exit-dialog")

    // As from the notification or a headset button.
    session.pause()

    waitUntil { nodes("narration-exit-dialog").isEmpty() }
    assertEquals(0, backs)
  }

  @Test
  fun backIsInterceptedOnlyWhileThisBookPlays() {
    longSentence = { true }
    val book = importBook()
    show(book, size = PHONE)
    waitForTag("narration-play")
    assertEquals(false, backIntercepted())

    play()
    waitUntil { heard(book) != null && session.state.value.snapshot.status in PLAYING }
    assertEquals(true, backIntercepted())

    rule.onNodeWithTag("narration-play").performClick()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }
    assertEquals(false, backIntercepted())
  }

  @Test
  fun quickRepeatedBackClosesTheReaderOnce() {
    val book = importBook()
    show(book, size = PHONE)
    waitForTag("narration-play")

    topBarBack()
    topBarBack()
    rule.waitForIdle()

    assertEquals(1, backs)
  }

  @Test
  fun pausedNarrationLeavesWithoutAsking() {
    longSentence = { true }
    playingBook()
    rule.onNodeWithTag("narration-play").performClick()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    topBarBack()

    waitUntil { backs == 1 }
    rule.waitForIdle()
    assertTrue(nodes("narration-exit-dialog").isEmpty())
  }

  @Test
  fun anotherBooksNarrationLeavesWithoutAsking() {
    longSentence = { true }
    val other = importBook()
    runBlocking { session.startBook(other, NarrationStart(0, null)) }
    waitUntil { heard(other) != null && session.state.value.snapshot.status in PLAYING }
    show(importBook())

    topBarBack()

    waitUntil { backs == 1 }
    rule.waitForIdle()
    assertTrue(nodes("narration-exit-dialog").isEmpty())
    assertTrue(session.state.value.snapshot.status in PLAYING)
  }

  /** Opens a new book in the reader on a phone held upright and plays it until a sentence is heard. */
  private fun playingBook(): String {
    val book = importBook()
    show(book, size = PHONE)
    play()
    waitUntil { heard(book) != null && session.state.value.snapshot.status in PLAYING }
    return book
  }

  /** Opens another new book in the same activity and plays it until a sentence is heard. */
  private fun reopenPlaying() {
    val book = importBook()
    setActivityContent(readerViewModel(book), textViewModel(book, PanePacks.None), PHONE)
    play()
    waitUntil { heard(book) != null && session.state.value.snapshot.status in PLAYING }
  }

  /** Whether a Back press would go to the reader instead of closing the activity. */
  private fun backIntercepted(): Boolean {
    rule.waitForIdle()
    var enabled = false
    rule.activityRule.scenario.onActivity { enabled = it.onBackPressedDispatcher.hasEnabledCallbacks() }
    return enabled
  }

  /** Presses Back once the reader shows the latest narration state, as a user could at the earliest. */
  private fun systemBack() {
    rule.waitForIdle()
    rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
  }

  private fun topBarBack() {
    rule.onNodeWithContentDescription(context.getString(R.string.a11y_back)).performClick()
  }

  private fun bar(
    state: NarrationUiState,
    onChooseLanguage: () -> Unit = {},
  ) {
    rule.setContent { MaterialTheme { BarFor(state, onChooseLanguage = onChooseLanguage) } }
  }

  @Composable
  private fun BarFor(
    state: NarrationUiState,
    chip: FollowChip? = null,
    maxHeight: Dp = Dp.Unspecified,
    onChooseLanguage: () -> Unit = {},
    nowMs: () -> Long = { 0L },
  ) {
    NarrationBar(
      state = state,
      chip = chip,
      canReadFromSelection = chip != null,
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
      maxHeight = maxHeight,
      nowMs = nowMs,
    )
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
        SemanticsMatcher("narration box") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("narration-highlight-") == true },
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

  /**
   * Imports the test book with both panels shown (an untranslated book shows the page alone by
   * default). Each import gets its own last line, so a second book is not the same file as the
   * first and the library does not refuse it as already there.
   */
  private fun importBook(viewMode: ViewMode = ViewMode.BOTH): String =
    runBlocking {
      val pages = PAGES.dropLast(1) + (PAGES.last() + "\n\nKitap ${UUID.randomUUID().toString().take(8)}.")
      val pdf = TestPdfs.textPages(context, pages).also { tempFiles += it }
      val result = app.library.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "Başlıksız")
      val id = (result as ImportResult.Imported).bookId
      books += id
      OkumaHaneDatabase.get(context).bookSettingsDao().upsert(BookSettingsEntity(id, "tr", translate = false, viewMode = viewMode.name))
      id
    }

  private fun show(
    bookId: String,
    size: DpSize = LANDSCAPE,
    fontScale: Float? = null,
    packs: PanePacks = PanePacks.None,
    openAt: Int? = null,
  ): Pair<ReaderViewModel, BookTextViewModel> {
    val reader = readerViewModel(bookId, openAt)
    val text = textViewModel(bookId, packs)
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
            onBack = { backs++ },
            onRemoveFromLibrary = {},
            onOpenLanguageManager = {},
            narration = ports ?: rememberReaderNarration(),
            textViewModel = { _, _, _, _ -> text },
          )
        }
      }
    }
  }

  /** The reader of [bookId], opened on page [openAt] when given, else where the book was left. */
  private fun readerViewModel(
    bookId: String,
    openAt: Int? = null,
  ): ReaderViewModel {
    val saved = if (openAt == null) SavedStateHandle() else SavedStateHandle(mapOf("page" to openAt, "offset" to 0f))
    return provide { ReaderViewModel(bookId, app.library, app.bookText.documents, ReaderPreferences(context), saved, persistScope) }
  }

  private fun textViewModel(
    bookId: String,
    packs: PanePacks,
  ): BookTextViewModel =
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
        packs = packs,
      )
    }

  /** Offers [offer] for every pack request and starts nothing. */
  private class OfferingPacks(
    private val offer: PackOffer,
  ) : PanePacks {
    override fun offer(
      kind: MissingPackKind,
      sourceLanguage: String,
    ): PackOffer = offer

    override fun start(offer: PackOffer) = Unit

    override fun cancel(offer: PackOffer) = Unit

    override fun progress(offer: PackOffer): Flow<PackProgress> = emptyFlow()
  }

  /**
   * The app's narration with a voice pack that is always offered and a download the test drives
   * through [download]; [installed] says whether the voice is there.
   */
  private class FakeVoicePorts(
    private val base: ReaderNarration,
    private val installed: () -> Boolean,
  ) : ReaderNarrationPorts by base {
    val download = MutableStateFlow<VoicePackDownload?>(null)

    @Volatile var enqueued = 0

    override suspend fun voiceOffer(language: String) = ReaderVoiceOffer(language, "Türkçe", "fake-pack", PACK_BYTES, null)

    override fun download(offer: ReaderVoiceOffer): Boolean {
      enqueued++
      return true
    }

    override fun downloads(offer: ReaderVoiceOffer): Flow<VoicePackDownload?> = download

    override suspend fun hasVoice(language: String) = installed()

    fun release() = base.release()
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
    const val SAMPLE_RATE = 22050
    const val LONG_SECONDS = 60
    const val SCROLL_PX = 300f
    const val PANE_SENTENCES = 60
    const val PACK_BYTES = 1_000_000L

    /** Share of the window the reader gives the narration bar at most. */
    const val BAR_SHARE = 0.35f
    val LANDSCAPE = DpSize(1005.dp, 628.dp)
    val PHONE = DpSize(400.dp, 800.dp)
    val PLAYING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

    const val FIRST_SENTENCE = "Sabah erkenden liman sessizdi."
    const val LAST_FULL_START = "Yaşlı deniz feneri"
    const val CROSSING_START = "Martılar"
    const val PAGE_TWO_START = "Pazar"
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
