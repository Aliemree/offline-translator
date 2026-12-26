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
import dev.davidv.translator.MainThreadPolicy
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
import kotlinx.coroutines.CoroutineScope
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
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

data class LibraryItem(
  val id: String,
  val title: String,
  val pageCount: Int,
  val currentPage: Int,
  val progressPercent: Int,
  val coverFile: File?,
  val origin: BookOrigin = BookOrigin.IMPORTED,
  val addedAt: Long = 0L,
  val lastOpenedAt: Long? = null,
  /** The book's file opens only with a password. */
  val locked: Boolean = false,
)

/**
 * A file being added that needs its password. [wrongPassword] is true after a password that did
 * not open it; [checking] is true while a typed password is tried. The password is not kept here.
 */
data class ImportPasswordRequest(
  val uri: Uri,
  val wrongPassword: Boolean = false,
  val checking: Boolean = false,
)

/** The orders the library offers; [RECENT] is the stored order of the book list. */
enum class LibrarySort {
  /** Last opened first; never opened books follow, newest added first. */
  RECENT,

  /** Title in Turkish alphabetical order, ignoring case. */
  TITLE,

  /** Newest added first. */
  ADDED,
}

/** Keeps the reader's chosen [LibrarySort] between visits. */
interface LibrarySortStore {
  fun load(): LibrarySort?

  fun save(sort: LibrarySort)

  companion object {
    private const val PREFS = "library"
    private const val KEY = "sort"

    /** A store in the app's shared preferences; an unknown stored value reads as null. */
    fun of(context: Context): LibrarySortStore {
      val prefs = MainThreadPolicy.allowStartupReads { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
      return object : LibrarySortStore {
        // Read once as the library opens, so its first frame is already in the stored order.
        override fun load(): LibrarySort? {
          val name = MainThreadPolicy.allowStartupReads { prefs.getString(KEY, null) }
          return LibrarySort.entries.firstOrNull { it.name == name }
        }

        override fun save(sort: LibrarySort) {
          prefs.edit().putString(KEY, sort.name).apply()
        }
      }
    }
  }
}

/**
 * [isEmpty] is true when the library holds no books at all, regardless of the search query; a book
 * waiting for its undo window to close counts as gone. [noMatches] is true when books exist but
 * the search finds none of them.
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
  val sort: LibrarySort = LibrarySort.RECENT,
) {
  val noMatches: Boolean get() = loaded && !isEmpty && items.isEmpty() && query.isNotBlank()
}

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

  /** The book was taken off the list; the message offers to undo until it closes. */
  data class Deleted(
    val bookId: String,
    val title: String,
  ) : LibraryEvent

  /**
   * [action], when given, is offered on the message; the message closes by itself otherwise.
   * [beforeOpen] marks a message followed at once by the book opening, so it is shown where it
   * outlives the library screen.
   */
  data class ShowMessage(
    @StringRes val messageRes: Int,
    val action: ErrorAction? = null,
    val beforeOpen: Boolean = false,
  ) : LibraryEvent
}

/**
 * Presents the library: books filtered by a title search that ignores case, the dotted and dotless i and diacritics, sorted by
 * the reader's [LibrarySort], the import state and one-shot events. Events are buffered so one raised before the UI collects is
 * kept.
 *
 * A delete with undo hides the book at once and removes it when the undo message closes or, if the message is never shown,
 * after [undoWindowMs]. The removal runs in [commitScope], which outlives the screen, so leaving the library during the window
 * still deletes the book; a process that ends during the window keeps it.
 */
class LibraryViewModel(
  private val repository: LibraryRepository,
  private val fallbackTitle: String,
  scanDrafts: Flow<Int> = flowOf(0),
  private val openGuard: OpenGuard? = null,
  private val commitScope: CoroutineScope? = null,
  private val undoWindowMs: Long = UNDO_WINDOW_MS,
  private val sortStore: LibrarySortStore? = null,
  private val deletes: PendingBookDeletes = PendingBookDeletes(undoWindowMs) { repository.delete(it) },
) : ViewModel() {
  private val query = MutableStateFlow("")
  private val sort = MutableStateFlow(sortStore?.load() ?: LibrarySort.RECENT)
  private val hidden = deletes.hidden
  private val titleCollator = Collator.getInstance(Locale.forLanguageTag("tr")).apply { strength = Collator.SECONDARY }
  private val _crashLoop = MutableStateFlow<CrashLoopNotice?>(null)

  /**
   * Set when the last opening of a book ended the process and that book is still in the library.
   * The book is never reopened by itself; the reader closes the notice or removes the book.
   */
  val crashLoop: StateFlow<CrashLoopNotice?> = _crashLoop
  private val importing = MutableStateFlow(false)
  private val _passwordRequest = MutableStateFlow<ImportPasswordRequest?>(null)

  /** Set while a file being added waits for its password; see [submitImportPassword]. */
  val passwordRequest: StateFlow<ImportPasswordRequest?> = _passwordRequest

  // Ids of the books whose file needs a password, read off the main thread as the list changes.
  private val lockedIds = MutableStateFlow<Set<String>>(emptySet())
  private val eventChannel = Channel<LibraryEvent>(Channel.BUFFERED)

  val events: Flow<LibraryEvent> = eventChannel.receiveAsFlow()

  private val listInputs =
    combine(repository.observeBooks(), query, sort, hidden, lockedIds) { books, q, order, gone, locked ->
      ListInputs(books, q, order, gone, locked)
    }

  val state: StateFlow<LibraryUiState> =
    combine(listInputs, importing, scanDrafts) { input, isImporting, drafts ->
      val visible = input.books.filter { it.book.id !in input.hidden }
      LibraryUiState(
        items =
          sorted(
            visible
              .filter { matchesSearch(input.query, it.book.title, displayTitle(it.book.title)) }
              .map { toItem(it, it.book.id in input.locked) },
            input.sort,
          ),
        query = input.query,
        importing = isImporting,
        isEmpty = visible.isEmpty(),
        scanDrafts = drafts,
        sort = input.sort,
      )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryUiState(loaded = false))

  private data class ListInputs(
    val books: List<BookWithPosition>,
    val query: String,
    val sort: LibrarySort,
    val hidden: Set<String>,
    val locked: Set<String>,
  )

  private fun sorted(
    items: List<LibraryItem>,
    order: LibrarySort,
  ): List<LibraryItem> =
    when (order) {
      LibrarySort.RECENT -> items
      LibrarySort.TITLE -> items.sortedWith { a, b -> titleCollator.compare(a.title, b.title) }
      LibrarySort.ADDED -> items.sortedByDescending { it.addedAt }
    }

  init {
    viewModelScope.launch {
      repository.observeBooks().collect { books -> lockedIds.value = repository.lockedBookIds(books.map { it.book }) }
    }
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
        if (result is ImportResult.PasswordProtected) {
          _passwordRequest.value = ImportPasswordRequest(uri)
        } else {
          finishImport(result)
        }
      } finally {
        importing.value = false
      }
    }
  }

  /**
   * Adds the file of [passwordRequest] with [password]. A password that does not open it asks
   * again with [ImportPasswordRequest.wrongPassword]; any other result ends the request as an
   * import does. A blank password is not tried.
   */
  fun submitImportPassword(
    context: Context,
    password: String,
  ) {
    val request = _passwordRequest.value ?: return
    if (request.checking || password.isEmpty()) return
    if (!importing.compareAndSet(expect = false, update = true)) return
    _passwordRequest.value = request.copy(wrongPassword = false, checking = true)
    val appContext = context.applicationContext
    viewModelScope.launch {
      try {
        val result = repository.importUri(appContext, request.uri, fallbackTitle, password)
        if (result is ImportResult.WrongPassword) {
          _passwordRequest.value = ImportPasswordRequest(request.uri, wrongPassword = true)
        } else {
          _passwordRequest.value = null
          finishImport(result)
        }
      } finally {
        importing.value = false
      }
    }
  }

  /** Ends the password request; the file is not added. */
  fun cancelImportPassword() {
    if (_passwordRequest.value?.checking == true) return
    _passwordRequest.value = null
  }

  private suspend fun finishImport(result: ImportResult) {
    val opens = result is ImportResult.Imported || result is ImportResult.AlreadyInLibrary
    messageFor(result)?.let { eventChannel.send(LibraryEvent.ShowMessage(it, importMessageAction(result), beforeOpen = opens)) }
    when (result) {
      is ImportResult.Imported -> openOrWarn(result.bookId)
      is ImportResult.AlreadyInLibrary -> openOrWarn(result.bookId)
      else -> Unit
    }
  }

  // A book whose last opening ended the app is not reopened by adding its file again; the
  // notice offers to close or remove it instead. Opening a book whose removal waits for undo
  // keeps it: the reader never opens a book that is deleted under it.
  private suspend fun openOrWarn(bookId: String) {
    deletes.undo(bookId)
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

  /** Changes the list order and remembers it for the next visit. */
  fun setSort(order: LibrarySort) {
    sort.value = order
    sortStore?.save(order)
  }

  /** Gives the book a new title; a blank title is ignored. */
  fun rename(
    id: String,
    title: String,
  ) {
    viewModelScope.launch { repository.rename(id, title) }
  }

  /**
   * Hides the book at once and raises [LibraryEvent.Deleted]. The book and its files are removed
   * by [finishDelete] or, at the latest, after the undo window; [undoDelete] cancels the removal.
   */
  fun deleteWithUndo(id: String) {
    if (deletes.isPending(id)) return
    val title = state.value.items.firstOrNull { it.id == id }?.title ?: return
    if (!deletes.hide(id, commitScope ?: viewModelScope)) return
    viewModelScope.launch { eventChannel.send(LibraryEvent.Deleted(id, title)) }
  }

  /** Keeps the book whose delete is still waiting; a book already removed stays removed. */
  fun undoDelete(id: String) {
    deletes.undo(id)
  }

  /** Removes the hidden book now; called when its undo message closes without undo. */
  fun finishDelete(id: String) {
    deletes.finish(id, commitScope ?: viewModelScope)
  }

  private fun toItem(
    entry: BookWithPosition,
    locked: Boolean,
  ): LibraryItem {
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
      addedAt = book.addedAt,
      lastOpenedAt = book.lastOpenedAt,
      locked = locked,
    )
  }

  companion object {
    /** Longest time a hidden book waits for undo when its message is never shown or closed. */
    const val UNDO_WINDOW_MS = 30_000L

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
            commitScope = app.appScope,
            sortStore = LibrarySortStore.of(app),
            deletes = PendingBookDeletes.shared(app.library),
          )
        }
      }
  }
}
