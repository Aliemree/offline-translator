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
    assertEquals("İSTANBUL şiir şeker", normalize(raw, "tr").text)
    assertEquals("ĠSTANBUL ġiir Ģeker", normalize(raw, "en").text)
  }

  @Test
  fun repairedTurkishGlyphTakesTheCaseOfItsWord() {
    assertEquals("ŞAN: I", normalize(line("ġAN: I")).text)
    assertEquals("TANRILAR DERNEĞİNDE", normalize(line("TANRILAR DERNEĞĠNDE")).text)
    assertEquals("GİRİŞİ", normalize(line("GĠRĠġĠ")).text)
    assertEquals("anlaşılıyor", normalize(line("anlaĢılıyor")).text)
    assertEquals("Başka", normalize(line("BaĢka")).text)
    assertEquals("İthaka", normalize(line("Ġthaka")).text)
    assertEquals("İN", normalize(line("ĠN")).text)
  }

  @Test
  fun wordStartingWithARepairedGlyphTakesItsCaseFromTheLine() {
    assertEquals("bir şimdi dedi", normalize(line("bir Ģimdi dedi")).text)
    assertEquals("bir şimdi dedi", normalize(line("bir ġimdi dedi")).text)
    assertEquals("Geldi. Şimdi gitti.", normalize(line("Geldi. ġimdi gitti.")).text)
    assertEquals("Geldi.\" Şimdi", normalize(line("Geldi.\" Ģimdi")).text)
    // A capital İ never needs to be lowercased: fonts emit a broken glyph only for the capital.
    assertEquals("bir İthaka gemisi", normalize(line("bir Ġthaka gemisi")).text)
  }

  @Test
  fun lineStartUsesThePageEvidenceAndOtherwiseTheGlyph() {
    val page = TextNormalizer.turkishGlyphCases(listOf("ġAN: I", "anlaĢılıyor", "BaĢka"))
    assertEquals(mapOf('ġ' to true, 'Ģ' to false), page)
    assertEquals("şu adam", TextNormalizer.normalizeLine(line("Ģu adam"), "tr", turkishGlyphCases = page)!!.text)
    assertEquals("Şimdi", TextNormalizer.normalizeLine(line("ġimdi"), "tr", turkishGlyphCases = page)!!.text)
    assertEquals("Şu adam", normalize(line("Ģu adam")).text)
    assertEquals("şimdi", normalize(line("ġimdi")).text)
    // A quote or dash before the word decides nothing on its own.
    assertEquals("dedi: «şu", TextNormalizer.normalizeLine(line("dedi: «Ģu"), "tr", turkishGlyphCases = page)!!.text)
  }

  @Test
  fun lineAfterAWordSplitByAHyphenContinuesThatWord() {
    assertTrue(TextNormalizer.endsWithWordHyphen("anla-"))
    assertFalse(TextNormalizer.endsWithWordHyphen("1914 -"))
    assertEquals("şılıyor", TextNormalizer.normalizeLine(line("Ģılıyor"), "tr", continuesWord = true)!!.text)
    assertEquals("ŞILIYOR", TextNormalizer.normalizeLine(line("ĢILIYOR"), "tr", continuesWord = true)!!.text)
  }

  @Test
  fun repairedTurkishGlyphKeepsItsSourceCaseWhenTheWordDoesNotDecide() {
    // A lone glyph, a capital followed by the glyph, and mixed case give no reliable case.
    assertEquals("ş", normalize(line("ġ")).text)
    assertEquals("Aş", normalize(line("Aġ")).text)
    assertEquals("ŞeKER", normalize(line("ĢeKER")).text)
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
  fun rtlRunsStoredLeftToRightAreReadFromTheirPositions() {
    // "שלום עולם. זה ספר." as the Android PDF writer stores it: each bidi run in logical order, the
    // runs from left to right: "." | "זה ספר" | " ." | "שלום עולם".
    val stored = ".\u05D6\u05D4 \u05E1\u05E4\u05E8 .\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD"
    val x0 = listOf(0f, 60f, 50f, 40f, 30f, 20f, 10f, 70f, 80f, 170f, 160f, 150f, 140f, 130f, 120f, 110f, 100f, 90f)
    val result = normalize(line(stored, x0), "he")
    assertEquals("\u05E9\u05DC\u05D5\u05DD \u05E2\u05D5\u05DC\u05DD. \u05D6\u05D4 \u05E1\u05E4\u05E8.", result.text)
    assertEquals(listOf(170f, 160f, 150f, 140f, 130f, 120f, 110f, 100f, 90f, 80f, 70f, 60f, 50f, 40f, 30f, 20f, 10f, 0f), result.charX0)
  }

  @Test
  fun missingSpaceAtARunBoundaryIsRestored() {
    // "בשנת 1948 נוסד" stored without the space glyphs around the number; the gaps are 0.5 em.
    val stored = "\u05D1\u05E9\u05E0\u05EA1948\u05E0\u05D5\u05E1\u05D3"
    val x0 = listOf(130f, 120f, 110f, 100f, 50f, 60f, 70f, 80f, 30f, 20f, 10f, 0f)
    val result = normalize(line(stored, x0), "he")
    assertEquals("\u05D1\u05E9\u05E0\u05EA 1948 \u05E0\u05D5\u05E1\u05D3", result.text)
    assertEquals(result.text.length, result.charX0.size)
    // The inserted spaces cover the gaps: 90..100 before the number, 40..50 after it.
    assertEquals(90f, result.charX0[4])
    assertEquals(100f, result.charX1[4])
    assertEquals(40f, result.charX0[9])
    assertEquals(50f, result.charX1[9])
  }

  @Test
  fun noMissingSpaceBeforePunctuationOrBesideBrackets() {
    // Every gap below is 0.8 em, but none of them stands for a missing space.
    val comma = "\u05D0\u05D1,"
    assertEquals(comma, normalize(line(comma, listOf(40f, 30f, 10f)), "he").text)
    val bracket = "\u05D0\u05D1[12]"
    assertEquals(bracket, normalize(line(bracket, listOf(80f, 70f, 50f, 30f, 40f, 10f)), "he").text)
  }

  @Test
  fun vowelMarkStoredBeforeItsLetterIsReadLastWithoutSpace() {
    // The mark forms a cluster of its own, 0.8 em left of the letters; it gets no space.
    val mark = "\u05B8\u05D0\u05D1"
    assertEquals("\u05D0\u05D1\u05B8", normalize(line(mark, listOf(10f, 40f, 30f)), "he").text)
  }

  @Test
  fun numbersAndLatinRunsFollowTheBidiAlgorithmInEveryStorageOrder() {
    // Positions are the visual slots the Unicode bidi algorithm gives each logical character.
    val cases =
      listOf(
        "עמודים 12, 14" to listOf(120f, 110f, 100f, 90f, 80f, 70f, 60f, 40f, 50f, 30f, 20f, 0f, 10f),
        "בשנים 1948 - 1950" to listOf(160f, 150f, 140f, 130f, 120f, 110f, 70f, 80f, 90f, 100f, 60f, 50f, 40f, 0f, 10f, 20f, 30f),
        "ביקר ב Paris 2024 בקיץ" to
          listOf(210f, 200f, 190f, 180f, 170f, 160f, 150f, 50f, 60f, 70f, 80f, 90f, 100f, 110f, 120f, 130f, 140f, 40f, 30f, 20f, 10f, 0f),
        "גרסה Windows 10, 11 תומכת" to
          listOf(
            240f, 230f, 220f, 210f, 200f, 60f, 70f, 80f, 90f, 100f, 110f, 120f, 130f, 140f, 150f, 160f, 170f, 180f, 190f, 50f, 40f, 30f,
            20f, 10f, 0f,
          ),
        "ثمن 1,000 دينار" to listOf(140f, 130f, 120f, 110f, 60f, 70f, 80f, 90f, 100f, 50f, 40f, 30f, 20f, 10f, 0f),
        "الساعة 12:30 مساء" to listOf(160f, 150f, 140f, 130f, 120f, 110f, 100f, 50f, 60f, 70f, 80f, 90f, 40f, 30f, 20f, 10f, 0f),
      )
    for ((logical, x0) in cases) {
      val language = if (logical.any { it in '\u0600'..'\u06FF' }) "ar" else "he"
      assertEquals("stored in logical order", logical, normalize(line(logical, x0), language).text)
      val visualOrder = logical.indices.sortedBy { x0[it] }
      val visual = String(CharArray(logical.length) { logical[visualOrder[it]] })
      assertEquals("stored in visual order", logical, normalize(line(visual, visualOrder.map { x0[it] }), language).text)
    }
  }

  @Test
  fun latinHeavyLineOfARightToLeftPageIsReorderedUnderThePageDirection() {
    // "הספר Harry Potter נמכר" as drawn on a Hebrew page, stored left to right in visual order.
    val visual = "\u05E8\u05DB\u05DE\u05E0 Harry Potter \u05E8\u05E4\u05E1\u05D4"
    val result = TextNormalizer.normalizeLine(line(visual), "he", rightToLeftPage = true)!!
    assertEquals("\u05D4\u05E1\u05E4\u05E8 Harry Potter \u05E0\u05DE\u05DB\u05E8", result.text)
    assertEquals(result.text.length, result.charX0.size)
    // The first logical letter is the rightmost glyph.
    assertEquals(210f, result.charX0.first())
  }

  @Test
  fun hebrewWordQuotedOnAnEnglishPageReadsInLogicalOrder() {
    // "The word שלום means peace" drawn left to right, the Hebrew word stored as drawn.
    val visual = "The word \u05DD\u05D5\u05DC\u05E9 means peace"
    val expected = "The word \u05E9\u05DC\u05D5\u05DD means peace"
    assertEquals(expected, TextNormalizer.normalizeLine(line(visual), "en", rightToLeftPage = false)!!.text)
    // Without the page direction the line's own majority, left to right, gives the same result.
    assertEquals(expected, TextNormalizer.normalizeLine(line(visual), "en")!!.text)
  }

  @Test
  fun looseLatinLetterSpacingOnAnEnglishPageGetsNoSpaces() {
    // Letters 0.5 em apart beside a Hebrew word: only the gap next to the Hebrew word may be a space.
    val visual = "word \u05D0\u05D1"
    val x0 = listOf(0f, 16f, 32f, 48f, 64f, 80f, 90f)
    assertEquals("word \u05D1\u05D0", TextNormalizer.normalizeLine(line(visual, x0), "en", rightToLeftPage = false)!!.text)
  }

  @Test
  fun ligaturesBecomeLettersThatShareTheGlyphBox() {
    val result = normalize(line("The \uFB01rst"), "en")
    assertEquals("The first", result.text)
    assertEquals(listOf(0f, 10f, 20f, 30f, 40f, 45f, 50f, 60f, 70f), result.charX0)
    assertEquals(listOf(10f, 20f, 30f, 40f, 45f, 50f, 60f, 70f, 80f), result.charX1)
    assertEquals("office staff flow", normalize(line("o\uFB03ce sta\uFB00 \uFB02ow"), "en").text)
    assertEquals("affluent first", normalize(line("a\uFB04uent \uFB01rst"), "en").text)
  }

  @Test
  fun glyphSizesAndBaselinesStayWithTheirCharacters() {
    // "ş" stored as s + combining cedilla, a ligature, and a small raised "2" at the end.
    val text = "s\u0327ehir \uFB01l2"
    val raw =
      line(text).copy(
        charSize = List(text.length) { if (it == text.lastIndex) 7f else 12f },
        charBaseline = List(text.length) { if (it == text.lastIndex) 6f else 10f },
      )
    val result = normalize(raw, "tr")
    assertEquals("şehir fil2", result.text)
    assertEquals(result.text.length, result.charSize.size)
    assertEquals(result.text.length, result.charBaseline.size)
    assertEquals(7f, result.charSize.last())
    assertEquals(6f, result.charBaseline.last())
    assertTrue(result.charSize.dropLast(1).all { it == 12f })
  }

  @Test
  fun lineWithoutGlyphMetricsKeepsNone() {
    val result = normalize(line("abc"))
    assertTrue(result.charSize.isEmpty())
    assertTrue(result.charBaseline.isEmpty())
  }

  @Test
  fun leftToRightLineKeepsItsStoredOrder() {
    // A raised footnote mark stored after its word but placed further left stays where it is.
    val text = "word2 next"
    val x0 = listOf(0f, 10f, 20f, 30f, 5f, 50f, 60f, 70f, 80f, 90f)
    val result = normalize(line(text, x0), "en")
    assertEquals(text, result.text)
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
    assertEquals(LineJoin.NONE, TextNormalizer.joinKind("其の時", "ゆつくり"))
    assertEquals(LineJoin.NONE, TextNormalizer.joinKind("だか", "ら。」"))
    assertEquals(LineJoin.SPACE, TextNormalizer.joinKind("서울에", "갔다"))
    assertEquals(LineJoin.SPACE, TextNormalizer.joinKind("其の時", "Tokyo"))
  }

  @Test
  fun unicodeHyphensJoinLikeTheAsciiHyphen() {
    for (hyphen in listOf('\u2010', '\u2011')) {
      assertEquals(LineJoin.DROP_HYPHEN, TextNormalizer.joinKind("büyük ev$hyphen", "lerde"))
      assertEquals(LineJoin.KEEP_HYPHEN, TextNormalizer.joinKind("1914$hyphen", "1918"))
      assertEquals(LineJoin.SPACE, TextNormalizer.joinKind("sayfa $hyphen", "devam"))
    }
  }

  @Test
  fun rtlDetection() {
    assertTrue(TextNormalizer.isRtl("\u05E9\u05DC\u05D5\u05DD abc"))
    assertFalse(TextNormalizer.isRtl("abc def \u05E9"))
    assertFalse(TextNormalizer.isRtl("123 ..."))
  }

  @Test
  fun hebrewMarksStoredBeforeTheirLetterJoinThatLetter() {
    // "בודה שֵׁם," as a Chrome PDF stores it: each mark comes before its letter and carries the
    // advance width, while the letter itself has zero width at the mark's place. NFC puts the
    // marks in canonical order (tsere before the shin dot).
    val text = "\u05D1\u05D5\u05D3\u05D4 \u05C1\u05B5\u05E9\u05DD ,"
    val x0 = listOf(308.4f, 305.1f, 300.0f, 294.3f, 290.0f, 266.7f, 259.1f, 260.7f, 253.5f, 250.8f, 247.0f)
    val x1 = listOf(313.4f, 308.3f, 305.1f, 300.0f, 294.3f, 266.7f, 266.7f, 260.7f, 259.1f, 253.5f, 250.8f)
    val raw = RawLine(text, 247f, 0f, 313.4f, 12f, 11f, 10f, x0, x1)
    val result = TextNormalizer.normalizeLine(raw, "he", rightToLeftPage = true)!!
    assertEquals("\u05D1\u05D5\u05D3\u05D4 \u05E9\u05B5\u05C1\u05DD ,", result.text)
  }

  @Test
  fun hebrewMarksAfterTheirLetterStayThere() {
    // "שֵׁם" stored in logical order, each mark after its letter and drawn over it. NFC puts the
    // marks in canonical order (tsere before the shin dot).
    val text = "\u05E9\u05B5\u05C1\u05DD"
    val x0 = listOf(30f, 31f, 38f, 20f)
    val x1 = listOf(40f, 31f, 38f, 30f)
    val raw = RawLine(text, 20f, 0f, 40f, 12f, 12f, 10f, x0, x1)
    assertEquals("\u05E9\u05B5\u05C1\u05DD", TextNormalizer.normalizeLine(raw, "he", rightToLeftPage = true)!!.text)
  }

  @Test
  fun damagedGlyphsNeedTenAndOnePercentOfLetters() {
    val word = "uroczystości "
    assertTrue(TextNormalizer.hasDamagedGlyphs(listOf((word + "\uFFFD").repeat(10))))
    assertTrue(TextNormalizer.hasDamagedGlyphs(listOf(("\uF769" + word).repeat(10))))
    // One replaced ornament on a full page, as in a sound book, is no damage.
    assertFalse(TextNormalizer.hasDamagedGlyphs(listOf(word.repeat(100) + "\uFFFD")))
    assertFalse(TextNormalizer.hasDamagedGlyphs(listOf(word.repeat(200) + "\uFFFD".repeat(10))))
  }

  @Test
  fun zeroWidthLigatureLetterStoredFirstFollowsItsPartner() {
    // "عند إلا" and "الملوك" as a Chrome PDF stores them: the second letter of the lam-alef and
    // lam-meem ligatures comes first, with zero width at the right edge of the lam that carries
    // the glyph. Edges are taken from an Arabic Sindbad print.
    val illa = "\u0020\u0625\u0627\u0644\u0020\u0639\u0646\u062F"
    val illaX0 = listOf(207.13f, 203.92f, 203.91f, 198.14f, 194.71f, 189.57f, 186.31f, 181.83f)
    val illaX1 = listOf(210.56f, 207.13f, 203.91f, 203.91f, 198.14f, 194.71f, 189.58f, 186.31f)
    val first =
      TextNormalizer.normalizeLine(
        RawLine(illa, 181.83f, 0f, 210.56f, 12f, 10.99f, 10f, illaX0, illaX1),
        "ar",
        rightToLeftPage = true,
      )!!
    assertEquals("\u0625\u0644\u0627 \u0639\u0646\u062F", first.text)
    val kings = "\u0627\u0645\u0644\u0644\u0648\u0643"
    val kingsX0 = listOf(175.18f, 175.18f, 171.08f, 168.52f, 164.23f, 159.04f)
    val kingsX1 = listOf(178.39f, 175.18f, 175.18f, 171.08f, 168.52f, 165.03f)
    val second =
      TextNormalizer.normalizeLine(
        RawLine(kings, 159.04f, 0f, 178.39f, 12f, 10.99f, 10f, kingsX0, kingsX1),
        "ar",
        rightToLeftPage = true,
      )!!
    assertEquals("\u0627\u0644\u0645\u0644\u0648\u0643", second.text)
  }

  @Test
  fun zeroWidthLetterStoredAfterItsPartnerStays() {
    // "لا" stored in logical order: the lam carries the glyph, the alef follows with zero width.
    val text = "\u0644\u0627"
    val raw = RawLine(text, 198.14f, 0f, 203.91f, 12f, 10.99f, 10f, listOf(198.14f, 198.14f), listOf(203.91f, 198.14f))
    assertEquals(text, TextNormalizer.normalizeLine(raw, "ar", rightToLeftPage = true)!!.text)
  }

  @Test
  fun bulletsFromSymbolFontsAreNoDamage() {
    val item = "\uF0B7 Madde metni burada yer alır ve devam eder.\n"
    assertFalse(TextNormalizer.hasDamagedGlyphs(listOf(item.repeat(30))))
    assertFalse(TextNormalizer.hasDamagedGlyphs(List(20) { "\uF0A7 Bir iki üç dört beş altı yedi sekiz dokuz on" }))
  }

  /** Rows of the presentation-form table shared with the Rust folding table. */
  private fun presentationFormRows(): List<Pair<Char, String>> {
    val stream = javaClass.getResourceAsStream("/ota/presentation_forms.tsv")!!
    return stream.bufferedReader(Charsets.UTF_8).readLines().filter { it.isNotBlank() }.map { row ->
      val (form, letters) = row.split('\t')
      form.toInt(16).toChar() to letters.split(' ').map { it.toInt(16).toChar() }.joinToString("")
    }
  }

  @Test
  fun presentationFormsFoldToBaseLetters() {
    val rows = presentationFormRows()
    assertEquals(731, rows.size)
    val table = rows.toMap()
    for ((form, letters) in rows) assertEquals("U+%04X".format(form.code), letters, TextNormalizer.foldPresentationForms(form.toString()))
    // Every other code point of both blocks (U+FEFF, U+FD3E, unassigned ones) stays as it is.
    for (code in (0xFB50..0xFDFF) + (0xFE70..0xFEFF)) {
      if (code.toChar() !in table) {
        assertEquals(
          "U+%04X".format(code),
          code.toChar().toString(),
          TextNormalizer.foldPresentationForms(code.toChar().toString()),
        )
      }
    }
    // "كتاب" stored as shaped glyphs in visual order: beh final, alef final, teh medial, kaf initial.
    val visual = "ﺐﺎﺘﻛ"
    val result = normalize(line(visual), "ota")
    assertEquals("كتاب", result.text)
    assertEquals(listOf(30f, 20f, 10f, 0f), result.charX0)
  }

  @Test
  fun lamAlefLigatureSplitsEdgeInTwo() {
    // "سلام" shaped and stored in visual order: meem final (0..10), lam-alef final (10..20), seen initial (20..30).
    val result = normalize(line("ﻢﻼﺳ"), "ota")
    assertEquals("سلام", result.text)
    assertEquals(result.text.length, result.charX0.size)
    assertEquals(result.text.length, result.charX1.size)
    // The ligature's box is shared out in reading order: lam on the right half, alef on the left half.
    assertEquals(listOf(20f, 15f, 10f, 0f), result.charX0)
    assertEquals(listOf(30f, 20f, 15f, 10f), result.charX1)
  }

  @Test
  fun isolatedHarakatFormsStayWithTheirLetter() {
    // "بَّت" shaped and stored left to right as drawn: teh final (0..10), then the shadda and fatha
    // isolated forms (U+FE7C, U+FE76) stored before the beh initial they sit on (10..20), as some
    // writers store marks. Read as letters, the marks would be ordered by their own boxes and lead
    // the word.
    val visual = "ﺖﹼﹶﺑ"
    val x0 = listOf(0f, 12f, 12f, 10f)
    val raw = line(visual, x0).copy(charX1 = listOf(10f, 18f, 18f, 20f))
    val result = TextNormalizer.normalizeLine(raw, "ota", rightToLeftPage = true)!!
    assertEquals(java.text.Normalizer.normalize("بَّت", java.text.Normalizer.Form.NFC), result.text)
    assertEquals(result.text.length, result.charX0.size)
    // The beh keeps its own box and the teh stays on the left.
    assertEquals(10f, result.charX0[0])
    assertEquals(0f, result.charX0.last())
  }

  @Test
  fun mixedOttomanLatinLineKeepsDigitRunsAndBoxes() {
    // "سنه ١٣٢٦ Paris" on a right-to-left page, stored left to right as drawn, the word "سنه" in
    // shaped glyphs (heh final, noon medial, seen initial).
    val visual = "Paris \u0661\u0663\u0662\u0666 \uFEEA\uFEE8\uFEB3"
    val result = TextNormalizer.normalizeLine(line(visual), "ota", rightToLeftPage = true)!!
    assertEquals("\u0633\u0646\u0647 \u0661\u0663\u0662\u0666 Paris", result.text)
    assertEquals(result.text.length, result.charX0.size)
    // The digit run reads left to right: its first digit is its leftmost glyph.
    assertEquals(listOf(60f, 70f, 80f, 90f), (4 until 8).map { result.charX0[it] })
    // Every letter keeps the box of the glyph it came from, inside the line.
    assertEquals(listOf(130f, 120f, 110f), result.charX0.take(3))
    assertEquals(listOf(0f, 10f, 20f, 30f, 40f), result.charX0.takeLast(5))
    result.text.indices.forEach {
      assertTrue(result.charX0[it] >= 0f && result.charX1[it] <= visual.length * 10f && result.charX0[it] < result.charX1[it])
    }

    // ASCII digits between Ottoman words: "سنه 1326 ده Paris". (Right beside a Latin word they
    // would be drawn the same for "سنه 1326 Paris" and "سنه Paris 1326", so that order is not
    // decidable from the page.)
    val ascii = "Paris \u0647\u062F 1326 \u0647\u0646\u0633"
    val asciiResult = TextNormalizer.normalizeLine(line(ascii), "ota", rightToLeftPage = true)!!
    assertEquals("\u0633\u0646\u0647 1326 \u062F\u0647 Paris", asciiResult.text)
    assertEquals(listOf(90f, 100f, 110f, 120f), (4 until 8).map { asciiResult.charX0[it] })
  }

  @Test
  fun latinLineUnchanged() {
    val text = "Paris 1326 sene"
    val result = normalize(line(text), "ota")
    assertEquals(text, result.text)
    assertEquals(line(text).charX0, result.charX0)
    assertEquals(line(text).charX1, result.charX1)
    // A logical Arabic-script line without presentation forms keeps its letters and boxes too.
    val logical = "سنه"
    val x0 = listOf(20f, 10f, 0f)
    val arabic = normalize(line(logical, x0), "ota")
    assertEquals(logical, arabic.text)
    assertEquals(x0, arabic.charX0)
  }
}
