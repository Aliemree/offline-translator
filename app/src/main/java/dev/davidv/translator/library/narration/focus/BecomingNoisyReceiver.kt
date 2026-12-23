package dev.davidv.translator.library.narration.focus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.core.content.ContextCompat

/**
 * Pauses narration when audio is about to move to the phone speaker, such as when headphones
 * are unplugged or a Bluetooth headset disconnects. The receiver is registered only while
 * narration plays, so the broadcast never wakes a paused or stopped player.
 *
 * [setActive] and [onNoisy] run on the main thread.
 */
class BecomingNoisyReceiver(
  private val context: Context,
  private val onNoisy: () -> Unit,
) {
  private var registered = false

  private val receiver =
    object : BroadcastReceiver() {
      override fun onReceive(
        context: Context,
        intent: Intent,
      ) {
        if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onNoisy()
      }
    }

  fun setActive(playing: Boolean) {
    if (playing == registered) return
    if (playing) {
      ContextCompat.registerReceiver(
        context,
        receiver,
        IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
    } else {
      context.unregisterReceiver(receiver)
    }
    registered = playing
  }
}
