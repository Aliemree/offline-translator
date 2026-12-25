package dev.davidv.translator.library.scan.review

import dev.davidv.translator.library.scan.lexicon.LocalAccuracy
import dev.davidv.translator.library.scan.lexicon.TurkishText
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

  /**
   * Whether [written] reads as a correction of [recognized] rather than another word: after
   * [TurkishText.fold], their letter edit distance is at most half the longer word's length
   * (at least 1). "Mebmet" and "Mehmet" pass; "gün" and "çok", or "Bu" and "Bugün", do not.
   */
  fun looksLikeSameWord(
    recognized: String,
    written: String,
  ): Boolean {
    val a = TurkishText.fold(recognized)
    val b = TurkishText.fold(written)
    if (a.isEmpty() || b.isEmpty()) return false
    return LocalAccuracy.distance(a, b) <= maxOf(1, maxOf(a.length, b.length) / 2)
  }

  /** The words of [line] in reading order, separated by single spaces. */
  fun lineText(line: RecognizedLine): String = line.words.joinToString(" ") { it.text }

  /**
   * [original] with its text replaced by [edited], split into words at whitespace.
   *
   * The words found unchanged in both ([gaps]) keep their text, box and level, whatever the word
   * counts, so a word merged, inserted or removed elsewhere never moves a mark or a box. Between
   * them, new words take the boxes of the old words they replace one for one when the counts match
   * (a word the user changed becomes [WordLevel.OK]), else they share the span of those words (the
   * gap between the neighbours when they replace none) in proportion to their letter counts, in
   * reading order (from the right on a right-to-left line), all [WordLevel.OK]. An inserted word's
   * gap narrower than its letters at the line's average letter width (neighbours that touch or
   * overlap, a word at the line's edge) is widened to that width around its middle, within the
   * line, so every new word has a box that can be tapped and holds its text in the PDF. When no
   * word stayed and the count changed, the new words share the line's own box. An empty edit leaves the line
   * without words; its box stays.
   */
  fun applyLineEdit(
    original: RecognizedLine,
    edited: String,
  ): RecognizedLine {
    val tokens = tokens(edited)
    val old = original.words
    val gaps = gaps(old.map { it.text }, tokens)
    val rightToLeft = original.direction == TextDirection.RTL
    if (tokens.size != old.size && gaps.size == 1 && gaps[0].oldStart == 0 && gaps[0].oldEnd == old.size) {
      return original.copy(words = spread(original.quad, tokens, rightToLeft))
    }
    val words = ArrayList<RecognizedWord>(tokens.size)
    var oldAt = 0
    for (gap in gaps) {
      words += old.subList(oldAt, gap.oldStart)
      val replaced = old.subList(gap.oldStart, gap.oldEnd)
      val written = tokens.subList(gap.newStart, gap.newEnd)
      words +=
        when {
          written.isEmpty() -> emptyList()
          written.size == replaced.size -> replaceInPlace(replaced, written)
          else -> spread(span(original, gap.oldStart, gap.oldEnd, written.sumOf { it.length }), written, rightToLeft)
        }
      oldAt = gap.oldEnd
    }
    words += old.subList(oldAt, old.size)
    return original.copy(words = words)
  }

  /** [words] with the texts [tokens], position by position; a changed word becomes the user's. */
  private fun replaceInPlace(
    words: List<RecognizedWord>,
    tokens: List<String>,
  ): List<RecognizedWord> =
    words.zip(tokens) { word, token ->
      if (word.text == token) word else word.copy(text = token, confidence = USER_CONFIDENCE, level = WordLevel.OK)
    }

  /**
   * Word [index] of [original] replaced by [tokens]: they share that word's box in proportion to
   * their letter counts and are [WordLevel.OK]; every other word keeps its text, box and level.
   */
  fun splitWord(
    original: RecognizedLine,
    index: Int,
    tokens: List<String>,
  ): RecognizedLine {
    val word = original.words[index]
    val middle = spread(word.quad, tokens, original.direction == TextDirection.RTL)
    val words = original.words.subList(0, index) + middle + original.words.subList(index + 1, original.words.size)
    return original.copy(words = words)
  }

  /** [text] split into words at whitespace. */
  fun tokens(text: String): List<String> = text.split(WHITESPACE).filter { it.isNotEmpty() }

  /**
   * Where the words [before] and [after] differ: the words both keep in order (a longest common
   * subsequence) split them into gaps, each old words `oldStart until oldEnd` replaced by new words
   * `newStart until newEnd`. Gaps with nothing on either side are left out.
   */
  fun gaps(
    before: List<String>,
    after: List<String>,
  ): List<Gap> {
    val n = before.size
    val m = after.size
    // common[i][j] = length of the longest common subsequence of before[i..] and after[j..].
    val common = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
      for (j in m - 1 downTo 0) {
        common[i][j] = if (before[i] == after[j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
      }
    }
    val out = ArrayList<Gap>()
    var i = 0
    var j = 0
    var gapI = 0
    var gapJ = 0
    while (i < n && j < m) {
      when {
        before[i] == after[j] -> {
          if (gapI < i || gapJ < j) out += Gap(gapI, i, gapJ, j)
          i++
          j++
          gapI = i
          gapJ = j
        }
        common[i + 1][j] >= common[i][j + 1] -> i++
        else -> j++
      }
    }
    if (gapI < n || gapJ < m) out += Gap(gapI, n, gapJ, m)
    return out
  }

  /** Old words `oldStart until oldEnd` became new words `newStart until newEnd`. */
  data class Gap(
    val oldStart: Int,
    val oldEnd: Int,
    val newStart: Int,
    val newEnd: Int,
  )

  /**
   * The box covering words [from] until [to] of [line], from the first word's leading edge to the
   * last word's trailing edge; with no words, the gap between word [from] - 1 and word [from]
   * (the line's own ends where there is no neighbour). A gap narrower than [letters] letters at the
   * line's average letter width, and any inverted box, becomes that width around its middle, kept
   * inside the line and overlapping the neighbours as needed; the ink of replaced words is kept as
   * it is.
   */
  private fun span(
    line: RecognizedLine,
    from: Int,
    to: Int,
    letters: Int,
  ): DocumentQuad {
    val words = line.words
    val rightToLeft = line.direction == TextDirection.RTL
    // Left and right edges as (top, bottom) points, in page terms.
    val left: Pair<DocumentPoint, DocumentPoint>
    val right: Pair<DocumentPoint, DocumentPoint>
    if (from < to) {
      val leftWord = if (rightToLeft) words[to - 1].quad else words[from].quad
      val rightWord = if (rightToLeft) words[from].quad else words[to - 1].quad
      left = leftWord.topLeft to leftWord.bottomLeft
      right = rightWord.topRight to rightWord.bottomRight
    } else {
      val before = words.getOrNull(from - 1)?.quad
      val after = words.getOrNull(from)?.quad
      val leftNeighbour = if (rightToLeft) after else before
      val rightNeighbour = if (rightToLeft) before else after
      left = leftNeighbour?.let { it.topRight to it.bottomRight } ?: (line.quad.topLeft to line.quad.bottomLeft)
      right = rightNeighbour?.let { it.topLeft to it.bottomLeft } ?: (line.quad.topRight to line.quad.bottomRight)
    }
    val lineLeft = (line.quad.topLeft.x + line.quad.bottomLeft.x) / 2f
    val lineWidth = (line.quad.topRight.x + line.quad.bottomRight.x) / 2f - lineLeft
    val spanLeft = (left.first.x + left.second.x) / 2f
    val spanRight = (right.first.x + right.second.x) / 2f
    // Average advance of one character (spaces included) of the recognized line.
    val pitch = lineWidth / lineText(line).length.coerceAtLeast(1)
    val needed = minOf(lineWidth, letters * pitch)
    val wideEnough = if (from < to) spanRight >= spanLeft else spanRight - spanLeft >= needed
    if (wideEnough || lineWidth <= 0f) {
      return DocumentQuad(topLeft = left.first, topRight = right.first, bottomRight = right.second, bottomLeft = left.second)
    }
    val start = ((spanLeft + spanRight) / 2f - needed / 2f).coerceIn(lineLeft, lineLeft + lineWidth - needed)
    return slice(line.quad, (start - lineLeft) / lineWidth, (start + needed - lineLeft) / lineWidth)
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
