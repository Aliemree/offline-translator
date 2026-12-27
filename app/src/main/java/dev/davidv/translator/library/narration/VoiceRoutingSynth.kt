package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Speaks text with an installed [ExtraVoice]; may throw any exception. */
fun interface ExtraVoiceSpeech {
  fun speak(
    voice: ExtraVoice,
    text: String,
    speed: Float,
  ): PcmAudio
}

/**
 * [NarrationSynth] that reads with an extra voice ([ExtraVoices]) when [extraVoice] names one for
 * the requested voice (its pack and name) and language, and with [catalog] otherwise. Either is given the speed setting
 * times the voice's pace factor ([NarrationPace]); [defaultPack] names the pack of the language's
 * default voice, for a request without a pack.
 *
 * An extra voice reads the whole item in one [HeavyWorkQueue.PRIORITY_NARRATION] job: it renders
 * its own pauses at commas, so the item is not cut into clauses, and only the pause after the item
 * is topped up to [NarrationPauses.SENTENCE_MS]. When [memoryLow] is true at the start of the job,
 * [releaseOcr] runs inside it first. An exception from [extraVoice], [speech], [memoryLow] or
 * [releaseOcr] becomes [NarrationSynthException.Kind.FAILED]; cancellation propagates unchanged.
 */
class VoiceRoutingSynth(
  private val catalog: NarrationSynth,
  private val extraVoice: (packId: String?, voiceName: String?, language: String) -> ExtraVoice?,
  private val defaultPack: (language: String) -> String?,
  private val speech: ExtraVoiceSpeech,
  private val queue: HeavyWorkQueue,
  private val memoryLow: () -> Boolean,
  private val releaseOcr: suspend () -> Unit,
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : NarrationSynth {
  override suspend fun synthesize(
    text: String,
    language: String,
    voice: NarrationVoice,
    speed: Float,
  ): List<PcmAudio> {
    val extra = withContext(dispatcher) { port { extraVoice(voice.packId, voice.voiceName, language) } }
    if (extra == null) {
      val pack = voice.packId ?: withContext(dispatcher) { port { defaultPack(language) } }
      return catalog.synthesize(text, language, voice, NarrationPace.engineSpeed(pack, speed))
    }
    val pcm =
      queue.run(HeavyWorkQueue.PRIORITY_NARRATION) {
        port {
          if (memoryLow()) releaseOcr()
          speech.speak(extra, text, NarrationPace.engineSpeed(extra.packId, speed))
        }
      }
    if (pcm.pcmSamples.isEmpty()) return emptyList()
    val topUp = NarrationPauses.topUpMs(NarrationPauses.SENTENCE_MS, pcm)
    return if (topUp > 0) listOf(pcm, PcmAudio.silence(pcm.sampleRate, topUp)) else listOf(pcm)
  }

  private inline fun <T> port(call: () -> T): T =
    try {
      call()
    } catch (e: CancellationException) {
      throw e
    } catch (e: NarrationSynthException) {
      throw e
    } catch (e: Exception) {
      throw NarrationSynthException(NarrationSynthException.Kind.FAILED, "Speech synthesis failed: ${e.message ?: e}", e)
    }
}
