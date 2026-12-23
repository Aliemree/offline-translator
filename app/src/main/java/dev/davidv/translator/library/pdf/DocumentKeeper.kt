package dev.davidv.translator.library.pdf

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps one lease per book from [documents] while background work uses the book, so consecutive
 * pages render from one open document. The lease is released [idleMillis] after its last user
 * finished, or at once by [evict].
 */
class DocumentKeeper(
  private val documents: SharedDocuments,
  private val scope: CoroutineScope,
  private val idleMillis: Long = DEFAULT_IDLE_MILLIS,
) {
  private class Kept(
    val lease: PdfDocumentHandle,
  ) {
    var users = 0
    var closer: Job? = null
  }

  private val lock = Mutex()
  private val kept = HashMap<String, Kept>()

  /**
   * Runs [block] with the book's document.
   *
   * @throws DocumentUnavailableException when the book cannot be opened.
   */
  suspend fun <T> use(
    bookId: String,
    block: suspend (PdfDocumentHandle) -> T,
  ): T {
    val entry = reuse(bookId) ?: keepNew(bookId)
    try {
      return block(entry.lease)
    } finally {
      withContext(NonCancellable) {
        lock.withLock {
          entry.users--
          if (entry.users == 0 && kept[bookId] === entry) entry.closer = scope.launch { closeWhenIdle(bookId, entry) }
        }
      }
    }
  }

  private suspend fun reuse(bookId: String): Kept? =
    lock.withLock {
      kept[bookId]?.also {
        it.closer?.cancel()
        it.closer = null
        it.users++
      }
    }

  /**
   * Opens the book outside the keeper lock, so a slow open of one book never delays another.
   * When another caller kept the same book meanwhile, that entry is used and this lease released.
   */
  private suspend fun keepNew(bookId: String): Kept {
    val opened = documents.acquire(bookId) as? PdfOpenResult.Opened ?: throw DocumentUnavailableException(bookId)
    // Not cancellable: the new lease must end up either kept or closed.
    val (entry, duplicate) =
      withContext(NonCancellable) {
        lock.withLock {
          val existing = kept[bookId]
          if (existing != null) {
            existing.closer?.cancel()
            existing.closer = null
            existing.users++
            existing to opened.document
          } else {
            val created = Kept(opened.document).apply { users = 1 }
            kept[bookId] = created
            created to null
          }
        }
      }
    duplicate?.close()
    return entry
  }

  /** Releases the book's kept lease now; a render that already started still completes. */
  suspend fun evict(bookId: String) {
    val entry = lock.withLock { kept.remove(bookId)?.also { it.closer?.cancel() } } ?: return
    entry.lease.close()
  }

  private suspend fun closeWhenIdle(
    bookId: String,
    entry: Kept,
  ) {
    delay(idleMillis)
    val idle = lock.withLock { (entry.users == 0 && kept[bookId] === entry).also { if (it) kept.remove(bookId) } }
    if (idle) entry.lease.close()
  }

  companion object {
    const val DEFAULT_IDLE_MILLIS = 30_000L
  }
}

class DocumentUnavailableException(
  bookId: String,
) : Exception("book $bookId could not be opened")
