package dev.davidv.translator.library.narration.media

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dev.davidv.translator.MainActivity
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationHost
import dev.davidv.translator.library.narration.NarrationHostProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Hosts the narration media session, so narration plays in the background with a media
 * notification and is controlled from the lock screen, headsets and other media controllers.
 *
 * The notification shows the book title and page with play/pause, previous/next sentence and
 * previous/next page; tapping it opens the reader of the narrated book. Media3 puts the service in
 * the foreground only while narration plays, which only a user's play starts. A headset play while
 * the process is not running resumes the last narrated book at its saved sentence
 * ([MediaSession.Callback.onPlaybackResumption]).
 *
 * The service stops itself when narration has not played for [IDLE_TIMEOUT_MS], and when the app's
 * task is removed while narration is not playing. The narration itself belongs to the application
 * and outlives the service.
 */
@OptIn(UnstableApi::class)
class NarrationService : MediaSessionService() {
  private var session: MediaSession? = null
  private lateinit var player: NarrationPlayer
  private lateinit var host: NarrationHost
  private lateinit var handler: Handler
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val callback = SessionCallback()

  private val idleStop = Runnable { pauseAllPlayersAndStopSelf() }

  private val playbackListener =
    object : Player.Listener {
      override fun onEvents(
        player: Player,
        events: Player.Events,
      ) {
        if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) scheduleIdleStop()
      }
    }

  override fun onCreate() {
    super.onCreate()
    running = true
    host = (application as? NarrationHostProvider)?.narrationHost()
      ?: testHost
      ?: error("The application does not provide narration")
    handler = Handler(mainLooper)
    player =
      NarrationPlayer.create(
        this,
        mainLooper,
        host,
        pageLabel = { page -> getString(R.string.narration_notification_page, page) },
        errorMessage = { getString(R.string.narration_error) },
      )
    player.addListener(playbackListener)
    // A paused service stays in the foreground for Media3's default grace, so a play from a headset,
    // the notification or the lock screen can resume while the app is in the background.
    foregroundTimeoutOverrideMs?.let(::setForegroundServiceTimeoutMs)
    setMediaNotificationProvider(
      DefaultMediaNotificationProvider
        .Builder(this)
        .setChannelName(R.string.narration_channel_name)
        .build()
        .apply { setSmallIcon(R.drawable.ic_translate_button) },
    )
    session =
      MediaSession
        .Builder(this, player)
        .setCallback(callback)
        .setMediaButtonPreferences(mediaButtons())
        .setSessionActivity(sessionActivity(host.state.value.bookId))
        .build()
    scope.launch {
      host.state
        .map { it.bookId }
        .distinctUntilChanged()
        .collect { bookId -> session?.setSessionActivity(sessionActivity(bookId)) }
    }
    scheduleIdleStop()
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

  override fun onTaskRemoved(rootIntent: Intent?) {
    if (stopsOnTaskRemoved(isPlaybackOngoing, player.playWhenReady)) pauseAllPlayersAndStopSelf()
  }

  override fun onDestroy() {
    running = false
    handler.removeCallbacks(idleStop)
    scope.cancel()
    session?.run {
      player.release()
      release()
    }
    session = null
    super.onDestroy()
  }

  @VisibleForTesting
  internal val mediaSession: MediaSession? get() = session

  @VisibleForTesting
  internal val sessionCallback: MediaSession.Callback get() = callback

  /** Stops the service after [IDLE_TIMEOUT_MS] unless narration plays or loads after a play. */
  private fun scheduleIdleStop() {
    handler.removeCallbacks(idleStop)
    val playing = player.playWhenReady && (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
    if (!playing) handler.postDelayed(idleStop, IDLE_TIMEOUT_MS)
  }

  /**
   * The notification's buttons beside play/pause: the previous/next item buttons are named as the
   * sentence moves they are (Media3 would call them "previous item"), and the page buttons use the
   * reader's page icons so they do not look like seeking within the audio.
   */
  private fun mediaButtons(): List<CommandButton> =
    listOf(
      CommandButton
        .Builder(CommandButton.ICON_PREVIOUS)
        .setPlayerCommand(Player.COMMAND_SEEK_TO_PREVIOUS)
        .setDisplayName(getString(R.string.narration_prev_sentence))
        .setSlots(CommandButton.SLOT_BACK)
        .build(),
      CommandButton
        .Builder(CommandButton.ICON_NEXT)
        .setPlayerCommand(Player.COMMAND_SEEK_TO_NEXT)
        .setDisplayName(getString(R.string.narration_next_sentence))
        .setSlots(CommandButton.SLOT_FORWARD)
        .build(),
      CommandButton
        .Builder(CommandButton.ICON_UNDEFINED)
        .setCustomIconResId(R.drawable.chevron_left)
        .setSessionCommand(NarrationCommands.previousPage)
        .setDisplayName(getString(R.string.narration_previous_page))
        .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
        .build(),
      CommandButton
        .Builder(CommandButton.ICON_UNDEFINED)
        .setCustomIconResId(R.drawable.chevron_right)
        .setSessionCommand(NarrationCommands.nextPage)
        .setDisplayName(getString(R.string.narration_next_page))
        .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
        .build(),
    )

  /**
   * Opens the app on the reader of [bookId], the narrated book, when the notification or the
   * lock screen card is tapped; without a book it opens the app. An activity already running
   * receives it as a new intent instead of being recreated. Each book has its own intent data, so
   * the pending intent of one book is never the one updated for another.
   */
  private fun sessionActivity(bookId: String?): PendingIntent {
    val intent =
      Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .apply {
          if (bookId != null) {
            data = MainActivity.bookUri(bookId)
            putExtra(MainActivity.EXTRA_OPEN_BOOK, bookId)
          }
        }
    return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  private inner class SessionCallback : MediaSession.Callback {
    /**
     * The app itself and the system (notification, lock screen) may send every narration command;
     * other apps get only the page commands behind the notification buttons.
     */
    override fun onConnect(
      session: MediaSession,
      controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
      val base =
        if (controller.isTrusted) {
          MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
        } else {
          MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS
        }
      val custom = if (controller.isTrusted) NarrationCommands.all else NarrationCommands.pageCommands
      return MediaSession.ConnectionResult
        .AcceptedResultBuilder(session, controller)
        .setAvailableSessionCommands(base.buildUpon().addSessionCommands(custom).build())
        .build()
    }

    override fun onCustomCommand(
      session: MediaSession,
      controller: MediaSession.ControllerInfo,
      customCommand: SessionCommand,
      args: Bundle,
    ): ListenableFuture<SessionResult> {
      val accepted = NarrationRequestResult.ACCEPTED
      val outcome: NarrationRequestResult? =
        when (customCommand.customAction) {
          // A move of ended or failed narration plays again, so it passes the player's checks.
          NarrationCommands.PREVIOUS_PAGE -> player.move(host::previousPage)
          NarrationCommands.NEXT_PAGE -> player.move(host::nextPage)
          NarrationCommands.PREVIOUS_SENTENCE -> player.move(host::previousSentence)
          NarrationCommands.NEXT_SENTENCE -> player.move(host::nextSentence)
          NarrationCommands.START -> NarrationCommands.readStart(args)?.let { player.start(it.bookId, it.at) }
          NarrationCommands.SEEK -> NarrationCommands.readSeek(args)?.let { player.seek(it) }
          NarrationCommands.SLEEP -> NarrationCommands.readSleep(args)?.let { accepted.also { _ -> host.setSleepTimer(it.choice) } }
          else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
      // A refused start or seek tells the sender why, so the reader can say so.
      val code = outcome?.let(NarrationCommands::resultCode) ?: SessionError.ERROR_BAD_VALUE
      return Futures.immediateFuture(SessionResult(code))
    }

    /**
     * The last narrated book, as one media item whose id is the book id and whose request extras
     * hold its saved sentence. Media3 sets it on the player and plays it, which starts the book
     * there. Fails when no book was narrated or it was deleted.
     */
    override fun onPlaybackResumption(
      mediaSession: MediaSession,
      controller: MediaSession.ControllerInfo,
      isForPlayback: Boolean,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
      val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
      scope.launch {
        try {
          val last = host.lastBook()
          if (last == null) {
            result.setException(UnsupportedOperationException("No narrated book to resume"))
            return@launch
          }
          val (bookId, at) = last
          val title = host.state.value.takeIf { it.bookId == bookId }?.bookTitle
          val item =
            MediaItem
              .Builder()
              .setMediaId(bookId)
              .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
              .setRequestMetadata(
                MediaItem.RequestMetadata
                  .Builder()
                  .setExtras(NarrationCommands.seekArgs(at))
                  .build(),
              ).build()
          result.set(MediaSession.MediaItemsWithStartPosition(listOf(item), 0, 0L))
        } catch (e: CancellationException) {
          result.cancel(false)
          throw e
        } catch (e: Exception) {
          result.setException(e)
        }
      }
      return result
    }
  }

  companion object {
    /** How long the service stays without narration playing before it stops itself. */
    const val IDLE_TIMEOUT_MS = 10 * 60 * 1000L

    /** True from the service's creation to its destruction in this process. */
    @Volatile
    var running: Boolean = false
      private set

    /** The narration host used when the application does not provide one; for Robolectric tests. */
    @VisibleForTesting
    @Volatile
    var testHost: NarrationHost? = null

    /** Replaces the foreground grace after a pause for services created after it is set; for instrumented tests. */
    @VisibleForTesting
    @Volatile
    var foregroundTimeoutOverrideMs: Long? = null
  }
}
