package dev.davidv.translator.library.text

import dev.davidv.translator.CatalogFileEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val detector =
      packFiles(indexJson, DETECTOR_PACK_ID)
        .filter { it.role == DETECTOR_ROLE }
        .sortedByDescending { it.priority }
        .map { File(baseDir, it.entry.installPath) }
        .firstOrNull(File::isFile)
        ?: return null
    return OcrModelPaths(
      detector = detector.absolutePath,
      recognizer = recognizer.first.absolutePath,
      keys = keys.first.absolutePath,
    )
  }

  private fun Pair<File, Long>.isComplete(): Boolean = first.isFile && first.length() == second

  private class PackFile(
    val entry: CatalogFileEntry,
    val role: String?,
    val priority: Int,
  )

  private fun packFiles(
    indexJson: String,
    packId: String,
  ): List<PackFile> {
    val pack = Json.parseToJsonElement(indexJson).jsonObject["packs"]?.jsonObject?.get(packId) as? JsonObject ?: return emptyList()
    val files = pack["files"]?.jsonArray ?: return emptyList()
    return files.mapNotNull { element ->
      val file = element as? JsonObject ?: return@mapNotNull null
      val name = file.string("name") ?: return@mapNotNull null
      val installPath = file.string("installPath") ?: return@mapNotNull null
      val url = file.string("url") ?: return@mapNotNull null
      val sizeBytes = file["sizeBytes"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
      PackFile(
        entry = CatalogFileEntry(name = name, sizeBytes = sizeBytes, installPath = installPath, url = url),
        role = file.string("role"),
        priority = file["priority"]?.jsonPrimitive?.intOrNull ?: 0,
      )
    }
  }

  private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
}
