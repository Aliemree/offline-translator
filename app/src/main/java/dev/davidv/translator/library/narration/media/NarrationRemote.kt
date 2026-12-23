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

  /** The connected controller; connects first when needed. A failed connection is retried on the next call. */
  suspend fun controller(): MediaController =
    withContext(Dispatchers.Main.immediate) {
      val future =
        connecting ?: MediaController
          .Builder(appContext, SessionToken(appContext, ComponentName(appContext, NarrationService::class.java)))
          .buildAsync()
          .also { connecting = it }
      try {
        future.await()
      } catch (e: Exception) {
        if (connecting === future) connecting = null
        throw e
      }
    }

  /** Starts [bookId] at [at], or where it stopped when null. */
  suspend fun start(
    bookId: String,
    at: NarrationStart?,
  ) {
    send(NarrationCommands.start, NarrationCommands.startArgs(bookId, at))
  }

  suspend fun seek(at: NarrationStart) {
    send(NarrationCommands.seek, NarrationCommands.seekArgs(at))
  }

  /** Sets the sleep timer; null turns it off. */
  suspend fun sleep(choice: SleepChoice?) {
    send(NarrationCommands.sleep, NarrationCommands.sleepArgs(choice))
  }

  suspend fun previousPage() {
    send(NarrationCommands.previousPage, Bundle.EMPTY)
  }

  suspend fun nextPage() {
    send(NarrationCommands.nextPage, Bundle.EMPTY)
  }

  /** Disconnects from the service; a later call connects again. */
  fun release() {
    connecting?.let(MediaController::releaseFuture)
    connecting = null
  }

  private suspend fun send(
    command: SessionCommand,
    args: Bundle,
  ) {
    val result = controller().sendCustomCommand(command, args).await()
    if (result.resultCode != SessionResult.RESULT_SUCCESS) {
      Log.w(TAG, "Narration command ${command.customAction} failed with ${result.resultCode}")
    }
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
