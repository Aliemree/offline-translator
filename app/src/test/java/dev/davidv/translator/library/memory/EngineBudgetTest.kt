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
        TRANSLATION,
        loaded = setOf(OCR, SPEECH),
        releasable = setOf(SPEECH),
        nativeBytes = 1200 * MIB,
        budgetBytes = 930 * MIB,
      )
    assertEquals(listOf(SPEECH), plan)
  }

  @Test
  fun anEngineThatIsNotLoadedIsNotFreed() {
    val plan =
      EngineBudget.toRelease(
        OCR,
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
  fun freeingTranslationCountsTheVoiceItDropsAsFreed() {
    // OCR of the next page with a pair and a voice loaded: the translation release also drops
    // the voice, so OCR fits without a separate voice release.
    val plan =
      EngineBudget.toRelease(OCR, loaded = setOf(TRANSLATION, SPEECH), releasable = all, nativeBytes = 900 * MIB, budgetBytes = 930 * MIB)
    assertEquals(listOf(TRANSLATION, SPEECH), plan)
  }

  @Test
  fun translationIsNotFreedWhileTheVoiceItWouldDropIsInUse() {
    val plan =
      EngineBudget.toRelease(
        OCR,
        loaded = setOf(TRANSLATION, SPEECH),
        releasable = setOf(OCR, TRANSLATION),
        nativeBytes = 1200 * MIB,
        budgetBytes = 930 * MIB,
      )
    assertEquals(emptyList<HeavyEngine>(), plan)
  }

  @Test
  fun translationIsNotFreedToMakeRoomForTheVoiceItWouldDrop() {
    val plan =
      EngineBudget.toRelease(
        SPEECH,
        loaded = setOf(OCR, TRANSLATION),
        releasable = all,
        nativeBytes = 900 * MIB,
        budgetBytes = 930 * MIB,
      )
    assertEquals(listOf(OCR), plan)
  }

  @Test
  fun translationIsFreedWhenTheVoiceItWouldDropIsNotLoaded() {
    val plan =
      EngineBudget.toRelease(
        OCR,
        loaded = setOf(TRANSLATION),
        releasable = setOf(OCR, TRANSLATION),
        nativeBytes = 900 * MIB,
        budgetBytes = 930 * MIB,
      )
    assertEquals(listOf(TRANSLATION), plan)
  }

  private fun models(vararg names: String) = names.map { it.split("-").let { (a, b) -> TranslationModel(a, b) } }

  @Test
  fun translationBudgetKeepsOnlyThePairAndThePivot() {
    val budget = TranslationModelBudget()
    assertEquals(emptyList<String>(), budget.use("ar", "tr"))
    assertEquals(listOf("ar"), budget.use("pl", "tr"))
    assertEquals(listOf("pl"), budget.use("en", "tr"))
    assertEquals(models("en-tr"), budget.loadedModels())
    assertEquals(emptyList<String>(), budget.use("en", "tr"))
  }

  @Test
  fun aPairSharingALanguageEvictsTheModelOfTheOldDirection() {
    val budget = TranslationModelBudget()
    budget.use("en", "tr")
    assertEquals(listOf("tr"), budget.use("tr", "de"))
    assertEquals(models("tr-en", "en-de"), budget.loadedModels())
  }

  @Test
  fun aStaleModelSharingALanguageWithALoadedNeededModelStaysTracked() {
    val budget = TranslationModelBudget()
    budget.use("tr", "en")
    budget.add("en", "tr")
    // en->tr is needed and loaded; tr->en can only go by evicting tr, which would drop en->tr.
    assertEquals(emptyList<String>(), budget.use("en", "tr"))
    assertEquals(models("tr-en", "en-tr"), budget.loadedModels())
  }

  @Test
  fun switchingPairsAcrossManyBooksNeverKeepsMoreThanOnePair() {
    val budget = TranslationModelBudget()
    val books = listOf("de", "fr", "it", "es", "pt", "nl", "pl", "ru", "el", "ar", "he", "fa", "ja")
    for (language in books) {
      budget.use(language, "tr")
      assertEquals(budget.modelsFor(language, "tr"), budget.loadedModels().sortedBy { it.from != language })
    }
  }

  @Test
  fun keepingThePreviousPairBoundsTheLoadedModelsToTwoPairs() {
    val budget = TranslationModelBudget()
    budget.use("de", "tr", keepPrevious = true)
    assertEquals(emptyList<String>(), budget.use("fr", "tr", keepPrevious = true))
    assertEquals(listOf("de"), budget.use("es", "tr", keepPrevious = true))
    assertEquals(models("en-tr", "fr-en", "es-en").toSet(), budget.loadedModels().toSet())
  }

  @Test
  fun trimEvictsWhatAddKeptBeyondTheLatestPairs() {
    val budget = TranslationModelBudget()
    budget.use("de", "tr")
    budget.add("fr", "tr")
    budget.add("es", "tr")
    assertEquals(listOf("de"), budget.trim(keepPrevious = true))
    assertEquals(listOf("fr"), budget.trim(keepPrevious = false))
    assertEquals(models("en-tr", "es-en").toSet(), budget.loadedModels().toSet())
  }

  @Test
  fun releaseAllHandsBackEveryLanguageButThePivotOnce() {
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
