package dev.davidv.translator.library.scan.review

import dev.davidv.translator.library.scan.session.ReviewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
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
    // The 10 px gap is narrower than two letters at the line's 300 / 17 px per character, so "de"
    // takes that width around the gap's middle (255).
    val width = 2 * 300f / 17
    assertEquals(255f - width / 2, edited.words[2].quad.topLeft.x, 1e-3f)
    assertEquals(255f + width / 2, edited.words[2].quad.topRight.x, 1e-3f)
  }

  @Test
  fun insertedWordInAWideGapTakesTheGap() {
    val wide = line.copy(words = listOf(line.words[0], line.words[2].copy(quad = rect(300f, 50f, 400f, 80f))))
    val edited = ReviewText.applyLineEdit(wide, "Bugün de gittim")
    assertEquals(170f, edited.words[1].quad.topLeft.x, 1e-3f)
    assertEquals(300f, edited.words[1].quad.topRight.x, 1e-3f)
  }

  /** "a b c" on a 300 px line from x = 100 whose words' boxes are given as (left, right). */
  private fun abc(vararg boxes: Pair<Float, Float>) =
    line.copy(
      words = listOf("a", "b", "c").zip(boxes) { text, (l, r) -> RecognizedWord(text, rect(l, 50f, r, 80f), 0.9f, WordLevel.OK) },
    )

  private fun assertTappable(
    word: RecognizedWord,
    minWidth: Float,
  ) {
    val q = word.quad
    assertTrue("${word.text}: ${q.topLeft.x}..${q.topRight.x}", q.topRight.x - q.topLeft.x >= minWidth - 1e-3f)
    assertTrue(q.bottomRight.x - q.bottomLeft.x >= minWidth - 1e-3f)
    assertTrue(q.topLeft.x >= 100f - 1e-3f && q.topRight.x <= 400f + 1e-3f)
    assertEquals(50f, q.topLeft.y, 1e-3f)
    assertEquals(80f, q.bottomRight.y, 1e-3f)
  }

  @Test
  fun wordsInsertedBetweenTouchingWordsGetABox() {
    // Same word count: "x" goes before "a", "y" between "a" and "b"; "c" is removed.
    val edited = ReviewText.applyLineEdit(abc(100f to 200f, 200f to 300f, 300f to 400f), "x a y b")
    assertEquals(listOf("x", "a", "y", "b"), edited.words.map { it.text })
    // One character of "a b c" is 60 px.
    edited.words.filter { it.text == "x" || it.text == "y" }.forEach { assertTappable(it, 60f) }
    // "x" sits at the line's left edge, where "a" starts.
    assertEquals(100f, edited.words[0].quad.topLeft.x, 1e-3f)
    assertEquals(170f, edited.words[2].quad.topLeft.x, 1e-3f)
  }

  @Test
  fun wordInsertedBetweenOverlappingWordsIsNotInverted() {
    val edited = ReviewText.applyLineEdit(abc(100f to 220f, 190f to 300f, 300f to 400f), "a yy b c")
    val inserted = edited.words[1]
    assertEquals("yy", inserted.text)
    assertTappable(inserted, 120f)
    // Centred on the overlap's middle (205), 120 px wide.
    assertEquals(145f, inserted.quad.topLeft.x, 1e-3f)
  }

  @Test
  fun wordInsertedAtTheEndOfAFullLineStaysInsideTheLine() {
    val edited = ReviewText.applyLineEdit(abc(100f to 200f, 200f to 300f, 300f to 400f), "a b c z")
    assertTappable(edited.words[3], 60f)
    assertEquals(400f, edited.words[3].quad.topRight.x, 1e-3f)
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
    // "Bugün" covers "Bu gün"; "çok" is centred on the 10 px gap between "hava" and "güzel" and,
    // as that gap is narrower than three letters of the line (300 / 17 px each), takes that width.
    assertEquals(100f, edited.words[0].quad.topLeft.x, 1e-3f)
    assertEquals(190f, edited.words[0].quad.topRight.x, 1e-3f)
    val width = 3 * 300f / 17
    assertEquals(265f - width / 2, edited.words[2].quad.topLeft.x, 1e-3f)
    assertEquals(265f + width / 2, edited.words[2].quad.topRight.x, 1e-3f)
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

  @Test
  fun aCorrectionLooksLikeTheWordItCorrects() {
    assertTrue(ReviewText.looksLikeSameWord("Mebmet", "Mehmet"))
    assertTrue(ReviewText.looksLikeSameWord("gelđi", "geldi"))
    assertTrue(ReviewText.looksLikeSameWord("IŞIK", "ışık"))
    assertFalse(ReviewText.looksLikeSameWord("gün", "çok"))
    assertFalse(ReviewText.looksLikeSameWord("Bu", "Bugün"))
    assertFalse(ReviewText.looksLikeSameWord("", "ev"))
  }

  /** [line] on a 500 x 200 page read by a recognizer. */
  private val read = RecognizedPage("printed", "3", 500u, 200u, listOf(line))

  @Test
  fun quarterTurnsMoveEveryBoxWithTheImage() {
    // A clockwise quarter turn: (x, y) on 500 x 200 goes to (200 - y, x) on 200 x 500.
    val once = ReviewText.turned(read, 1)
    assertEquals(200u, once.width)
    assertEquals(500u, once.height)
    assertEquals(DocumentPoint(150f, 100f), once.lines[0].words[0].quad.topLeft)
    assertEquals(DocumentPoint(120f, 400f), once.lines[0].quad.bottomRight)
    assertEquals(line.words.map { it.text to it.level }, once.lines[0].words.map { it.text to it.level })
    // Half and three quarter turns.
    assertEquals(DocumentPoint(400f, 150f), ReviewText.turned(read, 2).lines[0].words[0].quad.topLeft)
    assertEquals(DocumentPoint(50f, 400f), ReviewText.turned(read, 3).lines[0].words[0].quad.topLeft)
    // Four quarter turns, or none, give the page back.
    assertEquals(read, ReviewText.turned(ReviewText.turned(read, 3), 1))
    assertEquals(read, ReviewText.turned(read, 0))
  }

  @Test
  fun turnedTypedPageIsTypedAgainOnTheTurnedSize() {
    val typed = ReviewText.typedPage("\u0628\u0631 \u0627\u06cc\u0643\u06cc\n\u0627\u0648\u0686", 600, 800, rightToLeft = true)!!
    val turned = ReviewText.turned(typed, 1)
    assertEquals(ReviewText.typedPage("\u0628\u0631 \u0627\u06cc\u0643\u06cc\n\u0627\u0648\u0686", 800, 600, rightToLeft = true), turned)
  }

  @Test
  fun laidOutPageKeepsEveryWordAndItsMarks() {
    val second = line.copy(words = listOf(RecognizedWord("geldi", rect(0f, 0f, 1f, 1f), 1f, WordLevel.OK)))
    val empty = line.copy(words = emptyList())
    val laid = ReviewText.laidOut(read.copy(lines = listOf(line, empty, second)), 300, 400)
    assertEquals(300u, laid.width)
    assertEquals(400u, laid.height)
    assertEquals("printed", laid.recognizerId)
    // A line without words has nothing to keep; the others keep text, confidence and level.
    assertEquals(
      listOf(line.words, second.words).map { ws -> ws.map { Triple(it.text, it.confidence, it.level) } },
      laid.lines.map { l -> l.words.map { Triple(it.text, it.confidence, it.level) } },
    )
    // The rows lie inside the page, one under the other.
    val boxes = laid.lines.flatMap { l -> l.words.map { it.quad } + l.quad }
    boxes.forEach { q ->
      listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft).forEach {
        assertTrue(it.x in 0f..300f && it.y in 0f..400f)
      }
    }
    assertTrue(laid.lines[0].quad.bottomLeft.y < laid.lines[1].quad.topLeft.y)
  }

  @Test
  fun scaledPageFollowsTheNewSize() {
    val scaled = ReviewText.scaled(read, 1000, 100)
    assertEquals(1000u, scaled.width)
    assertEquals(100u, scaled.height)
    assertEquals(DocumentPoint(200f, 25f), scaled.lines[0].words[0].quad.topLeft)
    assertEquals(read, ReviewText.scaled(read, 500, 200))
  }

  @Test
  fun userTextIsTypedCorrectedOrReviewedText() {
    val typed = ReviewText.typedPage("ev", 10, 10, rightToLeft = false)!!
    assertTrue(ReviewText.holdsUserText(typed, ReviewState.NOT_REVIEWED.name))
    assertTrue(ReviewText.holdsUserText(read, ReviewState.REVIEWED.name))
    assertTrue(ReviewText.holdsUserText(read, ReviewState.PARTIAL.name))
    val corrected = ReviewText.applyLineEdit(line, "Bugün okula gittim")
    assertTrue(ReviewText.holdsUserText(read.copy(lines = listOf(corrected)), ReviewState.NOT_REVIEWED.name))
    assertFalse(ReviewText.holdsUserText(read, ReviewState.NOT_REVIEWED.name))
  }

  @Test
  fun writtenTextIsTypedOrCorrectedTextOnly() {
    assertTrue(ReviewText.holdsWrittenText(ReviewText.typedPage("ev", 10, 10, rightToLeft = false)!!))
    assertTrue(ReviewText.holdsWrittenText(read.copy(lines = listOf(ReviewText.applyLineEdit(line, "Bugün okula gittim")))))
    assertFalse(ReviewText.holdsWrittenText(read))
  }

  @Test
  fun onlyWrittenTextHasNoRecognizerWord() {
    val oneCorrected = read.copy(lines = listOf(ReviewText.applyLineEdit(line, "Bugün okula gittim")))
    val allRetyped = read.copy(lines = listOf(ReviewText.applyLineEdit(line, "Dün okula gittik")))
    assertTrue(ReviewText.holdsOnlyWrittenText(ReviewText.typedPage("ev", 10, 10, rightToLeft = false)!!))
    assertTrue(ReviewText.holdsOnlyWrittenText(allRetyped))
    assertFalse(ReviewText.holdsOnlyWrittenText(oneCorrected))
    assertFalse(ReviewText.holdsOnlyWrittenText(read))
    assertFalse(ReviewText.holdsOnlyWrittenText(read.copy(lines = emptyList())))
  }

  @Test
  fun mostlyWrittenTextNeedsMoreThanHalfOfTheWords() {
    val oneOfThree = read.copy(lines = listOf(ReviewText.applyLineEdit(line, "Bugün okula gittim")))
    val twoOfThree = read.copy(lines = listOf(ReviewText.applyLineEdit(line, "Bugün okula gittik")))
    assertTrue(ReviewText.holdsMostlyWrittenText(ReviewText.typedPage("ev", 10, 10, rightToLeft = false)!!))
    assertTrue(ReviewText.holdsMostlyWrittenText(twoOfThree))
    assertFalse(ReviewText.holdsMostlyWrittenText(oneOfThree))
    assertFalse(ReviewText.holdsMostlyWrittenText(read))
    assertFalse(ReviewText.holdsMostlyWrittenText(read.copy(lines = emptyList())))
  }
}
