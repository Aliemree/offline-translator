package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.memory.EngineMemoryGovernor
import dev.davidv.translator.library.memory.speaking
import uniffi.bindings.antaliaSynthesize
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/**
 * [ExtraVoiceSpeech] over the native Antalia engine, with the graphs of the pack installed under
 * [baseDir], which is read only when speaking, off the main thread. Each call runs as a speech
 * call of [governor], so the voice counts against the speech budget and leaves memory with the
 * other voices ([EngineMemoryGovernor] releases speech through the app's releaser, which also
 * drops the Antalia graphs).
 */
class NativeExtraVoiceSpeech(
  private val baseDir: () -> File,
  private val governor: EngineMemoryGovernor?,
) : ExtraVoiceSpeech {
  override fun speak(
    voice: ExtraVoice,
    text: String,
    speed: Float,
  ): PcmAudio =
    governor.speaking {
      val dir = ExtraVoices.packDir(baseDir(), voice).absolutePath
      val speech = antaliaSynthesize(dir, Normalizer.normalize(text, Normalizer.Form.NFC), speed)
      val samples = ShortArray(speech.pcmLe.size / 2)
      ByteBuffer.wrap(speech.pcmLe).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
      PcmAudio(speech.sampleRate.toInt(), samples)
    }
}
