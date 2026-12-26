package dev.davidv.translator.library.pdf

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** A decrypted copy of a password-protected PDF, readable at [path] until [close]; no file name leads to it. */
interface UnlockedPdf : Closeable {
  val path: File
}

sealed interface UnlockResult {
  data class Unlocked(
    val pdf: UnlockedPdf,
  ) : UnlockResult

  data object WrongPassword : UnlockResult

  /** The file could not be read or its copy could not be made. */
  data object Failed : UnlockResult
}

/** Opens PDFs that need a user password. Calls block; callers run them off the main thread. */
interface PdfUnlocker {
  /** True when [file] opens only with a user password; false for a file that cannot be read. */
  fun needsPassword(file: File): Boolean

  /** Opens [file] with [password]. The password is used for this call only and is not kept. */
  fun unlock(
    file: File,
    password: String,
  ): UnlockResult
}

/**
 * The password-protected books opened in this process. An open book is a decrypted copy
 * ([UnlockedPdf]) that lives only as long as this process holds it; the password is never stored,
 * so a new process asks for it again.
 *
 * [relock] ends access when the reader leaves the book: the next opening asks for the password
 * again. The change listeners drop every reader of the copy first (open documents, page text
 * sources); the copy itself is closed only after [closeDelayMs], so work that still runs on it
 * ends on the same content and never on a descriptor number the process has since reused. A book
 * that [inUse] reports, such as one being narrated, stays open.
 */
class BookUnlocks(
  private val scope: CoroutineScope,
  private val closeDelayMs: Long = CLOSE_DELAY_MS,
  private val inUse: (bookId: String) -> Boolean = { false },
) {
  private val lock = Any()
  private val open = HashMap<String, UnlockedPdf>()
  private val listeners = CopyOnWriteArrayList<suspend (bookId: String) -> Unit>()

  /**
   * Calls [listener] whenever the file a book is read from changes: after it is unlocked, so state
   * read from the encrypted file is dropped, and after it is relocked, before its copy is closed.
   */
  fun addChangeListener(listener: suspend (bookId: String) -> Unit) {
    listeners += listener
  }

  /** Where the open copy of [bookId] is read, or null when the book is not unlocked. */
  fun path(bookId: String): File? = synchronized(lock) { open[bookId]?.path }

  fun isUnlocked(bookId: String): Boolean = synchronized(lock) { bookId in open }

  /** Makes [pdf] the open copy of [bookId]; a copy opened before is relocked. */
  suspend fun adopt(
    bookId: String,
    pdf: UnlockedPdf,
  ) {
    val previous = synchronized(lock) { open.put(bookId, pdf) }
    listeners.forEach { it(bookId) }
    previous?.let(::closeLater)
  }

  /** Ends access to [bookId] unless [inUse] holds it; see the class description. */
  suspend fun relock(bookId: String) {
    if (inUse(bookId)) return
    forget(bookId)
  }

  /** Ends access to [bookId] whatever uses it, as when the book leaves the library. */
  suspend fun forget(bookId: String) {
    val pdf = synchronized(lock) { open.remove(bookId) } ?: return
    retire(bookId, pdf)
  }

  private suspend fun retire(
    bookId: String,
    pdf: UnlockedPdf,
  ) {
    listeners.forEach { it(bookId) }
    closeLater(pdf)
  }

  private fun closeLater(pdf: UnlockedPdf) {
    scope.launch {
      delay(closeDelayMs)
      runCatching { pdf.close() }
    }
  }

  companion object {
    /** Time a relocked copy stays readable for work that started on it before the relock. */
    const val CLOSE_DELAY_MS = 60_000L
  }
}
