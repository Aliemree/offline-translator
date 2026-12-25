package dev.davidv.translator.library.scan.review

import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/**
 * How text the user edits on the review screen goes back into a recognized line, so the PDF text
 * layer and the review marks stay tied to the page image.
 */
object ReviewText {
  /** Confidence of a word the user wrote or changed. */
  const val USER_CONFIDENCE = 1f

  /** The words of [line] in reading order, separated by single spaces. */
  fun lineText(line: RecognizedLine): String = line.words.joinToString(" ") { it.text }

  /**
   * [original] with its text replaced by [edited], split into words at whitespace.
   *
   * With as many words as before, each word keeps its box: a changed word takes the new text and
   * becomes [WordLevel.OK] (the user wrote it), an unchanged word keeps its level. With a
   * different number of words the old boxes no longer match, so the new words share the line's box
   * in proportion to their letter counts, in reading order (from the right on a right-to-left
   * line), and all are [WordLevel.OK]. An empty edit leaves the line without words; its box stays.
   */
  fun applyLineEdit(
    original: RecognizedLine,
    edited: String,
  ): RecognizedLine {
    val tokens = edited.split(WHITESPACE).filter { it.isNotEmpty() }
    if (tokens.size == original.words.size) {
      val words =
        original.words.zip(tokens) { word, token ->
          if (word.text == token) word else word.copy(text = token, confidence = USER_CONFIDENCE, level = WordLevel.OK)
        }
      return original.copy(words = words)
    }
    return original.copy(words = spread(original.quad, tokens, original.direction == TextDirection.RTL))
  }

  /** [tokens] laid along [line] in shares proportional to their lengths. */
  private fun spread(
    line: DocumentQuad,
    tokens: List<String>,
    rightToLeft: Boolean,
  ): List<RecognizedWord> {
    val total = tokens.sumOf { it.length }.coerceAtLeast(1).toFloat()
    var start = 0
    return tokens.map { token ->
      val from = start / total
      start += token.length
      val to = start / total
      // The line quad runs left to right; a right-to-left line fills it from its right end.
      val (a, b) = if (rightToLeft) (1f - to) to (1f - from) else from to to
      RecognizedWord(token, slice(line, a, b), USER_CONFIDENCE, WordLevel.OK)
    }
  }

  /** The part of [quad] between fractions [from] and [to] of its length, along its top and bottom edges. */
  private fun slice(
    quad: DocumentQuad,
    from: Float,
    to: Float,
  ): DocumentQuad =
    DocumentQuad(
      topLeft = lerp(quad.topLeft, quad.topRight, from),
      topRight = lerp(quad.topLeft, quad.topRight, to),
      bottomRight = lerp(quad.bottomLeft, quad.bottomRight, to),
      bottomLeft = lerp(quad.bottomLeft, quad.bottomRight, from),
    )

  private fun lerp(
    a: DocumentPoint,
    b: DocumentPoint,
    t: Float,
  ): DocumentPoint = DocumentPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

  private val WHITESPACE = Regex("\\s+")
}
