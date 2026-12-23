package dev.davidv.translator.library.narration.media

import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.collect.ImmutableList
import dev.davidv.translator.MainActivity
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.SleepChoice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NarrationServiceTest {
  private val host = FakeNarrationHost()
  private lateinit var controller: ServiceController<NarrationService>
  private lateinit var service: NarrationService

  @Before
  fun setUp() {
    NarrationService.testHost = host
    host.select("b1", "Kitap")
    controller = Robolectric.buildService(NarrationService::class.java).create()
    service = controller.get()
    idle()
  }

  @After
  fun tearDown() {
    controller.destroy()
    NarrationService.testHost = null
  }

  private fun idle() {
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun session(): MediaSession = checkNotNull(service.mediaSession)

  private fun controllerInfo(trusted: Boolean = true): MediaSession.ControllerInfo =
    MediaSession.ControllerInfo.createTestOnlyControllerInfo(
      service.packageName,
      0,
      0,
      0,
      0,
      trusted,
      Bundle.EMPTY,
      true,
    )

  private fun send(
    action: String,
    args: Bundle = Bundle.EMPTY,
  ): SessionResult {
    val future = service.sessionCallback.onCustomCommand(session(), controllerInfo(), SessionCommand(action, Bundle.EMPTY), args)
    idle()
    return future.get()
  }

  @Test
  fun sessionHasPageButtonsAndCustomCommands() {
    val buttons = session().mediaButtonPreferences.filter { it.sessionCommand != null }
    assertEquals(listOf(NarrationCommands.PREVIOUS_PAGE, NarrationCommands.NEXT_PAGE), buttons.map { it.sessionCommand?.customAction })
    assertEquals(CommandButton.SLOT_BACK_SECONDARY, buttons[0].slots[0])
    assertEquals(CommandButton.SLOT_FORWARD_SECONDARY, buttons[1].slots[0])
    assertEquals("Previous page", buttons[0].displayName.toString())
    assertEquals("Next page", buttons[1].displayName.toString())

    val trusted = service.sessionCallback.onConnect(session(), controllerInfo(trusted = true))
    assertTrue(trusted.isAccepted)
    for (command in NarrationCommands.all) assertTrue(command.customAction, trusted.availableSessionCommands.contains(command))

    val other = service.sessionCallback.onConnect(session(), controllerInfo(trusted = false))
    assertTrue(other.availableSessionCommands.contains(NarrationCommands.nextPage))
    assertFalse(other.availableSessionCommands.contains(NarrationCommands.start))
  }

  @Test
  @Config(qualifiers = "tr")
  fun notificationButtonsNameSentencesAndPagesInTurkish() {
    val buttons = session().mediaButtonPreferences
    val previousSentence = buttons.single { it.playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS }
    val nextSentence = buttons.single { it.playerCommand == Player.COMMAND_SEEK_TO_NEXT }
    val previousPage = buttons.single { it.sessionCommand?.customAction == NarrationCommands.PREVIOUS_PAGE }
    val nextPage = buttons.single { it.sessionCommand?.customAction == NarrationCommands.NEXT_PAGE }
    assertEquals("Önceki cümle", previousSentence.displayName.toString())
    assertEquals(CommandButton.SLOT_BACK, previousSentence.slots[0])
    assertEquals("Sonraki cümle", nextSentence.displayName.toString())
    assertEquals(CommandButton.SLOT_FORWARD, nextSentence.slots[0])
    assertEquals("Önceki sayfa", previousPage.displayName.toString())
    assertEquals(R.drawable.chevron_left, previousPage.iconResId)
    assertEquals("Sonraki sayfa", nextPage.displayName.toString())
    assertEquals(R.drawable.chevron_right, nextPage.iconResId)

    // The notification shows these, in this order, instead of Media3's "previous/next item".
    val shown = ButtonsOf(service).buttons(session(), session().player.availableCommands, session().mediaButtonPreferences)
    assertEquals(
      listOf("Önceki cümle", "Duraklat", "Sonraki cümle", "Önceki sayfa", "Sonraki sayfa"),
      shown.map { it.displayName.toString() },
    )
  }

  @Test
  fun tappingTheNotificationOpensTheReaderOfTheNarratedBook() {
    fun openedBook(): String? {
      val activity = checkNotNull(session().sessionActivity) { "no session activity" }
      val intent = shadowOf(activity).savedIntent
      assertTrue(shadowOf(activity).isActivity)
      assertTrue("not immutable", shadowOf(activity).flags and PendingIntent.FLAG_IMMUTABLE != 0)
      assertEquals(MainActivity::class.java.name, intent.component?.className)
      return intent.getStringExtra(MainActivity.EXTRA_OPEN_BOOK)
    }

    assertEquals("b1", openedBook())
    val first = checkNotNull(session().sessionActivity)
    host.select("b2", "Başka")
    idle()
    assertEquals("b2", openedBook())
    val second = checkNotNull(session().sessionActivity)

    // One pending intent per book: the second book's intent did not overwrite the first's.
    assertNotEquals(first, second)
    assertFalse(shadowOf(first).savedIntent.filterEquals(shadowOf(second).savedIntent))
    assertEquals("b1", shadowOf(first).savedIntent.getStringExtra(MainActivity.EXTRA_OPEN_BOOK))
    assertEquals(MainActivity.bookUri("b2"), shadowOf(second).savedIntent.data)
  }

  @Test
  fun customCommandsReachHost() {
    assertEquals(SessionResult.RESULT_SUCCESS, send(NarrationCommands.NEXT_PAGE).resultCode)
    assertEquals(SessionResult.RESULT_SUCCESS, send(NarrationCommands.PREVIOUS_PAGE).resultCode)
    val at = NarrationStart(5, "p5:s1")
    assertEquals(SessionResult.RESULT_SUCCESS, send(NarrationCommands.START, NarrationCommands.startArgs("b2", at)).resultCode)
    assertEquals(
      SessionResult.RESULT_SUCCESS,
      send(NarrationCommands.SLEEP, NarrationCommands.sleepArgs(SleepChoice.Minutes(30))).resultCode,
    )
    assertEquals(SessionResult.RESULT_SUCCESS, send(NarrationCommands.SLEEP, NarrationCommands.sleepArgs(null)).resultCode)
    assertEquals(SessionResult.RESULT_SUCCESS, send(NarrationCommands.SEEK, NarrationCommands.seekArgs(NarrationStart(2, null))).resultCode)

    assertEquals(
      listOf(
        "nextPage",
        "previousPage",
        "startBook:b2:$at",
        "sleep:${SleepChoice.Minutes(30)}",
        "sleep:null",
        "seekTo:${NarrationStart(2, null)}",
      ),
      host.calls,
    )
  }

  @Test
  fun badArgumentsAreRejected() {
    assertTrue(send(NarrationCommands.START).resultCode < 0)
    val badSleep = Bundle().apply { putString(NarrationCommands.KEY_SLEEP_KIND, NarrationCommands.SLEEP_MINUTES) }
    badSleep.putInt(NarrationCommands.KEY_SLEEP_MINUTES, 7)
    assertTrue(send(NarrationCommands.SLEEP, badSleep).resultCode < 0)
    assertTrue(host.calls.isEmpty())
  }

  @Test
  fun idleTimeoutStopsService() {
    shadowOf(Looper.getMainLooper()).idleFor(NarrationService.IDLE_TIMEOUT_MS - 1_000, TimeUnit.MILLISECONDS)
    assertFalse(shadowOf(service).isStoppedBySelf)

    shadowOf(Looper.getMainLooper()).idleFor(2_000, TimeUnit.MILLISECONDS)
    assertTrue(shadowOf(service).isStoppedBySelf)
  }

  @Test
  fun playingKeepsServiceRunning() {
    host.setStatus(NarrationStatus.PLAYING)
    idle()
    shadowOf(Looper.getMainLooper()).idleFor(NarrationService.IDLE_TIMEOUT_MS * 2, TimeUnit.MILLISECONDS)
    assertFalse(shadowOf(service).isStoppedBySelf)
  }

  @Test
  fun taskRemovedWhilePausedStopsService() {
    service.onTaskRemoved(null)
    assertTrue(shadowOf(service).isStoppedBySelf)
  }

  @Test
  fun playbackResumptionReturnsLastBook() {
    val at = NarrationStart(3, "p3:s2")
    host.lastBook = "b1" to at

    val future = service.sessionCallback.onPlaybackResumption(session(), controllerInfo(), true)
    idle()
    val resumed = future.get()

    assertEquals(1, resumed.mediaItems.size)
    assertEquals("b1", resumed.mediaItems[0].mediaId)
    val extras = checkNotNull(resumed.mediaItems[0].requestMetadata.extras)
    assertEquals(at, NarrationCommands.readSeek(extras))
  }

  @Test
  fun playbackResumptionFailsWithoutBook() {
    val future = service.sessionCallback.onPlaybackResumption(session(), controllerInfo(), true)
    idle()
    assertTrue(future.isDone)
    assertTrue(runCatching { future.get() }.isFailure)
  }

  @Test
  fun resumptionStartsLastBookAtSavedSentence() {
    val at = NarrationStart(3, "p3:s2")
    host.lastBook = "b1" to at
    val future = service.sessionCallback.onPlaybackResumption(session(), controllerInfo(), true)
    idle()
    val resumed = future.get()

    // What Media3 does with the result on a headset play.
    val player = session().player
    player.setMediaItems(resumed.mediaItems, resumed.startIndex, resumed.startPositionMs)
    player.prepare()
    player.play()
    idle()

    assertEquals(listOf("startBook:b1:$at"), host.calls)
  }

  @Test
  fun sentenceCommandsReachHost() {
    assertEquals(SessionResult.RESULT_SUCCESS, send(NarrationCommands.NEXT_SENTENCE).resultCode)
    assertEquals(SessionResult.RESULT_SUCCESS, send(NarrationCommands.PREVIOUS_SENTENCE).resultCode)

    assertEquals(listOf("nextSentence", "previousSentence"), host.calls)
    assertTrue(NarrationCommands.all.contains(NarrationCommands.nextSentence))
    assertFalse(NarrationCommands.pageCommands.contains(NarrationCommands.nextSentence))
  }

  @Test
  fun refusedStartTellsWhy() {
    host.setStatus(NarrationStatus.IDLE)
    idle()
    host.blocked = true
    val blocked = send(NarrationCommands.START, NarrationCommands.startArgs("b2", null)).resultCode
    assertEquals(NarrationRequestResult.BLOCKED, NarrationCommands.requestResult(blocked))
    val seek = send(NarrationCommands.SEEK, NarrationCommands.seekArgs(NarrationStart(1, null))).resultCode
    assertEquals(NarrationRequestResult.BLOCKED, NarrationCommands.requestResult(seek))

    assertEquals(NarrationRequestResult.ACCEPTED, NarrationCommands.requestResult(SessionResult.RESULT_SUCCESS))
    assertEquals(NarrationRequestResult.FAILED, NarrationCommands.requestResult(-3))
    assertTrue(host.calls.isEmpty())
  }

  @Test
  fun movesThatWouldRestartPlaybackAreRefusedWhileBlocked() {
    host.setStatus(NarrationStatus.ERROR)
    idle()
    host.blocked = true

    for (action in listOf(
      NarrationCommands.NEXT_SENTENCE,
      NarrationCommands.PREVIOUS_SENTENCE,
      NarrationCommands.NEXT_PAGE,
      NarrationCommands.PREVIOUS_PAGE,
    )) {
      assertEquals(action, NarrationRequestResult.BLOCKED, NarrationCommands.requestResult(send(action).resultCode))
    }
    assertTrue(host.calls.isEmpty())
  }
}

/** Exposes the buttons Media3's notification provider shows for a session. */
@OptIn(UnstableApi::class)
private class ButtonsOf(
  context: Context,
) : DefaultMediaNotificationProvider(context) {
  fun buttons(
    session: MediaSession,
    commands: Player.Commands,
    preferences: ImmutableList<CommandButton>,
  ): List<CommandButton> = getMediaButtons(session, commands, preferences, true)
}
