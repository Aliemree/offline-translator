package dev.davidv.translator.library.narration.media

import android.media.AudioManager
import androidx.media3.common.Player
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.focus.FocusAction
import dev.davidv.translator.library.narration.focus.FocusPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationPlaybackRulesTest {
  @Test
  fun everyStatusMapsToOneMediaState() {
    val expected =
      mapOf(
        NarrationStatus.IDLE to PlaybackMapping(Player.STATE_IDLE, playWhenReady = false, error = false),
        NarrationStatus.PREPARING to PlaybackMapping(Player.STATE_BUFFERING, playWhenReady = true, error = false),
        NarrationStatus.BUFFERING to PlaybackMapping(Player.STATE_BUFFERING, playWhenReady = true, error = false),
        NarrationStatus.PLAYING to PlaybackMapping(Player.STATE_READY, playWhenReady = true, error = false),
        NarrationStatus.PAUSED to PlaybackMapping(Player.STATE_READY, playWhenReady = false, error = false),
        NarrationStatus.ENDED to PlaybackMapping(Player.STATE_ENDED, playWhenReady = false, error = false),
        NarrationStatus.ERROR to PlaybackMapping(Player.STATE_IDLE, playWhenReady = false, error = true),
      )
    assertEquals(NarrationStatus.values().toSet(), expected.keys)
    for ((status, mapping) in expected) assertEquals(status.name, mapping, playbackMapping(hasBook = true, status = status))
  }

  @Test
  fun withoutBookThePlayerIsIdleWhateverTheStatus() {
    for (status in NarrationStatus.values()) {
      assertEquals(
        PlaybackMapping(Player.STATE_IDLE, playWhenReady = false, error = false),
        playbackMapping(hasBook = false, status = status),
      )
    }
  }

  @Test
  fun seekCommandsMapToSentences() {
    assertEquals(SeekAction.NEXT_SENTENCE, seekAction(Player.COMMAND_SEEK_TO_NEXT))
    assertEquals(SeekAction.PREVIOUS_SENTENCE, seekAction(Player.COMMAND_SEEK_TO_PREVIOUS))
    assertEquals(SeekAction.NONE, seekAction(Player.COMMAND_SEEK_TO_DEFAULT_POSITION))
    assertEquals(SeekAction.NONE, seekAction(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
  }

  private class Rig(
    var grant: Boolean = true,
  ) {
    val policy = FocusPolicy()
    var requests = 0
    var abandons = 0
    var noisy = false
    var playing = false
    val coordinator =
      PlaybackFocusCoordinator(
        policy,
        requestFocus = {
          requests++
          grant
        },
        abandonFocus = { abandons++ },
        setNoisyActive = { noisy = it },
      )

    /** Delivers a focus change as NarrationAudioFocus does and returns the action. */
    fun focus(change: Int): FocusAction {
      val action = policy.onFocusChange(change, playing)
      if (action != FocusAction.NONE) coordinator.onFocusAction(action)
      return action
    }

    fun status(active: Boolean) {
      playing = active
      coordinator.onActiveChanged(active)
    }
  }

  @Test
  fun playNeedsFocus() {
    val denied = Rig(grant = false)
    assertFalse(denied.coordinator.onUserPlay())
    assertEquals(1, denied.requests)

    val granted = Rig()
    assertTrue(granted.coordinator.onUserPlay())
  }

  @Test
  fun transientLossPausesAndResumes() {
    val rig = Rig()
    rig.coordinator.onUserPlay()
    rig.status(active = true)
    assertEquals(FocusAction.PAUSE, rig.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
    rig.status(active = false)
    assertEquals(0, rig.abandons)
    assertEquals(FocusAction.RESUME, rig.focus(AudioManager.AUDIOFOCUS_GAIN))
  }

  @Test
  fun previewDoesNotResumeNarrationAfterFocusReturns() {
    val rig = Rig()
    rig.coordinator.onUserPlay()
    rig.status(active = true)
    // The preview pauses the session directly; narration is paused before the preview takes focus.
    rig.status(active = false)
    assertEquals(1, rig.abandons)
    assertEquals(FocusAction.PAUSE, rig.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
    assertEquals(FocusAction.NONE, rig.focus(AudioManager.AUDIOFOCUS_GAIN))
  }

  @Test
  fun nonFocusPauseDuringTransientLossCancelsResume() {
    val rig = Rig()
    rig.coordinator.onUserPlay()
    rig.status(active = true)
    rig.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    rig.status(active = false)
    // The user starts and the sleep timer ends playback while the call still holds focus.
    rig.status(active = true)
    rig.status(active = false)
    assertEquals(FocusAction.NONE, rig.focus(AudioManager.AUDIOFOCUS_GAIN))
  }

  @Test
  fun userPauseGivesFocusBackAndCancelsResume() {
    val rig = Rig()
    rig.coordinator.onUserPlay()
    rig.status(active = true)
    rig.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    rig.coordinator.onUserPause()
    rig.status(active = false)
    assertTrue(rig.abandons >= 1)
    assertEquals(FocusAction.NONE, rig.focus(AudioManager.AUDIOFOCUS_GAIN))
  }

  @Test
  fun lossWhilePausedDoesNotMarkTheNextPauseAsFocusCaused() {
    val rig = Rig()
    rig.coordinator.onUserPlay()
    rig.status(active = true)
    rig.status(active = false)
    val abandonsAfterPause = rig.abandons
    rig.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    rig.coordinator.onUserPlay()
    rig.status(active = true)
    // The sleep timer pauses: a non-focus pause, so focus is given back.
    rig.status(active = false)
    assertEquals(abandonsAfterPause + 1, rig.abandons)
  }

  @Test
  fun failedStartGivesFocusBack() {
    val rig = Rig()
    rig.coordinator.onUserPlay()
    rig.coordinator.onPlaybackImpossible()
    assertEquals(1, rig.abandons)

    // Once audio played, a later error is handled as a pause, not as a failed start.
    rig.coordinator.onUserPlay()
    rig.status(active = true)
    rig.coordinator.onPlaybackImpossible()
    assertEquals(1, rig.abandons)
  }

  @Test
  fun taskRemovalStopsUnlessPlaying() {
    assertTrue(stopsOnTaskRemoved(playbackOngoing = false, playWhenReady = false))
    assertTrue(stopsOnTaskRemoved(playbackOngoing = false, playWhenReady = true))
    assertTrue(stopsOnTaskRemoved(playbackOngoing = true, playWhenReady = false))
    assertFalse(stopsOnTaskRemoved(playbackOngoing = true, playWhenReady = true))
  }

  @Test
  fun noisyReceiverOnlyWhileActive() {
    val rig = Rig()
    rig.status(active = true)
    assertTrue(rig.noisy)
    rig.status(active = false)
    assertFalse(rig.noisy)
    rig.status(active = true)
    rig.coordinator.release()
    assertFalse(rig.noisy)
  }
}
