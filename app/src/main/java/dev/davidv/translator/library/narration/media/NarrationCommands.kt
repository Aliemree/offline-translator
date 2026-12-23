package dev.davidv.translator.library.narration.media

import android.os.Bundle
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.SleepChoice

/**
 * What became of a narration request: carried out, refused because something keeps narration
 * paused (the live camera), refused because audio focus was not granted, or not delivered or
 * rejected for another reason.
 */
enum class NarrationRequestResult { ACCEPTED, BLOCKED, NO_FOCUS, FAILED }

/**
 * The narration commands that the media session accepts beyond the standard player commands, and
 * the argument bundles they carry. Senders build arguments with the `*Args` functions and the
 * session reads them back with the matching `read*` functions, so both sides use one format.
 */
object NarrationCommands {
  const val PREVIOUS_PAGE = "dev.aliemree.okumahane.narration.PREVIOUS_PAGE"
  const val NEXT_PAGE = "dev.aliemree.okumahane.narration.NEXT_PAGE"
  const val START = "dev.aliemree.okumahane.narration.START"
  const val SEEK = "dev.aliemree.okumahane.narration.SEEK"
  const val SLEEP = "dev.aliemree.okumahane.narration.SLEEP"
  const val NEXT_SENTENCE = "dev.aliemree.okumahane.narration.NEXT_SENTENCE"
  const val PREVIOUS_SENTENCE = "dev.aliemree.okumahane.narration.PREVIOUS_SENTENCE"

  const val KEY_BOOK_ID = "bookId"
  const val KEY_PAGE = "pageIndex"
  const val KEY_SEGMENT = "segmentId"

  /** One of [SLEEP_MINUTES], [SLEEP_PAGE], [SLEEP_CHAPTER] or [SLEEP_OFF]. */
  const val KEY_SLEEP_KIND = "sleepKind"
  const val KEY_SLEEP_MINUTES = "minutes"

  const val SLEEP_MINUTES = "minutes"
  const val SLEEP_PAGE = "page"
  const val SLEEP_CHAPTER = "chapter"
  const val SLEEP_OFF = "off"

  val previousPage = SessionCommand(PREVIOUS_PAGE, Bundle.EMPTY)
  val nextPage = SessionCommand(NEXT_PAGE, Bundle.EMPTY)
  val start = SessionCommand(START, Bundle.EMPTY)
  val seek = SessionCommand(SEEK, Bundle.EMPTY)
  val sleep = SessionCommand(SLEEP, Bundle.EMPTY)
  val nextSentence = SessionCommand(NEXT_SENTENCE, Bundle.EMPTY)
  val previousSentence = SessionCommand(PREVIOUS_SENTENCE, Bundle.EMPTY)

  val all: List<SessionCommand> = listOf(previousPage, nextPage, start, seek, sleep, nextSentence, previousSentence)

  /** The commands behind the notification's page buttons; any connected controller may send them. */
  val pageCommands: List<SessionCommand> = listOf(previousPage, nextPage)

  /** A start request: a book and the place to start at, or null to resume where it stopped. */
  data class StartRequest(
    val bookId: String,
    val at: NarrationStart?,
  )

  /** A sleep timer request; [choice] null turns the timer off. */
  data class SleepRequest(
    val choice: SleepChoice?,
  )

  fun startArgs(
    bookId: String,
    at: NarrationStart?,
  ): Bundle =
    Bundle().apply {
      putString(KEY_BOOK_ID, bookId)
      if (at != null) putStart(at)
    }

  fun seekArgs(at: NarrationStart): Bundle = Bundle().apply { putStart(at) }

  fun sleepArgs(choice: SleepChoice?): Bundle =
    Bundle().apply {
      when (choice) {
        null -> putString(KEY_SLEEP_KIND, SLEEP_OFF)
        is SleepChoice.Minutes -> {
          putString(KEY_SLEEP_KIND, SLEEP_MINUTES)
          putInt(KEY_SLEEP_MINUTES, choice.minutes)
        }
        SleepChoice.EndOfPage -> putString(KEY_SLEEP_KIND, SLEEP_PAGE)
        SleepChoice.EndOfChapter -> putString(KEY_SLEEP_KIND, SLEEP_CHAPTER)
      }
    }

  /** The start request in [args], or null when it names no book. */
  fun readStart(args: Bundle): StartRequest? {
    val bookId = args.getString(KEY_BOOK_ID)?.takeIf { it.isNotEmpty() } ?: return null
    return StartRequest(bookId, readPlace(args))
  }

  /** The place in [args], or null when it has no valid page. */
  fun readSeek(args: Bundle): NarrationStart? = readPlace(args)

  /** The sleep request in [args], or null when its kind or minutes are not ones the app offers. */
  fun readSleep(args: Bundle): SleepRequest? =
    when (args.getString(KEY_SLEEP_KIND)) {
      SLEEP_OFF -> SleepRequest(null)
      SLEEP_PAGE -> SleepRequest(SleepChoice.EndOfPage)
      SLEEP_CHAPTER -> SleepRequest(SleepChoice.EndOfChapter)
      SLEEP_MINUTES -> {
        val minutes = args.getInt(KEY_SLEEP_MINUTES, -1)
        if (minutes in SleepChoice.Minutes.CHOICES) SleepRequest(SleepChoice.Minutes(minutes)) else null
      }
      else -> null
    }

  /** The session result code that reports [result] of a start or seek. */
  fun resultCode(result: NarrationRequestResult): Int =
    when (result) {
      NarrationRequestResult.ACCEPTED -> SessionResult.RESULT_SUCCESS
      NarrationRequestResult.BLOCKED -> SessionError.ERROR_PERMISSION_DENIED
      NarrationRequestResult.NO_FOCUS -> SessionError.ERROR_INVALID_STATE
      NarrationRequestResult.FAILED -> SessionError.ERROR_UNKNOWN
    }

  /** What a session result code from [resultCode] means; any other failure is [NarrationRequestResult.FAILED]. */
  fun requestResult(code: Int): NarrationRequestResult =
    when (code) {
      SessionResult.RESULT_SUCCESS -> NarrationRequestResult.ACCEPTED
      SessionError.ERROR_PERMISSION_DENIED -> NarrationRequestResult.BLOCKED
      SessionError.ERROR_INVALID_STATE -> NarrationRequestResult.NO_FOCUS
      else -> NarrationRequestResult.FAILED
    }

  private fun Bundle.putStart(at: NarrationStart) {
    putInt(KEY_PAGE, at.pageIndex)
    if (at.segmentId != null) putString(KEY_SEGMENT, at.segmentId)
  }

  private fun readPlace(args: Bundle): NarrationStart? {
    val page = args.getInt(KEY_PAGE, -1)
    if (page < 0) return null
    return NarrationStart(page, args.getString(KEY_SEGMENT))
  }
}
