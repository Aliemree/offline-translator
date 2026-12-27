package dev.davidv.translator.library.reader

import dev.davidv.translator.library.text.BookOutlineEntry
import dev.davidv.translator.library.text.ChapterIndex

/** Most entries a table of contents shows; a longer outline is cut, so the sheet opens quickly. */
const val MAX_TOC_ITEMS = 1_000

/** Longest title kept, in UTF-16 units; a row shows at most two lines of it anyway. */
const val MAX_TOC_TITLE_CHARS = 300

private const val SMALL_BOOK_PAGES = 100
private const val MEDIUM_BOOK_PAGES = 500
private const val SMALL_BOOK_STEP = 10
private const val MEDIUM_BOOK_STEP = 25
private const val LARGE_BOOK_STEP = 50

/**
 * A heading broken over lines in the book keeps its words apart in a one-line row. Unicode line,
 * paragraph and space separators and NEL count as well as ASCII whitespace, so the one-line
 * chapter line under the book title shows the whole title.
 */
private val WHITESPACE = Regex("[\\s\\p{Z}\\u0085]+")

/**
 * Explicit direction marks, embeddings, overrides and isolates. A title from the book may not
 * reorder its own letters: an override would let it show other text than it holds.
 */
private val DIRECTION_CONTROLS = Regex("[\\u200E\\u200F\\u061C\\u202A-\\u202E\\u2066-\\u2069]")

/**
 * One table-of-contents row: [pageIndex] is 0-based and [depth] 0 for a top-level entry. [title]
 * has its line breaks and runs of spaces turned into single spaces, its direction controls
 * removed and is at most [MAX_TOC_TITLE_CHARS] long; a title left empty is kept, and the sheet
 * names such a row by its page. [rtl] is true when the title starts in a
 * right-to-left script, such as an Ottoman Turkish title in Arabic letters.
 */
data class TocItem(
  val title: String,
  val pageIndex: Int,
  val depth: Int,
  val rtl: Boolean,
)

/** What the reader's contents sheet lists: the book's own outline, or page ranges when it has none. */
sealed interface TocModel {
  data class Outline(
    val items: List<TocItem>,
  ) : TocModel

  /**
   * 0-based page ranges covering the whole book. [outlineUnavailable] is false for a book without
   * a usable outline and true when the outline could not be read now (the engine was busy, the
   * read timed out or failed), so the sheet does not claim the book has no contents and the
   * outline is read again when the sheet opens.
   */
  data class PageRanges(
    val ranges: List<IntRange>,
    val outlineUnavailable: Boolean = false,
  ) : TocModel
}

/**
 * Builds the table of contents of a book with [pageCount] pages from its outline [entries].
 *
 * Entries that point outside the book or sit deeper than [ChapterIndex.MAX_DEPTH] are dropped,
 * titles are cleaned as [TocItem] describes, a repeated (title, page) pair is listed once and at
 * most [MAX_TOC_ITEMS] entries are kept, in the order the book lists them. A single named entry
 * after the first page follows a row for the book's start. With no entry left, or one on the
 * first page, the book is split into page ranges instead: 10 pages each up to 100 pages, 25 up
 * to 500 and 50 beyond.
 */
fun buildToc(
  entries: List<BookOutlineEntry>,
  pageCount: Int,
): TocModel {
  val seen = HashSet<Pair<String, Int>>()
  val items = ArrayList<TocItem>()
  for (entry in entries) {
    if (items.size == MAX_TOC_ITEMS) break
    if (entry.pageIndex !in 0 until pageCount || entry.depth !in 0..ChapterIndex.MAX_DEPTH) continue
    val title = cleanTitle(entry.title)
    if (!seen.add(title to entry.pageIndex)) continue
    items += TocItem(title, entry.pageIndex, entry.depth, startsRightToLeft(title))
  }
  val only = items.singleOrNull()
  return when {
    items.size >= 2 -> TocModel.Outline(items)
    // One named entry after the first page (a book that outlines only its notes) is listed after
    // an untitled row for the book's start, which the sheet shows as "Page 1".
    only != null && only.pageIndex > 0 && only.title.isNotBlank() -> TocModel.Outline(listOf(TocItem("", 0, only.depth, false), only))
    else -> TocModel.PageRanges(pageRanges(pageCount))
  }
}

/** Page ranges for a book of [pageCount] pages whose outline could not be read now. */
fun unavailableToc(pageCount: Int): TocModel.PageRanges = TocModel.PageRanges(pageRanges(pageCount), outlineUnavailable = true)

private fun cleanTitle(raw: String): String {
  // Cut before cleaning as well, so a huge title is not scanned whole.
  val title =
    raw
      .take(MAX_TOC_TITLE_CHARS * 4)
      .replace(DIRECTION_CONTROLS, "")
      .replace(WHITESPACE, " ")
      .trim()
  if (title.length <= MAX_TOC_TITLE_CHARS) return title
  val end = if (Character.isHighSurrogate(title[MAX_TOC_TITLE_CHARS - 1])) MAX_TOC_TITLE_CHARS - 1 else MAX_TOC_TITLE_CHARS
  return title.substring(0, end).trimEnd()
}

/**
 * The row of [model] that holds [page]. For an outline this is the entry starting closest before
 * or on [page], the later one in list order when two start on the same page, so a chapter's first
 * section wins over the chapter. Null before the first entry or outside every range.
 */
fun currentTocIndex(
  model: TocModel,
  page: Int,
): Int? =
  when (model) {
    is TocModel.PageRanges -> model.ranges.indexOfFirst { page in it }.takeIf { it >= 0 }
    is TocModel.Outline -> {
      var best: Int? = null
      model.items.forEachIndexed { index, item ->
        val current = best?.let { model.items[it].pageIndex }
        if (item.pageIndex <= page && (current == null || item.pageIndex >= current)) best = index
      }
      best
    }
  }

private fun pageRanges(pageCount: Int): List<IntRange> {
  if (pageCount <= 0) return emptyList()
  val step =
    when {
      pageCount <= SMALL_BOOK_PAGES -> SMALL_BOOK_STEP
      pageCount <= MEDIUM_BOOK_PAGES -> MEDIUM_BOOK_STEP
      else -> LARGE_BOOK_STEP
    }
  return (0 until pageCount step step).map { start -> start..minOf(start + step, pageCount) - 1 }
}

/** True when the first character with a strong direction in [title] is right-to-left. */
private fun startsRightToLeft(title: String): Boolean {
  var i = 0
  while (i < title.length) {
    val codePoint = title.codePointAt(i)
    when (Character.getDirectionality(codePoint)) {
      Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
      Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
    }
    i += Character.charCount(codePoint)
  }
  return false
}
