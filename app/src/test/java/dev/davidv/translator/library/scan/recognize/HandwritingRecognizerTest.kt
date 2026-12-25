package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.bindings.HandwritingOptions
import uniffi.bindings.LatinV5Models
import uniffi.bindings.RecognizedPage

class HandwritingRecognizerTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val options = HandwritingOptions(removeRules = false, okThreshold = 0.8f, unreadableThreshold = 0.45f, gapFactor = 2.5f)

  @Test
  fun needsQualityPackWithoutModels() {
    val recognizer = HandwritingRecognizer(models = { null }, options = { options }, userWords = { emptyList() }, packBytes = { 7L })
    assertEquals(Availability.NeedsPack(OcrQualityPack.PACK_ID, 7L), recognizer.availability())
    assertEquals("handwriting-tr", recognizer.id)
  }

  @Test
  fun versionNamesModelSizeAndThresholds() {
    val rec = tmp.newFile("rec.mnn").apply { writeBytes(ByteArray(1234)) }
    val models = OcrModelPaths(detector = "det.mnn", recognizer = rec.path, keys = "keys.txt")
    var current = options
    val recognizer = HandwritingRecognizer(models = { models }, options = { current }, userWords = { emptyList() })
    assertEquals(Availability.Ready, recognizer.availability())
    assertEquals("latin-v5:1234;t=0.8/0.45", recognizer.version)
    current = options.copy(okThreshold = 0.85f)
    assertEquals("latin-v5:1234;t=0.85/0.45", recognizer.version)
  }

  @Test
  fun versionNamesRuledLineRemoval() {
    val rec = tmp.newFile("rec.mnn").apply { writeBytes(ByteArray(1234)) }
    val models = OcrModelPaths(detector = "det.mnn", recognizer = rec.path, keys = "keys.txt")
    var current = options
    val recognizer = HandwritingRecognizer(models = { models }, options = { current }, userWords = { emptyList() })
    // A page read with the paper's lines removed is another reading, so it is not reused for the other setting.
    current = options.copy(removeRules = true)
    assertEquals("latin-v5:1234;t=0.8/0.45;r", recognizer.version)
  }

  @Test
  fun versionNamesTheInstalledWordList() {
    val rec = tmp.newFile("rec.mnn").apply { writeBytes(ByteArray(1234)) }
    val models = OcrModelPaths(detector = "det.mnn", recognizer = rec.path, keys = "keys.txt")
    var listBytes = 0L
    val recognizer =
      HandwritingRecognizer(models = { models }, options = { options }, userWords = { emptyList() }, wordListBytes = { listBytes })
    assertEquals("latin-v5:1234;t=0.8/0.45", recognizer.version)
    listBytes = 16_050_330L
    assertEquals("latin-v5:1234;t=0.8/0.45;w=16050330", recognizer.version)
  }

  @Test
  fun handsTheWordListBackAfterTheNativeCallEvenWhenItFails() {
    val models = OcrModelPaths(detector = "det.mnn", recognizer = "rec.mnn", keys = "keys.txt")
    var acquired = 0
    var handedBack = 0
    val recognizer =
      HandwritingRecognizer(
        models = { models },
        options = { options },
        userWords = { emptyList() },
        wordList = {
          acquired++
          null
        },
        wordListDone = { handedBack++ },
        native = { _, _, _, _, _, _ -> throw IllegalStateException("cancelled") },
      )
    val failure =
      runCatching { runBlocking { recognizer.recognize(ProcessedPage("p", "/x/proc.jpg", 10, 10), FakeScanEngine().newCancelToken()) } }
    assertEquals("cancelled", failure.exceptionOrNull()?.message)
    assertEquals(1, acquired)
    assertEquals(1, handedBack)
  }

  @Test
  fun passesTheUserWordsAndOptionsToTheNativeCall() {
    val models = OcrModelPaths(detector = "det.mnn", recognizer = "rec.mnn", keys = "keys.txt")
    var seen: Triple<LatinV5Models, String, List<String>>? = null
    var governedCalls = 0
    val page = RecognizedPage("handwriting-tr", "x", 10u, 10u, emptyList())
    val recognizer =
      HandwritingRecognizer(
        models = { models },
        options = { options },
        userWords = { listOf("kadıköy") },
        governed = { call ->
          governedCalls++
          call()
        },
        native = { m, path, o, list, words, _ ->
          assertEquals(options, o)
          assertEquals(null, list)
          seen = Triple(m, path, words)
          page
        },
      )
    val result = runBlocking { recognizer.recognize(ProcessedPage("p", "/x/proc.jpg", 10, 10), FakeScanEngine().newCancelToken()) }
    assertEquals(page, result)
    assertEquals(1, governedCalls)
    assertEquals(LatinV5Models("det.mnn", "rec.mnn", "keys.txt"), seen!!.first)
    assertEquals("/x/proc.jpg", seen!!.second)
    assertEquals(listOf("kadıköy"), seen!!.third)
  }
}
