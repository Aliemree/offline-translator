package dev.davidv.translator.library.narration.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class TimestampHeadEstimatorTest {
  private val rate = 10_000
  private val ms = 1_000_000L

  /** Restarted at 0 and playing from t = 1 s. */
  private fun started(): TimestampHeadEstimator =
    TimestampHeadEstimator(rate).apply {
      restart(0, 1_000 * ms)
      resume(1_000 * ms)
    }

  @Test
  fun startWithoutTimestampHoldsHead() {
    val estimator = started()
    assertEquals(0L, estimator.headFrames(1_300 * ms, true, 3_000, null, 0))
  }

  @Test
  fun noTimestampEverFollowsPositionAfterGrace() {
    val estimator = started()
    assertEquals(0L, estimator.headFrames(1_499 * ms, true, 4_990, null, 0))
    assertEquals(5_010L, estimator.headFrames(1_501 * ms, true, 5_010, null, 0))
    assertEquals(6_000L, estimator.headFrames(1_600 * ms, true, 6_000, null, 0))
  }

  @Test
  fun freshTimestampExtrapolatesBoundedByPosition() {
    val estimator = started()
    // Frame 1000 was presented at 1.2 s; at 1.3 s that is 2000 frames, below the 2500 position.
    assertEquals(2_000L, estimator.headFrames(1_300 * ms, true, 2_500, 1_000, 1_200 * ms))
    // The extrapolation passes the position: the position bounds it.
    assertEquals(2_600L, estimator.headFrames(1_500 * ms, true, 2_600, 1_000, 1_200 * ms))
  }

  @Test
  fun underrunWithStaleTimestampDoesNotMoveHead() {
    val estimator = started()
    assertEquals(1_000L, estimator.headFrames(1_200 * ms, true, 1_000, 1_000, 1_200 * ms))
    // The output starved at 1000 frames; the platform keeps returning the same timestamp while
    // wall time passes and a new write lands in the buffer.
    assertEquals(1_000L, estimator.headFrames(1_400 * ms, true, 1_000, 1_000, 1_200 * ms))
    assertEquals(1_000L, estimator.headFrames(2_000 * ms, true, 1_000, 1_000, 1_200 * ms))
  }

  @Test
  fun timestampFromBeforeFlushIsIgnored() {
    val estimator = started()
    estimator.headFrames(1_200 * ms, true, 1_000, 1_000, 1_200 * ms)
    estimator.restart(0, 3_000 * ms)
    estimator.resume(3_000 * ms)
    // The timestamp still describes the discarded frames: it neither pins nor moves the head.
    assertEquals(0L, estimator.headFrames(3_100 * ms, true, 800, 30_000, 2_900 * ms))
    assertEquals(500L, estimator.headFrames(3_200 * ms, true, 1_500, 0, 3_150 * ms))
  }

  @Test
  fun pausedHoldsHead() {
    val estimator = started()
    assertEquals(2_000L, estimator.headFrames(1_300 * ms, true, 2_500, 1_000, 1_200 * ms))
    assertEquals(2_000L, estimator.headFrames(1_900 * ms, false, 2_900, 1_000, 1_200 * ms))
  }

  @Test
  fun resumeHoldsUntilFreshTimestamp() {
    val estimator = started()
    assertEquals(2_000L, estimator.headFrames(1_300 * ms, true, 2_500, 1_000, 1_200 * ms))
    estimator.resume(5_000 * ms)
    // A timestamp taken before the resume would extrapolate across the pause.
    assertEquals(2_000L, estimator.headFrames(5_100 * ms, true, 2_900, 1_000, 1_200 * ms))
    assertEquals(2_600L, estimator.headFrames(5_200 * ms, true, 2_900, 2_100, 5_150 * ms))
  }

  @Test
  fun widensTimestampFrameAcrossWrap() {
    // Position widened to 2^32 + 5 (raw 5); the timestamp is 10 frames earlier, before the wrap.
    assertEquals(4_294_967_291L, widenTimestampFrame(4_294_967_301L, 5, 4_294_967_291L))
    assertEquals(1_000L, widenTimestampFrame(1_100L, 1_100, 1_000L))
  }
}
