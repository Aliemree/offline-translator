package dev.davidv.translator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A synthetic Turkish photo goes through the same OCR and translation the camera and shared images
 * use, with the source detected automatically. The target is English: text already in the target
 * language is left untouched by design, so a Turkish target would have nothing to translate. The
 * text is drawn in the test, so no personal image is needed. The character error rate is reported (instrumentation status `cer`), not asserted: it measures
 * the installed OCR pack on this device, not the app.
 */
@RunWith(AndroidJUnit4::class)
class ImageOcrTranslateInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val app = instrumentation.targetContext.applicationContext as TranslatorApplication

  private fun turkishImage(text: String): Bitmap {
    val paint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 56f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
      }
    val width = (paint.measureText(text) + 120).toInt()
    return Bitmap.createBitmap(width, 200, Bitmap.Config.ARGB_8888).also { bitmap ->
      Canvas(bitmap).apply {
        drawColor(Color.WHITE)
        drawText(text, 60f, 120f, paint)
      }
    }
  }

  private fun levenshtein(
    a: String,
    b: String,
  ): Int {
    var previous = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
      val current = IntArray(b.length + 1)
      current[0] = i
      for (j in 1..b.length) {
        val cost = if (a[i - 1] == b[j - 1]) 0 else 1
        current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
      }
      previous = current
    }
    return previous[b.length]
  }

  @Test
  fun sharedTurkishImageIsRecognizedAndTranslated() {
    val catalog = app.catalogRepository.catalog.value
    val english = requireNotNull(catalog.languageByCode("en")) { "English is not in the catalog" }
    val turkish = requireNotNull(catalog.languageByCode("tr")) { "Turkish is not in the catalog" }
    // The packs are downloaded by the user; a device or emulator without them skips the test.
    assumeTrue("a Turkish OCR pack is installed", catalog.installedOcrEngines("tr").isNotEmpty())
    assumeTrue("the Turkish to English translation pair is installed", catalog.canTranslate(turkish, english))

    val result =
      runBlocking {
        app.translationCoordinator.translateImageWithOverlay(
          source = OverlaySource.Auto(readingOrder = null),
          to = english,
          finalBitmap = turkishImage(EXPECTED),
        )
      }

    assertNotNull("OCR and translation produced a result", result)
    val recognized = result!!.extractedText.trim().replace(Regex("\\s+"), " ")
    assertTrue("OCR read something", recognized.isNotEmpty())
    val cer = levenshtein(recognized, EXPECTED).toDouble() / EXPECTED.length
    Log.i(TAG, "synthetic Turkish image: CER %.3f".format(cer))
    instrumentation.sendStatus(0, Bundle().apply { putString("cer", "%.3f".format(cer)) })
    assertEquals("read as Turkish", "tr", result.source.code)
    assertTrue("translation shown", result.translatedText.isNotBlank())
  }

  private companion object {
    const val TAG = "ImageOcrTranslateTest"
    const val EXPECTED = "Işık, göğüs, şarkı, İstanbul, çiçek."
  }
}
