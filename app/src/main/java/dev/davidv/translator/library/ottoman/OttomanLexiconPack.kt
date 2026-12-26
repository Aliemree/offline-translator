package dev.davidv.translator.library.ottoman

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** State of the Ottoman lexicon pack on the device. */
enum class LexiconState {
  /** Not on the device. */
  MISSING,

  /** On the device and every file matches its manifest. */
  INSTALLED,

  /** On the device, but a file is missing or does not match its manifest. */
  CORRUPT,

  /** On the device in a format this app cannot read. */
  UNSUPPORTED,
}

/** The lexicon pack's manifest names a format this app cannot read, or a file does not match it. */
class LexiconPackException(
  message: String,
  val state: LexiconState,
) : IOException(message)

/**
 * Checks and installs the Ottoman lexicon pack ([OttomanPacks.LEX_PACK_ID]). A pack is a zip of
 * `manifest.json` and the files it lists, each with its size and SHA-256; the zip itself is checked
 * against its pinned digest ([OttomanPacks.LEX_SHA256]) before it is unpacked.
 */
object OttomanLexiconPack {
  const val MANIFEST = "manifest.json"
  private const val FORMAT_MAJOR = "1"
  private const val MAX_MANIFEST_BYTES = 1L shl 20
  private const val BUFFER_BYTES = 64 * 1024

  /** Most bytes a pack may unpack to: the reader opens at most 15 MB per file and a few files. */
  private const val MAX_UNPACKED_BYTES = 64L shl 20

  /** The state of the pack in [dir]: [LexiconState.MISSING] when [dir] has no manifest. */
  fun state(dir: File): LexiconState {
    if (!File(dir, MANIFEST).isFile) return LexiconState.MISSING
    return try {
      verify(dir)
      LexiconState.INSTALLED
    } catch (e: LexiconPackException) {
      e.state
    } catch (e: IOException) {
      LexiconState.CORRUPT
    }
  }

  /**
   * The data version the manifest in [dir] names, without checking the pack's files; null when
   * there is no readable manifest or it names no version.
   */
  fun dataVersion(dir: File): String? {
    val file = File(dir, MANIFEST)
    if (!file.isFile || file.length() > MAX_MANIFEST_BYTES) return null
    return try {
      Json
        .parseToJsonElement(file.readText())
        .jsonObject["version"]
        ?.jsonPrimitive
        ?.contentOrNull
        ?.trim()
        ?.ifEmpty { null }
    } catch (e: IllegalArgumentException) {
      null
    } catch (e: IOException) {
      null
    }
  }

  /**
   * Checks the pack in [dir]: a manifest of format major [FORMAT_MAJOR] whose every listed file is
   * inside the pack and has its size and SHA-256.
   *
   * @throws LexiconPackException when it does not.
   */
  fun verify(dir: File) {
    try {
      verifyFiles(dir)
    } catch (e: IllegalArgumentException) {
      // A manifest field of the wrong JSON type (an object where a number belongs) is a damaged
      // pack, not a crash; kotlinx.serialization reports both as IllegalArgumentException.
      throw corrupt("manifest.json has a field of the wrong type")
    }
  }

  private fun verifyFiles(dir: File) {
    val manifestFile = File(dir, MANIFEST)
    if (!manifestFile.isFile || manifestFile.length() > MAX_MANIFEST_BYTES) throw corrupt("manifest.json is missing")
    val manifest =
      try {
        Json.parseToJsonElement(manifestFile.readText()).jsonObject
      } catch (e: IllegalArgumentException) {
        throw corrupt("manifest.json is not JSON")
      }
    val format = manifest["formatVersion"]?.jsonPrimitive?.contentOrNull ?: throw corrupt("manifest.json has no formatVersion")
    if (format.substringBefore('.') != FORMAT_MAJOR) {
      throw LexiconPackException("lexicon format $format is not supported", LexiconState.UNSUPPORTED)
    }
    val files = manifest["files"] as? JsonObject ?: throw corrupt("manifest.json has no file list")
    if (files.isEmpty()) throw corrupt("manifest.json lists no files")
    val root = dir.canonicalFile
    for ((name, entry) in files) {
      val file = File(root, name).canonicalFile
      if (!file.path.startsWith(root.path + File.separator)) throw corrupt("$name is outside the pack")
      val info = entry as? JsonObject ?: throw corrupt("$name has no entry")
      val size = info["size"]?.jsonPrimitive?.longOrNull ?: throw corrupt("$name has no size")
      val sha = info["sha256"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: throw corrupt("$name has no sha256")
      if (!file.isFile || file.length() != size || sha256(file) != sha) throw corrupt("$name does not match manifest.json")
    }
  }

  /**
   * Unpacks [zip] into [target], replacing what is there, after its manifest checks out in a
   * staging folder. The zip may hold the pack's files at its top or inside one folder, and may
   * unpack to at most [maxUnpackedBytes]. On any failure [target] is left as it was and the staging
   * folder is removed.
   */
  suspend fun install(
    zip: File,
    target: File,
    maxUnpackedBytes: Long = MAX_UNPACKED_BYTES,
  ) = withContext(Dispatchers.IO) {
    val staging = File(target.parentFile, "${target.name}.new")
    staging.deleteRecursively()
    try {
      unzip(zip, staging, maxUnpackedBytes)
      val root = packRoot(staging)
      verify(root)
      val old = File(target.parentFile, "${target.name}.old")
      old.deleteRecursively()
      if (target.exists() && !target.renameTo(old)) throw IOException("$target could not be moved aside")
      if (!root.renameTo(target)) {
        old.renameTo(target)
        throw IOException("$root could not be moved into place")
      }
      old.deleteRecursively()
    } finally {
      staging.deleteRecursively()
    }
  }

  /**
   * The folder of an unpacked pack that holds its manifest: [dir] itself, or the one folder the zip
   * put everything in (the release zip keeps the pack folder `ota_lex_v1/`).
   */
  private fun packRoot(dir: File): File {
    if (File(dir, MANIFEST).isFile) return dir
    val children = dir.listFiles().orEmpty()
    val only = children.singleOrNull()
    if (only != null && only.isDirectory && File(only, MANIFEST).isFile) return only
    throw corrupt("manifest.json is missing")
  }

  private suspend fun unzip(
    archive: File,
    dir: File,
    maxBytes: Long,
  ) = withContext(Dispatchers.IO) {
    if (!dir.mkdirs() && !dir.isDirectory) throw IOException("$dir could not be created")
    val root = dir.canonicalFile
    var total = 0L
    val buffer = ByteArray(BUFFER_BYTES)
    ZipInputStream(archive.inputStream().buffered()).use { input ->
      var entry = input.nextEntry
      while (entry != null) {
        ensureActive()
        val output = File(root, entry.name).canonicalFile
        if (!output.path.startsWith(root.path + File.separator)) throw corrupt("zip entry ${entry.name} escapes the pack")
        if (entry.isDirectory) {
          output.mkdirs()
        } else {
          output.parentFile?.mkdirs()
          output.outputStream().use { out ->
            while (true) {
              val read = input.read(buffer)
              if (read < 0) break
              total += read
              if (total > maxBytes) throw corrupt("the pack unpacks to more than $maxBytes bytes")
              out.write(buffer, 0, read)
            }
          }
        }
        entry = input.nextEntry
      }
    }
  }

  /** Lower-case hex SHA-256 of [file]. */
  internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(BUFFER_BYTES)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private fun corrupt(reason: String) = LexiconPackException(reason, LexiconState.CORRUPT)
}
