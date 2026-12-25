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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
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
 * Picks the book for the home screen's "Continue" card: the most recently opened book whose file
 * is still on disk. A book removed from the library leaves the database flow, and a book whose
 * file is missing is skipped for the next opened one, so the card never opens a book that cannot
 * be read. Books never opened give no card.
 */
class HomeViewModel(
  dao: BookDao,
  private val files: (BookEntity) -> File,
  private val covers: (BookEntity) -> File? = { null },
) : ViewModel() {
  private val _loaded = MutableStateFlow(false)

  /** True once the book list has been read at least once, so an empty card means "no book". */
  val loaded: StateFlow<Boolean> = _loaded

  val continueBook: StateFlow<ContinueBook?> =
    dao
      .observeAll()
      .map(::pick)
      // The file checks touch the disk.
      .flowOn(Dispatchers.IO)
      .onEach { _loaded.value = true }
      .stateIn(viewModelScope, SharingStarted.Eagerly, null)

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
          HomeViewModel(OkumaHaneDatabase.get(app).bookDao(), app.library::bookFile, app.library::coverFile)
        }
      }
  }
}
