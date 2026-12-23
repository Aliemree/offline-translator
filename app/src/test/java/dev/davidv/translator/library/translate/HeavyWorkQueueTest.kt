package dev.davidv.translator.library.translate

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeavyWorkQueueTest {
  private fun TestScope.newQueue() = HeavyWorkQueue(StandardTestDispatcher(testScheduler))

  @Test
  fun runsOneAtATime() =
    runTest {
      val queue = newQueue()
      var active = 0
      var maxActive = 0
      val jobs =
        List(5) { index ->
          async {
            queue.run(priority = 2) {
              active++
              maxActive = maxOf(maxActive, active)
              delay(100)
              active--
              index
            }
          }
        }
      advanceUntilIdle()
      assertEquals(listOf(0, 1, 2, 3, 4), jobs.map { it.await() })
      assertEquals(1, maxActive)
    }

  @Test
  fun idleOnlyWithoutRunningOrWaitingJobs() =
    runTest {
      val queue = newQueue()
      assertTrue(queue.isIdle())
      val gate = CompletableDeferred<Unit>()
      val first = launch { queue.run(priority = 2) { gate.await() } }
      val second = launch { queue.run(priority = 3) { } }
      runCurrent()
      assertFalse(queue.isIdle())
      gate.complete(Unit)
      advanceUntilIdle()
      first.join()
      second.join()
      assertTrue(queue.isIdle())
    }

  @Test
  fun lowerPriorityValueRunsFirst() =
    runTest {
      val queue = newQueue()
      val gate = CompletableDeferred<Unit>()
      val order = mutableListOf<Int>()
      launch { queue.run(priority = 3) { gate.await() } }
      runCurrent()
      for (priority in listOf(2, 0, 1)) {
        launch { queue.run(priority) { order.add(priority) } }
      }
      runCurrent()
      assertTrue(order.isEmpty())

      gate.complete(Unit)
      advanceUntilIdle()
      assertEquals(listOf(0, 1, 2), order)
    }

  @Test
  fun equalPrioritiesRunInArrivalOrder() =
    runTest {
      val queue = newQueue()
      val gate = CompletableDeferred<Unit>()
      val order = mutableListOf<String>()
      launch { queue.run(priority = 2) { gate.await() } }
      runCurrent()
      for (name in listOf("a", "b", "c")) {
        launch { queue.run(priority = 3) { order.add(name) } }
      }
      runCurrent()
      gate.complete(Unit)
      advanceUntilIdle()
      assertEquals(listOf("a", "b", "c"), order)
    }

  @Test
  fun cancelledBeforeStartNeverRuns() =
    runTest {
      val queue = newQueue()
      val gate = CompletableDeferred<Unit>()
      var cancelledRan = false
      var laterRan = false
      launch { queue.run(priority = 2) { gate.await() } }
      runCurrent()
      val cancelled = launch { queue.run(priority = 2) { cancelledRan = true } }
      runCurrent()
      cancelled.cancel()
      runCurrent()
      launch { queue.run(priority = 3) { laterRan = true } }

      gate.complete(Unit)
      advanceUntilIdle()
      assertFalse(cancelledRan)
      assertTrue(laterRan)
    }

  @Test
  fun cancelledRunningBlockFreesQueueAfterItEnds() =
    runTest {
      val queue = newQueue()
      val started = CompletableDeferred<Unit>()
      var nextRan = false
      val running =
        launch {
          queue.run(priority = 2) {
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
          }
        }
      runCurrent()
      started.await()
      launch { queue.run(priority = 2) { nextRan = true } }
      running.cancel()
      advanceUntilIdle()
      assertTrue(nextRan)
    }

  @Test
  fun exceptionPropagatesAndQueueContinues() =
    runTest {
      val queue = newQueue()
      val failure = runCatching { queue.run(priority = 2) { error("engine failed") } }.exceptionOrNull()
      assertTrue(failure is IllegalStateException)
      assertEquals("engine failed", failure!!.message)
      assertEquals(42, queue.run(priority = 2) { 42 })
    }

  @Test
  fun closedGateWaitsAndOthersPass() =
    runTest {
      val queue = newQueue()
      var open = false
      val order = mutableListOf<String>()
      launch { queue.run(priority = 2, admit = { open }) { order.add("gated") } }
      runCurrent()
      launch { queue.run(priority = 3) { order.add("open") } }
      advanceUntilIdle()
      assertEquals(listOf("open"), order)

      open = true
      queue.reevaluate()
      advanceUntilIdle()
      assertEquals(listOf("open", "gated"), order)
    }

  @Test
  fun gateCheckedWhenJobIsPickedNotWhenQueued() =
    runTest {
      val queue = newQueue()
      val gate = CompletableDeferred<Unit>()
      var open = true
      var gatedRan = false
      launch { queue.run(priority = 2) { gate.await() } }
      runCurrent()
      val gated = launch { queue.run(priority = 3, admit = { open }) { gatedRan = true } }
      runCurrent()
      open = false
      gate.complete(Unit)
      advanceUntilIdle()
      assertFalse(gatedRan)
      gated.cancel()
    }

  @Test
  fun boostedJobMovesAheadOfItsOldPriority() =
    runTest {
      val queue = newQueue()
      val gate = CompletableDeferred<Unit>()
      val order = mutableListOf<String>()
      launch { queue.run(priority = 2) { gate.await() } }
      runCurrent()
      launch { queue.run(priority = 3) { order.add("other prefetch") } }
      launch { queue.run(priority = 2) { order.add("visible") } }
      val prefetch = WorkPriority(3)
      launch { queue.run(prefetch) { order.add("boosted prefetch") } }
      runCurrent()
      assertEquals(3, queue.waitingCount())

      prefetch.boost(1)
      prefetch.boost(3)
      assertEquals(1, prefetch.current)
      gate.complete(Unit)
      advanceUntilIdle()
      assertEquals(listOf("boosted prefetch", "visible", "other prefetch"), order)
    }

  @Test
  fun admissionPolicyHoldsLowPriorityJobs() =
    runTest {
      val queue = newQueue()
      val order = mutableListOf<Int>()
      queue.setAdmission { it < 2 }
      launch { queue.run(priority = 3) { order.add(3) } }
      launch { queue.run(priority = 1) { order.add(1) } }
      advanceUntilIdle()
      assertEquals(listOf(1), order)
      assertEquals(1, queue.waitingCount())

      queue.setAdmission { true }
      advanceUntilIdle()
      assertEquals(listOf(1, 3), order)
    }

  @Test
  fun policyClearedReleasesWaitingJobs() =
    runTest {
      val queue = newQueue()
      val order = mutableListOf<Int>()
      queue.setAdmission { false }
      launch { queue.run(priority = 2) { order.add(2) } }
      launch { queue.run(priority = 3) { order.add(3) } }
      advanceUntilIdle()
      assertTrue(order.isEmpty())

      queue.setAdmission(null)
      advanceUntilIdle()
      assertEquals(listOf(2, 3), order)
    }

  @Test
  fun policyComposesWithTicketAdmit() =
    runTest {
      val queue = newQueue()
      var policyOpen = true
      var ticketOpen = false
      var ran = false
      queue.setAdmission { policyOpen }
      launch { queue.run(priority = 2, admit = { ticketOpen }) { ran = true } }
      advanceUntilIdle()
      assertFalse("ticket gate closed", ran)

      policyOpen = false
      ticketOpen = true
      queue.reevaluate()
      advanceUntilIdle()
      assertFalse("policy closed", ran)

      policyOpen = true
      queue.reevaluate()
      advanceUntilIdle()
      assertTrue(ran)
    }
}
