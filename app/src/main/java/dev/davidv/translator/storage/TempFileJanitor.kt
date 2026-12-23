package dev.davidv.translator.storage

import java.io.File
import java.io.IOException

/**
 * Owns the app-private scratch directory [root] (`cacheDir/okumahane-tmp`). Callers create their
 * temporary files here with [newFile] and delete them when done; [sweep] removes whatever an
 * interrupted process left behind once it is older than [maxAgeMs]. Nothing outside [root] is
 * read or deleted: links that resolve outside it are neither followed nor removed.
 */
class TempFileJanitor(
  private val root: File,
  private val maxAgeMs: Long = 24 * 3_600_000L,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  /** Creates a new empty file directly under [root] with a unique name. */
  fun newFile(
    prefix: String,
    suffix: String,
  ): File {
    if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("cannot create temp directory")
    return File.createTempFile(prefix, suffix, root)
  }

  /** Deletes files under [root] last modified more than [maxAgeMs] ago; returns how many were deleted. */
  fun sweep(): Int {
    if (!root.isDirectory) return 0
    val rootPath = root.canonicalPath
    val cutoff = clock() - maxAgeMs
    return sweepDir(root, rootPath, cutoff)
  }

  private fun sweepDir(
    dir: File,
    rootPath: String,
    cutoff: Long,
  ): Int {
    var deleted = 0
    for (child in dir.listFiles().orEmpty()) {
      // A canonical path differing from the plain one means the entry is, or passes through, a link.
      val canonical = child.canonicalPath
      if (canonical != File(dir.canonicalPath, child.name).path || !canonical.startsWith(rootPath + File.separator)) continue
      if (child.isDirectory) {
        deleted += sweepDir(child, rootPath, cutoff)
        if (child.listFiles().isNullOrEmpty() && child.lastModified() < cutoff) child.delete()
      } else if (child.lastModified() < cutoff && child.delete()) {
        deleted++
      }
    }
    return deleted
  }
}
