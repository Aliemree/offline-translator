package dev.davidv.translator.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedResultsTest {
  @Test
  fun createdOnceAndKept() =
    runTest {
      val results = SharedResults<String, Int>(backgroundScope)
      var creations = 0
      repeat(3) { assertEquals(7, results.get("a") { ++creations * 7 }) }
      assertEquals(1, creations)
    }

  @Test
  fun firstCallerLeavingDoesNotCancelCreationForOthers() =
    runTest {
      val results = SharedResults<String, String>(backgroundScope)
      val opening = CompletableDeferred<Unit>()
      var creations = 0
      val first =
        launch {
          results.get("book") {
            creations++
            opening.await()
            "source"
          }
        }
      runCurrent()
      val second = async(start = CoroutineStart.UNDISPATCHED) { results.get("book") { "other" } }
      first.cancel()
      runCurrent()
      opening.complete(Unit)
      assertEquals("source", second.await())
      assertEquals(1, creations)
    }

  @Test
  fun failureReachesCallersAndIsNotKept() =
    runTest {
      val results = SharedResults<String, String>(backgroundScope)
      val failure = runCatching { results.get("book") { throw IllegalStateException("cannot open") } }.exceptionOrNull()
      assertTrue(failure is IllegalStateException)
      assertEquals("ok", results.get("book") { "ok" })
    }

  @Test
  fun removeForgetsValue() =
    runTest {
      val results = SharedResults<String, Int>(backgroundScope)
      results.get("a") { 1 }
      results.remove("a")
      assertEquals(2, results.get("a") { 2 })
    }
}
