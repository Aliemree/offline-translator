package dev.davidv.translator.storage

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs the cache cleanup ([enforce]) in the background when [request]ed: at start-up and after a
 * book joins the library. It never runs beside reading or narration work: before each run it
 * waits, checking every [pollMs], until [canRun] says the app is in the foreground and idle, and
 * gives up after [maxWaitMs] until the next request. Requests that arrive while one waits or runs
 * are merged into one later run. It does not use the heavy work queue, so it never delays a page.
 */
class CacheQuotaRunner(
  scope: CoroutineScope,
  private val canRun: () -> Boolean,
  private val enforce: suspend () -> Unit,
  private val clock: () -> Long = System::currentTimeMillis,
  private val pollMs: Long = POLL_MS,
  private val maxWaitMs: Long = MAX_WAIT_MS,
) {
  private val requests = Channel<Unit>(Channel.CONFLATED)

  init {
    scope.launch {
      for (request in requests) runWhenIdle()
    }
  }

  fun request() {
    requests.trySend(Unit)
  }

  private suspend fun runWhenIdle() {
    val giveUpAt = clock() + maxWaitMs
    while (!canRun()) {
      if (clock() >= giveUpAt) return
      delay(pollMs)
    }
    try {
      enforce()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // A cleanup that fails leaves the caches as they were; the next request tries again.
      Log.w(TAG, "Cache cleanup failed: ${e.javaClass.simpleName}")
    }
  }

  private companion object {
    const val TAG = "CacheQuotaRunner"
    const val POLL_MS = 30_000L
    const val MAX_WAIT_MS = 30 * 60_000L
  }
}
