package dev.davidv.translator.library

import android.content.SharedPreferences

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
 * never ended: native code crashed or the process was killed inside it. That id is read once, at
 * construction, and reported by [crashedLastTime] until the reader dismisses it or the same stage
 * of the book succeeds again.
 */
class OpenGuard(
  private val prefs: SharedPreferences,
) {
  private val leftOverOpening: String? = prefs.getString(KEY_OPENING, null)
  private val leftOverWork: String? = prefs.getStringSet(KEY_WORKING, null)?.minOrNull()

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
   * Runs [block], a native text call (extraction, outline, OCR) for [bookId], with the book's id
   * stored for its duration. The first call of a book is written with commit, so a native crash
   * inside it keeps the id; the last one to end removes it.
   */
  fun <T> duringNativeWork(
    bookId: String,
    block: () -> T,
  ): T {
    synchronized(workLock) {
      val calls = working[bookId] ?: 0
      working[bookId] = calls + 1
      if (calls == 0) prefs.edit().putStringSet(KEY_WORKING, HashSet(working.keys)).commit()
    }
    var finished = false
    try {
      return block().also { finished = true }
    } finally {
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
      if (finished && bookId == leftOver && leftOver != leftOverOpening) dismissed = true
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
