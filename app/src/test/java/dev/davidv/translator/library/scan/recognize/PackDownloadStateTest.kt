package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.Language
import dev.davidv.translator.Script
import dev.davidv.translator.singleScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ScanRecognition.packDownload]: which download states the scan export screen shows. */
class PackDownloadStateTest {
  private fun lang(code: String) = Language(code, code, code, Script.LATIN, singleScript(Script.LATIN), code)

  private val turkishOcr = DownloadId.Ocr(lang("tr"), "ppocr")

  @Test
  fun failedQualityPackIsAFailure() {
    val failed = DownloadStatus.Failed("OCR quality pack could not be downloaded")
    val state = ScanRecognition.packDownload(mapOf(DownloadId.OcrQuality to failed))

    assertEquals(PackDownload(progress = null, failed = true, secureConnection = false), state)
  }

  @Test
  fun secureConnectionFailureIsReported() {
    val state = ScanRecognition.packDownload(mapOf(turkishOcr to DownloadStatus.Failed("failed", secureConnection = true)))

    assertTrue(state.failed)
    assertTrue(state.secureConnection)
  }

  @Test
  fun runningDownloadHidesAnOlderFailure() {
    val state =
      ScanRecognition.packDownload(
        mapOf(
          DownloadId.OcrQuality to DownloadStatus.Failed("failed"),
          turkishOcr to DownloadStatus.Running(done = 25, total = 100),
        ),
      )

    assertEquals(0.25f, state.progress)
    assertFalse(state.failed)
  }

  @Test
  fun downloadListRefreshCounts() {
    assertEquals(0f, ScanRecognition.packDownload(mapOf(DownloadId.Catalog to DownloadStatus.Queued)).progress)
    assertTrue(ScanRecognition.packDownload(mapOf(DownloadId.Catalog to DownloadStatus.Failed("index"))).failed)
  }

  @Test
  fun otherLanguagesAndPacksDoNotCount() {
    val state =
      ScanRecognition.packDownload(
        mapOf(
          DownloadId.Ocr(lang("ar"), "ppocr") to DownloadStatus.Failed("failed", secureConnection = true),
          DownloadId.Ocr(lang("de"), "ppocr") to DownloadStatus.Running(done = 1, total = 100),
          DownloadId.Ocr(lang("tr"), "tesseract") to DownloadStatus.Failed("failed"),
          DownloadId.Core(lang("tr")) to DownloadStatus.Failed("failed"),
        ),
      )

    assertEquals(PackDownload(), state)
  }
}
