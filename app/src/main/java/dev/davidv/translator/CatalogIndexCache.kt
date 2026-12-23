package dev.davidv.translator

import java.io.File

/**
 * The catalog index the session reads, chosen by [select] from the bundled copy and the
 * downloaded copy at [diskFile]. The bundled copy is read once; the downloaded copy is read, and
 * the choice made again, only when the file's existence, length or modification time or the
 * catalog revision passed to [json] changes. Every other call returns the same string instance,
 * so callers that key their own caches on it compare by identity first.
 */
internal class CatalogIndexCache(
  private val readBundled: () -> String,
  private val diskFile: () -> File,
  private val select: (bundledJson: String, diskJson: String?) -> String,
  private val readDisk: (File) -> String? = { file -> file.takeIf(File::exists)?.readText() },
) {
  private data class Key(
    val revision: Long,
    val path: String,
    val exists: Boolean,
    val length: Long,
    val lastModified: Long,
  )

  private val lock = Any()
  private var bundled: String? = null
  private var key: Key? = null
  private var selected: String? = null

  fun json(revision: Long): String {
    val file = diskFile()
    val exists = file.exists()
    val current = Key(revision, file.path, exists, if (exists) file.length() else 0L, if (exists) file.lastModified() else 0L)
    synchronized(lock) {
      val cached = selected
      if (cached != null && key == current) return cached
      val bundledJson = bundled ?: readBundled().also { bundled = it }
      val json = select(bundledJson, readDisk(file))
      key = current
      selected = json
      return json
    }
  }
}
