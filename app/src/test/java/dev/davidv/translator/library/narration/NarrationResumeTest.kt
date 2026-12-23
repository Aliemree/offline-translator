package dev.davidv.translator.library.narration

import dev.davidv.translator.library.data.ReadingPositionEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NarrationResumeTest {
  /** Lets the writer, which runs in the background scope, finish every queued write. */
  private fun TestScope.settle() {
    advanceTimeBy(10_000)
    runCurrent()
  }

  private fun position(
    pageIndex: Int,
    segmentId: String?,
  ) = ReadingPositionEntity("b1", pageIndex, 0.25f, segmentId, 1L)

  @Test
  fun noPositionStartsAtZero() {
    assertEquals(NarrationStart(0, null), resumePoint(null))
  }

  @Test
  fun segmentOnSamePageResumes() {
    assertEquals(NarrationStart(3, "p3:s7"), resumePoint(position(3, "p3:s7")))
  }

  @Test
  fun crossPageSegmentOnPreviousPageResumes() {
    assertEquals(NarrationStart(3, "p3:s7"), resumePoint(position(4, "p3:s7")))
  }

  @Test
  fun readerPageMoveKeepsNarrationSentence() {
    assertEquals(NarrationStart(3, "p3:s7"), resumePoint(position(9, "p3:s7")))
  }

  @Test
  fun malformedSegmentFallsBack() {
    assertEquals(NarrationStart(5, null), resumePoint(position(5, "sentence-7")))
  }

  @Test
  fun pagePositionWithoutSentenceStartsAtPage() {
    assertEquals(NarrationStart(6, null), resumePoint(position(6, null)))
  }

  @Test
  fun rapidPositionsStoreTheLastOne() =
    runTest {
      val stored = ArrayList<Triple<String, Int, String>>()
      val writer =
        NarrationPositionWriter(backgroundScope) { book, page, segment ->
          delay(100)
          stored += Triple(book, page, segment)
        }
      for (i in 0 until 10) writer.post("b1", i / 3, "p${i / 3}:s$i")
      settle()

      assertEquals(Triple("b1", 3, "p3:s9"), stored.last())
      // Each write stores a newer sentence than the one before it.
      val order = stored.map { it.third.substringAfter(":s").toInt() }
      assertEquals(order.sorted().distinct(), order)
    }

  @Test
  fun positionsWrittenWhileAWriteRunsAreNotLost() =
    runTest {
      val stored = ArrayList<Triple<String, Int, String>>()
      val writer =
        NarrationPositionWriter(backgroundScope) { book, page, segment ->
          delay(100)
          stored += Triple(book, page, segment)
        }
      writer.post("b1", 0, "p0:s0")
      delay(50)
      writer.post("b1", 0, "p0:s1")
      writer.post("b2", 4, "p4:s2")
      settle()

      assertEquals(Triple("b1", 0, "p0:s1"), stored.last { it.first == "b1" })
      assertEquals(Triple("b2", 4, "p4:s2"), stored.single { it.first == "b2" })
    }

  @Test
  fun forgottenBookIsNotWritten() =
    runTest {
      val stored = ArrayList<String>()
      val writer =
        NarrationPositionWriter(backgroundScope) { book, _, _ ->
          delay(100)
          stored += book
        }
      writer.post("b1", 0, "p0:s0")
      writer.post("b2", 0, "p0:s0")
      writer.forget("b2")
      settle()

      assertEquals(listOf("b1"), stored)
    }

  @Test
  fun failedWriteKeepsTheWriterRunning() =
    runTest {
      val stored = ArrayList<String>()
      val writer =
        NarrationPositionWriter(backgroundScope) { _, _, segment ->
          if (segment == "p0:s0") throw IllegalStateException("disk full")
          stored += segment
        }
      writer.post("b1", 0, "p0:s0")
      settle()
      writer.post("b1", 0, "p0:s1")
      settle()

      assertEquals(listOf("p0:s1"), stored)
    }
}
