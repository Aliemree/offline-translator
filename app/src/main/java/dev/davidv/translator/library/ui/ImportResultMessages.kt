package dev.davidv.translator.library.ui

import androidx.annotation.StringRes
import dev.davidv.translator.R
import dev.davidv.translator.errors.ErrorAction
import dev.davidv.translator.errors.toUserError
import dev.davidv.translator.library.ImportResult

/**
 * The message that explains [result] to the reader, or null when nothing needs to be said. Every
 * failure and warning comes from the error catalog; a book already in the library is not an error.
 */
@StringRes
fun messageFor(result: ImportResult): Int? =
  when (result) {
    is ImportResult.AlreadyInLibrary -> R.string.library_already_added
    else -> result.toUserError()?.message
  }

/**
 * The button the import message for [result] carries, or null. Only an action that does more than
 * close the message is offered: a full disk opens the storage settings.
 */
fun importMessageAction(result: ImportResult): ErrorAction? =
  result.toUserError()?.actions?.firstOrNull()?.takeIf { it == ErrorAction.OPEN_STORAGE }
