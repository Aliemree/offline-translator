package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OcrQualityPackTest {
  @get:Rule
  val tmp = TemporaryFolder()

  /** The catalog bundled with the app, read from the module or the repository root. */
  private val indexJson: String =
    listOf("src/main/assets/index_v7.json", "app/src/main/assets/index_v7.json")
      .map(::File)
      .first(File::isFile)
      .readText()

  private fun writeFile(
    base: File,
    installPath: String,
    bytes: Int,
  ): File =
    File(base, installPath).apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(bytes))
    }

  private fun installRecognizerAndKeys(base: File) {
    for (file in OcrQualityPack.files(indexJson)) {
      writeFile(base, file.installPath, file.sizeBytes.toInt())
    }
  }

  @Test
  fun filesListsV5RecognizerAndKeys() {
    val files = OcrQualityPack.files(indexJson)

    assertEquals(
      listOf(OcrQualityPack.RECOGNIZER_NAME, OcrQualityPack.KEYS_NAME),
      files.map { it.name },
    )
    for (file in files) {
      assertEquals("https://offline-translator.davidv.dev/ocr/1/PP-OCRv5/${file.name}", file.url)
      assertEquals("ppocr/PP-OCRv5/${file.name}", file.installPath)
      assertTrue(file.sizeBytes > 0)
    }
  }

  @Test
  fun modelsNullWhenRecognizerMissing() {
    val base = tmp.newFolder()
    writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 4)
    val keys = OcrQualityPack.files(indexJson).single { it.name == OcrQualityPack.KEYS_NAME }
    writeFile(base, keys.installPath, keys.sizeBytes.toInt())

    assertNull(OcrQualityPack.models(indexJson, base))
  }

  @Test
  fun modelsPickHighestPriorityDetectorPresent() {
    val base = tmp.newFolder()
    installRecognizerAndKeys(base)
    val v5Detector = writeFile(base, "ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn", 4)

    assertEquals(v5Detector.absolutePath, OcrQualityPack.models(indexJson, base)?.detector)

    val v6TinyDetector = writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 4)
    val models = OcrQualityPack.models(indexJson, base)

    assertNotNull(models)
    assertEquals(v6TinyDetector.absolutePath, models!!.detector)
    assertEquals(File(base, "ppocr/PP-OCRv5/${OcrQualityPack.RECOGNIZER_NAME}").absolutePath, models.recognizer)
    assertEquals(File(base, "ppocr/PP-OCRv5/${OcrQualityPack.KEYS_NAME}").absolutePath, models.keys)
  }

  @Test
  fun modelsNullWhenSizeMismatch() {
    val base = tmp.newFolder()
    installRecognizerAndKeys(base)
    writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 4)
    writeFile(base, "ppocr/PP-OCRv5/${OcrQualityPack.RECOGNIZER_NAME}", 10)

    assertNull(OcrQualityPack.models(indexJson, base))
  }

  @Test
  fun malformedIndexListsNothing() {
    val base = tmp.newFolder()
    installRecognizerAndKeys(base)
    writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 4)

    for (broken in listOf("{not json", "[]", """{"packs":[]}""", """{"packs":{"ocr-ppocr-latin":{"files":{}}}}""")) {
      assertTrue(OcrQualityPack.files(broken).isEmpty())
      assertNull(OcrQualityPack.models(broken, base))
    }
  }

  @Test
  fun modelsNullWithoutDetector() {
    val base = tmp.newFolder()
    installRecognizerAndKeys(base)

    assertNull(OcrQualityPack.models(indexJson, base))
  }
}
