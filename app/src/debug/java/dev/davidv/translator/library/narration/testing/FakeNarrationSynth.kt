package dev.davidv.translator.library.narration.testing

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.narration.NarrationSynth
import dev.davidv.translator.library.narration.NarrationSynthException
import dev.davidv.translator.library.narration.NarrationVoice
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/**
 * A [NarrationSynth] with known output length and no native code.
 *
 * Each call returns `framesFor(text, speed)` frames (by default 0.4 s plus 20 ms per character at
 * [sampleRate], divided by the speed; at least one) split into
 * `chunksPerItem(text)` chunks, as a tone whose frequency changes with the call order, so tests
 * can tell consecutive items apart in written PCM. [delayMs] suspends with `delay` before the
 * result, which is virtual time under `runTest`. [failWhen] makes the call throw
 * [NarrationSynthException.Kind.FAILED] after that delay. [calls] lists every `(text, speed)` in
 * call order, including failed ones.
 */
class FakeNarrationSynth(
  val sampleRate: Int = 22050,
  private val framesFor: (text: String, speed: Float) -> Int = { t, s -> ((0.4 + 0.02 * t.length) * sampleRate / s).toInt() },
) : NarrationSynth {
  var chunksPerItem: (String) -> Int = { 1 }
  var delayMs: (String) -> Long = { 0 }
  var failWhen: (String) -> Boolean = { false }

  private val recorded = ArrayList<Pair<String, Float>>()

  val calls: List<Pair<String, Float>>
    get() = synchronized(recorded) { recorded.toList() }

  override suspend fun synthesize(
    text: String,
    language: String,
    voice: NarrationVoice,
    speed: Float,
  ): List<PcmAudio> {
    val order =
      synchronized(recorded) {
        recorded += text to speed
        recorded.size - 1
      }
    val wait = delayMs(text)
    if (wait > 0) delay(wait)
    if (failWhen(text)) {
      throw NarrationSynthException(NarrationSynthException.Kind.FAILED, "Scripted synthesis failure for \"$text\"")
    }
    val frames = framesFor(text, speed).coerceAtLeast(1)
    val chunkCount = chunksPerItem(text).coerceIn(1, frames)
    val frequency = BASE_HZ + STEP_HZ * (order % TONES)
    var start = 0
    return List(chunkCount) { index ->
      val end = if (index == chunkCount - 1) frames else start + frames / chunkCount
      val samples =
        ShortArray(end - start) { i ->
          (sin(2 * PI * frequency * (start + i) / sampleRate) * AMPLITUDE).toInt().toShort()
        }
      start = end
      PcmAudio(sampleRate, samples)
    }
  }

  private companion object {
    const val BASE_HZ = 220.0
    const val STEP_HZ = 55.0
    const val TONES = 8
    const val AMPLITUDE = 8000.0
  }
}
