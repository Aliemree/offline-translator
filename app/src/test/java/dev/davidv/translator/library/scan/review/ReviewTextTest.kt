package dev.davidv.translator.library.scan.review

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

class ReviewTextTest {
  private fun rect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
  ) = DocumentQuad(DocumentPoint(left, top), DocumentPoint(right, top), DocumentPoint(right, bottom), DocumentPoint(left, bottom))

  /** "Bugün okula gittim" on a 300 px line from x = 100, y 50..80. */
  private val line =
    RecognizedLine(
      words =
        listOf(
          RecognizedWord("Bugün", rect(100f, 50f, 170f, 80f), 0.9f, WordLevel.OK),
          RecognizedWord("okla", rect(180f, 50f, 250f, 80f), 0.5f, WordLevel.CHECK),
          RecognizedWord("gittim", rect(260f, 50f, 400f, 80f), 0.3f, WordLevel.UNREADABLE),
        ),
      direction = TextDirection.LTR,
      script = "latin",
      lineConfidence = 0.6f,
      quad = rect(100f, 50f, 400f, 80f),
    )

  @Test
  fun sameTokenCountKeepsBoxes() {
    val edited = ReviewText.applyLineEdit(line, "Bugün  okula\tgittim ")
    assertEquals(listOf("Bugün", "okula", "gittim"), edited.words.map { it.text })
    assertEquals(line.words.map { it.quad }, edited.words.map { it.quad })
    // The unchanged first and last words keep their level; the corrected word is no longer flagged.
    assertEquals(listOf(WordLevel.OK, WordLevel.OK, WordLevel.UNREADABLE), edited.words.map { it.level })
    assertEquals(line.quad, edited.quad)
    assertEquals(line.direction, edited.direction)
    assertEquals(line.script, edited.script)
  }

  @Test
  fun extraTokenSpreadsOverLine() {
    val edited = ReviewText.applyLineEdit(line, "Bu gün okula gittim")
    assertEquals(listOf("Bu", "gün", "okula", "gittim"), edited.words.map { it.text })
    assertEquals(List(4) { WordLevel.OK }, edited.words.map { it.level })
    // Letters 2 + 3 + 5 + 6 = 16 share 300 px (18.75 px a letter), each word in its share in order.
    val lefts = edited.words.map { it.quad.topLeft.x }
    val rights = edited.words.map { it.quad.topRight.x }
    assertEquals(listOf(100f, 137.5f, 193.75f, 287.5f), lefts)
    assertEquals(listOf(137.5f, 193.75f, 287.5f, 400f), rights)
    edited.words.forEach {
      assertEquals(50f, it.quad.topLeft.y, 1e-4f)
      assertEquals(80f, it.quad.bottomLeft.y, 1e-4f)
    }
  }

  @Test
  fun removedTokenSpreadsOverLine() {
    val edited = ReviewText.applyLineEdit(line, "Bugünokula gittim")
    assertEquals(listOf("Bugünokula", "gittim"), edited.words.map { it.text })
    assertEquals(List(2) { WordLevel.OK }, edited.words.map { it.level })
    // 10 and 6 letters share 300 px.
    assertEquals(100f, edited.words[0].quad.topLeft.x, 1e-3f)
    assertEquals(287.5f, edited.words[0].quad.topRight.x, 1e-3f)
    assertEquals(287.5f, edited.words[1].quad.topLeft.x, 1e-3f)
    assertEquals(400f, edited.words[1].quad.topRight.x, 1e-3f)
  }

  @Test
  fun emptyEditLeavesNoWords() {
    val edited = ReviewText.applyLineEdit(line, "   \n ")
    assertEquals(emptyList<RecognizedWord>(), edited.words)
    assertEquals(line.quad, edited.quad)
  }

  @Test
  fun slantedLineSpreadsAlongItsOwnDirection() {
    // A line rising 30 px over its 300 px length: spread words follow the line's slope.
    val slanted =
      line.copy(
        quad = DocumentQuad(DocumentPoint(100f, 80f), DocumentPoint(400f, 50f), DocumentPoint(400f, 80f), DocumentPoint(100f, 110f)),
      )
    val edited = ReviewText.applyLineEdit(slanted, "ab cd")
    assertEquals(250f, edited.words[0].quad.topRight.x, 1e-3f)
    assertEquals(65f, edited.words[0].quad.topRight.y, 1e-3f)
    assertEquals(95f, edited.words[0].quad.bottomRight.y, 1e-3f)
    assertEquals(edited.words[0].quad.topRight, edited.words[1].quad.topLeft)
  }

  @Test
  fun lineTextJoinsWordsWithSpaces() {
    assertEquals("Bugün okla gittim", ReviewText.lineText(line))
  }
}
