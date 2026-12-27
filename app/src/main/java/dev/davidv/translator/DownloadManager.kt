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
import dev.davidv.translator.adblock.AdblockManager
import dev.davidv.translator.errors.UserError
import dev.davidv.translator.errors.downloadFailureText
import dev.davidv.translator.library.narration.ExtraVoices
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.scan.lexicon.TurkishWordListPack
import dev.davidv.translator.library.text.OcrQualityPack
import dev.davidv.translator.storage.canDownload
import dev.davidv.translator.storage.requireDownloadSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.security.cert.CertificateException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

private const val TAG = "DownloadManager"

/** Where pack downloads are queued and their state is followed. */
interface DownloadQueue {
  val state: StateFlow<Map<DownloadId, DownloadStatus>>

  fun enqueue(request: DownloadRequest)
}

/**
 * Runs pack downloads and publishes their state. [wordListUrl], [wordListBytes] and
 * [wordListDigests] name the Turkish word list's source; they default to the release file checked
 * against the app's digest table, and tests point them at a local copy. A pack download starts
 * only when [usableSpace] of the pack directory passes [canDownload]; otherwise it fails at once
 * with the full-disk message.
 */
class DownloadManager(
  private val context: Context,
  private val scope: CoroutineScope,
  private val catalogRepository: CatalogRepository,
  private val filePathManager: FilePathManager,
  private val settingsManager: SettingsManager,
  private val adblockManager: AdblockManager,
  private val wordListUrl: String = TurkishWordListPack.URL,
  private val wordListBytes: Long = TurkishWordListPack.SIZE_BYTES,
  private val usableSpace: (File) -> Long = { it.usableSpace },
  wordListDigests: (() -> PackDigests)? = null,
) : DownloadQueue {
  private val installer = PackInstaller(catalogRepository) { PackDigests.load(context.assets) }
  private val wordListDownloader = wordListDigests?.let { PackDownloader(it) } ?: installer.downloader

  // Guards runs and every state write. A run may only touch its id while it is still the Job
  // registered there, so a cancelled or superseded run can neither publish nor remove a newer one.
  private val lock = Any()
  private val runs = mutableMapOf<DownloadId, Job>()
  private val published = MutableStateFlow<Map<DownloadId, DownloadStatus>>(emptyMap())
  override val state: StateFlow<Map<DownloadId, DownloadStatus>> = published.asStateFlow()

  private val failures = MutableSharedFlow<String>()
  val errors: SharedFlow<String> = failures.asSharedFlow()

  // Voices of one language share engine files, so their packs install one at a time; the
  // waiting ones stay Queued.
  private val ttsLanguageLocks = ConcurrentHashMap<String, Mutex>()

  override fun enqueue(request: DownloadRequest) {
    synchronized(lock) {
      if (request.id in runs) return
      val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) { execute(request) }
      runs[request.id] = job
      published.value += request.id to DownloadStatus.Queued
      job.start()
    }
  }

  fun cancel(id: DownloadId) {
    synchronized(lock) {
      runs.remove(id)?.cancel()
      published.value -= id
    }
    Log.i(TAG, "Cancelled $id")
  }

  private suspend fun execute(request: DownloadRequest) {
    val run = currentCoroutineContext().job
    try {
      when (request) {
        is DownloadRequest.Tts ->
          ttsLanguageLocks.getOrPut(request.language.code) { Mutex() }.withLock { install(request, run) }
        DownloadRequest.Catalog -> fetchCatalog(run)
        DownloadRequest.OcrQuality -> installOcrQuality(run)
        DownloadRequest.OcrRepair -> repairOcr(run)
        DownloadRequest.WordList -> installWordList(run)
        DownloadRequest.OttomanOcr -> installOttomanOcr(run)
        DownloadRequest.OttomanRecognizer -> installOttomanRecognizer(run)
        is DownloadRequest.ExtraVoice -> installExtraVoice(request.packId, run)
        else -> install(request, run)
      }
      Log.i(TAG, "Completed ${request.id}")
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "Failed ${request.id}", e)
      // The text names what failed and the fix for the cause; the exception stays in the log.
      // The language list is not a pack, so a local failure says the file was not read.
      val local = if (request == DownloadRequest.Catalog) UserError.DOWNLOAD_NOT_READ else UserError.DOWNLOAD_NOT_INSTALLED
      fail(request.id, run, downloadFailureText(context, failedDownloadName(request), e, local), isSecureConnectionFailure(e))
    } finally {
      synchronized(lock) {
        if (runs[request.id] === run) {
          runs.remove(request.id)
          published.value -= request.id
        }
      }
    }
  }

  private suspend fun install(
    request: DownloadRequest,
    run: Job,
  ) {
    val plan = planFor(request, catalogRepository.catalog.value) ?: error("Catalog has nothing to download for $request")
    requireSpaceFor(plan.totalSize.toLong())
    publish(request.id, run, DownloadStatus.Running(0, plan.totalSize.toLong()))
    installer.installPlan(plan) { bytes -> addProgress(request.id, run, bytes) }
    when (request) {
      is DownloadRequest.Support ->
        when (request.kind) {
          SupportKind.ADBLOCK -> adblockManager.reload()
        }
      else -> Unit
    }
  }

  private fun planFor(
    request: DownloadRequest,
    catalog: LanguageCatalog,
  ): DownloadPlan? =
    when (request) {
      is DownloadRequest.Core -> catalog.planDownload(request.language.code, Feature.CORE)
      is DownloadRequest.Dictionary -> catalog.planDownload(request.language.code, Feature.DICTIONARY)
      is DownloadRequest.Tts -> catalog.planDownload(request.language.code, Feature.TTS, request.packId)
      is DownloadRequest.OcrUpgrade -> catalog.planOcrEngineUpgrades(request.languages.map { it.code }, request.engine)
      is DownloadRequest.Ocr -> catalog.planOcrEngineDownload(request.language.code, request.engine)
      is DownloadRequest.TranslationUpgrade -> catalog.planTranslationUpgrades(request.languages.map { it.code })
      is DownloadRequest.TtsUpgrade -> catalog.planTtsUpgrades(request.languages.map { it.code })
      is DownloadRequest.Support -> catalog.planSupportDownloadByKind(request.kind.wire)
      DownloadRequest.Repair -> catalog.planRepair()
      DownloadRequest.Catalog -> error("The catalog index is fetched, not planned")
      DownloadRequest.OcrQuality -> error("The OCR quality pack is fetched, not planned")
      DownloadRequest.OcrRepair -> error("The OCR repair fetches files, it is not planned")
      DownloadRequest.WordList -> error("The word list is fetched, not planned")
      DownloadRequest.OttomanOcr -> error("The Ottoman OCR files are fetched, not planned")
      DownloadRequest.OttomanRecognizer -> error("The Ottoman recognizer pack is fetched, not planned")
      is DownloadRequest.ExtraVoice -> error("An extra voice pack is fetched, not planned")
    }

  // The files come from the catalog entry but are not part of any install plan, so each is
  // checked against its catalog size here; a short or oversized file is deleted so the OCR
  // engine never loads it.
  private suspend fun installOcrQuality(run: Job) {
    val files = OcrQualityPack.files(catalogRepository.currentIndexJson())
    if (files.isEmpty()) error("Catalog lists no OCR quality pack files")
    val baseDir = File(catalogRepository.catalog.value.baseDir)
    installCatalogFiles(DownloadId.OcrQuality, run, files, baseDir)
    Log.i(TAG, "Installed OCR quality pack into $baseDir")
  }

  // Every OCR file on disk is written again over the installed copy, whatever its size: a file at
  // its catalog size can still be damaged, and an install plan would list only missing files.
  private suspend fun repairOcr(run: Job) {
    val baseDir = File(catalogRepository.catalog.value.baseDir)
    val files = OcrQualityPack.repairFiles(catalogRepository.currentIndexJson(), baseDir)
    if (files.isEmpty()) error("Catalog lists no OCR files")
    installCatalogFiles(DownloadId.OcrRepair, run, files, baseDir)
    Log.i(TAG, "Fetched ${files.size} OCR files again into $baseDir")
  }

  // The Arabic recognizer, its keys and the detector the Ottoman strip path was measured with;
  // files already on disk at their catalog size are not fetched again.
  private suspend fun installOttomanOcr(run: Job) {
    val baseDir = File(catalogRepository.catalog.value.baseDir)
    val indexJson = catalogRepository.currentIndexJson()
    if (OcrQualityPack.packFiles(indexJson, OttomanPacks.CATALOG_ARABIC_PACK_ID).isEmpty()) error("Catalog lists no Arabic OCR files")
    installCatalogFiles(DownloadId.OttomanOcr, run, OttomanPacks.catalogArabicDownloads(indexJson, baseDir), baseDir)
    Log.i(TAG, "Installed Ottoman OCR files into $baseDir")
  }

  private suspend fun installCatalogFiles(
    id: DownloadId,
    run: Job,
    files: List<CatalogFileEntry>,
    baseDir: File,
  ) {
    requireSpaceFor(files.sumOf { it.sizeBytes })
    publish(id, run, DownloadStatus.Running(0, files.sumOf { it.sizeBytes }))
    try {
      for (file in files) {
        val target = File(baseDir, file.installPath)
        installer.downloadFile(file.url, target, file.sizeBytes) { bytes -> addProgress(id, run, bytes) }
        if (target.length() != file.sizeBytes) {
          val actual = target.length()
          target.delete()
          throw IOException("${file.name} is $actual bytes, catalog says ${file.sizeBytes}")
        }
      }
    } finally {
      // Files were written or removed either way; lookups cached against the catalog revision
      // see them on their next call.
      catalogRepository.markFilesChanged()
    }
  }

  // The list is not in the catalog; its URL, size and digest are fixed in the app, so the digest
  // table check of the downloader is what lets it be installed.
  private suspend fun installWordList(run: Job) {
    requireSpaceFor(wordListBytes)
    publish(DownloadId.WordList, run, DownloadStatus.Running(0, wordListBytes))
    val baseDir = File(catalogRepository.catalog.value.baseDir)
    TurkishWordListPack.download(
      downloader = wordListDownloader,
      baseDir = baseDir,
      onProgress = { bytes -> addProgress(DownloadId.WordList, run, bytes) },
      url = wordListUrl,
      sizeBytes = wordListBytes,
    )
    Log.i(TAG, "Installed the Turkish word list")
  }

  // The Kraken pack is not in the catalog; the downloader checks its zip against the digest table
  // and the install checks every unpacked file against the pack's manifest. The zip and the
  // unpacked folder are on disk together for a moment, so twice the zip's size must be free.
  private suspend fun installOttomanRecognizer(run: Job) {
    requireSpaceFor(2 * OttomanPacks.KRAKEN_SIZE_BYTES)
    publish(DownloadId.OttomanRecognizer, run, DownloadStatus.Running(0, OttomanPacks.KRAKEN_SIZE_BYTES))
    OttomanPacks.downloadKraken(
      download = installer.downloader::downloadFile,
      baseDir = context.filesDir,
      onProgress = { bytes -> addProgress(DownloadId.OttomanRecognizer, run, bytes) },
    )
    Log.i(TAG, "Installed the Ottoman recognizer pack")
  }

  // An extra voice pack is not in the catalog; like the Kraken pack its zip is checked against the
  // digest table and every unpacked file against the pack's manifest, and the zip and the
  // unpacked folder are on disk together for a moment.
  private suspend fun installExtraVoice(
    packId: String,
    run: Job,
  ) {
    val voice = ExtraVoices.byPack(packId) ?: error("No extra voice $packId")
    val id = DownloadId.ExtraVoice(packId)
    requireSpaceFor(2 * voice.sizeBytes)
    publish(id, run, DownloadStatus.Running(0, voice.sizeBytes))
    ExtraVoices.download(
      voice = voice,
      download = installer.downloader::downloadFile,
      baseDir = context.filesDir,
      onProgress = { bytes -> addProgress(id, run, bytes) },
    )
    Log.i(TAG, "Installed the ${voice.displayName} voice pack")
  }

  private suspend fun fetchCatalog(run: Job) {
    publish(DownloadId.Catalog, run, DownloadStatus.Running(0, 0))
    val url = settingsManager.settings.value.catalogIndexUrl
    installer.downloadFile(url, filePathManager.getCatalogFile())
    Log.i(TAG, "Downloaded catalog from $url")
    catalogRepository.reloadIndex()
  }

  /**
   * Refuses a download of [bytes] that would leave less than the [canDownload] margin free, or
   * whose folder cannot be made or written ([requireDownloadSpace]). Only the lack of space reads
   * as the full-disk error.
   */
  private fun requireSpaceFor(bytes: Long) = requireDownloadSpace(File(catalogRepository.catalog.value.baseDir), bytes, usableSpace)

  private fun failedDownloadName(request: DownloadRequest): String =
    when (request) {
      is DownloadRequest.Core -> context.getString(R.string.download_failed_translation, request.language.localizedName())
      is DownloadRequest.Dictionary -> context.getString(R.string.download_failed_dictionary, request.language.localizedName())
      is DownloadRequest.Tts -> context.getString(R.string.download_failed_tts, request.language.localizedName())
      is DownloadRequest.OcrUpgrade -> context.getString(R.string.download_failed_ocr_batch)
      is DownloadRequest.Ocr -> context.getString(R.string.download_failed_ocr, request.language.localizedName())
      is DownloadRequest.TranslationUpgrade -> context.getString(R.string.download_failed_translation_batch)
      is DownloadRequest.TtsUpgrade -> context.getString(R.string.download_failed_tts_batch)
      is DownloadRequest.Support ->
        when (request.kind) {
          SupportKind.ADBLOCK -> context.getString(R.string.download_failed_adblock)
        }
      DownloadRequest.Repair -> context.getString(R.string.download_failed_repair)
      DownloadRequest.OcrQuality ->
        context.getString(R.string.download_failed_core, context.getString(R.string.download_ocr_quality_pack))
      DownloadRequest.OcrRepair ->
        catalogRepository.catalog.value
          .languageByCode("tr")
          ?.let { context.getString(R.string.download_failed_ocr, it.localizedName()) }
          ?: context.getString(R.string.download_failed_core, context.getString(R.string.download_ocr_quality_pack))
      DownloadRequest.WordList ->
        context.getString(R.string.download_failed_core, context.getString(R.string.wordlist_title))
      DownloadRequest.OttomanOcr -> context.getString(R.string.download_failed_ocr, context.getString(R.string.language_ottoman))
      DownloadRequest.OttomanRecognizer ->
        context.getString(R.string.download_failed_core, context.getString(R.string.settings_ota_pack_recognizer))
      is DownloadRequest.ExtraVoice ->
        context.getString(
          R.string.download_failed_core,
          context.getString(R.string.download_extra_voice, ExtraVoices.byPack(request.packId)?.displayName ?: request.packId),
        )
      DownloadRequest.Catalog -> context.getString(R.string.download_failed_catalog)
    }

  private fun publish(
    id: DownloadId,
    run: Job,
    status: DownloadStatus,
  ) {
    synchronized(lock) {
      if (runs[id] !== run) return
      published.value += id to status
    }
  }

  private fun addProgress(
    id: DownloadId,
    run: Job,
    bytes: Long,
  ) {
    synchronized(lock) {
      if (runs[id] !== run) return
      val running = published.value.getValue(id) as DownloadStatus.Running
      published.value += id to running.copy(done = running.done + bytes)
    }
  }

  private suspend fun fail(
    id: DownloadId,
    run: Job,
    message: String,
    secureConnection: Boolean,
  ) {
    synchronized(lock) {
      if (runs[id] !== run) return
      runs.remove(id)
      published.value += id to DownloadStatus.Failed(message, secureConnection)
    }
    failures.emit(message)
  }
}

/**
 * True when [error] or one of its causes says the secure connection could not be set up: a
 * failed TLS handshake, an unverified peer or a rejected certificate. A connection that drops
 * after the handshake is a network failure and gives false.
 */
internal fun isSecureConnectionFailure(error: Throwable): Boolean =
  generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }
    .take(MAX_CAUSE_DEPTH)
    .any { it is SSLHandshakeException || it is SSLPeerUnverifiedException || it is CertificateException }

private const val MAX_CAUSE_DEPTH = 8
