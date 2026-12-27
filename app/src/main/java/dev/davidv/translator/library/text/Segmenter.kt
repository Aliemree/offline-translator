package dev.davidv.translator.library.text

import dev.davidv.translator.library.reader.PdfRect
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs

/** Highlight boxes of one sentence on one page, in PDF points. */
data class PageSpan(
  val pageIndex: Int,
  val rects: List<PdfRect>,
)

/** Where one character of a [Segment] comes from: `lines[line].text[char]` of page [pageIndex]. */
data class CharSource(
  val pageIndex: Int,
  val line: Int,
  val char: Int,
)

/**
 * One sentence of body text. [id] is `p{pageIndex}:s{index}`, where [pageIndex] is the page the
 * sentence starts on and [index] its position among the sentences that start on that page.
 * [paragraphIndex] orders paragraphs within one [Segmenter.paneSegments] result. [sources], when
 * asked for, holds one entry per UTF-16 unit of [text]; a space inserted where two lines join has
 * no source and is null.
 */
data class Segment(
  val id: String,
  val pageIndex: Int,
  val index: Int,
  val text: String,
  val paragraphIndex: Int,
  val pageSpans: List<PageSpan>,
  val sources: List<CharSource?>? = null,
)

/**
 * Splits body text into paragraphs and sentences with stable ids and per-page highlight boxes.
 *
 * Sentence boundaries come from [BreakIterator] and are then only removed, never added, by
 * conservative rules: a boundary survives only after terminal punctuation followed by whitespace
 * (or after a full-width terminal), and it is dropped after abbreviations, initials, ordinals and
 * before a lowercase letter. Boundaries are added in one case only: in an Ottoman (`ota`) book a
 * sentence longer than [OTTOMAN_MAX_WORDS] words is cut (see [ottomanPieces]), since its print
 * often has no full stops.
 * A sentence covers at most two pages, so the ids of a page depend only on that page and the two
 * pages before it.
 */
object Segmenter {
  /** Characters that end a sentence. */
  private const val SENTENCE_TERMINALS = ".!?…‼⁇⁈⁉。！？｡．؟۔।॥։።"

  /** Full-width terminals that end a sentence without a following space. */
  private const val SPACELESS_TERMINALS = "。！？｡．"

  /** Characters that end a block that does not continue into the next one. */
  private const val BLOCK_TERMINALS = "$SENTENCE_TERMINALS:"

  /** Closing quotes and brackets that belong to the sentence they follow. */
  private const val CLOSERS = "\"'»)]}”’›」』）》〉】〕"

  /**
   * Closers that only ever close, so one that follows a terminal after a space still belongs to
   * the sentence before it. Straight quotes and „“ ” are left out: they open as well in some languages.
   */
  private const val SPACED_CLOSERS = ")]}」』）》〉】〕"
  private const val CORNER_OPENERS = "「『"
  private const val CORNER_CLOSERS = "」』"

  /** Longest stretch after a sentence end inside a corner-bracket quote that still keeps the quote one segment. */
  private const val MAX_QUOTE_CHARS = 200

  /** Japanese particles that carry a quoted sentence on into the sentence around it (「…。」って). */
  private val japaneseQuoteParticles = listOf("って", "とか", "など", "なんて")

  /**
   * Kana after と that make it the start of a word which opens a new sentence (ところが, ともかく,
   * とうとう, とにかく, とても, ときどき, とりあえず) rather than the quotative particle of
   * 「…」と言った or 「…」と女將は言つた.
   */
  private const val QUOTATIVE_TO = "と"
  private const val NOT_QUOTATIVE_AFTER_TO = "こもうにてきり"

  /** Greek question marks: the semicolon and its own code point, which ends a question in Greek. */
  private const val GREEK_QUESTION_MARKS = ";\u037E"
  private val greekQuestion = Regex("[$GREEK_QUESTION_MARKS](?=\\s)")

  /** Opening quotes, brackets and dashes that may precede the first word of a sentence. */
  private const val OPENERS = "\"'«([{“‘‹¿¡「『（《〈【〔-–—"

  /** En and em dashes, which join words without a space in printed books. */
  private const val WORD_JOINING_DASHES = "–—"

  private val trAbbreviations =
    setOf(
      "Dr.", "Prof.", "Doç.", "Yrd.", "Av.", "Alb.", "Müh.", "vb.", "vs.", "bkz.", "Bkz.", "s.", "sf.",
      "Hz.", "No.", "M.Ö.", "M.S.", "T.C.",
    )

  private val enAbbreviations =
    setOf(
      "Mr.", "Mrs.", "Ms.", "Dr.", "Prof.", "St.", "Jr.", "Sr.", "e.g.", "i.e.", "etc.", "vs.", "cf.",
      "Fig.", "Vol.", "No.", "p.", "pp.",
    )

  private val deAbbreviations = setOf("Nr.", "bzw.", "ca.", "z.B.", "usw.", "S.")

  private val frAbbreviations = setOf("M.", "MM.", "Mme.", "Mlle.", "p.", "etc.")

  private val esAbbreviations = setOf("Sr.", "Sra.", "Srta.", "D.", "Dña.", "Ud.", "Uds.", "pág.")

  private val itAbbreviations = setOf("Sig.", "Sigg.", "Sig.ra", "Dott.", "Prof.ssa", "pag.")

  private val ptAbbreviations = setOf("Sr.", "Sra.", "Srs.", "D.", "Exmo.", "Exma.", "pág.")

  private val nlAbbreviations = setOf("dhr.", "mevr.", "mej.", "jhr.", "mr.", "blz.", "bijv.")

  private val plAbbreviations = setOf("ks.", "św.", "ul.", "tzw.", "np.", "itd.")

  private val ruAbbreviations = setOf("т.е.", "т.д.", "т.п.", "ул.", "стр.", "см.")

  /** Greek: κ. (κύριος, Mr.) and κα. (κυρία, Mrs.) are lowercase, so the initial rule misses them. */
  private val elAbbreviations = setOf("κ.", "κα.", "κκ.", "π.χ.", "δηλ.", "αρ.", "σελ.")

  /**
   * Abbreviations per language; every language also uses the English list for citations. A token
   * matches as written or with its first letter lowered (a sentence-initial "Bkz."). A token in
   * capitals ("MR." in "SEARCH FOR MR. HYDE") also matches in lowercase; a lowercase word is never
   * matched against a capitalized abbreviation, so "a fig." or "du vol." still end a sentence.
   * Abbreviations that are also common words or that often end a sentence ("им.", the year marks
   * "г." and "r.") are left out: when in doubt the sentence ends.
   */
  private val abbreviationsByLanguage =
    mapOf(
      "tr" to trAbbreviations + enAbbreviations,
      "de" to deAbbreviations + enAbbreviations,
      "fr" to frAbbreviations + enAbbreviations,
      "es" to esAbbreviations + enAbbreviations,
      "it" to itAbbreviations + enAbbreviations,
      "pt" to ptAbbreviations + enAbbreviations,
      "nl" to nlAbbreviations + enAbbreviations,
      "pl" to plAbbreviations + enAbbreviations,
      "ru" to ruAbbreviations + enAbbreviations,
      "el" to elAbbreviations + enAbbreviations,
    )

  /** [abbreviationsByLanguage] in lowercase, for tokens written in capitals. */
  private val lowercaseAbbreviationsByLanguage =
    abbreviationsByLanguage.mapValues { (language, list) -> list.mapTo(HashSet()) { it.lowercase(Locale.forLanguageTag(language)) } }

  private val lowercaseEnAbbreviations = enAbbreviations.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

  /** Languages whose OCR may read a sentence-initial "İ" as "i". */
  private val dottedCapitalILanguages = setOf("tr", "az")

  /** Languages that mark ordinals with a period after the number ("1. Dünya", "XIX. yüzyıl"). */
  private val ordinalPeriodLanguages =
    setOf(
      "tr", "de", "da", "nb", "nn", "no", "fi", "is", "fo", "et", "lv", "lt", "cs", "sk", "sl", "hr",
      "sr", "bs", "hu", "pl",
    )

  private const val GREEK = "el"

  private val digitsOnly = Regex("^\\d+$")
  private val dottedInitials = Regex("^(\\p{L}\\.){2,}$")
  private val romanNumeral = Regex("^(?=[IVXLCDM])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")
  private val ocrDottedI = Regex("[.!?]\\si")
  private val numberedContinuation = Regex("^\\d+(,|\\s?\\))")

  /** Characters after which a line goes on into the next one and so is never a heading. */
  private const val NON_HEADING_ENDINGS = "$BLOCK_TERMINALS,;-‐‑"

  /** Language whose run-on sentences are cut (see [ottomanPieces]). */
  private const val OTTOMAN = "ota"

  /** Opening guillemet: Ottoman print sets it at the start of every line of verse or quotation. */
  private const val GUILLEMET = '«'

  /** Lines that must open as verse before a paragraph is set one line per piece. */
  private const val MIN_VERSE_LINES = 2

  /** Quotes and dashes that open a line of Ottoman verse or dialogue after a line ending in punctuation. */
  private const val VERSE_OPENERS = "\"“-–—"

  /** Punctuation that ends a line of Ottoman verse or dialogue. */
  private const val VERSE_LINE_ENDS = ".!?…:؟،؛;,»\"”"

  /** Most words of one Ottoman sentence. */
  private const val OTTOMAN_MAX_WORDS = 40

  /** Font size, as a multiple of the page median, from which a line is set in larger type. */
  private const val HEADING_SIZE_RATIO = 1.15f

  /** Fewest uppercase letters of a capitalized heading, so "AB" or "I" alone do not count. */
  private const val HEADING_MIN_CAPITALS = 3

  /** Largest difference of the side margins of a centered line, as a share of its width. */
  private const val CENTERED_MARGIN_SHARE = 0.1f

  /** A centered line is narrower than this share of its column, so a full body line never is. */
  private const val CENTERED_MAX_WIDTH_SHARE = 0.7f

  /** Baseline distance, in median line pitches, from which two lines are set apart by a gap. */
  private const val GAP_PITCHES = 1.5f

  /** Most rows one heading may wrap onto. */
  private const val MAX_HEADING_ROWS = 3

  /** Largest size difference, as a share of the first row's size, of the rows of one heading. */
  private const val SAME_SIZE_SHARE = 0.05f

  /** Baseline distance, in font sizes, below which two lines of one block lie on one row. */
  private const val SAME_ROW_EM = 0.5f

  /** Line pitch, in font sizes, assumed on a page without two lines of one block. */
  private const val DEFAULT_PITCH_EM = 1.2f

  /**
   * Font size ratio below which two blocks are set in different type (a caption or a footnote
   * beside body text) and never continue into each other.
   */
  private const val OTHER_SIZE_RATIO = 0.8f

  /**
   * Largest distance of a line's end from the end side of its page's text, as a share of the
   * text width, for the line to count as running on: a wrapped line reaches about to the margin
   * (ragged right-to-left lines stop up to a tenth short), a heading or a title line does not.
   */
  private const val LINE_END_SHARE = 0.25f

  /** First-line indent of a paragraph, in median font sizes. */
  private const val MIN_INDENT_EM = 0.8f

  /**
   * Consecutive body lines of one page that form one block. A [heading] block holds one heading,
   * which never shares a paragraph with the lines around it.
   */
  private data class Block(
    val slot: Int,
    val lines: List<TextLine>,
    val firstLine: Int,
    val heading: Boolean = false,
  )

  /** Paragraph text with the source position of every character; inserted spaces map to -1. */
  private class Paragraph(
    val index: Int,
  ) {
    val text = StringBuilder()
    val slot = ArrayList<Int>()
    val line = ArrayList<Int>()
    val char = ArrayList<Int>()
    var continuesContext = false

    fun append(
      c: Char,
      slotIndex: Int,
      lineIndex: Int,
      charIndex: Int,
    ) {
      text.append(c)
      slot.add(slotIndex)
      line.add(lineIndex)
      char.add(charIndex)
    }
  }

  private class Sentence(
    val paragraph: Paragraph,
    val start: Int,
    val end: Int,
  ) {
    val startSlot: Int get() = paragraph.slot[start]

    /** The opening sentence of a paragraph that began on the unseen page before the window. */
    val isLeadingFragment: Boolean
      get() = paragraph.continuesContext && (0 until start).all { paragraph.text[it].isWhitespace() }
  }

  /**
   * Returns the sentences that have a box on [pageIndex], in reading order. [window] holds the
   * consecutive pages from `max(0, pageIndex - 2)` to `pageIndex + 1` (the last one may be missing
   * at the end of the book). Two pages before [pageIndex] are needed because a sentence that
   * crosses into [pageIndex] is counted on the page before it, and that page's count depends on
   * whether its own first block continues the page before it. [keepSources] fills
   * [Segment.sources]; text, ids and boxes are the same either way.
   */
  fun paneSegments(
    window: List<PageText>,
    pageIndex: Int,
    locale: Locale,
    keepSources: Boolean = false,
  ): List<Segment> {
    val pages = window.sortedBy { it.pageIndex }
    require(pages.isNotEmpty() && pages.first().pageIndex == maxOf(0, pageIndex - 2)) {
      "window must start at page ${maxOf(0, pageIndex - 2)}"
    }
    require(pages.zipWithNext().all { (a, b) -> b.pageIndex == a.pageIndex + 1 }) { "window pages must be consecutive" }
    if (pages.none { it.pageIndex == pageIndex }) return emptyList()
    return segment(pages, locale, keepSources).filter { segment -> segment.pageSpans.any { it.pageIndex == pageIndex } }
  }

  /** Every sentence of a whole book given as consecutive pages from page 0, in reading order. */
  internal fun bookSegments(
    pages: List<PageText>,
    locale: Locale,
  ): List<Segment> {
    require(pages.isEmpty() || pages.first().pageIndex == 0) { "book must start at page 0" }
    require(pages.zipWithNext().all { (a, b) -> b.pageIndex == a.pageIndex + 1 }) { "book pages must be consecutive" }
    return segment(pages, locale)
  }

  /**
   * Numbered sentences of consecutive [pages]; a first page after page 0 is context only. Run-on
   * Ottoman sentences are cut only after the pages with a sentence start are known, so a cut never
   * lets a sentence run over more than two pages.
   */
  private fun segment(
    pages: List<PageText>,
    locale: Locale,
    keepSources: Boolean = false,
  ): List<Segment> {
    val blocks = blocksOf(pages)
    // A sentence covers at most two pages: a page with no sentence start of its own does not
    // continue into the next page. Whether a page has a start depends on that page alone.
    val uncut = sentencesOf(pages, blocks, BooleanArray(pages.size), locale)
    val hasStart = pagesWithStart(uncut, pages)
    val sentences = sentencesOf(pages, blocks, BooleanArray(pages.size) { !hasStart[it] }, locale)

    val counters = IntArray(pages.size)
    val result = mutableListOf<Segment>()
    val pieces =
      sentences.filterNot { it.isLeadingFragment }.let { kept ->
        if (locale.language == OTTOMAN) kept.flatMap { ottomanPieces(it) } else kept
      }
    for (sentence in pieces) {
      val slot = sentence.startSlot
      val index = counters[slot]++
      val spans = spansOf(sentence, pages)
      val startPage = pages[slot].pageIndex
      result.add(
        Segment(
          id = "p$startPage:s$index",
          pageIndex = startPage,
          index = index,
          text = sentence.paragraph.text.substring(sentence.start, sentence.end),
          paragraphIndex = sentence.paragraph.index,
          pageSpans = spans,
          sources = if (keepSources) sourcesOf(sentence, pages) else null,
        ),
      )
    }
    return result
  }

  private fun sourcesOf(
    sentence: Sentence,
    pages: List<PageText>,
  ): List<CharSource?> {
    val p = sentence.paragraph
    return (sentence.start until sentence.end).map { i ->
      if (p.slot[i] < 0) null else CharSource(pages[p.slot[i]].pageIndex, p.line[i], p.char[i])
    }
  }

  /**
   * Cuts an Ottoman sentence of more than [OTTOMAN_MAX_WORDS] words into pieces of at most that
   * many words: Ottoman print often has no punctuation for a whole page, and translation and
   * speech need sentences of bounded length. Each piece ends at the last line end that keeps it
   * within the limit, or after its [OTTOMAN_MAX_WORDS]th word when no line end is in reach. Only
   * boundaries are added; the cut depends on the sentence alone, so ids stay stable.
   */
  private fun ottomanPieces(sentence: Sentence): List<Sentence> {
    val p = sentence.paragraph
    val text = p.text
    // Start offsets of the words of the sentence, and whether each one opens a new source line.
    val starts = mutableListOf<Int>()
    val opensLine = mutableListOf<Boolean>()
    var lastSource = -1
    for (i in sentence.start until sentence.end) {
      if (text[i].isWhitespace()) continue
      if (i == sentence.start || text[i - 1].isWhitespace()) {
        starts.add(i)
        opensLine.add(lastSource >= 0 && (p.slot[i] != p.slot[lastSource] || p.line[i] != p.line[lastSource]))
      }
      lastSource = i
    }
    if (starts.size <= OTTOMAN_MAX_WORDS) return listOf(sentence)
    val pieces = mutableListOf<Sentence>()
    var first = 0
    while (starts.size - first > OTTOMAN_MAX_WORDS) {
      val limit = first + OTTOMAN_MAX_WORDS
      val next = (limit downTo first + 1).firstOrNull { opensLine[it] } ?: limit
      trimmed(p, starts[first], starts[next])?.let { pieces.add(it) }
      first = next
    }
    trimmed(p, starts[first], sentence.end)?.let { pieces.add(it) }
    return pieces
  }

  /**
   * Sentences of consecutive [pages] in reading order. No paragraph continues from a page whose
   * [cutAfter] flag is set into the next page.
   */
  private fun sentencesOf(
    pages: List<PageText>,
    blocks: List<Block>,
    cutAfter: BooleanArray,
    locale: Locale,
  ): List<Sentence> {
    val paragraphs = paragraphsOf(pages, blocks, cutAfter)
    // The page before the window is unseen, so the first window page is taken to continue it when
    // its first block starts like a continuation. Only the ids of that first page depend on this
    // guess, and they are never served, because its sentences end on it or on the next page.
    val head = paragraphs.firstOrNull()
    if (head != null && pages.first().pageIndex > 0 && head.second.first().slot == 0) {
      head.first.continuesContext = mayContinue(head.second.first().lines.first().text)
    }
    return paragraphs.flatMap { (paragraph, _) -> sentencesOf(paragraph, locale, pages) }
  }

  /**
   * Consecutive body lines with the same block index form one block, except that a heading (see
   * [headingRows]) is a block of its own: extractors often put a heading in the block of the
   * paragraph below it.
   */
  private fun blocksOf(pages: List<PageText>): List<Block> {
    val blocks = mutableListOf<Block>()
    pages.forEachIndexed { slot, page ->
      val heading = headingRows(page.lines)
      var start = 0
      while (start < page.lines.size) {
        var end = start + 1
        if (heading[start] >= 0) {
          while (end < page.lines.size && heading[end] == heading[start]) end++
        } else {
          while (end < page.lines.size && page.lines[end].blockIndex == page.lines[start].blockIndex && heading[end] < 0) end++
        }
        blocks.add(Block(slot, page.lines.subList(start, end), start, heading[start] >= 0))
        start = end
      }
    }
    return blocks
  }

  /**
   * Lines [first] to [last] of one block that share a baseline: an extractor may report the words
   * of one visual line as separate lines. [text] joins them with spaces; [fontSize] is the
   * smallest size among them, so a row counts as larger type only when all of it is.
   */
  private class Row(
    val first: Int,
    val last: Int,
    val text: String,
    val left: Float,
    val right: Float,
    val fontSize: Float,
    val baseline: Float,
  )

  /**
   * For every line of a page, the index of the first row of the heading it belongs to, or -1. A
   * heading has no punctuation that carries the text on and does not start like a continuation;
   * it opens a new part of the page (it starts its block, follows terminal punctuation or follows
   * a gap); and it is set apart from body text: it is in capitals (see [isCapitalized]), set in
   * larger type, or centered in its column. A heading in capitals or larger type may wrap onto up
   * to [MAX_HEADING_ROWS] rows of the same style and size; in large type also across blocks. The
   * row after the heading must then start a new paragraph by a gap or an indent and must not
   * start like a continuation, unless it is in clearly smaller type below a large title. Every
   * condition is needed, so a capitalized word or a short last line inside a paragraph never ends
   * it; when in doubt the lines stay joined.
   */
  private fun headingRows(lines: List<TextLine>): IntArray {
    val heading = IntArray(lines.size) { -1 }
    if (lines.size < 2) return heading
    val font = median(lines.map { it.fontSize })
    if (font <= 0f) return heading
    val pitches =
      (1 until lines.size)
        .filter { lines[it].blockIndex == lines[it - 1].blockIndex }
        .map { lines[it].baseline - lines[it - 1].baseline }
        .filter { it >= SAME_ROW_EM * font }
    val pitch = if (pitches.isEmpty()) DEFAULT_PITCH_EM * font else median(pitches)
    val gap = GAP_PITCHES * pitch
    val rows = rowsOf(lines, SAME_ROW_EM * font)
    val page = lines.minOf { it.rect.left } to lines.maxOf { it.rect.right }
    // The column of a row is spanned by the other lines of its block, or by the page when the
    // block holds nothing else.
    val blockLines = lines.indices.groupBy { lines[it].blockIndex }
    val column = { row: Row ->
      val others = blockLines.getValue(lines[row.first].blockIndex).filter { it !in row.first..row.last }
      if (others.isEmpty()) page else others.minOf { lines[it].rect.left } to others.maxOf { lines[it].rect.right }
    }
    val rightToLeft = TextNormalizer.isRtl(lines.joinToString(" ") { it.text })
    val sameBlock = { above: Row, below: Row -> lines[above.last].blockIndex == lines[below.first].blockIndex }
    val styled = { row: Row -> isCapitalized(row.text) || row.fontSize >= HEADING_SIZE_RATIO * font }
    val large = { row: Row -> row.fontSize >= HEADING_SIZE_RATIO * font }
    // Rows of large type sit further apart than body lines; their own size sets their gap.
    val wrapGap = { row: Row -> if (large(row)) maxOf(gap, GAP_PITCHES * DEFAULT_PITCH_EM * row.fontSize) else gap }
    // True when [row] is followed by [next] without anything that carries the text on.
    val ends = { row: Row, next: Row ->
      !endsWithTerminal(row.text, NON_HEADING_ENDINGS) &&
        !startsAsContinuation(next.text) &&
        TextNormalizer.joinKind(row.text, next.text).let { it == LineJoin.SPACE || it == LineJoin.NONE }
    }
    var r = 0
    while (r < rows.lastIndex) {
      val row = rows[r]
      val previous = rows.getOrNull(r - 1)
      val opens =
        previous == null ||
          !sameBlock(previous, row) ||
          endsWithTerminal(previous.text, BLOCK_TERMINALS) ||
          row.baseline - previous.baseline >= gap
      // A row without letters or digits (an ornament such as "* * *", a rule) is never a heading.
      val setApart = row.text.any { it.isLetterOrDigit() } && (styled(row) || isCentered(row, column(row)))
      if (!opens || startsAsContinuation(row.text) || !setApart) {
        r++
        continue
      }
      // A heading in capitals or larger type may wrap onto rows of the same style and size. A
      // title in large type may do so across blocks: extractors often give each of its rows a
      // block of its own.
      var end = r
      while (
        styled(row) &&
        end - r + 1 < MAX_HEADING_ROWS &&
        end + 2 <= rows.lastIndex &&
        (sameBlock(rows[end], rows[end + 1]) || (large(row) && large(rows[end + 1]))) &&
        rows[end + 1].baseline - rows[end].baseline < wrapGap(row) &&
        styled(rows[end + 1]) &&
        abs(rows[end + 1].fontSize - row.fontSize) <= SAME_SIZE_SHARE * row.fontSize &&
        ends(rows[end], rows[end + 1])
      ) {
        end++
      }
      val last = rows[end]
      val next = rows[end + 1]
      val nextColumn = column(next)
      val indent = if (rightToLeft) nextColumn.second - next.right else next.left - nextColumn.first
      val indented = indent >= MIN_INDENT_EM * font && !isCentered(next, nextColumn)
      // Clearly smaller type below a title in large type starts something else (a byline, the
      // body text), even when it starts in lowercase ("by ..."). The smaller row must lie wholly
      // below the title, so a large first letter beside the opening lines is never a title.
      val smallerBelow =
        large(row) &&
          next.fontSize < OTHER_SIZE_RATIO * last.fontSize &&
          next.baseline - next.fontSize >= last.baseline &&
          !endsWithTerminal(last.text, NON_HEADING_ENDINGS)
      if (!smallerBelow && (!ends(last, next) || (next.baseline - last.baseline < gap && !indented))) {
        r++
        continue
      }
      for (i in row.first..last.last) heading[i] = r
      r = end + 1
    }
    return heading
  }

  /** Groups consecutive lines of one block whose baselines differ by less than [sameRow]. */
  private fun rowsOf(
    lines: List<TextLine>,
    sameRow: Float,
  ): List<Row> {
    val rows = mutableListOf<Row>()
    var first = 0
    while (first < lines.size) {
      var last = first
      while (
        last + 1 < lines.size &&
        lines[last + 1].blockIndex == lines[first].blockIndex &&
        abs(lines[last + 1].baseline - lines[first].baseline) < sameRow
      ) {
        last++
      }
      val members = lines.subList(first, last + 1)
      rows.add(
        Row(
          first = first,
          last = last,
          text = members.joinToString(" ") { it.text.trim() },
          left = members.minOf { it.rect.left },
          right = members.maxOf { it.rect.right },
          fontSize = members.minOf { it.fontSize },
          baseline = members.first().baseline,
        ),
      )
      first = last + 1
    }
    return rows
  }

  /**
   * True when every cased letter of [text] is a capital, there are at least
   * [HEADING_MIN_CAPITALS] of them, and letters make up at least half of the visible characters,
   * so a list of references such as "(#6D, #6K)" is not taken for a heading.
   */
  private fun isCapitalized(text: String): Boolean {
    var capitals = 0
    var letters = 0
    var visible = 0
    var i = 0
    while (i < text.length) {
      val codePoint = text.codePointAt(i)
      if (Character.isLowerCase(codePoint)) return false
      if (Character.isUpperCase(codePoint)) capitals++
      if (Character.isLetter(codePoint)) letters++
      if (!Character.isWhitespace(codePoint)) visible++
      i += Character.charCount(codePoint)
    }
    return capitals >= HEADING_MIN_CAPITALS && 2 * letters >= visible
  }

  /** True when [row] is clearly narrower than its column and its side margins are about equal. */
  private fun isCentered(
    row: Row,
    column: Pair<Float, Float>,
  ): Boolean {
    val width = row.right - row.left
    val columnWidth = column.second - column.first
    if (width <= 0f || width >= CENTERED_MAX_WIDTH_SHARE * columnWidth) return false
    val leftMargin = row.left - column.first
    val rightMargin = column.second - row.right
    return abs(leftMargin - rightMargin) <= CENTERED_MARGIN_SHARE * width
  }

  /** Groups blocks into paragraphs and builds each paragraph's text and character map. */
  private fun paragraphsOf(
    pages: List<PageText>,
    blocks: List<Block>,
    cutAfter: BooleanArray,
  ): List<Pair<Paragraph, List<Block>>> {
    val groups = mutableListOf<MutableList<Block>>()
    for (block in blocks) {
      val group = groups.lastOrNull()
      val previous = group?.last()
      val joins =
        previous != null && (previous.slot == block.slot || !cutAfter[previous.slot]) && continues(previous, tailOf(group), block, pages)
      if (joins) groups.last().add(block) else groups.add(mutableListOf(block))
    }
    return groups.mapIndexed { index, members ->
      val paragraph = Paragraph(index)
      val lines = members.flatMap { block -> block.lines.indices.map { Triple(block.slot, block.firstLine + it, block.lines[it]) } }
      lines.forEachIndexed { i, (slot, lineIndex, line) ->
        val join = lines.getOrNull(i + 1)?.let { TextNormalizer.joinKind(line.text, it.third.text) }
        val first = line.text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val end = line.text.trimEnd().length - if (join == LineJoin.DROP_HYPHEN) 1 else 0
        for (c in first until end) paragraph.append(line.text[c], slot, lineIndex, c)
        if (join == LineJoin.SPACE) paragraph.append(' ', -1, -1, -1)
      }
      paragraph to members
    }
  }

  /**
   * The text that ends a paragraph group: its last line, together with the lines before it when
   * the last ones hold only closers (a 」 wrapped onto a line of its own).
   */
  private fun tailOf(group: List<Block>): String {
    val lines = group.flatMap { it.lines }
    var i = lines.lastIndex
    var tail = lines[i].text
    while (i > 0 && tail.all { it in CLOSERS || it.isWhitespace() }) {
      i--
      tail = lines[i].text + tail
    }
    return tail
  }

  /**
   * A block continues into the next one, on the same page or on the following page, when neither
   * is a heading, it lacks terminal punctuation ([previousEnd] is the text that ends its paragraph
   * group) and the next block starts with a lowercase letter, "N," or "N)". A next block that
   * starts with a closing bracket (a 」 wrapped onto a line of its own) always continues. On a
   * text page, two blocks of letters set in clearly different type sizes never continue; OCR box
   * heights vary too much from line to line to show type size.
   *
   * Scripts without letter case (Arabic, Hebrew, Persian, Chinese, Japanese and the like) cannot
   * show a continuation by case, and extractors often give every line or two of their paragraphs
   * a block of its own; such a next block continues only when it starts with a caseless letter,
   * is set in the same type size (not checked on OCR pages, whose box heights vary with the
   * letters of each line), is not indented on its start side, the block before it ends with
   * a line that reaches the end side of the text as a wrapped line does (see [LINE_END_SHARE]) and,
   * on the same page, follows that block without a gap of a blank line. A heading, a note in
   * smaller type or a title line thus stays apart from the body text after it.
   */
  private fun continues(
    previous: Block,
    previousEnd: String,
    next: Block,
    pages: List<PageText>,
  ): Boolean {
    if (previous.slot != next.slot) {
      if (next.slot != previous.slot + 1 || pages[next.slot].pageIndex != pages[previous.slot].pageIndex + 1) return false
      if (next.firstLine != 0 || previous.firstLine + previous.lines.size != pages[previous.slot].lines.size) return false
    }
    if (previous.heading || next.heading) return false
    val first = next.lines.first()
    val last = previous.lines.last()
    if (startsWithSpacedCloser(first.text)) return true
    if (endsWithTerminal(previousEnd, BLOCK_TERMINALS)) return false
    val ocr = pages[previous.slot].origin == PageOrigin.OCR || pages[next.slot].origin == PageOrigin.OCR
    val sizes = minOf(last.fontSize, first.fontSize) to maxOf(last.fontSize, first.fontSize)
    val lettered = last.text.any { it.isLetter() } && first.text.any { it.isLetter() }
    if (!ocr && lettered && sizes.first < OTHER_SIZE_RATIO * sizes.second) return false
    if (startsAsContinuation(first.text)) return true
    if (!startsCaseless(first.text) || isIndented(first, pages[next.slot].lines)) return false
    if (!ocr && sizes.second - sizes.first > SAME_SIZE_SHARE * sizes.second) return false
    if (!reachesLineEnd(last, pages[previous.slot].lines)) return false
    if (previous.slot != next.slot) return true
    return first.baseline > last.baseline && first.baseline - last.baseline < GAP_PITCHES * linePitch(pages[next.slot].lines)
  }

  private fun startsWithSpacedCloser(text: String): Boolean = text.trimStart().firstOrNull()?.let { it in SPACED_CLOSERS } == true

  /**
   * True when [line] ends within [LINE_END_SHARE] of the text width from the end side of the body
   * text of its page: the left edge on a right-to-left page, the right edge otherwise.
   */
  private fun reachesLineEnd(
    line: TextLine,
    lines: List<TextLine>,
  ): Boolean {
    val left = lines.minOf { it.rect.left }
    val right = lines.maxOf { it.rect.right }
    val rest = if (TextNormalizer.isRtl(line.text)) line.rect.left - left else right - line.rect.right
    return rest <= LINE_END_SHARE * (right - left)
  }

  /**
   * True when [text] may continue a sentence from the page before: it starts with a lowercase
   * letter, "N," or "N)", or with a letter of a script without case, which shows no sentence start.
   */
  private fun mayContinue(text: String): Boolean = startsAsContinuation(text) || startsCaseless(text)

  private fun startsAsContinuation(text: String): Boolean {
    val trimmed = text.trimStart()
    if (trimmed.isEmpty()) return false
    return Character.isLowerCase(trimmed.codePointAt(0)) || numberedContinuation.containsMatchIn(trimmed)
  }

  /** True when the first letter of [text], after opening quotes and dashes, has no letter case. */
  private fun startsCaseless(text: String): Boolean {
    var i = 0
    while (i < text.length && (text[i].isWhitespace() || text[i] in OPENERS)) i++
    if (i >= text.length) return false
    val codePoint = text.codePointAt(i)
    return Character.isLetter(codePoint) &&
      !Character.isUpperCase(codePoint) &&
      !Character.isLowerCase(codePoint) &&
      !Character.isTitleCase(codePoint)
  }

  /**
   * True when [line] starts at least [MIN_INDENT_EM] font sizes in from the start side of the
   * body text of its page: the right edge on a right-to-left page, the left edge otherwise.
   */
  private fun isIndented(
    line: TextLine,
    lines: List<TextLine>,
  ): Boolean {
    val rightToLeft = TextNormalizer.isRtl(line.text)
    val indent = if (rightToLeft) lines.maxOf { it.rect.right } - line.rect.right else line.rect.left - lines.minOf { it.rect.left }
    return indent >= MIN_INDENT_EM * line.fontSize
  }

  /**
   * Typical baseline distance of consecutive lines of a page: the median of the distances of at
   * least [SAME_ROW_EM] font sizes, or [DEFAULT_PITCH_EM] font sizes when there are none.
   */
  private fun linePitch(lines: List<TextLine>): Float {
    val font = median(lines.map { it.fontSize })
    val pitches = (1 until lines.size).map { lines[it].baseline - lines[it - 1].baseline }.filter { it >= SAME_ROW_EM * font }
    return if (pitches.isEmpty()) DEFAULT_PITCH_EM * font else median(pitches)
  }

  private fun endsWithTerminal(
    text: String,
    terminals: String,
  ): Boolean {
    // A closer may be set apart from the terminal by a space ("。 」").
    val core = text.trimEnd().trimEnd { it in CLOSERS || it.isWhitespace() }
    return core.isNotEmpty() && core.last() in terminals
  }

  /** Sentence ranges of one paragraph, trimmed of surrounding whitespace. */
  private fun sentencesOf(
    paragraph: Paragraph,
    locale: Locale,
    pages: List<PageText>,
  ): List<Sentence> {
    val text = paragraph.text.toString()
    val iterator = BreakIterator.getSentenceInstance(locale)
    iterator.setText(text)
    val candidates = sortedSetOf<Int>()
    var boundary = iterator.next()
    while (boundary != BreakIterator.DONE && boundary < text.length) {
      candidates.add(boundary)
      boundary = iterator.next()
    }
    val ocr = { i: Int -> paragraph.slot[i] >= 0 && pages[paragraph.slot[i]].origin == PageOrigin.OCR }
    // BreakIterator never proposes a boundary before a lowercase word, so OCR "i" starts are
    // offered here and pass through the same checks.
    if (locale.language in dottedCapitalILanguages) {
      ocrDottedI.findAll(text).forEach { candidates.add(it.range.last) }
    }
    if (locale.language == GREEK) {
      greekQuestion.findAll(text).forEach { candidates.add(it.range.last + 1) }
    }
    val cuts = mutableListOf(0)
    for (candidate in candidates) {
      keptBoundary(text, candidate, locale, ocr)?.let { if (it > cuts.last() && it < text.length) cuts.add(it) }
    }
    cuts.add(text.length)
    val all = if (locale.language == OTTOMAN) verseCuts(paragraph) ?: cuts else cuts
    return all.zipWithNext().mapNotNull { (from, to) -> trimmed(paragraph, from, to) }
  }

  /**
   * The cuts of an Ottoman [paragraph] set as verse or dialogue, one line per piece, or null for
   * prose. A line opens a line of verse when it starts with a guillemet, or with a quote or dash
   * ([VERSE_OPENERS]) after a line that ended in punctuation ([VERSE_LINE_ENDS]); Ottoman print
   * sets each line of a poem or of a quoted speech so. With two such lines the paragraph is verse:
   * every line is a piece of its own, because full stops inside a line would cut it in the middle
   * and a line without one would run into the next.
   */
  private fun verseCuts(paragraph: Paragraph): List<Int>? {
    val text = paragraph.text
    val lineStarts = mutableListOf<Int>()
    var verseLines = 0
    var lastSource = -1
    for (i in text.indices) {
      if (paragraph.slot[i] < 0) continue
      val newLine =
        lastSource >= 0 && (paragraph.line[i] != paragraph.line[lastSource] || paragraph.slot[i] != paragraph.slot[lastSource])
      if (newLine) {
        lineStarts.add(i)
        val before = text.substring(0, i).trimEnd()
        val after = text.substring(i).trimStart()
        val opener = after.firstOrNull()
        if (opener == GUILLEMET || (opener != null && opener in VERSE_OPENERS && before.lastOrNull()?.let { it in VERSE_LINE_ENDS } == true)) {
          verseLines++
        }
      }
      lastSource = i
    }
    if (verseLines < MIN_VERSE_LINES) return null
    return listOf(0) + lineStarts + text.length
  }

  /**
   * Moves a candidate boundary past closers that touch the terminal and past whitespace, then
   * returns it if it is a real sentence end, or null when the sentence goes on.
   */
  private fun keptBoundary(
    text: String,
    candidate: Int,
    locale: Locale,
    isOcr: (Int) -> Boolean,
  ): Int? {
    var end = candidate
    while (end > 0 && text[end - 1].isWhitespace()) end--
    while (end < text.length && text[end] in CLOSERS) end++
    var next = end
    while (next < text.length && text[next].isWhitespace()) next++
    val core = text.substring(0, end).trimEnd { it in CLOSERS }
    if (core.isEmpty()) return null
    val greekQuestionMark = locale.language == GREEK && core.last() in GREEK_QUESTION_MARKS
    if (core.last() !in SENTENCE_TERMINALS && !greekQuestionMark) return null
    // A closing bracket set apart from the terminal by a space ("。 」") still closes this sentence.
    while (next < text.length && text[next] in SPACED_CLOSERS) {
      end = next + 1
      while (end < text.length && text[end] in CLOSERS) end++
      next = end
      while (next < text.length && text[next].isWhitespace()) next++
    }
    if (next >= text.length) return null
    if (insideCornerQuote(text, end, locale)) return null
    if (end > core.length && continuesQuote(text, next, locale)) return null
    if (next == end && core.last() !in SPACELESS_TERMINALS) return null
    // A Greek ";" ends a question only before a capital or an opening quote or dash.
    if (greekQuestionMark && !Character.isUpperCase(text.codePointAt(next)) && text[next] !in OPENERS) return null
    val nonFinalPeriod = core.last() == '.' && end == core.length && isNonFinalPeriod(lastToken(core), text, next, locale)
    if (nonFinalPeriod) return null
    if (startsWithLowercase(text, next) && !isOcrDottedCapitalI(text, core, end, next, locale, isOcr)) return null
    return next
  }

  /**
   * True when [end] lies inside a Japanese or Chinese corner-bracket quote (「…」, 『…』) that
   * closes later in [text], at most [MAX_QUOTE_CHARS] characters on. A quoted speech is one
   * utterance and reads as one segment; a bracket that never closes holds nothing together.
   */
  private fun insideCornerQuote(
    text: String,
    end: Int,
    locale: Locale,
  ): Boolean {
    if (locale.language != "ja" && locale.language != "zh") return false
    var depth = 0
    for (i in 0 until end) {
      when (text[i]) {
        in CORNER_OPENERS -> depth++
        in CORNER_CLOSERS -> if (depth > 0) depth--
      }
    }
    val open = depth > 0
    val limit = minOf(text.length, end + MAX_QUOTE_CHARS)
    var i = end
    while (depth > 0 && i < limit) {
      when (text[i]) {
        in CORNER_CLOSERS -> depth--
        in CORNER_OPENERS -> depth++
      }
      i++
    }
    return open && depth == 0
  }

  /**
   * True when the text at [next], right after a closing bracket, carries the quoted sentence on
   * into the sentence around it: in Japanese a quotative particle such as って, or と unless it
   * starts a word that opens a sentence (see [NOT_QUOTATIVE_AFTER_TO]).
   */
  private fun continuesQuote(
    text: String,
    next: Int,
    locale: Locale,
  ): Boolean {
    if (locale.language != "ja") return false
    if (japaneseQuoteParticles.any { text.startsWith(it, next) }) return true
    val after = next + QUOTATIVE_TO.length
    return text.startsWith(QUOTATIVE_TO, next) && (after >= text.length || text[after] !in NOT_QUOTATIVE_AFTER_TO)
  }

  /**
   * Turkish OCR often reads a sentence-initial "İ" as "i". A lowercase "i" right after a single
   * ". ! ?" and a space therefore still starts a sentence on an OCR page; the text is not changed.
   */
  private fun isOcrDottedCapitalI(
    text: String,
    core: String,
    end: Int,
    next: Int,
    locale: Locale,
    isOcr: (Int) -> Boolean,
  ): Boolean {
    if (locale.language !in dottedCapitalILanguages || !isOcr(next) || text[next] != 'i') return false
    if (end != core.length || next == end || core.last() !in ".!?") return false
    return core.length < 2 || core[core.length - 2] != '.'
  }

  private fun startsWithLowercase(
    text: String,
    from: Int,
  ): Boolean {
    var i = from
    while (i < text.length && (text[i] in OPENERS || text[i].isWhitespace())) i++
    return i < text.length && Character.isLowerCase(text.codePointAt(i))
  }

  /** The word before the end of [core]: after the last space or dash, so "Jekyll's\u2014Mr." gives "Mr.". */
  private fun lastToken(core: String): String =
    core.substring(core.indexOfLast { it.isWhitespace() || it in WORD_JOINING_DASHES } + 1).trimStart { it in OPENERS }

  /** True when the period ending [token] marks an abbreviation, an initial or an ordinal. */
  private fun isNonFinalPeriod(
    token: String,
    text: String,
    next: Int,
    locale: Locale,
  ): Boolean {
    val word = token.dropLast(1)
    if (word.isEmpty()) return false
    val language = locale.language
    val abbreviations = abbreviationsByLanguage[language] ?: enAbbreviations
    if (token == "No." || token == "NO.") return text[next].isDigit()
    if (token in abbreviations || decapitalized(token) in abbreviations) return true
    val inCapitals = token.any(Char::isLetter) && token.none(Char::isLowerCase)
    if (inCapitals && token.lowercase(locale) in (lowercaseAbbreviationsByLanguage[language] ?: lowercaseEnAbbreviations)) return true
    if (word.codePointCount(0, word.length) == 1 && Character.isUpperCase(word.codePointAt(0))) return true
    if (dottedInitials.matches(token)) return true
    val ordinal = digitsOnly.matches(word) || romanNumeral.matches(word)
    return ordinal && language in ordinalPeriodLanguages && Character.isLetter(text.codePointAt(next))
  }

  private fun decapitalized(token: String): String = token.replaceFirstChar { it.lowercase() }

  private fun trimmed(
    paragraph: Paragraph,
    from: Int,
    to: Int,
  ): Sentence? {
    var start = from
    var end = to
    while (start < end && paragraph.text[start].isWhitespace()) start++
    while (end > start && paragraph.text[end - 1].isWhitespace()) end--
    return if (start < end) Sentence(paragraph, start, end) else null
  }

  /**
   * Marks the pages that hold a sentence start of their own. A start at the very top of a page
   * counts only on the first page of the book or when the page does not open like a continuation,
   * so the result never depends on the page before.
   */
  private fun pagesWithStart(
    sentences: List<Sentence>,
    pages: List<PageText>,
  ): BooleanArray {
    val hasStart = BooleanArray(pages.size)
    for (sentence in sentences) {
      val slot = sentence.startSlot
      val p = sentence.paragraph
      val atPageTop =
        p.line[sentence.start] == 0 &&
          (0 until sentence.start).none { p.slot[it] == slot && p.line[it] == 0 && !p.text[it].isWhitespace() }
      val page = pages[slot]
      if (!atPageTop || page.pageIndex == 0 || !mayContinue(page.lines.first().text)) hasStart[slot] = true
    }
    return hasStart
  }

  /** One box per run of characters on the same line; min/max edges cover right-to-left lines. */
  private fun spansOf(
    sentence: Sentence,
    pages: List<PageText>,
  ): List<PageSpan> {
    val p = sentence.paragraph
    val rectsBySlot = linkedMapOf<Int, MutableList<PdfRect>>()
    var i = sentence.start
    while (i < sentence.end) {
      if (p.slot[i] < 0) {
        i++
        continue
      }
      val slot = p.slot[i]
      val lineIndex = p.line[i]
      val line = pages[slot].lines[lineIndex]
      var left = Float.MAX_VALUE
      var right = -Float.MAX_VALUE
      while (i < sentence.end && p.slot[i] == slot && p.line[i] == lineIndex) {
        left = minOf(left, line.charX0[p.char[i]])
        right = maxOf(right, line.charX1[p.char[i]])
        i++
      }
      rectsBySlot.getOrPut(slot) { mutableListOf() }.add(PdfRect(left, line.rect.top, right, line.rect.bottom))
    }
    return rectsBySlot.map { (slot, rects) -> PageSpan(pages[slot].pageIndex, rects) }
  }
}
