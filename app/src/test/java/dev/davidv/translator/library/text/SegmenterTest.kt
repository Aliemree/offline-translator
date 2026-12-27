package dev.davidv.translator.library.text

import dev.davidv.translator.library.reader.PdfRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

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
  fun abbreviationAfterADashDoesNotEndTheSentence() {
    assertEquals(
      listOf("He came to Dr. Jekyll's\u2014Mr. Hyde stood there."),
      texts(listOf("He came to Dr. Jekyll's\u2014Mr. Hyde stood there."), locale = en),
    )
    assertEquals(
      listOf("Ask her \u2013Mrs. Poole knows."),
      texts(listOf("Ask her \u2013Mrs. Poole knows."), locale = en),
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
    val p1 = pageText(1, listOf("Başlangıç."))
    val p2 = pageText(2, listOf("Önce sessizlik vardı."))
    val p3 = pageText(3, listOf("Gece oldu."), listOf("Yaşlı adam köprüye"))
    val p4 = pageText(4, listOf("yürüdü. Kimse yoktu."))
    val p5 = pageText(5, listOf("Son."))

    val onThree = Segmenter.paneSegments(listOf(p1, p2, p3, p4), 3, tr)
    val crossing = onThree.last()
    assertEquals("p3:s1", crossing.id)
    assertEquals("Yaşlı adam köprüye yürüdü.", crossing.text)
    assertEquals(listOf(3, 4), crossing.pageSpans.map { it.pageIndex })

    val onFour = Segmenter.paneSegments(listOf(p2, p3, p4, p5), 4, tr)
    assertEquals(crossing.copy(paragraphIndex = 0), onFour.first().copy(paragraphIndex = 0))
    assertEquals("p4:s0", onFour[1].id)
    assertEquals("Kimse yoktu.", onFour[1].text)
    assertEquals(2, onFour.size)
  }

  @Test
  fun idsStableAcrossWindows() {
    val pages =
      listOf(
        pageText(0, listOf("Başlangıç burada. İkinci cümle")),
        pageText(1, listOf("devam eder. Sonra bir cümle")),
        pageText(2, listOf("daha geldi. Ve bir tane")),
        pageText(3, listOf("geldi. Burada üç. Ve dört.")),
        pageText(4, listOf("Son sayfa.")),
      )
    val standard = Segmenter.paneSegments(pages.subList(1, 5), 3, tr)
    val atBookEnd = Segmenter.paneSegments(pages.subList(1, 4), 3, tr)
    val whole = Segmenter.bookSegments(pages, tr).filter { s -> s.pageSpans.any { it.pageIndex == 3 } }
    assertEquals(listOf("p2:s0", "p3:s0", "p3:s1"), standard.map { it.id })
    assertEquals(standard.map { it.id to it.text }, atBookEnd.map { it.id to it.text })
    assertEquals(standard.map { it.id to it.text }, whole.map { it.id to it.text })
  }

  @Test
  fun leadingSpaceOnTopLineKeepsIds() {
    val pages =
      listOf(
        pageText(0, listOf("Başta biri")),
        pageText(1, listOf("  dedi ki adam")),
        pageText(2, listOf("yürüdü. Sonra bir kuş")),
        pageText(3, listOf("uçtu. Son.")),
        pageText(4, listOf("Kapanış.")),
      )
    val pane = Segmenter.paneSegments(pages.subList(1, 5), 3, tr)
    val whole = Segmenter.bookSegments(pages, tr).filter { s -> s.pageSpans.any { it.pageIndex == 3 } }
    assertEquals(whole.map { it.id to it.text }, pane.map { it.id to it.text })
  }

  @Test(expected = IllegalArgumentException::class)
  fun windowStartingAtPreviousPageIsRejected() {
    val pages = (1..4).map { pageText(it, listOf("Metin $it.")) }
    Segmenter.paneSegments(pages.subList(1, 4), 3, tr)
  }

  /**
   * For random books, the standard window of every page returns exactly the sentences, ids, texts
   * and boxes that a whole-book segmentation gives for that page.
   */
  @Test
  fun standardWindowMatchesWholeBook() {
    val words =
      listOf(
        "ev", "adam", "iki", "kuş", "Ali", "Sonra", "yürüdü", "Dr.", "vb.", "3.", "XIX.", "durdu.", "geldi!",
        "ne?", "bitti.", "istanbul", "Kimse", "ve", "yol", "dedi:", "(geldi.)", "\"Gel!\"", "12,", "ev-",
        "BÖLÜM", "KÖY MECLİSİ", "* * *",
      )
    val random = Random(20261223)
    var mismatches = 0
    var headings = 0
    repeat(500) {
      val pageCount = random.nextInt(3, 8)
      val pages =
        (0 until pageCount).map { pageIndex ->
          val blocks =
            List(random.nextInt(1, 4)) {
              List(random.nextInt(1, 3)) {
                val lead = if (random.nextInt(5) == 0) "  " else ""
                lead + List(random.nextInt(1, 6)) { words[random.nextInt(words.size)] }.joinToString(" ")
              }
            }
          val origin = if (random.nextBoolean()) PageOrigin.OCR else PageOrigin.TEXT
          val page = if (random.nextBoolean()) styledPage(pageIndex, blocks, random) else pageText(pageIndex, *blocks.toTypedArray())
          page.copy(origin = origin)
        }
      val whole = Segmenter.bookSegments(pages, tr)
      headings += whole.count { it.text == "BÖLÜM" || it.text == "KÖY MECLİSİ" }
      for (p in pages.indices) {
        val window = pages.filter { it.pageIndex in maxOf(0, p - 2)..p + 1 }
        val pane = Segmenter.paneSegments(window, p, tr)
        val expected = whole.filter { s -> s.pageSpans.any { it.pageIndex == p } }
        if (pane.map { Triple(it.id, it.text, it.pageSpans) } != expected.map { Triple(it.id, it.text, it.pageSpans) }) mismatches++
      }
    }
    assertEquals(0, mismatches)
    assertTrue("the heading rule must be exercised", headings > 0)
  }

  /**
   * A page whose lines vary in indent, centering, type size and spacing, so that some of them
   * are taken for headings.
   */
  private fun styledPage(
    pageIndex: Int,
    blocks: List<List<String>>,
    random: Random,
  ): PageText {
    var top = 0f
    val lines =
      blocks.flatMapIndexed { blockIndex, block ->
        block.map { text ->
          top += if (random.nextInt(4) == 0) 30f else 12f
          val fontSize = if (random.nextInt(5) == 0) 13f else 10f
          val width = minOf(300f, text.length * 6f)
          when (random.nextInt(4)) {
            0 -> placed(text, blockIndex, top, (300f - width) / 2, (300f + width) / 2, fontSize)
            1 -> placed(text, blockIndex, top, 15f, 300f, fontSize)
            else -> placed(text, blockIndex, top, 0f, width, fontSize)
          }
        }
      }
    return PageText(pageIndex, PageOrigin.TEXT, lines, emptyList())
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

  /**
   * A line of a 300 pt wide column whose text spans [left] to [right], with its baseline at
   * [top] + [fontSize]; lines of one paragraph are 12 pt apart.
   */
  private fun placed(
    text: String,
    blockIndex: Int,
    top: Float,
    left: Float = 0f,
    right: Float = 300f,
    fontSize: Float = 10f,
  ): TextLine {
    val step = (right - left) / text.length
    val x0 = text.indices.map { left + it * step }
    return TextLine(
      text = text,
      rect = PdfRect(left, top, right, top + fontSize),
      fontSize = fontSize,
      baseline = top + fontSize,
      blockIndex = blockIndex,
      charX0 = x0,
      charX1 = x0.map { it + step },
    )
  }

  private fun placedTexts(vararg lines: TextLine): List<String> =
    Segmenter.paneSegments(listOf(PageText(0, PageOrigin.TEXT, lines.toList(), emptyList())), 0, tr).map { it.text }

  /** Two body lines above the tested lines give the page its usual font size and line pitch. */
  private val bodyAbove =
    arrayOf(
      placed("Önceki paragrafın ilk satırı burada başlar ve sürer", 0, 0f, left = 15f),
      placed("bitirir.", 0, 12f, right = 60f),
    )

  @Test
  fun centeredCapitalHeadingInTheBlockOfItsParagraphIsItsOwnSegment() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("KÖY MECLİSİNDE", 1, 40f, left = 100f, right = 200f),
        placed("Akşam olunca bütün komşular, tarladan ve bağdan", 1, 60f, left = 15f),
        placed("dönüp meydana toplanmışlardı.", 1, 72f, right = 180f),
      )
    assertEquals(
      listOf(
        "Önceki paragrafın ilk satırı burada başlar ve sürer bitirir.",
        "KÖY MECLİSİNDE",
        "Akşam olunca bütün komşular, tarladan ve bağdan dönüp meydana toplanmışlardı.",
      ),
      segments,
    )
  }

  @Test
  fun largerTypeHeadingBeforeAGapIsItsOwnSegment() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("Birinci Bölüm", 1, 40f, right = 90f, fontSize = 14f),
        placed("Sabah erkenden yola çıktılar ve akşama kadar", 1, 70f),
        placed("yürüdüler.", 1, 82f, right = 70f),
      )
    assertEquals("Birinci Bölüm", segments[1])
    assertEquals("Sabah erkenden yola çıktılar ve akşama kadar yürüdüler.", segments[2])
  }

  @Test
  fun capitalWordsInsideABodyParagraphDoNotEndIt() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("Toplantıya NATO ve AB temsilcileri de katıldı ve", 1, 40f, left = 15f),
        placed("TBMM BAŞKANI", 1, 52f, right = 100f),
        placed("Sonra herkes gitti.", 1, 64f, left = 15f, right = 150f),
      )
    assertEquals("Toplantıya NATO ve AB temsilcileri de katıldı ve TBMM BAŞKANI Sonra herkes gitti.", segments[1])
  }

  @Test
  fun shortLastLineOfAParagraphIsNotAHeading() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("Kapı açıldı, içeri giren adam selam verdi ve", 1, 40f, left = 15f),
        placed("oturdu", 1, 52f, right = 40f),
        placed("Kimse ses çıkarmadı.", 1, 64f, left = 15f, right = 150f),
      )
    assertEquals("Kapı açıldı, içeri giren adam selam verdi ve oturdu Kimse ses çıkarmadı.", segments[1])
  }

  @Test
  fun centeredVerseIsNotSplitIntoHeadings() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("Anlat bana, dostum, o uzun yolculuğu", 1, 40f, left = 60f, right = 240f),
        placed("ki denizleri aşıp eve döndün.", 1, 52f, left = 80f, right = 220f),
      )
    assertEquals("Anlat bana, dostum, o uzun yolculuğu ki denizleri aşıp eve döndün.", segments[1])
  }

  @Test
  fun headingReportedAsSeveralLinesOnOneRowIsOneSegment() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("ÖĞRETMENİN", 1, 40f, left = 90f, right = 160f),
        placed("SÖZLERİ", 1, 40f, left = 165f, right = 210f),
        placed("Ders bitip zil çalınca çocuklar sıralardan kalkıp", 1, 60f, left = 15f),
        placed("dağıldı.", 1, 72f, right = 60f),
      )
    assertEquals("ÖĞRETMENİN SÖZLERİ", segments[1])
    assertEquals("Ders bitip zil çalınca çocuklar sıralardan kalkıp dağıldı.", segments[2])
  }

  @Test
  fun wordsOfOneRowReportedAsLinesAreNotHeadings() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("Rüyalar...", 1, 40f, right = 60f),
        placed("Uzak", 1, 40f, left = 130f, right = 170f),
        placed("Ülkelerdeki", 1, 40f, left = 175f, right = 255f),
        placed("rüyalar.", 1, 40f, left = 260f, right = 300f),
        placed("Gece boyunca görülen rüyalar hep oradaydı.", 1, 52f),
      )
    assertEquals(
      listOf("Rüyalar...", "Uzak Ülkelerdeki rüyalar.", "Gece boyunca görülen rüyalar hep oradaydı."),
      segments.drop(1),
    )
  }

  @Test
  fun centeredLineThatStartsInLowercaseContinuesTheLineBefore() {
    val segments =
      placedTexts(
        placed("Bu ad, ÖRNEK Yayınevi şirketinin", 0, 0f, left = 40f, right = 260f),
        placed("kayıtlı markasıdır", 1, 24f, left = 100f, right = 200f),
        placed("ÖRNEK KİTAP", 2, 60f, left = 110f, right = 190f),
      )
    assertEquals(listOf("Bu ad, ÖRNEK Yayınevi şirketinin kayıtlı markasıdır", "ÖRNEK KİTAP"), segments)
  }

  @Test
  fun capitalReferenceListAfterASentenceIsNotAHeading() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("She reaches whatever goals she may set for herself.", 1, 40f),
        placed("(#4A, #4C, #7B, #19)", 1, 52f, right = 120f),
        placed("A second method is simpler and more direct.", 1, 64f, left = 15f),
      )
    assertEquals(
      listOf("She reaches whatever goals she may set for herself. (#4A, #4C, #7B, #19) A second method is simpler and more direct."),
      segments.drop(1),
    )
  }

  @Test
  fun headingWrappedOntoASecondRowIsOneSegment() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("3. HAYAT HİKÂYELERİ VE SEÇME YAZI", 1, 40f, left = 40f, right = 260f),
        placed("DERGİLERİ", 1, 52f, left = 115f, right = 185f),
        placed("Bu kitabın önceki cildindeki eserlerden başka şunlara", 1, 64f, left = 15f),
        placed("da bakıldı.", 1, 76f, right = 80f),
      )
    assertEquals("3. HAYAT HİKÂYELERİ VE SEÇME YAZI DERGİLERİ", segments[1])
    assertEquals("Bu kitabın önceki cildindeki eserlerden başka şunlara da bakıldı.", segments[2])
  }

  /** A line of a real cover page, with its characters spread evenly over its box. */
  private fun cover(
    text: String,
    blockIndex: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    fontSize: Float,
    baseline: Float,
  ): TextLine {
    val step = (right - left) / text.length
    val x0 = text.indices.map { left + it * step }
    return TextLine(text, PdfRect(left, top, right, bottom), fontSize, baseline, blockIndex, x0, x0.map { it + step })
  }

  /** The cover and contents page of a public-domain novel, as the PDF extractor reports it. */
  private val jekyllCover =
    listOf(
      cover("The Strange Case", 0, 45.8f, 117.6f, 370.2f, 149.7f, 33.00f, 142.50f),
      cover("Of Dr. Jekyll", 1, 85.6f, 167.0f, 330.5f, 199.2f, 33.00f, 192.00f),
      cover("And Mr. Hyde", 1, 75.9f, 216.6f, 340.2f, 248.7f, 33.00f, 241.50f),
      cover("by Robert Louis Stevenson", 2, 112.8f, 293.5f, 307.2f, 309.6f, 16.50f, 306.00f),
      cover("Contents", 3, 177.3f, 375.3f, 242.7f, 387.3f, 16.50f, 387.00f),
      cover("STORY OF THE DOOR", 4, 77.6f, 415.9f, 191.2f, 423.9f, 10.99f, 423.75f),
      cover("SEARCH FOR MR. HYDE", 5, 77.6f, 434.7f, 204.5f, 442.7f, 10.99f, 442.50f),
      cover("DR. JEKYLL WAS QUITE AT EASE", 6, 77.6f, 453.4f, 251.4f, 463.3f, 10.99f, 461.25f),
      cover("THE CAREW MURDER CASE", 7, 77.6f, 471.5f, 225.7f, 479.4f, 10.99f, 479.25f),
      cover("INCIDENT OF THE LETTER", 8, 77.6f, 490.2f, 220.3f, 498.2f, 10.99f, 498.00f),
      cover("INCIDENT OF DR. LANYON", 9, 77.6f, 508.2f, 219.8f, 516.2f, 10.99f, 516.00f),
      cover("INCIDENT AT THE WINDOW", 10, 77.6f, 526.9f, 228.0f, 534.9f, 10.99f, 534.75f),
    )

  @Test
  fun titleInLargeTypeOverSeveralBlocksIsOneSegment() {
    val segments = Segmenter.paneSegments(listOf(PageText(0, PageOrigin.TEXT, jekyllCover, emptyList())), 0, en).map { it.text }
    assertEquals(
      listOf(
        "The Strange Case Of Dr. Jekyll And Mr. Hyde",
        "by Robert Louis Stevenson",
        "Contents",
        "STORY OF THE DOOR",
      ),
      segments.take(4),
    )
  }

  @Test
  fun largeFirstLetterBesideTheFirstLinesIsNotATitle() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("T", 1, 40f, left = 0f, right = 24f, fontSize = 30f),
        placed("he night was cold and the river ran high under", 1, 42f, left = 30f),
        placed("the old bridge.", 1, 54f, right = 90f),
      )
    assertEquals("T he night was cold and the river ran high under the old bridge.", segments[1])
  }

  @Test
  fun largerLabelBesideBodyTextOnOneRowDoesNotEndTheSentence() {
    val segments =
      placedTexts(
        placed("Thanks", 0, 0f, right = 100f, fontSize = 12f),
        placed("The Survey Office of the", 0, 1f, left = 150f, right = 300f, fontSize = 9f),
        placed("City Library thanks him for", 0, 11f, left = 165f, right = 300f, fontSize = 9f),
        placed("twenty years of service.", 0, 21f, left = 150f, right = 280f, fontSize = 9f),
      )
    assertEquals(
      listOf("Thanks The Survey Office of the City Library thanks him for twenty years of service."),
      segments,
    )
  }

  @Test
  fun lineEndingInAHyphenIsNotAHeading() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("Kasabada elçiyle yapılan görüşmeyi bıraktığımız ye-", 1, 40f, fontSize = 12f),
        placed("[1] Kâtip Efendinin defterinde bulunan mektup, no. 146.", 1, 50f, left = 15f, fontSize = 9f),
      )
    assertEquals("Kasabada elçiyle yapılan görüşmeyi bıraktığımız ye- [1] Kâtip Efendinin defterinde bulunan mektup, no. 146.", segments[1])
  }

  @Test
  fun ornamentRowIsNotAHeading() {
    val segments =
      placedTexts(
        *bodyAbove,
        placed("* * *", 1, 40f, left = 130f, right = 170f),
        placed("Sabah oldu ve herkes kalkıp", 1, 60f, left = 15f),
        placed("gitti.", 1, 72f, right = 50f),
      )
    assertEquals("* * * Sabah oldu ve herkes kalkıp gitti.", segments[1])
  }

  @Test
  fun sentencesThatShareARowShareTheirParagraph() {
    val lines =
      listOf(
        placed("Dedi ve önden yürüdü. Konuk da onun ardından", 0, 0f, left = 15f),
        placed("geldi. Avluya varınca mızrağı duvara dayadı ve", 0, 12f),
        placed("oturdu.", 0, 24f, right = 60f),
        placed("Akşam olunca herkes içeri girdi.", 1, 36f, left = 15f, right = 220f),
      )
    val segments = Segmenter.paneSegments(listOf(PageText(0, PageOrigin.TEXT, lines, emptyList())), 0, tr)
    assertEquals(
      listOf(
        "Dedi ve önden yürüdü.",
        "Konuk da onun ardından geldi.",
        "Avluya varınca mızrağı duvara dayadı ve oturdu.",
        "Akşam olunca herkes içeri girdi.",
      ),
      segments.map { it.text },
    )
    assertEquals(listOf(0, 0, 0, 1), segments.map { it.paragraphIndex })
  }

  /**
   * A line of 10 pt characters on a 12 pt baseline grid ([row] steps of 20 pt), set against a
   * column edge at x = 400: right-aligned for right-to-left text, left-aligned at 0 otherwise.
   * [indent] moves its start side into the column.
   */
  private fun columnLine(
    text: String,
    blockIndex: Int,
    row: Float,
    rtl: Boolean,
    indent: Float = 0f,
  ): TextLine {
    val width = text.length * 10f
    val left = if (rtl) 400f - indent - width else indent
    val x0 = text.indices.map { if (rtl) left + width - (it + 1) * 10f else left + it * 10f }
    val top = row * 20f
    return TextLine(text, PdfRect(left, top, left + width, top + 12f), 12f, top + 10f, blockIndex, x0, x0.map { it + 10f })
  }

  private fun caselessPage(
    pageIndex: Int,
    vararg lines: TextLine,
  ): PageText = PageText(pageIndex, PageOrigin.TEXT, lines.toList(), emptyList())

  @Test
  fun caselessBlocksWithoutGapFormOneSentence() {
    val page =
      caselessPage(
        0,
        columnLine("وقد كساني كسوة", 0, 0f, rtl = true),
        columnLine("مليحة فاخرة.", 1, 1f, rtl = true),
        columnLine("وأنا كلما اشق", 2, 2f, rtl = true),
        columnLine("على جانب البحر.", 3, 3f, rtl = true),
      )
    val segments = Segmenter.paneSegments(listOf(page), 0, Locale.forLanguageTag("ar"))
    assertEquals(listOf("وقد كساني كسوة مليحة فاخرة.", "وأنا كلما اشق على جانب البحر."), segments.map { it.text })
  }

  @Test
  fun caselessBlockAfterGapOrIndentStartsParagraph() {
    val gap =
      caselessPage(
        0,
        columnLine("עמדתי ואתן להן", 0, 0f, rtl = true),
        columnLine("לעבור על פני השערים", 0, 1f, rtl = true),
        columnLine("כל זה מוזר היה בעיני", 1, 2f, rtl = true),
        columnLine("הנה תאבדי את ספרך", 2, 3.6f, rtl = true),
      )
    val indented =
      caselessPage(
        0,
        columnLine("עמדתי ואתן להן", 0, 0f, rtl = true),
        columnLine("לעבור על פני השערים", 0, 1f, rtl = true),
        columnLine("כל זה מוזר היה בעיני", 1, 2f, rtl = true),
        columnLine("הנה תאבדי את ספרך", 2, 3f, rtl = true, indent = 30f),
      )
    for (page in listOf(gap, indented)) {
      val segments = Segmenter.paneSegments(listOf(page), 0, Locale.forLanguageTag("he"))
      assertEquals(listOf("עמדתי ואתן להן לעבור על פני השערים כל זה מוזר היה בעיני", "הנה תאבדי את ספרך"), segments.map { it.text })
      assertEquals(listOf(0, 1), segments.map { it.paragraphIndex })
    }
  }

  @Test
  fun caselessSentenceCrossesPageWithStableIds() {
    val he = Locale.forLanguageTag("he")
    val pages =
      listOf(
        caselessPage(0, columnLine("התחלה.", 0, 0f, rtl = true)),
        caselessPage(1, columnLine("שם. הוא הלך אל", 0, 0f, rtl = true)),
        caselessPage(2, columnLine("הבית. ואז ישב", 0, 0f, rtl = true)),
        caselessPage(3, columnLine("ליד החלון. סוף.", 0, 0f, rtl = true)),
        caselessPage(4, columnLine("עוד.", 0, 0f, rtl = true)),
      )
    val onTwo = Segmenter.paneSegments(pages.subList(0, 4), 2, he)
    assertEquals(listOf("הוא הלך אל הבית.", "ואז ישב ליד החלון."), onTwo.map { it.text })
    assertEquals(listOf(1, 2), onTwo.first().pageSpans.map { it.pageIndex })
    val onThree = Segmenter.paneSegments(pages.subList(1, 5), 3, he)
    assertEquals(onTwo.last().id, onThree.first { it.text == "ואז ישב ליד החלון." }.id)
    assertEquals(onTwo.last().pageSpans.map { it.pageIndex }, listOf(2, 3))
  }

  @Test
  fun caselessOcrSentenceCrossesPageDespiteUnevenBoxHeights() {
    val ar = Locale.forLanguageTag("ar")
    val pages =
      listOf(
        PageText(0, PageOrigin.OCR, listOf(columnLine("وقد كساني كسوة", 0, 0f, rtl = true).copy(fontSize = 50f)), emptyList()),
        PageText(1, PageOrigin.OCR, listOf(columnLine("مليحة فاخرة.", 0, 0f, rtl = true).copy(fontSize = 44f)), emptyList()),
      )
    assertEquals(listOf("وقد كساني كسوة مليحة فاخرة."), Segmenter.paneSegments(pages, 1, ar).map { it.text })
  }

  @Test
  fun japaneseLinesJoinWithoutSpace() {
    val ja = Locale.JAPANESE
    val page =
      caselessPage(
        0,
        columnLine("お伴しますから其の時", 0, 0f, rtl = false),
        columnLine("ゆつくり見せて下さい。", 1, 1f, rtl = false),
      )
    assertEquals(listOf("お伴しますから其の時ゆつくり見せて下さい。"), Segmenter.paneSegments(listOf(page), 0, ja).map { it.text })
  }

  @Test
  fun closingBracketAfterSpaceStaysWithItsSentence() {
    assertEquals(listOf("「よろしく賴むよ。 」", "「次だ。 」"), texts(listOf("「よろしく賴むよ。 」「次だ。 」"), locale = Locale.JAPANESE))
  }

  @Test
  fun aJapaneseCornerBracketQuoteStaysOneSegment() {
    val ja = Locale.JAPANESE
    assertEquals(
      listOf("「だから賴みたい事があると云つたぢやないか。 後で追々わかるよ。 」", "「それでもあなた……。 」"),
      texts(listOf("「だから賴みたい事があると云つたぢやないか。 後で追々わかるよ。 」「それでもあなた……。 」"), locale = ja),
    )
    assertEquals(listOf("『寒い。暗い。』と彼は言つた。"), texts(listOf("『寒い。暗い。』と彼は言つた。"), locale = ja))
  }

  @Test
  fun aCornerBracketThatNeverClosesDoesNotHoldTheSentencesTogether() {
    val ja = Locale.JAPANESE
    assertEquals(listOf("「寒い。", "暗い。"), texts(listOf("「寒い。暗い。"), locale = ja))
  }

  @Test
  fun japaneseQuotativeParticleContinuesTheSentence() {
    assertEquals(
      listOf("「今晩はようこそ。 」と女將は言つた。", "吉岡は立つた。"),
      texts(listOf("「今晩はようこそ。 」と女將は言つた。吉岡は立つた。"), locale = Locale.JAPANESE),
    )
  }

  @Test
  fun closingBracketAfterSpaceEndsTheBlock() {
    val page =
      caselessPage(
        0,
        columnLine("「見せて下さい。 」", 0, 0f, rtl = false),
        columnLine("「よろしく賴むよ。 」", 1, 1f, rtl = false),
      )
    val segments = Segmenter.paneSegments(listOf(page), 0, Locale.JAPANESE)
    assertEquals(listOf("「見せて下さい。 」", "「よろしく賴むよ。 」"), segments.map { it.text })
    assertEquals(listOf(0, 1), segments.map { it.paragraphIndex })
  }

  @Test
  fun abbreviationsInCapitalsDoNotSplit() {
    assertEquals(listOf("SEARCH FOR MR. HYDE"), texts(listOf("SEARCH FOR MR. HYDE"), locale = en))
    assertEquals(listOf("INCIDENT OF DR. LANYON"), texts(listOf("INCIDENT OF DR. LANYON"), locale = en))
  }

  @Test
  fun languageAbbreviationsDoNotSplit() {
    assertEquals(
      listOf("Μετά το πρόγευμα η κ. Μαλβίνα έφυγε.", "Ήταν αργά."),
      texts(listOf("Μετά το πρόγευμα η κ. Μαλβίνα έφυγε. Ήταν αργά."), locale = Locale.forLanguageTag("el")),
    )
    assertEquals(
      listOf("La Sra. Doña Pepa llegó.", "Era tarde."),
      texts(listOf("La Sra. Doña Pepa llegó. Era tarde."), locale = Locale.forLanguageTag("es")),
    )
  }

  @Test
  fun blockInSmallerTypeDoesNotContinueBodyText() {
    val body = line("Più lo ritagliava e lo scorciva", 0, 0)
    val caption = line("impertinente diventava lungo", 1, 1).copy(fontSize = 8f)
    val segments = Segmenter.paneSegments(listOf(PageText(0, PageOrigin.TEXT, listOf(body, caption), emptyList())), 0, Locale.ITALIAN)
    assertEquals(listOf("Più lo ritagliava e lo scorciva", "impertinente diventava lungo"), segments.map { it.text })
  }

  @Test
  fun lowercaseWordsThatLookLikeAbbreviationsEndASentence() {
    assertEquals(listOf("He ate a fig.", "Then he left."), texts(listOf("He ate a fig. Then he left."), locale = en))
    assertEquals(
      listOf("Il parlait du vol.", "Point d'armes dans la maison."),
      texts(listOf("Il parlait du vol. Point d'armes dans la maison."), locale = Locale.FRENCH),
    )
    assertEquals(
      listOf("Невольное волнение овладело им.", "Карета подъехала и остановилась."),
      texts(listOf("Невольное волнение овладело им. Карета подъехала и остановилась."), locale = Locale.forLanguageTag("ru")),
    )
    assertEquals(listOf("Tek geçimleri av.", "Kışın da çalışırlar."), texts(listOf("Tek geçimleri av. Kışın da çalışırlar.")))
    assertEquals(listOf("See Fig. 3 and Vol. 2 for details."), texts(listOf("See Fig. 3 and Vol. 2 for details."), locale = en))
  }

  @Test
  fun japaneseSentenceOpeningWithToAfterAQuoteStartsANewSentence() {
    val ja = Locale.JAPANESE
    assertEquals(listOf("「もう帰る。」", "ところが彼は残った。"), texts(listOf("「もう帰る。」ところが彼は残った。"), locale = ja))
    assertEquals(listOf("「寒いね。」", "とても寒い朝だった。"), texts(listOf("「寒いね。」とても寒い朝だった。"), locale = ja))
    assertEquals(listOf("「寒いね。」と言った。"), texts(listOf("「寒いね。」と言った。"), locale = ja))
  }

  @Test
  fun greekQuestionMarkEndsASentenceBeforeACapital() {
    val el = Locale.forLanguageTag("el")
    assertEquals(listOf("Τι θέλεις;", "Δεν ξέρω."), texts(listOf("Τι θέλεις; Δεν ξέρω."), locale = el))
    assertEquals(
      listOf("«Διατί η κυρία σου δεν φαίνεται;", "Διατί κρύπτεται;", "Μήπως είναι άσχημη;»"),
      texts(listOf("«Διατί η κυρία σου δεν φαίνεται; Διατί κρύπτεται; Μήπως είναι άσχημη;»"), locale = el),
    )
    assertEquals(listOf("Τι θέλεις; είπε εκείνος."), texts(listOf("Τι θέλεις; είπε εκείνος."), locale = el))
    assertEquals(listOf("Wait; Then go."), texts(listOf("Wait; Then go."), locale = en))
  }

  @Test
  fun closerWrappedOntoALineOfItsOwnClosesTheSentenceBefore() {
    val page =
      caselessPage(
        0,
        columnLine("兎に角惜しい藝人でしたな。", 0, 0f, rtl = false),
        columnLine("」", 1, 1f, rtl = false),
        columnLine("「もう四五年壽命があつたらと思ひます。」", 2, 2f, rtl = false),
      )
    val segments = Segmenter.paneSegments(listOf(page), 0, Locale.JAPANESE)
    assertEquals(listOf("兎に角惜しい藝人でしたな。」", "「もう四五年壽命があつたらと思ひます。」"), segments.map { it.text })
  }

  @Test
  fun caselessHeadingNoteOrTitleLineDoesNotRunIntoTheBody() {
    // A heading that does not reach the end of the line (ja), a short title line (fa, he).
    val ja =
      caselessPage(
        0,
        columnLine("はしがき", 0, 0f, rtl = false),
        columnLine("おのれ志いまだ定らざりし頃より書きためし", 1, 1f, rtl = false),
        columnLine("文の中より選びて一巻となしぬ。", 1, 2f, rtl = false),
      )
    assertEquals(listOf("はしがき", "おのれ志いまだ定らざりし頃より書きためし文の中より選びて一巻となしぬ。"), segmentTexts(ja, "ja"))
    val fa =
      caselessPage(
        0,
        columnLine("بوف کور", 0, 0f, rtl = true),
        columnLine("از تالیفات صادق هدایت که در سال", 1, 1f, rtl = true),
      )
    assertEquals(listOf("بوف کور", "از تالیفات صادق هدایت که در سال"), segmentTexts(fa, "fa"))
    val he =
      caselessPage(
        0,
        columnLine("כל הספר בדף אחד", 0, 0f, rtl = true),
        columnLine("פרקי הספר: א | ב | ג | ד | ה | ו | ז", 1, 1f, rtl = true),
      )
    assertEquals(listOf("כל הספר בדף אחד", "פרקי הספר: א | ב | ג | ד | ה | ו | ז"), segmentTexts(he, "he"))
    // A note in smaller type before body text of the same width (zh).
    val zh =
      caselessPage(
        0,
        columnLine("参阅维基百科中的中国哲学老庄思想", 0, 0f, rtl = false).copy(fontSize = 9.8f),
        columnLine("道德經的版本包括很多種類和注釋", 1, 1f, rtl = false),
      )
    assertEquals(listOf("参阅维基百科中的中国哲学老庄思想", "道德經的版本包括很多種類和注釋"), segmentTexts(zh, "zh"))
  }

  @Test
  fun numberMarkerInSmallerTypeStaysWithTheTextAfterIt() {
    val body = line("Detto fatto, prese l'ascia.", 0, 0)
    val marker = line("[7]", 1, 1).copy(fontSize = 7f)
    val next = line("andare la prima asciata.", 2, 2)
    val segments = Segmenter.paneSegments(listOf(PageText(0, PageOrigin.TEXT, listOf(body, marker, next), emptyList())), 0, Locale.ITALIAN)
    assertEquals(listOf("Detto fatto, prese l'ascia.", "[7] andare la prima asciata."), segments.map { it.text })
  }

  @Test
  fun ocrLinesOfUnevenHeightStillContinue() {
    val full = line("istihlâl addedil-", 0, 0).copy(fontSize = 63f * 0.8f)
    val tail = line("miştir. Sonra gitti.", 1, 1).copy(fontSize = 50f * 0.8f)
    val page = PageText(0, PageOrigin.OCR, listOf(full, tail), emptyList())
    assertEquals(listOf("istihlâl addedilmiştir.", "Sonra gitti."), Segmenter.paneSegments(listOf(page), 0, tr).map { it.text })
  }

  private fun segmentTexts(
    page: PageText,
    language: String,
  ): List<String> = Segmenter.paneSegments(listOf(page), 0, Locale.forLanguageTag(language)).map { it.text }

  private val ota = Locale("ota")

  private val ottomanWords = listOf("بو", "کتاب", "عثمانلی", "لسانیله", "یازلمشدر", "و", "مملکتک", "احوالنی", "بیان", "ایدر")

  /** [count] Ottoman words without punctuation, cycling a fixed list from word [from] on. */
  private fun ottomanWords(
    from: Int,
    count: Int,
  ): String = (from until from + count).joinToString(" ") { ottomanWords[it % ottomanWords.size] }

  /** A right-to-left text page of one block, one line per entry of [lines], right-aligned at x = 2000. */
  private fun ottomanPage(
    pageIndex: Int,
    lines: List<String>,
  ): PageText =
    PageText(
      pageIndex,
      PageOrigin.TEXT,
      lines.mapIndexed { row, text ->
        val width = text.length * 10f
        val x0 = text.indices.map { 2000f - (it + 1) * 10f }
        val top = row * 20f
        TextLine(text, PdfRect(2000f - width, top, 2000f, top + 12f), 12f, top + 10f, 0, x0, x0.map { it + 10f })
      },
      emptyList(),
    )

  private fun wordCount(text: String): Int = text.split(' ').count { it.isNotEmpty() }

  @Test
  fun ottomanVerseLinesStaySeparate() {
    // Rübâb-ı Şikeste (1910), "Zekâ", public domain: each line opens with a quotation mark or a
    // dash after a line that ended in punctuation, so each is a line of verse on its own.
    val lines =
      listOf(
        "او کون اوشعرینی آلبت کلیر اوقوردی بکا :",
        "— بوشعری فکرمه کیمدر بیلیرمیسک ملیء ؟",
        "« حقیقت ... آه حقیقت ! اونک ظلالنده",
        "« وجوده کلمشه بکزر حیات ، روح ، ذکا .",
      )
    val segments = Segmenter.paneSegments(listOf(ottomanPage(0, lines)), 0, ota)

    assertEquals(lines, segments.map { it.text })
  }

  @Test
  fun ottomanProseLineAfterACommaJoinsTheNextLine() {
    // A prose line that ends in a comma and a next line without an opening mark go on as one sentence.
    val lines = listOf("بو کتاب عثمانلی لسانیله یازلمشدر ،", "و مملکتک احوالنی بیان ایدر .")
    val segments = Segmenter.paneSegments(listOf(ottomanPage(0, lines)), 0, ota)

    assertEquals(listOf(lines.joinToString(" ")), segments.map { it.text })
  }

  @Test
  fun ottomanRunOnPageSplitsAtFortyWords() {
    val lines = (0 until 12).map { ottomanWords(it * 25, 25) }
    val page = ottomanPage(0, lines)
    val segments = Segmenter.paneSegments(listOf(page), 0, ota)
    assertEquals(300, segments.sumOf { wordCount(it.text) })
    assertTrue(segments.all { wordCount(it.text) <= 40 })
    // No sentence ends inside a line: every cut falls on a line end.
    assertEquals(lines, segments.map { it.text })
    assertEquals((0 until 12).map { "p0:s$it" }, segments.map { it.id })
    assertEquals(segments, Segmenter.paneSegments(listOf(page), 0, ota))

    // Lines longer than 40 words leave no line end in reach, so the cut falls after the 40th word.
    val long = ottomanPage(0, (0 until 3).map { ottomanWords(it * 60, 60) })
    val counts = Segmenter.paneSegments(listOf(long), 0, ota).map { wordCount(it.text) }
    assertEquals(listOf(40, 20, 40, 20, 40, 20), counts)

    // A page's ids are the same in every window that serves them.
    val book = (0 until 4).map { p -> ottomanPage(p, (0 until 12).map { ottomanWords(p * 300 + it * 25, 25 + it % 3 * 10) }) }
    val served = (0 until 4).associateWith { p -> Segmenter.paneSegments(book.subList(maxOf(0, p - 2), minOf(4, p + 2)), p, ota) }
    for (p in 0 until 3) {
      val later = served.getValue(p + 1).associateBy { it.id }
      for (segment in served.getValue(p)) later[segment.id]?.let { assertEquals(segment.text, it.text) }
    }
    assertTrue(served.values.flatten().all { wordCount(it.text) <= 40 })
  }

  @Test
  fun ottomanSentencesWithPunctuationKeepTheirBoundaries() {
    val page = ottomanPage(0, listOf("بو کتاب عثمانلی لسانیله یازلمشدر. مملکتک احوالنی", "بیان ایدر. و بو کتاب"))
    val segments = Segmenter.paneSegments(listOf(page), 0, ota)
    assertEquals(listOf("بو کتاب عثمانلی لسانیله یازلمشدر.", "مملکتک احوالنی بیان ایدر.", "و بو کتاب"), segments.map { it.text })
  }

  @Test
  fun sourcesMapEveryCharBackToLine() {
    val lines = (0 until 12).map { ottomanWords(it * 7, 15 + it % 4) }
    val page = ottomanPage(0, lines)
    val segments = Segmenter.paneSegments(listOf(page), 0, ota, keepSources = true)
    assertTrue(segments.isNotEmpty())
    for (segment in segments) {
      val sources = segment.sources!!
      assertEquals(segment.text.length, sources.size)
      segment.text.indices.forEach { i ->
        val source = sources[i]
        if (source == null) {
          // Only the spaces that join two lines have no source.
          assertEquals(' ', segment.text[i])
        } else {
          assertEquals(0, source.pageIndex)
          assertEquals(segment.text[i], page.lines[source.line].text[source.char])
        }
      }
      val joins = (1 until sources.size).count { sources[it - 1] != null && sources.getOrNull(it + 1) != null && sources[it] == null }
      val lineChanges = sources.filterNotNull().zipWithNext().count { (a, b) -> a.line != b.line }
      assertEquals(lineChanges, joins)
    }
    // The same text and ids as without sources.
    assertEquals(Segmenter.paneSegments(listOf(page), 0, ota).map { it.id to it.text }, segments.map { it.id to it.text })
  }

  @Test
  fun sourcesAbsentByDefault() {
    val page = pageText(0, listOf("Bir. İki?", "Üç!"))
    assertTrue(Segmenter.paneSegments(listOf(page), 0, tr).all { it.sources == null })
  }

  @Test
  fun turkishSegmentationUnchanged() {
    // A Turkish run-on paragraph of 60 words stays one sentence: the 40-word cut is for Ottoman only.
    val words = (0 until 60).joinToString(" ") { "kelime$it" }
    val page = pageText(0, listOf(words.substringBefore(" kelime30"), "kelime30" + words.substringAfter(" kelime30")))
    assertEquals(listOf(words), Segmenter.paneSegments(listOf(page), 0, tr).map { it.text })
    assertEquals(listOf("p0:s0"), Segmenter.paneSegments(listOf(page), 0, tr).map { it.id })
    val withSources = Segmenter.paneSegments(listOf(page), 0, tr, keepSources = true)
    assertEquals(listOf(words), withSources.map { it.text })
    assertEquals(listOf("Bir.", "İki?", "Üç!"), Segmenter.paneSegments(listOf(pageText(0, listOf("Bir. İki? Üç!"))), 0, tr).map { it.text })
  }
}
