package dev.davidv.translator.library.narration.focus

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NarrationAudioFocusTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val actions = mutableListOf<FocusAction>()
  private var playing = true
  private val focus =
    NarrationAudioFocus(
      audioManager,
      Handler(Looper.getMainLooper()),
      FocusPolicy(),
      playing = { playing },
      onAction = { actions += it },
    )

  @Test
  fun requestUsesGainWithPauseWhenDucked() {
    assertTrue(focus.request())

    val request = checkNotNull(shadowOf(audioManager).lastAudioFocusRequest.audioFocusRequest)
    assertEquals(AudioManager.AUDIOFOCUS_GAIN, request.focusGain)
    assertTrue(request.willPauseWhenDucked())
    assertEquals(AudioAttributes.USAGE_MEDIA, request.audioAttributes.usage)
    assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, request.audioAttributes.contentType)

    focus.abandon()
    assertSame(request, shadowOf(audioManager).lastAbandonedAudioFocusRequest)
  }

  @Test
  @Config(sdk = [25])
  fun legacyRequestUsesStreamMusic() {
    assertTrue(focus.request())

    val request = shadowOf(audioManager).lastAudioFocusRequest
    assertEquals(AudioManager.STREAM_MUSIC, request.streamType)
    assertEquals(AudioManager.AUDIOFOCUS_GAIN, request.durationHint)

    focus.abandon()
    assertSame(request.listener, shadowOf(audioManager).lastAbandonedAudioFocusListener)
  }

  @Test
  fun deniedRequestReportsFailure() {
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

    assertFalse(focus.request())
  }

  @Test
  fun transientLossPausesAndRegainResumes() {
    focus.request()
    val listener = shadowOf(audioManager).lastAudioFocusRequest.listener

    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    playing = false
    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(listOf(FocusAction.PAUSE, FocusAction.RESUME), actions)
  }

  @Test
  fun regainAfterPermanentLossReportsNothing() {
    focus.request()
    val listener = shadowOf(audioManager).lastAudioFocusRequest.listener

    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    playing = false
    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(listOf(FocusAction.PAUSE), actions)
  }

  @Test
  fun noisyPausesOnlyWhileRegistered() {
    var noisy = 0
    val receiver = BecomingNoisyReceiver(app) { noisy++ }
    val unplugged = Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)

    receiver.setActive(true)
    receiver.setActive(true)
    app.sendBroadcast(unplugged)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, noisy)

    receiver.setActive(false)
    receiver.setActive(false)
    app.sendBroadcast(unplugged)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, noisy)
    assertFalse(shadowOf(app).hasReceiverForIntent(unplugged))
  }

  @Test
  fun noReceiverBeforePlaying() {
    BecomingNoisyReceiver(app) { }

    assertFalse(shadowOf(app).hasReceiverForIntent(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)))
  }
}
