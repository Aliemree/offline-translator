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

  /** Text size factor of the translation pane, one of [PaneDisplay.TEXT_SCALES]. */
  var paneTextScale: Float
    get() = PaneDisplay.nearestScale(prefs.getFloat(KEY_PANE_TEXT_SCALE, PaneDisplay.DEFAULT_TEXT_SCALE))
    set(value) = prefs.edit { putFloat(KEY_PANE_TEXT_SCALE, PaneDisplay.nearestScale(value)) }

  /** Share of the width the page takes beside the pane. */
  var rowShare: Float
    get() = PaneDisplay.clampShare(prefs.getFloat(KEY_ROW_SHARE, PaneDisplay.DEFAULT_ROW_SHARE), PaneDisplay.DEFAULT_ROW_SHARE)
    set(value) = prefs.edit { putFloat(KEY_ROW_SHARE, PaneDisplay.clampShare(value, PaneDisplay.DEFAULT_ROW_SHARE)) }

  /** Share of the height the page takes above the pane. */
  var columnShare: Float
    get() = PaneDisplay.clampShare(prefs.getFloat(KEY_COLUMN_SHARE, PaneDisplay.DEFAULT_COLUMN_SHARE), PaneDisplay.DEFAULT_COLUMN_SHARE)
    set(value) = prefs.edit { putFloat(KEY_COLUMN_SHARE, PaneDisplay.clampShare(value, PaneDisplay.DEFAULT_COLUMN_SHARE)) }

  /** Whether the "OCR would read this book better" suggestion was already handled for [bookId]. */
  fun ocrPromptDone(bookId: String): Boolean = bookId in prefs.getStringSet(KEY_OCR_PROMPT_DONE, null).orEmpty()

  fun markOcrPromptDone(bookId: String) {
    // The returned set must not be modified, so a copy is stored.
    val done = prefs.getStringSet(KEY_OCR_PROMPT_DONE, null).orEmpty() + bookId
    prefs.edit { putStringSet(KEY_OCR_PROMPT_DONE, done) }
  }

  private companion object {
    const val PREFS_NAME = "okumahane_reader"
    const val KEY_NIGHT_MODE = "night_mode"
    const val KEY_FIT_MODE = "fit_mode"
    const val KEY_OCR_PROMPT_DONE = "ocr_prompt_done"
    const val KEY_PANE_TEXT_SCALE = "pane_text_scale"
    const val KEY_ROW_SHARE = "row_share"
    const val KEY_COLUMN_SHARE = "column_share"
  }
}
