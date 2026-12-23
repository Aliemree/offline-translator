package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.SpeechChunkPlan
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The voice narration speaks with; null fields select the language's default pack and voice. */
data class NarrationVoice(
  val packId: String?,
  val voiceName: String?,
)

/** Synthesis of one narration item failed: [Kind.NO_VOICE] when no voice is installed for its language. */
class NarrationSynthException(
  val kind: Kind,
  message: String,
  cause: Throwable? = null,
) : Exception(message, cause) {
  enum class Kind { NO_VOICE, FAILED }
}

/** Turns the text of one narration item into PCM held in memory. */
interface NarrationSynth {
  /**
   * Returns every audio chunk of [text] in playback order, including the silence chunks the
   * speech planner places between chunks. All chunks share one sample rate. Throws
   * [NarrationSynthException] on failure; cancellation propagates unchanged.
   */
  suspend fun synthesize(
    text: String,
    language: String,
    voice: NarrationVoice,
    speed: Float,
  ): List<PcmAudio>
}

/**
 * The speech functions of the language catalog that narration uses, as a port so narration code
 * does not depend on the native catalog. Implementations may throw any exception; a
 * [NarrationSynthException] passes through [CatalogNarrationSynth] unchanged.
 */
interface SpeechCatalog {
  fun hasTtsVoices(languageCode: String): Boolean

  fun planSpeechChunks(
    languageCode: String,
    text: String,
    packId: String?,
    readUrlsAndHashtags: Boolean,
  ): List<SpeechChunkPlan>

  fun synthesizeSpeechPcm(
    languageCode: String,
    text: String,
    speechSpeed: Float,
    voiceName: String?,
    isPhonemes: Boolean,
    packId: String?,
  ): PcmAudio
}

/**
 * [NarrationSynth] over the on-device speech catalog with an explicit voice and speed, so the
 * global speech settings never change what a book is read with.
 *
 * The text is planned once on [dispatcher]. Each planned chunk is synthesized as its own
 * [HeavyWorkQueue.PRIORITY_NARRATION] job, so OCR or translation can run between two chunks of a
 * long sentence but never during synthesis. When [memoryLow] is true at the start of a chunk job,
 * [releaseOcr] runs inside that job first; no OCR job can be running then.
 */
class CatalogNarrationSynth(
  private val catalog: () -> SpeechCatalog,
  private val queue: HeavyWorkQueue,
  private val readUrlsAndHashtags: () -> Boolean,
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
    val speech = catalog()
    val chunks =
      withContext(dispatcher) {
        if (!port { speech.hasTtsVoices(language) }) {
          throw NarrationSynthException(NarrationSynthException.Kind.NO_VOICE, "No speech voice installed for $language")
        }
        port { speech.planSpeechChunks(language, text, voice.packId, readUrlsAndHashtags()) }
      }
    if (chunks.isEmpty()) {
      throw NarrationSynthException(NarrationSynthException.Kind.FAILED, "Nothing to speak in a $language narration item")
    }
    val audio = ArrayList<PcmAudio>(chunks.size * 2)
    for (chunk in chunks) {
      val pcm =
        queue.run(HeavyWorkQueue.PRIORITY_NARRATION) {
          if (memoryLow()) releaseOcr()
          port {
            speech.synthesizeSpeechPcm(language, chunk.content, speed, voice.voiceName, chunk.isPhonemes, voice.packId)
          }
        }
      if (audio.isNotEmpty() && pcm.sampleRate != audio[0].sampleRate) {
        throw NarrationSynthException(
          NarrationSynthException.Kind.FAILED,
          "Speech chunks of one item came at ${audio[0].sampleRate} Hz and ${pcm.sampleRate} Hz",
        )
      }
      audio += pcm
      chunk.pauseAfterMs?.let { audio += PcmAudio.silence(pcm.sampleRate, it) }
    }
    return audio
  }

  /** Runs a catalog call, reporting any failure other than cancellation as [NarrationSynthException.Kind.FAILED]. */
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
