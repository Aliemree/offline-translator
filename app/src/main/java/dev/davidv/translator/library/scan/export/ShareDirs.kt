package dev.davidv.translator.library.scan.export

import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Directories for files handed to other apps. Each share gets a directory of its own, because a
 * receiving app (mail, messaging) may read the file long after the share sheet closed: a later
 * share must not delete it. Directories older than [MAX_AGE_MS] are removed when a new one is
 * made. Without a later share a copy stays until the app's start-up sweep of its scratch
 * directory ([dev.davidv.translator.storage.TempFileJanitor], files older than 24 hours) or until
 * the system clears the app's cache.
 */
internal object ShareDirs {
  /** How long a shared file stays readable for the app it was sent to. */
  const val MAX_AGE_MS = 60 * 60 * 1000L

  /** Removes the share directories under [root] older than [MAX_AGE_MS] and returns a new empty one. */
  fun fresh(
    root: File,
    now: Long = System.currentTimeMillis(),
  ): File {
    root.listFiles().orEmpty().forEach { entry ->
      if (now - entry.lastModified() > MAX_AGE_MS) entry.deleteRecursively()
    }
    val dir = File(root, UUID.randomUUID().toString())
    if (!dir.mkdirs()) throw IOException("cannot create share directory")
    return dir
  }
}
