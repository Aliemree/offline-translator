package dev.davidv.translator.library.narration.focus

import android.media.AudioManager

enum class FocusAction { NONE, PAUSE, RESUME }

/**
 * Decides what narration does when audio focus changes.
 *
 * Every loss pauses: a ducked spoken voice is still hard to follow, so a can-duck loss pauses
 * like a transient one. Narration resumes on regain only when a transient loss interrupted
 * playback and nothing else paused it meanwhile; a permanent loss never resumes, because the
 * other app now owns playback until the user presses play again.
 */
class FocusPolicy {
  private val lock = Any()
  private var resumeOnGain = false

  /** A user play starts from a fresh focus request, so no earlier loss resumes it. */
  fun onUserPlay() {
    synchronized(lock) { resumeOnGain = false }
  }

  /**
   * Any pause that a focus change did not cause: the user's, a preview's, a sleep timer's.
   * The user's choice outranks a pending resume, so the next regain leaves narration paused.
   */
  fun onUserPause() {
    synchronized(lock) { resumeOnGain = false }
  }

  /** [playing] is whether narration was playing when the change arrived. */
  fun onFocusChange(
    change: Int,
    playing: Boolean,
  ): FocusAction =
    synchronized(lock) {
      when (change) {
        AudioManager.AUDIOFOCUS_LOSS -> {
          resumeOnGain = false
          FocusAction.PAUSE
        }
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
          // A second transient loss arrives while narration is already paused by the first;
          // it keeps the resume that the first one scheduled.
          if (playing) resumeOnGain = true
          FocusAction.PAUSE
        }
        AudioManager.AUDIOFOCUS_GAIN -> {
          val resume = resumeOnGain
          resumeOnGain = false
          if (resume) FocusAction.RESUME else FocusAction.NONE
        }
        else -> FocusAction.NONE
      }
    }
}
