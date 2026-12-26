package dev.davidv.translator.library.reader

import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationExitChoice
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.ui.VoicePackDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A voice pack the reader can offer for [language]: pack [packId] of [sizeBytes] under [licenseRes]. */
data class ReaderVoiceOffer(
  val language: String,
  val languageName: String,
  val packId: String,
  val sizeBytes: Long,
  val licenseRes: Int?,
)

/**
 * The app's narration as the reader uses it. Starts and page, sentence and timer requests go
 * through the media session, so its service starts and its notification shows; each reports
 * what the session did with it.
 */
interface ReaderNarrationPorts {
  val state: StateFlow<NarrationUiState>

  /** Whether the reader turns pages with narration; stored on the device. */
  var autoPageTurn: Boolean

  /** What leaving the reader of the book being narrated does; stored on the device. */
  var exitChoice: NarrationExitChoice

  suspend fun start(
    bookId: String,
    at: NarrationStart?,
  ): NarrationRequestResult

  suspend fun pause(): Boolean

  /** Where narration of [bookId] resumes: the sentence saved with its reading position. */
  suspend fun savedStart(bookId: String): NarrationStart

  suspend fun previousSentence(): Boolean

  suspend fun nextSentence(): Boolean

  suspend fun previousPage(): Boolean

  suspend fun nextPage(): Boolean

  suspend fun sleep(choice: SleepChoice?): Boolean

  suspend fun setReadMode(
    bookId: String,
    mode: ReadMode,
  )

  /** The default voice pack of [language], or null when the catalog has none. */
  suspend fun voiceOffer(language: String): ReaderVoiceOffer?

  suspend fun voiceLanguageName(language: String): String

  /** Queues the download of [offer]; false when it could not be queued. */
  fun download(offer: ReaderVoiceOffer): Boolean

  /** The download of [offer]: null while none is queued or running, which is also how a finished or cancelled one ends. */
  fun downloads(offer: ReaderVoiceOffer): Flow<VoicePackDownload?>

  suspend fun hasVoice(language: String): Boolean

  /** Emits when the installed voices may have changed. */
  val voiceChanges: Flow<Unit>
}

/** A short message the reader shows after a narration request. */
sealed interface ReaderNarrationMessage {
  /** The session did not take the request. */
  data object CommandFailed : ReaderNarrationMessage

  /** Something (the live camera) keeps narration paused. */
  data object Blocked : ReaderNarrationMessage

  /** Audio focus was not granted. */
  data object NoFocus : ReaderNarrationMessage

  /** The catalog has no voice pack for the language named [languageName]. */
  data class NoVoicePack(
    val languageName: String,
  ) : ReaderNarrationMessage
}

/**
 * The missing voice of [language]: its pack [offer] (null when the catalog has none), whether
 * the download confirmation is open ([dialog]) and the state of its download.
 */
data class ReaderVoiceUi(
  val language: String,
  val offer: ReaderVoiceOffer?,
  val dialog: Boolean,
  val download: VoicePackDownload?,
)

/**
 * What the reader of [bookId] asks of narration. Holds what must outlive a screen rotation: the
 * place of the last start, the missing voice and its download.
 *
 * While narration reads another book (or none), page moves turn only the reader, sentence moves
 * do nothing and play starts this book at the reader's page. A missing voice opens its download
 * confirmation once per failure; a confirmed download is followed, and once the voice is
 * installed narration starts again where the last start asked. A failed or cancelled download
 * can be started again from the bar. A start that leaves the book without a known language asks
 * for it ([askLanguage]). Refused requests are reported in [messages].
 *
 * Leaving the reader ([requestExit]) while this book is heard follows the stored
 * [NarrationExitChoice]: it asks ([exitPrompt]), lets narration go on, or pauses it first. In
 * every other case the reader closes at once. [exits] emits when the reader may close, at most
 * once for the life of the controller, so taps that arrive together close the reader once. The
 * prompt closes by itself when narration of this book stops playing while it is open.
 */
class ReaderNarrationController(
  private val bookId: String,
  private val ports: ReaderNarrationPorts,
  private val scope: CoroutineScope,
  private val stateWaitMs: Long = STATE_WAIT_MS,
  private val installWaitMs: Long = INSTALL_WAIT_MS,
  private val appearWaitMs: Long = APPEAR_WAIT_MS,
  private val pauseWaitMs: Long = PAUSE_WAIT_MS,
) {
  private val mutableVoice = MutableStateFlow<ReaderVoiceUi?>(null)

  /** The missing voice of this book, or null when narration has a voice. */
  val voice: StateFlow<ReaderVoiceUi?> = mutableVoice.asStateFlow()

  private val mutableMessages = MutableSharedFlow<ReaderNarrationMessage>(extraBufferCapacity = MESSAGE_BUFFER)
  val messages: SharedFlow<ReaderNarrationMessage> = mutableMessages.asSharedFlow()

  private val mutableAskLanguage = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  val askLanguage: SharedFlow<Unit> = mutableAskLanguage.asSharedFlow()

  private val mutableExitPrompt = MutableStateFlow(false)

  /** True while the reader asks what leaving does to narration. */
  val exitPrompt: StateFlow<Boolean> = mutableExitPrompt.asStateFlow()

  private val mutableExitRemember = MutableStateFlow(false)

  /** The prompt's "do not ask again" box; held here so it survives rotation with the prompt. */
  val exitRemember: StateFlow<Boolean> = mutableExitRemember.asStateFlow()

  // Buffered, so a close asked during a configuration change is delivered to the next screen.
  private val exitChannel = Channel<Unit>(Channel.BUFFERED)

  /** Emits once, when the reader may close. */
  val exits: Flow<Unit> = exitChannel.receiveAsFlow()

  private var stopping: Job? = null
  private var left = false
  private var lastStart: NarrationStart? = null
  private var dismissed: String? = null
  private var watch: Job? = null

  init {
    scope.launch {
      ports.state
        .map { state -> (state.takeIf { it.bookId == bookId }?.snapshot?.error as? NarrationError.NoVoice)?.language }
        .distinctUntilChanged()
        .collect { language -> onMissingVoice(language) }
    }
    // The question no longer applies once narration of this book stops playing.
    scope.launch {
      ports.state
        .map { narratingHere(it, bookId) }
        .distinctUntilChanged()
        .collect { narrating -> if (!narrating) mutableExitPrompt.value = false }
    }
  }

  /** True while narration reads this book. */
  val bound: Boolean get() = ports.state.value.bookId == bookId

  /**
   * Pauses running narration of this book and plays it on otherwise. Play reads the page the
   * reader shows: paused narration resumes its sentence when that sentence is on [readerPage] and
   * starts at the first sentence of [readerPage] when the reader was turned elsewhere. While this
   * book is not narrated, play starts at [readerPage]: at the saved sentence when it is on that
   * page, else at the page's first sentence.
   */
  fun playPause(readerPage: Int) {
    val active = ports.state.value.snapshot.active
    when {
      narratingHere(ports.state.value, bookId) -> send { ports.pause() }
      bound && active != null && active.pageIndex != readerPage -> start(NarrationStart(readerPage, null))
      bound -> start(null)
      else ->
        scope.launch {
          val saved = ports.savedStart(bookId)
          start(if (saved.pageIndex == readerPage) null else NarrationStart(readerPage, null))
        }
    }
  }

  /**
   * The user leaves the reader. While this book is heard the stored choice decides: the prompt
   * opens, the reader closes with narration going on, or narration is paused before it closes.
   * Otherwise the reader closes at once.
   */
  fun requestExit() {
    if (left || stopping?.isActive == true) return
    if (!narratingHere(ports.state.value, bookId)) {
      leave()
      return
    }
    when (ports.exitChoice) {
      NarrationExitChoice.ASK -> {
        mutableExitRemember.value = false
        mutableExitPrompt.value = true
      }
      NarrationExitChoice.CONTINUE -> leave()
      NarrationExitChoice.STOP -> leaveAndStop(remember = false)
    }
  }

  /** Closes the reader with narration going on; [remember] stores this as the answer from now on. */
  fun leaveAndContinue(remember: Boolean) {
    if (left) return
    if (remember) ports.exitChoice = NarrationExitChoice.CONTINUE
    mutableExitPrompt.value = false
    leave()
  }

  /**
   * Pauses narration through the session, which keeps the sentence as the reading position, then
   * closes the reader; [remember] stores this as the answer from now on. A pause the session
   * refuses or does not answer within pauseWaitMs keeps the reader open, stores nothing and is
   * reported in [messages]; leaving can then be tried again. Requests to leave while the pause is
   * pending are ignored, so the reader closes once.
   */
  fun leaveAndStop(remember: Boolean) {
    mutableExitPrompt.value = false
    if (left || stopping?.isActive == true) return
    stopping =
      scope.launch {
        try {
          if (withTimeoutOrNull(pauseWaitMs) { ports.pause() } != true) {
            mutableMessages.emit(ReaderNarrationMessage.CommandFailed)
            return@launch
          }
          if (remember) ports.exitChoice = NarrationExitChoice.STOP
          leave()
        } finally {
          stopping = null
        }
      }
  }

  fun setExitRemember(value: Boolean) {
    mutableExitRemember.value = value
  }

  /** Closes the prompt; the reader stays open and narration goes on. */
  fun stayInBook() {
    mutableExitPrompt.value = false
  }

  private fun leave() {
    if (left) return
    left = true
    exitChannel.trySend(Unit)
  }

  /** Starts this book at [at], or where it stopped when null. */
  fun start(at: NarrationStart?) {
    lastStart = at
    dismissed = null
    scope.launch {
      val result = ports.start(bookId, at)
      report(result)
      if (result != NarrationRequestResult.ACCEPTED) return@launch
      val state = withTimeoutOrNull(stateWaitMs) { ports.state.first { it.bookId == bookId } } ?: return@launch
      val snapshot = state.snapshot
      when {
        state.voiceLanguage == null && snapshot.error == null && snapshot.status == NarrationStatus.IDLE -> mutableAskLanguage.tryEmit(Unit)
        // The same failure again leaves the state as it was; the confirmation is offered again.
        snapshot.error is NarrationError.NoVoice -> onMissingVoice((snapshot.error as NarrationError.NoVoice).language)
      }
    }
  }

  /** Moves narration of this book one sentence back; does nothing while it is not narrated. */
  fun previousSentence() {
    if (bound) send { ports.previousSentence() }
  }

  /** Moves narration of this book one sentence on; does nothing while it is not narrated. */
  fun nextSentence() {
    if (bound) send { ports.nextSentence() }
  }

  /**
   * Moves narration of this book one page back; while it is not narrated, only the reader turns
   * to the page before [readerPage] through [turnReader], with no audio.
   */
  fun previousPage(
    readerPage: Int,
    pageCount: Int,
    turnReader: (Int) -> Unit,
  ) {
    if (bound) send { ports.previousPage() } else turnReader((readerPage - 1).coerceIn(0, lastPage(pageCount)))
  }

  /**
   * Moves narration of this book one page on; while it is not narrated, only the reader turns to
   * the page after [readerPage] through [turnReader], with no audio.
   */
  fun nextPage(
    readerPage: Int,
    pageCount: Int,
    turnReader: (Int) -> Unit,
  ) {
    if (bound) send { ports.nextPage() } else turnReader((readerPage + 1).coerceIn(0, lastPage(pageCount)))
  }

  fun sleep(choice: SleepChoice?) = send { ports.sleep(choice) }

  /**
   * A pack download for this book ended. Narration that stopped for a missing pack starts again
   * at the place of the last start, as after a voice download; otherwise nothing changes.
   */
  fun packInstalled() {
    val error = ports.state.value.takeIf { it.bookId == bookId }?.snapshot?.error
    if (error is NarrationError.MissingPack) start(lastStart)
  }

  /** Starts again where narration failed: the failed page, else the place of the last start. */
  fun retry() = start(failedPageStart() ?: lastStart)

  /** Reads the book's own text from now on and starts again where narration failed. */
  fun readOriginal() {
    val at = failedPageStart() ?: lastStart
    scope.launch {
      ports.setReadMode(bookId, ReadMode.ORIGINAL)
      start(at)
    }
  }

  /**
   * The bar's voice action: a failed download starts again at once; otherwise the confirmation
   * opens, or, without a pack in the catalog, a message says so. Nothing happens while it runs.
   */
  fun onVoiceAction() {
    val voice = mutableVoice.value ?: return
    when {
      voice.download is VoicePackDownload.Running -> Unit
      voice.download is VoicePackDownload.Failed && voice.offer != null -> downloadVoice()
      voice.offer == null ->
        scope.launch {
          mutableMessages.emit(
            ReaderNarrationMessage.NoVoicePack(ports.voiceLanguageName(voice.language)),
          )
        }
      else -> mutableVoice.value = voice.copy(dialog = true, download = null)
    }
  }

  fun dismissVoiceDialog() {
    val voice = mutableVoice.value ?: return
    dismissed = voice.language
    mutableVoice.value = voice.copy(dialog = false)
  }

  /** Queues the missing voice's pack and follows its download. */
  fun downloadVoice() {
    val voice = mutableVoice.value ?: return
    val offer = voice.offer ?: return
    if (voice.download is VoicePackDownload.Running) return
    if (!ports.download(offer)) {
      mutableVoice.value = voice.copy(dialog = false, download = VoicePackDownload.Failed)
      return
    }
    mutableVoice.value = voice.copy(dialog = false, download = VoicePackDownload.Running(0))
    watch?.cancel()
    watch = scope.launch { follow(offer) }
  }

  private suspend fun follow(offer: ReaderVoiceOffer) {
    // The download list may still hold the failure of the previous attempt, and the new download
    // may enter it only after the enqueue returns. So the download counts as started once it
    // runs (a queued one counts as running) and as ended only after that. One that never runs
    // within appearWaitMs has failed and can be retried.
    val started =
      withTimeoutOrNull(appearWaitMs) {
        ports.downloads(offer).first { it is VoicePackDownload.Running || ports.hasVoice(offer.language) }
        true
      } ?: false
    if (!started) {
      updateDownload(offer.language, VoicePackDownload.Failed)
      return
    }
    val end =
      if (ports.hasVoice(offer.language)) {
        null
      } else {
        ports
          .downloads(offer)
          .onEach { status -> if (status is VoicePackDownload.Running) updateDownload(offer.language, status) }
          .first { it !is VoicePackDownload.Running }
      }
    if (end == VoicePackDownload.Failed) {
      updateDownload(offer.language, VoicePackDownload.Failed)
      return
    }
    // The catalog may publish the new voice a moment after the download leaves the list.
    val installed =
      ports.hasVoice(offer.language) ||
        withTimeoutOrNull(installWaitMs) { ports.voiceChanges.first { ports.hasVoice(offer.language) } } != null
    if (installed) {
      mutableVoice.value = null
      start(lastStart)
    } else {
      updateDownload(offer.language, null)
    }
  }

  private fun updateDownload(
    language: String,
    download: VoicePackDownload?,
  ) {
    val voice = mutableVoice.value ?: return
    if (voice.language == language) mutableVoice.value = voice.copy(download = download)
  }

  private suspend fun onMissingVoice(reported: String?) {
    val current = mutableVoice.value
    // The session may still report a voice as missing for a moment after it was installed.
    val language = reported?.takeUnless { ports.hasVoice(it) }
    if (language == null) {
      // A voice arrived or narration moved on; a running download stays on show.
      if (current?.download !is VoicePackDownload.Running) mutableVoice.value = null
      return
    }
    if (current?.language == language && current.download is VoicePackDownload.Running) return
    val offer = current?.takeIf { it.language == language }?.offer ?: ports.voiceOffer(language)
    mutableVoice.value = ReaderVoiceUi(language, offer, dialog = offer != null && dismissed != language, download = null)
  }

  private fun failedPageStart(): NarrationStart? =
    when (val error = ports.state.value.takeIf { it.bookId == bookId }?.snapshot?.error) {
      is NarrationError.TranslationFailed -> NarrationStart(error.pageIndex, null)
      is NarrationError.OttomanReadingFailed -> NarrationStart(error.pageIndex, null)
      is NarrationError.PageUnreadable -> NarrationStart(error.pageIndex, null)
      else -> null
    }

  private fun send(request: suspend () -> Boolean) {
    scope.launch { if (!request()) mutableMessages.emit(ReaderNarrationMessage.CommandFailed) }
  }

  private suspend fun report(result: NarrationRequestResult) {
    when (result) {
      NarrationRequestResult.ACCEPTED -> Unit
      NarrationRequestResult.BLOCKED -> mutableMessages.emit(ReaderNarrationMessage.Blocked)
      NarrationRequestResult.NO_FOCUS -> mutableMessages.emit(ReaderNarrationMessage.NoFocus)
      NarrationRequestResult.FAILED -> mutableMessages.emit(ReaderNarrationMessage.CommandFailed)
    }
  }

  private fun lastPage(pageCount: Int) = (pageCount - 1).coerceAtLeast(0)

  private companion object {
    /** How long a start waits for the session to name the book before it checks the book language. */
    const val STATE_WAIT_MS = 2_000L

    /** How long a finished download waits for the catalog to list the new voice. */
    const val INSTALL_WAIT_MS = 10_000L

    /** How long a queued download may take to appear in the download list. */
    const val APPEAR_WAIT_MS = 10_000L

    /** How long stopping before leaving waits for the session to take the pause. */
    const val PAUSE_WAIT_MS = 3_000L
    const val MESSAGE_BUFFER = 8
  }
}

private val RUNNING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

/** True while [state] is narration of [bookId] that plays or is about to. */
internal fun narratingHere(
  state: NarrationUiState,
  bookId: String,
): Boolean = state.bookId == bookId && state.snapshot.status in RUNNING
