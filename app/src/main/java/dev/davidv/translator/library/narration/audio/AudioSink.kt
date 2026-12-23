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
 *
 * Trade-off: when a flush rebases on a stale reading and the device resets its counter later, the
 * frames played before the reset is first read are not counted, so the head lags the audio by
 * `min(stale reading, first lower reading)` frames from then on. Narration polls the head every few
 * tens of milliseconds, which bounds the lag to about one poll of audio; a +2^32 jump would instead
 * end highlighting for the rest of the session.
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

/**
 * Widens a timestamp's unsigned 32-bit frame next to the head read in the same poll: the two are
 * less than 2^31 frames apart, so their signed 32-bit difference is exact across a wrap.
 */
fun widenTimestampFrame(
  positionHead: Long,
  rawPosition: Int,
  timestampFramePosition: Long,
): Long = positionHead + (timestampFramePosition.toInt() - rawPosition)

/**
 * Head estimate for [PlaybackClockKind.TIMESTAMP].
 *
 * The head position counts frames handed to the output, which run ahead of what is heard by the
 * output latency; a timestamp places a frame at the moment it is presented. A timestamp is fresh
 * when it was taken after the last [resume] or [restart]; earlier ones describe flushed frames or
 * would extrapolate across a pause. With a fresh timestamp the head is its extrapolation to now,
 * never above the position head, so a starved output with a frozen timestamp does not advance.
 * Without one the head holds, since jumping to the position would lead the audio, but for at most
 * [graceNanos] after the last fresh timestamp (or resume): outputs that never report timestamps,
 * or stop reporting them, then follow the position head. While paused the head holds. The result
 * never moves backwards within a restart.
 *
 * The 500 ms default grace covers the first timestamp after a start, which platforms report within
 * a few hundred milliseconds, while keeping the highlight from freezing visibly longer than that.
 */
internal class TimestampHeadEstimator(
  private val sampleRate: Int,
  private val graceNanos: Long = DEFAULT_TIMESTAMP_GRACE_NANOS,
) {
  private var lastHead = 0L
  private var freshSinceNanos = 0L
  private var lastFreshNanos = 0L

  /** Starts a new count at [head], as after a flush; earlier timestamps are no longer fresh. */
  fun restart(
    head: Long,
    nowNanos: Long,
  ) {
    lastHead = head
    resume(nowNanos)
  }

  /** Playback (re)started at [nowNanos]; earlier timestamps are no longer fresh. */
  fun resume(nowNanos: Long) {
    freshSinceNanos = nowNanos
    lastFreshNanos = nowNanos
  }

  /** [timestampFrame] is null when the platform has no timestamp; otherwise it is widened. */
  fun headFrames(
    nowNanos: Long,
    playing: Boolean,
    positionHead: Long,
    timestampFrame: Long?,
    timestampNanos: Long,
  ): Long {
    if (!playing) return lastHead
    val head =
      if (timestampFrame != null && timestampNanos >= freshSinceNanos) {
        lastFreshNanos = nowNanos
        minOf(timestampHeadFrames(nowNanos, timestampFrame, timestampNanos, sampleRate), positionHead)
      } else if (nowNanos - lastFreshNanos < graceNanos) {
        lastHead
      } else {
        positionHead
      }
    lastHead = maxOf(lastHead, head)
    return lastHead
  }
}

private const val NANOS_PER_SECOND = 1_000_000_000L
private const val DEFAULT_TIMESTAMP_GRACE_NANOS = 500_000_000L
