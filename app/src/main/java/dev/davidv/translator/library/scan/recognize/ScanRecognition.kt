package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadManager
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.inFlightProgress
import dev.davidv.translator.library.memory.EngineMemoryGovernor
import dev.davidv.translator.library.memory.HeavyEngine
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the export screen needs to know about text recognition and its pack. */
interface RecognitionPacks {
  /** Whether pages of [kind] can be recognized now; [Availability.Unsupported] when no recognizer reads them. */
  fun availability(kind: ScanKind): Availability

  /** Starts downloading what printed recognition needs; progress arrives in [downloading]. */
  fun download()

  /** Progress (0..1) of a recognition pack download while one runs, null otherwise. */
  val downloading: Flow<Float?>
}

/**
 * The recognizers of scan pages and the packs they need. Printed pages are read by
 * [PrintedRecognizer] with the book OCR engine; handwriting has no recognizer yet, so its pages
 * are written as images.
 *
 * Printed recognition needs the catalog's Latin OCR pack (detector and default recognizer) or the
 * OCR quality pack (Latin v5, which reads Turkish best and also needs the detector). [download]
 * fetches both: the Turkish OCR pack when its Latin recognizer is not installed, then the quality
 * pack.
 */
class ScanRecognition(
  private val catalog: () -> LanguageCatalog,
  private val models: () -> OcrModelPaths?,
  private val indexJson: () -> String,
  private val downloads: DownloadManager,
  private val governor: EngineMemoryGovernor,
) : RecognitionPacks {
  fun recognizer(kind: ScanKind): PageRecognizer? =
    when (kind) {
      ScanKind.DOCUMENT ->
        PrintedRecognizer(
          catalog = catalog,
          models = models,
          language = null,
          packBytes = ::packBytes,
          governed = { call -> governor.use(HeavyEngine.OCR) { call() } },
          latinRecognizerInstalled = ::latinRecognizerInstalled,
        )
      ScanKind.HANDWRITING -> null
    }

  override fun availability(kind: ScanKind): Availability = recognizer(kind)?.availability() ?: Availability.Unsupported

  override fun download() {
    val current = catalog()
    if (!latinRecognizerInstalled()) {
      current.languageByCode(TURKISH)?.let { downloads.enqueue(DownloadRequest.Ocr(it, OCR_ENGINE)) }
    }
    if (models() == null && OcrQualityPack.files(indexJson()).isNotEmpty()) downloads.enqueue(DownloadRequest.OcrQuality)
  }

  override val downloading: Flow<Float?> =
    downloads.state
      .map { states ->
        states.entries
          .filter { (id, _) -> id == DownloadId.OcrQuality || (id is DownloadId.Ocr && id.engine == OCR_ENGINE) }
          .mapNotNull { it.value.inFlightProgress }
          .minOrNull()
      }.distinctUntilChanged()

  /** Bytes [download] would fetch now, 0 when unknown. */
  private fun packBytes(): Long {
    val current = catalog()
    val quality = if (models() == null) OcrQualityPack.files(indexJson()).sumOf { it.sizeBytes } else 0L
    val base = if (latinRecognizerInstalled()) 0L else current.planOcrEngineDownload(TURKISH, OCR_ENGINE)?.totalSize?.toLong() ?: 0L
    return quality + base
  }

  /** Whether the catalog OCR reads Turkish (Latin) lines: the detector alone does not. */
  private fun latinRecognizerInstalled(): Boolean = OCR_ENGINE in catalog().installedOcrEngines(TURKISH)

  private companion object {
    const val TURKISH = "tr"

    /** The OCR engine the book reader and printed recognition run. */
    const val OCR_ENGINE = "ppocr"
  }
}
