package dev.davidv.translator.library.narration.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioClockTest {
  @Test
  fun wrapCountedAsUnsigned() {
    val counter = WrappingFrameCounter()
    assertEquals(2_147_483_647L, counter.update(Int.MAX_VALUE))
    assertEquals(2_147_483_648L, counter.update(Int.MIN_VALUE))
    assertEquals(4_294_967_295L, counter.update(-1))
    assertEquals(4_294_967_301L, counter.update(5))
  }

  @Test
  fun resetRebasesWithoutWrap() {
    val counter = WrappingFrameCounter()
    counter.update(10_000)
    counter.reset(0)
    assertEquals(0L, counter.update(0))
    assertEquals(20L, counter.update(20))

    counter.reset(-1)
    assertEquals(4_294_967_295L, counter.update(-1))
  }

  @Test
  fun backwardReadingDoesNotJumpOrRegress() {
    val counter = WrappingFrameCounter()
    counter.update(10_000)
    // A stale or rewound device reading is not a wrap: a wrap needs 2^31 frames between reads.
    assertEquals(10_000L, counter.update(9_000))
    assertEquals(10_500L, counter.update(9_500))
  }

  @Test
  fun lateResetLagsByFramesPlayedBeforeItWasSeen() {
    val counter = WrappingFrameCounter()
    // Rebased on a stale reading; the device restarts at 0 and has played 400 frames when read.
    counter.reset(30_000)
    assertEquals(30_000L, counter.update(400))
    assertEquals(30_500L, counter.update(900))
  }

  @Test
  fun timestampExtrapolates() {
    assertEquals(88_200L, timestampHeadFrames(2_000_000_000L, 44_100L, 1_000_000_000L, 44_100))
  }

  @Test
  fun timestampNeverExtrapolatesBackwards() {
    assertEquals(44_100L, timestampHeadFrames(500_000_000L, 44_100L, 1_000_000_000L, 44_100))
  }
}
