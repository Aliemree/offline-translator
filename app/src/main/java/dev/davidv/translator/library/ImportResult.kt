package dev.davidv.translator.library

/** Outcome of importing a PDF into the library. */
sealed interface ImportResult {
  data class Imported(
    val bookId: String,
  ) : ImportResult

  /** A book with identical content already exists; [bookId] is that book. */
  data class AlreadyInLibrary(
    val bookId: String,
  ) : ImportResult

  data object NotPdf : ImportResult

  data object PasswordProtected : ImportResult

  data object Unreadable : ImportResult

  data object InsufficientStorage : ImportResult

  data class Failed(
    val cause: Throwable,
  ) : ImportResult
}
