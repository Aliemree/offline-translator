package dev.davidv.translator.library.reader

import android.content.Context
import androidx.core.content.edit

/** Reader display settings that outlive a single reading session. */
class ReaderPreferences(
  context: Context,
) {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /** Whether pages are shown with inverted colours. Defaults to off. */
  var nightMode: Boolean
    get() = prefs.getBoolean(KEY_NIGHT_MODE, false)
    set(value) = prefs.edit { putBoolean(KEY_NIGHT_MODE, value) }

  private companion object {
    const val PREFS_NAME = "okumahane_reader"
    const val KEY_NIGHT_MODE = "night_mode"
  }
}
