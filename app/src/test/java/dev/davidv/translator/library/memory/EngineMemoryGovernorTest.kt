package dev.davidv.translator.library.memory

import android.content.ComponentCallbacks2
import dev.davidv.translator.library.memory.HeavyEngine.OCR
import dev.davidv.translator.library.memory.HeavyEngine.SPEECH
import dev.davidv.translator.library.memory.HeavyEngine.TRANSLATION
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class EngineMemoryGovernorTest {
  /**
   * Records releases and mirrors the native side effects: evicting translation models also drops
   * the loaded voice, as the catalog's delete planning does.
   */
  private class FakeReleaser : EngineReleaser {
    val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var voiceLoaded = false
    var onEvict: () -> Unit = {}

    override fun releaseOcr() {
      events += "ocr"
    }

    override fun releaseSpeech() {
      events += "speech"
      voiceLoaded = false
    }

    override fun releaseTranslationLanguage(languageCode: String) {
      events += "translation:$languageCode"
      voiceLoaded = false
      onEvict()
    }

    override fun releaseAllTranslationModels() {
      events += "translation:*"
      voiceLoaded = false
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

  private fun EngineMemoryGovernor.speak() =
    use(SPEECH) {
      releaser.voiceLoaded = true
    }

  private fun models(vararg names: String) = names.map { it.split("-").let { (a, b) -> TranslationModel(a, b) } }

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
      governor.speak()
      native += SPEECH.footprintBytes
      releaser.events.clear()

      governor.use(OCR) { }

      // Evicting the pair drops the voice as well, so no separate voice release runs.
      assertEquals(listOf("translation:it", "translation:tr"), releaser.events)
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
      governor.speak()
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
      governor.speak()
      advanceTimeBy(80_000)
      governor.speak()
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
      assertEquals(models("fr-en", "en-tr"), governor.loadedModels().sortedBy { it.from != "fr" })
    }

  @Test
  fun aPairSwitchForgetsTheVoiceTheEvictionDropped() =
    runTest {
      val governor = governor()
      governor.speak()
      governor.useTranslation("ar", "tr") { }
      governor.useTranslation("pl", "tr") { }
      assertFalse(releaser.voiceLoaded)
      assertEquals(setOf(TRANSLATION), governor.loadedEngines())
    }

  @Test
  fun aPairSwitchWhileNarrationHoldsTheVoiceKeepsTheVoice() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.speak()
      governor.useTranslation("ar", "tr") { }
      governor.useTranslation("pl", "tr") { }
      assertEquals(emptyList<String>(), releaser.events)
      assertTrue(releaser.voiceLoaded)
      assertEquals(setOf(SPEECH, TRANSLATION), governor.loadedEngines())

      // Once narration stops, the next pair switch evicts everything the pair does not need.
      governor.unhold(SPEECH)
      governor.useTranslation("fr", "tr") { }
      assertEquals(listOf("translation:ar", "translation:pl"), releaser.events)
    }

  @Test
  fun narrationHoldingTheVoiceKeepsAtMostTwoPairsLoaded() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.speak()
      governor.useTranslation("en", "tr") { }
      governor.useTranslation("de", "tr") { }
      governor.useTranslation("fr", "tr") { }
      // The pair used just before stays, so switching back and forth costs no voice reload.
      assertEquals(emptyList<String>(), releaser.events)
      assertTrue(releaser.voiceLoaded)

      governor.useTranslation("es", "tr") { }
      assertEquals(listOf("translation:de"), releaser.events)
      assertEquals(models("fr-en", "en-tr", "es-en").toSet(), governor.loadedModels().toSet())
      // The eviction dropped the held voice; the next speech call loads it again.
      assertFalse(releaser.voiceLoaded)
      assertEquals(setOf(TRANSLATION), governor.loadedEngines())
      governor.speak()
      assertEquals(setOf(SPEECH, TRANSLATION), governor.loadedEngines())

      for (language in listOf("it", "pt", "nl", "pl", "ru")) {
        governor.useTranslation(language, "tr") { }
        governor.speak()
        assertTrue("${governor.loadedModels()}", governor.loadedModels().size <= 3)
      }
    }

  @Test
  fun aHeldVoiceThatIsNotLoadedYetDoesNotDeferEviction() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.useTranslation("ar", "tr") { }
      governor.useTranslation("pl", "tr") { }
      assertEquals(listOf("translation:ar"), releaser.events)
      assertEquals(models("pl-en", "en-tr").toSet(), governor.loadedModels().toSet())
    }

  @Test
  fun aHeldVoiceThatIsNotLoadedYetLetsTheBudgetFreeTranslation() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.useTranslation("en", "tr") { }
      native = 1500 * MIB
      governor.use(OCR) { }
      assertEquals(listOf("translation:tr"), releaser.events)
      assertEquals(setOf(OCR), governor.loadedEngines())
    }

  @Test
  fun pairsUsedDuringASpeechCallAreTrimmedWhenTheCallEnds() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.speak()
      governor.useTranslation("en", "tr") { }
      governor.begin(SPEECH)
      governor.useTranslation("de", "tr") { }
      governor.useTranslation("fr", "tr") { }
      governor.useTranslation("es", "tr") { }
      assertEquals(emptyList<String>(), releaser.events)
      assertEquals(4, governor.loadedModels().size)

      governor.end(SPEECH)
      assertEquals(listOf("translation:de"), releaser.events)
      assertEquals(models("fr-en", "en-tr", "es-en").toSet(), governor.loadedModels().toSet())
      assertEquals(setOf(TRANSLATION), governor.loadedEngines())
    }

  @Test
  fun aPairSwitchWaitsWhileTheVoiceIsInUse() =
    runTest {
      val governor = governor()
      governor.useTranslation("ar", "tr") { }
      governor.begin(SPEECH)
      governor.useTranslation("pl", "tr") { }
      governor.end(SPEECH)
      assertEquals(emptyList<String>(), releaser.events)
    }

  @Test
  fun aHeldVoiceIsNeverFreedToFitTheBudget() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.speak()
      governor.useTranslation("en", "tr") { }
      native = 1500 * MIB
      governor.use(OCR) { }
      governor.useTranslation("en", "tr") { }
      assertEquals(listOf("ocr"), releaser.events)
      assertTrue(releaser.voiceLoaded)
    }

  @Test
  fun translationIdleTimeoutWaitsForNarrationToStop() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.speak()
      governor.useTranslation("en", "tr") { }
      advanceTimeBy(400_000)
      assertEquals(emptyList<String>(), releaser.events)

      governor.unhold(SPEECH)
      // The voice goes after its idle time; translation at its next retry, and nothing twice.
      advanceTimeBy(400_000)
      assertEquals(setOf("speech", "translation:tr"), releaser.events.toSet())
      assertEquals(2, releaser.events.size)
      assertEquals(emptySet<HeavyEngine>(), governor.loadedEngines())
    }

  @Test
  fun pausedNarrationFreesTheVoiceAfterItsIdleTime() =
    runTest {
      val governor = governor()
      val playing = MutableStateFlow(true)
      governor.holdWhile(SPEECH, playing)
      runCurrent()
      governor.speak()
      advanceTimeBy(200_000)
      assertEquals(emptyList<String>(), releaser.events)

      playing.value = false
      runCurrent()
      advanceTimeBy(90_001)
      assertEquals(listOf("speech"), releaser.events)
    }

  @Test
  fun aReleaseBetweenPairSwitchAndCallCannotUntrackTheNewPair() =
    runTest {
      val governor = governor()
      governor.useTranslation("ar", "tr") { }
      // The pair switch evicts ar; an idle release arriving meanwhile finds translation in use.
      releaser.onEvict = { governor.releaseIfIdle(TRANSLATION) }
      governor.useTranslation("pl", "tr") { }
      releaser.onEvict = {}
      assertEquals(listOf("translation:ar"), releaser.events)
      assertEquals(models("pl-en", "en-tr").toSet(), governor.loadedModels().toSet())
      assertEquals(setOf(TRANSLATION), governor.loadedEngines())

      advanceTimeBy(180_001)
      assertEquals(setOf("translation:ar", "translation:pl", "translation:tr"), releaser.events.toSet())
      assertEquals(emptyList<TranslationModel>(), governor.loadedModels())
    }

  @Test
  fun aSecondTranslationInFlightDefersEviction() =
    runTest {
      val governor = governor()
      governor.useTranslation("de", "en") { }
      governor.beginTranslation("de", "en")
      governor.useTranslation("fr", "tr") { }
      governor.end(TRANSLATION)
      assertEquals(emptyList<String>(), releaser.events)
      governor.useTranslation("fr", "tr") { }
      assertEquals(listOf("translation:de"), releaser.events)
    }

  @Test
  fun aTranslationWithADetectedSourceIsReleasedWithEveryModel() =
    runTest {
      val governor = governor()
      governor.useTranslation(null, "tr") { }
      advanceTimeBy(180_001)
      assertEquals(listOf("translation:*"), releaser.events)
      assertEquals(emptySet<HeavyEngine>(), governor.loadedEngines())
    }

  @Test
  fun trimInBackgroundFreesEveryIdleEngine() =
    runTest {
      val governor = governor()
      governor.use(OCR) { }
      governor.speak()
      governor.useTranslation("en", "tr") { }
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
      runCurrent()
      assertEquals(listOf("ocr", "translation:tr"), releaser.events)
      assertFalse(releaser.voiceLoaded)
      assertEquals(emptySet<HeavyEngine>(), governor.loadedEngines())
    }

  @Test
  fun trimInBackgroundKeepsTheVoiceAndPairOfPlayingNarration() =
    runTest {
      val governor = governor()
      governor.hold(SPEECH)
      governor.use(OCR) { }
      governor.speak()
      governor.useTranslation("en", "tr") { }
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
      runCurrent()
      assertEquals(listOf("ocr"), releaser.events)
      assertEquals(setOf(SPEECH, TRANSLATION), governor.loadedEngines())
    }

  @Suppress("DEPRECATION")
  @Test
  fun runningLowFreesOnlyOcr() =
    runTest {
      val governor = governor()
      governor.use(OCR) { }
      governor.speak()
      governor.useTranslation("en", "tr") { }
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
      runCurrent()
      assertEquals(listOf("ocr"), releaser.events)
      assertTrue(releaser.voiceLoaded)
    }

  @Suppress("DEPRECATION")
  @Test
  fun runningCriticalFreesOcrAndTranslationButNotAHeldVoice() =
    runTest {
      val governor = governor()
      governor.use(OCR) { }
      governor.speak()
      governor.useTranslation("en", "tr") { }
      governor.hold(SPEECH)
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
      runCurrent()
      assertEquals(listOf("ocr"), releaser.events)
      governor.unhold(SPEECH)
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
      runCurrent()
      assertEquals(listOf("ocr", "translation:tr"), releaser.events)
    }

  @Test
  fun hiddenUiFreesOnlyOcrSoNarrationKeepsItsVoice() =
    runTest {
      val governor = governor()
      governor.use(OCR) { }
      governor.speak()
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
      runCurrent()
      assertEquals(listOf("ocr"), releaser.events)
    }

  @Test
  fun aTrimReleaseNamesItsLevelAndAnIdleReleaseDoesNot() =
    runTest {
      val lines = mutableListOf<String>()
      val governor =
        EngineMemoryGovernor(releaser, backgroundScope, 930 * MIB, { 0L }, ocrIdleMillis = 20_000, log = { message, _ -> lines += message })
      governor.use(OCR) { }
      advanceTimeBy(20_001)
      runCurrent()
      governor.use(OCR) { }
      governor.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
      runCurrent()
      assertEquals(2, lines.size)
      assertTrue(lines[0], lines[0].startsWith("Released [OCR] [];"))
      assertTrue(lines[1], lines[1].startsWith("Released [OCR] [] on trim level ${ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN};"))
    }

  @Test
  fun aFailingReleaseIsContained() =
    runTest {
      val failing =
        object : EngineReleaser {
          override fun releaseOcr() = throw IllegalStateException("native")

          override fun releaseSpeech() = Unit

          override fun releaseTranslationLanguage(languageCode: String) = Unit

          override fun releaseAllTranslationModels() = Unit
        }
      val governor = EngineMemoryGovernor(failing, backgroundScope, 930 * MIB, { 0L }, log = { _, _ -> })
      governor.use(OCR) { }
      governor.releaseIfIdle(OCR)
      assertEquals(emptySet<HeavyEngine>(), governor.loadedEngines())
      governor.use(OCR) { }
      assertEquals(setOf(OCR), governor.loadedEngines())
    }

  @Test
  fun aCallWaitsForARunningReleaseOfItsEngine() =
    runTest {
      val entered = CountDownLatch(1)
      val proceed = CountDownLatch(1)
      val order = Collections.synchronizedList(mutableListOf<String>())
      val blocking =
        object : EngineReleaser {
          override fun releaseOcr() {
            entered.countDown()
            proceed.await(5, TimeUnit.SECONDS)
            order += "released"
          }

          override fun releaseSpeech() = Unit

          override fun releaseTranslationLanguage(languageCode: String) = Unit

          override fun releaseAllTranslationModels() = Unit
        }
      val governor = EngineMemoryGovernor(blocking, backgroundScope, 930 * MIB, { 0L }, log = { _, _ -> })
      governor.use(OCR) { }
      val releasing = Thread { governor.releaseIfIdle(OCR) }.apply { start() }
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      val calling =
        Thread {
          governor.begin(OCR)
          order += "began"
          governor.end(OCR)
        }.apply { start() }
      // A call that does not wait finishes while the release is still blocked.
      calling.join(200)
      proceed.countDown()
      releasing.join(5_000)
      calling.join(5_000)
      assertEquals(listOf("released", "began"), order)
      assertEquals(setOf(OCR), governor.loadedEngines())
    }
}
