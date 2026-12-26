package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.PageTransform
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.text.WordLevelSpan
import uniffi.bindings.CancelToken
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentQuad
import java.io.File

/**
 * What the reader needs to read the pages of an Ottoman book: the printed Ottoman [recognizer],
 * the book's choice to [trustTextLayer] over the quality gate, the installed lexicon's hit rate
 * ([lexiconHitRate], null without a lexicon pack), a private folder for the page images the
 * recognizer reads ([imageDir]) and a factory of native cancel tokens. [ready] tells whether the
 * recognizer can run; it is asked on every page and cache lookup, so it must be cheap.
 */
class OttomanPageReader(
  val recognizer: PageRecognizer,
  val trustTextLayer: suspend () -> Boolean,
  val imageDir: File,
  val newCancelToken: () -> CancelToken,
  val lexiconHitRate: () -> ((List<String>) -> Float)? = { null },
  val ready: () -> Boolean = { recognizer.availability() == Availability.Ready },
)

/** Turns a recognized Ottoman page into the reader's page text. */
object OttomanPageOcr {
  /** Prefix of [PageText.ocrModel] for Ottoman OCR pages, followed by the recognizer choice id. */
  const val OCR_MODEL_PREFIX = "ota:"

  private const val FONT_SIZE_RATIO = 0.8f
  private const val PARAGRAPH_GAP_RATIO = 1.5f

  /**
   * [page] (boxes in image pixels) as the text of page [pageIndex], boxes mapped to PDF points by
   * [toPdf]. Each recognized line with words becomes one body line: its words in logical order
   * joined by one space. Character edges divide each word box evenly by its UTF-16 length; in an
   * Arabic-script word the first logical letter is at the right, in a word without Arabic letters
   * (digits, Latin) at the left. A space spans the gap between its two words. Every word has a
   * [WordLevelSpan]; an `UNREADABLE` word stays in the text, so the original layer shows what the
   * recognizer saw. A line starts a new block after a vertical gap wider than 1.5 median line
   * heights. [PageText.ocrModel] is [OCR_MODEL_PREFIX] plus the choice id of the page's
   * recognizer version (`arabic-v5:2178136` gives `ota:arabic-v5`).
   *
   * A page wider than high (a two-page spread or a newspaper sheet) holds columns whose reading
   * order is not checked, and is drawn smaller to fit the OCR size limit, so its `OK` words are
   * stored as `CHECK`. On a page higher than wide the recognizer gives the lines column by column,
   * right column first, and keeps the halves of a verse line together.
   */
  fun toPageText(
    page: RecognizedPage,
    pageIndex: Int,
    toPdf: PageTransform,
  ): PageText {
    val lines = ArrayList<TextLine>()
    val levels = ArrayList<WordLevelSpan>()
    val recognizedLines = page.lines.map { line -> line.words.filter { it.text.isNotEmpty() } }.filter { it.isNotEmpty() }
    val heights = recognizedLines.map { words -> words.maxOf { it.quad.bottom() } - words.minOf { it.quad.top() } }
    val medianHeight = heights.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
    val unchecked = page.width > page.height
    var block = 0
    var previousBottom: Float? = null
    for (words in recognizedLines) {
      val top = words.minOf { it.quad.top() }
      val bottom = words.maxOf { it.quad.bottom() }
      val previous = previousBottom
      if (previous != null && top - previous > PARAGRAPH_GAP_RATIO * medianHeight) block++
      previousBottom = bottom
      val text = StringBuilder()
      val x0 = ArrayList<Float>()
      val x1 = ArrayList<Float>()
      words.forEachIndexed { index, word ->
        if (index > 0) {
          val (gapLeft, gapRight) = gap(words[index - 1], word)
          text.append(' ')
          x0.add(gapLeft * toPdf.scaleX)
          x1.add(gapRight * toPdf.scaleX)
        }
        val start = text.length
        text.append(word.text)
        val level = if (unchecked && word.level == WordLevel.OK) WordLevel.CHECK else word.level
        levels.add(WordLevelSpan(lines.size, start, text.length, level.name))
        val left = word.quad.left()
        val width = (word.quad.right() - left) / word.text.length
        val rtl = hasArabicLetter(word.text)
        for (i in word.text.indices) {
          val slot = if (rtl) word.text.length - 1 - i else i
          x0.add((left + slot * width) * toPdf.scaleX)
          x1.add((left + (slot + 1) * width) * toPdf.scaleX)
        }
      }
      val rect =
        PdfRect(
          words.minOf { it.quad.left() } * toPdf.scaleX,
          top * toPdf.scaleY,
          words.maxOf { it.quad.right() } * toPdf.scaleX,
          bottom * toPdf.scaleY,
        )
      lines.add(
        TextLine(
          text = text.toString(),
          rect = rect,
          fontSize = (rect.bottom - rect.top) * FONT_SIZE_RATIO,
          baseline = rect.bottom,
          blockIndex = block,
          charX0 = x0,
          charX1 = x1,
        ),
      )
    }
    return PageText(
      pageIndex = pageIndex,
      origin = PageOrigin.OCR,
      lines = lines,
      furniture = emptyList(),
      geometryTrusted = true,
      ocrModel = OCR_MODEL_PREFIX + page.recognizerVersion.substringBefore(':'),
      wordLevels = levels,
    )
  }

  /** The horizontal gap between two neighbouring words, in image pixels; zero wide when they overlap. */
  private fun gap(
    a: RecognizedWord,
    b: RecognizedWord,
  ): Pair<Float, Float> {
    val (leftWord, rightWord) = if (a.quad.centerX() >= b.quad.centerX()) b to a else a to b
    val from = leftWord.quad.right()
    val to = rightWord.quad.left()
    return if (from <= to) from to to else ((from + to) / 2f).let { it to it }
  }

  private fun hasArabicLetter(text: String): Boolean =
    text.any {
      Character.isLetter(it) && (it.code in 0x0600..0x08FF || it.code in 0xFB50..0xFEFF)
    }

  private fun DocumentQuad.left(): Float = minOf(topLeft.x, bottomLeft.x, topRight.x, bottomRight.x)

  private fun DocumentQuad.right(): Float = maxOf(topLeft.x, bottomLeft.x, topRight.x, bottomRight.x)

  private fun DocumentQuad.top(): Float = minOf(topLeft.y, topRight.y, bottomLeft.y, bottomRight.y)

  private fun DocumentQuad.bottom(): Float = maxOf(topLeft.y, topRight.y, bottomLeft.y, bottomRight.y)

  private fun DocumentQuad.centerX(): Float = (left() + right()) / 2f
}
