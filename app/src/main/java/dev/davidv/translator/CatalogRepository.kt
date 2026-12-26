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

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import uniffi.bindings.CatalogHandle
import uniffi.bindings.MigrationJobRecord
import uniffi.bindings.PackInstallation
import java.io.File
import java.util.concurrent.atomic.AtomicLong

private const val BUNDLED_INDEX_ASSET = "index_v7.json"

private const val MIN_CATALOG_FORMAT_VERSION = 6

private class CatalogHeader(
  val formatVersion: Int,
  val generatedAt: Long,
)

private fun catalogHeader(json: String): CatalogHeader? =
  try {
    val root = Json.parseToJsonElement(json).jsonObject
    val formatVersion = root["formatVersion"]?.jsonPrimitive?.intOrNull
    val generatedAt = root["generatedAt"]?.jsonPrimitive?.longOrNull
    if (formatVersion == null || generatedAt == null || formatVersion < MIN_CATALOG_FORMAT_VERSION) {
      null
    } else {
      CatalogHeader(formatVersion, generatedAt)
    }
  } catch (e: IllegalArgumentException) {
    // SerializationException and a non-object root both derive from IllegalArgumentException.
    null
  }

/**
 * The index the native session selects from [bundledJson] and [diskJson]: the downloaded copy
 * when it is valid and at least as new as the bundled one, else the bundled copy. A copy is valid
 * when its header parses and `formatVersion >= 6`. Never throws; with both copies invalid the
 * bundled one is returned, whose pack lookups then find nothing.
 */
internal fun selectCatalogJson(
  bundledJson: String,
  diskJson: String?,
): String {
  val disk = diskJson?.let(::catalogHeader) ?: return bundledJson
  val bundled = catalogHeader(bundledJson) ?: return diskJson
  return if (disk.generatedAt >= bundled.generatedAt) diskJson else bundledJson
}

private class CatalogIndex(
  val bundledJson: String,
  val diskJson: String?,
  val baseDir: String,
)

// The one session per process. Every install-state change goes through here so the published
// catalog always follows it; the session's warm engines live as long as the process does.
class CatalogRepository private constructor(
  private val context: Context,
  private val filePathManager: FilePathManager,
  private val handle: CatalogHandle,
) {
  // Serializes change+publish so a slower concurrent refresh can't publish rows older than
  // the ones already out.
  private val lock = Any()
  private val published = MutableStateFlow(LanguageCatalog.of(handle))
  val catalog: StateFlow<LanguageCatalog> = published.asStateFlow()

  private val revisionCounter = AtomicLong()

  /**
   * Changes whenever the catalog is published or pack files change outside a catalog install
   * ([markFilesChanged]); values derived from the index or from installed files are cached
   * against it.
   */
  val revision: Long get() = revisionCounter.get()

  private val indexCache =
    CatalogIndexCache(
      readBundled = { context.assets.open(BUNDLED_INDEX_ASSET).bufferedReader().use { it.readText() } },
      diskFile = { filePathManager.getCatalogFile() },
      select = ::selectCatalogJson,
      readDisk = ::readDiskIndex,
    )

  companion object {
    /**
     * Opens the catalog session. Superseded files are not removed here, so opening at start-up
     * reads only the index; [deleteSupersededFiles] removes them off the main thread.
     */
    fun open(
      context: Context,
      filePathManager: FilePathManager,
    ): CatalogRepository {
      val index = loadIndex(context, filePathManager)
      val handle = CatalogHandle.open(index.bundledJson, index.diskJson, index.baseDir)
      return CatalogRepository(context, filePathManager, handle)
    }

    private fun readIndex(
      context: Context,
      filePathManager: FilePathManager,
    ): CatalogIndex {
      deleteSuperseded(filePathManager)
      return loadIndex(context, filePathManager)
    }

    private fun deleteSuperseded(filePathManager: FilePathManager) {
      val baseDir = filePathManager.currentBaseDir()
      // Older catalog formats served under earlier filenames stay served for old
      // app versions, but their on-disk copies are stale once this build moves to
      // a newer one. Delete every superseded index_v*.json, keeping only the one
      // this build reads.
      val currentCatalogName = filePathManager.getCatalogFile().name
      baseDir
        .listFiles { file -> file.name.matches(Regex("index_v\\d+\\.json")) && file.name != currentCatalogName }
        ?.forEach { it.delete() }
      // The kokoro ONNX engine is gone (dropped from v5, unloadable under MNN). Its
      // 92 MB core blob is no longer in any pack, so reclaim it directly here.
      File(baseDir, "bin/kokoro/kokoro-v1.0.int8.onnx").delete()
    }

    private fun loadIndex(
      context: Context,
      filePathManager: FilePathManager,
    ): CatalogIndex {
      val baseDir = filePathManager.currentBaseDir()
      val bundledJson = context.assets.open(BUNDLED_INDEX_ASSET).bufferedReader().use { it.readText() }
      val diskJson = readDiskIndex(filePathManager.getCatalogFile())
      return CatalogIndex(bundledJson, diskJson, baseDir.absolutePath)
    }

    private fun readDiskIndex(file: File): String? =
      try {
        file.takeIf(File::exists)?.readText()
      } catch (e: Exception) {
        Log.w("CatalogRepository", "Error reading cached catalog index", e)
        null
      }
  }

  /** Removes index copies of older formats and engine files no pack uses any more; touches the disk. */
  fun deleteSupersededFiles() = deleteSuperseded(filePathManager)

  fun reloadIndex() =
    publishAfter {
      val index = readIndex(context, filePathManager)
      handle.replaceCatalog(index.bundledJson, index.diskJson, index.baseDir)
    }

  fun refresh() = publishAfter { handle.refresh() }

  /**
   * The catalog index the session reads, chosen from the bundled and downloaded copies by
   * [selectCatalogJson]. It is read and parsed again only after the downloaded copy or the
   * [revision] changed.
   */
  fun currentIndexJson(): String = indexCache.json(revision)

  /** Pack files were written or removed without a catalog install, such as the OCR quality pack. */
  fun markFilesChanged() {
    revisionCounter.incrementAndGet()
  }

  fun setInferenceThreads(threads: InferenceThreads) =
    handle.setInferenceThreads(
      when (threads) {
        InferenceThreads.Auto -> null
        is InferenceThreads.Fixed -> threads.threads.toUInt()
      },
    )

  fun applyDeletePlan(plan: DeletePlan) = publishAfter { handle.applyDeletePlan(plan) }

  fun discardAbandonedInstalls() = handle.discardAbandonedInstalls()

  fun beginInstall(plan: DownloadPlan): PackInstallation = handle.beginInstall(plan)

  fun commitInstall(installation: PackInstallation) = publishAfter { handle.commitInstall(installation) }

  fun discardMigration(jobs: List<MigrationJobRecord>) = publishAfter { handle.discardMigration(jobs) }

  private inline fun publishAfter(change: () -> Unit) {
    synchronized(lock) {
      change()
      revisionCounter.incrementAndGet()
      published.value = LanguageCatalog.of(handle)
    }
  }
}
