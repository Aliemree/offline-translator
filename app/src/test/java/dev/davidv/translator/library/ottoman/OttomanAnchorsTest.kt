package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.TextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OttomanAnchorsTest {
  private fun line(text: String) = TextLine(text, PdfRect(0f, 0f, 10f, 10f), 10f, 8f, 0, List(text.length) { 0f }, List(text.length) { 1f })

  private val page = PageText(3, PageOrigin.OCR, listOf(line("بو کتاب"), line(""), line("غایت گوزلدر.")), emptyList())

  @Test
  fun offsetRoundTripsAcrossLines() {
    for ((index, line) in page.lines.withIndex()) {
      for (char in 0..line.text.length) {
        val offset = OttomanAnchors.pageOffset(page, index, char)
        assertEquals(index to char, OttomanAnchors.locate(page, offset))
      }
    }
    // Line 2 starts after "بو کتاب\n\n".
    assertEquals(9, OttomanAnchors.pageOffset(page, 2, 0))
    assertEquals("غایت", page.lines.joinToString("\n") { it.text }.substring(9, 13))
  }

  @Test
  fun offsetsOutsideTheTextAreNotFound() {
    assertNull(OttomanAnchors.locate(page, -1))
    assertNull(OttomanAnchors.locate(page, 9 + "غایت گوزلدر.".length + 1))
  }
}
