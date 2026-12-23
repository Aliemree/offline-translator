package dev.davidv.translator.library.memory

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.PcmAudio
import dev.davidv.translator.SpeechChunkPlan
import dev.davidv.translator.library.memory.HeavyEngine.OCR
import dev.davidv.translator.library.memory.HeavyEngine.SPEECH
import dev.davidv.translator.library.memory.HeavyEngine.TRANSLATION
import dev.davidv.translator.library.narration.SpeechCatalog
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.BookOutlineEntry
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrTextLine
import dev.davidv.translator.library.text.RawPageLayout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The production adapters pair every engine call with the governor and free through it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class GovernedEnginesTest {
  private val released = mutableListOf<String>()

  private val releaser =
    object : EngineReleaser {
      override fun releaseOcr() {
        released += "ocr"
      }

      override fun releaseSpeech() {
        released += "speech"
      }

      override fun releaseTranslationLanguage(languageCode: String) {
        released += "translation:$languageCode"
      }

      override fun releaseAllTranslationModels() {
        released += "translation:*"
      }
    }

  private fun TestScope.governor() = EngineMemoryGovernor(releaser, backgroundScope, 930 * MIB, { 0L }, log = { _, _ -> })

  /** Records which engines the governor reports loaded while each native call runs. */
  private class FakeBook(
    private val governor: () -> EngineMemoryGovernor,
    private val fail: Boolean = false,
  ) : BookEngine {
    val seen = mutableListOf<Set<HeavyEngine>>()
    var nativeReleases = 0

    override fun pageLayouts(
      file: File,
      indices: List<Int>,
    ): List<RawPageLayout> = emptyList()

    override fun outline(file: File): List<BookOutlineEntry> = emptyList()

    override fun ocrReady(): Boolean = true

    override fun ocrLines(
      bitmap: Bitmap,
      languageCode: String?,
      models: OcrModelPaths?,
    ): List<OcrTextLine> {
      seen += governor().loadedEngines()
      if (fail) error("native")
      return emptyList()
    }

    override fun detectLanguage(text: String): String? = null

    override fun canTranslate(
      from: String,
      to: String,
    ): Boolean = true

    override fun translateOrdered(
      from: String,
      to: String,
      texts: List<String>,
    ): List<String> {
      seen += governor().loadedEngines()
      if (fail) error("native")
      return texts
    }

    override fun modelVersion(
      from: String,
      to: String,
    ): String = "1"

    override fun releaseOcr() {
      nativeReleases++
    }
  }

  private class FakeSpeech(
    private val governor: () -> EngineMemoryGovernor,
  ) : SpeechCatalog {
    val seen = mutableListOf<Set<HeavyEngine>>()

    override fun hasTtsVoices(languageCode: String): Boolean = true

    override fun planSpeechChunks(
      languageCode: String,
      text: String,
      packId: String?,
      readUrlsAndHashtags: Boolean,
    ): List<SpeechChunkPlan> {
      seen += governor().loadedEngines()
      return listOf(SpeechChunkPlan(text, false, null))
    }

    override fun synthesizeSpeechPcm(
      languageCode: String,
      text: String,
      speechSpeed: Float,
      voiceName: String?,
      isPhonemes: Boolean,
      packId: String?,
    ): PcmAudio {
      seen += governor().loadedEngines()
      return PcmAudio(22_050, ShortArray(1))
    }
  }

  private fun bitmap() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

  @Test
  fun bookOcrAndTranslationRunAsGovernedCalls() =
    runTest {
      val governor = governor()
      val fake = FakeBook({ governor })
      val book = GovernedBookEngine(fake, governor)

      book.ocrLines(bitmap(), "tr", null)
      book.translateOrdered("de", "tr", listOf("Hallo"))

      assertEquals(listOf(setOf(OCR), setOf(OCR, TRANSLATION)), fake.seen)
      assertEquals(TranslationModelBudget().modelsFor("de", "tr"), governor.loadedModels())
      // Both calls ended: their idle timers free them.
      advanceTimeBy(180_001)
      assertEquals(listOf("ocr", "translation:de", "translation:tr"), released)
    }

  @Test
  fun aFailingCallStillEndsSoItsEngineCanBeFreed() =
    runTest {
      val governor = governor()
      val book = GovernedBookEngine(FakeBook({ governor }, fail = true), governor)
      assertThrows(IllegalStateException::class.java) { book.ocrLines(bitmap(), null, null) }
      assertThrows(IllegalStateException::class.java) { book.translateOrdered("de", "tr", listOf("x")) }
      advanceTimeBy(180_001)
      assertEquals(emptySet<HeavyEngine>(), governor.loadedEngines())
      assertTrue("ocr" in released)
    }

  @Test
  fun releasingBookOcrGoesThroughTheGovernor() =
    runTest {
      val governor = governor()
      val fake = FakeBook({ governor })
      val book = GovernedBookEngine(fake, governor)
      book.ocrLines(bitmap(), "tr", null)
      book.releaseOcr()
      assertEquals(listOf("ocr"), released)
      assertEquals(0, fake.nativeReleases)
      assertEquals(emptySet<HeavyEngine>(), governor.loadedEngines())
    }

  @Test
  fun speechPlanningAndSynthesisRunAsGovernedCalls() =
    runTest {
      val governor = governor()
      val fake = FakeSpeech { governor }
      val speech = GovernedSpeechCatalog(fake, governor)
      speech.planSpeechChunks("tr", "Merhaba", null, false)
      speech.synthesizeSpeechPcm("tr", "Merhaba", 1f, null, false, null)
      assertEquals(listOf(setOf(SPEECH), setOf(SPEECH)), fake.seen)
      advanceTimeBy(90_001)
      assertEquals(listOf("speech"), released)
    }

  @Test
  fun translatingWithAKnownSourceTracksThePair() =
    runTest {
      val governor = governor()
      governor.translating("ar", "tr") { }
      assertEquals(TranslationModelBudget().modelsFor("ar", "tr"), governor.loadedModels())
      governor.translating("pl", "tr") { }
      assertEquals(listOf("translation:ar"), released)
    }

  @Test
  fun translatingWithADetectedSourceFreesEveryModelOnRelease() =
    runTest {
      val governor = governor()
      governor.translating(null, "tr") { }
      governor.releaseIfIdle(TRANSLATION)
      assertEquals(listOf("translation:*"), released)
    }

  @Test
  fun withoutAGovernorTheCallRunsDirectly() {
    val none: EngineMemoryGovernor? = null
    assertEquals(3, none.translating("de", "tr") { 3 })
    assertEquals(4, none.speaking { 4 })
  }
}
