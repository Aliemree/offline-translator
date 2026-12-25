package dev.davidv.translator.library.scan.export

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

class TextParagraphsTest {
  private fun quad(
    y: Float,
    h: Float = 40f,
  ) = DocumentQuad(DocumentPoint(10f, y), DocumentPoint(500f, y), DocumentPoint(500f, y + h), DocumentPoint(10f, y + h))

  private fun line(
    y: Float,
    vararg words: Pair<String, WordLevel>,
  ) = RecognizedLine(
    words = words.map { (text, level) -> RecognizedWord(text, quad(y), 0.9f, level) },
    direction = TextDirection.LTR,
    script = "latin",
    lineConfidence = 0.9f,
    quad = quad(y),
  )

  private fun page(vararg lines: RecognizedLine) = RecognizedPage("hw", "1", 600u, 800u, lines.toList())

  @Test
  fun closeLinesJoinAndAWideGapStartsAParagraph() {
    val paragraphs =
      TextParagraphs.of(
        page(
          line(100f, "Sevgili" to WordLevel.OK, "annem," to WordLevel.CHECK),
          // 10 px below the line above: same paragraph.
          line(150f, "bugün" to WordLevel.OK, "??" to WordLevel.UNREADABLE, "geldik." to WordLevel.OK),
          // 60 px gap, more than 0.8 x 40 px: a new paragraph.
          line(250f, "Öpüyorum." to WordLevel.OK),
          line(300f, "  " to WordLevel.OK),
        ),
      )
    assertEquals(listOf("Sevgili annem, bugün geldik.", "Öpüyorum."), paragraphs)
  }

  @Test
  fun glyphsListEachCodePointOnce() {
    assertEquals(" abcçğ😀", TextParagraphs.glyphs(listOf(listOf("ğça b"), listOf("c😀 a"))))
    assertEquals(emptyList<String>(), TextParagraphs.of(page()))
  }
}
