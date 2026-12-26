package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TextNormalizer
import dev.davidv.translator.library.text.WordLevelSpan
import uniffi.bindings.OtaSentence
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
 * is an Arabic or Persian quotation the Latin layer leaves as it is ([quote]). [layers] is the
 * sentence's Latin and present-day reading with its tokens, null until it is made or when the
 * engine cannot run; [lexiconVersion] is the lexicon it was read with.
 */
data class OtaSegmentView(
  val original: String,
  val originalMarks: List<OtaWordMark>,
  val quote: QuoteKind,
  val layers: OtaSentence? = null,
  val lexiconVersion: String? = null,
) {
  /**
   * The quotation class the reading follows: the engine's once [layers] are made (it also knows
   * short Arabic maxims the rule classifier of [quote] leaves undecided), else [quote].
   */
  val readQuote: QuoteKind get() = layers?.quote ?: quote

  /**
   * True when the sentence is a text line the recognizer read without letters
   * ([OttomanPageOcr.UNREADABLE_LINE], marked `UNREADABLE` over its whole text). It has no reading;
   * the pane shows an unreadable-line mark in its place.
   */
  val unreadableLine: Boolean
    get() =
      original == OttomanPageOcr.UNREADABLE_LINE &&
        originalMarks.singleOrNull()?.let { it.level == WordLevel.UNREADABLE && it.start == 0 && it.end == original.length } == true
}

/**
 * The recognized words of a window of pages, looked up by the line and character a sentence
 * character came from. Built once per window, so marking a page's sentences reads each line's
 * words by binary search instead of scanning them per character.
 */
class OtaSpanIndex(
  window: List<PageText>,
) {
  private val byLine: Map<Pair<Int, Int>, List<WordLevelSpan>> =
    buildMap {
      for (page in window) {
        page.wordLevels?.groupBy { it.line }?.forEach { (line, spans) -> put(page.pageIndex to line, spans.sortedBy { it.start }) }
      }
    }

  /** The word holding character [char] of line [line] on page [pageIndex], or null. */
  fun find(
    pageIndex: Int,
    line: Int,
    char: Int,
  ): WordLevelSpan? {
    val spans = byLine[pageIndex to line] ?: return null
    var low = 0
    var high = spans.lastIndex
    while (low <= high) {
      val mid = (low + high) ushr 1
      val span = spans[mid]
      when {
        char < span.start -> high = mid - 1
        char >= span.end -> low = mid + 1
        else -> return span
      }
    }
    return null
  }
}

/** Builds the Ottoman original of pane sentences from the page text they were cut from. */
object OttomanSegmentView {
  /** The original of [segment], cut from [window]; see the overload taking an [OtaSpanIndex]. */
  fun of(
    segment: Segment,
    window: List<PageText>,
    quote: QuoteKind,
  ): OtaSegmentView = of(segment, OtaSpanIndex(window), quote)

  /**
   * The original of [segment], whose words are looked up in [spans]. Each character takes the
   * level of the recognized word its [Segment.sources] entry points into; a character without a
   * source (a space inserted where two lines join) takes none, so a mark never spans two words. A
   * segment cut without sources, or from pages without word levels, has no marks.
   */
  fun of(
    segment: Segment,
    spans: OtaSpanIndex,
    quote: QuoteKind,
  ): OtaSegmentView {
    val sources = segment.sources ?: return OtaSegmentView(segment.text, emptyList(), quote)
    val marks = ArrayList<OtaWordMark>()
    var open: WordLevelSpan? = null
    var openStart = 0

    fun close(end: Int) {
      val span = open ?: return
      levelOf(span)?.let { marks.add(OtaWordMark(openStart, end, it)) }
      open = null
    }
    sources.forEachIndexed { i, source ->
      val span = source?.let { spans.find(it.pageIndex, it.line, it.char) }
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

  /**
   * The Ottoman original the pane shows for [segment]: its view when it holds Arabic script or is
   * an unreadable line ([OtaSegmentView.unreadableLine]); null for a sentence without Arabic script
   * (a Latin preface), which has no Ottoman original.
   */
  fun forPane(
    segment: Segment,
    spans: OtaSpanIndex,
    quote: QuoteKind,
  ): OtaSegmentView? {
    val rtl = TextNormalizer.isRtl(segment.text)
    if (!rtl && segment.text != OttomanPageOcr.UNREADABLE_LINE) return null
    val view = of(segment, spans, quote)
    return view.takeIf { rtl || it.unreadableLine }
  }

  /** The level of a marked word, or null for an `OK` word and a level name this build does not know. */
  private fun levelOf(span: WordLevelSpan): WordLevel? =
    when (span.level) {
      WordLevel.CHECK.name -> WordLevel.CHECK
      WordLevel.UNREADABLE.name -> WordLevel.UNREADABLE
      else -> null
    }
}
