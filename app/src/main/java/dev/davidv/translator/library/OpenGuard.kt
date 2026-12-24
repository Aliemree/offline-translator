package dev.davidv.translator.library

import android.content.SharedPreferences

/**
 * Detects a book whose opening ended the process, so the app does not open it again by itself.
 *
 * [markOpening] writes the book id synchronously before the PDF is touched; the first drawn page
 * ([markRendered]) or leaving the reader ([markClosed]) removes it. An id still stored when the
 * next process starts therefore means the last opening never reached a drawn page: native code
 * crashed or the process was killed while opening. That id is read once, at construction, and
 * reported by [crashedLastTime] until the reader dismisses it or the book draws a page.
 */
class OpenGuard(
  private val prefs: SharedPreferences,
) {
  private val leftOver: String? = prefs.getString(KEY_OPENING, null)

  @Volatile private var dismissed = false

  // The id this process wrote; lets the per-page render callback skip storage reads.
  @Volatile private var opening: String? = null

  /** Records that [bookId] is being opened. Written with commit so a crash right after keeps it. */
  fun markOpening(bookId: String) {
    opening = bookId
    prefs.edit().putString(KEY_OPENING, bookId).commit()
  }

  /** A page of [bookId] was drawn: its opening succeeded. Cheap to call for every page. */
  fun markRendered(bookId: String) {
    if (bookId == leftOver) dismissed = true
    clear(bookId)
  }

  /** The reader of [bookId] closed; leaving before a page was drawn is not a crash. */
  fun markClosed(bookId: String) = clear(bookId)

  /** The book whose opening ended the previous process, or null. */
  fun crashedLastTime(): String? = if (dismissed) null else leftOver

  /** False for the book of [crashedLastTime]: it opens only when the reader asks for it. */
  fun mayAutoOpen(bookId: String): Boolean = bookId != crashedLastTime()

  /** The reader saw the notice; [crashedLastTime] is null from now on, also in later processes. */
  fun dismiss() {
    dismissed = true
    // The stored flag goes too, so the next process does not ask again; a book opening now keeps its own.
    if (opening == null && leftOver != null && prefs.getString(KEY_OPENING, null) == leftOver) {
      prefs.edit().remove(KEY_OPENING).apply()
    }
  }

  private fun clear(bookId: String) {
    if (opening != bookId) return
    opening = null
    if (prefs.getString(KEY_OPENING, null) == bookId) prefs.edit().remove(KEY_OPENING).apply()
  }

  private companion object {
    const val KEY_OPENING = "opening_book"
  }
}
