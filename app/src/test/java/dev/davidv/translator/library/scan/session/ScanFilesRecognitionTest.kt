package dev.davidv.translator.library.scan.session

import dev.davidv.translator.library.data.ScanPageEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanFilesRecognitionTest {
  private fun page(
    recognitionName: String?,
    status: RecognitionStatus,
    processedVersion: Int = 2,
  ) = ScanPageEntity(
    id = "p0",
    sessionId = "s",
    position = 0,
    originalName = "orig_p0.jpg",
    quadJson = null,
    quadSource = null,
    rotation = 0,
    colorMode = "COLOR",
    filterJson = "{}",
    processedName = "proc_p0_v$processedVersion.jpg",
    processedVersion = processedVersion,
    recognitionName = recognitionName,
    recognitionStatus = status.name,
    reviewState = ReviewState.NOT_REVIEWED.name,
    pdfMode = null,
  )

  @Test
  fun onlyFinishedWordsOfTheCurrentImageCount() {
    assertTrue(ScanFiles.hasCurrentRecognition(page(ScanFiles.recognitionName("p0", 2), RecognitionStatus.DONE)))
    // Words read from an earlier image of the page are not the page's words.
    assertFalse(ScanFiles.hasCurrentRecognition(page(ScanFiles.recognitionName("p0", 1), RecognitionStatus.DONE)))
    assertFalse(ScanFiles.hasCurrentRecognition(page(ScanFiles.recognitionName("p0", 2), RecognitionStatus.FAILED)))
    assertFalse(ScanFiles.hasCurrentRecognition(page(null, RecognitionStatus.DONE)))
  }
}
