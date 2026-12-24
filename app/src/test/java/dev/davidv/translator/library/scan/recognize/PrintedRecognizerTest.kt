package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Printed recognition is ready only when a recognizer that reads Latin text is installed: the OCR
 * detector alone (installed with any OCR pack) finds lines but cannot read them, so every page
 * would fall back to Image while the export screen promised Hybrid.
 */
class PrintedRecognizerTest {
  private val qualityModels = OcrModelPaths(detector = "det.mnn", recognizer = "rec.mnn", keys = "keys.txt")

  private fun recognizer(
    models: OcrModelPaths?,
    latinInstalled: Boolean,
  ) = PrintedRecognizer(
    catalog = { error("availability must not need the catalog") },
    models = { models },
    language = null,
    packBytes = { 42L },
    latinRecognizerInstalled = { latinInstalled },
  )

  @Test
  fun detectorWithoutLatinRecognizerNeedsPack() {
    assertEquals(Availability.NeedsPack(OcrQualityPack.PACK_ID, 42L), recognizer(models = null, latinInstalled = false).availability())
  }

  @Test
  fun latinRecognizerIsReady() {
    assertEquals(Availability.Ready, recognizer(models = null, latinInstalled = true).availability())
  }

  @Test
  fun qualityPackIsReady() {
    assertEquals(Availability.Ready, recognizer(models = qualityModels, latinInstalled = false).availability())
  }
}
