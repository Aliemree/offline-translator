package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadQueue
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.library.memory.EngineMemoryGovernor
import dev.davidv.translator.library.memory.EngineReleaser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [ScanRecognition.repair] with a fake download queue: a repair queues the forced reinstall of the
 * installed OCR files ([DownloadRequest.OcrRepair]), never a plan of missing files only, which is
 * empty while every file is on disk, and its progress counts on the export screen.
 */
class ScanRecognitionRepairTest {
  private class FakeQueue : DownloadQueue {
    val queued = mutableListOf<DownloadRequest>()
    override val state = MutableStateFlow<Map<DownloadId, DownloadStatus>>(emptyMap())

    override fun enqueue(request: DownloadRequest) {
      queued += request
      state.value += request.id to DownloadStatus.Queued
    }
  }

  private object NoRelease : EngineReleaser {
    override fun releaseOcr() = Unit

    override fun releaseSpeech() = Unit

    override fun releaseTranslationLanguage(languageCode: String) = Unit

    override fun releaseAllTranslationModels() = Unit
  }

  /** The catalog bundled with the app, read from the module or the repository root. */
  private val indexJson: String =
    listOf("src/main/assets/index_v7.json", "app/src/main/assets/index_v7.json")
      .map(::File)
      .first(File::isFile)
      .readText()

  private fun recognition(
    queue: FakeQueue,
    index: String = indexJson,
  ) = ScanRecognition(
    // A repair needs neither the catalog's install plans nor the loaded models.
    catalog = { error("a repair does not plan through the catalog") },
    models = { null },
    indexJson = { index },
    downloads = queue,
    governor = governor(),
  )

  private fun governor(): EngineMemoryGovernor {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    return EngineMemoryGovernor(NoRelease, scope, Long.MAX_VALUE, { 0L }, log = { _, _ -> })
  }

  @Test
  fun repairReinstallsTheInstalledOcrFilesInsteadOfPlanningMissingOnes() {
    val queue = FakeQueue()

    assertTrue(recognition(queue).repair())

    assertEquals(listOf<DownloadRequest>(DownloadRequest.OcrRepair), queue.queued)
    assertTrue(queue.queued.none { it is DownloadRequest.Ocr })
  }

  @Test
  fun repairProgressShowsOnTheExportScreen() {
    val queue = FakeQueue()
    val packs = recognition(queue)

    packs.repair()
    queue.state.value = mapOf(DownloadId.OcrRepair to DownloadStatus.Running(done = 50, total = 100))

    assertEquals(0.5f, runBlocking { packs.downloading.first() }.progress)
    queue.state.value = mapOf(DownloadId.OcrRepair to DownloadStatus.Failed("failed"))
    assertTrue(runBlocking { packs.downloading.first() }.failed)
  }

  @Test
  fun repairWithoutOcrPacksInTheListFetchesTheListAgain() {
    val queue = FakeQueue()

    assertFalse(recognition(queue, index = """{"packs":{}}""").repair())

    assertEquals(listOf<DownloadRequest>(DownloadRequest.Catalog), queue.queued)
  }
}
