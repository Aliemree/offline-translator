package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrLayoutTest {
  private fun ocr(
    text: String,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float = top + 30f,
  ): OcrTextLine = OcrTextLine(text, left, top, right, bottom, 0.99f)

  private fun column(
    name: String,
    left: Float,
    right: Float,
    count: Int = 10,
    top: Float = 100f,
  ): List<OcrTextLine> = (0 until count).map { ocr("$name$it line of running text here", left, top + it * 40f, right) }

  @Test
  fun spreadSplitAtGutterLeftThenRight() {
    val left = column("L", 100f, 700f)
    val right = column("R", 900f, 1500f)
    val groups = SpreadSplitter.split((right + left).shuffled(java.util.Random(7)), 1600, 1000, rtl = false)
    assertEquals(listOf(left, right), groups)
  }

  @Test
  fun rtlSpreadReadsRightColumnFirst() {
    val left = column("L", 100f, 700f)
    val right = column("R", 900f, 1500f)
    assertEquals(listOf(right, left), SpreadSplitter.split(left + right, 1600, 1000, rtl = true))
  }

  @Test
  fun portraitTwoColumnPageReadsLeftThenRight() {
    val left = column("L", 50f, 450f)
    val right = column("R", 550f, 950f)
    assertEquals(listOf(left, right), SpreadSplitter.split(right + left, 1000, 1400, rtl = false))
  }

  @Test
  fun narrowGapKeepsOneColumn() {
    val left = column("L", 100f, 795f)
    val right = column("R", 805f, 1500f)
    assertEquals(1, SpreadSplitter.split(left + right, 1600, 1000, rtl = false).size)
  }

  @Test
  fun singleColumnSpreadNotSplit() {
    val lines = column("C", 200f, 1400f)
    assertEquals(listOf(lines), SpreadSplitter.split(lines, 1600, 1000, rtl = false))
  }

  @Test
  fun captionAcrossGutterKeepsColumnOrder() {
    val left = column("L", 100f, 700f)
    val right = column("R", 900f, 1500f)
    val caption = ocr("Figure caption across both pages", 300f, 900f, 1330f)
    assertEquals(listOf(left, right + caption), SpreadSplitter.split(left + right + caption, 1600, 1000, rtl = false))
  }

  @Test
  fun shortChapterEndPageBesideFullPageSplits() {
    val left = column("L", 100f, 700f, count = 40, top = 20f)
    val right = column("R", 900f, 1500f, count = 4, top = 20f)
    assertEquals(listOf(left, right), SpreadSplitter.split(right + left, 1600, 2000, rtl = false))
  }

  @Test
  fun fewLinesOnOneSideKeepsOneColumn() {
    val left = column("L", 100f, 700f, count = 12)
    val label = column("R", 900f, 1100f, count = 2)
    assertEquals(1, SpreadSplitter.split(left + label, 1600, 1000, rtl = false).size)
  }

  @Test
  fun unsplitPageKeepsFarApartPartsInSeparateBlocks() {
    val left = column("L", 100f, 700f, count = 6)
    val right = listOf(ocr("R1 side note text here", 900f, 140f, 1400f), ocr("R2 side note text here", 900f, 180f, 1400f))
    val layout = OcrLayout.toRawLayout(0, left + right, 1600, 1000, 800f, 500f, rtl = false)
    for (block in layout.blocks) {
      val sides = block.lines.map { it.text.first() }.toSet()
      assertEquals(1, sides.size)
    }
    assertEquals(
      listOf("L0", "L1", "R1", "L2", "R2", "L3", "L4", "L5"),
      layout.blocks.flatMap { b -> b.lines.map { it.text.take(2) } },
    )
  }

  @Test
  fun sameRowOrderedByX() {
    val a = ocr("first", 100f, 100f, 300f)
    val b = ocr("second", 350f, 104f, 600f)
    val below = ocr("below", 100f, 160f, 300f)
    assertEquals(listOf(a, b, below), SpreadSplitter.split(listOf(below, b, a), 1000, 1400, rtl = false).single())
    assertEquals(listOf(b, a, below), SpreadSplitter.split(listOf(below, a, b), 1000, 1400, rtl = true).single())
  }

  @Test
  fun toRawLayoutConvertsPixelsToPoints() {
    val layout =
      OcrLayout.toRawLayout(3, listOf(ocr("Merhaba", 200f, 100f, 600f, 140f)), 1190, 1684, 595f, 842f, rtl = false)
    assertEquals(3, layout.pageIndex)
    assertEquals(1f, layout.imageCoverage)
    val line = layout.blocks.single().lines.single()
    assertEquals(listOf(100f, 50f, 300f, 70f), listOf(line.x0, line.y0, line.x1, line.y1))
    assertEquals(16f, line.fontSize, 1e-4f)
    assertEquals(line.text.length, line.charX0.size)
    assertEquals(line.text.length, line.charX1.size)
    assertEquals(100f, line.charX0.first())
    assertEquals(300f, line.charX1.last())
    assertEquals(line.charX1[0], line.charX0[1], 1e-4f)
  }

  @Test
  fun paragraphBreakOnLargeGap() {
    val first = (0 until 3).map { ocr("Line $it of the first paragraph", 100f, 100f + it * 40f, 700f) }
    val second = (0 until 3).map { ocr("Line $it of the next paragraph", 100f, 280f + 90f + it * 40f, 700f) }
    val layout = OcrLayout.toRawLayout(0, first + second, 1000, 1400, 500f, 700f, rtl = false)
    assertEquals(listOf(3, 3), layout.blocks.map { it.lines.size })
  }

  @Test
  fun paragraphBreakOnIndent() {
    val lines =
      listOf(
        ocr("A full line of body text here", 100f, 100f, 700f),
        ocr("ending line.", 100f, 140f, 400f),
        ocr("Indented start of the next one", 160f, 180f, 700f),
        ocr("and its second line of text", 100f, 220f, 700f),
      )
    val layout = OcrLayout.toRawLayout(0, lines, 1000, 1400, 500f, 700f, rtl = false)
    assertEquals(listOf(2, 2), layout.blocks.map { it.lines.size })
  }

  @Test
  fun sectionNumberAfterGapIsItsOwnBlock() {
    val first = (0 until 5).map { ocr("P1-$it line of the first paragraph", 100f, 100f + it * 40f, 700f) }
    val number = ocr("2", 390f, 400f, 410f)
    val second = (0 until 3).map { ocr("P2-$it line of the next paragraph", 100f, 540f + it * 40f, 700f) }
    val layout = OcrLayout.toRawLayout(0, first + number + second, 1000, 1400, 500f, 700f, rtl = false)
    assertEquals(
      listOf(first.map { it.text }, listOf("2"), second.map { it.text }),
      layout.blocks.map { b -> b.lines.map { it.text } },
    )
  }

  @Test
  fun poemYearAfterGapIsItsOwnBlock() {
    val poem = (0 until 6).map { ocr("V$it verse of the first poem", 100f, 100f + it * 40f, 600f) }
    val year = ocr("1820", 500f, 420f, 580f)
    val next = (0 until 3).map { ocr("N$it verse of the next poem", 100f, 560f + it * 40f, 600f) }
    val layout = OcrLayout.toRawLayout(0, poem + year + next, 1000, 1400, 500f, 700f, rtl = false)
    assertEquals(
      listOf(poem.map { it.text }, listOf("1820"), next.map { it.text }),
      layout.blocks.map { b -> b.lines.map { it.text } },
    )
  }

  @Test
  fun marginNumberDoesNotCutParagraph() {
    val verses = (0 until 4).map { ocr("Verse line number $it of the poem", 100f, 100f + it * 40f, 700f) }
    val number = ocr("25", 40f, 140f, 70f)
    val layout = OcrLayout.toRawLayout(0, verses + number, 1000, 1400, 500f, 700f, rtl = false)
    assertEquals(1, layout.blocks.size)
    assertEquals(5, layout.blocks.single().lines.size)
  }

  @Test
  fun spreadColumnsBecomeSeparateBlocks() {
    val layout =
      OcrLayout.toRawLayout(0, column("L", 100f, 700f) + column("R", 900f, 1500f), 1600, 1000, 800f, 500f, rtl = false)
    assertEquals(listOf("L0", "R0"), layout.blocks.map { it.lines.first().text.take(2) })
  }

  /**
   * A scanned page: four text lines, a picture 12 line heights tall, four more lines. [inPicture]
   * are lines read from inside the picture, set in smaller type.
   */
  private fun pictureLayout(vararg inPicture: OcrTextLine): RawPageLayout {
    val above = (0 until 4).map { ocr("Quando ebbe trovato il nome al suo burattino,", 100f, 100f + it * 80f, 1400f, 170f + it * 80f) }
    val below = (0 until 4).map { ocr("Più lo ritagliava e lo scorciva, e più quel naso", 100f, 1300f + it * 80f, 1400f, 1370f + it * 80f) }
    return OcrLayout.toRawLayout(0, above + inPicture.toList() + below, 1500, 2600, 400f, 693f, rtl = false)
  }

  private fun RawPageLayout.texts(): List<String> = blocks.flatMap { block -> block.lines.map { it.text } }

  @Test
  fun letterFragmentsReadFromAPictureAreDropped() {
    val layout =
      pictureLayout(
        OcrTextLine("5", 480f, 1200f, 520f, 1224f, 0.9f),
        OcrTextLine("Cacn", 760f, 1210f, 830f, 1234f, 0.59f),
        OcrTextLine("Parlo chicstri-", 330f, 1140f, 550f, 1194f, 0.85f),
      )
    assertEquals(8, layout.texts().size)
  }

  @Test
  fun wordsAndCaptionsInAPictureStay() {
    val caption = OcrTextLine("E Pinocchio, invece di rendergli la parrucca, se la messe", 230f, 1150f, 1220f, 1197f, 1f)
    val label = OcrTextLine("BONCINI", 870f, 1200f, 960f, 1239f, 0.99f)
    val layout = pictureLayout(caption, label)
    assertEquals(10, layout.texts().size)
  }

  @Test
  fun smallFragmentsBetweenCloseLinesStay() {
    val lines = (0 until 8).map { ocr("riga di testo normale numero $it del libro", 100f, 100f + it * 70f, 1400f, 160f + it * 70f) }
    val note = OcrTextLine("t", 700f, 640f, 712f, 660f, 0.5f)
    val layout = OcrLayout.toRawLayout(0, lines + note, 1500, 2600, 400f, 693f, rtl = false)
    assertEquals(9, layout.texts().size)
  }

  @Test
  fun captionInMuchSmallerTypeStartsABlock() {
    val body = ocr("Allora la bocca smesse di ridere, ma cacciò fuori la lingua.", 100f, 100f, 1400f, 170f)
    val caption = ocr("Il gatto e la volpe", 500f, 180f, 900f, 218f)
    val layout = OcrLayout.toRawLayout(0, listOf(body, caption), 1500, 2600, 400f, 693f, rtl = false)
    assertEquals(2, layout.blocks.size)
  }

  /** Box heights measured on scanned Turkish and Italian pages: one paragraph, uneven boxes. */
  @Test
  fun bodyLinesOfUnevenBoxHeightShareABlock() {
    val pairs =
      listOf(
        ocr("istihlâl addedil-", 100f, 100f, 1400f, 163f) to ocr("miştir. Hammer bunu yazar.", 100f, 170f, 700f, 220f),
        ocr("müverrihleri bu muharebe-", 100f, 100f, 1400f, 157f) to ocr("den hiç bahsetmezler.", 100f, 165f, 600f, 208f),
        ocr("yaşayabilmek için taaddi-", 100f, 100f, 1400f, 172f) to ocr("yata ihtiyaçtan dolayı idi ki", 100f, 180f, 1400f, 237f),
        ocr("— Smetti di ridere, ti ripeto! — urlò con voce", 100f, 100f, 1400f, 174f) to ocr("minacciosa.", 100f, 180f, 400f, 237f),
        ocr("Lo zio gli disse che", 100f, 100f, 1400f, 174f) to ocr("non era vero.", 100f, 180f, 400f, 222f),
      )
    for ((first, second) in pairs) {
      val layout = OcrLayout.toRawLayout(0, listOf(first, second), 1500, 2600, 400f, 693f, rtl = false)
      assertEquals(first.text, 1, layout.blocks.size)
    }
  }

  @Test
  fun shortConfidentLineInAPictureStays() {
    val layout = pictureLayout(OcrTextLine("— Oh!", 600f, 1200f, 700f, 1240f, 0.97f))
    assertEquals(9, layout.texts().size)
  }

  @Test
  fun aCaptionInAPictureNeverSharesABlockWithTheBodyText() {
    // Measured on a scanned Pinocchio page: an engraver's signature, then a two-line caption, in a picture hole.
    val signature = OcrTextLine("Firenzt", 350f, 1140f, 480f, 1175f, 0.95f)
    val caption1 = OcrTextLine("Più lo ritagliava e lo scorciva, e più quel naso", 300f, 1220f, 1000f, 1256f, 0.97f)
    val caption2 = OcrTextLine("inpertinente diventava lungo.", 420f, 1257f, 880f, 1292f, 0.97f)
    val layout = pictureLayout(signature, caption1, caption2)
    val blocks = layout.blocks.map { block -> block.lines.map { it.text } }
    assertEquals(4, blocks.size)
    assertEquals(listOf("Firenzt"), blocks[1])
    assertEquals(listOf(caption1.text, caption2.text), blocks[2])
    assertEquals(4, blocks[3].size)
  }

  @Test
  fun aLatinReadingOfATallNarrowBoxIsDropped() {
    // A cover's spine or stamp read sideways: a box far taller than wide, with letters and digits.
    val body = (0 until 4).map { ocr("Le avventure di Pinocchio, storia di un burattino", 200f, 100f + it * 80f, 1400f, 170f + it * 80f) }
    val sideways = OcrTextLine("t9 0 19LL", 100f, 200f, 140f, 600f, 0.6f)
    val layout = OcrLayout.toRawLayout(0, body + sideways, 1500, 2600, 400f, 693f, rtl = false)
    assertEquals(4, layout.texts().size)
    // A vertical Japanese line is text.
    val japanese = OcrTextLine("吾輩は猫である", 100f, 200f, 140f, 600f, 0.9f)
    assertEquals(5, OcrLayout.toRawLayout(0, body + japanese, 1500, 2600, 400f, 693f, rtl = false).texts().size)
  }
}
