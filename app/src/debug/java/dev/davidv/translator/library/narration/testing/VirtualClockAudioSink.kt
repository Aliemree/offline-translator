package dev.davidv.translator.library.narration.testing

import dev.davidv.translator.library.narration.audio.AudioSink

/** Time source for [VirtualClockAudioSink], in milliseconds. */
fun interface VirtualClock {
  fun nowMs(): Long
}

/** Advances by [stepMs] on every read, so each playback poll sees a fixed amount of audio played. */
class PollSteppedClock(
  private val stepMs: Long,
) : VirtualClock {
  private var now = 0L

  @Synchronized
  override fun nowMs(): Long {
    now += stepMs
    return now
  }
}

/**
 * An [AudioSink] that plays against a [VirtualClock] instead of a device.
 *
 * While playing, the head is `min(written, headAtStart + (now - playStart) × rate / 1000)`. The
 * clock is read only inside [headFrames]: a play start takes effect at the next head read, and
 * [pause] freezes the head at its last read value. A test that needs playback to start at the
 * moment of [play] reads [headFrames] right after it; reading the clock in [play] would advance a
 * [PollSteppedClock] outside a poll. When the head reaches the written frames the
 * output is starved and resumes from there once more frames arrive, as a streaming track does.
 * Capacity is measured against the last read head. [writes] keeps a copy of every accepted write in
 * order; it lives only in memory.
 */
class VirtualClockAudioSink(
  override val sampleRate: Int,
  private val capacityFrames: Int,
  private val clock: VirtualClock,
  private val resetHeadOnFlush: Boolean = true,
) : AudioSink {
  private val accepted = ArrayList<ShortArray>()
  private var written = 0L
  private var lastHead = 0L
  private var headAtStart = 0L
  private var playStartMs = 0L
  private var playing = false
  private var startPending = false
  private var released = false

  /** Copies of the accepted PCM, one entry per write that accepted at least one frame. */
  val writes: List<ShortArray>
    @Synchronized get() = accepted.toList()

  @Synchronized
  override fun write(
    pcm: ShortArray,
    offset: Int,
    length: Int,
  ): Int {
    require(offset >= 0 && length >= 0 && offset + length <= pcm.size) { "Bad range $offset+$length of ${pcm.size}" }
    if (released) return 0
    val free = capacityFrames - (written - lastHead)
    val count = minOf(length.toLong(), free).coerceAtLeast(0).toInt()
    if (count == 0) return 0
    accepted += pcm.copyOfRange(offset, offset + count)
    written += count
    return count
  }

  @Synchronized
  override fun play() {
    if (released || playing) return
    playing = true
    startPending = true
  }

  @Synchronized
  override fun pause() {
    if (!playing) return
    playing = false
    startPending = false
    headAtStart = lastHead
  }

  @Synchronized
  override fun flush() {
    if (resetHeadOnFlush) {
      lastHead = 0
    }
    written = lastHead
    headAtStart = lastHead
    if (playing) startPending = true
  }

  @Synchronized
  override fun headFrames(): Long {
    if (!playing) return lastHead
    val now = clock.nowMs()
    if (startPending) {
      startPending = false
      playStartMs = now
      headAtStart = lastHead
      return lastHead
    }
    val projected = headAtStart + (now - playStartMs) * sampleRate / MILLIS_PER_SECOND
    if (projected >= written) {
      headAtStart = written
      playStartMs = now
      lastHead = written
    } else {
      lastHead = projected
    }
    return lastHead
  }

  @Synchronized
  override fun release() {
    released = true
    playing = false
    startPending = false
  }

  private companion object {
    const val MILLIS_PER_SECOND = 1_000L
  }
}
