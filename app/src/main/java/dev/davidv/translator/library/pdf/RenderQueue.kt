package dev.davidv.translator.library.pdf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.completeWith
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * What a render is for. The order is the order of urgency among pages of equal visibility: a quick
 * low-resolution picture first, then the full page, then zoomed detail, then pages ahead of the
 * reader.
 */
enum class RenderKind { LOW_RES_BASE, FULL_BASE, REGION, PREFETCH }

/**
 * One render request in a [RenderQueue]. [task] runs on the document's thread once it is taken;
 * [onCancel] runs instead when the ticket is dropped while it waits.
 */
class RenderTicket internal constructor(
  val page: Int,
  val kind: RenderKind,
  val visible: Boolean,
  internal val order: Long,
  internal val task: Runnable?,
  internal val onCancel: (() -> Unit)?,
) {
  enum class State { PENDING, STARTED, CANCELLED, DONE }

  @Volatile
  var state: State = State.PENDING
    internal set
}

/**
 * Orders the renders of one document, which run one at a time because the platform renderer has a
 * single page open. Visible pages come before pages out of view, then by [RenderKind], then in
 * submission order.
 *
 * A waiting render can be cancelled; one already taken by [next] always finishes, since a native
 * page render cannot be stopped. A dropped ticket runs its `onCancel`, outside the queue's lock, so
 * whoever waits for it is told at once. Once the document is [heavy], renders of pages ahead of the
 * reader ([RenderKind.PREFETCH]) are refused, so the visible page never waits behind them.
 *
 * Thread-safe.
 */
class RenderQueue {
  private val lock = Any()
  private val pending = ArrayList<RenderTicket>()
  private var submitted = 0L

  /** True once a page of this document took longer than [dev.davidv.translator.library.HEAVY_PAGE_MS]. */
  @Volatile
  var heavy: Boolean = false
    private set

  /**
   * Queues a render of [page]. The ticket is [RenderTicket.State.CANCELLED] at once when it is a
   * prefetch of a heavy document; its [onCancel] does not run then, since the caller sees the state.
   */
  fun submit(
    page: Int,
    kind: RenderKind,
    visible: Boolean,
    onCancel: (() -> Unit)? = null,
    task: Runnable? = null,
  ): RenderTicket =
    synchronized(lock) {
      val ticket = RenderTicket(page, kind, visible, submitted++, task, onCancel)
      if (heavy && kind == RenderKind.PREFETCH) {
        ticket.state = RenderTicket.State.CANCELLED
      } else {
        pending += ticket
      }
      ticket
    }

  /** Takes the most urgent waiting ticket and marks it started; null when nothing waits. */
  fun next(): RenderTicket? =
    synchronized(lock) {
      val best = pending.minWithOrNull(URGENCY) ?: return null
      pending.remove(best)
      best.state = RenderTicket.State.STARTED
      best
    }

  /** Marks a started ticket finished. */
  fun finish(ticket: RenderTicket) {
    synchronized(lock) {
      if (ticket.state == RenderTicket.State.STARTED) ticket.state = RenderTicket.State.DONE
    }
  }

  /** Cancels [ticket] if it is still waiting; false when it has already started or ended. */
  fun cancel(ticket: RenderTicket): Boolean {
    synchronized(lock) {
      if (ticket.state != RenderTicket.State.PENDING) return false
      pending.remove(ticket)
      ticket.state = RenderTicket.State.CANCELLED
    }
    ticket.onCancel?.invoke()
    return true
  }

  /** Cancels every waiting render of [page]; a render of it already running finishes. */
  fun cancelPending(page: Int) {
    synchronized(lock) { cancelWhere { it.page == page } }.notifyCancelled()
  }

  /** Marks the document heavy and drops the prefetches already waiting. */
  fun markHeavy() {
    synchronized(lock) {
      heavy = true
      cancelWhere { it.kind == RenderKind.PREFETCH }
    }.notifyCancelled()
  }

  /**
   * Queues [work] for [page] and waits for its result. [execute] hands one drain to the document's
   * thread; each drain runs the most urgent ticket waiting at that moment, so the drains always
   * cover the tickets.
   *
   * Throws [RenderSkippedException] when the render is refused or dropped before it starts, and
   * [IllegalStateException] when [execute] refuses work because the document is closed. A caller
   * cancelled while its render waits takes it out of the queue; one cancelled while [work] runs
   * leaves the result to [onAbandoned], on whichever thread sees it last, so a finished picture is
   * never silently lost.
   */
  suspend fun <T> render(
    page: Int,
    kind: RenderKind,
    visible: Boolean,
    execute: (Runnable) -> Unit,
    onAbandoned: (T) -> Unit = {},
    work: () -> T,
  ): T {
    val result = CompletableDeferred<T>()
    // Set by whichever of the worker and a leaving caller comes second to the result.
    val claimed = AtomicBoolean(false)
    val delivered = AtomicReference<Result<T>?>(null)
    val ticket =
      submit(
        page,
        kind,
        visible,
        onCancel = { result.completeExceptionally(RenderSkippedException("page $page: $kind render dropped")) },
      ) {
        val outcome = runCatching(work)
        delivered.set(outcome)
        if (claimed.compareAndSet(false, true)) {
          result.completeWith(outcome)
        } else {
          outcome.onSuccess(onAbandoned)
        }
      }
    if (ticket.state == RenderTicket.State.CANCELLED) throw RenderSkippedException("page $page: prefetch of a heavy document")
    try {
      execute {
        val next = next() ?: return@execute
        try {
          next.task?.run()
        } finally {
          finish(next)
        }
      }
    } catch (e: RejectedExecutionException) {
      cancel(ticket)
      throw IllegalStateException("Document is closed", e)
    }
    try {
      return result.await()
    } catch (e: CancellationException) {
      if (!cancel(ticket) && !claimed.compareAndSet(false, true)) {
        // The worker delivered between the cancellation and this line; nobody else will read it.
        delivered.get()?.onSuccess(onAbandoned)
      }
      throw e
    }
  }

  /** Removes the matching waiting tickets; the caller runs their callbacks once it holds no lock. */
  private fun cancelWhere(match: (RenderTicket) -> Boolean): List<RenderTicket> {
    val dropped = ArrayList<RenderTicket>()
    val iterator = pending.iterator()
    while (iterator.hasNext()) {
      val ticket = iterator.next()
      if (match(ticket)) {
        iterator.remove()
        ticket.state = RenderTicket.State.CANCELLED
        dropped += ticket
      }
    }
    return dropped
  }

  private fun List<RenderTicket>.notifyCancelled() = forEach { it.onCancel?.invoke() }

  private companion object {
    val URGENCY: Comparator<RenderTicket> =
      compareBy<RenderTicket>({ !it.visible }, { it.kind.ordinal }, { it.order })
  }
}
