package dev.davidv.translator.library.narration.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import androidx.annotation.VisibleForTesting

internal val NARRATION_AUDIO_ATTRIBUTES: AudioAttributes =
  AudioAttributes
    .Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

internal fun narrationAudioFormat(sampleRate: Int): AudioFormat =
  AudioFormat
    .Builder()
    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
    .setSampleRate(sampleRate)
    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
    .build()

/**
 * Buffer size in bytes: the platform minimum, raised to half a second of 16-bit mono PCM so a
 * writer polling every few tens of milliseconds never starves the output. `getMinBufferSize`
 * reports bytes and returns a negative error code for unsupported formats, which the floor covers.
 */
internal fun narrationBufferBytes(sampleRate: Int): Int {
  val minBufferBytes =
    AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
  return maxOf(minBufferBytes, sampleRate / 2 * BYTES_PER_FRAME)
}

/** A streaming, mono 16-bit track with media usage and speech content, ready to play. */
internal fun buildNarrationAudioTrack(sampleRate: Int): AudioTrack {
  val track =
    AudioTrack
      .Builder()
      .setAudioAttributes(NARRATION_AUDIO_ATTRIBUTES)
      .setAudioFormat(narrationAudioFormat(sampleRate))
      .setTransferMode(AudioTrack.MODE_STREAM)
      .setBufferSizeInBytes(narrationBufferBytes(sampleRate))
      .build()
  if (track.state != AudioTrack.STATE_INITIALIZED) {
    track.release()
    throw IllegalStateException("AudioTrack failed to initialize at $sampleRate Hz")
  }
  return track
}

/**
 * [AudioSink] over one streaming [AudioTrack] that lives for the whole narration session.
 *
 * The head is `playbackHeadPosition` widened past 32 bits by [WrappingFrameCounter]. With
 * [PlaybackClockKind.TIMESTAMP] the head is the platform timestamp extrapolated to now while
 * playing, bounded by the frames written and never moving backwards; it falls back to the head
 * position while paused or before the platform has a timestamp. PCM stays in memory.
 */
class AudioTrackSink
  @VisibleForTesting
  internal constructor(
    override val sampleRate: Int,
    private val clock: PlaybackClockKind,
    private val track: AudioTrack,
  ) : AudioSink {
    constructor(
      sampleRate: Int,
      clock: PlaybackClockKind = PlaybackClockKind.HEAD_POSITION,
    ) : this(sampleRate, clock, buildNarrationAudioTrack(sampleRate))

    private val headCounter = WrappingFrameCounter()
    private val timestampCounter = WrappingFrameCounter()
    private val timestamp = AudioTimestamp()
    private var writeEnd = 0L
    private var lastHead = 0L
    private var rebaseNanos = 0L
    private var released = false

    init {
      rebase()
    }

    /**
     * @throws IllegalStateException when the track reports an error, such as a dead output after a
     *   route change; the caller rebuilds the sink.
     */
    @Synchronized
    override fun write(
      pcm: ShortArray,
      offset: Int,
      length: Int,
    ): Int {
      if (released || length == 0) return 0
      val written = track.write(pcm, offset, length, AudioTrack.WRITE_NON_BLOCKING)
      check(written >= 0) { "AudioTrack write failed: $written" }
      writeEnd += written
      return written
    }

    @Synchronized
    override fun play() {
      if (!released) track.play()
    }

    @Synchronized
    override fun pause() {
      if (!released) track.pause()
    }

    @Synchronized
    override fun flush() {
      if (released) return
      // AudioTrack discards queued data only while paused or stopped.
      val wasPlaying = track.playState == AudioTrack.PLAYSTATE_PLAYING
      if (wasPlaying) track.pause()
      track.flush()
      rebase()
      if (wasPlaying) track.play()
    }

    @Synchronized
    override fun headFrames(): Long {
      if (released) return lastHead
      val position = headCounter.update(track.playbackHeadPosition)
      val head =
        if (clock == PlaybackClockKind.TIMESTAMP && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
          timestampHead() ?: position
        } else {
          position
        }
      lastHead = maxOf(lastHead, head)
      return lastHead
    }

    @Synchronized
    override fun release() {
      if (released) return
      released = true
      track.release()
    }

    /** Restarts every count from the device's own reading, which may or may not be 0 after a flush. */
    private fun rebase() {
      val raw = track.playbackHeadPosition
      headCounter.reset(raw)
      timestampCounter.reset(raw)
      lastHead = headCounter.update(raw)
      writeEnd = lastHead
      rebaseNanos = System.nanoTime()
    }

    private fun timestampHead(): Long? {
      // A timestamp taken before the last flush belongs to the discarded frames.
      if (!track.getTimestamp(timestamp) || timestamp.nanoTime < rebaseNanos) return null
      // The platform reports the timestamp frame as an unsigned 32-bit value in a long.
      val frame = timestampCounter.update(timestamp.framePosition.toInt())
      val extrapolated = timestampHeadFrames(System.nanoTime(), frame, timestamp.nanoTime, sampleRate)
      return minOf(extrapolated, writeEnd)
    }
  }

private const val BYTES_PER_FRAME = 2
