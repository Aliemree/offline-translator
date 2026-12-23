package dev.davidv.translator.library.narration.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AudioTrackSinkTest {
  /** Records the calls the sink makes and reports a head position the test controls. */
  private class RecordingAudioTrack(
    sampleRate: Int,
  ) : AudioTrack(
      NARRATION_AUDIO_ATTRIBUTES,
      narrationAudioFormat(sampleRate),
      narrationBufferBytes(sampleRate),
      MODE_STREAM,
      AudioManager.AUDIO_SESSION_ID_GENERATE,
    ) {
    val writeModes = mutableListOf<Int>()
    var rawHead = 0
    var headAfterFlush = 0
    var playing = false
    var timestampFrame: Long? = null
    var timestampNanos = 0L

    override fun write(
      audioData: ShortArray,
      offsetInShorts: Int,
      sizeInShorts: Int,
      writeMode: Int,
    ): Int {
      writeModes += writeMode
      return sizeInShorts
    }

    override fun getPlaybackHeadPosition(): Int = rawHead

    override fun getTimestamp(timestamp: AudioTimestamp): Boolean {
      val frame = timestampFrame ?: return false
      timestamp.framePosition = frame
      timestamp.nanoTime = timestampNanos
      return true
    }

    override fun getPlayState(): Int = if (playing) PLAYSTATE_PLAYING else PLAYSTATE_PAUSED

    override fun play() {
      playing = true
    }

    override fun pause() {
      playing = false
    }

    override fun flush() {
      rawHead = headAfterFlush
    }
  }

  @Test
  fun usesSpeechMediaAttributesAndMono() {
    val track = buildNarrationAudioTrack(22_050)
    try {
      assertEquals(AudioAttributes.USAGE_MEDIA, track.audioAttributes.usage)
      assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, track.audioAttributes.contentType)
      assertEquals(1, track.channelCount)
      assertEquals(AudioFormat.ENCODING_PCM_16BIT, track.audioFormat)
      assertEquals(22_050, track.sampleRate)
    } finally {
      track.release()
    }
    // Half a second of 16-bit mono PCM is the floor; the platform minimum may raise it.
    assertTrue(narrationBufferBytes(22_050) >= 22_050)
  }

  @Test
  fun writeIsNonBlocking() {
    val track = RecordingAudioTrack(22_050)
    val sink = AudioTrackSink(22_050, PlaybackClockKind.HEAD_POSITION, track)
    assertEquals(100, sink.write(ShortArray(200), 50, 100))
    assertEquals(listOf(AudioTrack.WRITE_NON_BLOCKING), track.writeModes)
    sink.release()
  }

  @Test
  fun flushRebasesCounter() {
    val track = RecordingAudioTrack(22_050)
    val sink = AudioTrackSink(22_050, PlaybackClockKind.HEAD_POSITION, track)
    sink.play()
    track.rawHead = 30_000
    assertEquals(30_000L, sink.headFrames())

    track.headAfterFlush = 0
    sink.flush()
    // The device reset its counter: the sink reads 0, it does not count a wrap.
    assertEquals(0L, sink.headFrames())
    track.rawHead = 500
    assertEquals(500L, sink.headFrames())
    assertTrue(track.playing)

    track.rawHead = 7_000
    sink.headFrames()
    track.headAfterFlush = 7_000
    sink.flush()
    assertEquals(7_000L, sink.headFrames())
    sink.release()
  }

  @Test
  fun headWrapsPastIntRange() {
    val track = RecordingAudioTrack(22_050)
    val sink = AudioTrackSink(22_050, PlaybackClockKind.HEAD_POSITION, track)
    track.rawHead = Int.MAX_VALUE
    assertEquals(2_147_483_647L, sink.headFrames())
    track.rawHead = Int.MIN_VALUE + 10
    assertEquals(2_147_483_658L, sink.headFrames())
    sink.release()
  }

  @Test
  fun timestampClockHoldsBoundsAndIgnoresStaleTimestamps() {
    val ms = 1_000_000L
    var now = 1_000 * ms
    val track = RecordingAudioTrack(22_050)
    val sink = AudioTrackSink(22_050, PlaybackClockKind.TIMESTAMP, track) { now }
    sink.write(ShortArray(10_000), 0, 10_000)
    sink.play()

    // No timestamp yet: the position leads the audio by the output latency, so the head holds.
    track.rawHead = 3_000
    now = 1_300 * ms
    assertEquals(0L, sink.headFrames())

    // Frame 1000 presented at 1.2 s is frame 3205 at 1.3 s, below the 5000 position.
    track.rawHead = 5_000
    track.timestampFrame = 1_000
    track.timestampNanos = 1_200 * ms
    assertEquals(3_205L, sink.headFrames())

    // Starved output: the timestamp freezes and the position bounds the extrapolation.
    now = 2_000 * ms
    assertEquals(5_000L, sink.headFrames())

    // The timestamp from before the flush is ignored, until the grace period ends.
    track.headAfterFlush = 0
    sink.flush()
    track.rawHead = 400
    now = 2_100 * ms
    assertEquals(0L, sink.headFrames())
    track.rawHead = 9_000
    now = 2_700 * ms
    assertEquals(9_000L, sink.headFrames())
    sink.release()
  }
}
