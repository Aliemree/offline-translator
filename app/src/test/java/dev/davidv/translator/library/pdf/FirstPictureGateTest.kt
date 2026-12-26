package dev.davidv.translator.library.pdf

import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstPictureGateTest {
  private fun TestScope.gate(waitMs: Long = 1_000L) = FirstPictureGate(clock = { testScheduler.currentTime }, waitMs = waitMs)

  @Test
  fun backgroundReadWaitsForTheFirstPicture() =
    runTest {
      val gate = gate()
      val read = async { gate.awaitFirstPicture() }
      advanceTimeBy(300)
      assertFalse("a text read waits while the reader draws its first page", read.isCompleted)

      gate.pictureShown()
      runCurrent()
      assertTrue(read.isCompleted)
      assertEquals(300L, testScheduler.currentTime)
    }

  @Test
  fun backgroundReadGoesAheadWithoutAReader() =
    runTest {
      val gate = gate()
      val read = async { gate.awaitFirstPicture() }
      advanceTimeBy(999)
      assertFalse(read.isCompleted)
      advanceTimeBy(2)
      assertTrue("with no reader picture the read waits the grace time only", read.isCompleted)
    }

  @Test
  fun readAfterTheGraceTimeDoesNotWait() =
    runTest {
      val gate = gate()
      advanceTimeBy(1_500)
      val read = async { gate.awaitFirstPicture() }
      runCurrent()
      assertTrue(read.isCompleted)
      assertEquals(1_500L, testScheduler.currentTime)
    }

  @Test
  fun readAfterTheFirstPictureDoesNotWait() =
    runTest {
      val gate = gate()
      gate.pictureShown()
      val read = async { gate.awaitFirstPicture() }
      runCurrent()
      assertTrue(read.isCompleted)
      assertEquals(0L, testScheduler.currentTime)
    }
}
