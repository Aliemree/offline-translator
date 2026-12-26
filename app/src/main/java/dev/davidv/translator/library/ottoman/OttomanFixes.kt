package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.data.OtaFixDao
import dev.davidv.translator.library.data.OtaFixEntity
import dev.davidv.translator.library.data.OtaUserLexiconDao
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.text.WordLevelSpan
import uniffi.bindings.OtaLayerKind
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaToken
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry
import uniffi.bindings.WordLevel
import java.util.concurrent.atomic.AtomicLong

/** [page] with the user's original-text corrections applied; [unmatched] corrections no longer fit its text. */
data class AppliedPage(
  val page: PageText,
  val unmatched: Int,
)

/**
 * The stored corrections of some pages of one book, read once so that every sentence of those
 * pages finds its corrections without another database query. A correction applies only while the
 * word it was made on still stands at its offset ([OtaFixEntity.source]); after a new text
 * revision a moved word keeps its stored correction but no longer receives it.
 */
class PageFixes internal constructor(
  private val fixes: List<OtaFixEntity>,
) {
  /**
   * The user's Latin and present-day readings of the tokens of [sentence], the transliteration of
   * [segment] cut from [window]. A token takes the latest correction stored at the page offset of
   * its first letter for the same word.
   */
  fun overrides(
    segment: Segment,
    window: List<PageText>,
    sentence: OtaSentence,
  ): List<TokenOverride> {
    if (fixes.isEmpty()) return emptyList()
    val result = ArrayList<TokenOverride>()
    for (token in sentence.tokens) {
      val word = tokenText(segment, token) ?: continue
      val anchor = anchor(segment, window, token.srcStart.toInt()) ?: continue
      for ((layer, kind) in TOKEN_LAYERS) {
        latest(anchor, layer.name, word)?.let { result.add(TokenOverride(token.index, kind, it.corrected)) }
      }
    }
    return result
  }

  /** Whether the user said [segment], cut from [window], is not a quotation. */
  fun quoteOff(
    segment: Segment,
    window: List<PageText>,
  ): Boolean {
    if (fixes.none { it.layer == QUOTE_OFF }) return false
    val anchor = firstAnchor(segment, window) ?: return false
    return latest(anchor, QUOTE_OFF, segment.text) != null
  }

  private fun latest(
    anchor: Pair<Int, Int>,
    layer: String,
    source: String,
  ): OtaFixEntity? =
    fixes
      .filter { it.pageIndex == anchor.first && it.charStart == anchor.second && it.layer == layer && it.source == source }
      .maxWithOrNull(compareBy<OtaFixEntity> { it.updatedAt }.thenBy { it.id })

  private companion object {
    val TOKEN_LAYERS = listOf(OtaLayer.LATN to OtaLayerKind.LATIN, OtaLayer.MODERN to OtaLayerKind.MODERN)
  }
}

/**
 * The user's corrections of Ottoman readings. A correction made "only here" is stored at its page
 * offset ([OttomanAnchors]) in `ota_fixes`; one made "everywhere" goes to the user lexicon shared
 * by all books. [version] rises with every change, so readers can key their caches on it.
 */
class OttomanFixes(
  private val fixDao: OtaFixDao,
  private val lexDao: OtaUserLexiconDao,
  private val clock: () -> Long,
) {
  private val changes = AtomicLong(0)

  // The unmatched count of each page's last preparation, for the pane's note.
  private val unmatchedByPage = HashMap<Pair<String, Int>, Int>()

  /** Rises with every saved or cleared correction during this run. */
  val version: Long get() = changes.get()

  /**
   * [page] with the user's corrections of its original text. A correction applies when the word at
   * its offset is still the word it was made on; the corrected word takes the original word's box,
   * spread evenly over its letters, and the level `OK`. Other corrections are counted in
   * [AppliedPage.unmatched].
   */
  suspend fun applyOriginal(
    bookId: String,
    page: PageText,
  ): AppliedPage {
    val applied = applyOriginalFixes(bookId, page)
    synchronized(unmatchedByPage) { unmatchedByPage[bookId to page.pageIndex] = applied.unmatched }
    return applied
  }

  /**
   * How many original-text corrections of page [pageIndex] of [bookId] did not fit its text when
   * the page was last prepared; 0 for a page not prepared in this run.
   */
  fun unmatched(
    bookId: String,
    pageIndex: Int,
  ): Int = synchronized(unmatchedByPage) { unmatchedByPage[bookId to pageIndex] ?: 0 }

  private suspend fun applyOriginalFixes(
    bookId: String,
    page: PageText,
  ): AppliedPage {
    val fixes = fixDao.forPage(bookId, page.pageIndex).filter { it.layer == OtaLayer.ORIG.name }
    if (fixes.isEmpty()) return AppliedPage(page, 0)
    var unmatched = 0
    val byLine = HashMap<Int, MutableList<Pair<Int, OtaFixEntity>>>()
    for (fix in fixes) {
      val located = OttomanAnchors.locate(page, fix.charStart)
      if (located == null) {
        unmatched++
        continue
      }
      val (line, char) = located
      val text = page.lines[line].text
      if (fix.source.isEmpty() || !text.startsWith(fix.source, char)) {
        unmatched++
        continue
      }
      byLine.getOrPut(line) { ArrayList() }.add(char to fix)
    }
    var lines = page.lines
    var levels = page.wordLevels
    for ((line, lineFixes) in byLine) {
      // From the end of the line backwards, so earlier offsets stay valid; one fix per offset.
      val chosen = lineFixes.groupBy { it.first }.map { (_, same) -> same.maxBy { it.second.updatedAt } }
      for ((char, fix) in chosen.sortedByDescending { it.first }) {
        lines = lines.toMutableList().also { it[line] = replaceWord(it[line], char, fix.source.length, fix.corrected) }
        levels = levels?.let { shiftLevels(it, line, char, fix.source.length, fix.corrected.length) }
      }
    }
    return AppliedPage(page.copy(lines = lines, wordLevels = levels), unmatched)
  }

  /** The corrections stored on [pages] of [bookId]. */
  suspend fun forPages(
    bookId: String,
    pages: Collection<Int>,
  ): PageFixes = PageFixes(pages.distinct().flatMap { fixDao.forPage(bookId, it) })

  /**
   * Saves the user's [text] for [token] of [sentence], the transliteration of [segment] cut from
   * [window], in [layer] (`LATN` or `MODERN`). With [everywhere] the reading is given to the word
   * form in every book; otherwise it is stored at the page offset of the token's first letter.
   */
  suspend fun saveReading(
    bookId: String,
    segment: Segment,
    window: List<PageText>,
    token: OtaToken,
    layer: OtaLayer,
    text: String,
    everywhere: Boolean,
  ) {
    require(layer != OtaLayer.ORIG) { "a reading belongs to the Latin or present-day layer" }
    val reading = text.trim()
    require(reading.isNotEmpty()) { "an empty reading is not saved" }
    if (everywhere) {
      val latin = reading.takeIf { layer == OtaLayer.LATN }
      val modern = reading.takeIf { layer == OtaLayer.MODERN }
      // Stored under the lexicon key, the form the Ottoman word list uses too, so one word has one row.
      lexDao.put(OttomanToggles.key(token.form), latin, modern, clock())
    } else {
      val word = tokenText(segment, token) ?: throw IllegalArgumentException("token is outside the sentence")
      val (pageIndex, offset) =
        anchor(segment, window, token.srcStart.toInt()) ?: throw IllegalArgumentException("token has no place on a page")
      fixDao.insert(
        OtaFixEntity(
          bookId = bookId,
          pageIndex = pageIndex,
          charStart = offset,
          layer = layer.name,
          source = word,
          corrected = reading,
          updatedAt = clock(),
        ),
      )
    }
    changes.incrementAndGet()
  }

  /** Records that [segment], cut from [window], is Ottoman text and not a quotation. */
  suspend fun setQuoteOff(
    bookId: String,
    segment: Segment,
    window: List<PageText>,
  ) {
    val (pageIndex, offset) = firstAnchor(segment, window) ?: throw IllegalArgumentException("sentence has no place on a page")
    fixDao.insert(
      OtaFixEntity(
        bookId = bookId,
        pageIndex = pageIndex,
        charStart = offset,
        layer = QUOTE_OFF,
        source = segment.text,
        corrected = "",
        updatedAt = clock(),
      ),
    )
    changes.incrementAndGet()
  }

  /**
   * The user's readings of word forms, for the transliteration engine. A form without a Latin or
   * present-day reading (a word only added to the Ottoman word list) gives the engine nothing.
   */
  suspend fun userEntries(): List<UserLexEntry> =
    lexDao.all().filter { it.latin != null || it.modern != null }.map { UserLexEntry(it.form, it.latin, it.modern) }

  /** Deletes every correction of every book and the user lexicon. */
  suspend fun clearAll() {
    fixDao.clear()
    lexDao.clear()
    changes.incrementAndGet()
  }
}

/** Layer name of a stored "not a quotation" choice. */
internal const val QUOTE_OFF = "QUOTE_OFF"

/** The text of [token] in [segment], or null when its range is outside the sentence. */
internal fun tokenText(
  segment: Segment,
  token: OtaToken,
): String? {
  val start = token.srcStart.toInt()
  val end = token.srcEnd.toInt()
  if (start < 0 || end > segment.text.length || start >= end) return null
  return segment.text.substring(start, end)
}

/** The page and body text offset of character [index] of [segment]; null without a source. */
internal fun anchor(
  segment: Segment,
  window: List<PageText>,
  index: Int,
): Pair<Int, Int>? {
  val source = segment.sources?.getOrNull(index) ?: return null
  val page = window.firstOrNull { it.pageIndex == source.pageIndex } ?: return null
  if (source.line !in page.lines.indices) return null
  return source.pageIndex to OttomanAnchors.pageOffset(page, source.line, source.char)
}

/** The anchor of the first character of [segment] that came from a page. */
private fun firstAnchor(
  segment: Segment,
  window: List<PageText>,
): Pair<Int, Int>? {
  val sources = segment.sources ?: return null
  val first = sources.indexOfFirst { it != null }
  return if (first < 0) null else anchor(segment, window, first)
}

/** [line] with [length] characters at [start] replaced by [word], which takes their box. */
private fun replaceWord(
  line: TextLine,
  start: Int,
  length: Int,
  word: String,
): TextLine {
  val end = start + length
  val left = (start until end).minOf { minOf(line.charX0[it], line.charX1[it]) }
  val right = (start until end).maxOf { maxOf(line.charX0[it], line.charX1[it]) }
  // Right-to-left lines run their first letter at the right edge.
  val rtl = line.charX0[start] > line.charX0[end - 1]
  val step = if (word.isEmpty()) 0f else (right - left) / word.length
  val x0 = List(word.length) { i -> if (rtl) right - (i + 1) * step else left + i * step }
  val x1 = x0.map { it + step }
  return line.copy(
    text = line.text.substring(0, start) + word + line.text.substring(end),
    charX0 = line.charX0.subList(0, start) + x0 + line.charX0.subList(end, line.charX0.size),
    charX1 = line.charX1.subList(0, start) + x1 + line.charX1.subList(end, line.charX1.size),
  )
}

/** Word levels of a page after a word of [oldLength] at [start] of [line] became [newLength] long. */
private fun shiftLevels(
  levels: List<WordLevelSpan>,
  line: Int,
  start: Int,
  oldLength: Int,
  newLength: Int,
): List<WordLevelSpan> {
  val delta = newLength - oldLength
  val end = start + oldLength
  return levels.mapNotNull { span ->
    when {
      span.line != line || span.end <= start -> span
      span.start >= end -> span.copy(start = span.start + delta, end = span.end + delta)
      // The corrected word is the user's own reading.
      span.start == start && span.end == end -> span.copy(end = start + newLength, level = WordLevel.OK.name)
      else -> span.copy(start = minOf(span.start, start), end = maxOf(span.end + delta, start + newLength), level = WordLevel.OK.name)
    }
  }
}
