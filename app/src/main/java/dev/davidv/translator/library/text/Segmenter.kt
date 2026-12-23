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

  /** Languages that mark ordinals with a period after the number ("1. Dünya", "XIX. yüzyıl"). */
  private val ordinalPeriodLanguages =
    setOf(
      "tr", "de", "da", "nb", "nn", "no", "fi", "is", "fo", "et", "lv", "lt", "cs", "sk", "sl", "hr",
      "sr", "bs", "hu", "pl",
    )

  private val digitsOnly = Regex("^\\d+$")
  private val dottedInitials = Regex("^(\\p{L}\\.){2,}$")
  private val romanNumeral = Regex("^(?=[IVXLCDM])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")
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
   * Returns the sentences that have a box on [pageIndex], in reading order. [window] holds
   * consecutive pages from `pageIndex - 2` to `pageIndex + 1`, fewer at the ends of the book.
   */
  fun paneSegments(
    window: List<PageText>,
    pageIndex: Int,
    locale: Locale,
  ): List<Segment> {
    val pages = window.sortedBy { it.pageIndex }
    if (pages.none { it.pageIndex == pageIndex }) return emptyList()
    val blocks = blocksOf(pages)
    val paragraphs = paragraphsOf(pages, blocks)
    val firstContinues = BooleanArray(pages.size)
    for ((_, members) in paragraphs) {
      members.drop(1).filter { it.firstLine == 0 }.forEach { firstContinues[it.slot] = true }
    }
    // The page before the window is unseen, so the first window page is taken to continue it when
    // its first block starts like a continuation. The opening sentence that this guess removes
    // from the first page never reaches [pageIndex], because a sentence covers at most two pages
    // and is cut at the start of a page whose predecessor has no sentence start.
    val contextFirst = pages.first().pageIndex in 1 until pageIndex
    val head = paragraphs.firstOrNull()?.second?.first()
    if (contextFirst && head != null && head.slot == 0 && startsAsContinuation(head.lines.first().text)) {
      firstContinues[0] = true
      paragraphs.first().first.continuesContext = true
    }

    var sentences = paragraphs.flatMap { (paragraph, _) -> sentencesOf(paragraph, locale) }
    sentences = capAtTwoPages(sentences, pages.size, firstContinues)

    val counters = IntArray(pages.size)
    val result = mutableListOf<Segment>()
    for (sentence in sentences) {
      if (sentence.isLeadingFragment) continue
      val slot = sentence.startSlot
      val index = counters[slot]++
      val spans = spansOf(sentence, pages)
      if (spans.none { it.pageIndex == pageIndex }) continue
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
  ): List<Pair<Paragraph, List<Block>>> {
    val groups = mutableListOf<MutableList<Block>>()
    for (block in blocks) {
      val previous = groups.lastOrNull()?.last()
      if (previous != null && continues(previous, block, pages)) groups.last().add(block) else groups.add(mutableListOf(block))
    }
    return groups.mapIndexed { index, members ->
      val paragraph = Paragraph(index)
      val lines = members.flatMap { block -> block.lines.indices.map { Triple(block.slot, block.firstLine + it, block.lines[it]) } }
      lines.forEachIndexed { i, (slot, lineIndex, line) ->
        val join = lines.getOrNull(i + 1)?.let { TextNormalizer.joinKind(line.text, it.third.text) }
        val length = if (join == LineJoin.DROP_HYPHEN) line.text.trimEnd().length - 1 else line.text.length
        for (c in 0 until length) paragraph.append(line.text[c], slot, lineIndex, c)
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
  ): List<Sentence> {
    val text = paragraph.text.toString()
    val iterator = BreakIterator.getSentenceInstance(locale)
    iterator.setText(text)
    val cuts = mutableListOf(0)
    var boundary = iterator.next()
    while (boundary != BreakIterator.DONE && boundary < text.length) {
      keptBoundary(text, boundary, locale)?.let { if (it > cuts.last() && it < text.length) cuts.add(it) }
      boundary = iterator.next()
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
    if (startsWithLowercase(text, next)) return null
    if (core.last() == '.' && end == core.length && isNonFinalPeriod(lastToken(core), text, next, locale)) return null
    return next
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
    val abbreviations = if (language == "tr") trAbbreviations + enAbbreviations else enAbbreviations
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
   * Splits a sentence at the first character of a page when the page before it has no sentence
   * start of its own, so no sentence covers more than two pages. Whether a page has a start
   * depends on that page alone, which keeps ids stable between windows.
   */
  private fun capAtTwoPages(
    sentences: List<Sentence>,
    slotCount: Int,
    firstContinues: BooleanArray,
  ): List<Sentence> {
    val hasStart = BooleanArray(slotCount)
    sentences.filterNot { it.isLeadingFragment }.forEach { hasStart[it.startSlot] = true }
    return sentences.flatMap { sentence ->
      val parts = mutableListOf<Sentence>()
      var from = sentence.start
      val map = sentence.paragraph.slot
      var previousSlot = map[sentence.start]
      for (i in sentence.start + 1 until sentence.end) {
        val slot = map[i]
        if (slot < 0) continue
        if (slot == previousSlot + 1 && !hasStart[previousSlot] && firstContinues[slot]) {
          trimmed(sentence.paragraph, from, i)?.let { parts.add(it) }
          from = i
        }
        previousSlot = slot
      }
      trimmed(sentence.paragraph, from, sentence.end)?.let { parts.add(it) }
      parts
    }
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
