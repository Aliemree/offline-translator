package dev.davidv.translator.library.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.BookDao
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookWithPosition
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.displayTitle
import dev.davidv.translator.library.ui.LibraryViewModel
import dev.davidv.translator.library.ui.PendingBookDeletes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.File

/**
 * The book the home screen offers to continue. [pageLabel] is the one-based page the reader
 * reopens at; [progressPercent] uses the library's rounding, so card and library row agree.
 */
data class ContinueBook(
  val bookId: String,
  val title: String,
  val coverFile: File?,
  val progressPercent: Int,
  val pageLabel: Int,
  val pageCount: Int,
)

/**
 * What the home screen knows about the book to continue. [loaded] is false until the book list
 * has been read once, so a null [book] then means "not known yet", not "no book".
 */
data class ContinueState(
  val loaded: Boolean = false,
  val book: ContinueBook? = null,
)

/**
 * Picks the book for the home screen's "Continue" card: the most recently opened book whose file
 * is still on disk. A book removed from the library leaves the database flow, and a book whose
 * file is missing is skipped for the next opened one, so the card never opens a book that cannot
 * be read. Books never opened give no card. A book waiting for removal with undo ([hidden]) is
 * skipped as if it were gone, so the card never opens a book about to be deleted.
 */
class HomeViewModel(
  dao: BookDao,
  private val files: (BookEntity) -> File,
  private val covers: (BookEntity) -> File? = { null },
  hidden: Flow<Set<String>> = flowOf(emptySet()),
) : ViewModel() {
  // One flow carries both values, so the screen never sees "loaded" without the book it found.
  val state: StateFlow<ContinueState> =
    dao
      .observeAll()
      .combine(hidden) { books, gone -> books.filter { it.book.id !in gone } }
      .map { ContinueState(loaded = true, book = pick(it)) }
      // The file checks touch the disk.
      .flowOn(Dispatchers.IO)
      .stateIn(viewModelScope, SharingStarted.Eagerly, ContinueState())

  private fun pick(books: List<BookWithPosition>): ContinueBook? {
    // observeAll lists opened books first, newest opening first.
    val entry =
      books.firstOrNull { it.book.lastOpenedAt != null && files(it.book).isFile }
        ?: return null
    val book = entry.book
    val page = (entry.position?.pageIndex ?: 0).coerceIn(0, (book.pageCount - 1).coerceAtLeast(0))
    return ContinueBook(
      bookId = book.id,
      title = displayTitle(book.title),
      coverFile = covers(book),
      progressPercent = if (entry.position == null) 0 else LibraryViewModel.progressPercent(page, book.pageCount),
      pageLabel = page + 1,
      pageCount = book.pageCount,
    )
  }

  companion object {
    fun factory(): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = this[APPLICATION_KEY] as TranslatorApplication
          HomeViewModel(
            OkumaHaneDatabase.get(app).bookDao(),
            app.library::bookFile,
            app.library::coverFile,
            PendingBookDeletes.shared(app.library).hidden,
          )
        }
      }
  }
}
