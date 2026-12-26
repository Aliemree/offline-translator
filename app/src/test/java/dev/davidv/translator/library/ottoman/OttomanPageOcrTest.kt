package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.scan.recognize.PdfModeRule
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageTransform
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.Segmenter
import dev.davidv.translator.library.text.WordLevelSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.QuoteKind
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.util.Locale

class OttomanPageOcrTest {
  private fun box(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
  ) = DocumentQuad(DocumentPoint(left, top), DocumentPoint(right, top), DocumentPoint(right, bottom), DocumentPoint(left, bottom))

  private fun word(
    text: String,
    left: Float,
    right: Float,
    level: WordLevel = WordLevel.OK,
    top: Float = 100f,
  ) = RecognizedWord(text, box(left, top, right, top + 40f), 0.9f, level)

  private fun line(vararg words: RecognizedWord): RecognizedLine {
    val left = words.minOf { it.quad.topLeft.x }
    val right = words.maxOf { it.quad.topRight.x }
    val top = words.minOf { it.quad.topLeft.y }
    return RecognizedLine(words.toList(), TextDirection.RTL, "Arab", 0.9f, box(left, top, right, top + 40f))
  }

  private fun page(vararg lines: RecognizedLine) =
    RecognizedPage(
      OttomanPrintedRecognizer.ID,
      "arabic-v5:2178136",
      1000u,
      1400u,
      lines.toList(),
    )

  // One pixel is half a point, on both axes.
  private val toPdf = PageTransform(0.5f, 0.5f)

  @Test
  fun wordsJoinInLogicalOrderWithBoxes() {
    // Logical order: "سنه" (right), then "١٣٢٦" (left).
    val recognized = page(line(word("سنه", 600f, 900f), word("١٣٢٦", 200f, 520f)))

    val text = OttomanPageOcr.toPageText(recognized, 3, toPdf)

    assertEquals(3, text.pageIndex)
    assertEquals(PageOrigin.OCR, text.origin)
    assertEquals("ota:arabic-v5", text.ocrModel)
    val only = text.lines.single()
    assertEquals("سنه ١٣٢٦", only.text)
    assertEquals(100f, only.rect.left, 0.01f)
    assertEquals(450f, only.rect.right, 0.01f)
    assertEquals(50f, only.rect.top, 0.01f)
    assertEquals(70f, only.rect.bottom, 0.01f)
    assertEquals(only.text.length, only.charX0.size)
    assertEquals(only.text.length, only.charX1.size)
    // The space lies in the gap between the two words.
    assertEquals(260f, only.charX0[3], 0.01f)
    assertEquals(300f, only.charX1[3], 0.01f)
  }

  @Test
  fun rtlCharEdgesDescendFromRight() {
    val text = OttomanPageOcr.toPageText(page(line(word("کتاب", 200f, 600f))), 0, toPdf).lines.single()

    // 400 px over four letters: 50 pt per letter, the first logical letter at the right.
    assertEquals(listOf(250f, 200f, 150f, 100f), text.charX0)
    assertEquals(listOf(300f, 250f, 200f, 150f), text.charX1)
    for (i in text.charX0.indices) assertTrue(text.charX0[i] <= text.charX1[i])
  }

  @Test
  fun digitWordEdgesRunLeftToRight() {
    val text = OttomanPageOcr.toPageText(page(line(word("١٣٢٦", 200f, 600f))), 0, toPdf).lines.single()

    assertEquals(listOf(100f, 150f, 200f, 250f), text.charX0)
  }

  @Test
  fun wordLevelsMatchWords() {
    val recognized =
      page(
        line(word("دولت", 700f, 900f), word("عثمانیه", 300f, 650f, WordLevel.CHECK)),
        line(word("بر", 800f, 900f, top = 200f)),
      )

    val text = OttomanPageOcr.toPageText(recognized, 0, toPdf)

    assertEquals(
      listOf(
        WordLevelSpan(0, 0, 4, "OK"),
        WordLevelSpan(0, 5, 12, "CHECK"),
        WordLevelSpan(1, 0, 2, "OK"),
      ),
      text.wordLevels,
    )
    for (span in text.wordLevels!!) {
      val lineText = text.lines[span.line].text
      assertTrue(span.end <= lineText.length)
      assertTrue(lineText.substring(span.start, span.end).isNotBlank())
    }
  }

  @Test
  fun unreadableWordStaysInOriginalText() {
    val recognized = page(line(word("دولت", 700f, 900f), word("ؤڭ", 500f, 650f, WordLevel.UNREADABLE), word("علیه", 200f, 450f)))

    val text = OttomanPageOcr.toPageText(recognized, 0, toPdf)

    assertEquals("دولت ؤڭ علیه", text.lines.single().text)
    assertEquals(WordLevelSpan(0, 5, 7, "UNREADABLE"), text.wordLevels!![1])
  }

  @Test
  fun lineWithoutWordsIsLeftOut() {
    val empty = RecognizedLine(emptyList(), TextDirection.RTL, "Arab", 0f, box(0f, 0f, 10f, 10f))
    val recognized = page(empty, line(word("بر", 800f, 900f, top = 200f)))

    val text = OttomanPageOcr.toPageText(recognized, 0, toPdf)

    assertEquals(listOf("بر"), text.lines.map { it.text })
    assertEquals(0, text.wordLevels!!.single().line)
  }

  /** A text line the recognizer read without letters: one `UNREADABLE` word without text over the line. */
  private fun unreadableLine(top: Float): RecognizedLine {
    val quad = box(150f, top, 900f, top + 40f)
    return RecognizedLine(listOf(RecognizedWord("", quad, 0.1f, WordLevel.UNREADABLE)), TextDirection.RTL, "Arab", 0.1f, quad)
  }

  @Test
  fun unreadableTextLineStaysAsOneMarkedLineOfItsOwn() {
    val recognized =
      page(
        line(word("دولت", 700f, 900f, top = 100f)),
        unreadableLine(150f),
        line(word("علیه", 700f, 900f, top = 200f)),
      )

    val text = OttomanPageOcr.toPageText(recognized, 0, toPdf)

    assertEquals(listOf("دولت", OttomanPageOcr.UNREADABLE_LINE, "علیه"), text.lines.map { it.text })
    // A line of its own: never joined into the sentence of the line before or after it.
    val blocks = text.lines.map { it.blockIndex }
    assertTrue(blocks[0] != blocks[1] && blocks[1] != blocks[2])
    assertEquals(WordLevelSpan(1, 0, OttomanPageOcr.UNREADABLE_LINE.length, "UNREADABLE"), text.wordLevels!![1])
    val marked = text.lines[1]
    assertEquals(75f, marked.rect.left, 0.01f)
    assertEquals(450f, marked.rect.right, 0.01f)
    assertEquals(75f, marked.rect.top, 0.01f)
    assertEquals(95f, marked.rect.bottom, 0.01f)
    assertEquals(marked.text.length, marked.charX0.size)
    // The scan review and the PDF mode rule count it as a flagged word.
    assertEquals(1, PdfModeRule.flaggedWords(recognized))
  }

  @Test
  fun unreadableLineBecomesOneSentenceTheReaderMarks() {
    val recognized =
      page(
        line(word("دولت", 700f, 900f, top = 100f)),
        unreadableLine(150f),
        line(word("علیه", 700f, 900f, top = 200f)),
      )
    val text = OttomanPageOcr.toPageText(recognized, 0, toPdf)

    val segments = Segmenter.paneSegments(listOf(text), 0, Locale.ROOT, keepSources = true)
    val spans = OtaSpanIndex(listOf(text))
    val views = segments.map { OttomanSegmentView.forPane(it, spans, QuoteKind.NONE) }

    val marked = segments.indices.single { views[it]?.unreadableLine == true }
    assertEquals(OttomanPageOcr.UNREADABLE_LINE, segments[marked].text)
    assertEquals(listOf(OtaWordMark(0, OttomanPageOcr.UNREADABLE_LINE.length, WordLevel.UNREADABLE)), views[marked]!!.originalMarks)
    // The Ottoman sentences around it keep their own views, unmarked.
    assertEquals(3, segments.size)
    assertTrue(segments.indices.filter { it != marked }.all { views[it] != null && views[it]!!.originalMarks.isEmpty() })
    assertTrue(views.filterIndexed { i, _ -> i != marked }.none { it!!.unreadableLine })
  }

  @Test
  fun latinSentenceHasNoOttomanView() {
    val segment = Segment("0:0", 0, 0, "Mukaddime", 0, emptyList())

    assertEquals(null, OttomanSegmentView.forPane(segment, OtaSpanIndex(emptyList()), QuoteKind.NONE))
  }

  @Test
  fun wideVerticalGapStartsANewBlock() {
    val recognized =
      page(
        line(word("بر", 800f, 900f, top = 100f)),
        line(word("بو", 800f, 900f, top = 150f)),
        line(word("شو", 800f, 900f, top = 400f)),
      )

    val text = OttomanPageOcr.toPageText(recognized, 0, toPdf)

    assertEquals(listOf(0, 0, 1), text.lines.map { it.blockIndex })
  }

  @Test
  fun spreadPageWordsAreCheckedNotOk() {
    // A page wider than high: a two-page spread or a newspaper sheet, its column order unchecked.
    val spread =
      RecognizedPage(
        OttomanPrintedRecognizer.ID,
        "arabic-v5:2178136",
        2600u,
        1786u,
        listOf(line(word("دولت", 700f, 900f), word("ؤڭ", 500f, 650f, WordLevel.UNREADABLE), word("علیه", 200f, 450f, WordLevel.CHECK))),
      )

    val levels = OttomanPageOcr.toPageText(spread, 0, toPdf).wordLevels!!.map { it.level }

    assertEquals(listOf("CHECK", "UNREADABLE", "CHECK"), levels)
    // On an upright page the recognizer's levels are kept.
    val upright = OttomanPageOcr.toPageText(page(line(word("دولت", 700f, 900f))), 0, toPdf)
    assertEquals(listOf("OK"), upright.wordLevels!!.map { it.level })
  }
}
