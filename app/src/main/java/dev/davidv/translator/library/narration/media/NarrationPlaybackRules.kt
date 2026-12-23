package dev.davidv.translator.library.narration.media

import androidx.media3.common.Player
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.focus.FocusAction
import dev.davidv.translator.library.narration.focus.FocusPolicy

/** Narration states in which audio is playing or about to play after a user's play. */
internal val ACTIVE_STATUSES = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

/** How a narration state appears to media controllers. */
internal data class PlaybackMapping(
  val playbackState: Int,
  val playWhenReady: Boolean,
  val error: Boolean,
)

/**
 * The Media3 playback state of narration in [status]. Without a book the player has no media item,
 * which Media3 allows only in [Player.STATE_IDLE]. Loading after a play (`PREPARING`, `BUFFERING`)
 * keeps `playWhenReady`, so controllers show a pause button and the service stays in the
 * foreground until audio starts.
 */
internal fun playbackMapping(
  hasBook: Boolean,
  status: NarrationStatus,
): PlaybackMapping {
  if (!hasBook) return PlaybackMapping(Player.STATE_IDLE, playWhenReady = false, error = false)
  return when (status) {
    NarrationStatus.IDLE -> PlaybackMapping(Player.STATE_IDLE, playWhenReady = false, error = false)
    NarrationStatus.PREPARING, NarrationStatus.BUFFERING -> PlaybackMapping(Player.STATE_BUFFERING, playWhenReady = true, error = false)
    NarrationStatus.PLAYING -> PlaybackMapping(Player.STATE_READY, playWhenReady = true, error = false)
    NarrationStatus.PAUSED -> PlaybackMapping(Player.STATE_READY, playWhenReady = false, error = false)
    NarrationStatus.ENDED -> PlaybackMapping(Player.STATE_ENDED, playWhenReady = false, error = false)
    NarrationStatus.ERROR -> PlaybackMapping(Player.STATE_IDLE, playWhenReady = false, error = true)
  }
}

/**
 * Whether the media service stops when the user swipes the app away: it stays only while Media3
 * runs it in the foreground for ongoing playback and narration plays or loads after a play, so a
 * paused narration never keeps a notification and a process alive.
 */
internal fun stopsOnTaskRemoved(
  playbackOngoing: Boolean,
  playWhenReady: Boolean,
): Boolean = !playbackOngoing || !playWhenReady

/** The narration control a seek command stands for. */
internal enum class SeekAction { NEXT_SENTENCE, PREVIOUS_SENTENCE, NONE }

internal fun seekAction(seekCommand: Int): SeekAction =
  when (seekCommand) {
    Player.COMMAND_SEEK_TO_NEXT -> SeekAction.NEXT_SENTENCE
    Player.COMMAND_SEEK_TO_PREVIOUS -> SeekAction.PREVIOUS_SENTENCE
    else -> SeekAction.NONE
  }

/**
 * Keeps audio focus, the headphone-unplug receiver and [policy] in step with narration.
 *
 * Focus is requested only for a user's play and is given back on every pause that a focus change
 * did not cause. Such a pause (the user's, a voice preview's, the sleep timer's, a camera block,
 * the end of the book, an error) also clears a resume that an earlier transient loss scheduled,
 * so narration never restarts on its own after it. A pause caused by a focus loss keeps focus
 * requested and the scheduled resume. A granted play that ends without audio (the book could not
 * start) also gives focus back. The unplug receiver is active only while narration plays or loads
 * after a play.
 *
 * All calls run on one thread, the player's.
 */
internal class PlaybackFocusCoordinator(
  private val policy: FocusPolicy,
  private val requestFocus: () -> Boolean,
  private val abandonFocus: () -> Unit,
  private val setNoisyActive: (Boolean) -> Unit,
) {
  private var active = false
  private var pausedByFocus = false

  // A play was granted focus and narration has not become active since.
  private var awaitingPlay = false

  /** A user's play; returns whether narration may play, which is only when focus was granted. */
  fun onUserPlay(): Boolean {
    if (!requestFocus()) return false
    policy.onUserPlay()
    pausedByFocus = false
    awaitingPlay = !active
    return true
  }

  /** A user's pause or stop, or the headphones were unplugged. */
  fun onUserPause() {
    policy.onUserPause()
    pausedByFocus = false
    awaitingPlay = false
    abandonFocus()
  }

  /** A focus change asks for [action]; the caller then pauses or plays narration. */
  fun onFocusAction(action: FocusAction) {
    pausedByFocus = action == FocusAction.PAUSE && active
  }

  /** Narration is now in a state that [nowActive] says is playing or loading after a play. */
  fun onActiveChanged(nowActive: Boolean) {
    setNoisyActive(nowActive)
    if (nowActive) awaitingPlay = false
    if (active && !nowActive) {
      if (pausedByFocus) {
        pausedByFocus = false
      } else {
        policy.onUserPause()
        abandonFocus()
      }
    }
    active = nowActive
  }

  /**
   * Narration reported that it cannot play (an error, or no book). Focus taken for a play that
   * never produced audio is given back.
   */
  fun onPlaybackImpossible() {
    if (!awaitingPlay || active) return
    awaitingPlay = false
    policy.onUserPause()
    abandonFocus()
  }

  /** The player is released: the receiver is removed and focus is given back. */
  fun release() {
    setNoisyActive(false)
    abandonFocus()
    active = false
    pausedByFocus = false
    awaitingPlay = false
  }
}
