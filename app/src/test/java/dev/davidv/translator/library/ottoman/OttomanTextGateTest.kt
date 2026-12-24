package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.TextLine
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OttomanTextGateTest {
  private val words = listOf("بو", "کتاب", "عثمانلی", "لسانیله", "یازلمشدر", "مملکتک", "احوالنی", "بیان", "ایدر")

  private fun line(text: String): TextLine {
    val x0 = text.indices.map { 1000f - (it + 1) * 10f }
    return TextLine(text, PdfRect(1000f - text.length * 10f, 0f, 1000f, 12f), 12f, 10f, 0, x0, x0.map { it + 10f })
  }

  private fun page(vararg lines: String): PageText = PageText(0, PageOrigin.TEXT, lines.map { line(it) }, emptyList())

  /** Exactly [letters] Arabic letters in words of five letters. */
  private fun arabicLetters(letters: Int): String =
    (0 until letters).map { "بکتاب"[it % 5] }.chunked(5).joinToString(" ") { it.joinToString("") }

  @Test
  fun cleanOttomanPagePasses() {
    val result = OttomanTextGate.check(page(words.joinToString(" "), words.reversed().joinToString(" ")), null)
    assertEquals(1f, result.arabicShare, 0f)
    assertEquals(0f, result.badShare, 0f)
    assertNull(result.lexiconHit)
    assertTrue(result.passed)
    // The result is stored with the page text, so it round-trips through JSON.
    assertEquals(result, Json.decodeFromString(GateResult.serializer(), Json.encodeToString(GateResult.serializer(), result)))
  }

  @Test
  fun privateUseAreaPageFails() {
    // 97 letters and 3 private use glyphs, as a broken font map leaves them: 3 % of the characters.
    val text = arabicLetters(97) + ""
    val result = OttomanTextGate.check(page(text), null)
    assertEquals(0.03f, result.badShare, 1e-6f)
    assertFalse(result.passed)
    // U+FFFD counts the same way; 2 % still passes.
    val two = OttomanTextGate.check(page(arabicLetters(98) + "�"), null)
    assertEquals(0.02f, two.badShare, 1e-6f)
    assertTrue(two.passed)
  }

  @Test
  fun latinPageFailsArabicShare() {
    // The hidden OCR layer of a scanned Ottoman book read as Latin text.
    val result = OttomanTextGate.check(page("Bu kitab Osmanli lisaniyla yazilmistir", "ve memleketin ahvalini beyan eder"), null)
    assertEquals(0f, result.arabicShare, 0f)
    assertFalse(result.passed)
    // 69 Arabic letters out of 100 is below the 70 % share; 70 passes.
    assertFalse(OttomanTextGate.check(page(arabicLetters(69) + " " + "a".repeat(31)), null).passed)
    assertTrue(OttomanTextGate.check(page(arabicLetters(70) + " " + "a".repeat(30)), null).passed)
    // A page without letters has nothing to trust.
    assertFalse(OttomanTextGate.check(page(), null).passed)
  }

  @Test
  fun lexiconMissIsIgnoredWithoutPack() {
    val text = page(words.joinToString(" "))
    val withoutPack = OttomanTextGate.check(text, null)
    assertNull(withoutPack.lexiconHit)
    assertTrue(withoutPack.passed)
    // With a pack the words reach the lookup without punctuation and without empty tokens.
    var asked: List<String>? = null
    val withPack =
      OttomanTextGate.check(page("بو کتاب، عثمانلی؟ ( ١٣٢٦ )")) {
        asked = it
        1f
      }
    assertEquals(listOf("بو", "کتاب", "عثمانلی", "١٣٢٦"), asked)
    assertEquals(1f, withPack.lexiconHit!!, 0f)
    assertTrue(withPack.passed)
  }

  @Test
  fun lowLexiconHitFails() {
    val text = page(words.joinToString(" "))
    val low = OttomanTextGate.check(text) { 0.30f }
    assertEquals(0.30f, low.lexiconHit!!, 0f)
    assertFalse(low.passed)
    assertTrue(OttomanTextGate.check(text) { 0.40f }.passed)
  }
}
