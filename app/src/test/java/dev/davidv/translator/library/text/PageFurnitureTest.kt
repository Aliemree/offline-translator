package dev.davidv.translator.library.text

import dev.davidv.translator.library.reader.PdfRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFurnitureTest {
  private val pageWidth = 600f
  private val pageHeight = 800f

  private fun line(
    text: String,
    x0: Float,
    y0: Float,
    x1: Float = x0 + text.length * 6f,
    fontSize: Float = 12f,
    y1: Float = y0 + fontSize,
    baseline: Float = y1 - fontSize * 0.2f,
  ): RawLine {
    val step = (x1 - x0) / text.length
    return RawLine(
      text = text,
      x0 = x0,
      y0 = y0,
      x1 = x1,
      y1 = y1,
      fontSize = fontSize,
      baseline = baseline,
      charX0 = List(text.length) { x0 + it * step },
      charX1 = List(text.length) { x0 + (it + 1) * step },
    )
  }

  private fun page(
    vararg blocks: List<RawLine>,
    index: Int = 0,
  ): RawPageLayout =
    RawPageLayout(
      pageIndex = index,
      widthPt = pageWidth,
      heightPt = pageHeight,
      imageCoverage = 0f,
      imagePxPerPt = 0f,
      blocks = blocks.map { RawBlock(it) },
    )

  private fun bodyBlock(top: Float = 200f): List<RawLine> =
    (0 until 5).map { line("Body text line number $it of the page.", 72f, top + it * 16f) }

  private fun classify(
    page: RawPageLayout,
    neighbors: List<RawPageLayout> = emptyList(),
    origin: PageOrigin = PageOrigin.TEXT,
  ): ClassifiedPage = PageFurniture.classify(page, neighbors, origin, "en")

  @Test
  fun lineDirectionFollowsTheMajorityOfThePage() {
    // A Hebrew page whose third line has more Latin than Hebrew letters; lines are stored in
    // visual order, left to right.
    val hebrew = "\u05DD\u05D5\u05DC\u05E9 \u05DD\u05DC\u05D5\u05E2 \u05E8\u05E4\u05E1 \u05D4\u05D6"
    val mixed = "\u05E8\u05DB\u05DE\u05E0 Harry Potter \u05E8\u05E4\u05E1\u05D4"
    val result =
      PageFurniture.classify(
        page(listOf(line(hebrew, 72f, 200f), line(hebrew, 72f, 216f), line(mixed, 72f, 232f))),
        emptyList(),
        PageOrigin.TEXT,
        "he",
      )
    assertEquals("\u05D4\u05E1\u05E4\u05E8 Harry Potter \u05E0\u05DE\u05DB\u05E8", result.body[2].text)
  }

  /**
   * A 12 pt body line whose characters at [marks] are set as reference marks: 7 pt glyphs raised
   * by [raise] points.
   */
  private fun markedLine(
    text: String,
    marks: Set<Int>,
    y0: Float = 300f,
    raise: Float = 4f,
    markSize: Float = 7f,
  ): RawLine {
    val plain = line(text, 72f, y0)
    return plain.copy(
      charSize = text.indices.map { if (it in marks) markSize else 12f },
      charBaseline = text.indices.map { if (it in marks) plain.baseline - raise else plain.baseline },
    )
  }

  private fun bodyWith(vararg lines: RawLine): ClassifiedPage = classify(page(bodyBlock(), lines.toList()))

  @Test
  fun raisedMarkInsideALineLeavesTheTextAndBecomesFurniture() {
    val text = "the guild2 met at dawn"
    val result = bodyWith(markedLine(text, setOf(9)))
    val line = result.body.last()
    assertEquals("the guild met at dawn", line.text)
    // Every remaining character keeps its own edges.
    val source = markedLine(text, setOf(9))
    assertEquals(source.charX0.filterIndexed { i, _ -> i != 9 }, line.charX0)
    val mark = result.furniture.single()
    assertEquals("2", mark.text)
    assertEquals(source.charX0[9], mark.rect.left)
  }

  /** Body text of a line whose characters matching [mark] are small raised marks. */
  private fun bodyOf(
    text: String,
    mark: (Char) -> Boolean,
  ): String = bodyWith(markedLine(text, text.indices.filter { mark(text[it]) }.toSet())).body.last().text

  @Test
  fun referenceMarksAfterWordsLeaveTheText() {
    assertEquals("the guild was here", bodyOf("the guild\u00B2 was here") { it == '\u00B2' })
    assertEquals("see note.", bodyOf("see note\u00B3.") { it == '\u00B3' })
    assertEquals("as the record says", bodyOf("as the record\u2020 says") { it == '\u2020' })
  }

  @Test
  fun unitExponentsAndFormulaPowersStay() {
    assertEquals("area of 20 m\u00B2.", bodyOf("area of 20 m\u00B2.") { it == '\u00B2' })
    assertEquals("x\u00B2 + y\u00B2", bodyOf("x\u00B2 + y\u00B2") { it == '\u00B2' })
    assertEquals("km2 per hour", bodyOf("km2 per hour") { it == '2' })
    assertEquals("rate s\u207B\u00B9 here", bodyOf("rate s\u207B\u00B9 here") { it == '\u00B9' })
    // A mark that does not end a word, or a number out of range, stays too.
    assertEquals("word 13 next line", bodyOf("word 13 next line") { it.isDigit() })
    assertEquals("guild0 met", bodyOf("guild0 met") { it == '0' })
    assertEquals("guild2a met", bodyOf("guild2a met") { it == '2' })
  }

  @Test
  fun pageNumberInFooterIsFurniture() {
    val body = bodyBlock()
    val result =
      classify(page(body, listOf(line("- 12 -", 280f, 770f)), listOf(line("xiv", 290f, 755f))))
    assertEquals(listOf("- 12 -", "xiv"), result.furniture.map { it.text })
    assertEquals(body.map { it.text }, result.body.map { it.text })
  }

  @Test
  fun numberInsideBodyIsNotFurniture() {
    val result = classify(page(bodyBlock(), listOf(line("12", 290f, 400f))))
    assertTrue(result.furniture.isEmpty())
    assertTrue(result.body.any { it.text == "12" })
  }

  @Test
  fun shortLastLineInFooterBandIsNotFurniture() {
    val result = classify(page(bodyBlock(), listOf(line("The end.", 72f, 760f))))
    assertTrue(result.furniture.isEmpty())
    assertEquals("The end.", result.body.last().text)
  }

  @Test
  fun wordThatLooksRomanIsNotPageNumber() {
    val result = classify(page(bodyBlock(), listOf(line("dim", 290f, 770f))))
    assertTrue(result.furniture.isEmpty())
  }

  @Test
  fun numberedRunningHeadRepeatedOnNeighborsIsFurniture() {
    val head = { n: Int -> listOf(line("$n / TITLE", 60f, 20f)) }
    val neighbors = listOf(page(head(136), bodyBlock(), index = 2), page(head(138), bodyBlock(), index = 3))
    assertEquals(listOf("134 / TITLE"), classify(page(head(134), bodyBlock()), neighbors).furniture.map { it.text })
  }

  @Test
  fun fractionsDatesAndTableRowsInBandStayBody() {
    val result =
      classify(
        page(
          listOf(line("1/2 cup flour and sugar", 72f, 20f)),
          bodyBlock(),
          listOf(line("on the ratio 3/4", 72f, 750f)),
          listOf(line("5/12", 72f, 770f)),
          listOf(line("Total | 135", 300f, 770f)),
        ),
      )
    assertTrue(result.furniture.isEmpty())
  }

  @Test
  fun titleAtDifferentHeightOnNeighborsIsNotRunningHead() {
    val current = page(listOf(line("Sonnet 18", 200f, 20f)), bodyBlock(), index = 1)
    val neighbors =
      listOf(
        page(listOf(line("Sonnet 19", 200f, 45f)), bodyBlock(), index = 2),
        page(listOf(line("Sonnet 20", 200f, 4f)), bodyBlock(), index = 3),
      )
    assertTrue(classify(current, neighbors).furniture.isEmpty())
  }

  @Test
  fun repeatedRunningHeaderIsFurniture() {
    val head = { n: Int -> listOf(line("BÖLÜM 3 KARANLIK $n", 200f, 20f)) }
    val current = page(head(41), bodyBlock(), index = 1)
    val neighbors = listOf(page(head(43), bodyBlock(), index = 2), page(head(45), bodyBlock(), index = 3))
    assertEquals(listOf("BÖLÜM 3 KARANLIK 41"), classify(current, neighbors).furniture.map { it.text })
  }

  @Test
  fun headerSeenOnTooFewPagesStaysBody() {
    val current = page(listOf(line("BÖLÜM 3 KARANLIK 41", 200f, 20f)), bodyBlock(), index = 1)
    val oneNeighbor = listOf(page(listOf(line("BÖLÜM 3 KARANLIK 43", 200f, 20f)), bodyBlock(), index = 2))
    assertTrue(classify(current, oneNeighbor).furniture.isEmpty())
    val otherHead = listOf(page(listOf(line("Another heading", 200f, 20f)), bodyBlock(), index = 2))
    assertTrue(classify(current, otherHead + otherHead).furniture.isEmpty())
  }

  @Test
  fun footnoteSuperscriptSeparated() {
    val host = line("Sentence that carries a mark", 72f, 288f, x1 = 300f, baseline = 300f)
    val mark = line("3", 300f, 288f, x1 = 304f, fontSize = 6f, y1 = 297f, baseline = 296f)
    val result = classify(page(bodyBlock(), listOf(host), listOf(mark)))
    assertEquals(listOf("3"), result.furniture.map { it.text })
    assertTrue(result.body.any { it.text == host.text })
  }

  @Test
  fun smallDigitOnSameBaselineIsNotSuperscript() {
    val host = line("Sentence that carries a mark", 72f, 288f, x1 = 300f, baseline = 300f)
    val digit = line("3", 300f, 292f, x1 = 304f, fontSize = 6f, y1 = 301f, baseline = 300f)
    assertTrue(classify(page(bodyBlock(), listOf(host), listOf(digit))).furniture.isEmpty())
  }

  @Test
  fun smallCapsAreNotSuperscript() {
    val host = line("Mr. S", 72f, 288f, x1 = 100f, baseline = 300f)
    val caps = line("MITH", 100f, 292f, x1 = 130f, fontSize = 8f, y1 = 301f, baseline = 296f)
    assertTrue(classify(page(bodyBlock(), listOf(host, caps))).furniture.isEmpty())
  }

  @Test
  fun distantSmallNumberIsNotSuperscript() {
    val host = line("Column one line of text", 72f, 288f, x1 = 280f, baseline = 300f)
    val far = line("42", 450f, 288f, x1 = 460f, fontSize = 7f, y1 = 297f, baseline = 296f)
    assertTrue(classify(page(bodyBlock(), listOf(host), listOf(far))).furniture.isEmpty())
  }

  private fun verseColumn(): List<RawLine> = (0 until 12).map { line("Verse line of the poem $it", 100f, 200f + it * 16f, x1 = 400f) }

  @Test
  fun ocrMarginVerseNumberIsFurniture() {
    val five = line("5", 44f, 264f, x1 = 52f)
    val ten = line("10", 40f, 344f, x1 = 56f)
    val inside = line("25", 200f, 500f, x1 = 220f)
    val result = classify(page(verseColumn(), listOf(five), listOf(ten), listOf(inside)), origin = PageOrigin.OCR)
    assertEquals(listOf("5", "10"), result.furniture.map { it.text })
    assertEquals(PdfRect(44f, 264f, 52f, 276f), result.furniture.first().rect)
    assertTrue(result.body.any { it.text == "25" && it.rect.left == 200f })
  }

  @Test
  fun isolatedOcrMarginNumberStaysBody() {
    val year = line("1820", 410f, 400f, x1 = 440f)
    val single = line("25", 40f, 248f, x1 = 60f)
    val result = classify(page(verseColumn(), listOf(single), listOf(year)), origin = PageOrigin.OCR)
    assertTrue(result.furniture.isEmpty())
  }

  @Test
  fun ocrTableCellsOutsideColumnStayBody() {
    val cells = listOf(line("45", 440f, 216f, x1 = 460f), line("7", 448f, 232f, x1 = 456f), line("12", 440f, 248f, x1 = 460f))
    val result = classify(page(verseColumn(), cells), origin = PageOrigin.OCR)
    assertTrue(result.furniture.isEmpty())
  }

  @Test
  fun ocrTableOfContentsPageNumbersStayBody() {
    val pages = listOf(1, 9, 27, 48, 61, 80)
    val rows =
      pages.flatMapIndexed { i, n ->
        val top = 200f + i * 20f
        listOf(line("Chapter title number $i", 100f, top, x1 = 400f), line("$n", 450f, top, x1 = 470f))
      }
    assertTrue(classify(page(rows), origin = PageOrigin.OCR).furniture.isEmpty())
  }

  @Test
  fun marginNumberRuleOnlyForOcrPages() {
    val numbers = listOf(line("5", 44f, 264f, x1 = 52f), line("10", 40f, 344f, x1 = 56f))
    val result = classify(page(verseColumn(), numbers), origin = PageOrigin.TEXT)
    assertTrue(result.furniture.isEmpty())
  }

  @Test
  fun bodyLinesKeepBlockIndexAndOrder() {
    val first = bodyBlock(200f)
    val second = bodyBlock(400f)
    val result = classify(page(listOf(line("7", 300f, 20f)), first, listOf(line(" \uFFFD ", 72f, 380f)), second))
    assertEquals(first.map { it.text } + second.map { it.text }, result.body.map { it.text })
    assertEquals(List(5) { 1 } + List(5) { 3 }, result.body.map { it.blockIndex })
    assertEquals(listOf(0), result.furniture.map { it.blockIndex })
    val firstLine = result.body.first()
    assertEquals(PdfRect(first[0].x0, first[0].y0, first[0].x1, first[0].y1), firstLine.rect)
    assertEquals(first[0].charX0, firstLine.charX0)
  }

  @Test
  fun brokenTurkishGlyphsLearnTheirCaseFromThePageAndContinueSplitWords() {
    val turkish =
      page(
        listOf(
          line("ġAN: I", 72f, 100f),
          line("Ģu adamlar baĢka köye vardı ve anla-", 72f, 200f),
          line("Ģılıyor ki herkes gitmiş.", 72f, 216f),
        ),
      )
    val body = PageFurniture.classify(turkish, emptyList(), PageOrigin.TEXT, "tr").body.map { it.text }
    assertEquals(listOf("ŞAN: I", "şu adamlar başka köye vardı ve anla-", "şılıyor ki herkes gitmiş."), body)
  }

  /** Japanese body lines with a ruby gloss set in half-size kana just above a word of the first. */
  private fun rubyPage(gloss: String): RawPageLayout {
    val body = (0 until 4).map { line("お伴しますから其の時ゆつくり見せて下さい", 72f, 200f + it * 21f, fontSize = 10.6f) }
    val ruby = line(gloss, 150f, 192f, x1 = 156f, fontSize = 5.3f, y1 = 197.3f, baseline = 196.5f)
    return page(body.take(1), listOf(ruby), body.drop(1))
  }

  @Test
  fun rubyGlossAboveABodyLineIsFurniture() {
    for (gloss in listOf("い", "おかみ", "はう〴〵", "\uFE45")) {
      val result = PageFurniture.classify(rubyPage(gloss), emptyList(), PageOrigin.TEXT, "ja")
      assertEquals(listOf(gloss), result.furniture.map { it.text })
      assertEquals(4, result.body.size)
    }
  }

  @Test
  fun smallKanjiOrLatinLineIsNotRuby() {
    for (text in listOf("注", "note")) {
      val result = PageFurniture.classify(rubyPage(text), emptyList(), PageOrigin.TEXT, "ja")
      assertTrue(result.furniture.isEmpty())
    }
  }

  @Test
  fun smallKanaFarFromAnyBodyLineIsNotRuby() {
    val body = (0 until 4).map { line("お伴しますから其の時ゆつくり見せて下さい", 72f, 200f + it * 21f, fontSize = 10.6f) }
    val note = line("おかみ", 72f, 400f, x1 = 90f, fontSize = 5.3f, y1 = 405.3f, baseline = 404.5f)
    val result = PageFurniture.classify(page(body, listOf(note)), emptyList(), PageOrigin.TEXT, "ja")
    assertTrue(result.furniture.isEmpty())
  }

  @Test
  fun ocrPageNumberReadWithLookalikeLettersIsFurniture() {
    val number = line("—16l", 280f, 20f)
    val ocr = classify(page(listOf(number), bodyBlock()), origin = PageOrigin.OCR)
    assertEquals(listOf("—16l"), ocr.furniture.map { it.text })
    val text = classify(page(listOf(number), bodyBlock()))
    assertTrue(text.furniture.isEmpty())
    val word = classify(page(listOf(line("Il", 280f, 20f)), bodyBlock()), origin = PageOrigin.OCR)
    assertTrue(word.furniture.isEmpty())
  }

  @Test
  fun pageWithMoreGlossesThanBodyLinesStillDropsThem() {
    val body = (0 until 3).map { line("お伴しますから其の時ゆつくり見せて下さい", 72f, 200f + it * 21f, fontSize = 10.6f) }
    val glosses =
      body.flatMap { host ->
        (0 until 3).map { i ->
          val left = 100f + i * 40f
          line("たつ", left, host.y0 - 8f, x1 = left + 10f, fontSize = 5.3f, y1 = host.y0 - 2.7f, baseline = host.y0 - 3.5f)
        }
      }
    val result = PageFurniture.classify(page(glosses, body), emptyList(), PageOrigin.TEXT, "ja")
    assertEquals(9, result.furniture.size)
    assertEquals(3, result.body.size)
  }

  @Test
  fun eTextPageMarkersAreFurniture() {
    val gutenberg = line("[Pg 1]", 352f, 300f, fontSize = 8.9f)
    val margin = line("[7]", 364f, 360f, fontSize = 7.1f)
    val result = classify(page(bodyBlock(), listOf(gutenberg), listOf(margin)))
    assertEquals(listOf("[Pg 1]", "[7]"), result.furniture.map { it.text })
    assertEquals(5, result.body.size)
  }

  @Test
  fun pageMarkerWrappedOntoTwoLinesIsFurniture() {
    val opening = line("[Pg", 367f, 300f, fontSize = 8.9f)
    val closing = line("10]", 366f, 321f, fontSize = 8.9f)
    val result = classify(page(bodyBlock(), listOf(opening), listOf(closing)))
    assertEquals(listOf("[Pg", "10]"), result.furniture.map { it.text })
    assertEquals(5, result.body.size)
    // The other half on the next page.
    val alone = classify(page(bodyBlock(), listOf(line("[Pg", 367f, 300f, fontSize = 8.9f))))
    assertEquals(listOf("[Pg"), alone.furniture.map { it.text })
  }

  @Test
  fun wikisourcePageMarkerOnAHebrewPageIsFurniture() {
    // Stored in logical order, each character drawn to the left of the one before.
    val rtl = { l: RawLine -> l.copy(charX0 = l.charX0.reversed(), charX1 = l.charX1.reversed()) }
    val body =
      (0 until 4).map {
        rtl(line("\u05D5\u05D0\u05DB\u05D5\u05E0\u05DF \u05DE\u05D1\u05D8 \u05D7\u05D3 \u05DB\u05DC\u05D4\u05D1", 72f, 200f + it * 16f))
      }
    val marker = rtl(line("[\u05E2\u05DE' 4]", 352f, 300f, fontSize = 9.2f))
    val result = PageFurniture.classify(page(body, listOf(marker)), emptyList(), PageOrigin.TEXT, "he")
    assertEquals(listOf("[\u05E2\u05DE' 4]"), result.furniture.map { it.text })
    assertEquals(4, result.body.size)
  }

  @Test
  fun pageMarkerInsideALineLeavesTheText() {
    val running = line("and so it ended [Pg 13] the next morning.", 72f, 300f)
    val result = classify(page(bodyBlock(), listOf(running)))
    assertEquals("and so it ended the next morning.", result.body.last().text)
    assertEquals(listOf("[Pg 13]"), result.furniture.map { it.text })
    val kept = result.body.last()
    assertEquals(kept.text.length, kept.charX0.size)
    assertEquals(running.charX0["and so it ended [Pg 13] ".length], kept.charX0["and so it ended ".length])
  }

  @Test
  fun bracketedNumberInBodyTypeAndReferencesStayBody() {
    val numbered = line("[3]", 72f, 300f)
    val reference = line("as Smith shows [7] and others [p. 7 ff.] argue", 72f, 320f)
    val result = classify(page(bodyBlock(), listOf(numbered), listOf(reference)))
    assertTrue(result.furniture.isEmpty())
  }

  @Test
  fun lineOfOnlyCombiningMarksIsFurniture() {
    val arabic = "\u0648\u0635\u0631\u062A \u0644\u0627 \u0623\u0633\u062A\u0637\u064A\u0639"
    val result =
      PageFurniture.classify(
        page(listOf(line(arabic, 72f, 200f), line(arabic, 72f, 216f), line("\u064B", 54f, 240f, x1 = 54f + 0.01f))),
        emptyList(),
        PageOrigin.TEXT,
        "ar",
      )
    assertEquals(listOf("\u064B"), result.furniture.map { it.text })
    assertEquals(2, result.body.size)
  }

  @Test
  fun sectionNumberWithADotStaysBodyOnOcrPages() {
    for (text in listOf("3.", "12.")) {
      val result = classify(page(listOf(line(text, 280f, 20f)), bodyBlock()), origin = PageOrigin.OCR)
      assertEquals(text, listOf(text), result.body.take(1).map { it.text })
    }
    // The recognizer may read a dash as the ideograph "一" or the long-vowel mark "ー".
    for (text in listOf(".16.", "— 16.", "—16l", "一161", "一 16 一", "ー16ー")) {
      val result = classify(page(listOf(line(text, 280f, 20f)), bodyBlock()), origin = PageOrigin.OCR)
      assertEquals(text, listOf(text), result.furniture.map { it.text })
    }
  }
}
