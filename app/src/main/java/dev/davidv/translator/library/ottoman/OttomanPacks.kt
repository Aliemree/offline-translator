package dev.davidv.translator.library.ottoman

import dev.davidv.translator.CatalogFileEntry
import dev.davidv.translator.library.text.OcrQualityPack
import uniffi.bindings.OtaOcrModels
import java.io.File

/**
 * The recognizer that reads Ottoman print: its model files and [id], `"kraken-v1"`, `"ota-rec-v1"`
 * or `"arabic-v5"`. For `"kraken-v1"` [OtaOcrModels.keys] is the Kraken codec file, and [fallback]
 * is the strip-path recognizer that reads a page the Kraken path cannot read or reads weakly; it is
 * null for the strip-path recognizers.
 */
data class RecognizerChoice(
  val models: OtaOcrModels,
  val id: String,
  val fallback: RecognizerChoice? = null,
)

/** One published file of an app-owned Ottoman pack: its release [url] and exact [sizeBytes]. */
data class OttomanReleaseFile(
  val url: String,
  val sizeBytes: Long,
)

/**
 * The Ottoman packs. The app's own packs (fine-tuned recognizer, lexicon, Rika) live under
 * `filesDir/okumahane/ota/<pack>/`; they are not in the upstream catalog. Until a pack is
 * published on the project's releases ([RELEASED_FILES]) the app offers no download for it and
 * only uses a copy already on the device.
 *
 * Printed Ottoman is read by the Kraken recognizer pack ([KRAKEN_PACK_ID]) when it is installed,
 * else by the fine-tuned recognizer, else by the catalog's Arabic PP-OCRv5 recognizer
 * ([CATALOG_ARABIC_PACK_ID]). On the S3 measurement set (30 public-domain pages, ground truth not
 * human-checked) Kraken reads with less than half the character errors of Arabic PP-OCRv5. A
 * blurred, skewed, noisy or unsupported-script page that Kraken reads weakly, and every page when
 * the Kraken model cannot run, is read by the next recognizer in line instead.
 */
object OttomanPacks {
  const val REC_PACK_ID = "okumahane-ota-rec-v1"
  const val LEX_PACK_ID = "okumahane-ota-lex-v1"
  const val RIKA_PACK_ID = "okumahane-ota-rika-v1"

  /** The Kraken recognizer pack: OpenITI `all_arabic_scripts` (CC0) converted to MNN. */
  const val KRAKEN_PACK_ID = "okumahane-ota-rec-kraken-v1"

  /** The catalog's Arabic OCR pack, the recognizer used while no fine-tuned one is installed. */
  const val CATALOG_ARABIC_PACK_ID = "ocr-ppocr-arabic"

  const val FINE_TUNED_ID = "ota-rec-v1"
  const val ARABIC_V5_ID = "arabic-v5"
  const val KRAKEN_ID = "kraken-v1"

  /** File names inside the fine-tuned recognizer pack's folder. */
  const val RECOGNIZER_FILE = "recognizer.mnn"
  const val KEYS_FILE = "keys.txt"

  /** File names inside the Kraken pack's folder; the manifest lists both with size and SHA-256. */
  const val KRAKEN_CODEC_FILE = "codec.json"
  const val PACK_MANIFEST = "manifest.json"

  /** The only download prefix an app-owned pack may use. */
  const val RELEASES = "https://github.com/Aliemree/offline-translator/releases/download/"

  /** Release file of the Kraken pack, a zip of its folder; published, see [RELEASED_FILES]. */
  const val KRAKEN_URL = RELEASES + "ota-rec-kraken-v1/ota_rec_kraken_v1.zip"

  /** Size of [KRAKEN_URL] as built for release (`tools/ota/kraken/make_kraken_pack.py`). */
  const val KRAKEN_SIZE_BYTES = 3_923_757L

  /**
   * Published Ottoman pack files: the Kraken recognizer pack ([KRAKEN_URL]). The digest table holds
   * its SHA-256, so the download is checked before it is installed. The lexicon pack ([LEX_URL]) is
   * not published, since it does not pass its quality gates; no download is offered for it.
   */
  val RELEASED_FILES: List<OttomanReleaseFile> = listOf(OttomanReleaseFile(KRAKEN_URL, KRAKEN_SIZE_BYTES))

  /**
   * The detector the strip path was measured with (PP-OCRv5 mobile). It is preferred over a
   * higher-priority catalog detector, whose Ottoman accuracy is unmeasured.
   */
  const val MEASURED_DETECTOR_NAME = "PP-OCRv5_mobile_det_int8.mnn"

  private const val ROOT = "okumahane/ota"
  private const val RECOGNIZER_ROLE = "recognizer"
  private const val KEYS_ROLE = "keys"
  private const val DETECTOR_ROLE = "detector"

  /** The folder of app-owned pack [packId] under [baseDir] (the app's files folder). */
  fun packDir(
    baseDir: File,
    packId: String,
  ): File = File(baseDir, "$ROOT/$packId")

  /**
   * The recognizer for printed Ottoman pages, each only with an installed detector
   * ([catalogDetector]; the Arabic recognizer need not be): the Kraken pack under [baseDir] when
   * its manifest, model and codec are on disk, else the fine-tuned pack when its recognizer and
   * keys are, otherwise the catalog's Arabic recognizer ([catalogArabic]), otherwise null. The
   * Kraken choice carries the next of these as its [RecognizerChoice.fallback], when there is one.
   *
   * The Kraken files are checked against the manifest when the pack is installed
   * ([installKraken]), not on every call, since this runs for each page; a Kraken model that does
   * not load later is answered by the fallback on every page.
   */
  fun recognizer(
    baseDir: File,
    catalogArabic: () -> OtaOcrModels?,
    catalogDetector: () -> String?,
  ): RecognizerChoice? {
    val kraken = packDir(baseDir, KRAKEN_PACK_ID)
    val krakenModel = File(kraken, RECOGNIZER_FILE)
    val krakenCodec = File(kraken, KRAKEN_CODEC_FILE)
    if (File(kraken, PACK_MANIFEST).hasContent() && krakenModel.hasContent() && krakenCodec.hasContent()) {
      catalogDetector()?.let { detector ->
        val models = OtaOcrModels(detector, krakenModel.absolutePath, krakenCodec.absolutePath)
        return RecognizerChoice(models, KRAKEN_ID, stripRecognizer(baseDir, catalogArabic, catalogDetector))
      }
    }
    return stripRecognizer(baseDir, catalogArabic, catalogDetector)
  }

  /** The strip-path part of [recognizer]: the fine-tuned pack, else the catalog's Arabic recognizer. */
  private fun stripRecognizer(
    baseDir: File,
    catalogArabic: () -> OtaOcrModels?,
    catalogDetector: () -> String?,
  ): RecognizerChoice? {
    val dir = packDir(baseDir, REC_PACK_ID)
    val recognizer = File(dir, RECOGNIZER_FILE)
    val keys = File(dir, KEYS_FILE)
    if (recognizer.hasContent() && keys.hasContent()) {
      catalogDetector()?.let { detector ->
        return RecognizerChoice(OtaOcrModels(detector, recognizer.absolutePath, keys.absolutePath), FINE_TUNED_ID)
      }
    }
    return catalogArabic()?.let { RecognizerChoice(it, ARABIC_V5_ID) }
  }

  /**
   * The catalog's Arabic recognizer under [baseDir] (the catalog's install folder): its recognizer
   * and keys on disk at their catalog size and a detector, the measured one ([MEASURED_DETECTOR_NAME])
   * when it is complete, else the catalog's installed detector; null otherwise, also for an
   * unreadable index.
   */
  fun catalogArabic(
    indexJson: String,
    baseDir: File,
  ): OtaOcrModels? {
    val files = OcrQualityPack.packFiles(indexJson, CATALOG_ARABIC_PACK_ID)
    val recognizer = files.firstOrNull { it.role == RECOGNIZER_ROLE }?.entry ?: return null
    val keys = files.firstOrNull { it.role == KEYS_ROLE }?.entry ?: return null
    val recognizerFile = File(baseDir, recognizer.installPath)
    val keysFile = File(baseDir, keys.installPath)
    if (!recognizerFile.isComplete(recognizer.sizeBytes) || !keysFile.isComplete(keys.sizeBytes)) return null
    val detector = detectorFile(indexJson, baseDir) ?: return null
    return OtaOcrModels(detector.absolutePath, recognizerFile.absolutePath, keysFile.absolutePath)
  }

  /**
   * The detector path for Ottoman pages under [baseDir] (the catalog's install folder): the
   * measured one ([MEASURED_DETECTOR_NAME]) when it is complete, else the catalog's installed
   * detector; null when neither is installed or the index is unreadable. It does not need the
   * Arabic recognizer, so a fine-tuned recognizer runs with it alone.
   */
  fun catalogDetector(
    indexJson: String,
    baseDir: File,
  ): String? = detectorFile(indexJson, baseDir)?.absolutePath

  private fun detectorFile(
    indexJson: String,
    baseDir: File,
  ): File? =
    measuredDetector(indexJson)?.let { File(baseDir, it.installPath).takeIf { file -> file.isComplete(it.sizeBytes) } }
      ?: OcrQualityPack.installedDetector(indexJson, baseDir)

  /**
   * Catalog files to fetch so that [catalogArabic] finds the Arabic recognizer with the measured
   * detector: the Arabic recognizer and keys and [MEASURED_DETECTOR_NAME], each only when it is
   * not on disk under [baseDir] at its catalog size. Empty when all are installed or the index
   * lists none of them.
   */
  fun catalogArabicDownloads(
    indexJson: String,
    baseDir: File,
  ): List<CatalogFileEntry> {
    val arabic =
      OcrQualityPack.packFiles(indexJson, CATALOG_ARABIC_PACK_ID)
        .filter { it.role == RECOGNIZER_ROLE || it.role == KEYS_ROLE }
        .map { it.entry }
    return (arabic + listOfNotNull(measuredDetector(indexJson)))
      .filterNot { File(baseDir, it.installPath).isComplete(it.sizeBytes) }
  }

  private fun measuredDetector(indexJson: String): CatalogFileEntry? =
    OcrQualityPack.packFiles(indexJson, OcrQualityPack.DETECTOR_PACK_ID)
      .firstOrNull { it.role == DETECTOR_ROLE && it.entry.name == MEASURED_DETECTOR_NAME }
      ?.entry

  private fun File.isComplete(sizeBytes: Long): Boolean = isFile && length() == sizeBytes

  /**
   * Download size of what [catalogArabicDownloads] would fetch under [baseDir]; 0 when nothing is
   * missing or the index lists none of the files.
   */
  fun catalogArabicBytes(
    indexJson: String,
    baseDir: File,
  ): Long = catalogArabicDownloads(indexJson, baseDir).sumOf { it.sizeBytes }

  private fun File.hasContent(): Boolean = isFile && length() > 0

  /** Release file of the lexicon pack ([LEX_PACK_ID]), a zip of the pack folder. */
  const val LEX_URL = RELEASES + "ota-lex-v1/ota_lex_v1.zip"

  /** Size of [LEX_URL] as built for release; shown before a download is offered. */
  const val LEX_SIZE_BYTES = 307_307L

  /**
   * SHA-256 of [LEX_URL] as built for release. [downloadLexicon] refuses a zip with another digest
   * whether or not the digest table lists the file.
   */
  const val LEX_SHA256 = "ceb7449bebc466bb7d6f8a2f97008320fb4e5cd9a41ebf4c746e64d67f231625"

  /**
   * Whether the lexicon pack is published: listed in [releasedFiles] (by default
   * [RELEASED_FILES]) at [LEX_URL] with [LEX_SIZE_BYTES]. Until then no download is offered and the
   * pack is waiting for publication.
   */
  fun lexiconReleased(releasedFiles: List<OttomanReleaseFile> = RELEASED_FILES): Boolean =
    releasedFiles.any { it.url == LEX_URL && it.sizeBytes == LEX_SIZE_BYTES }

  /** The lexicon pack's folder under [baseDir] when its manifest is there, otherwise null. */
  fun lexiconDir(baseDir: File): File? = packDir(baseDir, LEX_PACK_ID).takeIf { File(it, OttomanLexiconPack.MANIFEST).isFile }

  /** The state of the lexicon pack under [baseDir]. */
  fun lexiconState(baseDir: File): LexiconState = OttomanLexiconPack.state(packDir(baseDir, LEX_PACK_ID))

  /**
   * Downloads the lexicon pack with [download] and installs it under [baseDir] once the zip's
   * SHA-256 is [expectedSha256] (by default the pinned [LEX_SHA256]) and its manifest checks out.
   * The zip is removed afterwards, also on failure.
   *
   * @throws IllegalStateException when the pack is not published ([released] is false); nothing is
   *   downloaded then.
   * @throws LexiconPackException when the zip has another digest, unpacks to more than the pack
   *   limit, or its manifest does not match its files.
   */
  suspend fun downloadLexicon(
    download: suspend (url: String, target: File, expectedBytes: Long, onProgress: (Long) -> Unit) -> Unit,
    baseDir: File,
    onProgress: (Long) -> Unit,
    released: Boolean = lexiconReleased(),
    expectedSha256: String = LEX_SHA256,
  ) {
    check(released) { "the Ottoman lexicon pack is not published" }
    val target = packDir(baseDir, LEX_PACK_ID)
    val zip = File(target.parentFile, "$LEX_PACK_ID.zip")
    try {
      download(LEX_URL, zip, LEX_SIZE_BYTES, onProgress)
      if (OttomanLexiconPack.sha256(zip) != expectedSha256) {
        throw LexiconPackException("$LEX_URL does not have the pinned SHA-256", LexiconState.CORRUPT)
      }
      OttomanLexiconPack.install(zip, target)
    } finally {
      zip.delete()
    }
  }

  /**
   * Installs the Kraken pack [zip] (a zip of its folder: manifest, model, codec, licence) under
   * [baseDir] once every file matches the manifest's size and SHA-256; a pack that does not
   * leaves the installed one as it was. Used for a downloaded zip and for a sideloaded one.
   *
   * @throws LexiconPackException when the manifest does not match its files.
   */
  suspend fun installKraken(
    zip: File,
    baseDir: File,
  ) = OttomanLexiconPack.install(zip, packDir(baseDir, KRAKEN_PACK_ID))

  /**
   * Whether the Kraken pack is published: listed in [releasedFiles] (by default [RELEASED_FILES])
   * at [KRAKEN_URL] with [KRAKEN_SIZE_BYTES]. Settings offers its download only then.
   */
  fun krakenReleased(releasedFiles: List<OttomanReleaseFile> = RELEASED_FILES): Boolean =
    releasedFiles.any { it.url == KRAKEN_URL && it.sizeBytes == KRAKEN_SIZE_BYTES }

  /**
   * Downloads the Kraken pack with [download], which checks the zip against the digest table, and
   * installs it under [baseDir] with [installKraken]. The zip is removed afterwards, also on failure.
   *
   * @throws IllegalStateException when the pack is not published ([released] is false); nothing is
   *   downloaded then.
   * @throws LexiconPackException when the pack's files do not match its manifest.
   */
  suspend fun downloadKraken(
    download: suspend (url: String, target: File, expectedBytes: Long, onProgress: (Long) -> Unit) -> Unit,
    baseDir: File,
    onProgress: (Long) -> Unit,
    released: Boolean = krakenReleased(),
  ) {
    check(released) { "the Kraken recognizer pack is not published" }
    val target = packDir(baseDir, KRAKEN_PACK_ID)
    val zip = File(target.parentFile, "$KRAKEN_PACK_ID.zip")
    try {
      download(KRAKEN_URL, zip, KRAKEN_SIZE_BYTES, onProgress)
      installKraken(zip, baseDir)
    } finally {
      zip.delete()
    }
  }

  /** Removes the Kraken pack under [baseDir]; true when nothing of it is left. */
  fun deleteKraken(baseDir: File): Boolean {
    val dir = packDir(baseDir, KRAKEN_PACK_ID)
    return dir.deleteRecursively() || !dir.exists()
  }

  /** Removes the lexicon pack under [baseDir]; true when nothing of it is left. */
  fun deleteLexicon(baseDir: File): Boolean {
    val dir = packDir(baseDir, LEX_PACK_ID)
    return dir.deleteRecursively() || !dir.exists()
  }
}
