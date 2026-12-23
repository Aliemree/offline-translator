package dev.davidv.translator.library.narration.focus

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test

class FocusPolicyTest {
  private val policy = FocusPolicy()

  @Test
  fun permanentLossPausesWithoutResume() {
    policy.onUserPlay()
    assertEquals(FocusAction.PAUSE, policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, playing = true))
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }

  @Test
  fun transientLossPausesAndResumesOnGain() {
    policy.onUserPlay()
    assertEquals(FocusAction.PAUSE, policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = true))
    assertEquals(FocusAction.RESUME, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }

  @Test
  fun duckLossPausesAndResumes() {
    policy.onUserPlay()
    assertEquals(
      FocusAction.PAUSE,
      policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, playing = true),
    )
    assertEquals(FocusAction.RESUME, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }

  @Test
  fun transientLossWhilePausedDoesNotResume() {
    assertEquals(FocusAction.PAUSE, policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = false))
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }

  @Test
  fun userPauseDuringTransientLossCancelsResume() {
    policy.onUserPlay()
    policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = true)
    policy.onUserPause()
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }

  @Test
  fun gainWithoutLossDoesNothing() {
    policy.onUserPlay()
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = true))
  }

  @Test
  fun secondTransientLossWhilePausedByFocusKeepsResume() {
    policy.onUserPlay()
    policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = true)
    assertEquals(
      FocusAction.PAUSE,
      policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, playing = false),
    )
    assertEquals(FocusAction.RESUME, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }

  @Test
  fun permanentLossAfterTransientLossCancelsResume() {
    policy.onUserPlay()
    policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = true)
    assertEquals(FocusAction.PAUSE, policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, playing = false))
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }

  @Test
  fun resumeHappensOncePerLoss() {
    policy.onUserPlay()
    policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = true)
    assertEquals(FocusAction.RESUME, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = true))
  }

  @Test
  fun userPlayDuringTransientLossClearsPendingResume() {
    policy.onUserPlay()
    policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = true)
    policy.onUserPlay()
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = true))
  }

  @Test
  fun previewDoesNotResumeNarrationAfterFocusReturns() {
    // A preview pauses the session first; the player reports that non-focus pause before the
    // preview's transient focus request reaches narration as a loss.
    policy.onUserPlay()
    policy.onUserPause()
    assertEquals(FocusAction.PAUSE, policy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, playing = false))
    assertEquals(FocusAction.NONE, policy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, playing = false))
  }
}
