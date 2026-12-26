package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadQueue
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.inFlightProgress
import dev.davidv.translator.library.memory.EngineMemoryGovernor
import dev.davidv.translator.library.memory.HeavyEngine
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import uniffi.bindings.WordList
import uniffi.bindings.defaultHandwritingOptions

/** What the export screen needs to know about text recognition and its pack. */
interface RecognitionPacks {
  /** Whether pages of [kind] can be recognized now; [Availability.Unsupported] when no recognizer reads them. */
  fun availability(kind: ScanKind): Availability

  /**
   * Whether pages of [kind] in session language [language] can be recognized now. Turkish
   * sessions follow [availability]; no recognizer reads other languages unless the app says so.
   */
  fun availability(
    kind: ScanKind,
    language: String,
  ): Availability = if (AppLanguages.isTurkish(language)) availability(kind) else Availability.Unsupported

  /**
   * Download size in bytes (0 when unknown) of the OCR quality pack, offered while pages of
   * [kind] are recognized without it; null when it is installed, not listed or does not apply.
   */
  fun qualityUpgradeBytes(kind: ScanKind): Long?

  /**
   * Starts downloading what printed recognition needs, the quality pack included; progress and
   * failure arrive in [downloading]. Returns false when nothing could be queued because the
   * download list has no such pack; the list itself is then fetched again, so a later call can
   * find the pack.
   */
  fun download(): Boolean

  /**
   * Fetches the installed recognition pack again over its files, for a pack whose files fail to
   * load; progress and failure arrive in [downloading]. Returns false when nothing could be queued.
   */
  fun repair(): Boolean = download()

  /** The state of the recognition pack downloads. */
  val downloading: Flow<PackDownload>
}

/**
 * Recognition pack downloads: [progress] (0..1) while one runs, else null; [failed] when the last
 * download of a recognition pack ended with an error and none has started since.
 * [secureConnection] says that failure was a secure-connection (TLS or certificate) failure.
 */
data class PackDownload(
  val progress: Float? = null,
  val failed: Boolean = false,
  val secureConnection: Boolean = false,
)

/**
 * The recognizers of scan pages and the packs they need. Printed pages are read by
 * [PrintedRecognizer] with the book OCR engine, handwriting by [HandwritingRecognizer] with the
 * quality pack's Latin v5 recognizer and the user's own words ([userWords]).
 *
 * Printed recognition needs the catalog's Latin OCR pack (detector and default recognizer) or the
 * OCR quality pack (Latin v5, which reads Turkish best and also needs the detector). [download]
 * fetches both: the Turkish OCR pack when its Latin recognizer is not installed, then the quality
 * pack.
 *
 * Handwriting is read with the lines of ruled or squared paper removed while [removeRules] says so
 * (the scanner's "ignore lines on ruled paper" setting, read for every page).
 */
class ScanRecognition(
  private val catalog: () -> LanguageCatalog,
  private val models: () -> OcrModelPaths?,
  private val indexJson: () -> String,
  private val downloads: DownloadQueue,
  private val governor: EngineMemoryGovernor,
  private val userWords: suspend () -> List<String> = { emptyList() },
  private val wordList: () -> WordList? = { null },
  private val wordListDone: (WordList?) -> Unit = {},
  private val wordListBytes: () -> Long = { 0L },
  private val removeRules: () -> Boolean = { true },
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
          wordList = wordList,
          wordListDone = wordListDone,
        )
      ScanKind.HANDWRITING ->
        HandwritingRecognizer(
          models = models,
          options = { defaultHandwritingOptions().copy(removeRules = removeRules()) },
          userWords = userWords,
          packBytes = ::packBytes,
          governed = { call -> governor.use(HeavyEngine.OCR) { call() } },
          wordList = wordList,
          wordListDone = wordListDone,
          wordListBytes = wordListBytes,
        )
    }

  override fun availability(kind: ScanKind): Availability = recognizer(kind)?.availability() ?: Availability.Unsupported

  override fun qualityUpgradeBytes(kind: ScanKind): Long? {
    if (kind != ScanKind.DOCUMENT || models() != null) return null
    val files = OcrQualityPack.files(indexJson())
    return if (files.isEmpty()) null else files.sumOf { it.sizeBytes }
  }

  override fun download(): Boolean {
    val current = catalog()
    var queued = false
    if (!latinRecognizerInstalled()) {
      current.languageByCode(TURKISH)?.let {
        downloads.enqueue(DownloadRequest.Ocr(it, OCR_ENGINE))
        queued = true
      }
    }
    if (models() == null && OcrQualityPack.files(indexJson()).isNotEmpty()) {
      downloads.enqueue(DownloadRequest.OcrQuality)
      queued = true
    }
    // An outdated or damaged list lacks the pack; fetching it again lets the next call find it.
    if (!queued) downloads.enqueue(DownloadRequest.Catalog)
    return queued
  }

  // A model error may come from the catalog OCR (its detector serves both recognizers, its Latin
  // recognizer reads pages while the quality pack is missing) or from the quality pack. An install
  // plan of the catalog OCR lists only missing files, so it would fetch nothing over a damaged
  // one; the repair fetches every installed OCR file and the quality pack unconditionally.
  override fun repair(): Boolean {
    if (!OcrQualityPack.repairListed(indexJson())) {
      // An outdated or damaged list lacks the packs; fetching it again lets the next call find them.
      downloads.enqueue(DownloadRequest.Catalog)
      return false
    }
    downloads.enqueue(DownloadRequest.OcrRepair)
    return true
  }

  override val downloading: Flow<PackDownload> = downloads.state.map(::packDownload).distinctUntilChanged()

  /** Bytes [download] would fetch now, 0 when unknown. */
  private fun packBytes(): Long {
    val current = catalog()
    val quality = if (models() == null) OcrQualityPack.files(indexJson()).sumOf { it.sizeBytes } else 0L
    val base = if (latinRecognizerInstalled()) 0L else current.planOcrEngineDownload(TURKISH, OCR_ENGINE)?.totalSize?.toLong() ?: 0L
    return quality + base
  }

  /** Whether the catalog OCR reads Turkish (Latin) lines: the detector alone does not. */
  private fun latinRecognizerInstalled(): Boolean = OCR_ENGINE in catalog().installedOcrEngines(TURKISH)

  internal companion object {
    private const val TURKISH = AppLanguages.TURKISH

    /** The OCR engine the book reader and printed recognition run. */
    private const val OCR_ENGINE = "ppocr"

    /**
     * The state of the downloads [download] and [repair] queue: the Turkish OCR pack, the quality
     * pack, the OCR repair and the download list. Downloads of other languages started elsewhere do not count.
     */
    internal fun packDownload(states: Map<DownloadId, DownloadStatus>): PackDownload {
      val ours =
        states.entries.filter { (id, _) ->
          id == DownloadId.OcrQuality ||
            id == DownloadId.OcrRepair ||
            id == DownloadId.Catalog ||
            (id is DownloadId.Ocr && id.engine == OCR_ENGINE && id.language.code == TURKISH)
        }
      val progress = ours.mapNotNull { it.value.inFlightProgress }.minOrNull()
      val failures = if (progress == null) ours.mapNotNull { it.value as? DownloadStatus.Failed } else emptyList()
      return PackDownload(
        progress = progress,
        failed = failures.isNotEmpty(),
        secureConnection = failures.any { it.secureConnection },
      )
    }
  }
}
