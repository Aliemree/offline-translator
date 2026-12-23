package dev.davidv.translator.library.narration.media

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NarrationPlayerTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val host = FakeNarrationHost()
  private lateinit var player: NarrationPlayer

  @Before
  fun setUp() {
    host.select("b1", "Kitap")
    player = NarrationPlayer.create(app, Looper.getMainLooper(), host, { "Sayfa $it" }, { "Hata" })
    idle()
  }

  @After
  fun tearDown() {
    player.release()
  }

  private fun idle() {
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun focusListener() = shadowOf(audioManager).lastAudioFocusRequest.listener

  private val noisyIntent = Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)

  @Test
  fun stateMapsEngineStatus() {
    data class Expected(
      val playbackState: Int,
      val playWhenReady: Boolean,
      val error: Boolean,
    )
    val table =
      mapOf(
        NarrationStatus.IDLE to Expected(Player.STATE_IDLE, false, false),
        NarrationStatus.PREPARING to Expected(Player.STATE_BUFFERING, true, false),
        NarrationStatus.BUFFERING to Expected(Player.STATE_BUFFERING, true, false),
        NarrationStatus.PLAYING to Expected(Player.STATE_READY, true, false),
        NarrationStatus.PAUSED to Expected(Player.STATE_READY, false, false),
        NarrationStatus.ENDED to Expected(Player.STATE_ENDED, false, false),
        NarrationStatus.ERROR to Expected(Player.STATE_IDLE, false, true),
      )
    for ((status, expected) in table) {
      host.setStatus(status, if (status == NarrationStatus.ERROR) NarrationError.AudioOutputFailed else null)
      idle()
      assertEquals(status.name, expected.playbackState, player.playbackState)
      assertEquals(status.name, expected.playWhenReady, player.playWhenReady)
      assertEquals(status.name, expected.error, player.playerError != null)
    }
  }

  @Test
  fun metadataShowsBookTitleAndPage() {
    host.setActivePage(3)
    idle()

    assertEquals("b1", player.currentMediaItem?.mediaId)
    assertEquals("Kitap", player.mediaMetadata.title.toString())
    assertEquals("Sayfa 4", player.mediaMetadata.artist.toString())
    assertEquals(C.TIME_UNSET, player.duration)
    assertFalse(player.isCurrentMediaItemSeekable)
  }

  @Test
  fun pageOfASentenceHeldBySleepIsNotShown() {
    host.setActivePage(3)
    host.holdBySleep(4)
    idle()

    assertEquals("Sayfa 4", player.mediaMetadata.artist.toString())
  }

  @Test
  fun noBookMeansNoMediaItem() {
    val empty = FakeNarrationHost()
    val idlePlayer = NarrationPlayer.create(app, Looper.getMainLooper(), empty, { "Sayfa $it" }, { "Hata" })
    idle()

    assertTrue(idlePlayer.currentTimeline.isEmpty)
    assertEquals(Player.STATE_IDLE, idlePlayer.playbackState)
    idlePlayer.play()
    idle()
    assertTrue(empty.calls.isEmpty())
    idlePlayer.release()
  }

  @Test
  fun seekToNextIsNextSentence() {
    player.seekToNext()
    assertEquals(listOf("nextSentence"), host.calls)
  }

  @Test
  fun seekToPreviousIsPreviousSentence() {
    player.seekToPrevious()
    assertEquals(listOf("previousSentence"), host.calls)
  }

  @Test
  fun speedMapsAndClamps() {
    player.setPlaybackSpeed(2.5f)
    idle()
    assertEquals("setSpeed:2.0", host.calls.last())
    // speedVisibleToController
    assertEquals(2f, player.playbackParameters.speed, 0f)

    player.setPlaybackSpeed(0.2f)
    idle()
    assertEquals("setSpeed:0.5", host.calls.last())
    assertEquals(0.5f, player.playbackParameters.speed, 0f)
  }

  @Test
  fun playRequestsFocusFirst() {
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    player.play()
    idle()
    assertFalse(host.calls.contains("play"))

    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    player.play()
    idle()
    assertEquals(listOf("play"), host.calls)
    assertTrue(player.isPlaying)
  }

  @Test
  fun transientLossPausesAndResumes() {
    player.play()
    idle()

    focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    idle()
    assertEquals(listOf("play", "pause"), host.calls)
    assertNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)

    focusListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    idle()
    assertEquals(listOf("play", "pause", "play"), host.calls)
  }

  @Test
  fun previewDoesNotResumeNarrationAfterFocusReturns() {
    player.play()
    idle()
    val listener = focusListener()

    // A voice preview pauses the session directly, then takes transient focus.
    host.pause()
    idle()
    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    idle()

    assertEquals(listOf("play", "pause", "pause"), host.calls)
    assertNotNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
  }

  @Test
  fun sleepTimerPauseDuringCallCancelsResume() {
    player.play()
    idle()
    val listener = focusListener()
    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    idle()
    // Playing again and stopping by itself (sleep timer) while the call holds focus.
    host.setStatus(NarrationStatus.PLAYING)
    idle()
    host.setStatus(NarrationStatus.PAUSED)
    idle()

    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    idle()
    assertEquals(listOf("play", "pause"), host.calls)
  }

  @Test
  fun noisyRegisteredOnlyWhilePlaying() {
    assertFalse(shadowOf(app).hasReceiverForIntent(noisyIntent))

    player.play()
    idle()
    assertTrue(shadowOf(app).hasReceiverForIntent(noisyIntent))

    app.sendBroadcast(noisyIntent)
    idle()
    assertEquals(listOf("play", "pause"), host.calls)
    assertFalse(shadowOf(app).hasReceiverForIntent(noisyIntent))

    // A stall while playing still pauses on unplug, so audio never resumes on the speaker.
    host.setStatus(NarrationStatus.BUFFERING)
    idle()
    assertTrue(shadowOf(app).hasReceiverForIntent(noisyIntent))
  }

  @Test
  fun stopStopsNarrationAndGivesFocusBack() {
    player.play()
    idle()
    player.stop()
    idle()

    assertEquals(listOf("play", "stop"), host.calls)
    assertNotNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
    assertEquals(Player.STATE_IDLE, player.playbackState)
  }

  @Test
  fun availableCommandsIncludeNextPreviousAndSpeed() {
    val commands = player.availableCommands
    for (command in listOf(
      Player.COMMAND_PLAY_PAUSE,
      Player.COMMAND_STOP,
      Player.COMMAND_SEEK_TO_NEXT,
      Player.COMMAND_SEEK_TO_PREVIOUS,
      Player.COMMAND_SET_SPEED_AND_PITCH,
      Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
      Player.COMMAND_GET_METADATA,
      Player.COMMAND_GET_TIMELINE,
      Player.COMMAND_SET_MEDIA_ITEM,
      Player.COMMAND_CHANGE_MEDIA_ITEMS,
      Player.COMMAND_PREPARE,
    )) {
      assertTrue("command $command", commands.contains(command))
    }
    assertFalse(commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
  }

  @Test
  fun mediaItemsStartTheBookOnPlay() {
    val at = NarrationStart(3, "p3:s2")
    val item =
      MediaItem
        .Builder()
        .setMediaId("b2")
        .setRequestMetadata(
          MediaItem.RequestMetadata
            .Builder()
            .setExtras(NarrationCommands.seekArgs(at))
            .build(),
        ).build()

    player.setMediaItem(item)
    player.prepare()
    idle()
    assertTrue(host.calls.isEmpty())

    player.play()
    idle()
    assertEquals(listOf("startBook:b2:$at"), host.calls)
  }

  @Test
  fun errorIsReportedWithMessageOncePerOccurrence() {
    host.setStatus(NarrationStatus.ERROR, NarrationError.AudioOutputFailed)
    idle()
    val first = checkNotNull(player.playerError)
    assertEquals("Hata", first.message)
    host.setActivePage(2)
    idle()
    assertSame(first, player.playerError)

    host.setStatus(NarrationStatus.PAUSED)
    idle()
    assertNull(player.playerError)
    host.setStatus(NarrationStatus.ERROR, NarrationError.AudioOutputFailed)
    idle()
    assertNotSame(first, checkNotNull(player.playerError))
  }

  @Test
  fun blockedPlayTakesNoFocus() {
    host.blocked = true
    player.play()
    player.start("b2", null)
    idle()

    assertNull(shadowOf(audioManager).lastAudioFocusRequest)
    assertTrue(host.calls.isEmpty())
  }

  @Test
  fun failedStartGivesFocusBack() {
    host.startFails = true
    player.start("b2", null)
    idle()

    assertEquals(listOf("startBook:b2:null"), host.calls)
    assertNotNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
  }

  @Test
  fun startRefusedWithoutAStateChangeGivesFocusBack() {
    host.startRefused = true
    player.start("b2", null)
    idle()

    assertEquals(listOf("startBook:b2:null"), host.calls)
    assertNotNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
  }

  @Test
  fun recordedBookRefusedWithoutAStateChangeGivesFocusBack() {
    host.startRefused = true
    player.setMediaItem(MediaItem.Builder().setMediaId("b2").build())
    player.play()
    idle()

    assertEquals(listOf("startBook:b2:null"), host.calls)
    assertNotNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
  }

  @Test
  fun playBlockedAfterTheCheckGivesFocusBack() {
    host.blockedOnPlay = true
    player.play()
    idle()

    assertEquals(listOf("play"), host.calls)
    assertNotNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
  }

  @Test
  fun acceptedStartKeepsFocus() {
    player.start("b2", null)
    idle()

    assertNull(shadowOf(audioManager).lastAbandonedAudioFocusRequest)
  }

  @Test
  fun pauseDropsRecordedBook() {
    host.setStatus(NarrationStatus.PLAYING)
    idle()
    player.setMediaItem(MediaItem.Builder().setMediaId("b2").build())
    player.pause()
    player.play()
    idle()

    assertEquals(listOf("pause", "play"), host.calls)
  }

  @Test
  fun anotherBookDropsRecordedBook() {
    player.setMediaItem(MediaItem.Builder().setMediaId("b2").build())
    host.select("b3", "Diğer")
    idle()
    player.play()
    idle()

    assertEquals(listOf("play"), host.calls)
  }

  @Test
  fun startNeedsFocus() {
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    player.start("b2", null)
    idle()
    assertTrue(host.calls.isEmpty())

    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    player.start("b2", null)
    idle()
    assertEquals(listOf("startBook:b2:null"), host.calls)
  }

  @Test
  fun startReportsWhyItWasRefused() {
    host.blocked = true
    assertEquals(NarrationRequestResult.BLOCKED, player.start("b2", null))
    host.blocked = false

    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    assertEquals(NarrationRequestResult.NO_FOCUS, player.start("b2", null))

    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    assertEquals(NarrationRequestResult.ACCEPTED, player.start("b2", null))
  }

  @Test
  fun seekThatWouldStartReportsWhyItWasRefused() {
    host.setStatus(NarrationStatus.IDLE)
    idle()
    host.blocked = true
    assertEquals(NarrationRequestResult.BLOCKED, player.seek(NarrationStart(1, null)))
    host.blocked = false
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    assertEquals(NarrationRequestResult.NO_FOCUS, player.seek(NarrationStart(1, null)))

    host.setStatus(NarrationStatus.PAUSED)
    idle()
    assertEquals(NarrationRequestResult.ACCEPTED, player.seek(NarrationStart(1, null)))
  }

  @Test
  fun moveThatWouldStartPlaybackNeedsFocusAndNoBlock() {
    host.setStatus(NarrationStatus.ENDED)
    idle()
    host.blocked = true
    assertEquals(NarrationRequestResult.BLOCKED, player.move(host::nextSentence))
    host.blocked = false
    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    assertEquals(NarrationRequestResult.NO_FOCUS, player.move(host::nextPage))
    assertTrue(host.calls.isEmpty())

    shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    assertEquals(NarrationRequestResult.ACCEPTED, player.move(host::nextSentence))
    assertEquals(listOf("nextSentence"), host.calls)
  }

  @Test
  fun moveOfPausedNarrationOnlyMoves() {
    host.setStatus(NarrationStatus.PAUSED)
    idle()
    host.blocked = true

    assertEquals(NarrationRequestResult.ACCEPTED, player.move(host::previousSentence))

    assertNull(shadowOf(audioManager).lastAudioFocusRequest)
    assertEquals(listOf("previousSentence"), host.calls)
  }
}
