package dev.davidv.translator.library.narration.audio

import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualClockAudioSinkTest {
  private class ManualClock : VirtualClock {
    var now = 0L
    var reads = 0

    override fun nowMs(): Long {
      reads++
      return now
    }
  }

  private fun pcm(frames: Int): ShortArray = ShortArray(frames) { (it % 100).toShort() }

  @Test
  fun headAdvancesOnlyWhilePlaying() {
    val clock = ManualClock()
    val sink = VirtualClockAudioSink(1_000, 10_000, clock)
    sink.write(pcm(5_000), 0, 5_000)
    clock.now = 100
    assertEquals(0L, sink.headFrames())

    sink.play()
    assertEquals(0L, sink.headFrames())
    clock.now = 600
    assertEquals(500L, sink.headFrames())

    sink.pause()
    clock.now = 2_000
    assertEquals(500L, sink.headFrames())

    sink.play()
    sink.headFrames()
    clock.now = 2_300
    assertEquals(800L, sink.headFrames())
  }

  @Test
  fun headNeverPassesWritten() {
    val clock = ManualClock()
    val sink = VirtualClockAudioSink(1_000, 10_000, clock)
    sink.write(pcm(300), 0, 300)
    sink.play()
    sink.headFrames()
    clock.now = 1_000
    assertEquals(300L, sink.headFrames())

    // Starved output resumes from where it stopped, it does not catch up on the lost time.
    sink.write(pcm(1_000), 0, 1_000)
    clock.now = 1_200
    assertEquals(500L, sink.headFrames())
  }

  @Test
  fun writeLimitedByCapacity() {
    val clock = ManualClock()
    val sink = VirtualClockAudioSink(1_000, 1_000, clock)
    assertEquals(1_000, sink.write(pcm(1_500), 0, 1_500))
    assertEquals(0, sink.write(pcm(10), 0, 10))

    sink.play()
    sink.headFrames()
    clock.now = 400
    assertEquals(400L, sink.headFrames())
    assertEquals(400, sink.write(pcm(1_000), 200, 800))
    assertEquals(2, sink.writes.size)
    assertArrayEquals(pcm(1_000).copyOfRange(200, 600), sink.writes[1])
  }

  @Test
  fun clockReadOnlyInsideHeadFrames() {
    val clock = ManualClock()
    val sink = VirtualClockAudioSink(1_000, 1_000, clock)
    sink.write(pcm(100), 0, 100)
    sink.play()
    sink.pause()
    sink.flush()
    sink.release()
    assertEquals(0, clock.reads)
  }

  @Test
  fun flushDropsQueuedAndResetsHead() {
    val clock = ManualClock()
    val sink = VirtualClockAudioSink(1_000, 2_000, clock)
    sink.write(pcm(2_000), 0, 2_000)
    sink.play()
    sink.headFrames()
    clock.now = 500
    assertEquals(500L, sink.headFrames())

    sink.flush()
    assertEquals(0L, sink.headFrames())
    assertEquals(2_000, sink.write(pcm(2_000), 0, 2_000))
    clock.now = 700
    assertEquals(200L, sink.headFrames())
  }

  @Test
  fun flushKeepsHeadWhenConfigured() {
    val clock = ManualClock()
    val sink = VirtualClockAudioSink(1_000, 2_000, clock, resetHeadOnFlush = false)
    sink.write(pcm(2_000), 0, 2_000)
    sink.play()
    sink.headFrames()
    clock.now = 500
    assertEquals(500L, sink.headFrames())

    sink.flush()
    clock.now = 900
    // Queued frames are gone: the head stays where playback stopped.
    assertEquals(500L, sink.headFrames())
    assertEquals(2_000, sink.write(pcm(2_000), 0, 2_000))
    clock.now = 1_000
    assertEquals(600L, sink.headFrames())
  }

  @Test
  fun steppedClockAdvancesPerRead() {
    val sink = VirtualClockAudioSink(22_050, 1_000_000, PollSteppedClock(50))
    sink.write(pcm(100_000), 0, 100_000)
    sink.play()
    var previous = sink.headFrames()
    repeat(20) {
      val head = sink.headFrames()
      val step = head - previous
      assertTrue("step $step", step == 1_102L || step == 1_103L)
      previous = head
    }
  }
}
