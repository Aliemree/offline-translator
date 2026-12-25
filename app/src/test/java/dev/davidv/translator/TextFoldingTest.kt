package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TextFoldingTest {
  private val turkish = Locale.forLanguageTag("tr")

  @Test
  fun `Turkish UI upper-cases i with a dot`() {
    assertEquals("İNGİLİZCE", "İngilizce".uppercaseForUi(turkish))
    assertEquals("İTALYANCA", "İtalyanca".uppercaseForUi(turkish))
  }

  @Test
  fun `English UI keeps the plain capital I`() {
    assertEquals("ENGLISH", "English".uppercaseForUi(Locale.ENGLISH))
  }

  @Test
  fun `lower-case query finds a name that starts with a dotted capital`() {
    assertTrue(matchesSearch("ingiliz", "İngilizce"))
    assertTrue(matchesSearch("İngiliz", "İngilizce"))
    assertTrue(matchesSearch("INGILIZ", "İngilizce"))
  }

  @Test
  fun `query without diacritics finds the accented name`() {
    assertTrue(matchesSearch("turk", "Türkçe"))
    assertTrue(matchesSearch("turkce", "Türkçe"))
    assertTrue(matchesSearch("Ispanyolca", "İspanyolca"))
    assertTrue(matchesSearch("isvec", "İsveççe"))
    assertTrue(matchesSearch("cince", "Çince"))
    assertTrue(matchesSearch("dogu", "Doğu"))
  }

  @Test
  fun `dotless i in the query matches dotted i in the name and back`() {
    assertTrue(matchesSearch("kırgız", "Kirgiz"))
    assertTrue(matchesSearch("kirgiz", "Kırgızca"))
  }

  @Test
  fun `blank query matches everything and unrelated text does not match`() {
    assertTrue(matchesSearch("  ", "İngilizce"))
    assertFalse(matchesSearch("alman", "İngilizce", "English", "en"))
  }

  @Test
  fun `any field can match`() {
    assertTrue(matchesSearch("engl", "İngilizce", "English", "en"))
  }

  @Test
  fun `Arabic and Persian letter forms of an Ottoman text match each other`() {
    // Persian keyboard kaf and yeh against a layer with Arabic kaf and Persian yeh, and back.
    assertTrue(matchesSearch("ممالک", "ممالك"))
    assertTrue(matchesSearch("عثمانيه", "دولت عثمانیه"))
    assertTrue(matchesSearch("عيسى", "عیسی"))
    // A zero-width non-joiner and a kashida do not change the word.
    assertTrue(matchesSearch("میشود", "می\u200Cشود"))
    assertTrue(matchesSearch("دولت", "دولـــت"))
    assertEquals("کی", searchFold("ك\u200Cي"))
  }
}
