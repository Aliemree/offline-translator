/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.bindings.PackInstallation
import uniffi.translator.DownloadEncoding
import uniffi.translator.StageTarget
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlin.math.max

private const val TAG = "PackInstaller"

// The catalog session owns staging and commit; this only fetches bytes into the targets it hands out.
class PackInstaller(
  private val catalogRepository: CatalogRepository,
  digests: () -> PackDigests,
) {
  val downloader = PackDownloader(digests)

  // Plans can share files (every TTS voice depends on the espeak pack). Each file is fetched by
  // the first in-flight run that needs it; later runs wait for that run to finish and then find
  // it installed. Waits only ever point at earlier runs, so they can't form a cycle.
  private val fileOwners = mutableMapOf<String, Job>()

  init {
    catalogRepository.discardAbandonedInstalls()
  }

  suspend fun installPlan(
    plan: DownloadPlan,
    onProgress: (Long) -> Unit,
  ) {
    val installation = withContext(Dispatchers.IO) { catalogRepository.beginInstall(plan) }
    val done = Job()
    val earlierOwners =
      synchronized(fileOwners) {
        plan.tasks.associateWith { task ->
          val owner = fileOwners[task.installPath]
          if (owner == null) fileOwners[task.installPath] = done
          owner
        }
      }
    try {
      coroutineScope {
        earlierOwners
          .map { (task, owner) ->
            async {
              // join rather than await: the owner failing or being cancelled must not end this run;
              // install then fetches the file itself.
              owner?.join()
              install(task, installation, onProgress)
            }
          }.awaitAll()
      }
      withContext(Dispatchers.IO) { catalogRepository.commitInstall(installation) }
    } finally {
      synchronized(fileOwners) { fileOwners.values.removeAll { it === done } }
      done.complete()
      installation.close()
    }
  }

  // Reports deltas through onProgress, adding up to exactly task.sizeBytes once the task lands.
  private suspend fun install(
    task: DownloadTask,
    installation: PackInstallation,
    onProgress: (Long) -> Unit,
  ) {
    val expected = task.sizeBytes.toLong()
    if (catalogRepository.catalog.value.downloadTaskInstalled(task)) {
      Log.i(TAG, "Reusing installed ${task.packId}:${task.installPath}")
      onProgress(expected)
      return
    }
    val reported =
      when (val target = withContext(Dispatchers.IO) { installation.stageTarget(task) }) {
        is StageTarget.File ->
          downloader.download(task.url, File(target.path), target.encoding == DownloadEncoding.GZIP, expected, onProgress)
        is StageTarget.Zip -> {
          val archive = File(target.archivePath)
          val reported = downloader.download(task.url, archive, gunzip = false, expectedBytes = expected, onProgress = onProgress)
          try {
            unzip(archive, File(target.unpackDir))
          } catch (e: IOException) {
            throw PackArchiveException("Archive of ${task.packId}:${task.installPath} could not be unpacked", e)
          }
          reported
        }
      }
    withContext(Dispatchers.IO) { installation.markStaged(task) }
    onProgress(max(0L, expected - reported))
    Log.i(TAG, "Staged ${task.packId}:${task.installPath} from ${task.url}")
  }

  // With expectedBytes, progress deltas add up to exactly expectedBytes once the file lands.
  suspend fun downloadFile(
    url: String,
    target: File,
    expectedBytes: Long = 0L,
    onProgress: (Long) -> Unit = {},
  ) = downloader.downloadFile(url, target, expectedBytes, onProgress)

  // ZipInputStream takes entry names as given, so a name like ../x would land outside unpackDir.
  private suspend fun unzip(
    archive: File,
    unpackDir: File,
  ) = withContext(Dispatchers.IO) {
    val root = unpackDir.canonicalFile
    ZipInputStream(archive.inputStream().buffered()).use { input ->
      var entry = input.nextEntry
      while (entry != null) {
        ensureActive()
        val output = File(root, entry.name).canonicalFile
        if (!output.path.startsWith(root.path + File.separator)) {
          throw IOException("Zip entry ${entry.name} escapes $root")
        }
        if (entry.isDirectory) {
          ensureDirectory(output)
        } else {
          output.parentFile?.let(::ensureDirectory)
          output.outputStream().use { input.copyTo(it, COPY_BUFFER_BYTES) }
        }
        entry = input.nextEntry
      }
    }
  }
}
