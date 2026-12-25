package dev.davidv.translator.library.text

import java.io.File

/** One table-of-contents entry: [pageIndex] is 0-based, [depth] is 0 for top-level entries. */
data class BookOutlineEntry(
  val title: String,
  val pageIndex: Int,
  val depth: Int,
)

/**
 * Chapter boundaries of a book, taken from its table of contents.
 *
 * The chapter level is the shallowest outline depth whose entries start on at least two
 * different pages, so a book wrapped in a single top-level entry is split by its next level.
 * Entries outside `0 until pageCount` are ignored. Chapters are known ([available]) only when
 * that level exists; a book without a usable outline has none.
 */
class ChapterIndex(
  entries: List<BookOutlineEntry>,
  private val pageCount: Int,
) {
  private val inBook: List<BookOutlineEntry> = entries.filter { it.pageIndex in 0 until pageCount }

  /**
   * The outline entries that point at a page of the book and sit at most [MAX_DEPTH] levels deep,
   * in the order the book lists them. A table of contents is built from these.
   */
  val entries: List<BookOutlineEntry> = inBook.filter { it.depth in 0..MAX_DEPTH }

  private val starts: List<Int> = chapterStarts(inBook)

  val available: Boolean get() = starts.size >= 2

  /**
   * Last page of the chapter that holds [pageIndex]: the page before the next chapter start, or
   * the last page of the book. Pages before the first chapter end before it. Null when
   * chapters are not [available] or [pageIndex] is not a page of the book.
   */
  fun lastPageOfChapter(pageIndex: Int): Int? {
    if (!available || pageIndex !in 0 until pageCount) return null
    val next = starts.firstOrNull { it > pageIndex } ?: return pageCount - 1
    return next - 1
  }

  companion object {
    /** Deepest outline level offered as a table-of-contents entry; deeper levels are sub-sections. */
    const val MAX_DEPTH = 3

    /**
     * Chapters of [file] from [engine]'s outline. An outline that cannot be read gives a book
     * without chapters: a missing table of contents never stops the book from being read.
     * [onFailure] receives the read error, so a failed outline can be told apart from a book
     * that has none.
     */
    fun read(
      engine: BookEngine,
      file: File,
      pageCount: Int,
      onFailure: (PageExtractionException) -> Unit = {},
    ): ChapterIndex =
      try {
        ChapterIndex(engine.outline(file), pageCount)
      } catch (e: PageExtractionException) {
        onFailure(e)
        ChapterIndex(emptyList(), pageCount)
      }

    private fun chapterStarts(entries: List<BookOutlineEntry>): List<Int> {
      for (depth in entries.map { it.depth }.distinct().sorted()) {
        val starts = entries.filter { it.depth == depth }.map { it.pageIndex }.distinct().sorted()
        if (starts.size >= 2) return starts
      }
      return emptyList()
    }
  }
}
