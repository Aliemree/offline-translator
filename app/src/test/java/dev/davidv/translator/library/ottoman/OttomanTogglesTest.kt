package dev.davidv.translator.library.ottoman

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OttomanTogglesTest {
  @Test
  fun lettersTheLexiconKeyFoldsAreNeverSwapped() {
    // كه "ki", ایله "ile", ایتمک "etmek": kaf and keheh, the ye forms, he and ta marbuta are one
    // letter to the lexicon key, so swapping them would only offer misspellings of a correct word.
    for (word in listOf("كه", "که", "ایله", "ایتمک", "اىله", "ايله")) {
      for (variant in OttomanToggles.variants(word)) {
        assertTrue("$word -> $variant", OttomanToggles.key(variant) != OttomanToggles.key(word))
      }
    }
    assertEquals(emptyList<String>(), OttomanToggles.variants("كه"))
    assertFalse("اىله" in OttomanToggles.variants("ایله"))
    assertFalse("ایلة" in OttomanToggles.variants("ایله"))
    assertFalse("ایتمك" in OttomanToggles.variants("ایتمک"))
  }

  @Test
  fun keyFoldsAsTheLexiconDoes() {
    assertEquals(OttomanToggles.key("که"), OttomanToggles.key("كه"))
    assertEquals(OttomanToggles.key("کة"), OttomanToggles.key("که"))
    assertEquals(OttomanToggles.key("ايله"), OttomanToggles.key("ایله"))
    assertEquals(OttomanToggles.key("اىله"), OttomanToggles.key("ایله"))
    assertEquals(OttomanToggles.key("گوزل"), OttomanToggles.key("کوزل"))
    assertEquals(OttomanToggles.key("أمر"), OttomanToggles.key("امر"))
    // Harakat, tatweel and the zero-width non-joiner spell no letter.
    assertEquals("کتاب", OttomanToggles.key("كِتـاب‌"))
    // Letters of the measured confusions stay apart.
    assertTrue(OttomanToggles.key("ایچون") != OttomanToggles.key("ایجون"))
  }

  @Test
  fun keyMatchesTheSharedPackKeyVector() {
    val tsv = javaClass.getResource("/ota/pack_keys.tsv")!!.readText()

    fun text(hex: String): String = hex.split(' ').filter { it.isNotBlank() }.map { it.toInt(16).toChar() }.joinToString("")
    var rows = 0
    for (row in tsv.lines().filter { it.isNotBlank() && !it.startsWith("#") }) {
      val cols = row.split('\t')
      assertEquals(cols[2], text(cols[1]), OttomanToggles.key(text(cols[0])))
      rows++
    }
    assertTrue(rows >= 20)
    // A decomposed hamza composes with its letter, so مسئله typed as ی + ٔ is not مسیله.
    assertEquals(OttomanToggles.key("مسئله"), OttomanToggles.key("مسیٔله"))
    assertTrue(OttomanToggles.key("مسیٔله") != OttomanToggles.key("مسیله"))
    // اجزاء and اجزا are one word to the lexicon.
    assertEquals(OttomanToggles.key("اجزا"), OttomanToggles.key("اجزاء"))
  }

  @Test
  fun measuredConfusionsComeFirst() {
    // چ read as ج is the most frequent confusion measured on the scanner's output (82 of 619).
    assertEquals("ایچون", OttomanToggles.variants("ایجون").first())
    // ق read as ف (10), ر read as ز (9).
    assertEquals("چوق", OttomanToggles.variants("چوف").first { it.startsWith("چو") })
    assertTrue("قول" in OttomanToggles.variants("فول"))
    assertEquals("ری", OttomanToggles.variants("زی").first())
    // The Arabic ye the recognizer writes takes the dot-group swaps, ب first (ب read as ی: 6).
    assertEquals("بر", OttomanToggles.variants("ير").first())
    assertTrue("بر" in OttomanToggles.variants("ىر"))
  }

  @Test
  fun dotGroupVariants() {
    val variants = OttomanToggles.variants("بن")
    // One change first, the swaps seen most often first (ب read for ی 13 times, ن read for ت 8
    // times), equally frequent ones in reading order; then two changes.
    assertEquals(listOf("ین", "بت", "نن", "تن", "بث", "بی", "ثن", "بب"), variants.take(8))
    assertEquals(5 * 5 - 1, variants.size)
    assertEquals(variants.size, variants.toSet().size)
    // A letter outside every group has no variants.
    assertEquals(emptyList<String>(), OttomanToggles.variants("ال"))
  }

  @Test
  fun capped() {
    val word = "بتثنبتثن"
    val all = OttomanToggles.variants(word)
    assertEquals(64, all.size)
    assertFalse(word in all)
    assertEquals(all.take(10), OttomanToggles.variants(word, max = 10))
    assertEquals(emptyList<String>(), OttomanToggles.variants(word, max = 0))
  }
}
