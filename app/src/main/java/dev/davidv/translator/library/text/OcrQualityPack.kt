package dev.davidv.translator.library.text

import dev.davidv.translator.CatalogFileEntry
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * The PP-OCRv5 Latin recognizer, which reads Turkish letters more reliably than the recognizer
 * the catalog installs by default. Its files are listed in the catalog's Latin OCR pack but the
 * catalog only installs that pack's top-priority recognizer, so they are fetched separately.
 */
object OcrQualityPack {
  const val PACK_ID = "ocr-ppocr-latin"
  const val DETECTOR_PACK_ID = "ocr-ppocr-detector"
  const val RECOGNIZER_NAME = "latin_PP-OCRv5_mobile_rec_infer_int8.mnn"
  const val KEYS_NAME = "latin_PP-OCRv5_keys.txt"

  /** Book languages whose OCR benefits from this pack. */
  val LANGUAGES = setOf("tr", "az")

  private const val DETECTOR_ROLE = "detector"

  /** Recognizer and keys entries of [PACK_ID], in that order; empty when the catalog lacks them. */
  fun files(indexJson: String): List<CatalogFileEntry> {
    val byName = packFiles(indexJson, PACK_ID).associateBy { it.entry.name }
    val recognizer = byName[RECOGNIZER_NAME] ?: return emptyList()
    val keys = byName[KEYS_NAME] ?: return emptyList()
    return listOf(recognizer.entry, keys.entry)
  }

  /**
   * Paths for the Latin v5 engine under [baseDir], or null unless the recognizer and keys are on
   * disk at their catalog size and some detector is on disk. The detector is the highest-priority
   * one present, matching the detector the catalog engine would load.
   */
  fun models(
    indexJson: String,
    baseDir: File,
  ): OcrModelPaths? {
    val files = files(indexJson)
    if (files.isEmpty()) return null
    val (recognizer, keys) = files.map { File(baseDir, it.installPath) to it.sizeBytes }
    if (!recognizer.isComplete() || !keys.isComplete()) return null
    val detector = installedDetector(indexJson, baseDir) ?: return null
    return OcrModelPaths(
      detector = detector.absolutePath,
      recognizer = recognizer.first.absolutePath,
      keys = keys.first.absolutePath,
    )
  }

  /**
   * The highest-priority detector of [DETECTOR_PACK_ID] on disk under [baseDir], the detector the
   * catalog engine would load; null when none is installed.
   */
  internal fun installedDetector(
    indexJson: String,
    baseDir: File,
  ): File? =
    packFiles(indexJson, DETECTOR_PACK_ID)
      .filter { it.role == DETECTOR_ROLE }
      .sortedByDescending { it.priority }
      .map { File(baseDir, it.entry.installPath) }
      .firstOrNull(File::isFile)

  private fun Pair<File, Long>.isComplete(): Boolean = first.isFile && first.length() == second

  /**
   * The files a repair of the OCR engine fetches again: every file of the catalog's PP-OCR packs
   * that is on disk under [baseDir], complete or not (a file at its catalog size can still be
   * damaged), and this pack's recognizer and keys ([files]) even when missing. Alternatives the
   * catalog never installed stay out. Empty when the index lists no PP-OCR pack.
   */
  fun repairFiles(
    indexJson: String,
    baseDir: File,
  ): List<CatalogFileEntry> {
    val installed =
      ppocrPackIds(indexJson)
        .flatMap { packFiles(indexJson, it) }
        .map { it.entry }
        .filter { File(baseDir, it.installPath).isFile }
    return (installed + files(indexJson)).distinctBy { it.installPath }
  }

  /** Whether the index lists the PP-OCR packs a repair ([repairFiles]) fetches from. */
  fun repairListed(indexJson: String): Boolean = ppocrPackIds(indexJson).isNotEmpty()

  /** Ids of the catalog packs of the PP-OCR engine, detector and recognizers; empty when unreadable. */
  private fun ppocrPackIds(indexJson: String): List<String> {
    val packs =
      try {
        (Json.parseToJsonElement(indexJson) as? JsonObject)?.get("packs") as? JsonObject
      } catch (e: SerializationException) {
        null
      } ?: return emptyList()
    return packs.entries
      .filter { (_, pack) ->
        val fields = pack as? JsonObject
        fields?.string("feature") == OCR_FEATURE && fields.string("engine") == PPOCR_ENGINE
      }.map { it.key }
  }

  private const val OCR_FEATURE = "ocr"
  private const val PPOCR_ENGINE = "ppocr"

  /** One file entry of a catalog pack, with its role and priority. */
  internal class PackFile(
    val entry: CatalogFileEntry,
    val role: String?,
    val priority: Int,
  )

  /** The file entries of catalog pack [packId]; empty when the index is unreadable or lacks it. */
  internal fun packFiles(
    indexJson: String,
    packId: String,
  ): List<PackFile> {
    val files =
      try {
        val root = Json.parseToJsonElement(indexJson) as? JsonObject
        val pack = (root?.get("packs") as? JsonObject)?.get(packId) as? JsonObject
        pack?.get("files") as? JsonArray ?: return emptyList()
      } catch (e: SerializationException) {
        // An unreadable index lists no files, so the quality pack is neither offered nor loaded.
        return emptyList()
      }
    return files.mapNotNull { element ->
      val file = element as? JsonObject ?: return@mapNotNull null
      val name = file.string("name") ?: return@mapNotNull null
      val installPath = file.string("installPath") ?: return@mapNotNull null
      val url = file.string("url") ?: return@mapNotNull null
      val sizeBytes = (file["sizeBytes"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
      PackFile(
        entry = CatalogFileEntry(name = name, sizeBytes = sizeBytes, installPath = installPath, url = url),
        role = file.string("role"),
        priority = (file["priority"] as? JsonPrimitive)?.intOrNull ?: 0,
      )
    }
  }

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
