package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segmenter
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.text.WordLevelSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.OtaSentence
import uniffi.bindings.QuoteKind
import uniffi.bindings.WordLevel
import java.util.Locale

class OttomanSegmentViewTest {
  private fun line(
    text: String,
    row: Int,
    block: Int = 0,
  ): TextLine {
    val width = text.length * 10f
    val x0 = text.indices.map { width - (it + 1) * 10f }
    val top = row * 20f
    return TextLine(text, PdfRect(0f, top, width, top + 12f), 12f, top + 10f, block, x0, x0.map { it + 10f })
  }

  private fun page(
    index: Int,
    lines: List<TextLine>,
    levels: List<WordLevelSpan>?,
  ) = PageText(index, PageOrigin.OCR, lines, emptyList(), wordLevels = levels)

  private val ota = Locale.forLanguageTag("ota")

  @Test
  fun wordLevelsMapThroughSources() {
    // Two lines of one block join into one sentence; the second line's words are offset in the
    // sentence by the first line and the joining space.
    val first = "بو کتاب"
    val second = "غایت گوزلدر."
    val levels =
      listOf(
        WordLevelSpan(0, 0, 2, "OK"),
        WordLevelSpan(0, 3, 7, "CHECK"),
        WordLevelSpan(1, 0, 4, "UNREADABLE"),
        WordLevelSpan(1, 5, 12, "OK"),
      )
    val window = listOf(page(0, listOf(line(first, 0), line(second, 1)), levels))
    val segment = Segmenter.paneSegments(window, 0, ota, keepSources = true).single()

    val view = OttomanSegmentView.of(segment, window, QuoteKind.NONE)

    assertEquals("بو کتاب غایت گوزلدر.", view.original)
    assertEquals(
      listOf(OtaWordMark(3, 7, WordLevel.CHECK), OtaWordMark(8, 12, WordLevel.UNREADABLE)),
      view.originalMarks,
    )
    assertEquals("کتاب", view.original.substring(3, 7))
    assertEquals("غایت", view.original.substring(8, 12))
  }

  @Test
  fun insertedSpacesCarryNoMark() {
    // A CHECK span that reaches the end of its line: the space inserted where the lines join has no
    // source and must not extend the mark onto the next line's first word.
    val levels = listOf(WordLevelSpan(0, 3, 7, "CHECK"), WordLevelSpan(1, 0, 4, "CHECK"))
    val window = listOf(page(0, listOf(line("بو کتاب", 0), line("غایت گوزلدر.", 1)), levels))
    val segment = Segmenter.paneSegments(window, 0, ota, keepSources = true).single()

    val marks = OttomanSegmentView.of(segment, window, QuoteKind.NONE).originalMarks

    assertEquals(listOf(OtaWordMark(3, 7, WordLevel.CHECK), OtaWordMark(8, 12, WordLevel.CHECK)), marks)
    assertTrue(marks.none { segment.text[it.start] == ' ' || segment.text[it.end - 1] == ' ' })
  }

  @Test
  fun quoteKindKept() {
    val window = listOf(page(0, listOf(line("الحمد لله رب العالمین.", 0)), null))
    val segment = Segmenter.paneSegments(window, 0, ota, keepSources = true).single()

    val view = OttomanSegmentView.of(segment, window, QuoteKind.ARABIC)

    assertEquals(QuoteKind.ARABIC, view.quote)
    assertEquals(emptyList<OtaWordMark>(), view.originalMarks)
  }

  @Test
  fun sentenceAcrossPagesTakesEachPagesLevels() {
    val p0 = page(0, listOf(line("بو کتاب", 0)), listOf(WordLevelSpan(0, 3, 7, "CHECK")))
    val p1 = page(1, listOf(line("غایت گوزلدر.", 0)), listOf(WordLevelSpan(0, 0, 4, "UNREADABLE")))
    val window = listOf(p0, p1)
    val segment = Segmenter.paneSegments(window, 0, ota, keepSources = true).single()

    val marks = OttomanSegmentView.of(segment, window, QuoteKind.NONE).originalMarks

    assertEquals(listOf(OtaWordMark(3, 7, WordLevel.CHECK), OtaWordMark(8, 12, WordLevel.UNREADABLE)), marks)
  }

  @Test
  fun segmentWithoutSourcesHasNoMarks() {
    val window = listOf(page(0, listOf(line("بو کتاب.", 0)), listOf(WordLevelSpan(0, 0, 2, "CHECK"))))
    val segment = Segmenter.paneSegments(window, 0, ota, keepSources = false).single()

    assertEquals(emptyList<OtaWordMark>(), OttomanSegmentView.of(segment, window, QuoteKind.NONE).originalMarks)
  }

  @Test
  fun unknownLevelNameIsIgnored() {
    val window = listOf(page(0, listOf(line("بو کتاب.", 0)), listOf(WordLevelSpan(0, 0, 2, "MAYBE"))))
    val segment = Segmenter.paneSegments(window, 0, ota, keepSources = true).single()

    assertEquals(emptyList<OtaWordMark>(), OttomanSegmentView.of(segment, window, QuoteKind.NONE).originalMarks)
  }

  @Test
  fun spanIndexFindsTheWordOfACharacterInUnsortedLevels() {
    val levels =
      listOf(
        WordLevelSpan(1, 5, 12, "CHECK"),
        WordLevelSpan(0, 3, 7, "CHECK"),
        WordLevelSpan(0, 0, 2, "OK"),
        WordLevelSpan(1, 0, 4, "UNREADABLE"),
      )
    val index = OtaSpanIndex(listOf(page(3, listOf(line("بو کتاب", 0), line("غایت گوزلدر.", 1)), levels)))

    assertEquals(WordLevelSpan(0, 3, 7, "CHECK"), index.find(3, 0, 6))
    assertEquals(WordLevelSpan(1, 0, 4, "UNREADABLE"), index.find(3, 1, 0))
    assertEquals(WordLevelSpan(1, 5, 12, "CHECK"), index.find(3, 1, 11))
    // The space between two words and a line or page without levels have no word.
    assertNull(index.find(3, 1, 4))
    assertNull(index.find(3, 2, 0))
    assertNull(index.find(4, 0, 0))
  }

  @Test
  fun readQuoteFollowsTheEngineOnceTheSentenceIsRead() {
    // The rule classifier leaves a short Arabic maxim undecided; the engine copies it as a quotation.
    val read = OtaSentence(emptyList(), "لا ضرر", emptyList(), "لا ضرر", emptyList(), emptyList(), QuoteKind.ARABIC)
    val view = OtaSegmentView("لا ضرر", emptyList(), QuoteKind.NONE)

    assertEquals(QuoteKind.NONE, view.readQuote)
    assertEquals(QuoteKind.ARABIC, view.copy(layers = read).readQuote)
    // A Turkish word made the engine read the line as Ottoman, whatever the rules said.
    assertEquals(QuoteKind.NONE, view.copy(quote = QuoteKind.PERSIAN, layers = read.copy(quote = QuoteKind.NONE)).readQuote)
  }
}
