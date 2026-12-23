package dev.davidv.translator.library.narration.media

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationHost
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.focus.BecomingNoisyReceiver
import dev.davidv.translator.library.narration.focus.FocusAction
import dev.davidv.translator.library.narration.focus.FocusPolicy
import dev.davidv.translator.library.narration.focus.NarrationAudioFocus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The app-wide narration as a Media3 player, so the media session, its notification, the lock
 * screen and headset buttons control [host].
 *
 * The player has one media item while a book is selected: the book (media id = book id) with its
 * title and the page being read ([pageLabel] of the 1-based page number). A narration error is
 * reported with [errorMessage]. Its duration is unknown
 * and it is not seekable, because narration moves by sentence and page, not by time. Next and
 * previous move one sentence; the playback speed is the session speed in 0.5–2×.
 *
 * A play request takes audio focus first and does nothing when focus is refused. Setting media
 * items (playback resumption after the process died) only records the book; the play request that
 * follows starts it, so focus is requested before audio starts. Focus, the headphone-unplug
 * receiver and [policy] follow [PlaybackFocusCoordinator].
 *
 * All calls run on the thread of `looper`.
 */
@OptIn(UnstableApi::class)
class NarrationPlayer(
  looper: Looper,
  private val host: NarrationHost,
  private val pageLabel: (Int) -> String,
  private val errorMessage: () -> String,
  private val focus: NarrationAudioFocus,
  private val policy: FocusPolicy,
  private val noisy: BecomingNoisyReceiver,
) : SimpleBasePlayer(looper) {
  private val coordinator =
    PlaybackFocusCoordinator(
      policy,
      requestFocus = focus::request,
      abandonFocus = focus::abandon,
      setNoisyActive = noisy::setActive,
    )

  private val scope = CoroutineScope(SupervisorJob() + Handler(looper).asCoroutineDispatcher())

  // A book from setMediaItems, started by the next play request.
  private var pendingStart: NarrationCommands.StartRequest? = null

  // PlaybackException has identity equality; one stretch of the same narration error keeps one
  // instance, so controllers are told about it once, and the next error after a recovery again.
  private var shownError: NarrationError? = null
  private var shownException: PlaybackException? = null

  init {
    var shownBook = host.state.value.bookId
    scope.launch {
      host.state.collect { state ->
        // A recorded book belongs to the narration it was set on; another book replaces it.
        if (state.bookId != shownBook) {
          shownBook = state.bookId
          pendingStart = null
        }
        val status = state.snapshot.status
        coordinator.onActiveChanged(status in ACTIVE_STATUSES)
        if (state.bookId == null || status == NarrationStatus.ERROR) coordinator.onPlaybackImpossible()
        invalidateState()
      }
    }
  }

  /** Starts [bookId] at [at] (its saved place when null) as a user's play; returns whether it was let through. */
  fun start(
    bookId: String,
    at: NarrationStart?,
  ): NarrationRequestResult {
    playRefusal()?.let { return it }
    pendingStart = null
    launchStart(bookId, at)
    return NarrationRequestResult.ACCEPTED
  }

  /**
   * Starts [bookId] for a play that was granted focus. A start that narration refuses without a
   * state change (playback blocked meanwhile, the book deleted) gives the focus back.
   */
  private fun launchStart(
    bookId: String,
    at: NarrationStart?,
  ) {
    scope.launch { if (!host.startBook(bookId, at)) coordinator.onPlaybackImpossible() }
  }

  /**
   * Moves narration to [at]. Paused or playing narration only moves; otherwise the move starts
   * playback, which is a user's play and needs focus; while playback is blocked such a move is
   * ignored by narration, so no focus is taken.
   */
  fun seek(at: NarrationStart): NarrationRequestResult {
    val status = host.state.value.snapshot.status
    val moves = status == NarrationStatus.PAUSED || status in ACTIVE_STATUSES
    if (!moves) playRefusal()?.let { return it }
    host.seekTo(at)
    return NarrationRequestResult.ACCEPTED
  }

  /**
   * Runs a sentence or page move ([action]). A move of playing or paused narration only moves; a
   * move of ended or failed narration starts playback again, so it is a user's play and needs
   * focus and no block, like [seek].
   */
  fun move(action: () -> Unit): NarrationRequestResult {
    val status = host.state.value.snapshot.status
    val moves = status == NarrationStatus.PAUSED || status in ACTIVE_STATUSES
    if (!moves) playRefusal()?.let { return it }
    action()
    return NarrationRequestResult.ACCEPTED
  }

  /**
   * Why a user's play cannot start now, or null when it may: playback is blocked (no focus is
   * taken then, which would silence other apps for nothing) or focus was refused.
   */
  private fun playRefusal(): NarrationRequestResult? =
    when {
      host.playbackBlocked -> NarrationRequestResult.BLOCKED
      !coordinator.onUserPlay() -> NarrationRequestResult.NO_FOCUS
      else -> null
    }

  /** Applies a focus change: a loss pauses, a regain after a transient loss plays on. */
  fun onFocusAction(action: FocusAction) {
    coordinator.onFocusAction(action)
    when (action) {
      FocusAction.PAUSE -> host.pause()
      FocusAction.RESUME -> host.play()
      FocusAction.NONE -> Unit
    }
  }

  /** Audio is about to move to the speaker; narration pauses as if the user paused it. */
  fun onNoisy() {
    userPause()
  }

  override fun getState(): State {
    val ui = host.state.value
    val snapshot = ui.snapshot
    val bookId = ui.bookId
    val mapping = playbackMapping(bookId != null, snapshot.status)
    val builder =
      State
        .Builder()
        .setAvailableCommands(COMMANDS)
        .setPlaybackState(mapping.playbackState)
        .setPlayWhenReady(mapping.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setPlaybackParameters(PlaybackParameters(snapshot.speed))
    if (mapping.error) {
      builder.setPlayerError(exceptionFor(snapshot.error))
    } else {
      shownError = null
      shownException = null
    }
    if (bookId != null) builder.setPlaylist(listOf(itemData(bookId, ui)))
    return builder.build()
  }

  override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
    if (playWhenReady) userPlay() else userPause()
    return Futures.immediateVoidFuture()
  }

  override fun handleStop(): ListenableFuture<*> {
    pendingStart = null
    coordinator.onUserPause()
    host.stop()
    return Futures.immediateVoidFuture()
  }

  override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
    host.setSpeed(playbackParameters.speed.coerceIn(MIN_SPEED, MAX_SPEED))
    return Futures.immediateVoidFuture()
  }

  override fun handleSeek(
    mediaItemIndex: Int,
    positionMs: Long,
    seekCommand: Int,
  ): ListenableFuture<*> {
    when (seekAction(seekCommand)) {
      SeekAction.NEXT_SENTENCE -> host.nextSentence()
      SeekAction.PREVIOUS_SENTENCE -> host.previousSentence()
      SeekAction.NONE -> Unit
    }
    return Futures.immediateVoidFuture()
  }

  override fun handleSetMediaItems(
    mediaItems: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ): ListenableFuture<*> {
    val item = mediaItems.getOrNull(if (startIndex == C.INDEX_UNSET) 0 else startIndex)
    pendingStart =
      if (item == null || item.mediaId == MediaItem.DEFAULT_MEDIA_ID) {
        null
      } else {
        NarrationCommands.StartRequest(item.mediaId, item.requestMetadata.extras?.let(NarrationCommands::readSeek))
      }
    return Futures.immediateVoidFuture()
  }

  override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

  // Narration plays one book; requests to edit a playlist are accepted and ignored.
  override fun handleAddMediaItems(
    index: Int,
    mediaItems: List<MediaItem>,
  ): ListenableFuture<*> = Futures.immediateVoidFuture()

  override fun handleMoveMediaItems(
    fromIndex: Int,
    toIndex: Int,
    newIndex: Int,
  ): ListenableFuture<*> = Futures.immediateVoidFuture()

  override fun handleReplaceMediaItems(
    fromIndex: Int,
    toIndex: Int,
    mediaItems: List<MediaItem>,
  ): ListenableFuture<*> = Futures.immediateVoidFuture()

  override fun handleRemoveMediaItems(
    fromIndex: Int,
    toIndex: Int,
  ): ListenableFuture<*> = Futures.immediateVoidFuture()

  override fun handleRelease(): ListenableFuture<*> {
    coordinator.release()
    scope.cancel()
    return Futures.immediateVoidFuture()
  }

  private fun userPlay() {
    val pending = pendingStart
    if (pending == null && host.state.value.bookId == null) return
    // A blocked narration ignores the play; taking focus would silence other apps for nothing.
    if (host.playbackBlocked || !coordinator.onUserPlay()) return
    if (pending != null) {
      pendingStart = null
      launchStart(pending.bookId, pending.at)
    } else {
      host.play()
      // Blocked between the check and the play: narration ignored it, so focus goes back.
      if (host.playbackBlocked) coordinator.onPlaybackImpossible()
    }
  }

  private fun userPause() {
    pendingStart = null
    coordinator.onUserPause()
    host.pause()
  }

  private fun itemData(
    bookId: String,
    ui: NarrationUiState,
  ): MediaItemData {
    val snapshot = ui.snapshot
    // A sentence the sleep timer held back was not heard; the page shown is the one heard last.
    val target = snapshot.seekTarget?.takeUnless { snapshot.sleepHeld && snapshot.active != null }
    val page = (target ?: snapshot.active)?.pageIndex
    val metadata =
      MediaMetadata
        .Builder()
        .setTitle(ui.bookTitle)
        .setArtist(page?.let { pageLabel(it + 1) })
        .build()
    val item =
      MediaItem
        .Builder()
        .setMediaId(bookId)
        .setMediaMetadata(metadata)
        .build()
    return MediaItemData
      .Builder(bookId)
      .setMediaItem(item)
      .setDurationUs(C.TIME_UNSET)
      .setIsSeekable(false)
      .build()
  }

  private fun exceptionFor(error: NarrationError?): PlaybackException {
    val shown = shownException
    if (shown != null && error == shownError) return shown
    return PlaybackException(errorMessage(), null, PlaybackException.ERROR_CODE_UNSPECIFIED).also {
      shownError = error
      shownException = it
    }
  }

  companion object {
    private const val MIN_SPEED = 0.5f
    private const val MAX_SPEED = 2f

    /**
     * The player commands narration supports. Setting media items and preparing are there so
     * playback resumption after process death can hand the last book to the player.
     */
    val COMMANDS: Player.Commands =
      Player.Commands
        .Builder()
        .addAll(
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
          Player.COMMAND_RELEASE,
        ).build()

    /**
     * A player for [host] on [looper] with its own focus policy, audio focus and unplug receiver,
     * all held through the application context.
     */
    fun create(
      context: Context,
      looper: Looper,
      host: NarrationHost,
      pageLabel: (Int) -> String,
      errorMessage: () -> String,
    ): NarrationPlayer {
      val app = context.applicationContext
      val policy = FocusPolicy()
      var player: NarrationPlayer? = null
      val focus =
        NarrationAudioFocus(
          app.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
          Handler(looper),
          policy,
          playing = { host.state.value.snapshot.status in ACTIVE_STATUSES },
          onAction = { action -> player?.onFocusAction(action) },
        )
      val noisy = BecomingNoisyReceiver(app) { player?.onNoisy() }
      return NarrationPlayer(looper, host, pageLabel, errorMessage, focus, policy, noisy).also { player = it }
    }
  }
}
