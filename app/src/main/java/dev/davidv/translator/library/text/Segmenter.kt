package dev.davidv.translator.library.text

import dev.davidv.translator.library.reader.PdfRect
import java.text.BreakIterator
import java.util.Locale

/** Highlight boxes of one sentence on one page, in PDF points. */
data class PageSpan(
  val pageIndex: Int,
  val rects: List<PdfRect>,
)

/**
 * One sentence of body text. [id] is `p{pageIndex}:s{index}`, where [pageIndex] is the page the
 * sentence starts on and [index] its position among the sentences that start on that page.
 * [paragraphIndex] orders paragraphs within one [Segmenter.paneSegments] result.
 */
data class Segment(
  val id: String,
  val pageIndex: Int,
  val index: Int,
  val text: String,
  val paragraphIndex: Int,
  val pageSpans: List<PageSpan>,
)

/**
 * Splits body text into paragraphs and sentences with stable ids and per-page highlight boxes.
 *
 * Sentence boundaries come from [BreakIterator] and are then only removed, never added, by
 * conservative rules: a boundary survives only after terminal punctuation followed by whitespace
 * (or after a full-width terminal), and it is dropped after abbreviations, initials, ordinals and
 * before a lowercase letter. A sentence covers at most two pages, so the ids of a page depend only
 * on that page and the two pages before it.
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

  /** Opening quotes, brackets and dashes that may precede the first word of a sentence. */
  private const val OPENERS = "\"'«([{“‘‹¿¡「『（《〈【〔-–—"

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

  private val frAbbreviations = setOf("M.", "Mme.", "Mlle.", "p.", "etc.")

  /** Abbreviations per language; every language also uses the English list for citations. */
  private val abbreviationsByLanguage =
    mapOf(
      "tr" to trAbbreviations + enAbbreviations,
      "de" to deAbbreviations + enAbbreviations,
      "fr" to frAbbreviations + enAbbreviations,
    )

  /** Languages whose OCR may read a sentence-initial "İ" as "i". */
  private val dottedCapitalILanguages = setOf("tr", "az")

  /** Languages that mark ordinals with a period after the number ("1. Dünya", "XIX. yüzyıl"). */
  private val ordinalPeriodLanguages =
    setOf(
      "tr", "de", "da", "nb", "nn", "no", "fi", "is", "fo", "et", "lv", "lt", "cs", "sk", "sl", "hr",
      "sr", "bs", "hu", "pl",
    )

  private val digitsOnly = Regex("^\\d+$")
  private val dottedInitials = Regex("^(\\p{L}\\.){2,}$")
  private val romanNumeral = Regex("^(?=[IVXLCDM])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")
  private val ocrDottedI = Regex("[.!?]\\si")
  private val numberedContinuation = Regex("^\\d+(,|\\s?\\))")

  private data class Block(
    val slot: Int,
    val lines: List<TextLine>,
    val firstLine: Int,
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
   * whether its own first block continues the page before it.
   */
  fun paneSegments(
    window: List<PageText>,
    pageIndex: Int,
    locale: Locale,
  ): List<Segment> {
    val pages = window.sortedBy { it.pageIndex }
    require(pages.isNotEmpty() && pages.first().pageIndex == maxOf(0, pageIndex - 2)) {
      "window must start at page ${maxOf(0, pageIndex - 2)}"
    }
    require(pages.zipWithNext().all { (a, b) -> b.pageIndex == a.pageIndex + 1 }) { "window pages must be consecutive" }
    if (pages.none { it.pageIndex == pageIndex }) return emptyList()
    return segment(pages, locale).filter { segment -> segment.pageSpans.any { it.pageIndex == pageIndex } }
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

  /** Numbered sentences of consecutive [pages]; a first page after page 0 is context only. */
  private fun segment(
    pages: List<PageText>,
    locale: Locale,
  ): List<Segment> {
    val blocks = blocksOf(pages)
    // A sentence covers at most two pages: a page with no sentence start of its own does not
    // continue into the next page. Whether a page has a start depends on that page alone.
    val uncut = sentencesOf(pages, blocks, BooleanArray(pages.size), locale)
    val hasStart = pagesWithStart(uncut, pages)
    val sentences = sentencesOf(pages, blocks, BooleanArray(pages.size) { !hasStart[it] }, locale)

    val counters = IntArray(pages.size)
    val result = mutableListOf<Segment>()
    for (sentence in sentences) {
      if (sentence.isLeadingFragment) continue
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
        ),
      )
    }
    return result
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
      head.first.continuesContext = startsAsContinuation(head.second.first().lines.first().text)
    }
    return paragraphs.flatMap { (paragraph, _) -> sentencesOf(paragraph, locale, pages) }
  }

  /** Consecutive body lines with the same block index form one block. */
  private fun blocksOf(pages: List<PageText>): List<Block> {
    val blocks = mutableListOf<Block>()
    pages.forEachIndexed { slot, page ->
      var start = 0
      while (start < page.lines.size) {
        var end = start + 1
        while (end < page.lines.size && page.lines[end].blockIndex == page.lines[start].blockIndex) end++
        blocks.add(Block(slot, page.lines.subList(start, end), start))
        start = end
      }
    }
    return blocks
  }

  /** Groups blocks into paragraphs and builds each paragraph's text and character map. */
  private fun paragraphsOf(
    pages: List<PageText>,
    blocks: List<Block>,
    cutAfter: BooleanArray,
  ): List<Pair<Paragraph, List<Block>>> {
    val groups = mutableListOf<MutableList<Block>>()
    for (block in blocks) {
      val previous = groups.lastOrNull()?.last()
      val joins = previous != null && (previous.slot == block.slot || !cutAfter[previous.slot]) && continues(previous, block, pages)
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
   * A block continues into the next one, on the same page or on the following page, when it lacks
   * terminal punctuation and the next block starts with a lowercase letter, "N," or "N)".
   */
  private fun continues(
    previous: Block,
    next: Block,
    pages: List<PageText>,
  ): Boolean {
    if (previous.slot != next.slot) {
      if (next.slot != previous.slot + 1 || pages[next.slot].pageIndex != pages[previous.slot].pageIndex + 1) return false
      if (next.firstLine != 0 || previous.firstLine + previous.lines.size != pages[previous.slot].lines.size) return false
    }
    return !endsWithTerminal(previous.lines.last().text, BLOCK_TERMINALS) && startsAsContinuation(next.lines.first().text)
  }

  private fun startsAsContinuation(text: String): Boolean {
    val trimmed = text.trimStart()
    if (trimmed.isEmpty()) return false
    return Character.isLowerCase(trimmed.codePointAt(0)) || numberedContinuation.containsMatchIn(trimmed)
  }

  private fun endsWithTerminal(
    text: String,
    terminals: String,
  ): Boolean {
    val core = text.trimEnd().trimEnd { it in CLOSERS }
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
    val cuts = mutableListOf(0)
    for (candidate in candidates) {
      keptBoundary(text, candidate, locale, ocr)?.let { if (it > cuts.last() && it < text.length) cuts.add(it) }
    }
    cuts.add(text.length)
    return cuts.zipWithNext().mapNotNull { (from, to) -> trimmed(paragraph, from, to) }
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
    if (next >= text.length) return null
    val core = text.substring(0, end).trimEnd { it in CLOSERS }
    if (core.isEmpty() || core.last() !in SENTENCE_TERMINALS) return null
    if (next == end && core.last() !in SPACELESS_TERMINALS) return null
    val nonFinalPeriod = core.last() == '.' && end == core.length && isNonFinalPeriod(lastToken(core), text, next, locale)
    if (nonFinalPeriod) return null
    if (startsWithLowercase(text, next) && !isOcrDottedCapitalI(text, core, end, next, locale, isOcr)) return null
    return next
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

  private fun lastToken(core: String): String = core.substring(core.indexOfLast { it.isWhitespace() } + 1).trimStart { it in OPENERS }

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
    if (token == "No.") return text[next].isDigit()
    if (token in abbreviations || decapitalized(token) in abbreviations) return true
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
      if (!atPageTop || page.pageIndex == 0 || !startsAsContinuation(page.lines.first().text)) hasStart[slot] = true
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
