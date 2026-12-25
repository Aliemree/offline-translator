package dev.davidv.translator.library.reader

import dev.davidv.translator.library.translate.PaneSegment

/**
 * One item of the pane list. A [flowing] item is a whole paragraph drawn as one text in which
 * every sentence is a link, so the sentences run on like the lines of a book. Any other item is
 * one sentence, drawn as its translation over its source. [startsParagraph] is false only for a sentence row that continues the paragraph of the
 * row above it.
 */
internal data class PaneItem(
  val segments: List<PaneSegment>,
  val flowing: Boolean,
  val startsParagraph: Boolean,
) {
  /** Stable list key: the id of the first sentence. */
  val key: String get() = segments.first().id
}

/**
 * Groups [segments] (in reading order) into pane items. Consecutive segments with the same
 * paragraph index form a paragraph. Without [pairs] every paragraph flows, whatever the state of
 * its translations. With [pairs] a paragraph flows only when none of its sentences has a
 * translation and none is still waiting for one ([translating]); otherwise each sentence is its
 * own row, so a translation appears beside its source in place, without the layout jumping. A
 * paragraph with an Ottoman original ([PaneSegment.ota]) never flows.
 */
internal fun paneItems(
  segments: List<PaneSegment>,
  translating: Boolean,
  pairs: Boolean,
): List<PaneItem> {
  val items = mutableListOf<PaneItem>()
  var start = 0
  while (start < segments.size) {
    var end = start + 1
    while (end < segments.size && segments[end].paragraphIndex == segments[start].paragraphIndex) end++
    val paragraph = segments.subList(start, end).toList()
    // An Ottoman sentence is always its own row: it carries its own marks and quotation note.
    val flows = paragraph.none { it.ota != null } && (!pairs || (!translating && paragraph.all { it.translation == null }))
    if (flows) {
      items += PaneItem(paragraph, flowing = true, startsParagraph = true)
    } else {
      paragraph.forEachIndexed { index, segment -> items += PaneItem(listOf(segment), flowing = false, startsParagraph = index == 0) }
    }
    start = end
  }
  return items
}

/** Index of the item that holds the sentence [segmentId], or -1. */
internal fun List<PaneItem>.indexOfSegment(segmentId: String): Int = indexOfFirst { item -> item.segments.any { it.id == segmentId } }

/** The text of a flowing paragraph and the character range of each of its sentences. */
internal class FlowText(
  val text: String,
  val ranges: List<IntRange>,
) {
  /**
   * Index of the sentence at character [offset]. The space that joins two sentences belongs to
   * the sentence before it; an offset past the end belongs to the last sentence.
   */
  fun segmentAt(offset: Int): Int = ranges.indexOfLast { it.first <= offset }.coerceAtLeast(0)
}

/**
 * Joins the shown text of [segments] with one space, in order: the translation, or the source of
 * a sentence that has none (not translated, still translating, or failed).
 */
internal fun flowText(segments: List<PaneSegment>): FlowText {
  val text = StringBuilder()
  val ranges = ArrayList<IntRange>(segments.size)
  segments.forEachIndexed { index, segment ->
    if (index > 0) text.append(' ')
    val from = text.length
    text.append(segment.translation ?: segment.source)
    ranges += from until text.length
  }
  return FlowText(text.toString(), ranges)
}
