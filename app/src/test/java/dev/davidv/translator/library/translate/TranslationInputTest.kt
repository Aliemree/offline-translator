package dev.davidv.translator.library.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
}
