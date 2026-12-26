package dev.davidv.translator.library.scan.review

import dev.davidv.translator.library.scan.lexicon.LocalAccuracy
import dev.davidv.translator.library.scan.lexicon.TurkishText
import dev.davidv.translator.library.scan.session.ReviewState
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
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

  /** Recognizer id stored with a page whose text the reader typed ([typedPage]). */
  const val TYPED_RECOGNIZER = "typed"

  /**
   * A page of [width] x [height] pixels holding [text], which the reader typed because no
   * recognizer reads the page. Each non-blank line of [text] is one line, in rows of equal height
   * down the page inside a margin of [TYPED_MARGIN] of each side, at most [TYPED_ROW] of the page
   * high; its words share the row in proportion to their letters, from the right on a
   * right-to-left page. The boxes do not follow the ink: they only put the words into the PDF text
   * layer in reading order. Every word is the reader's ([USER_CONFIDENCE], [WordLevel.OK]). Null
   * when [text] holds no word or the size is not positive.
   */
  fun typedPage(
    text: String,
    width: Int,
    height: Int,
    rightToLeft: Boolean,
  ): RecognizedPage? {
    if (width <= 0 || height <= 0) return null
    val rows = text.lines().map(::tokens).filter { it.isNotEmpty() }
    if (rows.isEmpty()) return null
    val lines =
      rows.mapIndexed { i, words ->
        val quad = row(i, rows.size, width, height)
        RecognizedLine(
          spread(quad, words, rightToLeft),
          if (rightToLeft) TextDirection.RTL else TextDirection.LTR,
          if (rightToLeft) "arabic" else "latin",
          USER_CONFIDENCE,
          quad,
        )
      }
    return RecognizedPage(TYPED_RECOGNIZER, "1", width.toUInt(), height.toUInt(), lines)
  }

  /**
   * Row [index] of [count] rows of a typed page of [width] x [height] pixels: rows of equal height
   * down the page inside a margin of [TYPED_MARGIN], each at most [TYPED_ROW] of the page high.
   */
  private fun row(
    index: Int,
    count: Int,
    width: Int,
    height: Int,
  ): DocumentQuad {
    val pitch = minOf(height * (1f - 2 * TYPED_MARGIN) / count, height * TYPED_ROW)
    val y = height * TYPED_MARGIN + index * pitch
    // A small gap between rows keeps the boxes of neighbouring lines apart.
    return rect(width * TYPED_MARGIN, y, width * (1f - TYPED_MARGIN), y + pitch * 0.8f)
  }

  /**
   * Whether [page] holds text the reader's work went into, which no recognizer can give back:
   * text the reader wrote ([holdsWrittenText]), or a page whose [reviewState] says the reader
   * checked it against its image, fully or in part.
   */
  fun holdsUserText(
    page: RecognizedPage,
    reviewState: String,
  ): Boolean =
    holdsWrittenText(page) ||
      reviewState == ReviewState.REVIEWED.name ||
      reviewState == ReviewState.PARTIAL.name

  /**
   * Whether [page] holds words the reader wrote: a typed page ([TYPED_RECOGNIZER]) or a page with
   * a word the reader wrote or changed ([USER_CONFIDENCE]). Unlike a review, such words stay true
   * of the page when its photo or outline changes, since they do not depend on the image.
   */
  fun holdsWrittenText(page: RecognizedPage): Boolean =
    page.recognizerId == TYPED_RECOGNIZER ||
      page.lines.any { line -> line.words.any { it.confidence == USER_CONFIDENCE } }

  /**
   * Whether every word of [page] is the reader's: a typed page ([TYPED_RECOGNIZER]) or a page
   * with at least one word whose words all carry [USER_CONFIDENCE]. Such a page holds no
   * recognizer word that a new photo or outline could make wrong.
   */
  fun holdsOnlyWrittenText(page: RecognizedPage): Boolean {
    if (page.recognizerId == TYPED_RECOGNIZER) return true
    val words = page.lines.flatMap { it.words }
    return words.isNotEmpty() && words.all { it.confidence == USER_CONFIDENCE }
  }

  /**
   * Whether the reader wrote most of [page]: a typed page ([TYPED_RECOGNIZER]) or a page where
   * more than half of the words carry [USER_CONFIDENCE]. A recognizer's page with a few
   * corrected words is still the recognizer's reading.
   */
  fun holdsMostlyWrittenText(page: RecognizedPage): Boolean {
    if (page.recognizerId == TYPED_RECOGNIZER) return true
    val words = page.lines.flatMap { it.words }
    return 2 * words.count { it.confidence == USER_CONFIDENCE } > words.size
  }

  /**
   * [page] on its image turned by [quarters] clockwise quarter turns, the way the scanner turns a
   * processed page: every box moves with the ink it covers and the page size follows the turn. A
   * typed page is typed again on the turned size ([typedPage]), so its rows stay level.
   */
  fun turned(
    page: RecognizedPage,
    quarters: Int,
  ): RecognizedPage {
    val turns = quarters.mod(4)
    if (turns == 0) return page
    val w = page.width.toFloat()
    val h = page.height.toFloat()
    val (width, height) = if (turns % 2 == 1) page.height to page.width else page.width to page.height
    if (page.recognizerId == TYPED_RECOGNIZER) {
      retyped(page, width.toInt(), height.toInt())?.let { return it }
    }
    val point = { p: DocumentPoint ->
      when (turns) {
        1 -> DocumentPoint(h - p.y, p.x)
        2 -> DocumentPoint(w - p.x, h - p.y)
        else -> DocumentPoint(p.y, w - p.x)
      }
    }
    return page.copy(width = width, height = height, lines = page.lines.map { it.mapped(point) })
  }

  /**
   * [page] with its boxes stretched to a page of [width] x [height] pixels; the same page when the
   * size is unchanged or not positive.
   */
  fun scaled(
    page: RecognizedPage,
    width: Int,
    height: Int,
  ): RecognizedPage {
    if (width <= 0 || height <= 0 || page.width == 0u || page.height == 0u) return page
    if (width.toUInt() == page.width && height.toUInt() == page.height) return page
    val sx = width / page.width.toFloat()
    val sy = height / page.height.toFloat()
    return page.copy(
      width = width.toUInt(),
      height = height.toUInt(),
      lines = page.lines.map { line -> line.mapped { DocumentPoint(it.x * sx, it.y * sy) } },
    )
  }

  /**
   * [page]'s text on a page of [width] x [height] pixels whose image no longer matches its boxes
   * (another outline or photo): each line with words becomes a row laid out as on a typed page,
   * and its words share the row in proportion to their letters. Every word keeps its text,
   * confidence and level, so nothing the reader wrote or still has to check is lost; the boxes no
   * longer follow the ink. A typed page is typed again on the new size.
   */
  fun laidOut(
    page: RecognizedPage,
    width: Int,
    height: Int,
  ): RecognizedPage {
    if (width <= 0 || height <= 0) return page
    if (page.recognizerId == TYPED_RECOGNIZER) retyped(page, width, height)?.let { return it }
    val kept = page.lines.filter { it.words.isNotEmpty() }
    val lines =
      kept.mapIndexed { i, line ->
        val quad = row(i, kept.size, width, height)
        val laid = spread(quad, line.words.map { it.text }, line.direction == TextDirection.RTL)
        line.copy(words = line.words.zip(laid) { word, box -> word.copy(quad = box.quad) }, quad = quad)
      }
    return page.copy(width = width.toUInt(), height = height.toUInt(), lines = lines)
  }

  /** Typed [page] typed again on a page of [width] x [height] pixels; null when it holds no word. */
  private fun retyped(
    page: RecognizedPage,
    width: Int,
    height: Int,
  ): RecognizedPage? =
    typedPage(
      page.lines.joinToString("\n", transform = ::lineText),
      width,
      height,
      rightToLeft = page.lines.firstOrNull()?.direction == TextDirection.RTL,
    )?.copy(recognizerVersion = page.recognizerVersion)

  private fun RecognizedLine.mapped(point: (DocumentPoint) -> DocumentPoint): RecognizedLine =
    copy(quad = quad.mapped(point), words = words.map { it.copy(quad = it.quad.mapped(point)) })

  private fun DocumentQuad.mapped(point: (DocumentPoint) -> DocumentPoint): DocumentQuad =
    DocumentQuad(point(topLeft), point(topRight), point(bottomRight), point(bottomLeft))

  private fun rect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
  ) = DocumentQuad(DocumentPoint(left, top), DocumentPoint(right, top), DocumentPoint(right, bottom), DocumentPoint(left, bottom))

  /** Share of the page left free on each side of a typed page. */
  private const val TYPED_MARGIN = 0.06f

  /** Largest row height of a typed page, as a share of the page height. */
  private const val TYPED_ROW = 0.05f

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
