package dev.davidv.translator.library.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs memory-heavy work (OCR, translation, speech synthesis) one block at a time, so two large
 * models are never active together on a 4 GB device.
 *
 * Waiting jobs start in order of [run]'s `priority` (smaller first), first come first served
 * within a priority. A job also needs its `admit` gate to return true when it is picked; a job
 * whose gate is closed keeps its place and is skipped. Gates are evaluated again whenever a job
 * is queued or finishes and on [reevaluate]. An admission policy set with [setAdmission] applies
 * to every job on top of its own gate.
 *
 * A job queued with a [WorkPriority] can be boosted while it waits, so a request that needs the
 * same result sooner (the visible page after its prefetch was queued) moves the queued job ahead
 * instead of waiting behind every job of the lower priority.
 *
 * Priorities: [PRIORITY_NARRATION] and [PRIORITY_NARRATED_PAGE] are reserved for narration,
 * [PRIORITY_VISIBLE_PAGE] serves the page on screen and [PRIORITY_PREFETCH] the pages after it.
 *
 * The block runs in the caller's coroutine on [dispatcher]. Cancelling the caller removes a job
 * that has not started; a started block is cancelled and the next job starts only after it has
 * returned, so blocks never overlap even when the native call inside ignores cancellation.
 */
class HeavyWorkQueue(
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private class Ticket(
    val priority: WorkPriority,
    val order: Long,
    val admit: () -> Boolean,
  ) {
    val start = CompletableDeferred<Unit>()
  }

  private val lock = Any()
  private val waiting = mutableListOf<Ticket>()
  private var running = false
  private var nextOrder = 0L
  private var admission: ((priority: Int) -> Boolean)? = null

  /**
   * Waits for a turn, then runs [block] and returns its result or rethrows its exception.
   * [admit] must be fast and must not throw; it is called while the queue is locked.
   */
  suspend fun <T> run(
    priority: Int,
    admit: () -> Boolean = { true },
    block: suspend () -> T,
  ): T = run(WorkPriority(priority), admit, block)

  /** As [run] with a fixed priority; [priority] is read each time the next job is picked. */
  suspend fun <T> run(
    priority: WorkPriority,
    admit: () -> Boolean = { true },
    block: suspend () -> T,
  ): T {
    val ticket = synchronized(lock) { Ticket(priority, nextOrder++, admit).also { waiting.add(it) } }
    startNext()
    try {
      ticket.start.await()
    } catch (e: CancellationException) {
      val wasWaiting = synchronized(lock) { waiting.remove(ticket) }
      // The turn arrived together with the cancellation; it is handed to the next job.
      if (!wasWaiting) finish()
      throw e
    }
    try {
      return withContext(dispatcher) { block() }
    } finally {
      finish()
    }
  }

  /** True while no job runs or waits, for example before freeing memory that jobs may need. */
  fun isIdle(): Boolean = synchronized(lock) { !running && waiting.isEmpty() }

  /** Number of jobs waiting for a turn, for tests and diagnostics. */
  fun waitingCount(): Int = synchronized(lock) { waiting.size }

  /** Re-evaluates the gates of waiting jobs; call it when the condition behind a gate changes. */
  fun reevaluate() = startNext()

  /**
   * Sets the policy that a job's current priority must pass, besides its own gate, before the job
   * may start, or removes it when [policy] is null. Waiting jobs are evaluated again at once.
   * [policy] must be fast and must not throw; it is called while the queue is locked.
   */
  fun setAdmission(policy: ((priority: Int) -> Boolean)?) {
    synchronized(lock) { admission = policy }
    reevaluate()
  }

  /** Removes [policy] when it is still the one set, so a policy set later by another owner stays. */
  fun clearAdmission(policy: (priority: Int) -> Boolean) {
    synchronized(lock) { if (admission === policy) admission = null }
    reevaluate()
  }

  private fun finish() {
    synchronized(lock) { running = false }
    startNext()
  }

  private fun startNext() {
    val next =
      synchronized(lock) {
        if (running) return
        val policy = admission
        val ticket =
          waiting
            .filter { it.admit() && (policy == null || policy(it.priority.current)) }
            .minWithOrNull(compareBy<Ticket>({ it.priority.current }, { it.order }))
            ?: return
        waiting.remove(ticket)
        running = true
        ticket
      }
    next.start.complete(Unit)
  }

  companion object {
    const val PRIORITY_NARRATION = 0
    const val PRIORITY_NARRATED_PAGE = 1
    const val PRIORITY_VISIBLE_PAGE = 2
    const val PRIORITY_PREFETCH = 3
  }
}

/** Priority of one queued job; [boost] only ever moves it ahead (to a smaller value). */
class WorkPriority(
  initial: Int,
) {
  private val value = AtomicInteger(initial)

  val current: Int get() = value.get()

  fun boost(priority: Int) {
    // compareAndSet loop: AtomicInteger.getAndUpdate needs API 24, minSdk is 23.
    while (true) {
      val old = value.get()
      if (priority >= old || value.compareAndSet(old, priority)) return
    }
  }
}
