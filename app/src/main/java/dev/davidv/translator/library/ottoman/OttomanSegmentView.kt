package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.WordLevelSpan
import uniffi.bindings.QuoteKind
import uniffi.bindings.WordLevel

/** A word of an Ottoman sentence the recognizer was not sure of: UTF-16 range [start, end) of the sentence. */
data class OtaWordMark(
  val start: Int,
  val end: Int,
  val level: WordLevel,
)

/**
 * The Ottoman original of one pane sentence: its text in Arabic script, the words the recognizer
 * marked ([originalMarks], only `CHECK` and `UNREADABLE`, in text order), and whether the sentence
 * is an Arabic or Persian quotation the Latin layer leaves as it is ([quote]).
 */
data class OtaSegmentView(
  val original: String,
  val originalMarks: List<OtaWordMark>,
  val quote: QuoteKind,
)

/** Builds the Ottoman original of pane sentences from the page text they were cut from. */
object OttomanSegmentView {
  /**
   * The original of [segment], cut from [window]. Each character takes the level of the recognized
   * word its [Segment.sources] entry points into; a character without a source (a space inserted
   * where two lines join) takes none, so a mark never spans two words. A segment cut without
   * sources, or from pages without word levels, has no marks.
   */
  fun of(
    segment: Segment,
    window: List<PageText>,
    quote: QuoteKind,
  ): OtaSegmentView {
    val sources = segment.sources ?: return OtaSegmentView(segment.text, emptyList(), quote)
    val spansByLine = HashMap<Pair<Int, Int>, List<WordLevelSpan>>()
    for (page in window) {
      page.wordLevels?.groupBy { it.line }?.forEach { (line, spans) -> spansByLine[page.pageIndex to line] = spans }
    }
    val marks = ArrayList<OtaWordMark>()
    var open: WordLevelSpan? = null
    var openStart = 0

    fun close(end: Int) {
      val span = open ?: return
      levelOf(span)?.let { marks.add(OtaWordMark(openStart, end, it)) }
      open = null
    }
    sources.forEachIndexed { i, source ->
      val span =
        source?.let { s -> spansByLine[s.pageIndex to s.line]?.firstOrNull { s.char >= it.start && s.char < it.end } }
      if (span !== open) {
        close(i)
        if (span != null) {
          open = span
          openStart = i
        }
      }
    }
    close(sources.size)
    return OtaSegmentView(segment.text, marks, quote)
  }

  /** Number of words on [page] the recognizer marked `CHECK` or `UNREADABLE`. */
  fun checkWords(page: PageText): Int = page.wordLevels.orEmpty().count { levelOf(it) != null }

  /** The level of a marked word, or null for an `OK` word and a level name this build does not know. */
  private fun levelOf(span: WordLevelSpan): WordLevel? =
    when (span.level) {
      WordLevel.CHECK.name -> WordLevel.CHECK
      WordLevel.UNREADABLE.name -> WordLevel.UNREADABLE
      else -> null
    }
}
