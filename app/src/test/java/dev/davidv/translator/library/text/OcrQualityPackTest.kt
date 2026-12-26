package dev.davidv.translator.library.text

import dev.davidv.translator.CatalogFileEntry
import dev.davidv.translator.PackDigests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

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

  /** A digest table that lists the recognizer and keys with the SHA-256 of [content] at their catalog size. */
  private fun digestsOf(content: (CatalogFileEntry) -> ByteArray): PackDigests =
    PackDigests(
      OcrQualityPack.files(indexJson).associate {
        it.url to PackDigests.Entry(it.sizeBytes, sha256Hex(content(it)))
      },
    )

  private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }
  }

  @Test
  fun modelsNullWhenRecognizerAtItsSizeDoesNotMatchItsDigest() {
    val base = tmp.newFolder()
    installRecognizerAndKeys(base)
    writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 4)
    val recognizer = OcrQualityPack.files(indexJson).single { it.name == OcrQualityPack.RECOGNIZER_NAME }
    File(base, recognizer.installPath).writeBytes(ByteArray(recognizer.sizeBytes.toInt()) { 7 })

    assertNull(OcrQualityPack.models(indexJson, base, digestsOf { ByteArray(it.sizeBytes.toInt()) }))
  }

  @Test
  fun modelsNullWhenKeysAtTheirSizeDoNotMatchTheirDigest() {
    val base = tmp.newFolder()
    installRecognizerAndKeys(base)
    writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 4)
    val keys = OcrQualityPack.files(indexJson).single { it.name == OcrQualityPack.KEYS_NAME }
    File(base, keys.installPath).writeBytes(ByteArray(keys.sizeBytes.toInt()) { 1 })

    assertNull(OcrQualityPack.models(indexJson, base, digestsOf { ByteArray(it.sizeBytes.toInt()) }))
  }

  @Test
  fun modelsFoundWhenRecognizerAndKeysMatchTheirDigests() {
    val base = tmp.newFolder()
    installRecognizerAndKeys(base)
    writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 4)

    assertNotNull(OcrQualityPack.models(indexJson, base, digestsOf { ByteArray(it.sizeBytes.toInt()) }))
  }

  @Test
  fun bundledDigestTableListsTheRecognizerAndKeys() {
    val table =
      listOf("src/main/assets/pack_digests.json", "app/src/main/assets/pack_digests.json")
        .map(::File)
        .first(File::isFile)
        .readText()
        .let(PackDigests::parse)

    for (file in OcrQualityPack.files(indexJson)) {
      assertNotNull(file.name, table.expected(file.url, file.sizeBytes))
    }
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

  /**
   * A repair fetches every OCR file already on disk, at its catalog size or not, since a complete
   * file can still be damaged; files of alternatives the catalog never installed are not fetched,
   * and the quality pack's recognizer and keys are fetched even when missing.
   */
  @Test
  fun repairFilesAreTheInstalledOcrFilesAndTheQualityPack() {
    val base = tmp.newFolder()
    val detector = writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 543176)
    val classifier = writeFile(base, "ppocr/PP-OCRv5/PULC_int8.mnn", 1799836)
    // The catalog's own Latin recognizer and keys, complete on disk.
    val catalogRecognizer = writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_rec_int8.mnn", 1262568)
    val catalogKeys = writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_keys.txt", 10)

    val files = OcrQualityPack.repairFiles(indexJson, base).map { it.installPath }.toSet()

    val installed = listOf(detector, classifier, catalogRecognizer, catalogKeys).map { it.relativeTo(base).path }
    val quality = OcrQualityPack.files(indexJson).map { it.installPath }
    assertEquals((installed + quality).toSet(), files)
    // A detector the catalog did not install is not fetched.
    assertTrue("ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn" !in files)
  }

  @Test
  fun repairFilesAreEmptyWhenTheIndexListsNoOcrPack() {
    val base = tmp.newFolder()
    writeFile(base, "ppocr/PP-OCRv6/PP-OCRv6_tiny_det_int8.mnn", 543176)

    assertTrue(OcrQualityPack.repairFiles("""{"packs":{}}""", base).isEmpty())
    assertTrue(OcrQualityPack.repairFiles("not json", base).isEmpty())
  }
}
