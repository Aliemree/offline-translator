package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.memory.EngineMemoryGovernor
import dev.davidv.translator.library.memory.speaking
import uniffi.bindings.antaliaSynthesize
import uniffi.bindings.emaSynthesize
import uniffi.bindings.supertonicSynthesize
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/**
 * [ExtraVoiceSpeech] over the native engines (Antalia, EMA Lightning, Supertonic), with the graphs of the pack
 * installed under [baseDir], which is read only when speaking, off the main thread. Each call runs
 * as a speech call of [governor], so the voice counts against the speech budget and leaves memory
 * with the other voices ([EngineMemoryGovernor] releases speech through the app's releaser, which
 * also drops the extra voices' graphs).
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
      val spoken = Normalizer.normalize(text, Normalizer.Form.NFC)
      val (rate, pcm) =
        when (voice.engine) {
          ExtraVoiceEngine.ANTALIA -> antaliaSynthesize(dir, spoken, speed).let { it.sampleRate to it.pcmLe }
          ExtraVoiceEngine.EMA -> emaSynthesize(dir, spoken, speed).let { it.sampleRate to it.pcmLe }
          ExtraVoiceEngine.SUPERTONIC -> supertonicSynthesize(dir, voice.voiceName, spoken, speed).let { it.sampleRate to it.pcmLe }
        }
      val samples = ShortArray(pcm.size / 2)
      ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
      PcmAudio(rate.toInt(), samples)
    }
}
