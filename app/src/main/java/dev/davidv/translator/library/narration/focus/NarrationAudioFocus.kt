package dev.davidv.translator.library.narration.focus

import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import dev.davidv.translator.library.narration.audio.NARRATION_AUDIO_ATTRIBUTES

/**
 * Holds full audio focus for narration and turns focus changes into [FocusAction]s through
 * [policy]. Focus is requested only from a user play action; every focus callback reaches
 * [onAction] on [handler]'s thread, so the caller handles focus and user actions on one thread.
 *
 * Narration asks to be paused instead of ducked, since a quieter voice under another sound is
 * still hard to follow.
 */
class NarrationAudioFocus(
  audioManager: AudioManager,
  private val handler: Handler,
  private val policy: FocusPolicy,
  private val playing: () -> Boolean,
  private val onAction: (FocusAction) -> Unit,
) {
  private val listener =
    AudioManager.OnAudioFocusChangeListener { change ->
      if (Looper.myLooper() == handler.looper) dispatch(change) else handler.post { dispatch(change) }
    }

  private val holder: FocusHolder =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      RequestHolder(audioManager, handler, listener)
    } else {
      LegacyHolder(audioManager, listener)
    }

  /** Returns whether focus was granted; narration starts only then. */
  fun request(): Boolean = holder.request()

  fun abandon() {
    holder.abandon()
  }

  private fun dispatch(change: Int) {
    val action = policy.onFocusChange(change, playing())
    if (action != FocusAction.NONE) onAction(action)
  }

  private interface FocusHolder {
    fun request(): Boolean

    fun abandon()
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private class RequestHolder(
    private val audioManager: AudioManager,
    handler: Handler,
    listener: AudioManager.OnAudioFocusChangeListener,
  ) : FocusHolder {
    private val request =
      AudioFocusRequest
        .Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(NARRATION_AUDIO_ATTRIBUTES)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(listener, handler)
        .build()

    override fun request(): Boolean = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    override fun abandon() {
      audioManager.abandonAudioFocusRequest(request)
    }
  }

  // Before API 26 the system never ducks on its own; the policy pauses on a can-duck loss.
  @Suppress("DEPRECATION")
  private class LegacyHolder(
    private val audioManager: AudioManager,
    private val listener: AudioManager.OnAudioFocusChangeListener,
  ) : FocusHolder {
    override fun request(): Boolean =
      audioManager.requestAudioFocus(
        listener,
        AudioManager.STREAM_MUSIC,
        AudioManager.AUDIOFOCUS_GAIN,
      ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    override fun abandon() {
      audioManager.abandonAudioFocus(listener)
    }
  }
}
