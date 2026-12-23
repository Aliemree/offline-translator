package dev.davidv.translator.library.memory

import android.content.ComponentCallbacks2
import dev.davidv.translator.library.memory.HeavyEngine.OCR
import dev.davidv.translator.library.memory.HeavyEngine.SPEECH
import dev.davidv.translator.library.memory.HeavyEngine.TRANSLATION
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EngineMemoryGovernorTest {
  private class FakeReleaser : EngineReleaser {
    val events = mutableListOf<String>()

    override fun releaseOcr() {
      events += "ocr"
    }

    override fun releaseSpeech() {
      events += "speech"
    }

    override fun releaseTranslationLanguage(languageCode: String) {
      events += "translation:$languageCode"
    }
  }

  private val releaser = FakeReleaser()
  private var native = 0L

  private fun TestScope.governor(budget: Long = 930 * MIB) =
    EngineMemoryGovernor(
      releaser = releaser,
      scope = backgroundScope,
      budgetBytes = budget,
      nativeBytes = { native },
      ocrIdleMillis = 20_000,
      speechIdleMillis = 90_000,
      translationIdleMillis = 180_000,
      log = { _, _ -> },
    )

  @Test
  fun loadedEnginesStayWhileTheBudgetHolds() =
    runTest {
      val governor = governor()
      native = 200 * MIB
      governor.use(OCR) { native += OCR.footprintBytes }
      governor.useTranslation("en", "tr") { native += TRANSLATION.footprintBytes }
      runCurrent()
      assertEquals(emptyList<String>(), releaser.events)
      assertEquals(setOf(OCR, TRANSLATION), governor.loadedEngines())
    }

  @Test
  fun ocrOfTheNextPageFreesTheIdleTranslationAndVoiceWhenOverBudget() =
    runTest {
      // 270 MB base + a pair (240) + a voice (450) fits 1000 MB; the next OCR page (320) does not.
      val governor = governor(budget = 1000 * MIB)
      native = 270 * MIB
      governor.useTranslation("it", "tr") { native += TRANSLATION.footprintBytes }
      governor.use(SPEECH) { native += SPEECH.footprintBytes }
      releaser.events.clear()

      governor.use(OCR) { }

      assertEquals(listOf("translation:it", "translation:tr", "speech"), releaser.events)
      assertEquals(setOf(OCR), governor.loadedEngines())
    }

  @Test
  fun anEngineIsNotFreedWhileACallToItRuns() =
    runTest {
      val governor = governor()
      native = 1500 * MIB
      governor.begin(SPEECH)
      governor.use(OCR) { }
      assertTrue("speech must stay loaded: ${releaser.events}", "speech" !in releaser.events)
      governor.end(SPEECH)
    }

  @Test
  fun idleEnginesAreFreedAfterTheirTimeout() =
    runTest {
      val governor = governor()
      governor.use(OCR) { }
      governor.use(SPEECH) { }
      governor.useTranslation("de", "tr") { }

      advanceTimeBy(20_001)
      assertEquals(listOf("ocr"), releaser.events)
      advanceTimeBy(70_000)
      assertEquals(listOf("ocr", "speech"), releaser.events)
      advanceTimeBy(90_000)
      assertEquals(listOf("ocr", "speech", "translation:de", "translation:tr"), releaser.events)
      assertEquals(emptySet<HeavyEngine>(), governor.loadedEngines())
    }

  @Test
  fun useBeforeTheTimeoutKeepsTheEngine() =
    runTest {
      val governor = governor()
      governor.use(SPEECH) { }
      advanceTimeBy(80_000)
      governor.use(SPEECH) { }
      advanceTimeBy(80_000)
      assertEquals(emptyList<String>(), releaser.events)
      advanceTimeBy(10_001)
      assertEquals(listOf("speech"), releaser.events)
    }

  @Test
  fun aNewLanguagePairEvictsThePreviousOne() =
    runTest {
      val governor = governor()
      governor.useTranslation("ar", "tr") { }
      governor.useTranslation("pl", "tr") { }
      governor.useTranslation("fr", "tr") { }
      assertEquals(listOf("translation:ar", "translation:pl"), releaser.events)
      assertEquals(listOf("tr", "fr"), governor.loadedLanguages())
    }

  @Test
  fun trimInBackgroundFreesEveryIdleEngine() =
    runTest {
      val governor = governor()
      governor.use(OCR) { }
      governor.use(SPEECH) { }
      governor.useTranslation("en", "tr") { }
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
      runCurrent()
      assertEquals(listOf("ocr", "translation:en", "translation:tr", "speech"), releaser.events)
    }

  @Test
  fun hiddenUiFreesOnlyOcrSoNarrationKeepsItsVoice() =
    runTest {
      val governor = governor()
      governor.use(OCR) { }
      governor.use(SPEECH) { }
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
      runCurrent()
      assertEquals(listOf("ocr"), releaser.events)
    }

  @Test
  fun aFailingReleaseIsContained() =
    runTest {
      val failing =
        object : EngineReleaser {
          override fun releaseOcr() = throw IllegalStateException("native")

          override fun releaseSpeech() = Unit

          override fun releaseTranslationLanguage(languageCode: String) = Unit
        }
      val governor = EngineMemoryGovernor(failing, backgroundScope, 930 * MIB, { 0L }, log = { _, _ -> })
      governor.use(OCR) { }
      governor.releaseIfIdle(OCR)
      governor.use(OCR) { }
    }
}
