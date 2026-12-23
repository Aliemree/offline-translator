package dev.davidv.translator.library.narration

import android.content.Context

/**
 * Narration choices kept on the device across sessions, apart from the per-book settings in the
 * database: whether the reader turns pages with narration and which book was narrated last (for
 * resuming playback from a headset or the lock screen after the app was closed).
 */
class NarrationPreferences(
  context: Context,
) {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /** True when the reader follows narration to the page being read; on by default. */
  var autoPageTurn: Boolean
    get() = prefs.getBoolean(KEY_AUTO_PAGE_TURN, true)
    set(value) {
      prefs.edit().putBoolean(KEY_AUTO_PAGE_TURN, value).apply()
    }

  /** The book narrated last, or null when none was narrated or it was deleted. */
  var lastBookId: String?
    get() = prefs.getString(KEY_LAST_BOOK, null)
    set(value) {
      val editor = prefs.edit()
      if (value == null) editor.remove(KEY_LAST_BOOK) else editor.putString(KEY_LAST_BOOK, value)
      editor.apply()
    }

  private companion object {
    const val PREFS_NAME = "okumahane_narration"
    const val KEY_AUTO_PAGE_TURN = "auto_page_turn"
    const val KEY_LAST_BOOK = "last_book_id"
  }
}
