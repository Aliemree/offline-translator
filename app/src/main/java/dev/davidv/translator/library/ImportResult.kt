package dev.davidv.translator.library

/** Outcome of importing a PDF into the library. */
sealed interface ImportResult {
  /** [manyPages] is true above [PAGE_WARN_COUNT] pages: the book may open and read slowly. */
  data class Imported(
    val bookId: String,
    val manyPages: Boolean = false,
  ) : ImportResult

  /** A book with identical content already exists; [bookId] is that book. */
  data class AlreadyInLibrary(
    val bookId: String,
  ) : ImportResult

  data object NotPdf : ImportResult

  data object PasswordProtected : ImportResult

  data object Unreadable : ImportResult

  data object InsufficientStorage : ImportResult

  /** The file is larger than [MAX_IMPORT_BYTES] and was not copied. */
  data object TooLarge : ImportResult

  data class Failed(
    val cause: Throwable,
  ) : ImportResult
}
