package dev.davidv.translator.library.memory

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import dev.davidv.translator.PcmAudio
import dev.davidv.translator.SpeechChunkPlan
import dev.davidv.translator.library.narration.SpeechCatalog
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrTextLine

/**
 * [BookEngine] whose OCR and translation calls run through [governor], so book work keeps the
 * engines within the memory budget. [releaseOcr] frees through the governor as well, which then
 * knows the OCR engine is gone.
 */
class GovernedBookEngine(
  private val delegate: BookEngine,
  private val governor: EngineMemoryGovernor,
) : BookEngine by delegate {
  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> =
    governor.use(HeavyEngine.OCR) {
      timed({ "OCR ${bitmap.width}x${bitmap.height}" }) { delegate.ocrLines(bitmap, languageCode, models) }
    }

  override fun translateOrdered(
    from: String,
    to: String,
    texts: List<String>,
  ): List<String> =
    governor.useTranslation(from, to) {
      timed({ "Translation $from->$to of ${texts.size} sentences" }) { delegate.translateOrdered(from, to, texts) }
    }

  override fun releaseOcr() = governor.releaseIfIdle(HeavyEngine.OCR)
}

// Durations only: page text never reaches the log.
private inline fun <T> timed(
  what: () -> String,
  block: () -> T,
): T {
  val start = SystemClock.elapsedRealtime()
  return block().also { Log.d(TAG, "${what()} took ${SystemClock.elapsedRealtime() - start} ms") }
}

private const val TAG = "GovernedEngines"

/** [SpeechCatalog] whose planning and synthesis run through [governor], since both load the voice. */
class GovernedSpeechCatalog(
  private val delegate: SpeechCatalog,
  private val governor: EngineMemoryGovernor,
) : SpeechCatalog by delegate {
  override fun planSpeechChunks(
    languageCode: String,
    text: String,
    packId: String?,
    readUrlsAndHashtags: Boolean,
  ): List<SpeechChunkPlan> = governor.use(HeavyEngine.SPEECH) { delegate.planSpeechChunks(languageCode, text, packId, readUrlsAndHashtags) }

  override fun synthesizeSpeechPcm(
    languageCode: String,
    text: String,
    speechSpeed: Float,
    voiceName: String?,
    isPhonemes: Boolean,
    packId: String?,
  ): PcmAudio =
    governor.use(HeavyEngine.SPEECH) {
      delegate.synthesizeSpeechPcm(languageCode, text, speechSpeed, voiceName, isPhonemes, packId)
    }
}
