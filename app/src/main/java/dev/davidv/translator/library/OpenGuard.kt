package dev.davidv.translator.library

import android.content.SharedPreferences
import dev.davidv.translator.library.text.NativeCallWatch
import dev.davidv.translator.library.text.around

/**
 * Detects a book whose opening or native text work ended the process, so the app does not open
 * it again by itself.
 *
 * Two stored flags cover the two native stages of reading a book:
 * - [markOpening] writes the book id synchronously before the PDF is touched; the first drawn
 *   page ([markRendered]) or leaving the reader ([markClosed]) removes it;
 * - [duringNativeWork] stores the book id while its text extraction or OCR runs in native code
 *   (MuPDF, the OCR engines), where a crash is not caught; the id is removed when the call ends.
 *
 * An id still stored when the next process starts therefore means a native stage of that book
 * never ended: native code crashed or the process was killed inside it. [lastExit] tells the two
 * apart where the system records it: after an exit that is not a crash (a low-memory kill in the
 * background, force-stop, an app update) the stored ids are dropped; after a crash, or when the
 * cause is unknown (API 23-29, no record), they are kept. That id is read once, at construction,
 * and reported by [crashedLastTime] until the reader dismisses it or the same stage of the book
 * succeeds again.
 */
class OpenGuard(
  private val prefs: SharedPreferences,
  lastExit: LastExit = LastExit.UNKNOWN,
) {
  init {
    if (lastExit == LastExit.NOT_A_CRASH) prefs.edit().remove(KEY_OPENING).remove(KEY_WORKING).apply()
  }

  private val counts = lastExit != LastExit.NOT_A_CRASH
  private val leftOverOpening: String? = if (counts) prefs.getString(KEY_OPENING, null) else null
  private val leftOverWork: String? = if (counts) prefs.getStringSet(KEY_WORKING, null)?.minOrNull() else null

  // An interrupted opening is the more direct cause, so it is reported first.
  private val leftOver: String? = leftOverOpening ?: leftOverWork

  @Volatile private var dismissed = false

  // The id this process wrote; lets the per-page render callback skip storage reads.
  @Volatile private var opening: String? = null

  // Books with native work running now, with the number of calls each.
  private val workLock = Any()
  private val working = HashMap<String, Int>()

  /** Records that [bookId] is being opened. Written with commit so a crash right after keeps it. */
  fun markOpening(bookId: String) {
    opening = bookId
    prefs.edit().putString(KEY_OPENING, bookId).commit()
  }

  /** A page of [bookId] was drawn: its opening succeeded. Cheap to call for every page. */
  fun markRendered(bookId: String) {
    if (bookId == leftOver && leftOver == leftOverOpening) dismissed = true
    clear(bookId)
  }

  /** The reader of [bookId] closed; leaving before a page was drawn is not a crash. */
  fun markClosed(bookId: String) = clear(bookId)

  /**
   * Runs [block], a native text call (extraction, outline, OCR) for [bookId], on this thread with
   * the book's id stored for its duration; see [nativeCall].
   */
  fun <T> duringNativeWork(
    bookId: String,
    block: () -> T,
  ): T = nativeCall(bookId).around(block)

  /**
   * A watch for one native text call of [bookId], reported by the thread that makes the call. The
   * id is stored from [NativeCallWatch.started] to [NativeCallWatch.ended]; the first running call
   * of a book writes it with commit, so a native crash inside it keeps the id, and the last one to
   * end removes it. A call that completes clears a notice left by the same stage of this book.
   */
  fun nativeCall(bookId: String): NativeCallWatch =
    object : NativeCallWatch {
      override fun started() {
        synchronized(workLock) {
          val calls = working[bookId] ?: 0
          working[bookId] = calls + 1
          if (calls == 0) prefs.edit().putStringSet(KEY_WORKING, HashSet(working.keys)).commit()
        }
      }

      override fun ended(completed: Boolean) {
        synchronized(workLock) {
          val calls = (working[bookId] ?: 1) - 1
          if (calls > 0) {
            working[bookId] = calls
          } else {
            working.remove(bookId)
            storeWorking()
          }
        }
        // The same native stage that ended the last process completed: the book reads again.
        if (completed && bookId == leftOver && leftOver != leftOverOpening) dismissed = true
      }
    }

  /** The book whose opening or native text work ended the previous process, or null. */
  fun crashedLastTime(): String? = if (dismissed) null else leftOver

  /** False for the book of [crashedLastTime]: it opens only when the reader asks for it. */
  fun mayAutoOpen(bookId: String): Boolean = bookId != crashedLastTime()

  /** The reader saw the notice; [crashedLastTime] is null from now on, also in later processes. */
  fun dismiss() {
    dismissed = true
    // The stored flags go too, so the next process does not ask again; a book opening or being
    // read now keeps its own.
    if (opening == null && leftOverOpening != null && prefs.getString(KEY_OPENING, null) == leftOverOpening) {
      prefs.edit().remove(KEY_OPENING).apply()
    }
    synchronized(workLock) { storeWorking() }
  }

  private fun storeWorking() {
    if (working.isEmpty()) {
      prefs.edit().remove(KEY_WORKING).apply()
    } else {
      prefs.edit().putStringSet(KEY_WORKING, HashSet(working.keys)).apply()
    }
  }

  private fun clear(bookId: String) {
    if (opening != bookId) return
    opening = null
    if (prefs.getString(KEY_OPENING, null) == bookId) prefs.edit().remove(KEY_OPENING).apply()
  }

  private companion object {
    const val KEY_OPENING = "opening_book"
    const val KEY_WORKING = "native_work_books"
  }
}
