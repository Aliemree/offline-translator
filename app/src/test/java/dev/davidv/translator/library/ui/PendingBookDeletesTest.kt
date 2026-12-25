package dev.davidv.translator.library.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingBookDeletesTest {
  private val removed = mutableListOf<String>()

  @Test
  fun anOpenDuringTheUndoWindowKeepsTheBook() =
    runTest {
      val deletes = PendingBookDeletes(1_000L) { removed += it }
      deletes.hide("x", this)

      assertTrue(deletes.keepForOpen("x"))
      advanceUntilIdle()

      assertEquals(emptyList<String>(), removed)
      assertFalse("x" in deletes.hidden.value)
    }

  @Test
  fun aBookWithNoWaitingRemovalOpens() {
    val deletes = PendingBookDeletes(1_000L) { removed += it }
    assertTrue(deletes.keepForOpen("x"))
  }

  @Test
  fun aRunningRemovalRefusesTheOpenAndKeepsTheBookHiddenUntilItEnds() {
    val scope = TestScope(StandardTestDispatcher())
    val release = CompletableDeferred<Unit>()
    val deletes =
      PendingBookDeletes(1_000L) {
        release.await()
        removed += it
      }
    deletes.hide("x", scope)
    deletes.finish("x", scope)
    scope.runCurrent()

    assertFalse(deletes.keepForOpen("x"))
    assertTrue("x" in deletes.hidden.value)

    release.complete(Unit)
    scope.runCurrent()

    assertEquals(listOf("x"), removed)
    assertFalse("x" in deletes.hidden.value)
    // Once the removal has ended the id is free again; the reader then finds no book row.
    assertTrue(deletes.keepForOpen("x"))
  }
}
