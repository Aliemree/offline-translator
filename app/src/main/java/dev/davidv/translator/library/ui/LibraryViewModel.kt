package dev.davidv.translator.library.ui

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.errors.ErrorAction
import dev.davidv.translator.errors.UserError
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.OpenGuard
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.BookWithPosition
import dev.davidv.translator.library.displayTitle
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.matchesSearch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

data class LibraryItem(
  val id: String,
  val title: String,
  val pageCount: Int,
  val currentPage: Int,
  val progressPercent: Int,
  val coverFile: File?,
  val origin: BookOrigin = BookOrigin.IMPORTED,
)

/**
 * [isEmpty] is true when the library holds no books at all, regardless of the search query.
 * [scanDrafts] counts unfinished scans, which the library offers to continue.
 * [loaded] is false only before the book list has been read once; until then [isEmpty] says
 * nothing about the library.
 */
data class LibraryUiState(
  val items: List<LibraryItem> = emptyList(),
  val query: String = "",
  val importing: Boolean = false,
  val isEmpty: Boolean = true,
  val scanDrafts: Int = 0,
  val loaded: Boolean = true,
)

/** The book whose opening ended the previous process; the library asks what to do with it. */
data class CrashLoopNotice(
  val bookId: String,
  val title: String,
  @StringRes val messageRes: Int = UserError.CRASH_LOOP_BOOK.message,
)

sealed interface LibraryEvent {
  data class OpenBook(
    val bookId: String,
  ) : LibraryEvent

  /** [action], when given, is offered on the message; the message closes by itself otherwise. */
  data class ShowMessage(
    @StringRes val messageRes: Int,
    val action: ErrorAction? = null,
  ) : LibraryEvent
}

/**
 * Presents the library: books filtered by a title search that ignores case, the dotted and dotless i and diacritics, the import
 * state and one-shot events. Events are buffered so one raised before the UI collects is kept.
 */
class LibraryViewModel(
  private val repository: LibraryRepository,
  private val fallbackTitle: String,
  scanDrafts: Flow<Int> = flowOf(0),
  private val openGuard: OpenGuard? = null,
) : ViewModel() {
  private val query = MutableStateFlow("")
  private val _crashLoop = MutableStateFlow<CrashLoopNotice?>(null)

  /**
   * Set when the last opening of a book ended the process and that book is still in the library.
   * The book is never reopened by itself; the reader closes the notice or removes the book.
   */
  val crashLoop: StateFlow<CrashLoopNotice?> = _crashLoop
  private val importing = MutableStateFlow(false)
  private val eventChannel = Channel<LibraryEvent>(Channel.BUFFERED)

  val events: Flow<LibraryEvent> = eventChannel.receiveAsFlow()

  val state: StateFlow<LibraryUiState> =
    combine(repository.observeBooks(), query, importing, scanDrafts) { books, q, isImporting, drafts ->
      LibraryUiState(
        items =
          books
            .filter { matchesSearch(q, it.book.title, displayTitle(it.book.title)) }
            .map(::toItem),
        query = q,
        importing = isImporting,
        isEmpty = books.isEmpty(),
        scanDrafts = drafts,
      )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryUiState(loaded = false))

  init {
    openGuard?.crashedLastTime()?.let { bookId ->
      viewModelScope.launch {
        val book = repository.book(bookId)
        if (book == null) openGuard.dismiss() else _crashLoop.value = CrashLoopNotice(bookId, displayTitle(book.title))
      }
    }
  }

  /** Closes the notice; the book stays in the library and opens again only when tapped. */
  fun dismissCrashLoop() {
    openGuard?.dismiss()
    _crashLoop.value = null
  }

  /** Removes the book of the notice from the library and closes the notice. */
  fun removeCrashLoopBook() {
    val notice = _crashLoop.value ?: return
    dismissCrashLoop()
    delete(notice.bookId)
  }

  fun setQuery(q: String) {
    query.update { q }
  }

  /** Imports the document at [uri]; a second request while one runs is ignored. */
  fun import(
    context: Context,
    uri: Uri,
  ) {
    if (!importing.compareAndSet(expect = false, update = true)) return
    val appContext = context.applicationContext
    viewModelScope.launch {
      try {
        val result = repository.importUri(appContext, uri, fallbackTitle)
        messageFor(result)?.let { eventChannel.send(LibraryEvent.ShowMessage(it, importMessageAction(result))) }
        when (result) {
          is ImportResult.Imported -> openOrWarn(result.bookId)
          is ImportResult.AlreadyInLibrary -> openOrWarn(result.bookId)
          else -> Unit
        }
      } finally {
        importing.value = false
      }
    }
  }

  // A book whose last opening ended the app is not reopened by adding its file again; the
  // notice offers to close or remove it instead.
  private suspend fun openOrWarn(bookId: String) {
    if (openGuard == null || openGuard.mayAutoOpen(bookId)) {
      eventChannel.send(LibraryEvent.OpenBook(bookId))
      return
    }
    val book = repository.book(bookId) ?: return
    _crashLoop.value = CrashLoopNotice(bookId, displayTitle(book.title))
  }

  /**
   * Opens [bookId] at the reader's request, as the home screen's "Continue reading" does. A book
   * whose last opening ended the app is not opened; its notice is shown again instead.
   */
  fun requestOpen(bookId: String) {
    viewModelScope.launch { openOrWarn(bookId) }
  }

  fun delete(id: String) {
    viewModelScope.launch {
      repository.delete(id)
    }
  }

  private fun toItem(entry: BookWithPosition): LibraryItem {
    val book = entry.book
    val page = entry.position?.pageIndex ?: 0
    return LibraryItem(
      id = book.id,
      title = displayTitle(book.title),
      pageCount = book.pageCount,
      currentPage = page,
      progressPercent = if (entry.position == null) 0 else progressPercent(page, book.pageCount),
      coverFile = repository.coverFile(book),
      origin = BookOrigin.of(book.origin),
    )
  }

  companion object {
    /** Share of the book read once the zero-based [currentPage] is reached, clamped to 0..100. */
    internal fun progressPercent(
      currentPage: Int,
      pageCount: Int,
    ): Int {
      if (pageCount <= 0) return 0
      return ((currentPage + 1) * 100.0 / pageCount).roundToInt().coerceIn(0, 100)
    }

    fun factory(): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = this[APPLICATION_KEY] as TranslatorApplication
          LibraryViewModel(
            app.library,
            app.getString(R.string.library_untitled),
            app.scanRepository.observeDrafts().map { drafts -> drafts.count { it.state == ScanState.DRAFT.name } },
            app.openGuard,
          )
        }
      }
  }
}
