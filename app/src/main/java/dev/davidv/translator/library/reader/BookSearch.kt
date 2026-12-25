package dev.davidv.translator.library.reader

import dev.davidv.translator.searchFold
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** One page that holds the searched words: its 0-based [page] and a short [snippet] around the first match. */
data class SearchHit(
  val page: Int,
  val snippet: String,
)

/**
 * The state of a running search: the [hits] so far, how many pages were [searched] of [pageCount],
 * whether it is [done], and whether it stopped at [MAX_HITS] ([truncated]).
 */
data class SearchProgress(
  val hits: List<SearchHit>,
  val searched: Int,
  val pageCount: Int,
  val done: Boolean,
  val truncated: Boolean = false,
)

/**
 * Searches the text layer of a book page by page, in reading order. [readPages] returns the text
 * lines of the given pages; a page without a text layer (an unrecognized scan) has no lines and is
 * not found. Matching ignores case, the dotted and dotless i and diacritics, as the library search
 * does, and joins a word hyphenated at a line end.
 */
class BookSearch(
  private val pageCount: Int,
  private val readPages: suspend (List<Int>) -> List<List<String>>,
) {
  /** Emits the progress after every batch of pages; a blank query ends at once with no hits. */
  fun search(query: String): Flow<SearchProgress> =
    flow {
      val needle = searchFold(query.trim())
      if (needle.isEmpty()) {
        emit(SearchProgress(emptyList(), 0, pageCount, done = true))
        return@flow
      }
      val hits = ArrayList<SearchHit>()
      var page = 0
      while (page < pageCount) {
        val batch = (page until minOf(pageCount, page + BATCH_PAGES)).toList()
        val texts = readPages(batch)
        for ((offset, lines) in texts.withIndex()) {
          snippet(pageText(lines), needle)?.let { hits += SearchHit(batch[offset], it) }
          if (hits.size >= MAX_HITS) {
            emit(SearchProgress(hits.toList(), batch[offset] + 1, pageCount, done = true, truncated = true))
            return@flow
          }
        }
        page += batch.size
        emit(SearchProgress(hits.toList(), page, pageCount, done = page >= pageCount))
      }
      if (pageCount == 0) emit(SearchProgress(emptyList(), 0, 0, done = true))
    }

  companion object {
    /** Pages read per native call; small enough that a cancelled search stops soon. */
    const val BATCH_PAGES = 8

    /** A search stops after this many pages with hits. */
    const val MAX_HITS = 200

    /** Characters shown on each side of the match. */
    private const val CONTEXT_CHARS = 40

    private val HYPHEN_AT_END = Regex("[-­‐]$")

    /**
     * The page as one text: lines joined with a space, a word broken by a hyphen at a line end
     * joined again, and runs of white space reduced to one space.
     */
    internal fun pageText(lines: List<String>): String =
      buildString {
        for (raw in lines) {
          val line = raw.trim()
          if (line.isEmpty()) continue
          if (isNotEmpty()) {
            if (HYPHEN_AT_END.containsMatchIn(this)) setLength(length - 1) else append(' ')
          }
          append(line)
        }
      }.replace(Regex("\\s+"), " ")

    /**
     * The text around the first match of the folded [needle] in [text], with "…" where it was
     * cut, or null when [text] does not hold it.
     */
    internal fun snippet(
      text: String,
      needle: String,
    ): String? {
      // Folding keeps one character per character for the letters a book uses, so positions in
      // the folded text are positions in the original; a character that folds to more is kept.
      val folded = StringBuilder(text.length)
      val origin = ArrayList<Int>(text.length)
      text.forEachIndexed { index, c ->
        val f = searchFold(c.toString())
        for (ch in f) {
          folded.append(ch)
          origin += index
        }
      }
      val at = folded.indexOf(needle)
      if (at < 0) return null
      val start = origin[at]
      val end = origin[at + needle.length - 1] + 1
      val from = (start - CONTEXT_CHARS).coerceAtLeast(0)
      val to = (end + CONTEXT_CHARS).coerceAtMost(text.length)
      val prefix = if (from > 0) "…" else ""
      val suffix = if (to < text.length) "…" else ""
      return prefix + text.substring(from, to).trim() + suffix
    }

    /** Whether [text] holds [query], compared as [search] compares; a blank query never matches. */
    fun matches(
      text: String,
      query: String,
    ): Boolean {
      val needle = searchFold(query.trim())
      return needle.isNotEmpty() && snippet(pageText(listOf(text)), needle) != null
    }
  }
}
