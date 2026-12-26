package dev.davidv.translator.library.reader

import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.searchFold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** One page that holds the searched words: its 0-based [page] and a short [snippet] around the first match. */
data class SearchHit(
  val page: Int,
  val snippet: String,
)

/**
 * The state of a running search: the [hits] so far, how many pages were [searched] of [pageCount],
 * whether it is [done], whether it stopped at [MAX_HITS][BookSearch.MAX_HITS] ([truncated]), and
 * how many pages could not be read and were [skipped].
 */
data class SearchProgress(
  val hits: List<SearchHit>,
  val searched: Int,
  val pageCount: Int,
  val done: Boolean,
  val truncated: Boolean = false,
  val skipped: Int = 0,
)

/**
 * The book being searched is no longer in the library. [BookSearch] ends the search with it, where
 * any other read failure only skips the pages it hits.
 */
class SearchBookGoneException(
  message: String,
) : Exception(message)

/** The search result the reader went to: the searched [query] and the 0-based [page] it was found on. */
data class SearchMark(
  val query: String,
  val page: Int,
)

/**
 * Searches a book page by page, in reading order. [readPages] returns the text lines of the given
 * pages, the text the pane shows for them; a page that has no text yet (an unrecognized scan) has
 * no lines and is not found. Matching ignores case, the dotted and dotless i, diacritics and
 * repeated white space, as the library search does, and joins a word hyphenated at a line end.
 *
 * The pages are read and compared on [dispatcher], never on the caller's thread. A batch that
 * cannot be read is read again page by page; a page that still fails is skipped and counted, so
 * one damaged page never hides the hits of the others. A [SearchBookGoneException] ends the
 * search with that exception.
 */
class BookSearch(
  private val pageCount: Int,
  private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
  private val readPages: suspend (List<Int>) -> List<List<String>>,
) {
  /** Emits the progress after every batch of pages; a blank query ends at once with no hits. */
  fun search(query: String): Flow<SearchProgress> =
    flow {
      val needle = needleOf(query)
      if (needle.isEmpty()) {
        emit(SearchProgress(emptyList(), 0, pageCount, done = true))
        return@flow
      }
      val hits = ArrayList<SearchHit>()
      var skipped = 0
      var page = 0
      while (page < pageCount) {
        val batch = (page until minOf(pageCount, page + BATCH_PAGES)).toList()
        val texts = readBatch(batch)
        for ((offset, lines) in texts.withIndex()) {
          if (lines == null) {
            skipped++
            continue
          }
          snippet(pageText(lines), needle)?.let { hits += SearchHit(batch[offset], it) }
          if (hits.size >= MAX_HITS) {
            emit(SearchProgress(hits.toList(), batch[offset] + 1, pageCount, done = true, truncated = true, skipped = skipped))
            return@flow
          }
        }
        page += batch.size
        emit(SearchProgress(hits.toList(), page, pageCount, done = page >= pageCount, skipped = skipped))
      }
      if (pageCount == 0) emit(SearchProgress(emptyList(), 0, 0, done = true))
    }.flowOn(dispatcher)

  /** The lines of each page of [batch], or null for a page that could not be read. */
  private suspend fun readBatch(batch: List<Int>): List<List<String>?> =
    try {
      readPages(batch)
    } catch (e: CancellationException) {
      throw e
    } catch (e: SearchBookGoneException) {
      throw e
    } catch (ignored: Exception) {
      // Read again one by one, so only the pages that fail are lost.
      batch.map { index ->
        try {
          readPages(listOf(index)).single()
        } catch (e: CancellationException) {
          throw e
        } catch (e: SearchBookGoneException) {
          throw e
        } catch (ignored: Exception) {
          null
        }
      }
    }

  companion object {
    /** Pages read per native call; small enough that a cancelled search stops soon. */
    const val BATCH_PAGES = 8

    /** A search stops after this many pages with hits. */
    const val MAX_HITS = 200

    /**
     * Characters of one page that are searched. A real page holds a few thousand; a hidden layer
     * far larger than that is cut, so one page never holds the search up for long.
     */
    const val MAX_PAGE_CHARS = 100_000

    /** Characters shown on each side of the match. */
    private const val CONTEXT_CHARS = 40

    /** Hyphens that break a word at a line end: hyphen-minus, soft hyphen and Unicode hyphen. */
    private const val LINE_END_HYPHENS = "-\u00AD\u2010"
    private val WHITE_SPACE = Regex("\\s+")

    /** The folded form of [query] the pages are compared with: trimmed, single-spaced and folded as [fold] folds. */
    internal fun needleOf(query: String): String = fold(query.trim().replace(WHITE_SPACE, " ")).text

    /**
     * The page as one text: lines joined with a space, a word broken by a hyphen at a line end
     * joined again, runs of white space reduced to one space, and at most [MAX_PAGE_CHARS] long.
     */
    internal fun pageText(lines: List<String>): String {
      val joined =
        buildString {
          for (raw in lines) {
            if (length >= MAX_PAGE_CHARS) break
            val line = raw.trim()
            if (line.isNotEmpty()) {
              if (isNotEmpty()) {
                // Only the last character is tested, so joining a page stays linear in its length.
                if (this[length - 1] in LINE_END_HYPHENS) setLength(length - 1) else append(' ')
              }
              append(line)
            }
          }
        }
      return joined.take(MAX_PAGE_CHARS).replace(WHITE_SPACE, " ")
    }

    /**
     * The text around the first match of the folded [needle] in [text], with "…" where it was
     * cut, or null when [text] does not hold it. The match test and the position come from the
     * same folded text, so a page is never counted as a hit without a snippet.
     */
    internal fun snippet(
      text: String,
      needle: String,
    ): String? {
      if (needle.isEmpty()) return null
      val folded = fold(text)
      val at = folded.text.indexOf(needle)
      if (at < 0) return null
      val start = folded.origin[at]
      val end = folded.origin[at + needle.length - 1] + 1
      val from = (start - CONTEXT_CHARS).coerceAtLeast(0)
      val to = (end + CONTEXT_CHARS).coerceAtMost(text.length)
      val prefix = if (from > 0) "…" else ""
      val suffix = if (to < text.length) "…" else ""
      return prefix + text.substring(from, to).trim() + suffix
    }

    /** A folded text and, for each of its characters, the index of the original character it came from. */
    private class Folded(
      val text: String,
      val origin: IntArray,
    )

    /**
     * [text] folded one character at a time with [foldChar]. Pages and queries are both folded
     * this way, so a fold that would depend on the neighbouring letters (the Greek final sigma)
     * folds the same on both sides. A character that folds to nothing, such as a kashida, is dropped.
     */
    private fun fold(text: String): Folded {
      val folded = StringBuilder(text.length)
      var origin = IntArray(text.length + 1)
      var size = 0
      text.forEachIndexed { index, c ->
        for (ch in foldChar(c)) {
          if (size == origin.size) origin = origin.copyOf(size * 2)
          folded.append(ch)
          origin[size++] = index
        }
      }
      return Folded(folded.toString(), origin)
    }

    /**
     * [searchFold] of one character; plain ASCII, most of a Latin page, skips the normalizer. The
     * Greek final sigma folds to the plain sigma, so a word typed with either form is found.
     */
    private fun foldChar(c: Char): String =
      when {
        c == 'I' -> "i"
        c == 'ς' || c == 'Σ' -> "σ"
        c.code < 0x80 -> c.lowercaseChar().toString()
        else -> searchFold(c.toString())
      }

    /** Whether [text] holds [query], compared as [search] compares; a blank query never matches. */
    fun matches(
      text: String,
      query: String,
    ): Boolean {
      val needle = needleOf(query)
      return needle.isNotEmpty() && fold(pageText(listOf(text))).text.contains(needle)
    }

    /**
     * The id of the first sentence of [pane] that holds the words of [mark], or null when the pane
     * shows another page than the result's, is not ready, or holds no such sentence.
     */
    fun foundSegmentId(
      pane: PaneState?,
      mark: SearchMark?,
    ): String? {
      if (mark == null || pane !is PaneState.Ready || pane.pageIndex != mark.page) return null
      val needle = needleOf(mark.query)
      if (needle.isEmpty()) return null
      return pane.segments.firstOrNull { fold(pageText(listOf(it.source))).text.contains(needle) }?.id
    }
  }
}
