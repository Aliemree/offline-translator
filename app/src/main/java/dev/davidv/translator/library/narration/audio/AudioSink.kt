package dev.davidv.translator.library.narration.audio

/**
 * One continuous PCM output stream: 16-bit mono samples at [sampleRate].
 *
 * The playback head ([headFrames]) is the only clock narration highlighting reads: it counts the
 * frames the output has actually played, so the highlight follows what is heard rather than what
 * has been synthesized or written.
 */
interface AudioSink {
  val sampleRate: Int

  /**
   * Queues frames without blocking and returns how many were accepted. Returns 0 when the buffer is
   * full; the caller retries later with the remainder.
   */
  fun write(
    pcm: ShortArray,
    offset: Int,
    length: Int,
  ): Int

  fun play()

  fun pause()

  /**
   * Drops queued frames that have not been played; the play state is unchanged. The head after a
   * flush is read back from the output, which may restart at 0 or keep its value.
   */
  fun flush()

  /** Frames played by this output, monotonic between flushes and wider than 32 bits. */
  fun headFrames(): Long

  fun release()
}

fun interface AudioSinkFactory {
  fun create(sampleRate: Int): AudioSink
}

/** How [AudioTrackSink] reads its playback position. */
enum class PlaybackClockKind {
  /** `AudioTrack.playbackHeadPosition`. */
  HEAD_POSITION,

  /**
   * `AudioTrack.getTimestamp` extrapolated to now. It accounts for output latency the head position
   * does not report, which matters on Bluetooth routes.
   */
  TIMESTAMP,
}

/**
 * Widens the platform's unsigned 32-bit frame counter to a monotonic [Long].
 *
 * A reading is compared with the previous one modulo 2^32: a forward step smaller than 2^31 frames
 * is played audio, including the step across the wrap. A backward step would need more than 2^31
 * frames (over 13 hours at 44.1 kHz) between two reads to be a wrap, so it is treated as a stale or
 * rewound device reading: the value holds and counting continues from the new reading.
 */
class WrappingFrameCounter {
  private var lastRaw = 0
  private var total = 0L

  fun update(raw: Int): Long {
    val step = raw - lastRaw
    if (step > 0) total += step
    lastRaw = raw
    return total
  }

  /** Restarts the count at [raw] read as unsigned, as after a flush that rebases the device counter. */
  fun reset(raw: Int) {
    lastRaw = raw
    total = raw.toLong() and UINT32_MASK
  }

  private companion object {
    const val UINT32_MASK = 0xFFFF_FFFFL
  }
}

/**
 * Extrapolates a platform timestamp (`frame` presented at `timestampNanos`) to [nowNanos].
 * Never extrapolates backwards, so a timestamp taken after [nowNanos] yields its own frame.
 */
fun timestampHeadFrames(
  nowNanos: Long,
  timestampFrame: Long,
  timestampNanos: Long,
  sampleRate: Int,
): Long {
  val elapsedNanos = nowNanos - timestampNanos
  if (elapsedNanos <= 0) return timestampFrame
  return timestampFrame + elapsedNanos * sampleRate / NANOS_PER_SECOND
}

private const val NANOS_PER_SECOND = 1_000_000_000L
