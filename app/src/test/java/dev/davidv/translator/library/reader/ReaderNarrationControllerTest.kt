package dev.davidv.translator.library.reader

import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationExitChoice
import dev.davidv.translator.library.narration.NarrationItem
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.ui.VoicePackDownload
import dev.davidv.translator.library.text.MissingPackKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderNarrationControllerTest {
  private class FakePorts : ReaderNarrationPorts {
    val mutableState = MutableStateFlow(NarrationUiState())
    override val state: StateFlow<NarrationUiState> = mutableState
    override var autoPageTurn = true
    override var exitChoice = NarrationExitChoice.ASK
    val calls = mutableListOf<String>()
    var startResult = NarrationRequestResult.ACCEPTED
    var commandResult = true

    /** While true, a pause never gets an answer from the session. */
    var pauseHangs = false
    var offer: ReaderVoiceOffer? = OFFER
    var downloadAccepted = true
    val downloadState = MutableStateFlow<VoicePackDownload?>(null)
    var voiceInstalled = false
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** Where narration of the book resumes, as the session reads it from the saved position. */
    var saved = NarrationStart(0, null)

    /** Applied to the state when a start is accepted, as the session would. */
    var onStart: (String, NarrationStart?) -> Unit = { _, _ -> }

    override suspend fun start(
      bookId: String,
      at: NarrationStart?,
    ): NarrationRequestResult {
      calls += "start:$bookId:$at"
      if (startResult == NarrationRequestResult.ACCEPTED) onStart(bookId, at)
      return startResult
    }

    override suspend fun pause(): Boolean {
      if (pauseHangs) awaitCancellation()
      return record("pause")
    }

    override suspend fun savedStart(bookId: String) = saved

    override suspend fun previousSentence() = record("previousSentence")

    override suspend fun nextSentence() = record("nextSentence")

    override suspend fun previousPage() = record("previousPage")

    override suspend fun nextPage() = record("nextPage")

    override suspend fun sleep(choice: SleepChoice?) = record("sleep:$choice")

    override suspend fun setReadMode(
      bookId: String,
      mode: ReadMode,
    ) {
      calls += "readMode:$bookId:$mode"
    }

    override suspend fun voiceOffer(language: String) = offer?.takeIf { it.language == language }

    override suspend fun voiceLanguageName(language: String) = "Türkçe"

    override fun download(offer: ReaderVoiceOffer): Boolean {
      calls += "download:${offer.packId}"
      return downloadAccepted
    }

    override fun downloads(offer: ReaderVoiceOffer): Flow<VoicePackDownload?> = downloadState

    override suspend fun hasVoice(language: String) = voiceInstalled

    override val voiceChanges: Flow<Unit> = changes

    private fun record(call: String): Boolean {
      calls += call
      return commandResult
    }
  }

  private val ports = FakePorts()

  // Not a child of the test, so its endless collectors do not keep the test running, and on the
  // test scheduler, so advanceUntilIdle runs its work.
  private var scope: CoroutineScope? = null

  @After
  fun tearDown() {
    scope?.cancel()
  }

  private fun TestScope.work(): CoroutineScope =
    scope ?: CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()).also {
      scope = it
    }

  private fun TestScope.controller(): ReaderNarrationController {
    val controller =
      ReaderNarrationController(
        BOOK,
        ports,
        work(),
        stateWaitMs = 1_000,
        installWaitMs = 5_000,
        appearWaitMs = APPEAR_WAIT_MS,
        pauseWaitMs = PAUSE_WAIT_MS,
      )
    runCurrent()
    return controller
  }

  private fun TestScope.messages(controller: ReaderNarrationController): List<ReaderNarrationMessage> {
    val received = mutableListOf<ReaderNarrationMessage>()
    work().launch { controller.messages.collect { received += it } }
    runCurrent()
    return received
  }

  private fun bound(
    status: NarrationStatus,
    error: NarrationError? = null,
    voiceLanguage: String? = "tr",
  ) {
    ports.mutableState.value =
      NarrationUiState(bookId = BOOK, voiceLanguage = voiceLanguage, snapshot = NarrationSnapshot(status = status, error = error))
  }

  @Test
  fun sentenceMovesDoNothingWhileThisBookIsNotNarrated() =
    runTest {
      ports.mutableState.value = NarrationUiState(bookId = "other", snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING))
      val controller = controller()

      controller.previousSentence()
      controller.nextSentence()
      advanceUntilIdle()

      assertEquals(emptyList<String>(), ports.calls)
    }

  @Test
  fun sentenceAndPageMovesOfThisBookGoThroughTheSession() =
    runTest {
      bound(NarrationStatus.PAUSED)
      val controller = controller()
      val turned = mutableListOf<Int>()

      controller.previousSentence()
      controller.nextSentence()
      controller.previousPage(readerPage = 4, pageCount = 9) { turned += it }
      controller.nextPage(readerPage = 4, pageCount = 9) { turned += it }
      advanceUntilIdle()

      assertEquals(listOf("previousSentence", "nextSentence", "previousPage", "nextPage"), ports.calls)
      assertEquals(emptyList<Int>(), turned)
    }

  @Test
  fun pageMovesWhileNotNarratedTurnOnlyTheReader() =
    runTest {
      ports.mutableState.value = NarrationUiState(bookId = "other", snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED))
      val controller = controller()
      val turned = mutableListOf<Int>()

      controller.previousPage(readerPage = 0, pageCount = 3) { turned += it }
      controller.previousPage(readerPage = 1, pageCount = 3) { turned += it }
      controller.nextPage(readerPage = 1, pageCount = 3) { turned += it }
      controller.nextPage(readerPage = 2, pageCount = 3) { turned += it }
      advanceUntilIdle()

      assertEquals(listOf(0, 0, 2, 2), turned)
      assertEquals(emptyList<String>(), ports.calls)
    }

  @Test
  fun playWhileNotNarratedStartsAtTheReaderPage() =
    runTest {
      ports.saved = NarrationStart(7, "p7:s2")
      val controller = controller()

      controller.playPause(readerPage = 3)
      advanceUntilIdle()

      assertEquals(listOf("start:$BOOK:${NarrationStart(3, null)}"), ports.calls)
    }

  @Test
  fun playWhileNotNarratedResumesTheSavedSentenceOnTheReaderPage() =
    runTest {
      ports.saved = NarrationStart(3, "p3:s2")
      val controller = controller()

      controller.playPause(readerPage = 3)
      advanceUntilIdle()

      assertEquals(listOf("start:$BOOK:null"), ports.calls)
    }

  @Test
  fun playOfPausedNarrationOfThisBookResumesIt() =
    runTest {
      ports.saved = NarrationStart(7, "p7:s2")
      bound(NarrationStatus.PAUSED)
      val controller = controller()

      controller.playPause(readerPage = 3)
      advanceUntilIdle()

      assertEquals(listOf("start:$BOOK:null"), ports.calls)
    }

  @Test
  fun playOfPausedNarrationAfterTurningAwayReadsTheShownPage() =
    runTest {
      ports.mutableState.value =
        NarrationUiState(bookId = BOOK, voiceLanguage = "tr", snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED, active = item(13)))
      val controller = controller()

      controller.playPause(readerPage = 29)
      advanceUntilIdle()

      assertEquals(listOf("start:$BOOK:${NarrationStart(29, null)}"), ports.calls)
    }

  @Test
  fun playOfPausedNarrationOnItsOwnPageResumesTheSentence() =
    runTest {
      ports.mutableState.value =
        NarrationUiState(bookId = BOOK, voiceLanguage = "tr", snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED, active = item(13)))
      val controller = controller()

      controller.playPause(readerPage = 13)
      advanceUntilIdle()

      assertEquals(listOf("start:$BOOK:null"), ports.calls)
    }

  private fun item(page: Int) = NarrationItem("p$page:s4", page, 4, "text", "tr", emptyList())

  @Test
  fun refusedRequestsSayWhy() =
    runTest {
      val controller = controller()
      val received = messages(controller)

      ports.startResult = NarrationRequestResult.BLOCKED
      controller.playPause(readerPage = 0)
      advanceUntilIdle()
      ports.startResult = NarrationRequestResult.NO_FOCUS
      controller.start(null)
      advanceUntilIdle()
      ports.startResult = NarrationRequestResult.FAILED
      controller.start(null)
      advanceUntilIdle()
      bound(NarrationStatus.PLAYING)
      ports.commandResult = false
      controller.nextSentence()
      advanceUntilIdle()

      assertEquals(
        listOf(
          ReaderNarrationMessage.Blocked,
          ReaderNarrationMessage.NoFocus,
          ReaderNarrationMessage.CommandFailed,
          ReaderNarrationMessage.CommandFailed,
        ),
        received,
      )
    }

  @Test
  fun playPausesRunningNarrationOfThisBook() =
    runTest {
      bound(NarrationStatus.PLAYING)
      val controller = controller()

      controller.playPause(readerPage = 0)
      advanceUntilIdle()

      assertEquals(listOf("pause"), ports.calls)
    }

  @Test
  fun unknownLanguageAsksForIt() =
    runTest {
      ports.onStart = { _, _ -> bound(NarrationStatus.IDLE, voiceLanguage = null) }
      val controller = controller()
      var asked = 0
      work().launch { controller.askLanguage.collect { asked++ } }
      runCurrent()

      controller.playPause(readerPage = 0)
      advanceUntilIdle()

      assertEquals(1, asked)
    }

  @Test
  fun missingVoiceOffersItsPack() =
    runTest {
      val controller = controller()

      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      advanceUntilIdle()

      assertEquals(OFFER, controller.voice.value?.offer)
      assertTrue(controller.voice.value!!.dialog)
    }

  @Test
  fun installedVoiceStartsAgainAtTheSamePlace() =
    runTest {
      val at = NarrationStart(3, "p3:s2")
      ports.onStart = { _, _ -> bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr")) }
      val controller = controller()
      controller.start(at)
      advanceUntilIdle()

      controller.downloadVoice()
      ports.downloadState.value = VoicePackDownload.Running(40)
      runCurrent()
      assertEquals(VoicePackDownload.Running(40), controller.voice.value?.download)
      assertFalse(controller.voice.value!!.dialog)

      ports.onStart = { _, _ -> bound(NarrationStatus.PLAYING) }
      ports.voiceInstalled = true
      ports.downloadState.value = null
      advanceUntilIdle()

      assertEquals(listOf("start:$BOOK:$at", "download:dfki", "start:$BOOK:$at"), ports.calls)
      assertNull(controller.voice.value)
    }

  @Test
  fun installedVoiceClosesTheDialogEvenWhileTheSessionStillReportsItMissing() =
    runTest {
      val at = NarrationStart(3, "p3:s2")
      ports.onStart = { _, _ -> bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr")) }
      val controller = controller()
      controller.start(at)
      advanceUntilIdle()
      controller.downloadVoice()
      ports.downloadState.value = VoicePackDownload.Running(40)
      runCurrent()

      // The session takes the new start but publishes the playing state only a moment later.
      ports.onStart = { _, _ -> }
      ports.voiceInstalled = true
      ports.downloadState.value = null
      advanceUntilIdle()

      assertNull(controller.voice.value)
    }

  @Test
  fun installedPackStartsNarrationAgainAfterAMissingPackStop() =
    runTest {
      val at = NarrationStart(0, null)
      ports.onStart = { _, _ -> bound(NarrationStatus.ERROR, NarrationError.MissingPack(MissingPackKind.TRANSLATION, "de")) }
      val controller = controller()
      controller.start(at)
      advanceUntilIdle()

      ports.onStart = { _, _ -> bound(NarrationStatus.PLAYING) }
      controller.packInstalled()
      advanceUntilIdle()

      assertEquals(listOf("start:$BOOK:$at", "start:$BOOK:$at"), ports.calls)
    }

  @Test
  fun installedPackLeavesNarrationAloneWithoutAMissingPackStop() =
    runTest {
      bound(NarrationStatus.PAUSED)
      val controller = controller()

      controller.packInstalled()
      advanceUntilIdle()

      assertEquals(emptyList<String>(), ports.calls)
    }

  @Test
  fun failedDownloadCanBeStartedAgain() =
    runTest {
      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      val controller = controller()
      advanceUntilIdle()

      controller.downloadVoice()
      ports.downloadState.value = VoicePackDownload.Running(10)
      runCurrent()
      ports.downloadState.value = VoicePackDownload.Failed
      advanceUntilIdle()
      assertEquals(VoicePackDownload.Failed, controller.voice.value?.download)

      // The bar's action retries a failed download at once.
      ports.downloadState.value = null
      controller.onVoiceAction()
      ports.downloadState.value = VoicePackDownload.Running(5)
      runCurrent()

      assertEquals(listOf("download:dfki", "download:dfki"), ports.calls)
      assertEquals(VoicePackDownload.Running(5), controller.voice.value?.download)
    }

  @Test
  fun failureLeftFromTheLastAttemptDoesNotEndTheRetry() =
    runTest {
      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      val controller = controller()
      advanceUntilIdle()
      controller.downloadVoice()
      ports.downloadState.value = VoicePackDownload.Running(10)
      runCurrent()
      ports.downloadState.value = VoicePackDownload.Failed
      advanceUntilIdle()

      // The download list still reports the old failure when the retry is queued.
      controller.onVoiceAction()
      runCurrent()
      assertEquals(VoicePackDownload.Running(0), controller.voice.value?.download)
      ports.downloadState.value = VoicePackDownload.Running(80)
      runCurrent()

      assertEquals(VoicePackDownload.Running(80), controller.voice.value?.download)
    }

  @Test
  fun cancelledDownloadLetsTheUserDownloadAgain() =
    runTest {
      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      val controller = controller()
      advanceUntilIdle()

      controller.downloadVoice()
      ports.downloadState.value = VoicePackDownload.Running(10)
      runCurrent()
      ports.downloadState.value = null
      advanceUntilIdle()

      assertNull(controller.voice.value?.download)
      assertEquals(listOf("download:dfki"), ports.calls)
      controller.onVoiceAction()
      assertTrue(controller.voice.value!!.dialog)
    }

  @Test
  fun queuedDownloadThatNeverAppearsFails() =
    runTest {
      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      val controller = controller()
      advanceUntilIdle()

      controller.downloadVoice()
      advanceTimeBy(APPEAR_WAIT_MS - 1)
      runCurrent()
      assertEquals(VoicePackDownload.Running(0), controller.voice.value?.download)
      advanceTimeBy(2)
      runCurrent()

      assertEquals(VoicePackDownload.Failed, controller.voice.value?.download)
      controller.onVoiceAction()
      assertEquals(listOf("download:dfki", "download:dfki"), ports.calls)
    }

  @Test
  fun refusedEnqueueShowsAFailedDownload() =
    runTest {
      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      ports.downloadAccepted = false
      val controller = controller()
      advanceUntilIdle()

      controller.downloadVoice()
      advanceUntilIdle()

      assertEquals(VoicePackDownload.Failed, controller.voice.value?.download)
    }

  @Test
  fun dismissedDialogOpensAgainFromTheBar() =
    runTest {
      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      val controller = controller()
      advanceUntilIdle()

      controller.dismissVoiceDialog()
      assertFalse(controller.voice.value!!.dialog)
      controller.onVoiceAction()

      assertTrue(controller.voice.value!!.dialog)
    }

  @Test
  fun languageWithoutPackSaysSo() =
    runTest {
      ports.offer = null
      bound(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
      val controller = controller()
      val received = messages(controller)
      advanceUntilIdle()

      assertFalse(controller.voice.value!!.dialog)
      controller.onVoiceAction()
      advanceUntilIdle()

      assertEquals(listOf(ReaderNarrationMessage.NoVoicePack("Türkçe")), received)
    }

  @Test
  fun retryAndReadOriginalStartAtTheFailedPage() =
    runTest {
      bound(NarrationStatus.ERROR, NarrationError.TranslationFailed(6))
      val controller = controller()

      controller.retry()
      advanceUntilIdle()
      controller.readOriginal()
      advanceUntilIdle()

      assertEquals(
        listOf(
          "start:$BOOK:${NarrationStart(6, null)}",
          "readMode:$BOOK:${ReadMode.ORIGINAL}",
          "start:$BOOK:${NarrationStart(6, null)}",
        ),
        ports.calls,
      )
    }

  private fun TestScope.exits(controller: ReaderNarrationController): MutableList<Unit> {
    val received = mutableListOf<Unit>()
    work().launch { controller.exits.collect { received += it } }
    runCurrent()
    return received
  }

  @Test
  fun leavingWhileThisBookPlaysAsks() =
    runTest {
      for (status in listOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)) {
        bound(status)
        val controller = controller()
        val left = exits(controller)

        controller.requestExit()
        advanceUntilIdle()

        assertTrue("$status", controller.exitPrompt.value)
        assertEquals("$status", 0, left.size)
        controller.stayInBook()
        scope?.cancel()
        scope = null
      }
      assertEquals(emptyList<String>(), ports.calls)
    }

  @Test
  fun leavingWhileNotPlayingHereLeavesAtOnce() =
    runTest {
      val others =
        listOf(
          NarrationUiState(bookId = BOOK, snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED)),
          NarrationUiState(bookId = BOOK, snapshot = NarrationSnapshot(status = NarrationStatus.IDLE)),
          NarrationUiState(bookId = "other", snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING)),
          NarrationUiState(),
        )
      for (state in others) {
        ports.mutableState.value = state
        val controller = controller()
        val left = exits(controller)

        controller.requestExit()
        advanceUntilIdle()

        assertFalse("$state", controller.exitPrompt.value)
        assertEquals("$state", 1, left.size)
        scope?.cancel()
        scope = null
      }
      assertEquals(emptyList<String>(), ports.calls)
    }

  @Test
  fun continueLeavesWithoutPausing() =
    runTest {
      bound(NarrationStatus.PLAYING)
      val controller = controller()
      val left = exits(controller)
      controller.requestExit()

      controller.leaveAndContinue(remember = false)
      advanceUntilIdle()

      assertFalse(controller.exitPrompt.value)
      assertEquals(1, left.size)
      assertEquals(emptyList<String>(), ports.calls)
      assertEquals(NarrationExitChoice.ASK, ports.exitChoice)
    }

  @Test
  fun stopPausesThenLeaves() =
    runTest {
      bound(NarrationStatus.PLAYING)
      val controller = controller()
      val left = exits(controller)
      controller.requestExit()

      controller.leaveAndStop(remember = false)
      advanceUntilIdle()

      assertFalse(controller.exitPrompt.value)
      assertEquals(listOf("pause"), ports.calls)
      assertEquals(1, left.size)
      assertEquals(NarrationExitChoice.ASK, ports.exitChoice)
    }

  @Test
  fun stopThatTheSessionRefusesStaysAndSaysSo() =
    runTest {
      bound(NarrationStatus.PLAYING)
      ports.commandResult = false
      val controller = controller()
      val left = exits(controller)
      val received = messages(controller)
      controller.requestExit()

      controller.leaveAndStop(remember = true)
      advanceUntilIdle()

      assertEquals(0, left.size)
      assertEquals(listOf(ReaderNarrationMessage.CommandFailed), received)
      assertEquals(NarrationExitChoice.ASK, ports.exitChoice)
    }

  @Test
  fun leaveRequestsWhileStoppingCloseTheReaderOnce() =
    runTest {
      bound(NarrationStatus.PLAYING)
      ports.exitChoice = NarrationExitChoice.STOP
      val controller = controller()
      val left = exits(controller)

      controller.requestExit()
      controller.requestExit()
      controller.leaveAndStop(remember = false)
      advanceUntilIdle()

      assertEquals(listOf("pause"), ports.calls)
      assertEquals(1, left.size)
    }

  @Test
  fun stayClosesThePromptAndKeepsPlaying() =
    runTest {
      bound(NarrationStatus.PLAYING)
      val controller = controller()
      val left = exits(controller)
      controller.requestExit()

      controller.stayInBook()
      advanceUntilIdle()

      assertFalse(controller.exitPrompt.value)
      assertEquals(0, left.size)
      assertEquals(emptyList<String>(), ports.calls)
    }

  @Test
  fun rememberedAnswersAreStoredAndUsedNextTime() =
    runTest {
      bound(NarrationStatus.PLAYING)
      val first = controller()
      val firstLeft = exits(first)
      first.requestExit()
      first.leaveAndContinue(remember = true)
      advanceUntilIdle()
      assertEquals(NarrationExitChoice.CONTINUE, ports.exitChoice)
      assertEquals(1, firstLeft.size)

      // The book opened again: the stored answer applies without asking.
      val second = controller()
      val secondLeft = exits(second)
      second.requestExit()
      advanceUntilIdle()
      assertFalse(second.exitPrompt.value)
      assertEquals(1, secondLeft.size)
      assertEquals(emptyList<String>(), ports.calls)

      ports.exitChoice = NarrationExitChoice.ASK
      val third = controller()
      exits(third)
      third.requestExit()
      assertTrue(third.exitPrompt.value)
      third.leaveAndStop(remember = true)
      advanceUntilIdle()
      assertEquals(NarrationExitChoice.STOP, ports.exitChoice)
      ports.calls.clear()

      val fourth = controller()
      val fourthLeft = exits(fourth)
      fourth.requestExit()
      advanceUntilIdle()
      assertFalse(fourth.exitPrompt.value)
      assertEquals(listOf("pause"), ports.calls)
      assertEquals(1, fourthLeft.size)
    }

  @Test
  fun everyExitPathClosesTheReaderOnce() =
    runTest {
      ports.mutableState.value = NarrationUiState()
      val idle = controller()
      val idleLeft = exits(idle)
      idle.requestExit()
      idle.requestExit()
      advanceUntilIdle()
      assertEquals(1, idleLeft.size)

      bound(NarrationStatus.PLAYING)
      val playing = controller()
      val playingLeft = exits(playing)
      playing.requestExit()
      playing.leaveAndContinue(remember = false)
      playing.leaveAndContinue(remember = false)
      playing.leaveAndStop(remember = false)
      playing.requestExit()
      advanceUntilIdle()
      assertEquals(1, playingLeft.size)
      assertEquals(emptyList<String>(), ports.calls)
      assertFalse(playing.exitPrompt.value)
    }

  @Test
  fun pauseWithoutAnswerKeepsTheReaderAndCanBeTriedAgain() =
    runTest {
      bound(NarrationStatus.PLAYING)
      ports.pauseHangs = true
      val controller = controller()
      val left = exits(controller)
      val received = messages(controller)

      controller.requestExit()
      controller.leaveAndStop(remember = true)
      advanceTimeBy(PAUSE_WAIT_MS - 1)
      runCurrent()
      assertEquals(emptyList<ReaderNarrationMessage>(), received)
      advanceTimeBy(2)
      runCurrent()

      assertEquals(listOf(ReaderNarrationMessage.CommandFailed), received)
      assertEquals(0, left.size)
      assertEquals(NarrationExitChoice.ASK, ports.exitChoice)

      ports.pauseHangs = false
      controller.requestExit()
      assertTrue(controller.exitPrompt.value)
      controller.leaveAndStop(remember = false)
      advanceUntilIdle()
      assertEquals(1, left.size)
    }

  @Test
  fun rememberBoxStartsClearedEachTimeThePromptOpens() =
    runTest {
      bound(NarrationStatus.PLAYING)
      val controller = controller()
      controller.requestExit()
      assertFalse(controller.exitRemember.value)

      controller.setExitRemember(true)
      assertTrue(controller.exitRemember.value)
      controller.stayInBook()
      controller.requestExit()

      assertTrue(controller.exitPrompt.value)
      assertFalse(controller.exitRemember.value)
    }

  @Test
  fun promptClosesWhenNarrationStopsPlaying() =
    runTest {
      for (after in listOf(
        NarrationUiState(bookId = BOOK, snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED)),
        NarrationUiState(bookId = "other", snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING)),
        NarrationUiState(),
      )) {
        bound(NarrationStatus.PLAYING)
        val controller = controller()
        val left = exits(controller)
        controller.requestExit()
        assertTrue(controller.exitPrompt.value)

        ports.mutableState.value = after
        runCurrent()

        assertFalse("$after", controller.exitPrompt.value)
        assertEquals("$after", 0, left.size)
        scope?.cancel()
        scope = null
      }
    }

  @Test
  fun storedChoiceDoesNotApplyWhileNotPlayingHere() =
    runTest {
      bound(NarrationStatus.PAUSED)
      ports.exitChoice = NarrationExitChoice.STOP
      val controller = controller()
      val left = exits(controller)

      controller.requestExit()
      advanceUntilIdle()

      assertEquals(emptyList<String>(), ports.calls)
      assertEquals(1, left.size)
    }

  @Test
  fun narratingHereMeansThisBookIsRunning() {
    assertTrue(narratingHere(NarrationUiState(bookId = BOOK, snapshot = NarrationSnapshot(status = NarrationStatus.BUFFERING)), BOOK))
    assertFalse(narratingHere(NarrationUiState(bookId = BOOK, snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED)), BOOK))
    assertFalse(narratingHere(NarrationUiState(bookId = "other", snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING)), BOOK))
  }

  private companion object {
    const val BOOK = "b1"
    const val APPEAR_WAIT_MS = 10_000L
    const val PAUSE_WAIT_MS = 3_000L
    val OFFER = ReaderVoiceOffer(language = "tr", languageName = "Türkçe", packId = "dfki", sizeBytes = 60_000_000, licenseRes = null)
  }
}
