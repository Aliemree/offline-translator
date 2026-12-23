package dev.davidv.translator.library.narration.media

import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationHost
import dev.davidv.translator.library.narration.NarrationItem
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.SleepChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A narration host that records every call. Play and pause change the status at once, as a
 * session whose engine answers immediately would.
 */
class FakeNarrationHost : NarrationHost {
  private val mutable = MutableStateFlow(NarrationUiState())
  override val state: StateFlow<NarrationUiState> = mutable

  val calls = mutableListOf<String>()
  var lastBook: Pair<String, NarrationStart>? = null
  var blocked = false

  /** When set, a start fails the way a book without an installed voice does. */
  var startFails = false

  /** When set, a start is refused without any change of state, as for a book deleted meanwhile. */
  var startRefused = false

  /** When set, a play finds playback blocked after the caller checked it and changes nothing. */
  var blockedOnPlay = false

  override val playbackBlocked: Boolean get() = blocked

  fun select(
    bookId: String,
    title: String,
    status: NarrationStatus = NarrationStatus.PAUSED,
  ) {
    mutable.value = NarrationUiState(bookId = bookId, bookTitle = title).let { it.copy(snapshot = it.snapshot.copy(status = status)) }
  }

  fun setStatus(
    status: NarrationStatus,
    error: NarrationError? = null,
  ) {
    mutable.value = mutable.value.copy(snapshot = mutable.value.snapshot.copy(status = status, error = error))
  }

  fun setActivePage(page: Int) {
    val item = NarrationItem("p$page:s0", page, 0, "", "tr", emptyList())
    mutable.value = mutable.value.copy(snapshot = mutable.value.snapshot.copy(active = item))
  }

  /** Pauses as a sleep timer does before the first sentence of [page], which was not heard. */
  fun holdBySleep(page: Int) {
    val item = NarrationItem("p$page:s0", page, 0, "", "tr", emptyList())
    mutable.value =
      mutable.value.copy(
        snapshot = mutable.value.snapshot.copy(status = NarrationStatus.PAUSED, seekTarget = item, sleepHeld = true),
      )
  }

  override suspend fun startBook(
    bookId: String,
    at: NarrationStart?,
  ): Boolean {
    calls += "startBook:$bookId:$at"
    if (startFails) {
      select(bookId, "", NarrationStatus.ERROR)
      setStatus(NarrationStatus.ERROR, NarrationError.NoVoice("tr"))
    }
    return !startFails && !startRefused
  }

  override fun play() {
    calls += "play"
    if (blockedOnPlay) {
      blocked = true
      return
    }
    setStatus(NarrationStatus.PLAYING)
  }

  override fun pause() {
    calls += "pause"
    if (mutable.value.snapshot.status != NarrationStatus.IDLE) setStatus(NarrationStatus.PAUSED)
  }

  override fun stop() {
    calls += "stop"
    setStatus(NarrationStatus.IDLE)
  }

  override fun nextSentence() {
    calls += "nextSentence"
  }

  override fun previousSentence() {
    calls += "previousSentence"
  }

  override fun nextPage() {
    calls += "nextPage"
  }

  override fun previousPage() {
    calls += "previousPage"
  }

  override fun seekTo(at: NarrationStart) {
    calls += "seekTo:$at"
  }

  override fun setSpeed(speed: Float) {
    calls += "setSpeed:$speed"
    mutable.value = mutable.value.copy(snapshot = mutable.value.snapshot.copy(speed = speed))
  }

  override fun setSleepTimer(choice: SleepChoice?) {
    calls += "sleep:$choice"
  }

  override suspend fun lastBook(): Pair<String, NarrationStart>? = lastBook
}
