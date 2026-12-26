package dev.davidv.translator.library.pdf

/**
 * What a render is for. The order is the order of urgency among pages of equal visibility: a quick
 * low-resolution picture first, then the full page, then zoomed detail, then pages ahead of the
 * reader.
 */
enum class RenderKind { LOW_RES_BASE, FULL_BASE, REGION, PREFETCH }

/** One render request in a [RenderQueue]. [task] runs on the document's thread once it is taken. */
class RenderTicket internal constructor(
  val page: Int,
  val kind: RenderKind,
  val visible: Boolean,
  internal val order: Long,
  internal val task: Runnable?,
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
 * page render cannot be stopped. Once the document is [heavy], renders of pages ahead of the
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
   * prefetch of a heavy document.
   */
  fun submit(
    page: Int,
    kind: RenderKind,
    visible: Boolean,
    task: Runnable? = null,
  ): RenderTicket =
    synchronized(lock) {
      val ticket = RenderTicket(page, kind, visible, submitted++, task)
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
  fun cancel(ticket: RenderTicket): Boolean =
    synchronized(lock) {
      if (ticket.state != RenderTicket.State.PENDING) return false
      pending.remove(ticket)
      ticket.state = RenderTicket.State.CANCELLED
      true
    }

  /** Cancels every waiting render of [page]; a render of it already running finishes. */
  fun cancelPending(page: Int) {
    synchronized(lock) { cancelWhere { it.page == page } }
  }

  /** Marks the document heavy and drops the prefetches already waiting. */
  fun markHeavy() {
    synchronized(lock) {
      heavy = true
      cancelWhere { it.kind == RenderKind.PREFETCH }
    }
  }

  private fun cancelWhere(match: (RenderTicket) -> Boolean) {
    val iterator = pending.iterator()
    while (iterator.hasNext()) {
      val ticket = iterator.next()
      if (match(ticket)) {
        iterator.remove()
        ticket.state = RenderTicket.State.CANCELLED
      }
    }
  }

  private companion object {
    val URGENCY: Comparator<RenderTicket> =
      compareBy<RenderTicket>({ !it.visible }, { it.kind.ordinal }, { it.order })
  }
}
