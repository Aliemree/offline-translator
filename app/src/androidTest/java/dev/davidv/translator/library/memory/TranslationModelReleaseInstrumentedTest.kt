package dev.davidv.translator.library.memory

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Released translation models load again with their own weights. The native engine keeps packed
 * copies of model weights keyed by their address, so a model that loads where a released one was
 * mapped must not run on the released model's weights.
 *
 * Each round releases every model and loads the two directions in the other order, so a
 * direction tends to map where the other one was. Every round must translate exactly as the
 * first. Skipped when en→tr and tr→en are not installed, as on CI.
 */
@RunWith(AndroidJUnit4::class)
class TranslationModelReleaseInstrumentedTest {
  private val app =
    InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TranslatorApplication

  @Before
  fun setUp() {
    app.ensureServicesInitialized()
    assumeTrue("en→tr models are not installed", app.bookEngine.canTranslate("en", "tr"))
    assumeTrue("tr→en models are not installed", app.bookEngine.canTranslate("tr", "en"))
  }

  @Test
  fun releasedModelsTranslateAsBeforeWhenLoadedAgain() {
    val catalog = app.catalogRepository.catalog.value
    translatesAsBeforeAfterEachRelease { catalog.releaseTranslationModels("tr") }
  }

  @Test
  fun modelsReleasedAllAtOnceTranslateAsBeforeWhenLoadedAgain() {
    val catalog = app.catalogRepository.catalog.value
    translatesAsBeforeAfterEachRelease { catalog.releaseAllTranslationModels() }
  }

  private fun translatesAsBeforeAfterEachRelease(release: () -> Unit) {
    val catalog = app.catalogRepository.catalog.value
    release()
    val english = catalog.translateTextsOrdered("en", "tr", ENGLISH)
    val turkish = catalog.translateTextsOrdered("tr", "en", TURKISH)

    for (round in 1..ROUNDS) {
      release()
      if (round % 2 == 1) {
        assertEquals("tr→en after release $round", turkish, catalog.translateTextsOrdered("tr", "en", TURKISH))
        assertEquals("en→tr after release $round", english, catalog.translateTextsOrdered("en", "tr", ENGLISH))
      } else {
        assertEquals("en→tr after release $round", english, catalog.translateTextsOrdered("en", "tr", ENGLISH))
        assertEquals("tr→en after release $round", turkish, catalog.translateTextsOrdered("tr", "en", TURKISH))
      }
    }
  }

  private companion object {
    const val ROUNDS = 4

    val ENGLISH =
      listOf(
        "Mr. Utterson the lawyer was a man of a rugged countenance that was never lighted by a smile.",
        "The Strange Case of Dr. Jekyll and Mr. Hyde",
        "He was austere with himself and drank gin when he was alone.",
      )

    val TURKISH =
      listOf(
        "Yaşlı adam yavaşça denize yürüdü ama tekneyi görmedi.",
        "Bu kitap çok güzel.",
        "Sabah olunca herkes evine döndü.",
      )
  }
}
