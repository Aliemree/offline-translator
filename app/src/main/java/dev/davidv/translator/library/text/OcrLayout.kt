package dev.davidv.translator.library.text

import kotlin.math.abs

/**
 * Splits OCR lines into two columns at a clear vertical white gap near the middle of the image:
 * a two-page spread scan or a two-column page, in any orientation. A split needs all of: a
 * vertical line in the middle fifth crossed by at most `max(1, 5%)` of the lines, an empty band
 * around it at least two median character widths wide, and at least three lines on each side.
 * Anything else is read as one column.
 */
object SpreadSplitter {
  private const val GUTTER_FIRST_PERCENT = 40
  private const val GUTTER_LAST_PERCENT = 60
  private const val MAX_CROSSING_SHARE = 0.05f
  private const val MIN_SIDE_LINES = 3
  private const val MIN_GAP_CHAR_WIDTHS = 2f
  private const val SAME_ROW_HEIGHT_RATIO = 0.5f

  /**
   * Returns one or two columns, in reading order, each with its lines in reading order. Lines
   * that cross the gutter join the side holding their center. The image height is not used:
   * columns are found from the white gap alone.
   */
  fun split(
    lines: List<OcrTextLine>,
    imageWidthPx: Int,
    @Suppress("UNUSED_PARAMETER") imageHeightPx: Int,
    rtl: Boolean,
  ): List<List<OcrTextLine>> {
    if (lines.isEmpty()) return emptyList()
    val gutter = findGutter(lines, imageWidthPx) ?: return listOf(readingOrder(lines, rtl))
    val (left, right) = lines.partition { it.centerX() < gutter }
    val columns = listOf(readingOrder(left, rtl), readingOrder(right, rtl))
    return if (rtl) columns.reversed() else columns
  }

  private fun findGutter(
    lines: List<OcrTextLine>,
    width: Int,
  ): Float? {
    if (width <= 0) return null
    val maxCrossing = maxOf(1, (lines.size * MAX_CROSSING_SHARE).toInt())
    val minGap = MIN_GAP_CHAR_WIDTHS * medianCharWidth(lines)
    val centerPercent = (GUTTER_FIRST_PERCENT + GUTTER_LAST_PERCENT) / 2
    return (GUTTER_FIRST_PERCENT..GUTTER_LAST_PERCENT)
      .map { width * it / 100f }
      .map { x -> x to lines.count { it.left < x && x < it.right } }
      .filter { (_, crossing) -> crossing <= maxCrossing }
      .sortedWith(compareBy({ it.second }, { abs(it.first - width * centerPercent / 100f) }))
      .map { it.first }
      .firstOrNull { x -> isClearGutter(lines, x, minGap) }
  }

  private fun isClearGutter(
    lines: List<OcrTextLine>,
    x: Float,
    minGap: Float,
  ): Boolean {
    val clear = lines.filterNot { it.left < x && x < it.right }
    val gapLeft = clear.filter { it.right <= x }.maxOfOrNull { it.right } ?: return false
    val gapRight = clear.filter { it.left >= x }.minOfOrNull { it.left } ?: return false
    return gapRight - gapLeft >= minGap &&
      lines.count { it.centerX() < x } >= MIN_SIDE_LINES &&
      lines.count { it.centerX() >= x } >= MIN_SIDE_LINES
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

  private fun OcrTextLine.centerX(): Float = (left + right) / 2f
}

/** Median width of one character over lines with text; OCR gives one box per line. */
internal fun medianCharWidth(lines: List<OcrTextLine>): Float =
  median(lines.filter { it.text.isNotEmpty() }.map { (it.right - it.left) / it.text.length })

/** Converts OCR lines in bitmap pixels into a [RawPageLayout] in PDF points. */
object OcrLayout {
  private const val FONT_SIZE_RATIO = 0.8f
  private const val PARAGRAPH_GAP_RATIO = 1.5f
  private const val PARAGRAPH_INDENT_RATIO = 1.5f
  private const val SEPARATE_PART_CHAR_WIDTHS = 2f
  private val numberOnly = Regex("^\\d{1,4}$")

  /**
   * Builds blocks column by column. A new block starts at each column, after a vertical gap wider
   * than 1.5 median line heights, and at a line indented more than 1.5 median character widths
   * past the previous line's start, and at a line separated from the previous one by a horizontal
   * gap wider than two median character widths, so side-by-side parts of an unsplit page never
   * share a block. A number-only line (a margin verse or line number) starts a block only after a
   * vertical gap, never through indent or horizontal distance, and is never the reference for the
   * next line, so it does not cut the paragraph it sits beside. Character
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
    val charWidth = medianCharWidth(usable)
    val blocks = mutableListOf<RawBlock>()
    for (column in SpreadSplitter.split(usable, imageWidthPx, imageHeightPx, rtl)) {
      var current = mutableListOf<RawLine>()
      var previous: OcrTextLine? = null
      for (line in column) {
        val prev = previous
        val isNumber = numberOnly.matches(line.text.trim())
        val breaks =
          prev != null &&
            (
              isVerticalBreak(prev, line, lineHeight) ||
                (!isNumber && isHorizontalBreak(prev, line, charWidth, rtl))
            )
        if (breaks) {
          blocks.add(RawBlock(current))
          current = mutableListOf()
        }
        current.add(line.toRawLine(scale))
        if (!isNumber) previous = line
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

  private fun isVerticalBreak(
    previous: OcrTextLine,
    line: OcrTextLine,
    lineHeight: Float,
  ): Boolean = line.top - previous.bottom > PARAGRAPH_GAP_RATIO * lineHeight

  private fun isHorizontalBreak(
    previous: OcrTextLine,
    line: OcrTextLine,
    charWidth: Float,
    rtl: Boolean,
  ): Boolean {
    val indent = if (rtl) previous.right - line.right else line.left - previous.left
    val apart = maxOf(line.left - previous.right, previous.left - line.right)
    return indent > PARAGRAPH_INDENT_RATIO * charWidth || apart > SEPARATE_PART_CHAR_WIDTHS * charWidth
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
