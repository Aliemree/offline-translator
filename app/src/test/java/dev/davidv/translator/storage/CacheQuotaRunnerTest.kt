package dev.davidv.translator.storage

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CacheQuotaRunnerTest {
  @Test
  fun runsOnlyInForegroundAndIdle() {
    val scope = TestScope(StandardTestDispatcher())
    var idle = false
    var runs = 0
    val runner =
      CacheQuotaRunner(
        scope = scope.backgroundScope,
        canRun = { idle },
        enforce = { runs++ },
        clock = { scope.testScheduler.currentTime },
        pollMs = 1_000,
        maxWaitMs = 10_000,
      )

    runner.request()
    scope.runCurrent()
    scope.advanceTimeBy(5_000)
    assertEquals("busy or in the background: no run", 0, runs)

    idle = true
    scope.advanceTimeBy(1_001)
    assertEquals(1, runs)

    // Requests that arrive while one waits are merged into one later run.
    idle = false
    runner.request()
    scope.runCurrent()
    runner.request()
    runner.request()
    scope.advanceTimeBy(2_000)
    idle = true
    scope.advanceTimeBy(10_000)
    assertEquals(3, runs)
    scope.advanceTimeBy(20_000)
    assertEquals(3, runs)
  }

  @Test
  fun givesUpUntilTheNextRequest() {
    val scope = TestScope(StandardTestDispatcher())
    var idle = false
    var runs = 0
    val runner =
      CacheQuotaRunner(
        scope = scope.backgroundScope,
        canRun = { idle },
        enforce = { runs++ },
        clock = { scope.testScheduler.currentTime },
        pollMs = 1_000,
        maxWaitMs = 3_000,
      )
    runner.request()
    scope.advanceTimeBy(5_000)
    idle = true
    scope.advanceTimeBy(5_000)
    assertEquals(0, runs)

    runner.request()
    scope.advanceTimeBy(1)
    assertEquals(1, runs)
  }
}
