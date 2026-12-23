package dev.davidv.translator.library.memory

import dev.davidv.translator.library.memory.HeavyEngine.OCR
import dev.davidv.translator.library.memory.HeavyEngine.SPEECH
import dev.davidv.translator.library.memory.HeavyEngine.TRANSLATION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineBudgetTest {
  private val all = setOf(OCR, TRANSLATION, SPEECH)

  @Test
  fun nothingIsFreedWhileTheNextEngineFits() {
    val plan = EngineBudget.toRelease(OCR, loaded = all, releasable = all, nativeBytes = 300 * MIB, budgetBytes = 930 * MIB)
    assertEquals(emptyList<HeavyEngine>(), plan)
  }

  @Test
  fun cheapestEngineToReloadIsFreedFirst() {
    // Narration of a translated page: speech and translation loaded, translation about to run again.
    val plan = EngineBudget.toRelease(TRANSLATION, loaded = all, releasable = all, nativeBytes = 1000 * MIB, budgetBytes = 930 * MIB)
    assertEquals(listOf(OCR), plan)
  }

  @Test
  fun enginesAreFreedUntilTheIncomingFootprintFits() {
    // OCR of the next scanned page while a pivot pair and a voice stay loaded: 960 MB + 320 MB.
    val plan =
      EngineBudget.toRelease(OCR, loaded = setOf(TRANSLATION, SPEECH), releasable = all, nativeBytes = 960 * MIB, budgetBytes = 930 * MIB)
    assertEquals(listOf(TRANSLATION, SPEECH), plan)
  }

  @Test
  fun anEngineInUseIsNeverFreed() {
    val plan =
      EngineBudget.toRelease(
        OCR,
        loaded = setOf(TRANSLATION, SPEECH),
        releasable = setOf(OCR, TRANSLATION),
        nativeBytes = 1200 * MIB,
        budgetBytes = 930 * MIB,
      )
    assertEquals(listOf(TRANSLATION), plan)
  }

  @Test
  fun anEngineThatIsNotLoadedIsNotFreed() {
    val plan =
      EngineBudget.toRelease(
        SPEECH,
        loaded = setOf(TRANSLATION),
        releasable = all,
        nativeBytes = 900 * MIB,
        budgetBytes = 930 * MIB,
      )
    assertEquals(listOf(TRANSLATION), plan)
  }

  @Test
  fun theIncomingEngineIsNeverFreedAndAddsNothingWhenLoaded() {
    val plan = EngineBudget.toRelease(SPEECH, loaded = setOf(SPEECH), releasable = all, nativeBytes = 2000 * MIB, budgetBytes = 930 * MIB)
    assertEquals(emptyList<HeavyEngine>(), plan)
  }

  @Test
  fun budgetIsAQuarterOfTheDeviceMemory() {
    assertEquals(1024 * MIB, EngineBudget.budgetBytes(4096 * MIB))
  }

  @Test
  fun translationBudgetKeepsOnlyThePairAndThePivot() {
    val budget = TranslationModelBudget()
    assertEquals(emptyList<String>(), budget.use("ar", "tr"))
    assertEquals(listOf("ar"), budget.use("pl", "tr"))
    assertEquals(listOf("pl"), budget.use("en", "tr"))
    assertEquals(listOf("tr", "en"), budget.loadedLanguages())
    assertEquals(emptyList<String>(), budget.use("en", "tr"))
  }

  @Test
  fun switchingPairsAcrossManyBooksNeverKeepsMoreThanOnePair() {
    val budget = TranslationModelBudget()
    val books = listOf("de", "fr", "it", "es", "pt", "nl", "pl", "ru", "el", "ar", "he", "fa", "ja")
    for (language in books) {
      budget.use(language, "tr")
      assertEquals(listOf(language, "tr"), budget.loadedLanguages().sortedBy { it != language })
    }
  }

  @Test
  fun releaseAllHandsBackEveryLanguageOnce() {
    val budget = TranslationModelBudget()
    budget.use("ar", "tr")
    assertEquals(listOf("ar", "tr"), budget.releaseAll())
    assertEquals(emptyList<String>(), budget.releaseAll())
  }

  @Test
  fun lowRamDevicesRunTwoTranslationWorkers() {
    assertEquals(2, TranslationWorkers.workersFor(3_800L * MIB))
    assertEquals(2, TranslationWorkers.workersFor(6L * 1024L * MIB))
    assertNull(TranslationWorkers.workersFor(8L * 1024L * MIB))
    assertNull(TranslationWorkers.workersFor(0L))
  }
}
