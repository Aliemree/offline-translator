package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormalizerTest {
  private fun line(
    text: String,
    x0: List<Float> = text.indices.map { it * 10f },
  ): RawLine =
    RawLine(
      text = text,
      x0 = 0f,
      y0 = 0f,
      x1 = text.length * 10f,
      y1 = 12f,
      fontSize = 12f,
      baseline = 10f,
      charX0 = x0,
      charX1 = x0.map { it + 10f },
    )

  private fun normalize(
    raw: RawLine,
    language: String? = "tr",
  ): RawLine {
    val result = TextNormalizer.normalizeLine(raw, language)!!
    assertEquals(result.text.length, result.charX0.size)
    assertEquals(result.text.length, result.charX1.size)
    return result
  }

  @Test
  fun nfcComposesAndMergesPositions() {
    val result = normalize(line("s\u0327ehir", listOf(0f, 0f, 10f, 20f, 30f, 40f)))
    assertEquals("şehir", result.text)
    assertEquals(listOf(0f, 10f, 20f, 30f, 40f), result.charX0)
    assertEquals(listOf(10f, 20f, 30f, 40f, 50f), result.charX1)
  }

  @Test
  fun replacementCharacterDropped() {
    val result = normalize(line("ab\uFFFDc"))
    assertEquals("abc", result.text)
    assertEquals(listOf(0f, 10f, 30f), result.charX0)
  }

  @Test
  fun midLineSoftHyphenDroppedTrailingKept() {
    assertEquals("kelime", normalize(line("ke\u00ADlime")).text)
    assertEquals("kel\u00AD", normalize(line("kel\u00AD")).text)
  }

  @Test
  fun turkishGlyphRepairOnlyForTurkishBooks() {
    val raw = line("ĠSTANBUL ġiir Ģeker")
    assertEquals("İSTANBUL şiir Şeker", normalize(raw, "tr").text)
    assertEquals("ĠSTANBUL ġiir Ģeker", normalize(raw, "en").text)
  }

  @Test
  fun quotesUnified() {
    assertEquals("\"Evet\" dedi, 'hayır'.", normalize(line("“Evet” dedi, ‘hayır’.")).text)
    assertEquals("«Söz»", normalize(line("«Söz»")).text)
  }

  @Test
  fun visualRtlLineReversedToLogical() {
    // Visual order, left to right: "12 " then the Hebrew word "shalom" drawn right to left.
    val visual = "12 \u05DD\u05D5\u05DC\u05E9"
    val result = normalize(line(visual), "he")
    assertEquals("\u05E9\u05DC\u05D5\u05DD 12", result.text)
    assertEquals(listOf(60f, 50f, 40f, 30f, 20f, 0f, 10f), result.charX0)
    assertEquals(listOf(70f, 60f, 50f, 40f, 30f, 10f, 20f), result.charX1)
  }

  @Test
  fun visualRtlLineKeepsEmbeddedLatinWordOrder() {
    val visual = "ab cd \u05DD\u05D5\u05DC\u05E9"
    assertEquals("\u05E9\u05DC\u05D5\u05DD ab cd", normalize(line(visual), "he").text)
  }

  @Test
  fun logicalRtlLineUntouched() {
    val logical = "\u05E9\u05DC\u05D5\u05DD 12"
    val x0 = listOf(60f, 50f, 40f, 30f, 20f, 0f, 10f)
    val result = normalize(line(logical, x0), "he")
    assertEquals(logical, result.text)
    assertEquals(x0, result.charX0)
  }

  @Test
  fun surrogatePairsStayIntactWhenReversed() {
    val visual = "\uD835\uDC00 \u05DD\u05D5\u05DC\u05E9"
    val x0 = listOf(0f, 0f, 10f, 20f, 30f, 40f, 50f)
    val result = normalize(line(visual, x0), "he")
    assertEquals("\u05E9\u05DC\u05D5\u05DD \uD835\uDC00", result.text)
    assertEquals(listOf(50f, 40f, 30f, 20f, 10f, 0f, 0f), result.charX0)
  }

  @Test
  fun edgesTrimmed() {
    val result = normalize(line("  ev  "))
    assertEquals("ev", result.text)
    assertEquals(listOf(20f, 30f), result.charX0)
  }

  @Test
  fun blankLineIsNull() {
    assertNull(TextNormalizer.normalizeLine(line("  \uFFFD "), "tr"))
  }

  @Test
  fun joinKinds() {
    assertEquals(LineJoin.DROP_HYPHEN, TextNormalizer.joinKind("büyük ev-", "lerde"))
    assertEquals(LineJoin.KEEP_HYPHEN, TextNormalizer.joinKind("Ali-", "Veli"))
    assertEquals(LineJoin.SPACE, TextNormalizer.joinKind("sayfa -", "devam"))
    assertEquals(LineJoin.KEEP_HYPHEN, TextNormalizer.joinKind("1914-", "1918"))
    assertEquals(LineJoin.DROP_HYPHEN, TextNormalizer.joinKind("kel\u00AD", "Ime"))
    assertEquals(LineJoin.SPACE, TextNormalizer.joinKind("son.", "Yeni"))
    assertEquals(LineJoin.KEEP_HYPHEN, TextNormalizer.joinKind("Uta-", "Napiştim"))
    assertEquals(LineJoin.DROP_HYPHEN, TextNormalizer.joinKind("İstan-", "bul'a"))
  }

  @Test
  fun rtlDetection() {
    assertTrue(TextNormalizer.isRtl("\u05E9\u05DC\u05D5\u05DD abc"))
    assertFalse(TextNormalizer.isRtl("abc def \u05E9"))
    assertFalse(TextNormalizer.isRtl("123 ..."))
  }
}
