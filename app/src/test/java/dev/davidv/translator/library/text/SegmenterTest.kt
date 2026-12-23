package dev.davidv.translator.library.text

import dev.davidv.translator.library.reader.PdfRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SegmenterTest {
  private val tr = Locale.forLanguageTag("tr")
  private val en = Locale.ENGLISH

  /** A line whose characters are 10 pt wide from x = 0, or from right to left when [rtl] is set. */
  private fun line(
    text: String,
    blockIndex: Int,
    row: Int,
    rtl: Boolean = false,
  ): TextLine {
    val width = text.length * 10f
    val x0 = text.indices.map { if (rtl) width - (it + 1) * 10f else it * 10f }
    val top = row * 20f
    return TextLine(
      text = text,
      rect = PdfRect(0f, top, width, top + 12f),
      fontSize = 12f,
      baseline = top + 10f,
      blockIndex = blockIndex,
      charX0 = x0,
      charX1 = x0.map { it + 10f },
    )
  }

  /** A text page whose blocks are given as lists of lines. */
  private fun pageText(
    pageIndex: Int,
    vararg blocks: List<String>,
  ): PageText {
    var row = 0
    val lines = blocks.flatMapIndexed { blockIndex, block -> block.map { line(it, blockIndex, row++) } }
    return PageText(pageIndex, PageOrigin.TEXT, lines, emptyList())
  }

  private fun texts(
    vararg blocks: List<String>,
    locale: Locale = tr,
  ): List<String> = Segmenter.paneSegments(listOf(pageText(0, *blocks)), 0, locale).map { it.text }

  @Test
  fun splitsSentencesWithinParagraph() {
    val segments = Segmenter.paneSegments(listOf(pageText(0, listOf("Bir. İki? Üç!"))), 0, tr)
    assertEquals(listOf("Bir.", "İki?", "Üç!"), segments.map { it.text })
    assertEquals(listOf("p0:s0", "p0:s1", "p0:s2"), segments.map { it.id })
  }

  @Test
  fun turkishAbbreviationsDoNotSplit() {
    assertEquals(listOf("Dr. Ahmet geldi.", "Bkz. sayfa 5."), texts(listOf("Dr. Ahmet geldi. Bkz. sayfa 5.")))
  }

  @Test
  fun englishAbbreviationsDoNotSplit() {
    assertEquals(
      listOf("Mr. Smith left, e.g. early.", "Then he slept."),
      texts(listOf("Mr. Smith left, e.g. early. Then he slept."), locale = en),
    )
  }

  @Test
  fun closingQuoteFollowedByLowercaseNotSplit() {
    assertEquals(listOf("\"Gel mi?\" dedi ve gitti."), texts(listOf("\"Gel mi?\" dedi ve gitti.")))
  }

  @Test
  fun closingQuoteAndBracketBelongToSentence() {
    assertEquals(listOf("\"Ne oldu?\")", "Sonra gitti."), texts(listOf("\"Ne oldu?\") Sonra gitti.")))
    assertEquals(listOf("(Ne oldu?\") ve gitti."), texts(listOf("(Ne oldu?\") ve gitti.")))
  }

  @Test
  fun questionFollowedByLowercaseNotSplit() {
    assertEquals(listOf("Ne oldu? diye sordu."), texts(listOf("Ne oldu? diye sordu.")))
  }

  @Test
  fun ellipsisFollowedByLowercaseNotSplit() {
    assertEquals(
      listOf("Bekledi... sonra gitti.", "Bitti… ve döndü."),
      texts(listOf("Bekledi... sonra gitti. Bitti… ve döndü.")),
    )
  }

  @Test
  fun decimalsTimesUrlsAndEmailsDoNotSplit() {
    assertEquals(
      listOf("Pi 3.14 ve saat 12.30 idi.", "Adres www.ornek.com.tr ve ali@ornek.com idi."),
      texts(listOf("Pi 3.14 ve saat 12.30 idi. Adres www.ornek.com.tr ve ali@ornek.com idi.")),
    )
  }

  @Test
  fun dottedAbbreviationsAndNumberSignDoNotSplit() {
    assertEquals(
      listOf("M.Ö. 300 yılında T.C. Prof. Ali yazdı.", "No. 5 burada."),
      texts(listOf("M.Ö. 300 yılında T.C. Prof. Ali yazdı. No. 5 burada.")),
    )
  }

  @Test
  fun digitOrdinalDoesNotSplit() {
    assertEquals(listOf("1. Dünya Savaşı bitti.", "Sonra barış geldi."), texts(listOf("1. Dünya Savaşı bitti. Sonra barış geldi.")))
  }

  @Test
  fun digitOrdinalBeforeLowercaseDoesNotSplit() {
    assertEquals(listOf("Kitabın 3. bölüm başlığı kısa."), texts(listOf("Kitabın 3. bölüm başlığı kısa.")))
  }

  @Test
  fun romanCenturyDoesNotSplit() {
    assertEquals(listOf("XIX. yüzyıl sona erdi.", "Yeni çağ başladı."), texts(listOf("XIX. yüzyıl sona erdi. Yeni çağ başladı.")))
  }

  @Test
  fun romanRegnalNumberDoesNotSplit() {
    assertEquals(listOf("II. Abdülhamit tahta çıktı."), texts(listOf("II. Abdülhamit tahta çıktı.")))
  }

  @Test
  fun englishYearBeforeCapitalStillSplits() {
    assertEquals(listOf("He died in 1914.", "His son left."), texts(listOf("He died in 1914. His son left."), locale = en))
  }

  @Test
  fun cjkSentencesSplitWithoutSpaces() {
    assertEquals(listOf("今日は。", "明日は！", "本当？"), texts(listOf("今日は。明日は！本当？"), locale = Locale.JAPANESE))
  }

  @Test
  fun hyphenatedLineEndJoined() {
    val segments = Segmenter.paneSegments(listOf(pageText(0, listOf("büyük ev-", "lerde oturdu."))), 0, tr)
    assertEquals(listOf("büyük evlerde oturdu."), segments.map { it.text })
    val rects = segments.single().pageSpans.single().rects
    assertEquals(2, rects.size)
    assertEquals(PdfRect(0f, 0f, 80f, 12f), rects[0])
    assertEquals(PdfRect(0f, 20f, 130f, 32f), rects[1])
  }

  @Test
  fun blockWithoutTerminalPunctuationMergesWithLowercaseNext() {
    val segments = Segmenter.paneSegments(listOf(pageText(0, listOf("Yağmur yağarken"), listOf("eve döndük."))), 0, tr)
    assertEquals(listOf("Yağmur yağarken eve döndük."), segments.map { it.text })
    assertEquals(2, segments.single().pageSpans.single().rects.size)
  }

  @Test
  fun blockFollowedByCapitalStartsNewParagraph() {
    val segments = Segmenter.paneSegments(listOf(pageText(0, listOf("Birinci Bölüm"), listOf("Metin başlar."))), 0, tr)
    assertEquals(listOf("Birinci Bölüm", "Metin başlar."), segments.map { it.text })
    assertEquals(listOf(0, 1), segments.map { it.paragraphIndex })
  }

  @Test
  fun numberedVerseContinuationMerges() {
    assertEquals(listOf("Onlar geldiler 12, ve sonra gittiler."), texts(listOf("Onlar geldiler"), listOf("12, ve sonra gittiler.")))
  }

  @Test
  fun sentenceCrossingPageHasTwoSpans() {
    val p2 = pageText(2, listOf("Önce sessizlik vardı."))
    val p3 = pageText(3, listOf("Gece oldu."), listOf("Yaşlı adam köprüye"))
    val p4 = pageText(4, listOf("yürüdü. Kimse yoktu."))
    val p5 = pageText(5, listOf("Son."))

    val onThree = Segmenter.paneSegments(listOf(p2, p3, p4), 3, tr)
    val crossing = onThree.last()
    assertEquals("p3:s1", crossing.id)
    assertEquals("Yaşlı adam köprüye yürüdü.", crossing.text)
    assertEquals(listOf(3, 4), crossing.pageSpans.map { it.pageIndex })

    val onFour = Segmenter.paneSegments(listOf(p2, p3, p4, p5), 4, tr)
    assertEquals(crossing, onFour.first())
    assertEquals("p4:s0", onFour[1].id)
    assertEquals("Kimse yoktu.", onFour[1].text)
    assertEquals(2, onFour.size)
  }

  @Test
  fun idsStableAcrossWindows() {
    val p0 = pageText(0, listOf("Başlangıç burada. İkinci cümle"))
    val p1 = pageText(1, listOf("devam eder. Sonra bir cümle daha"))
    val p2 = pageText(2, listOf("geldi. Burada üç. Ve dört."))
    val p3 = pageText(3, listOf("Son sayfa."))
    val narrow = Segmenter.paneSegments(listOf(p1, p2, p3), 2, tr)
    val wide = Segmenter.paneSegments(listOf(p0, p1, p2, p3), 2, tr)
    assertEquals(listOf("p1:s0", "p2:s0", "p2:s1"), narrow.map { it.id })
    assertEquals(narrow.map { it.id }, wide.map { it.id })
    assertEquals(narrow.map { it.text }, wide.map { it.text })
  }

  @Test
  fun sentenceNeverCoversMoreThanTwoPages() {
    val p1 = pageText(1, listOf("Uzun bir dize"))
    val p2 = pageText(2, listOf("devam ediyor"))
    val p3 = pageText(3, listOf("ve bitiyor."))
    val p4 = pageText(4, listOf("Yeni cümle."))
    val onThree = Segmenter.paneSegments(listOf(p1, p2, p3, p4), 3, tr)
    assertEquals(listOf("p3:s0"), onThree.map { it.id })
    assertEquals("ve bitiyor.", onThree.single().text)

    val onTwo = Segmenter.paneSegments(listOf(pageText(0, listOf("Önce.")), p1, p2, p3), 2, tr)
    assertEquals(listOf("p1:s0"), onTwo.map { it.id })
    assertEquals("Uzun bir dize devam ediyor", onTwo.single().text)
    assertEquals(listOf(1, 2), onTwo.single().pageSpans.map { it.pageIndex })
  }

  @Test
  fun furnitureExcluded() {
    val page = pageText(0, listOf("Metin burada."))
    val withFurniture = page.copy(furniture = listOf(line("12", 9, 40), line("KİTAP ADI", 10, 41)))
    val segments = Segmenter.paneSegments(listOf(withFurniture), 0, tr)
    assertEquals(listOf("Metin burada."), segments.map { it.text })
  }

  @Test
  fun rectsFollowCharacterPositions() {
    val page = pageText(0, listOf("Ab. Cd."))
    val segments = Segmenter.paneSegments(listOf(page), 0, en)
    assertEquals(2, segments.size)
    val line = page.lines.single()
    val rect = segments[1].pageSpans.single().rects.single()
    assertEquals(line.charX0[4], rect.left)
    assertEquals(line.charX1[6], rect.right)
    assertEquals(line.rect.top, rect.top)
    assertEquals(line.rect.bottom, rect.bottom)
  }

  @Test
  fun rightToLeftBoxesUseOuterEdges() {
    val text = "שלום. מה שלומך?"
    val page = PageText(0, PageOrigin.TEXT, listOf(line(text, 0, 0, rtl = true)), emptyList())
    val segments = Segmenter.paneSegments(listOf(page), 0, Locale.forLanguageTag("he"))
    assertEquals(2, segments.size)
    val rect = segments[1].pageSpans.single().rects.single()
    val line = page.lines.single()
    assertEquals(line.charX0.last(), rect.left)
    assertEquals(line.charX1[6], rect.right)
    assertTrue(rect.left < rect.right)
  }

  /** Every sentence returned by two panes carries the same id in both. */
  private fun assertSharedIdsAgree(pages: List<PageText>) {
    val first = pages.minOf { it.pageIndex }
    val last = pages.maxOf { it.pageIndex }
    val panes =
      (first..last).associateWith { p ->
        Segmenter.paneSegments(pages.filter { it.pageIndex in p - 2..p + 1 }, p, tr)
      }
    val idByText = mutableMapOf<String, String>()
    for ((_, segments) in panes) {
      for (segment in segments) {
        val known = idByText.getOrPut(segment.text) { segment.id }
        assertEquals("id of \"${segment.text}\"", known, segment.id)
      }
    }
  }

  @Test
  fun idsStableWhenContextGuessIsWrong() {
    val pages =
      listOf(
        pageText(0, listOf("Başta.")),
        pageText(1, listOf("Bitti.")),
        pageText(2, listOf("iki adam yürüdü ve")),
        pageText(3, listOf("durdu. Sonra bir kuş")),
        pageText(4, listOf("uçtu. Son.")),
      )
    val onThree = Segmenter.paneSegments(pages.subList(1, 5), 3, tr)
    val onFour = Segmenter.paneSegments(pages.subList(2, 5), 4, tr)
    val inThree = onThree.single { it.text == "Sonra bir kuş uçtu." }
    val inFour = onFour.single { it.text == "Sonra bir kuş uçtu." }
    assertEquals(inThree.id, inFour.id)
    assertSharedIdsAgree(pages)
  }

  @Test
  fun idsStableWhenContextGuessIsRight() {
    val pages =
      listOf(
        pageText(0, listOf("Başta.")),
        pageText(1, listOf("Yaşlı iki")),
        pageText(2, listOf("adam yürüdü. Sonra")),
        pageText(3, listOf("durdular. Sonra bir kuş")),
        pageText(4, listOf("uçtu. Son.")),
      )
    assertSharedIdsAgree(pages)
  }

  @Test(expected = IllegalArgumentException::class)
  fun windowWithoutPreviousPageIsRejected() {
    Segmenter.paneSegments(listOf(pageText(3, listOf("Metin.")), pageText(4, listOf("Son."))), 3, tr)
  }

  @Test
  fun hyphenatedWordAcrossPageBreakJoined() {
    val segments = Segmenter.paneSegments(listOf(pageText(0, listOf("büyük ev-")), pageText(1, listOf("lerde oturdu."))), 0, tr)
    assertEquals(listOf("büyük evlerde oturdu."), segments.map { it.text })
    assertEquals(listOf(0, 1), segments.single().pageSpans.map { it.pageIndex })
  }

  private fun ocrTexts(
    text: String,
    origin: PageOrigin,
  ): List<String> {
    val page = pageText(0, listOf(text)).copy(origin = origin)
    return Segmenter.paneSegments(listOf(page), 0, tr).map { it.text }
  }

  @Test
  fun ocrLowercaseDottedIStartsSentence() {
    assertEquals(
      listOf("Adam eve gitti.", "istanbul'a sonra vardı.", "iki gün kaldı."),
      ocrTexts("Adam eve gitti. istanbul'a sonra vardı. iki gün kaldı.", PageOrigin.OCR),
    )
  }

  @Test
  fun textLayerLowercaseIStillMerges() {
    assertEquals(
      listOf("Adam eve gitti. istanbul'a sonra vardı. iki gün kaldı."),
      ocrTexts("Adam eve gitti. istanbul'a sonra vardı. iki gün kaldı.", PageOrigin.TEXT),
    )
  }

  @Test
  fun ocrAbbreviationOrEllipsisBeforeIStillMerges() {
    assertEquals(listOf("Ahmet vb. iki kişi geldi."), ocrTexts("Ahmet vb. iki kişi geldi.", PageOrigin.OCR))
    assertEquals(listOf("Bekledi... iki gün geçti."), ocrTexts("Bekledi... iki gün geçti.", PageOrigin.OCR))
  }

  @Test
  fun germanAndFrenchAbbreviationsDoNotSplit() {
    assertEquals(
      listOf("Er kam z.B. am Montag, bzw. Nr. 5 Uhr.", "Dann ging er."),
      texts(listOf("Er kam z.B. am Montag, bzw. Nr. 5 Uhr. Dann ging er."), locale = Locale.GERMAN),
    )
    assertEquals(
      listOf("Elle vit Mme. Dupont et Mlle. Durand.", "Puis elle partit."),
      texts(listOf("Elle vit Mme. Dupont et Mlle. Durand. Puis elle partit."), locale = Locale.FRENCH),
    )
  }

  @Test
  fun emptyPageGivesNoSegments() {
    val empty = PageText(0, PageOrigin.EMPTY, emptyList(), emptyList())
    assertTrue(Segmenter.paneSegments(listOf(empty), 0, tr).isEmpty())
  }
}
