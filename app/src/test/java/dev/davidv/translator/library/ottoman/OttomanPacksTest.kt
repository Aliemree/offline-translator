package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.text.PageTransform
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
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

  private fun installKraken(base: File) {
    val dir = OttomanPacks.packDir(base, OttomanPacks.KRAKEN_PACK_ID).apply { mkdirs() }
    File(dir, OttomanPacks.RECOGNIZER_FILE).writeBytes(ByteArray(10))
    File(dir, OttomanPacks.KRAKEN_CODEC_FILE).writeText("{\"1\": \"ا\"}")
    File(dir, OttomanPacks.PACK_MANIFEST).writeText("{}")
  }

  @Test
  fun krakenPackPreferredOverFineTunedAndCatalogArabic() {
    val base = tmp.newFolder()
    installFineTuned(base)
    installKraken(base)

    val choice = OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!

    assertEquals(OttomanPacks.KRAKEN_ID, choice.id)
    val dir = File(base, "okumahane/ota/okumahane-ota-rec-kraken-v1")
    assertEquals(File(dir, "recognizer.mnn").absolutePath, choice.models.recognizer)
    assertEquals(File(dir, "codec.json").absolutePath, choice.models.keys)
    assertEquals(catalogArabic.detector, choice.models.detector)
    // A weak or unreadable Kraken page is read by the next recognizer in line.
    assertEquals(OttomanPacks.FINE_TUNED_ID, choice.fallback?.id)
    assertNull(choice.fallback?.fallback)
  }

  @Test
  fun krakenFallsBackToCatalogArabicWithoutFineTuned() {
    val base = tmp.newFolder()
    installKraken(base)

    val choice = OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!

    assertEquals(OttomanPacks.KRAKEN_ID, choice.id)
    assertEquals(RecognizerChoice(catalogArabic, OttomanPacks.ARABIC_V5_ID), choice.fallback)
    // Without the Arabic recognizer Kraken reads alone.
    assertNull(OttomanPacks.recognizer(base, { null }, { catalogArabic.detector })!!.fallback)
  }

  @Test
  fun krakenPackWithoutManifestOrDetectorIsNotUsed() {
    val base = tmp.newFolder()
    installKraken(base)
    File(OttomanPacks.packDir(base, OttomanPacks.KRAKEN_PACK_ID), OttomanPacks.PACK_MANIFEST).delete()
    assertEquals(OttomanPacks.ARABIC_V5_ID, OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!.id)

    installKraken(base)
    assertNull(OttomanPacks.recognizer(base, { null }, { null }))
  }

  private val krakenModel = ByteArray(32) { it.toByte() }
  private val krakenCodec = "{\"1\": \"ا\"}".toByteArray()

  private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  /** A Kraken pack zip whose manifest gives the model [modelSha]. */
  private fun krakenZip(
    modelSha: String = sha(krakenModel),
    file: File = tmp.newFile(),
  ): File {
    val manifest =
      """{"formatVersion": "1.0", "files": {
        "recognizer.mnn": {"size": ${krakenModel.size}, "sha256": "$modelSha"},
        "codec.json": {"size": ${krakenCodec.size}, "sha256": "${sha(krakenCodec)}"}}}"""
    file.parentFile.mkdirs()
    ZipOutputStream(file.outputStream()).use { out ->
      val entries = listOf("manifest.json" to manifest.toByteArray(), "recognizer.mnn" to krakenModel, "codec.json" to krakenCodec)
      for ((name, bytes) in entries) {
        out.putNextEntry(ZipEntry("ota_rec_kraken_v1/$name"))
        out.write(bytes)
        out.closeEntry()
      }
    }
    return file
  }

  @Test
  fun krakenPackInstallsOnlyWhenTheManifestMatches() {
    val base = tmp.newFolder()
    val model = krakenModel

    fun zip(modelSha: String): File = krakenZip(modelSha)

    try {
      runBlocking { OttomanPacks.installKraken(zip("0".repeat(64)), base) }
      fail("a model that does not match the manifest must not install")
    } catch (e: LexiconPackException) {
      assertEquals(LexiconState.CORRUPT, e.state)
    }
    assertFalse(OttomanPacks.packDir(base, OttomanPacks.KRAKEN_PACK_ID).exists())

    runBlocking { OttomanPacks.installKraken(zip(sha(model)), base) }
    val choice = OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!
    assertEquals(OttomanPacks.KRAKEN_ID, choice.id)
    assertTrue(OttomanPacks.deleteKraken(base))
    assertEquals(OttomanPacks.ARABIC_V5_ID, OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!.id)
  }

  @Test
  fun krakenChoiceIsReadByTheKrakenPath() {
    val rec = tmp.newFile("recognizer.mnn").apply { writeBytes(ByteArray(12)) }
    val det = tmp.newFile("det.mnn").apply { writeBytes(ByteArray(3)) }
    val choice = RecognizerChoice(OtaOcrModels(det.absolutePath, rec.absolutePath, "/codec.json"), OttomanPacks.KRAKEN_ID)
    val calls = mutableListOf<String>()
    val recognizer =
      OttomanPrintedRecognizer(
        choice = { choice },
        arabicPackBytes = { 0L },
        native = { _, _, id, _ ->
          calls += "strip"
          RecognizedPage(id, "x", 1u, 1u, emptyList())
        },
        nativeKraken = { models, fallback, _, id, _ ->
          calls += "kraken:" + models.keys + ":" + fallback
          RecognizedPage(id, "ota-kraken-1:recognizer", 1u, 1u, emptyList())
        },
      )

    val page = runBlocking { recognizer.recognize(ProcessedPage("p", "/x.jpg", 1, 1), FakeToken()) }

    assertEquals(listOf("kraken:/codec.json:null"), calls)
    assertEquals("kraken-v1:12:det.mnn:3", page.recognizerVersion)
  }

  @Test
  fun krakenChoiceHandsItsFallbackToTheKrakenPath() {
    val rec = tmp.newFile("recognizer.mnn").apply { writeBytes(ByteArray(12)) }
    val det = tmp.newFile("det.mnn").apply { writeBytes(ByteArray(3)) }
    val arabicRec = tmp.newFile("arabic.mnn").apply { writeBytes(ByteArray(7)) }
    val arabic = RecognizerChoice(OtaOcrModels(det.absolutePath, arabicRec.absolutePath, "/keys.txt"), OttomanPacks.ARABIC_V5_ID)
    val choice = RecognizerChoice(OtaOcrModels(det.absolutePath, rec.absolutePath, "/codec.json"), OttomanPacks.KRAKEN_ID, arabic)
    var handed: OtaOcrModels? = null
    val recognizer =
      OttomanPrintedRecognizer(
        choice = { choice },
        arabicPackBytes = { 0L },
        native = { _, _, _, _ -> error("the Kraken path reads the page and falls back itself") },
        nativeKraken = { _, fallback, _, id, _ ->
          handed = fallback
          RecognizedPage(id, "ota-strip-1:arabic", 1u, 1u, emptyList())
        },
      )

    val page = runBlocking { recognizer.recognize(ProcessedPage("p", "/x.jpg", 1, 1), FakeToken()) }

    assertEquals(arabic.models, handed)
    // The recognizer's version names both recognizers, since either may read a page.
    assertEquals("kraken-v1+arabic-v5:12:det.mnn:3:7", recognizer.version)
    // A page the strip path read carries the fallback's version.
    assertEquals("arabic-v5:7:det.mnn:3", page.recognizerVersion)
  }

  @Test
  fun aPageReadByKrakenCarriesKrakensVersionAlone() {
    val rec = tmp.newFile("recognizer.mnn").apply { writeBytes(ByteArray(12)) }
    val det = tmp.newFile("det.mnn").apply { writeBytes(ByteArray(3)) }
    val arabicRec = tmp.newFile("arabic.mnn").apply { writeBytes(ByteArray(7)) }
    val arabic = RecognizerChoice(OtaOcrModels(det.absolutePath, arabicRec.absolutePath, "/keys.txt"), OttomanPacks.ARABIC_V5_ID)
    val choice = RecognizerChoice(OtaOcrModels(det.absolutePath, rec.absolutePath, "/codec.json"), OttomanPacks.KRAKEN_ID, arabic)
    val recognizer =
      OttomanPrintedRecognizer(
        choice = { choice },
        arabicPackBytes = { 0L },
        native = { _, _, _, _ -> error("the Kraken path reads the page") },
        nativeKraken = { _, _, _, id, _ -> RecognizedPage(id, "ota-kraken-1:recognizer", 1u, 1u, emptyList()) },
      )

    val page = runBlocking { recognizer.recognize(ProcessedPage("p", "/x.jpg", 1, 1), FakeToken()) }

    assertEquals("kraken-v1:12:det.mnn:3", page.recognizerVersion)
    assertEquals("ota:kraken-v1", OttomanPageOcr.toPageText(page, 0, PageTransform(1f, 1f)).ocrModel)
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
  fun onlyTheKrakenPackIsOffered() {
    assertEquals(listOf(OttomanReleaseFile(OttomanPacks.KRAKEN_URL, OttomanPacks.KRAKEN_SIZE_BYTES)), OttomanPacks.RELEASED_FILES)
    assertTrue(OttomanPacks.krakenReleased())
    // The lexicon pack does not pass its quality gates, so it stays unpublished and unoffered.
    assertFalse(OttomanPacks.lexiconReleased())
    assertTrue(OttomanPacks.RELEASED_FILES.none { it.url == OttomanPacks.LEX_URL })
    assertFalse(OttomanPacks.krakenReleased(emptyList()))
    assertFalse(OttomanPacks.krakenReleased(listOf(OttomanReleaseFile(OttomanPacks.KRAKEN_URL, 1L))))
  }

  @Test
  fun krakenDownloadInstallsThePackAndRemovesTheZip() =
    runBlocking {
      val base = tmp.newFolder()
      var fetched: Triple<String, File, Long>? = null
      var progress = 0L
      OttomanPacks.downloadKraken({ url, target, bytes, onProgress ->
        fetched = Triple(url, target, bytes)
        krakenZip(file = target)
        onProgress(bytes)
      }, base, { progress += it })

      val (url, zip, bytes) = fetched!!
      assertEquals(OttomanPacks.KRAKEN_URL, url)
      assertEquals(OttomanPacks.KRAKEN_SIZE_BYTES, bytes)
      assertEquals(OttomanPacks.KRAKEN_SIZE_BYTES, progress)
      assertFalse("the zip is removed after the install", zip.exists())
      assertEquals(OttomanPacks.KRAKEN_ID, OttomanPacks.recognizer(base, { catalogArabic }, { catalogArabic.detector })!!.id)
    }

  @Test
  fun krakenDownloadThatDoesNotMatchItsManifestLeavesNothing() =
    runBlocking {
      val base = tmp.newFolder()
      var zip: File? = null
      try {
        OttomanPacks.downloadKraken({ _, target, _, _ -> zip = krakenZip("0".repeat(64), target) }, base, {})
        fail("a pack that does not match its manifest must not install")
      } catch (e: LexiconPackException) {
        assertEquals(LexiconState.CORRUPT, e.state)
      }
      assertFalse(zip!!.exists())
      assertFalse(OttomanPacks.packDir(base, OttomanPacks.KRAKEN_PACK_ID).exists())
    }

  @Test
  fun unpublishedKrakenPackIsNotDownloaded() =
    runBlocking {
      var called = false
      try {
        OttomanPacks.downloadKraken({ _, _, _, _ -> called = true }, tmp.newFolder(), {}, released = false)
        fail("an unpublished pack must not be downloaded")
      } catch (e: IllegalStateException) {
        assertEquals("the Kraken recognizer pack is not published", e.message)
        assertFalse(called)
      }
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
