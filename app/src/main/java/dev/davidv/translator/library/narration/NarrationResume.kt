package dev.davidv.translator.library.narration

import android.util.Log
import dev.davidv.translator.library.data.ReadingPositionEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where narration of a book resumes from its saved [position]: the saved sentence on the page it
 * starts on, or page 0 when the book has no position.
 *
 * The sentence wins over [ReadingPositionEntity.pageIndex] because the reader and narration share
 * one row: the reader moves the page while keeping the sentence, and narration must still resume
 * at the sentence it last spoke. A sentence that no longer exists on its page (for example after
 * a segmenter change) is handled by the engine, which then starts at that page's first sentence.
 * A position without a sentence id of the `p{page}:s{index}` form resumes at the start of its page.
 */
fun resumePoint(position: ReadingPositionEntity?): NarrationStart {
  if (position == null) return NarrationStart(0, null)
  val segmentId = position.segmentId ?: return NarrationStart(position.pageIndex, null)
  val page = segmentPage(segmentId) ?: return NarrationStart(position.pageIndex, null)
  return NarrationStart(page, segmentId)
}

/**
 * Stores narration positions one at a time in the background, so the narration engine never
 * waits for the database.
 *
 * Only the newest position of each book is kept while a write runs: a later sentence always
 * replaces an earlier one that has not been written yet, and writes never complete out of order.
 * Each write runs to its end even when [scope] is cancelled meanwhile. A failed write is passed
 * to [onFailure] and the writer goes on with the next position; a failure of [onFailure] itself
 * is ignored, so reporting can never stop the writer.
 */
class NarrationPositionWriter(
  scope: CoroutineScope,
  private val onFailure: (bookId: String, error: Exception) -> Unit = { bookId, error ->
    Log.w(TAG, "Narration position of book $bookId was not saved", error)
  },
  private val save: suspend (bookId: String, pageIndex: Int, segmentId: String) -> Unit,
) {
  private class Pending(
    val pageIndex: Int,
    val segmentId: String,
  )

  private val lock = Any()
  private val pending = LinkedHashMap<String, Pending>()
  private val wake = Channel<Unit>(Channel.CONFLATED)

  init {
    scope.launch {
      for (signal in wake) drain()
    }
  }

  /** Queues [segmentId] on [pageIndex] as the position of [bookId]; returns without waiting. */
  fun post(
    bookId: String,
    pageIndex: Int,
    segmentId: String,
  ) {
    synchronized(lock) { pending[bookId] = Pending(pageIndex, segmentId) }
    wake.trySend(Unit)
  }

  /** Drops the position of [bookId] that has not been written yet. */
  fun forget(bookId: String) {
    synchronized(lock) { pending.remove(bookId) }
  }

  private suspend fun drain() {
    while (true) {
      val (bookId, position) =
        synchronized(lock) {
          val iterator = pending.entries.iterator()
          if (!iterator.hasNext()) return
          val entry = iterator.next()
          iterator.remove()
          entry.key to entry.value
        }
      try {
        withContext(NonCancellable) { save(bookId, position.pageIndex, position.segmentId) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        report(bookId, e)
      }
    }
  }

  private fun report(
    bookId: String,
    error: Exception,
  ) {
    try {
      onFailure(bookId, error)
    } catch (ignored: Exception) {
      // Nothing is left to report to; the next position must still be written.
    }
  }

  private companion object {
    const val TAG = "NarrationPositionWriter"
  }
}
