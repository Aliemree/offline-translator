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

  /** The file opens only with a password, and none was given. */
  data object PasswordProtected : ImportResult

  /** The password given does not open the file. */
  data object WrongPassword : ImportResult

  data object Unreadable : ImportResult

  data object InsufficientStorage : ImportResult

  /** The file is larger than [MAX_IMPORT_BYTES] and was not copied. */
  data object TooLarge : ImportResult

  data class Failed(
    val cause: Throwable,
  ) : ImportResult
}

/** Outcome of replacing a book's file in place ([LibraryRepository.replaceScanFile]). */
sealed interface ReplaceResult {
  /** The book now has the new file; its id, title and reading position are kept. */
  data object Replaced : ReplaceResult

  /** The new file is not a readable PDF; the book is unchanged. */
  data object Unreadable : ReplaceResult

  /** The book is not in the library. */
  data object NotFound : ReplaceResult

  /** The replacement failed; the book and its file are unchanged. */
  data class Failed(
    val e: Exception,
  ) : ReplaceResult
}
