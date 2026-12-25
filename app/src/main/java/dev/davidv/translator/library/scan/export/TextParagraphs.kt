package dev.davidv.translator.library.scan.export

import uniffi.bindings.RecognizedPage
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentQuad
import kotlin.math.max
import kotlin.math.min

/**
 * The text of a recognized page as paragraphs for a Text PDF page.
 *
 * Lines are taken in the recognizer's reading order, each line's readable words in logical order
 * joined by single spaces (unreadable words are left out, as on a Hybrid page's text layer). A new
 * paragraph starts where the gap above a line is larger than [PARAGRAPH_GAP_RATIO] times the
 * median line height, the way a blank line or a wider spacing separates paragraphs on paper;
 * the lines of one paragraph are joined with a space so the PDF wraps them to its own width.
 */
object TextParagraphs {
  /** Gap between two lines, as a multiple of the median line height, that starts a new paragraph. */
  const val PARAGRAPH_GAP_RATIO = 0.8f

  fun of(page: RecognizedPage): List<String> {
    val lines =
      page.lines.mapNotNull { line ->
        val text =
          line.words
            .filter { it.level != WordLevel.UNREADABLE }
            .joinToString(" ") { it.text.trim() }
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (text.isEmpty()) null else text to line.quad
      }
    if (lines.isEmpty()) return emptyList()
    val heights = lines.map { (_, quad) -> height(quad) }.sorted()
    val median = heights[heights.size / 2]
    val paragraphs = ArrayList<String>()
    val current = StringBuilder()
    var previousBottom: Float? = null
    for ((text, quad) in lines) {
      val gap = previousBottom?.let { top(quad) - it }
      if (gap != null && gap > PARAGRAPH_GAP_RATIO * median && current.isNotEmpty()) {
        paragraphs += current.toString()
        current.setLength(0)
      }
      if (current.isNotEmpty()) current.append(' ')
      current.append(text)
      previousBottom = bottom(quad)
    }
    if (current.isNotEmpty()) paragraphs += current.toString()
    return paragraphs
  }

  /** Every character (code point) [pages] show, once each, for the Text page font's subset. */
  fun glyphs(pages: Collection<List<String>>): String {
    val seen = java.util.TreeSet<Int>()
    for (text in pages.flatten()) {
      var i = 0
      while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        seen += cp
        i += Character.charCount(cp)
      }
    }
    val out = StringBuilder()
    for (cp in seen) out.appendCodePoint(cp)
    return out.toString()
  }

  private fun top(q: DocumentQuad): Float = min(min(q.topLeft.y, q.topRight.y), min(q.bottomLeft.y, q.bottomRight.y))

  private fun bottom(q: DocumentQuad): Float = max(max(q.topLeft.y, q.topRight.y), max(q.bottomLeft.y, q.bottomRight.y))

  private fun height(q: DocumentQuad): Float = bottom(q) - top(q)
}
