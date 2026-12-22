package dev.davidv.translator.library.text

import dev.davidv.translator.library.reader.PdfRect
import java.util.Locale
import kotlin.math.roundToInt

/** Lines of one page split into reading content and page furniture, each in source block order. */
data class ClassifiedPage(
  val body: List<TextLine>,
  val furniture: List<TextLine>,
)

/**
 * Separates page furniture (page numbers, running heads, footnote reference marks and OCR margin
 * numbers) from body text. Every rule needs positive evidence measured on the page itself; a line
 * that no rule claims stays body text, so an unusual page loses no content.
 */
object PageFurniture {
  /** Fraction of the page height, at the top and at the bottom, where furniture may sit. */
  private const val BAND_FRACTION = 0.08f

  private const val RUNNING_HEAD_MAX_LENGTH = 60

  /** Neighbor pages that must repeat a running head, so the head appears on at least three pages. */
  private const val RUNNING_HEAD_MIN_NEIGHBORS = 2

  private const val SUPERSCRIPT_SIZE_RATIO = 0.7f
  private const val SUPERSCRIPT_RAISE_RATIO = 0.25f
  private const val SUPERSCRIPT_MAX_LENGTH = 4

  private const val COLUMN_LINE_MIN_LENGTH = 10
  private const val COLUMN_LOW_PERCENTILE = 0.1f
  private const val COLUMN_HIGH_PERCENTILE = 0.9f

  private const val DASHES = "\\s\\-–—"
  private const val ROMAN =
    "(?=[ivxlcdm])m{0,3}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})" +
      "|(?=[IVXLCDM])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})"

  /** A page number alone: "12", "- 12 -", "xiv". */
  private val pageNumber = Regex("^[$DASHES]*(\\d{1,4}|$ROMAN)[$DASHES]*$")

  /** A page number joined to a short title by a separator: "134 / TITLE" or "TITLE | 135". */
  private val numberedHead = Regex("^(\\d{1,4}\\s*[/|·•]\\s*\\S.*|.*\\S\\s*[/|·•]\\s*\\d{1,4})$")

  private val superscriptMark = Regex("^[\\d*†‡]+$")
  private val marginNumber = Regex("^\\d{1,4}$")
  private val digits = Regex("\\d")
  private val spaces = Regex("\\s+")

  private data class Entry(
    val blockIndex: Int,
    val line: RawLine,
  )

  fun classify(
    page: RawPageLayout,
    neighbors: List<RawPageLayout>,
    origin: PageOrigin,
    bookLanguage: String?,
  ): ClassifiedPage {
    val entries = normalizedEntries(page, bookLanguage)
    if (entries.isEmpty()) return ClassifiedPage(emptyList(), emptyList())
    val neighborHeadKeys =
      neighbors.map { neighbor ->
        normalizedEntries(neighbor, bookLanguage)
          .filter { inBand(it.line, neighbor.heightPt) }
          .mapNotNull { runningHeadKey(it.line.text) }
          .toSet()
      }
    val medianFont = median(entries.map { it.line.fontSize })
    val columns = if (origin == PageOrigin.OCR) columnSpans(entries.map { it.line }) else emptyList()

    val body = mutableListOf<TextLine>()
    val furniture = mutableListOf<TextLine>()
    for (entry in entries) {
      val line = entry.line
      val isFurniture =
        (inBand(line, page.heightPt) && isBandFurniture(line.text, neighborHeadKeys)) ||
          isSuperscript(line, entries, medianFont) ||
          (origin == PageOrigin.OCR && isMarginNumber(line, columns))
      (if (isFurniture) furniture else body).add(entry.toTextLine())
    }
    return ClassifiedPage(body, furniture)
  }

  private fun normalizedEntries(
    page: RawPageLayout,
    bookLanguage: String?,
  ): List<Entry> =
    page.blocks.flatMapIndexed { blockIndex, block ->
      block.lines.mapNotNull { raw ->
        TextNormalizer.normalizeLine(raw, bookLanguage)?.let { Entry(blockIndex, it) }
      }
    }

  private fun inBand(
    line: RawLine,
    pageHeight: Float,
  ): Boolean {
    val center = (line.y0 + line.y1) / 2f
    return center < pageHeight * BAND_FRACTION || center > pageHeight * (1f - BAND_FRACTION)
  }

  private fun isBandFurniture(
    text: String,
    neighborHeadKeys: List<Set<String>>,
  ): Boolean {
    if (pageNumber.matches(text)) return true
    if (text.length <= RUNNING_HEAD_MAX_LENGTH && numberedHead.matches(text)) return true
    val key = runningHeadKey(text) ?: return false
    return neighborHeadKeys.count { key in it } >= RUNNING_HEAD_MIN_NEIGHBORS
  }

  /** Page-independent form of a short line: digits removed, lowercase, whitespace collapsed. */
  private fun runningHeadKey(text: String): String? {
    if (text.length > RUNNING_HEAD_MAX_LENGTH) return null
    val key =
      text
        .replace(digits, "")
        .lowercase(Locale.ROOT)
        .replace(spaces, " ")
        .trim()
    return key.takeIf { it.any(Char::isLetter) }
  }

  /**
   * A reference mark needs all three signs: a small font, a mark-only text, and a baseline raised
   * above a vertically overlapping line. Small capitals and same-baseline digits fail the last test.
   */
  private fun isSuperscript(
    line: RawLine,
    entries: List<Entry>,
    medianFont: Float,
  ): Boolean {
    if (line.fontSize >= SUPERSCRIPT_SIZE_RATIO * medianFont) return false
    if (line.text.length > SUPERSCRIPT_MAX_LENGTH || !superscriptMark.matches(line.text)) return false
    val minRaise = SUPERSCRIPT_RAISE_RATIO * medianFont
    return entries.any { other ->
      val host = other.line
      host !== line &&
        host.fontSize >= SUPERSCRIPT_SIZE_RATIO * medianFont &&
        host.y0 < line.y1 &&
        line.y0 < host.y1 &&
        host.baseline - line.baseline >= minRaise
    }
  }

  private data class ColumnSpan(
    val left: Float,
    val right: Float,
    val coreLeft: Float,
    val coreRight: Float,
  )

  /**
   * Text columns found from lines long enough to be running text: lines whose horizontal ranges
   * overlap form one column. The core range spans the 10th percentile of left edges to the 90th
   * percentile of right edges, so a stray wide or narrow line does not move it.
   */
  private fun columnSpans(lines: List<RawLine>): List<ColumnSpan> {
    val long = lines.filter { it.text.length >= COLUMN_LINE_MIN_LENGTH }.sortedBy { it.x0 }
    val groups = mutableListOf<MutableList<RawLine>>()
    var groupRight = Float.NEGATIVE_INFINITY
    for (line in long) {
      if (groups.isEmpty() || line.x0 >= groupRight) {
        groups.add(mutableListOf(line))
        groupRight = line.x1
      } else {
        groups.last().add(line)
        groupRight = maxOf(groupRight, line.x1)
      }
    }
    return groups.map { group ->
      ColumnSpan(
        left = group.minOf { it.x0 },
        right = group.maxOf { it.x1 },
        coreLeft = percentile(group.map { it.x0 }, COLUMN_LOW_PERCENTILE),
        coreRight = percentile(group.map { it.x1 }, COLUMN_HIGH_PERCENTILE),
      )
    }
  }

  private fun isMarginNumber(
    line: RawLine,
    columns: List<ColumnSpan>,
  ): Boolean {
    if (columns.isEmpty() || !marginNumber.matches(line.text)) return false
    val center = (line.x0 + line.x1) / 2f
    val column =
      columns.minBy { span ->
        when {
          center < span.left -> span.left - center
          center > span.right -> center - span.right
          else -> 0f
        }
      }
    return line.x1 <= column.coreLeft || line.x0 >= column.coreRight
  }

  private fun Entry.toTextLine(): TextLine =
    TextLine(
      text = line.text,
      rect = PdfRect(line.x0, line.y0, line.x1, line.y1),
      fontSize = line.fontSize,
      baseline = line.baseline,
      blockIndex = blockIndex,
      charX0 = line.charX0,
      charX1 = line.charX1,
    )
}

/** Median of [values], averaging the middle pair for an even count; 0 for an empty list. */
internal fun median(values: List<Float>): Float {
  if (values.isEmpty()) return 0f
  val sorted = values.sorted()
  val mid = sorted.size / 2
  return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
}

/** Nearest-rank percentile of [values]; 0 for an empty list. */
internal fun percentile(
  values: List<Float>,
  fraction: Float,
): Float {
  if (values.isEmpty()) return 0f
  val sorted = values.sorted()
  val rank = (fraction * (sorted.size - 1)).roundToInt()
  return sorted[rank.coerceIn(0, sorted.lastIndex)]
}
