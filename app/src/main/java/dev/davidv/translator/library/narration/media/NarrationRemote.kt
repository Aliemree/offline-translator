package dev.davidv.translator.library.narration.media

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.SleepChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The app's connection to [NarrationService]. Screens send narration requests through it, so a
 * start from the reader goes through the media session like a headset play: it takes audio focus,
 * and Media3 brings the service to the foreground while narration plays.
 *
 * One controller is connected on first use and shared; [release] disconnects it. All calls run on
 * the main thread, where the controller lives.
 */
class NarrationRemote(
  context: Context,
) {
  private val appContext = context.applicationContext
  private var connecting: ListenableFuture<MediaController>? = null

  /**
   * The connected controller; connects first when needed. A controller that lost its connection
   * (for example after the service stopped) is released and replaced, and a failed connection is
   * retried on the next call.
   */
  suspend fun controller(): MediaController =
    withContext(Dispatchers.Main.immediate) {
      val cached = connecting
      if (cached != null && cached.isDone) {
        val connected = runCatching { cached.get() }.getOrNull()?.isConnected == true
        if (!connected) release()
      }
      val future = connecting ?: connect().also { connecting = it }
      try {
        future.await()
      } catch (e: Exception) {
        if (connecting === future) connecting = null
        throw e
      }
    }

  /** Starts [bookId] at [at], or where it stopped when null; returns what the session did with it. */
  suspend fun start(
    bookId: String,
    at: NarrationStart?,
  ): NarrationRequestResult = send(NarrationCommands.start, NarrationCommands.startArgs(bookId, at))

  /** Moves narration to [at]; returns what the session did with it. */
  suspend fun seek(at: NarrationStart): NarrationRequestResult = send(NarrationCommands.seek, NarrationCommands.seekArgs(at))

  /** Sets the sleep timer, null turns it off; returns whether the session accepted it. */
  suspend fun sleep(choice: SleepChoice?): Boolean = accepted(NarrationCommands.sleep, NarrationCommands.sleepArgs(choice))

  /** Returns whether the session accepted the request. */
  suspend fun previousPage(): Boolean = accepted(NarrationCommands.previousPage, Bundle.EMPTY)

  /** Returns whether the session accepted the request. */
  suspend fun nextPage(): Boolean = accepted(NarrationCommands.nextPage, Bundle.EMPTY)

  /** Returns whether the session accepted the request. */
  suspend fun previousSentence(): Boolean = accepted(NarrationCommands.previousSentence, Bundle.EMPTY)

  /** Returns whether the session accepted the request. */
  suspend fun nextSentence(): Boolean = accepted(NarrationCommands.nextSentence, Bundle.EMPTY)

  /**
   * Pauses narration through the media session, the way a pause from the notification does, so
   * audio focus is given back and no resume is left pending. Returns false when the session could
   * not be reached.
   */
  suspend fun pause(): Boolean =
    try {
      withContext(Dispatchers.Main.immediate) { controller().pause() }
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Narration pause was not delivered", e)
      false
    }

  /** Disconnects from the service; a later call connects again. */
  fun release() {
    connecting?.let(MediaController::releaseFuture)
    connecting = null
  }

  private fun connect(): ListenableFuture<MediaController> =
    MediaController
      .Builder(appContext, SessionToken(appContext, ComponentName(appContext, NarrationService::class.java)))
      .buildAsync()

  private suspend fun accepted(
    command: SessionCommand,
    args: Bundle,
  ): Boolean = send(command, args) == NarrationRequestResult.ACCEPTED

  /**
   * Sends [command] and reports what the session did with it. A connection failure is logged and
   * reported as [NarrationRequestResult.FAILED], so callers can tell the user nothing happened.
   */
  private suspend fun send(
    command: SessionCommand,
    args: Bundle,
  ): NarrationRequestResult {
    val result =
      try {
        // The controller accepts calls only on the main thread; callers may be on any thread.
        withContext(Dispatchers.Main.immediate) { controller().sendCustomCommand(command, args) }.await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Narration command ${command.customAction} was not delivered", e)
        return NarrationRequestResult.FAILED
      }
    if (result.resultCode != SessionResult.RESULT_SUCCESS) {
      Log.w(TAG, "Narration command ${command.customAction} failed with ${result.resultCode}")
    }
    return NarrationCommands.requestResult(result.resultCode)
  }

  /**
   * Waits for this future on the main thread. Cancelling the wait leaves the future running,
   * because the controller connection is shared.
   */
  private suspend fun <T> ListenableFuture<T>.await(): T =
    suspendCancellableCoroutine { continuation ->
      addListener(
        {
          try {
            continuation.resume(get())
          } catch (e: ExecutionException) {
            continuation.resumeWithException(e.cause ?: e)
          } catch (e: java.util.concurrent.CancellationException) {
            continuation.cancel(e)
          }
        },
        ContextCompat.getMainExecutor(appContext),
      )
    }

  private companion object {
    const val TAG = "NarrationRemote"
  }
}
