package dev.davidv.translator.library.text

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.security.MessageDigest

/**
 * Identity of the translation model files on disk that serve one language pair, used to key
 * cached translations. Only the pair's own packs count: the direct pack when the catalog lists
 * one and it is installed, otherwise the two legs through English. Each file contributes its
 * install path, its size on disk and its modification time, so the identity changes when a pack
 * of the pair is reinstalled or replaced, and stays the same when the catalog index is refreshed
 * before the new files arrive or when an unrelated pack changes.
 */
object TranslationPackVersion {
  private const val PIVOT = "en"

  /** Returned when a pack of the pair is missing; such a pair is not translated. */
  const val NOT_INSTALLED = "not-installed"

  private class Pack(
    val id: String,
    val from: String,
    val to: String,
    val files: List<PackFile>,
  )

  private class PackFile(
    val installPath: String,
    val optional: Boolean,
  )

  fun of(
    indexJson: String,
    baseDir: File,
    from: String,
    to: String,
  ): String {
    val packs = translationPacks(indexJson)
    val direct = packs.firstOrNull { it.from == from && it.to == to }
    val route =
      if (direct != null && direct.installedIn(baseDir)) {
        listOf(direct)
      } else {
        val first = packs.firstOrNull { it.from == from && it.to == PIVOT }
        val second = packs.firstOrNull { it.from == PIVOT && it.to == to }
        if (from == PIVOT || to == PIVOT || first == null || second == null) return NOT_INSTALLED
        listOf(first, second)
      }
    if (route.any { !it.installedIn(baseDir) }) return NOT_INSTALLED
    val description =
      route.joinToString("\n") { pack ->
        val files =
          pack.files
            .map { it.installPath to File(baseDir, it.installPath) }
            .filter { it.second.isFile }
            .sortedBy { it.first }
        pack.id + "\n" + files.joinToString("\n") { (path, file) -> "$path:${file.length()}:${file.lastModified()}" }
      }
    return MessageDigest
      .getInstance("SHA-256")
      .digest(description.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
      .take(VERSION_LENGTH)
  }

  private fun Pack.installedIn(baseDir: File): Boolean {
    val required = files.filter { !it.optional }
    return files.isNotEmpty() && required.all { File(baseDir, it.installPath).isFile }
  }

  // The index is read again for every request; parsing it again is skipped while it is unchanged.
  @Volatile private var parsed: Pair<String, List<Pack>>? = null

  private fun translationPacks(indexJson: String): List<Pack> {
    parsed?.let { (json, packs) -> if (json == indexJson) return packs }
    return parse(indexJson).also { parsed = indexJson to it }
  }

  private fun parse(indexJson: String): List<Pack> {
    val packs =
      try {
        (Json.parseToJsonElement(indexJson) as? JsonObject)?.get("packs") as? JsonObject ?: return emptyList()
      } catch (e: SerializationException) {
        // An unreadable index lists no packs; the pair then counts as not installed.
        return emptyList()
      }
    return packs.mapNotNull { (id, element) ->
      val pack = element as? JsonObject ?: return@mapNotNull null
      if (pack.string("feature") != "translation") return@mapNotNull null
      val from = pack.string("from") ?: return@mapNotNull null
      val to = pack.string("to") ?: return@mapNotNull null
      val files =
        (pack["files"] as? JsonArray).orEmpty().mapNotNull { file ->
          val entry = file as? JsonObject ?: return@mapNotNull null
          val path = entry.string("installPath") ?: return@mapNotNull null
          PackFile(path, (entry["optional"] as? JsonPrimitive)?.booleanOrNull == true)
        }
      Pack(id, from, to, files)
    }
  }

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

  private const val VERSION_LENGTH = 16
}
