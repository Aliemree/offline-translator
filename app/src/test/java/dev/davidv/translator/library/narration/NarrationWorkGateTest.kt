package dev.davidv.translator.library.narration

import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NarrationWorkGateTest {
  private class Inputs {
    val playing = MutableStateFlow(true)
    val ready = MutableStateFlow(0L)
    val lookaheadFull = MutableStateFlow(false)
  }

  private fun TestScope.attach(
    queue: HeavyWorkQueue,
    inputs: Inputs,
  ) = NarrationWorkGate(queue).attach(backgroundScope, inputs.playing, inputs.ready, inputs.lookaheadFull)

  private fun TestScope.newQueue() = HeavyWorkQueue(StandardTestDispatcher(testScheduler))

  @Test
  fun visiblePageWaitsWhileNarrationBufferLow() =
    runTest {
      val queue = newQueue()
      val inputs = Inputs().apply { ready.value = 4000 }
      attach(queue, inputs)
      runCurrent()
      var ran = false
      val visible = launch { queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { ran = true } }
      runCurrent()
      assertEquals(false, ran)
      assertEquals(1, queue.waitingCount())
      visible.cancel()
    }

  @Test
  fun releasesWhenBufferRefills() =
    runTest {
      val queue = newQueue()
      val inputs = Inputs().apply { ready.value = 4000 }
      attach(queue, inputs)
      var ran = false
      launch { queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { ran = true } }
      runCurrent()
      assertEquals(false, ran)

      inputs.ready.value = 12_000
      runCurrent()
      assertTrue(ran)
    }

  @Test
  fun gateOpensWhenLookaheadFullWithShortItems() =
    runTest {
      val queue = newQueue()
      // Three 2 s sentences fill the lookahead long before 10 s of audio is ready.
      val inputs = Inputs().apply { ready.value = 6000 }
      attach(queue, inputs)
      var ran = false
      launch { queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { ran = true } }
      runCurrent()
      assertEquals(false, ran)

      inputs.lookaheadFull.value = true
      runCurrent()
      assertTrue(ran)
    }

  @Test
  fun narrationAndNarratedPageAlwaysAdmitted() =
    runTest {
      val queue = newQueue()
      val inputs = Inputs()
      attach(queue, inputs)
      val order = mutableListOf<Int>()
      val jobs = listOf(3, 2, 1, 0).map { priority -> launch { queue.run(priority) { order.add(priority) } } }
      runCurrent()
      assertEquals(listOf(0, 1), order.sorted())
      assertEquals(2, queue.waitingCount())
      jobs.forEach { it.cancel() }
    }

  @Test
  fun pausedNarrationAdmitsEverything() =
    runTest {
      val queue = newQueue()
      val inputs = Inputs()
      attach(queue, inputs)
      val order = mutableListOf<Int>()
      for (priority in listOf(3, 2)) launch { queue.run(priority) { order.add(priority) } }
      runCurrent()
      assertTrue(order.isEmpty())

      inputs.playing.value = false
      runCurrent()
      assertEquals(listOf(2, 3), order)
    }

  @Test
  fun detachKeepsTheNewerGatesPolicy() =
    runTest {
      val queue = newQueue()
      val first = attach(queue, Inputs())
      val second = Inputs()
      attach(queue, second)
      first.cancel()
      var ran = false
      val visible = launch { queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { ran = true } }
      runCurrent()
      assertEquals(false, ran)

      second.playing.value = false
      runCurrent()
      assertTrue(ran)
      visible.join()
    }

  @Test
  fun detachClearsPolicy() =
    runTest {
      val queue = newQueue()
      val inputs = Inputs()
      val job = attach(queue, inputs)
      var ran = false
      launch { queue.run(HeavyWorkQueue.PRIORITY_PREFETCH) { ran = true } }
      runCurrent()
      assertEquals(false, ran)

      job.cancel()
      runCurrent()
      assertTrue(ran)
    }
}
