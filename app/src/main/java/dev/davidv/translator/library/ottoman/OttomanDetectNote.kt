package dev.davidv.translator.library.ottoman

import android.content.Context
import androidx.core.content.edit

/**
 * Remembers, per book, that the "detected as Ottoman Turkish" note was shown, so it appears once.
 * It is a device preference, not a book setting: it never travels with the book's settings.
 */
class OttomanDetectNote(
  context: Context,
) {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun shown(bookId: String): Boolean = prefs.getBoolean(bookId, false)

  fun markShown(bookId: String) {
    prefs.edit { putBoolean(bookId, true) }
  }

  private companion object {
    const val PREFS_NAME = "ota_detect_note"
  }
}
