package dev.davidv.translator.library.narration

import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps page work at [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE] and [HeavyWorkQueue.PRIORITY_PREFETCH]
 * from cutting narration audio: while narration plays, such a job starts only when at least
 * [thresholdMs] of audio is ready or the synthesis lookahead is full. A full lookahead means the
 * synthesis worker has nothing to do, so the job cannot delay audio that is not ready yet; without
 * it, short sentences would never add up to [thresholdMs] and the visible page would wait for the
 * whole narration. Narration's own work is always admitted, and everything is admitted while
 * narration does not play.
 */
class NarrationWorkGate(
  private val queue: HeavyWorkQueue,
  private val thresholdMs: Long = 10_000,
) {
  /**
   * Applies the gate to [queue] until the returned job is cancelled, which removes it unless another
   * policy has replaced it meanwhile. The queue re-evaluates waiting jobs whenever one of the
   * inputs crosses its limit.
   */
  fun attach(
    scope: CoroutineScope,
    playing: StateFlow<Boolean>,
    readyAudioMs: StateFlow<Long>,
    lookaheadFull: StateFlow<Boolean>,
  ): Job {
    val policy = { priority: Int ->
      priority <= HeavyWorkQueue.PRIORITY_NARRATED_PAGE || !playing.value || readyAudioMs.value >= thresholdMs || lookaheadFull.value
    }
    queue.setAdmission(policy)
    val job =
      scope.launch {
        combine(playing, readyAudioMs, lookaheadFull) { isPlaying, ready, full -> Triple(isPlaying, ready >= thresholdMs, full) }
          .distinctUntilChanged()
          .collect { queue.reevaluate() }
      }
    job.invokeOnCompletion { queue.clearAdmission(policy) }
    return job
  }
}
