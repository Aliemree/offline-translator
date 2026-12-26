package dev.davidv.translator.library.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderQueueTest {
  @Test
  fun visibleFirst() {
    val queue = RenderQueue()
    val offscreen = queue.submit(page = 7, kind = RenderKind.PREFETCH, visible = false)
    val fullVisible = queue.submit(page = 3, kind = RenderKind.FULL_BASE, visible = true)
    val offscreenBase = queue.submit(page = 4, kind = RenderKind.FULL_BASE, visible = false)
    val lowVisible = queue.submit(page = 3, kind = RenderKind.LOW_RES_BASE, visible = true)
    val region = queue.submit(page = 3, kind = RenderKind.REGION, visible = true)

    // Visible work first, cheapest stage first; within one kind, in submission order.
    assertSame(lowVisible, queue.next())
    assertSame(fullVisible, queue.next())
    assertSame(region, queue.next())
    assertSame(offscreenBase, queue.next())
    assertSame(offscreen, queue.next())
    assertNull(queue.next())
  }

  @Test
  fun offscreenPendingCancelledStartedFinishes() {
    val queue = RenderQueue()
    val started = queue.submit(page = 1, kind = RenderKind.FULL_BASE, visible = true)
    val samePagePending = queue.submit(page = 1, kind = RenderKind.REGION, visible = true)
    val other = queue.submit(page = 2, kind = RenderKind.FULL_BASE, visible = false)
    assertSame(started, queue.next())
    assertEquals(RenderTicket.State.STARTED, started.state)

    // The page scrolled away: its waiting work is dropped, the native call already running is not.
    queue.cancelPending(1)
    assertEquals(RenderTicket.State.STARTED, started.state)
    assertEquals(RenderTicket.State.CANCELLED, samePagePending.state)

    assertTrue(queue.cancel(other))
    assertFalse("a started ticket is not cancelled", queue.cancel(started))
    assertNull(queue.next())

    queue.finish(started)
    assertEquals(RenderTicket.State.DONE, started.state)
  }

  @Test
  fun heavyBookDisablesPrefetch() {
    val queue = RenderQueue()
    val before = queue.submit(page = 5, kind = RenderKind.PREFETCH, visible = false)
    assertEquals(RenderTicket.State.PENDING, before.state)

    queue.markHeavy()
    assertTrue(queue.heavy)
    // Waiting prefetches go too, so a heavy page never waits behind pages nobody looks at.
    assertEquals(RenderTicket.State.CANCELLED, before.state)
    val after = queue.submit(page = 6, kind = RenderKind.PREFETCH, visible = false)
    assertEquals(RenderTicket.State.CANCELLED, after.state)
    val visible = queue.submit(page = 6, kind = RenderKind.FULL_BASE, visible = true)
    assertEquals(RenderTicket.State.PENDING, visible.state)
    assertSame(visible, queue.next())
  }
}
