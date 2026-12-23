package dev.davidv.translator.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One value per key, created at most once at a time in [scope]. Callers only wait for it, so a
 * caller that leaves never cancels a creation other callers are waiting for. A successful value
 * is kept until [remove]; a failure is passed to the waiting callers and not kept, so the next
 * call tries again.
 */
class SharedResults<K, V>(
  private val scope: CoroutineScope,
) {
  private val lock = Any()
  private val values = HashMap<K, CompletableDeferred<V>>()

  suspend fun get(
    key: K,
    create: suspend () -> V,
  ): V {
    val (deferred, owner) =
      synchronized(lock) {
        values[key]?.let { it to false } ?: CompletableDeferred<V>().also { values[key] = it }.let { it to true }
      }
    if (owner) {
      val job =
        scope.launch {
          try {
            deferred.complete(create())
          } catch (e: Throwable) {
            fail(key, deferred, e)
          }
        }
      // A scope cancelled before the creation ran must not leave callers waiting forever.
      job.invokeOnCompletion { cause -> if (cause != null) fail(key, deferred, cause) }
    }
    return deferred.await()
  }

  private fun fail(
    key: K,
    deferred: CompletableDeferred<V>,
    cause: Throwable,
  ) {
    synchronized(lock) { if (values[key] === deferred) values.remove(key) }
    deferred.completeExceptionally(cause)
  }

  /** Forgets [key]; callers still waiting for its creation are cancelled. */
  fun remove(key: K) {
    synchronized(lock) { values.remove(key) }?.cancel()
  }
}
