package dev.davidv.translator.library.pdf

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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

  @Test
  fun droppedWaitingRenderEndsItsWait() =
    runBlocking {
      val queue = RenderQueue()
      val drains = mutableListOf<Runnable>()
      val prefetch =
        async(start = CoroutineStart.UNDISPATCHED) {
          runCatching { queue.render(page = 9, kind = RenderKind.PREFETCH, visible = false, execute = { drains += it }) { "page 9" } }
        }
      assertEquals(1, drains.size)

      // Another page turned out heavy: the waiting prefetch is dropped and its caller is told so.
      queue.markHeavy()
      val outcome = withTimeout(5_000) { prefetch.await() }
      assertTrue(outcome.exceptionOrNull() is RenderSkippedException)

      val removed =
        async(start = CoroutineStart.UNDISPATCHED) {
          runCatching { queue.render(page = 4, kind = RenderKind.FULL_BASE, visible = true, execute = { drains += it }) { "page 4" } }
        }
      queue.cancelPending(4)
      assertTrue(withTimeout(5_000) { removed.await() }.exceptionOrNull() is RenderSkippedException)
      // The drains left over find nothing to run.
      drains.forEach { it.run() }
    }

  @Test
  fun renderWhoseCallerLeftWhileDrawingIsHandedOn() =
    runBlocking {
      val queue = RenderQueue()
      val worker = Executors.newSingleThreadExecutor()
      val started = CountDownLatch(1)
      val release = CountDownLatch(1)
      val handedOn = CountDownLatch(1)
      var late: String? = null
      try {
        val call =
          async(start = CoroutineStart.UNDISPATCHED) {
            queue.render(
              page = 2,
              kind = RenderKind.FULL_BASE,
              visible = true,
              execute = worker::execute,
              onAbandoned = {
                late = it
                handedOn.countDown()
              },
            ) {
              started.countDown()
              release.await(5, TimeUnit.SECONDS)
              "page 2"
            }
          }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        // The page scrolled out of view while its native render ran; the picture is not lost.
        call.cancelAndJoin()
        release.countDown()
        assertTrue(handedOn.await(5, TimeUnit.SECONDS))
        assertEquals("page 2", late)
      } finally {
        worker.shutdownNow()
      }
    }
}
