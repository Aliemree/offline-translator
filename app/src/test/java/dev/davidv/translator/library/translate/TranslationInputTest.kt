package dev.davidv.translator.library.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationInputTest {
  @Test
  fun hebrewPointsAndCantillationAreRemovedForTheEngine() {
    // "תַּכֵּף" with patah, dagesh and tsere, and a stray point that the PDF set apart from its word.
    assertEquals("תכף עמד", TranslationInput.forEngine("תַּכֵּף ֵּ עמד", "he"))
    assertEquals("שם", TranslationInput.forEngine("שֵׁם", "iw"))
  }

  @Test
  fun hebrewPunctuationMarksStay() {
    // Maqaf (U+05BE) joins words and sof pasuq (U+05C3) ends a verse.
    assertEquals("בית־ספר׃", TranslationInput.forEngine("בֵּית־סֵפֶר׃", "he"))
  }

  @Test
  fun otherLanguagesKeepTheirMarks() {
    // Yiddish spells vowels with the same points.
    assertEquals("אַ ביסל", TranslationInput.forEngine("אַ ביסל", "yi"))
    assertEquals("çalış", TranslationInput.forEngine("çalış", "he"))
  }

  @Test
  fun cacheTextChangesOnlyWhenTheEngineInputDoes() {
    assertEquals("Plain text.", TranslationInput.cacheText("Plain text.", "en"))
    assertEquals("עמד", TranslationInput.cacheText("עמד", "he"))
    assertNotEquals("שֵׁם", TranslationInput.cacheText("שֵׁם", "he"))
  }

  @Test
  fun capitalizedHeadingsGoToTheEngineInSentenceCaseAndComeBackInCapitals() {
    assertEquals("Story of the door", TranslationInput.forEngine("STORY OF THE DOOR", "en"))
    assertEquals("Search for mr. hyde", TranslationInput.forEngine("SEARCH FOR MR. HYDE", "en"))
    // German nouns keep their capital.
    assertEquals("Erstes Buch", TranslationInput.forEngine("ERSTES BUCH", "de"))
    assertEquals("KAPININ HİKAYESİ", TranslationInput.fromEngine("STORY OF THE DOOR", "Kapının hikayesi"))
    assertEquals("Kapının hikayesi", TranslationInput.fromEngine("Story of the door", "Kapının hikayesi"))
  }

  @Test
  fun capitalsNeedThreeLettersAndNoLowercase() {
    assertTrue(TranslationInput.isCapitalized("HYDE"))
    assertFalse(TranslationInput.isCapitalized("OK"))
    assertFalse(TranslationInput.isCapitalized("NASA said so."))
    assertFalse(TranslationInput.isCapitalized("XIV"))
    assertFalse(TranslationInput.isCapitalized("(#6D, #6K)"))
    assertEquals("VIII", TranslationInput.forEngine("VIII", "pt"))
  }

  @Test
  fun numbersArePlaceholdersAndComeBackWithFittedSuffixes() {
    val protected = TranslationInput.protectNumbers("Am 4. Mai 1771")
    assertEquals("Am [1]. Mai [2]", protected.text)
    assertEquals(listOf("4", "1771"), protected.numbers)
    assertEquals("4'te. Mayıs 1771", TranslationInput.restoreNumbers("[1]'de. Mayıs [2]", protected))
    assertEquals("1771 Mayıs 4", TranslationInput.restoreNumbers("[2] Mayıs [1]", protected))
  }

  @Test
  fun restoredNumbersMustAllComeBackOnceWithoutNewDigits() {
    val protected = TranslationInput.protectNumbers("Am 4. Mai 1771")
    assertNull(TranslationInput.restoreNumbers("[1]'de Mayıs", protected))
    assertNull(TranslationInput.restoreNumbers("[1] [1] Mayıs [2]", protected))
    assertNull(TranslationInput.restoreNumbers("[1] Mayıs [2] 17", protected))
    assertNull(TranslationInput.restoreNumbers("[1] Mayıs [3]", protected))
  }

  @Test
  fun numbersWithSeparatorsAreOnePlaceholder() {
    assertEquals(listOf("1,000", "12:30", "١٩٧٥"), TranslationInput.protectNumbers("1,000 at 12:30 in ١٩٧٥.").numbers)
  }

  @Test
  fun turkishSuffixesFollowTheNumberReading() {
    val cases =
      listOf(
        Triple("4", "de", "te"),
        Triple("1771", "te", "de"),
        Triple("5", "a", "e"),
        Triple("2", "a", "ye"),
        Triple("6", "in", "nın"),
        Triple("4", "nın", "ün"),
        Triple("2", "ünde", "sinde"),
        Triple("4", "inci", "üncü"),
        Triple("2", "inci", "nci"),
        Triple("10", "dan", "dan"),
        Triple("40", "de", "ta"),
        Triple("100", "deki", "deki"),
        Triple("3", "ten", "ten"),
        Triple("1000", "lerde", "lerde"),
        Triple("90", "lı", "lı"),
      )
    for ((number, suffix, expected) in cases) {
      assertEquals("$number'$suffix", expected, TurkishNumberSuffix.fitted(number, suffix))
    }
  }

  @Test
  fun cacheTextChangesForNumbersAndCapitals() {
    assertNotEquals("In 1975.", TranslationInput.cacheText("In 1975.", "en"))
    assertNotEquals("THE END", TranslationInput.cacheText("THE END", "en"))
  }
}
