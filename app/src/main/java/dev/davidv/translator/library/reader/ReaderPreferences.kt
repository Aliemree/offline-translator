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

  /** How pages are sized at zoom 1. Defaults to [FitMode.Width]; an unknown stored value reads as the default. */
  var fitMode: FitMode
    get() = prefs.getString(KEY_FIT_MODE, null)?.let { stored -> FitMode.entries.firstOrNull { it.name == stored } } ?: FitMode.Width
    set(value) = prefs.edit { putString(KEY_FIT_MODE, value.name) }

  private companion object {
    const val PREFS_NAME = "okumahane_reader"
    const val KEY_NIGHT_MODE = "night_mode"
    const val KEY_FIT_MODE = "fit_mode"
  }
}
