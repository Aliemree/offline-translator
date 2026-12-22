package dev.davidv.translator.library.text

import kotlin.math.abs

/**
 * Splits OCR lines of a two-page spread scan at the binding gutter. A split happens only when the
 * evidence is clear: the image is landscape, a vertical line near the middle crosses no text, and
 * both sides hold a substantial share of the lines. Anything else is read as one column.
 */
object SpreadSplitter {
  private const val MIN_SPREAD_ASPECT = 1.2f
  private const val GUTTER_FIRST_PERCENT = 40
  private const val GUTTER_LAST_PERCENT = 60
  private const val MIN_SIDE_LINES = 3
  private const val MIN_SIDE_SHARE = 0.25f
  private const val SAME_ROW_HEIGHT_RATIO = 0.5f

  /** Returns one or two columns, in reading order, each with its lines in reading order. */
  fun split(
    lines: List<OcrTextLine>,
    imageWidthPx: Int,
    imageHeightPx: Int,
    rtl: Boolean,
  ): List<List<OcrTextLine>> {
    if (lines.isEmpty()) return emptyList()
    val gutter = findGutter(lines, imageWidthPx, imageHeightPx) ?: return listOf(readingOrder(lines, rtl))
    val (left, right) = lines.partition { (it.left + it.right) / 2f < gutter }
    val columns = listOf(readingOrder(left, rtl), readingOrder(right, rtl))
    return if (rtl) columns.reversed() else columns
  }

  private fun findGutter(
    lines: List<OcrTextLine>,
    width: Int,
    height: Int,
  ): Float? {
    if (height <= 0 || width.toFloat() / height < MIN_SPREAD_ASPECT) return null
    val minSide = maxOf(MIN_SIDE_LINES, (lines.size * MIN_SIDE_SHARE).toInt())
    val centerPercent = (GUTTER_FIRST_PERCENT + GUTTER_LAST_PERCENT) / 2
    return (GUTTER_FIRST_PERCENT..GUTTER_LAST_PERCENT)
      .sortedBy { abs(it - centerPercent) }
      .map { width * it / 100f }
      .firstOrNull { x ->
        lines.none { it.left < x && x < it.right } &&
          lines.count { (it.left + it.right) / 2f < x } >= minSide &&
          lines.count { (it.left + it.right) / 2f >= x } >= minSide
      }
  }

  /**
   * Orders lines by vertical center. Lines whose centers lie within half the median line height
   * of a row's first line share that row and are ordered by x, right to left for [rtl].
   */
  internal fun readingOrder(
    lines: List<OcrTextLine>,
    rtl: Boolean,
  ): List<OcrTextLine> {
    if (lines.isEmpty()) return lines
    val tolerance = SAME_ROW_HEIGHT_RATIO * median(lines.map { it.bottom - it.top })
    val rows = mutableListOf<MutableList<OcrTextLine>>()
    var rowCenter = 0f
    for (line in lines.sortedBy { it.centerY() }) {
      if (rows.isEmpty() || line.centerY() - rowCenter > tolerance) {
        rows.add(mutableListOf(line))
        rowCenter = line.centerY()
      } else {
        rows.last().add(line)
      }
    }
    return rows.flatMap { row -> if (rtl) row.sortedByDescending { it.right } else row.sortedBy { it.left } }
  }

  private fun OcrTextLine.centerY(): Float = (top + bottom) / 2f
}

/** Converts OCR lines in bitmap pixels into a [RawPageLayout] in PDF points. */
object OcrLayout {
  private const val FONT_SIZE_RATIO = 0.8f
  private const val PARAGRAPH_GAP_RATIO = 1.5f
  private const val PARAGRAPH_INDENT_RATIO = 1.5f
  private val numberOnly = Regex("^\\d{1,4}$")

  /**
   * Builds blocks column by column. A new block starts at each column, after a vertical gap wider
   * than 1.5 median line heights, and at a line indented more than 1.5 median character widths
   * past the previous line's start. A number-only line (a margin verse or line number) is never
   * the reference for the next line, so it does not cut the paragraph it sits beside. Character
   * edges are spread evenly over the line, since OCR reports no per-character boxes. One scale,
   * `widthPt / imageWidthPx`, maps both axes.
   */
  fun toRawLayout(
    pageIndex: Int,
    lines: List<OcrTextLine>,
    imageWidthPx: Int,
    imageHeightPx: Int,
    pageWidthPt: Float,
    pageHeightPt: Float,
    rtl: Boolean,
  ): RawPageLayout {
    val scale = if (imageWidthPx > 0) pageWidthPt / imageWidthPx else 0f
    val usable = lines.filter { it.text.isNotBlank() && it.right > it.left && it.bottom > it.top }
    val lineHeight = median(usable.map { it.bottom - it.top })
    val charWidth = median(usable.map { (it.right - it.left) / it.text.length })
    val blocks = mutableListOf<RawBlock>()
    for (column in SpreadSplitter.split(usable, imageWidthPx, imageHeightPx, rtl)) {
      var current = mutableListOf<RawLine>()
      var previous: OcrTextLine? = null
      for (line in column) {
        val prev = previous
        if (prev != null && startsParagraph(prev, line, lineHeight, charWidth, rtl)) {
          blocks.add(RawBlock(current))
          current = mutableListOf()
        }
        current.add(line.toRawLine(scale))
        if (!numberOnly.matches(line.text.trim())) previous = line
      }
      if (current.isNotEmpty()) blocks.add(RawBlock(current))
    }
    return RawPageLayout(
      pageIndex = pageIndex,
      widthPt = pageWidthPt,
      heightPt = pageHeightPt,
      imageCoverage = 1f,
      imagePxPerPt = if (pageWidthPt > 0f) imageWidthPx / pageWidthPt else 0f,
      blocks = blocks,
    )
  }

  private fun startsParagraph(
    previous: OcrTextLine,
    line: OcrTextLine,
    lineHeight: Float,
    charWidth: Float,
    rtl: Boolean,
  ): Boolean {
    val gap = line.top - previous.bottom
    val indent = if (rtl) previous.right - line.right else line.left - previous.left
    return gap > PARAGRAPH_GAP_RATIO * lineHeight || indent > PARAGRAPH_INDENT_RATIO * charWidth
  }

  private fun OcrTextLine.toRawLine(scale: Float): RawLine {
    val x0 = left * scale
    val x1 = right * scale
    val y0 = top * scale
    val y1 = bottom * scale
    val step = (x1 - x0) / text.length
    return RawLine(
      text = text,
      x0 = x0,
      y0 = y0,
      x1 = x1,
      y1 = y1,
      fontSize = (y1 - y0) * FONT_SIZE_RATIO,
      baseline = y1,
      charX0 = List(text.length) { x0 + it * step },
      charX1 = List(text.length) { if (it == text.lastIndex) x1 else x0 + (it + 1) * step },
    )
  }
}
