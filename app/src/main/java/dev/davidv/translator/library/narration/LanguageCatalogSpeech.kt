package dev.davidv.translator.library.narration

import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.PcmAudio
import dev.davidv.translator.SpeechChunkPlan
import uniffi.bindings.CatalogException

/**
 * [SpeechCatalog] over the app's native [LanguageCatalog]. A [CatalogException] from planning or
 * synthesis becomes a [NarrationSynthException.Kind.FAILED] that keeps the native error as cause.
 */
class LanguageCatalogSpeech(
  private val catalog: LanguageCatalog,
) : SpeechCatalog {
  // The catalog's own hasTtsVoices is true when a voice pack is offered, installed or not.
  override fun hasTtsVoices(languageCode: String): Boolean = catalog.installedTtsVoices(languageCode).isNotEmpty()

  override fun planSpeechChunks(
    languageCode: String,
    text: String,
    packId: String?,
    readUrlsAndHashtags: Boolean,
  ): List<SpeechChunkPlan> =
    failed("planning", languageCode) {
      catalog.planSpeechChunks(languageCode, text, packId, readUrlsAndHashtags)
    }

  override fun synthesizeSpeechPcm(
    languageCode: String,
    text: String,
    speechSpeed: Float,
    voiceName: String?,
    isPhonemes: Boolean,
    packId: String?,
  ): PcmAudio =
    failed("synthesis", languageCode) {
      catalog.synthesizeSpeechPcm(languageCode, text, speechSpeed, voiceName, isPhonemes, packId)
    }

  private inline fun <T> failed(
    step: String,
    languageCode: String,
    call: () -> T,
  ): T =
    try {
      call()
    } catch (e: CatalogException) {
      throw NarrationSynthException(
        NarrationSynthException.Kind.FAILED,
        "Speech $step failed for $languageCode: ${e.message ?: e}",
        e,
      )
    }
}
