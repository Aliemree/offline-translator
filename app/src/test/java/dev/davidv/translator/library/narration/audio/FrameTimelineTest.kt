package dev.davidv.translator.library.narration.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTimelineTest {
  @Test
  fun exactBoundaryFrameBelongsToNewSegment() {
    val timeline = FrameTimeline()
    timeline.mark("a", 0)
    timeline.mark("b", 22_050)

    assertEquals("a", timeline.segmentAt(0))
    assertEquals("a", timeline.segmentAt(22_049))
    assertEquals("b", timeline.segmentAt(22_050))
    assertEquals("b", timeline.segmentAt(1_000_000))
  }

  @Test
  fun beforeFirstMarkIsNull() {
    val timeline = FrameTimeline()
    assertNull(timeline.segmentAt(0))
    timeline.mark("a", 100)
    assertNull(timeline.segmentAt(99))
    assertEquals("a", timeline.segmentAt(100))
  }

  @Test(expected = IllegalArgumentException::class)
  fun decreasingMarkRejected() {
    val timeline = FrameTimeline()
    timeline.mark("a", 1_000)
    timeline.mark("b", 999)
  }

  @Test
  fun equalMarkAcceptedAndLaterSegmentWins() {
    val timeline = FrameTimeline()
    timeline.mark("a", 10)
    timeline.mark("b", 10)
    assertEquals("b", timeline.segmentAt(10))
    assertEquals(10L, timeline.startOf("a"))
  }

  @Test
  fun resetStartsNewEpochFromDeviceBase() {
    val timeline = FrameTimeline()
    timeline.mark("a", 0)
    timeline.mark("b", 400_000)
    assertEquals(0, timeline.epoch)

    timeline.reset(500_000)
    timeline.mark("c", 500_000)

    assertEquals("c", timeline.segmentAt(500_000))
    assertNull(timeline.segmentAt(10))
    assertNull(timeline.startOf("a"))
    assertEquals(500_000L, timeline.startOf("c"))
    assertEquals(1, timeline.epoch)
  }

  @Test(expected = IllegalArgumentException::class)
  fun markBelowResetBaseRejected() {
    val timeline = FrameTimeline()
    timeline.reset(500_000)
    timeline.mark("c", 499_999)
  }

  @Test
  fun multiChunkItemIsOneSegment() {
    val timeline = FrameTimeline()
    val chunk = 7_000L
    timeline.mark("item1", 0)
    // item1 is written as three PCM chunks; only the next item adds a mark.
    timeline.mark("item2", 3 * chunk)

    for (frame in 0 until 3 * chunk) {
      assertEquals("item1", timeline.segmentAt(frame))
    }
    assertEquals("item2", timeline.segmentAt(3 * chunk))
  }

  @Test
  fun largeFramesBeyondIntRange() {
    val timeline = FrameTimeline()
    timeline.mark("a", 4_000_000_000L)
    timeline.mark("b", 5_000_000_000L)

    assertEquals("a", timeline.segmentAt(4_999_999_999L))
    assertEquals("b", timeline.segmentAt(5_000_000_000L))
    assertEquals(5_000_000_000L, timeline.startOf("b"))
  }

  @Test
  fun manyMarksResolveByBinarySearch() {
    val timeline = FrameTimeline()
    for (i in 0 until 1_000) timeline.mark("s$i", i * 100L)
    assertEquals("s0", timeline.segmentAt(99))
    assertEquals("s517", timeline.segmentAt(51_750))
    assertEquals("s999", timeline.segmentAt(Long.MAX_VALUE))
  }
}
