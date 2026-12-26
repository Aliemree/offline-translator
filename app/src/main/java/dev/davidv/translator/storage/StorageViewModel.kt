package dev.davidv.translator.storage

import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.displayTitle
import dev.davidv.translator.library.scan.session.ScanFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What one library book takes: its file (with cover and kept originals), page text and translations. */
data class BookStorage(
  val bookId: String,
  val title: String,
  val fileBytes: Long,
  val textBytes: Long,
  val translationBytes: Long,
)

/** The storage the app uses, as the Storage screen shows it. */
data class StorageSnapshot(
  val books: List<BookStorage>,
  val packBytes: Long,
  val draftCount: Int,
  val draftBytes: Long,
  val freeBytes: Long,
  val databaseBytes: Long,
)

/**
 * Measures the app's storage and clears translation caches. "Packs and app data" is everything
 * under [packDir] except the library's [booksDir]: the packs together with the app's own files,
 * which share that folder and are labelled as such; unfinished scans are the working directories of
 * scan sessions that are not done, under [scanRoot]. Every call reads the disk and the database,
 * so it must run off the main thread.
 */
class StorageSizes(
  private val db: OkumaHaneDatabase,
  private val booksDir: File,
  private val packDir: () -> File,
  private val scanRoot: File,
  private val usableBytes: () -> Long,
) {
  private val scanFiles = ScanFiles(scanRoot, booksDir)

  /** Books carry the title the library shows ([displayTitle]) and are sorted by it, so both lists match. */
  suspend fun snapshot(): StorageSnapshot {
    val books =
      db.storageDao().bookCacheBytes().map { row ->
        val files = listOfNotNull(File(booksDir, row.fileName), row.coverFileName?.let { File(booksDir, it) })
        val originals = scanFiles.originalsDir(row.id)
        BookStorage(
          bookId = row.id,
          title = displayTitle(row.title),
          fileBytes = files.sumOf { it.length() } + sizeOf(originals),
          textBytes = row.textBytes,
          translationBytes = row.translationBytes,
        )
      }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    val drafts = db.scanSessionDao().observeDrafts().first()
    val packs = packDir()
    return StorageSnapshot(
      books = books,
      packBytes = sizeOf(packs, skip = booksDir.canonicalFile),
      draftCount = drafts.size,
      draftBytes = drafts.sumOf { sizeOf(scanFiles.sessionDir(it.id)) },
      freeBytes = usableBytes(),
      databaseBytes = databaseFileBytes(db),
    )
  }

  suspend fun clearBookTranslations(bookId: String) {
    db.segmentTranslationDao().deleteForBook(bookId)
  }

  suspend fun clearAllTranslations() {
    db.storageDao().deleteAllTranslations()
  }

  private companion object {
    /** Bytes of the files under [file], without following links and without [skip]. */
    fun sizeOf(
      file: File,
      skip: File? = null,
    ): Long {
      if (!file.exists()) return 0
      if (skip != null && file.canonicalFile == skip) return 0
      if (!file.isDirectory) return file.length()
      return file.listFiles().orEmpty().sumOf { child ->
        if (child.canonicalFile.parentFile != file.canonicalFile) 0L else sizeOf(child, skip)
      }
    }
  }
}

/** Which translation cache the reader asked to clear. */
sealed interface ClearTarget {
  data class Book(
    val bookId: String,
    val title: String,
  ) : ClearTarget

  data object All : ClearTarget
}

/**
 * [confirming] is the clear that waits for the reader's yes; [clearing] is true while it runs.
 * [loadFailed] is true when the sizes could not be read and there are none to show.
 */
data class StorageUiState(
  val snapshot: StorageSnapshot? = null,
  val confirming: ClearTarget? = null,
  val clearing: Boolean = false,
  val failed: Boolean = false,
  val loadFailed: Boolean = false,
)

/**
 * The Storage screen's state. Sizes are read when the screen opens and after each clear. Clearing
 * translations always asks first: [requestClear] only shows the question, [confirmClear] deletes.
 */
class StorageViewModel(
  private val sizes: StorageSizes,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
  private val _state = MutableStateFlow(StorageUiState())
  val state: StateFlow<StorageUiState> = _state.asStateFlow()

  init {
    refresh()
  }

  fun refresh() {
    _state.update { it.copy(loadFailed = false) }
    viewModelScope.launch {
      val snapshot = load()
      _state.update { if (snapshot == null) it.copy(loadFailed = it.snapshot == null) else it.copy(snapshot = snapshot) }
    }
  }

  fun requestClear(target: ClearTarget) {
    _state.update { it.copy(confirming = target) }
  }

  fun dismissClear() {
    _state.update { it.copy(confirming = null) }
  }

  fun confirmClear() {
    val target = _state.value.confirming ?: return
    _state.update { it.copy(confirming = null, clearing = true, failed = false) }
    viewModelScope.launch {
      val ok =
        try {
          withContext(ioDispatcher) {
            when (target) {
              is ClearTarget.Book -> sizes.clearBookTranslations(target.bookId)
              ClearTarget.All -> sizes.clearAllTranslations()
            }
          }
          true
        } catch (e: CancellationException) {
          throw e
        } catch (e: SQLiteException) {
          Log.w(TAG, "Translations were not cleared", e)
          false
        }
      val snapshot = load()
      _state.update { it.copy(snapshot = snapshot ?: it.snapshot, clearing = false, failed = !ok) }
    }
  }

  private suspend fun load(): StorageSnapshot? =
    try {
      withContext(ioDispatcher) { sizes.snapshot() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // A storage or database error leaves the last sizes on screen; only the type is logged.
      Log.w(TAG, "Storage sizes were not read: ${e.javaClass.simpleName}")
      null
    }

  companion object {
    private const val TAG = "StorageViewModel"

    fun factory(): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as TranslatorApplication
          StorageViewModel(app.storageSizes)
        }
      }
  }
}
