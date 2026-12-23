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
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookWithPosition
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

data class LibraryItem(
  val id: String,
  val title: String,
  val pageCount: Int,
  val currentPage: Int,
  val progressPercent: Int,
  val coverFile: File?,
)

/** [isEmpty] is true when the library holds no books at all, regardless of the search query. */
data class LibraryUiState(
  val items: List<LibraryItem> = emptyList(),
  val query: String = "",
  val importing: Boolean = false,
  val isEmpty: Boolean = true,
)

sealed interface LibraryEvent {
  data class OpenBook(
    val bookId: String,
  ) : LibraryEvent

  data class ShowMessage(
    @StringRes val messageRes: Int,
  ) : LibraryEvent
}

/**
 * Presents the library: books filtered by a Turkish case-insensitive title search, the import
 * state and one-shot events. Events are buffered so one raised before the UI collects is kept.
 */
class LibraryViewModel(
  private val repository: LibraryRepository,
  private val fallbackTitle: String,
  private val onDeleted: suspend (bookId: String) -> Unit = {},
) : ViewModel() {
  private val query = MutableStateFlow("")
  private val importing = MutableStateFlow(false)
  private val eventChannel = Channel<LibraryEvent>(Channel.BUFFERED)

  val events: Flow<LibraryEvent> = eventChannel.receiveAsFlow()

  val state: StateFlow<LibraryUiState> =
    combine(repository.observeBooks(), query, importing) { books, q, isImporting ->
      val needle = q.trim().lowercase(TURKISH)
      LibraryUiState(
        items =
          books
            .filter { needle.isEmpty() || it.book.title.lowercase(TURKISH).contains(needle) }
            .map(::toItem),
        query = q,
        importing = isImporting,
        isEmpty = books.isEmpty(),
      )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryUiState())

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
        messageFor(result)?.let { eventChannel.send(LibraryEvent.ShowMessage(it)) }
        when (result) {
          is ImportResult.Imported -> eventChannel.send(LibraryEvent.OpenBook(result.bookId))
          is ImportResult.AlreadyInLibrary -> eventChannel.send(LibraryEvent.OpenBook(result.bookId))
          else -> Unit
        }
      } finally {
        importing.value = false
      }
    }
  }

  fun delete(id: String) {
    viewModelScope.launch {
      repository.delete(id)
      onDeleted(id)
    }
  }

  private fun toItem(entry: BookWithPosition): LibraryItem {
    val book = entry.book
    val page = entry.position?.pageIndex ?: 0
    return LibraryItem(
      id = book.id,
      title = book.title,
      pageCount = book.pageCount,
      currentPage = page,
      progressPercent = if (entry.position == null) 0 else progressPercent(page, book.pageCount),
      coverFile = repository.coverFile(book),
    )
  }

  companion object {
    private val TURKISH: Locale = Locale.forLanguageTag("tr")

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
          LibraryViewModel(app.library, app.getString(R.string.library_untitled), app.bookText::evict)
        }
      }
  }
}
