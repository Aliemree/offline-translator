package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.bindings.CancelToken
import uniffi.bindings.NoHandle
import uniffi.bindings.OtaOcrModels
import uniffi.bindings.RecognizedPage
import uniffi.bindings.ScanException
import java.io.File

class OttomanPacksTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val catalogArabic = OtaOcrModels("/c/det.mnn", "/c/arabic_rec.mnn", "/c/arabic_keys.txt")

  private fun installFineTuned(base: File) {
    val dir = OttomanPacks.packDir(base, OttomanPacks.REC_PACK_ID).apply { mkdirs() }
    File(dir, OttomanPacks.RECOGNIZER_FILE).writeBytes(ByteArray(10))
    File(dir, OttomanPacks.KEYS_FILE).writeText("ا\nب\n")
  }

  @Test
  fun fineTunedPackPreferredOverCatalogArabic() {
    val base = tmp.newFolder()
    installFineTuned(base)

    val choice = OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!

    assertEquals(OttomanPacks.FINE_TUNED_ID, choice.id)
    val dir = File(base, "okumahane/ota/okumahane-ota-rec-v1")
    assertEquals(File(dir, OttomanPacks.RECOGNIZER_FILE).absolutePath, choice.models.recognizer)
    assertEquals(File(dir, OttomanPacks.KEYS_FILE).absolutePath, choice.models.keys)
    assertEquals(catalogArabic.detector, choice.models.detector)
  }

  @Test
  fun catalogArabicWhenNoFineTuned() {
    val choice = OttomanPacks.recognizer(tmp.newFolder(), { catalogArabic }, { catalogArabic.detector })!!

    assertEquals(OttomanPacks.ARABIC_V5_ID, choice.id)
    assertEquals(catalogArabic, choice.models)
  }

  @Test
  fun incompleteFineTunedPackFallsBackToCatalogArabic() {
    val base = tmp.newFolder()
    val dir = OttomanPacks.packDir(base, OttomanPacks.REC_PACK_ID).apply { mkdirs() }
    File(dir, OttomanPacks.RECOGNIZER_FILE).writeBytes(ByteArray(10))

    assertEquals(OttomanPacks.ARABIC_V5_ID, OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!.id)
  }

  @Test
  fun noneWhenNothingInstalled() {
    val base = tmp.newFolder()
    assertNull(OttomanPacks.recognizer(base, { null }, { null }))
    // A fine-tuned recognizer without any detector cannot run either.
    installFineTuned(base)
    assertNull(OttomanPacks.recognizer(base, { null }, { null }))
  }

  @Test
  fun fineTunedPackRunsWithADetectorAlone() {
    // The catalog's Arabic recognizer is not installed, only a detector.
    val base = tmp.newFolder()
    installFineTuned(base)

    val choice = OttomanPacks.recognizer(base, { null }, { "/c/det.mnn" })!!

    assertEquals(OttomanPacks.FINE_TUNED_ID, choice.id)
    assertEquals("/c/det.mnn", choice.models.detector)
  }

  @Test
  fun catalogArabicNeedsEveryFileAtItsCatalogSize() {
    val base = tmp.newFolder()

    fun put(
      path: String,
      size: Int,
    ) = File(base, path).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(size))

    assertNull(OttomanPacks.catalogArabic(INDEX, base))
    put("ppocr/PP-OCRv5/det.mnn", 4)
    put("ppocr/PP-OCRv5/arabic_rec.mnn", 6)
    assertNull(OttomanPacks.catalogArabic(INDEX, base))
    put("ppocr/PP-OCRv5/arabic_keys.txt", 2)
    assertNull("a short download is not installed", OttomanPacks.catalogArabic(INDEX, base))
    put("ppocr/PP-OCRv5/arabic_keys.txt", 3)

    val models = OttomanPacks.catalogArabic(INDEX, base)!!
    assertEquals(File(base, "ppocr/PP-OCRv5/det.mnn").absolutePath, models.detector)
    assertEquals(File(base, "ppocr/PP-OCRv5/arabic_rec.mnn").absolutePath, models.recognizer)
    assertEquals(File(base, "ppocr/PP-OCRv5/arabic_keys.txt").absolutePath, models.keys)
    assertNull(OttomanPacks.catalogArabic("not json", base))
  }

  @Test
  fun catalogArabicPrefersTheMeasuredDetector() {
    val base = tmp.newFolder()

    fun put(
      path: String,
      size: Int,
    ) = File(base, path).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(size))
    put("ppocr/PP-OCRv5/arabic_rec.mnn", 6)
    put("ppocr/PP-OCRv5/arabic_keys.txt", 3)
    put("ppocr/PP-OCRv6/v6_det.mnn", 5)

    // Only the higher-priority detector is installed: it is used.
    assertEquals(File(base, "ppocr/PP-OCRv6/v6_det.mnn").absolutePath, OttomanPacks.catalogArabic(TWO_DETECTORS, base)!!.detector)

    put("ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn", 4)
    assertEquals(
      File(base, "ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn").absolutePath,
      OttomanPacks.catalogArabic(TWO_DETECTORS, base)!!.detector,
    )
  }

  @Test
  fun catalogDetectorNeedsNoArabicRecognizer() {
    val base = tmp.newFolder()
    assertNull(OttomanPacks.catalogDetector(TWO_DETECTORS, base))

    File(base, "ppocr/PP-OCRv6").mkdirs()
    File(base, "ppocr/PP-OCRv6/v6_det.mnn").writeBytes(ByteArray(5))
    assertEquals(File(base, "ppocr/PP-OCRv6/v6_det.mnn").absolutePath, OttomanPacks.catalogDetector(TWO_DETECTORS, base))

    File(base, "ppocr/PP-OCRv5").mkdirs()
    File(base, "ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn").writeBytes(ByteArray(4))
    assertEquals(
      File(base, "ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn").absolutePath,
      OttomanPacks.catalogDetector(TWO_DETECTORS, base),
    )
    assertNull(OttomanPacks.catalogDetector("not json", base))
  }

  @Test
  fun catalogArabicDownloadsListsOnlyMissingFiles() {
    val base = tmp.newFolder()

    fun names() = OttomanPacks.catalogArabicDownloads(TWO_DETECTORS, base).map { it.name }

    assertEquals(listOf("arabic_rec.mnn", "arabic_keys.txt", "PP-OCRv5_mobile_det_int8.mnn"), names())
    // The shown size is what the download fetches: recognizer, keys and the measured detector.
    assertEquals(13L, OttomanPacks.catalogArabicBytes(TWO_DETECTORS, base))

    File(base, "ppocr/PP-OCRv5").mkdirs()
    File(base, "ppocr/PP-OCRv5/arabic_keys.txt").writeBytes(ByteArray(3))
    File(base, "ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn").writeBytes(ByteArray(2))
    // A short detector download is fetched again.
    assertEquals(listOf("arabic_rec.mnn", "PP-OCRv5_mobile_det_int8.mnn"), names())
    assertEquals(10L, OttomanPacks.catalogArabicBytes(TWO_DETECTORS, base))
    assertTrue(OttomanPacks.catalogArabicDownloads("not json", base).isEmpty())
  }

  @Test
  fun noOttomanPackIsOfferedBeforeItsRelease() {
    assertTrue(OttomanPacks.RELEASED_FILES.isEmpty())
  }

  @Test
  fun recognizerNeedsTheArabicPackWithoutAChoice() {
    var sizeReads = 0
    val recognizer =
      OttomanPrintedRecognizer(choice = { null }, arabicPackBytes = {
        sizeReads++
        2_180_505L
      })

    assertEquals("ottoman-print", recognizer.id)
    // The cheap check never reads the pack's download size.
    assertFalse(recognizer.isReady())
    assertEquals(0, sizeReads)
    assertEquals(
      Availability.NeedsPack("ocr-ppocr-arabic", 2_180_505L),
      recognizer.availability(),
    )
    try {
      runBlocking { recognizer.recognize(ProcessedPage("p", "/x.jpg", 1, 1), FakeToken()) }
      fail("recognition without a recognizer must fail")
    } catch (e: ScanException) {
      // Expected: nothing to read the page with.
    }
  }

  @Test
  fun recognizerVersionNamesChoiceRecognizerAndDetector() {
    val rec = tmp.newFile("rec.mnn").apply { writeBytes(ByteArray(1234)) }
    val det = tmp.newFile("det.mnn").apply { writeBytes(ByteArray(56)) }
    val choice = RecognizerChoice(OtaOcrModels(det.absolutePath, rec.absolutePath, "/keys.txt"), OttomanPacks.ARABIC_V5_ID)
    var called: Triple<OtaOcrModels, String, String>? = null
    val recognizer =
      OttomanPrintedRecognizer(
        choice = { choice },
        arabicPackBytes = { 0L },
        native = { models, path, id, _ ->
          called = Triple(models, path, id)
          RecognizedPage(id, "ota-strip-1:rec", 10u, 10u, emptyList())
        },
      )

    assertEquals("arabic-v5:1234:det.mnn:56", recognizer.version)
    assertTrue(recognizer.isReady())
    assertEquals(Availability.Ready, recognizer.availability())
    val page = runBlocking { recognizer.recognize(ProcessedPage("p", "/x.jpg", 10, 10), FakeToken()) }
    assertEquals(Triple(choice.models, "/x.jpg", "ottoman-print"), called)
    // The stored version names the model that read the page, as the reader's cache key does.
    assertEquals("arabic-v5:1234:det.mnn:56", page.recognizerVersion)
    // Another detector under the same choice and recognizer is another version, so its pages are read again.
    det.writeBytes(ByteArray(78))
    assertEquals("arabic-v5:1234:det.mnn:78", recognizer.version)
  }

  private class FakeToken : CancelToken(NoHandle) {
    override fun cancel() = Unit

    override fun isCancelled(): Boolean = false
  }

  private companion object {
    val TWO_DETECTORS =
      """
      {"packs": {
        "ocr-ppocr-detector": {"files": [
          {"name": "PP-OCRv5_mobile_det_int8.mnn", "sizeBytes": 4, "installPath": "ppocr/PP-OCRv5/PP-OCRv5_mobile_det_int8.mnn", "url": "https://x/d5", "role": "detector", "priority": 0},
          {"name": "v6_det.mnn", "sizeBytes": 5, "installPath": "ppocr/PP-OCRv6/v6_det.mnn", "url": "https://x/d6", "role": "detector", "priority": 2}
        ]},
        "ocr-ppocr-arabic": {"files": [
          {"name": "arabic_rec.mnn", "sizeBytes": 6, "installPath": "ppocr/PP-OCRv5/arabic_rec.mnn", "url": "https://x/rec", "role": "recognizer", "priority": 0},
          {"name": "arabic_keys.txt", "sizeBytes": 3, "installPath": "ppocr/PP-OCRv5/arabic_keys.txt", "url": "https://x/keys", "role": "keys", "priority": 0}
        ], "dependsOn": ["ocr-ppocr-detector"]}
      }}
      """.trimIndent()

    val INDEX =
      """
      {"packs": {
        "ocr-ppocr-detector": {"files": [
          {"name": "det.mnn", "sizeBytes": 4, "installPath": "ppocr/PP-OCRv5/det.mnn", "url": "https://x/det.mnn", "role": "detector", "priority": 0}
        ]},
        "ocr-ppocr-arabic": {"files": [
          {"name": "arabic_rec.mnn", "sizeBytes": 6, "installPath": "ppocr/PP-OCRv5/arabic_rec.mnn", "url": "https://x/rec", "role": "recognizer", "priority": 0},
          {"name": "arabic_keys.txt", "sizeBytes": 3, "installPath": "ppocr/PP-OCRv5/arabic_keys.txt", "url": "https://x/keys", "role": "keys", "priority": 0}
        ], "dependsOn": ["ocr-ppocr-detector"]}
      }}
      """.trimIndent()
  }
}
