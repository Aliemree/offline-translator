package dev.davidv.translator.library.narration

import android.content.Context
import android.content.SharedPreferences

/**
 * Narration choices kept on the device across sessions, apart from the per-book settings in the
 * database: whether the reader turns pages with narration, what leaving a narrated book does and
 * which book was narrated last (for resuming playback from a headset or the lock screen after the
 * app was closed).
 */
class NarrationPreferences(
  private val prefs: SharedPreferences,
) {
  constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

  /** True when the reader follows narration to the page being read; on by default. */
  var autoPageTurn: Boolean
    get() = prefs.getBoolean(KEY_AUTO_PAGE_TURN, true)
    set(value) {
      prefs.edit().putBoolean(KEY_AUTO_PAGE_TURN, value).apply()
    }

  /** What leaving the reader of a book being narrated does; [NarrationExitChoice.ASK] by default and for an unknown stored value. */
  var exitChoice: NarrationExitChoice
    get() {
      val stored = prefs.getString(KEY_EXIT_CHOICE, null)
      return NarrationExitChoice.entries.firstOrNull { it.name == stored } ?: NarrationExitChoice.ASK
    }
    set(value) {
      prefs.edit().putString(KEY_EXIT_CHOICE, value.name).apply()
    }

  /** The book narrated last, or null when none was narrated or it was deleted. */
  var lastBookId: String?
    get() = prefs.getString(KEY_LAST_BOOK, null)
    set(value) {
      val editor = prefs.edit()
      if (value == null) editor.remove(KEY_LAST_BOOK) else editor.putString(KEY_LAST_BOOK, value)
      editor.apply()
    }

  /** Narration of [bookId] reached the end of the book; [segmentId] is the last sentence heard. */
  data class Finished(
    val bookId: String,
    val segmentId: String,
  )

  /** The book whose narration last reached its end, or null; such a book is heard again from its start. */
  var finished: Finished?
    get() {
      val bookId = prefs.getString(KEY_FINISHED_BOOK, null) ?: return null
      val segmentId = prefs.getString(KEY_FINISHED_SEGMENT, null) ?: return null
      return Finished(bookId, segmentId)
    }
    set(value) {
      val editor = prefs.edit()
      if (value == null) {
        editor.remove(KEY_FINISHED_BOOK).remove(KEY_FINISHED_SEGMENT)
      } else {
        editor.putString(KEY_FINISHED_BOOK, value.bookId).putString(KEY_FINISHED_SEGMENT, value.segmentId)
      }
      editor.apply()
    }

  private companion object {
    const val PREFS_NAME = "okumahane_narration"
    const val KEY_AUTO_PAGE_TURN = "auto_page_turn"
    const val KEY_EXIT_CHOICE = "exit_choice"
    const val KEY_LAST_BOOK = "last_book_id"
    const val KEY_FINISHED_BOOK = "finished_book_id"
    const val KEY_FINISHED_SEGMENT = "finished_segment_id"
  }
}

/** What leaving the reader does while that book is being narrated. */
enum class NarrationExitChoice {
  /** The reader asks each time. */
  ASK,

  /** Narration goes on in the background. */
  CONTINUE,

  /** Narration is paused at the current sentence, which stays saved. */
  STOP,
}
