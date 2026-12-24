package dev.davidv.translator.library.ui

import androidx.annotation.StringRes
import dev.davidv.translator.R
import dev.davidv.translator.library.ImportResult

/** The message that explains [result] to the reader, or null when nothing needs to be said. */
@StringRes
fun messageFor(result: ImportResult): Int? =
  when (result) {
    is ImportResult.Imported -> if (result.manyPages) R.string.library_warn_many_pages else null
    is ImportResult.AlreadyInLibrary -> R.string.library_already_added
    ImportResult.NotPdf -> R.string.library_error_not_pdf
    ImportResult.PasswordProtected -> R.string.library_error_password
    ImportResult.Unreadable -> R.string.library_error_unreadable
    ImportResult.InsufficientStorage -> R.string.library_error_storage
    ImportResult.TooLarge -> R.string.library_error_too_large
    is ImportResult.Failed -> R.string.library_error_failed
  }
