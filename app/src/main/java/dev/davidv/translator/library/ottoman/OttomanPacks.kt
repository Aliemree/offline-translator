package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.OcrQualityPack
import uniffi.bindings.OtaOcrModels
import java.io.File

/** The recognizer that reads Ottoman print: its model files and [id], `"ota-rec-v1"` or `"arabic-v5"`. */
data class RecognizerChoice(
  val models: OtaOcrModels,
  val id: String,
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
 * Printed Ottoman is read by the fine-tuned recognizer when it is installed, otherwise by the
 * catalog's Arabic PP-OCRv5 recognizer ([CATALOG_ARABIC_PACK_ID]).
 */
object OttomanPacks {
  const val REC_PACK_ID = "okumahane-ota-rec-v1"
  const val LEX_PACK_ID = "okumahane-ota-lex-v1"
  const val RIKA_PACK_ID = "okumahane-ota-rika-v1"

  /** The catalog's Arabic OCR pack, the recognizer used while no fine-tuned one is installed. */
  const val CATALOG_ARABIC_PACK_ID = "ocr-ppocr-arabic"

  const val FINE_TUNED_ID = "ota-rec-v1"
  const val ARABIC_V5_ID = "arabic-v5"

  /** File names inside the fine-tuned recognizer pack's folder. */
  const val RECOGNIZER_FILE = "recognizer.mnn"
  const val KEYS_FILE = "keys.txt"

  /** The only download prefix an app-owned pack may use. */
  const val RELEASES = "https://github.com/Aliemree/offline-translator/releases/download/"

  /**
   * Published Ottoman pack files. Empty: no Ottoman pack has been approved for publication, so
   * the digest table holds no Ottoman row and no download is offered.
   */
  val RELEASED_FILES: List<OttomanReleaseFile> = emptyList()

  private const val ROOT = "okumahane/ota"
  private const val RECOGNIZER_ROLE = "recognizer"
  private const val KEYS_ROLE = "keys"

  /** The folder of app-owned pack [packId] under [baseDir] (the app's files folder). */
  fun packDir(
    baseDir: File,
    packId: String,
  ): File = File(baseDir, "$ROOT/$packId")

  /**
   * The recognizer for printed Ottoman pages: the fine-tuned pack under [baseDir] when its
   * recognizer and keys are on disk and a detector is installed ([catalogDetector]), otherwise
   * the catalog's Arabic recognizer ([catalogArabic]), otherwise null.
   */
  fun recognizer(
    baseDir: File,
    catalogArabic: () -> OtaOcrModels?,
    catalogDetector: () -> String? = { catalogArabic()?.detector },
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
   * and keys on disk at their catalog size and an installed detector; null otherwise, also for an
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
    if (!recognizerFile.isFile || recognizerFile.length() != recognizer.sizeBytes) return null
    if (!keysFile.isFile || keysFile.length() != keys.sizeBytes) return null
    val detector = OcrQualityPack.installedDetector(indexJson, baseDir) ?: return null
    return OtaOcrModels(detector.absolutePath, recognizerFile.absolutePath, keysFile.absolutePath)
  }

  /** Download size of the catalog's Arabic recognizer files; 0 when the index does not list them. */
  fun catalogArabicBytes(indexJson: String): Long = OcrQualityPack.packFiles(indexJson, CATALOG_ARABIC_PACK_ID).sumOf { it.entry.sizeBytes }

  private fun File.hasContent(): Boolean = isFile && length() > 0
}
