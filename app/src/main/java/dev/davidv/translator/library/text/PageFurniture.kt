package dev.davidv.translator.library.text

import dev.davidv.translator.library.reader.PdfRect
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Lines of one page split into reading content and page furniture, each in source block order. */
data class ClassifiedPage(
  val body: List<TextLine>,
  val furniture: List<TextLine>,
)

/**
 * Separates page furniture (page numbers, running heads, footnote reference marks, whether on a
 * line of their own or raised inside a line, ruby glosses, e-text page markers such as "[Pg 12]",
 * stray lines of combining marks and OCR margin numbers) from body text. Every rule needs positive evidence measured on the page itself; a line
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

  /** Largest glyph size, as a share of the line's size, of a reference mark inside a line. */
  private const val INLINE_MARK_SIZE_RATIO = 0.75f

  /** Smallest raise of a reference mark's baseline above the line's, as a share of the line's size. */
  private const val INLINE_MARK_RAISE_RATIO = 0.2f

  /** Reference mark characters besides digits. */
  private const val INLINE_MARKS = "*†‡§¹²³⁰⁴⁵⁶⁷⁸⁹"

  /** Marks that stand alone as a reference, without a number. */
  private const val SYMBOL_MARKS = "*†‡§"

  /** Superscript digits, in value order 0..9. */
  private const val SUPERSCRIPT_DIGITS = "⁰¹²³⁴⁵⁶⁷⁸⁹"

  /** Shortest word a reference mark may follow; shorter ones are units, symbols or variables. */
  private const val MARK_HOST_MIN_LETTERS = 3

  private const val MARK_MAX_VALUE = 999

  /** Units and formula symbols whose raised number is an exponent ("m²", "x²"), never a mark. */
  private val exponentHosts =
    setOf("m", "cm", "mm", "km", "g", "kg", "s", "ms", "ft", "in", "yd", "mi", "l", "ml", "x", "y", "z", "a", "b", "n")

  /** Largest font of a ruby gloss, as a share of its host line's font size. */
  private const val RUBY_SIZE_RATIO = 0.6f

  /** Largest distance of a ruby gloss's baseline above its host line's, in host font sizes. */
  private const val RUBY_MAX_DROP_EM = 1.5f

  private const val PROLONGED_SOUND_MARK = 0x30FC

  /** Vertical kana repeat marks 〱〲〳〴〵, which Unicode assigns to no single script. */
  private val KANA_REPEAT_MARKS = 0x3031..0x3035

  /** Sesame dots ﹅ ﹆ set beside words for emphasis. */
  private val SESAME_DOTS = 0xFE45..0xFE46

  private const val COLUMN_LINE_MIN_LENGTH = 10
  private const val COLUMN_LOW_PERCENTILE = 0.1f
  private const val COLUMN_HIGH_PERCENTILE = 0.9f
  private const val MARGIN_RUN_MIN_LINES = 2
  private const val MARGIN_RUN_MAX_DENSITY_DIVISOR = 3

  private const val DASHES = "\\s\\-–—"
  private const val ROMAN =
    "(?=[ivxlcdm])m{0,3}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})" +
      "|(?=[IVXLCDM])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})"

  /** A page number alone: "12", "- 12 -", "xiv". */
  private val pageNumber = Regex("^[$DASHES]*(\\d{1,4}|$ROMAN)[$DASHES]*$")

  /** A page number in OCR text, see [isOcrPageNumber]; group 1 holds the digits and look-alikes. */
  private val ocrPageNumber = Regex("^[$DASHES$OCR_DASHES.·]*([\\dlI|!]{1,5})[$DASHES$OCR_DASHES.·]*$")

  /** Characters a recognizer with CJK in its alphabet may read a dash as: the ideograph "一", the long-vowel mark "ー". */
  private const val OCR_DASHES = "一ー"

  private const val MAX_PAGE_NUMBER_DIGITS = 4

  private const val DOTS = ".·"

  /**
   * Page labels that e-texts put in brackets where a printed page began: "[Pg 12]" (Project
   * Gutenberg), "[עמ' 4]" (Wikisource), "[p. 7]", "[S. 7]", "[стр. 7]", "[pág. 7]", "[sayfa 7]".
   */
  private const val PAGE_LABEL =
    "(?:[Pp]g|[Pp]age|[Pp]p?|S|Seite|[Ss]tr|[Сс]тр|[Сс]|עמ['׳’]?|עמוד|ص|صفحة|[Pp][aá]g|[Bb]lz|[Ss]ayfa|[Ss]f)\\.?"

  /** A page marker with a label, alone or inside a line, with the space before it. */
  private val labeledPageMarker = Regex("\\s?[\\[\\]]\\s*$PAGE_LABEL\\s*(?:\\d{1,4}|$ROMAN)\\s*[\\[\\]]")

  /**
   * A bracketed number alone on a line ("[7]", "[xiv]"), or one half of a labeled marker whose
   * other half wrapped onto the next page ("[Pg", "10]").
   */
  private val bracketedNumber =
    Regex("^[\\[\\]]\\s*(?:\\d{1,4}|$ROMAN)\\s*[\\[\\]]$|^[\\[\\]]\\s*$PAGE_LABEL$|^(?:\\d{1,4}|$ROMAN)\\s*[\\[\\]]$")

  /** Longest text of the two halves of a page marker wrapped onto two lines. */
  private const val MAX_WRAPPED_MARKER_LENGTH = 16

  /** Largest font of a bracketed number line, as a share of the page median, to count as a page marker. */
  private const val PAGE_MARKER_SIZE_RATIO = 0.9f

  private val superscriptMark = Regex("^[\\d*†‡]+$")
  private val marginNumber = Regex("^\\d{1,4}$")
  private val digits = Regex("\\d")
  private val spaces = Regex("\\s+")

  private data class BandHead(
    val key: String,
    val centerY: Float,
  )

  private data class Entry(
    val blockIndex: Int,
    val line: RawLine,
  )

  /**
   * Classifies the lines of [page]. [neighbors] should be the pages up to two before and after it,
   * so running heads that alternate between left and right pages are still seen on three pages.
   */
  fun classify(
    page: RawPageLayout,
    neighbors: List<RawPageLayout>,
    origin: PageOrigin,
    bookLanguage: String?,
  ): ClassifiedPage {
    val entries = normalizedEntries(page, bookLanguage)
    if (entries.isEmpty()) return ClassifiedPage(emptyList(), emptyList())
    val neighborHeads =
      neighbors.map { neighbor ->
        normalizedEntries(neighbor, bookLanguage)
          .filter { inBand(it.line, neighbor.heightPt) }
          .mapNotNull { entry -> runningHeadKey(entry.line.text)?.let { BandHead(it, entry.line.centerY()) } }
      }
    val medianFont = median(entries.map { it.line.fontSize })
    val marginNumbers = if (origin == PageOrigin.OCR) marginNumbers(entries.map { it.line }) else emptySet()

    val wrappedMarkers = wrappedPageMarkers(entries)

    val body = mutableListOf<TextLine>()
    val furniture = mutableListOf<TextLine>()
    for ((index, entry) in entries.withIndex()) {
      val line = entry.line
      val isFurniture =
        (inBand(line, page.heightPt) && isBandFurniture(line, neighborHeads, origin)) ||
          index in wrappedMarkers ||
          isPageMarker(line, medianFont) ||
          isMarksOnly(line.text) ||
          isSuperscript(line, entries, medianFont) ||
          isRuby(line, entries) ||
          line in marginNumbers
      if (isFurniture) {
        furniture.add(entry.toTextLine())
        continue
      }
      val (unmarked, pageMarkers) = withoutPageMarkers(line)
      pageMarkers.forEach { furniture.add(Entry(entry.blockIndex, it).toTextLine()) }
      val (text, marks) = unmarked?.let(::withoutInlineMarks) ?: (null to emptyList())
      text?.let { body.add(Entry(entry.blockIndex, it).toTextLine()) }
      marks.forEach { furniture.add(Entry(entry.blockIndex, it).toTextLine()) }
    }
    return ClassifiedPage(body, furniture)
  }

  /**
   * True when [line] is an e-text page marker alone: a labeled one ("[Pg 12]", "[עמ' 4]"), or a
   * bracketed number ("[7]") or half a wrapped marker ("[Pg") set in smaller type than the page's
   * text, as margin page numbers are.
   */
  private fun isPageMarker(
    line: RawLine,
    medianFont: Float,
  ): Boolean {
    val text = line.text.trim()
    if (labeledPageMarker.matchEntire(text) != null) return true
    return bracketedNumber.matches(text) && line.fontSize < PAGE_MARKER_SIZE_RATIO * medianFont
  }

  /** Indices of consecutive line pairs that together form one labeled page marker wrapped in two ("[Pg" and "10]"). */
  private fun wrappedPageMarkers(entries: List<Entry>): Set<Int> {
    val result = mutableSetOf<Int>()
    for (i in 0 until entries.lastIndex) {
      val first = entries[i].line.text.trim()
      val second = entries[i + 1].line.text.trim()
      if (first.length + second.length > MAX_WRAPPED_MARKER_LENGTH) continue
      if (labeledPageMarker.matchEntire("$first $second") != null && labeledPageMarker.matchEntire(first) == null) {
        result += i
        result += i + 1
      }
    }
    return result
  }

  /** True when [text] holds combining marks and nothing else: a stray mark the PDF set on a line of its own. */
  private fun isMarksOnly(text: String): Boolean {
    if (text.isBlank()) return false
    return text.all { it.isWhitespace() || Character.getType(it).toByte() == Character.NON_SPACING_MARK }
  }

  /**
   * Splits labeled page markers ("[Pg 13]") out of the running text of [line], together with the
   * space before each. Returns the rest of the line (every other character keeps its edges), or
   * null when nothing else is left, and each marker as a line of its own.
   */
  private fun withoutPageMarkers(line: RawLine): Pair<RawLine?, List<RawLine>> {
    val found = labeledPageMarker.findAll(line.text).toList()
    if (found.isEmpty()) return line to emptyList()
    val drop = BooleanArray(line.text.length)
    found.forEach { match -> match.range.forEach { drop[it] = true } }
    val markers = found.map { match -> line.pick(match.range.dropWhile { line.text[it].isWhitespace() }) }
    val kept = line.pick(line.text.indices.filter { !drop[it] })
    val rest =
      line.copy(
        text = kept.text,
        charX0 = kept.charX0,
        charX1 = kept.charX1,
        charSize = kept.charSize,
        charBaseline = kept.charBaseline,
      )
    return (if (rest.text.isBlank()) null else rest) to markers
  }

  /** The characters [indices] of this line with their own edges, and their sizes and baselines when the line has them. */
  private fun RawLine.pick(indices: List<Int>): RawLine {
    if (charSize.size == text.length && charBaseline.size == text.length && indices.isNotEmpty()) return slice(indices)
    return copy(
      text = String(CharArray(indices.size) { text[indices[it]] }),
      x0 = indices.minOfOrNull { charX0[it] } ?: x0,
      x1 = indices.maxOfOrNull { charX1[it] } ?: x1,
      charX0 = indices.map { charX0[it] },
      charX1 = indices.map { charX1[it] },
      charSize = emptyList(),
      charBaseline = emptyList(),
    )
  }

  /**
   * Splits raised reference marks out of [line] ("guild²", set as a small raised "2"): runs of
   * digits or of `* † ‡ § ¹ ² ³` whose glyphs are smaller than [INLINE_MARK_SIZE_RATIO] of the
   * line's size and whose baseline is raised by at least [INLINE_MARK_RAISE_RATIO] of it. A run
   * is removed only when it ends a word (whitespace, punctuation or the line end follows), the
   * word has at least [MARK_HOST_MIN_LETTERS] letters and is not a unit or formula symbol, and
   * the run is a number 1–999 or a single `* † ‡ §`. Anything else, such as "m²", "x²" or "km2",
   * stays in the text. Returns the line without the marks (every other character keeps its
   * edges), or null when nothing else is left, and each removed mark as a line of its own. A
   * line without per-glyph metrics (OCR) is returned as it is.
   */
  private fun withoutInlineMarks(line: RawLine): Pair<RawLine?, List<RawLine>> {
    val text = line.text
    val n = text.length
    if (line.charSize.size != n || line.charBaseline.size != n || line.fontSize <= 0f) return line to emptyList()
    val isMark =
      BooleanArray(n) { i ->
        (text[i].isDigit() || text[i] in INLINE_MARKS) &&
          line.charSize[i] < INLINE_MARK_SIZE_RATIO * line.fontSize &&
          line.baseline - line.charBaseline[i] >= INLINE_MARK_RAISE_RATIO * line.fontSize
      }
    if (isMark.none { it }) return line to emptyList()
    val drop = BooleanArray(n)
    val marks = mutableListOf<RawLine>()
    var start = 0
    while (start < n) {
      if (!isMark[start]) {
        start++
        continue
      }
      var end = start
      while (end < n && isMark[end]) end++
      if (isReferenceMark(text, start, end)) {
        for (i in start until end) drop[i] = true
        marks.add(line.slice((start until end).toList()))
      }
      start = end
    }
    if (marks.isEmpty()) return line to emptyList()
    val kept = (0 until n).filter { !drop[it] }
    // The line keeps its own rectangle and metrics; only its characters change.
    val sliced = line.slice(kept)
    val rest =
      line.copy(
        text = sliced.text,
        charX0 = sliced.charX0,
        charX1 = sliced.charX1,
        charSize = sliced.charSize,
        charBaseline = sliced.charBaseline,
      )
    return (if (rest.text.isBlank()) null else rest) to marks
  }

  /** Whether the raised run `text[start until end]` is a reference mark; see [withoutInlineMarks]. */
  private fun isReferenceMark(
    text: String,
    start: Int,
    end: Int,
  ): Boolean {
    if (end < text.length && text[end].isLetterOrDigit()) return false
    var wordStart = start
    while (wordStart > 0 && text[wordStart - 1].isLetter()) wordStart--
    val word = text.substring(wordStart, start)
    if (word.length < MARK_HOST_MIN_LETTERS || word.lowercase(Locale.ROOT) in exponentHosts) return false
    val run = text.substring(start, end)
    if (run.length == 1 && run[0] in SYMBOL_MARKS) return true
    val digits = run.map { c -> SUPERSCRIPT_DIGITS.indexOf(c).takeIf { it >= 0 } ?: c.digitToIntOrNull() ?: return false }
    if (digits.size > MARK_MAX_VALUE.toString().length) return false
    return digits.fold(0) { value, digit -> value * 10 + digit } in 1..MARK_MAX_VALUE
  }

  /** The characters [indices] of this line with their own edges, sizes and baselines. */
  private fun RawLine.slice(indices: List<Int>): RawLine {
    val sizes = indices.map { charSize[it] }
    return RawLine(
      text = String(CharArray(indices.size) { text[indices[it]] }),
      x0 = indices.minOfOrNull { charX0[it] } ?: x0,
      y0 = y0,
      x1 = indices.maxOfOrNull { charX1[it] } ?: x1,
      y1 = y1,
      fontSize = median(sizes),
      baseline = median(indices.map { charBaseline[it] }),
      charX0 = indices.map { charX0[it] },
      charX1 = indices.map { charX1[it] },
      charSize = sizes,
      charBaseline = indices.map { charBaseline[it] },
    )
  }

  /**
   * Normalized lines of [page]. The paragraph direction is decided once per page, by the majority
   * of strongly directional characters over all its lines, so a line with few right-to-left
   * letters is still ordered as part of a right-to-left page and the reverse. The case of broken
   * Turkish glyphs is learned once per page too, and a line after one that ends in a split word
   * continues that word.
   */
  private fun normalizedEntries(
    page: RawPageLayout,
    bookLanguage: String?,
  ): List<Entry> {
    val rightToLeft = TextNormalizer.isRtl(page.blocks.joinToString(" ") { block -> block.lines.joinToString(" ") { it.text } })
    val texts = page.blocks.flatMap { block -> block.lines.map { it.text } }
    val glyphCases = if (bookLanguage == "tr") TextNormalizer.turkishGlyphCases(texts) else emptyMap()
    return page.blocks.flatMapIndexed { blockIndex, block ->
      block.lines.mapIndexedNotNull { i, raw ->
        val continuesWord = i > 0 && TextNormalizer.endsWithWordHyphen(block.lines[i - 1].text)
        TextNormalizer.normalizeLine(raw, bookLanguage, rightToLeft, glyphCases, continuesWord)?.let { Entry(blockIndex, it) }
      }
    }
  }

  private fun inBand(
    line: RawLine,
    pageHeight: Float,
  ): Boolean {
    val center = line.centerY()
    return center < pageHeight * BAND_FRACTION || center > pageHeight * (1f - BAND_FRACTION)
  }

  /**
   * A band line is furniture when it is a page number alone, or when its number-free form sits at
   * the same height, within one line height, in the band of enough neighbor pages.
   */
  private fun isBandFurniture(
    line: RawLine,
    neighborHeads: List<List<BandHead>>,
    origin: PageOrigin,
  ): Boolean {
    if (pageNumber.matches(line.text)) return true
    if (origin == PageOrigin.OCR && isOcrPageNumber(line.text)) return true
    val key = runningHeadKey(line.text) ?: return false
    val tolerance = line.y1 - line.y0
    val center = line.centerY()
    return neighborHeads.count { heads ->
      heads.any { it.key == key && abs(it.centerY - center) <= tolerance }
    } >= RUNNING_HEAD_MIN_NEIGHBORS
  }

  /**
   * A page number as OCR may read it: a number of up to four digits set between dashes, dots or
   * spaces, where a dash or digit may come out as one of `l I | !` ("— 16 —" read as "—16l") and
   * a dash as one of [OCR_DASHES] ("一161").
   * At least one real digit is needed, so a short word such as "Il" is never taken. Dots count
   * only on both sides (".16.") or beside a dash, so a section or stanza number such as "3." stays.
   */
  private fun isOcrPageNumber(text: String): Boolean {
    val match = ocrPageNumber.matchEntire(text) ?: return false
    val core = match.groups[1] ?: return false
    if (core.value.count(Char::isDigit) !in 1..MAX_PAGE_NUMBER_DIGITS) return false
    val before = text.substring(0, core.range.first)
    val after = text.substring(core.range.last + 1)
    val dashed = (before + after).any { it in "-–—$OCR_DASHES" }
    return dashed || before.any { it in DOTS } == after.any { it in DOTS }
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
   * A reference mark needs all of: a small font, a mark-only text, and a host line of normal size
   * that overlaps it vertically, has a baseline lower by at least a quarter of the median font
   * size, and touches it horizontally (inside the host or at most one median font size away).
   * Small capitals, same-baseline digits and small numbers in another column fail.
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
        host.baseline - line.baseline >= minRaise &&
        maxOf(line.x0 - host.x1, host.x0 - line.x1) <= medianFont
    }
  }

  /**
   * A ruby gloss (furigana) is a reading set in small kana above a word of a body line. It needs
   * all of: only kana, bopomofo, kana repeat or emphasis marks, and a host line below it whose
   * font is at least 1 / [RUBY_SIZE_RATIO] times its own, whose top it touches (its baseline at
   * most [RUBY_MAX_DROP_EM] host font sizes above the host's) and whose width holds its centre.
   * The host is compared, not the page median, because a page dense with glosses may have more
   * gloss lines than body lines. A small line of kanji or Latin letters, or one standing apart
   * from the text, stays body text.
   */
  private fun isRuby(
    line: RawLine,
    entries: List<Entry>,
  ): Boolean {
    if (line.fontSize <= 0f || line.text.isBlank()) return false
    var i = 0
    while (i < line.text.length) {
      val codePoint = line.text.codePointAt(i)
      if (!Character.isWhitespace(codePoint) && !isRubyCharacter(codePoint)) return false
      i += Character.charCount(codePoint)
    }
    val center = line.centerX()
    return entries.any { other ->
      val host = other.line
      val drop = host.baseline - line.baseline
      host !== line &&
        line.fontSize <= RUBY_SIZE_RATIO * host.fontSize &&
        center in host.x0..host.x1 &&
        drop > 0f &&
        drop <= RUBY_MAX_DROP_EM * host.fontSize
    }
  }

  private fun isRubyCharacter(codePoint: Int): Boolean {
    if (codePoint == PROLONGED_SOUND_MARK || codePoint in KANA_REPEAT_MARKS || codePoint in SESAME_DOTS) return true
    return when (UnicodeScripts.of(codePoint)) {
      UnicodeScripts.Script.HIRAGANA, UnicodeScripts.Script.KATAKANA, UnicodeScripts.Script.BOPOMOFO -> true
      else -> false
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

  /**
   * Number-only lines outside the core of their nearest column count as margin numbers only in a
   * run: at least two in one vertical strip (x centers within one median line height) whose values
   * increase down the page, and sparse beside its column. A lone number, such as a year under a
   * poem or a table cell, and a dense run, such as table-of-contents page numbers, stay body.
   */
  private fun marginNumbers(lines: List<RawLine>): Set<RawLine> {
    val columns = columnSpans(lines)
    if (columns.isEmpty()) return emptySet()
    val candidates = lines.filter { marginNumber.matches(it.text) && outsideColumnCore(it, columns) }
    val stripWidth = median(lines.map { it.y1 - it.y0 })
    val result = mutableSetOf<RawLine>()
    for (candidate in candidates) {
      if (candidate in result) continue
      val strip =
        candidates
          .filter { abs(it.centerX() - candidate.centerX()) <= stripWidth }
          .sortedBy { it.centerY() }
      val values = strip.map { it.text.toInt() }
      val increasing = values.zipWithNext().all { (a, b) -> b > a }
      if (strip.size >= MARGIN_RUN_MIN_LINES && increasing && isSparse(strip, lines, columns)) result.addAll(strip)
    }
    return result
  }

  /**
   * Verse and line numbers mark only some rows of their column; table-of-contents and table
   * numbers sit on almost every row. A run is sparse when it has at most one number per three
   * text lines of the adjacent column within the run's vertical range.
   */
  private fun isSparse(
    strip: List<RawLine>,
    lines: List<RawLine>,
    columns: List<ColumnSpan>,
  ): Boolean {
    val column = nearestColumn(strip.first(), columns)
    val top = strip.minOf { it.y0 }
    val bottom = strip.maxOf { it.y1 }
    val textRows =
      lines.count {
        !marginNumber.matches(it.text) &&
          it.centerX() in column.left..column.right &&
          it.centerY() in top..bottom
      }
    return strip.size * MARGIN_RUN_MAX_DENSITY_DIVISOR <= textRows
  }

  private fun nearestColumn(
    line: RawLine,
    columns: List<ColumnSpan>,
  ): ColumnSpan {
    val center = line.centerX()
    return columns.minBy { span ->
      when {
        center < span.left -> span.left - center
        center > span.right -> center - span.right
        else -> 0f
      }
    }
  }

  private fun outsideColumnCore(
    line: RawLine,
    columns: List<ColumnSpan>,
  ): Boolean {
    val column = nearestColumn(line, columns)
    return line.x1 <= column.coreLeft || line.x0 >= column.coreRight
  }

  private fun RawLine.centerX(): Float = (x0 + x1) / 2f

  private fun RawLine.centerY(): Float = (y0 + y1) / 2f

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
