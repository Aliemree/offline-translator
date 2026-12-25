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
  fun extraTokenSpreadsOnlyOverChangedWords() {
    val edited = ReviewText.applyLineEdit(line, "Bu gün okula gittim")
    assertEquals(listOf("Bu", "gün", "okula", "gittim"), edited.words.map { it.text })
    // "gittim" was not touched: it keeps its box and its Unreadable mark.
    assertEquals(listOf(WordLevel.OK, WordLevel.OK, WordLevel.OK, WordLevel.UNREADABLE), edited.words.map { it.level })
    assertEquals(line.words[2], edited.words[3])
    // Letters 2 + 3 + 5 = 10 share the 150 px from "Bugün"'s left edge to "okla"'s right edge.
    assertEquals(listOf(100f, 130f, 175f), edited.words.take(3).map { it.quad.topLeft.x })
    assertEquals(listOf(130f, 175f, 250f), edited.words.take(3).map { it.quad.topRight.x })
    edited.words.forEach {
      assertEquals(50f, it.quad.topLeft.y, 1e-4f)
      assertEquals(80f, it.quad.bottomLeft.y, 1e-4f)
    }
  }

  @Test
  fun removedTokenKeepsUntouchedNeighbours() {
    val edited = ReviewText.applyLineEdit(line, "Bugünokula gittim")
    assertEquals(listOf("Bugünokula", "gittim"), edited.words.map { it.text })
    assertEquals(listOf(WordLevel.OK, WordLevel.UNREADABLE), edited.words.map { it.level })
    assertEquals(100f, edited.words[0].quad.topLeft.x, 1e-3f)
    assertEquals(250f, edited.words[0].quad.topRight.x, 1e-3f)
    assertEquals(line.words[2], edited.words[1])
  }

  @Test
  fun everyWordChangedSpreadsOverLine() {
    val edited = ReviewText.applyLineEdit(line, "Dün eve geldim mi")
    assertEquals(List(4) { WordLevel.OK }, edited.words.map { it.level })
    assertEquals(100f, edited.words.first().quad.topLeft.x, 1e-3f)
    assertEquals(400f, edited.words.last().quad.topRight.x, 1e-3f)
  }

  @Test
  fun insertedWordTakesTheGapBetweenNeighbours() {
    val edited = ReviewText.applyLineEdit(line, "Bugün okla de gittim")
    assertEquals(listOf("Bugün", "okla", "de", "gittim"), edited.words.map { it.text })
    assertEquals(line.words[1], edited.words[1])
    assertEquals(line.words[2], edited.words[3])
    assertEquals(250f, edited.words[2].quad.topLeft.x, 1e-3f)
    assertEquals(260f, edited.words[2].quad.topRight.x, 1e-3f)
  }

  @Test
  fun splitWordSharesOnlyThatWordsBox() {
    val edited = ReviewText.splitWord(line, 1, listOf("ok", "la"))
    assertEquals(listOf("Bugün", "ok", "la", "gittim"), edited.words.map { it.text })
    assertEquals(line.words[0], edited.words[0])
    assertEquals(line.words[2], edited.words[3])
    assertEquals(listOf(180f, 215f), edited.words.subList(1, 3).map { it.quad.topLeft.x })
    assertEquals(listOf(215f, 250f), edited.words.subList(1, 3).map { it.quad.topRight.x })
    assertEquals(listOf(WordLevel.OK, WordLevel.OK), edited.words.subList(1, 3).map { it.level })
  }

  @Test
  fun gapsLieBetweenUnchangedWords() {
    assertEquals(listOf(ReviewText.Gap(1, 2, 1, 3)), ReviewText.gaps(listOf("a", "b", "c"), listOf("a", "x", "y", "c")))
    assertEquals(listOf(ReviewText.Gap(1, 1, 1, 2)), ReviewText.gaps(listOf("a", "c"), listOf("a", "b", "c")))
    assertEquals(listOf(ReviewText.Gap(0, 2, 0, 1)), ReviewText.gaps(listOf("a", "b"), listOf("ab")))
    // A kept word in the middle of the edit splits it in two gaps.
    assertEquals(
      listOf(ReviewText.Gap(2, 3, 2, 3), ReviewText.Gap(4, 5, 4, 4)),
      ReviewText.gaps(listOf("Ali", "kq", "ev", "xq", "de"), listOf("Ali", "kq", "evde", "xq")),
    )
  }

  @Test
  fun markedWordInsideAnEditKeepsItsMark() {
    val marked =
      line.copy(
        words =
          listOf(
            RecognizedWord("ev", rect(100f, 50f, 150f, 80f), 0.9f, WordLevel.OK),
            RecognizedWord("xq", rect(160f, 50f, 200f, 80f), 0.2f, WordLevel.UNREADABLE),
            RecognizedWord("de", rect(210f, 50f, 250f, 80f), 0.9f, WordLevel.OK),
          ),
      )
    val edited = ReviewText.applyLineEdit(marked, "evde xq")
    assertEquals(listOf("evde", "xq"), edited.words.map { it.text })
    assertEquals(marked.words[1], edited.words[1])
    assertEquals(marked.words[0].quad, edited.words[0].quad)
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
  fun mergeAndInsertWithSameWordCountKeepUntouchedWords() {
    val words =
      listOf(
        RecognizedWord("Bu", rect(100f, 50f, 130f, 80f), 0.9f, WordLevel.OK),
        RecognizedWord("gün", rect(140f, 50f, 190f, 80f), 0.5f, WordLevel.CHECK),
        RecognizedWord("hava", rect(200f, 50f, 260f, 80f), 0.5f, WordLevel.CHECK),
        RecognizedWord("güzel", rect(270f, 50f, 350f, 80f), 0.9f, WordLevel.OK),
      )
    val edited = ReviewText.applyLineEdit(line.copy(words = words), "Bugün hava çok güzel")
    assertEquals(listOf("Bugün", "hava", "çok", "güzel"), edited.words.map { it.text })
    // "hava" and "güzel" were not touched: same box, same mark.
    assertEquals(words[2], edited.words[1])
    assertEquals(words[3], edited.words[3])
    // "Bugün" covers "Bu gün"; "çok" takes the gap between "hava" and "güzel".
    assertEquals(100f, edited.words[0].quad.topLeft.x, 1e-3f)
    assertEquals(190f, edited.words[0].quad.topRight.x, 1e-3f)
    assertEquals(260f, edited.words[2].quad.topLeft.x, 1e-3f)
    assertEquals(270f, edited.words[2].quad.topRight.x, 1e-3f)
  }

  @Test
  fun wordsShiftedByARemovalKeepTheirMarks() {
    val words =
      listOf(
        RecognizedWord("ı", rect(100f, 50f, 110f, 80f), 0.3f, WordLevel.UNREADABLE),
        RecognizedWord("Ali", rect(120f, 50f, 170f, 80f), 0.9f, WordLevel.OK),
        RecognizedWord("geldi", rect(180f, 50f, 250f, 80f), 0.5f, WordLevel.CHECK),
      )
    val edited = ReviewText.applyLineEdit(line.copy(words = words), "Ali geldi dün")
    assertEquals(listOf("Ali", "geldi", "dün"), edited.words.map { it.text })
    assertEquals(words[1], edited.words[0])
    assertEquals(words[2], edited.words[1])
    assertEquals(WordLevel.OK, edited.words[2].level)
    // "dün" follows "geldi" up to the line's end.
    assertEquals(250f, edited.words[2].quad.topLeft.x, 1e-3f)
    assertEquals(400f, edited.words[2].quad.topRight.x, 1e-3f)
  }

  @Test
  fun lineTextJoinsWordsWithSpaces() {
    assertEquals("Bugün okla gittim", ReviewText.lineText(line))
  }
}
