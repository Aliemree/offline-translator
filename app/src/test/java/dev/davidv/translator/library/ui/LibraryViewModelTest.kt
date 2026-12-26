package dev.davidv.translator.library.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.errors.ErrorAction
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.OpenGuard
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ReadingPositionEntity
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

private class StubHandle : PdfDocumentHandle {
  override val pageCount = 3
  override val pageSizes = List(pageCount) { PdfPageSize(595f, 842f) }

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = Unit
}

/**
 * Room delivers on its own threads, so assertions wait on the state flow with a timeout instead of
 * assuming an emission has happened. Imports go through a real repository with a stub PDF opener.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LibraryViewModelTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private var openerGate: CompletableDeferred<Unit>? = null
  private lateinit var repo: LibraryRepository

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    context = ApplicationProvider.getApplicationContext()
    booksDir = folder.newFolder("books")
    db = OkumaHaneDatabase.inMemory(context)
    repo =
      LibraryRepository(
        booksDir,
        db,
        PdfOpener {
          openerGate?.await()
          PdfOpenResult.Opened(StubHandle())
        },
      )
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  private fun newViewModel(
    undoWindowMs: Long = 60_000L,
    sortStore: LibrarySortStore? = null,
  ) = LibraryViewModel(
    repo,
    "Untitled",
    commitScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    undoWindowMs = undoWindowMs,
    sortStore = sortStore,
  )

  private fun insertBook(
    id: String,
    title: String,
    pageCount: Int = 100,
    page: Int? = null,
  ) = runBlocking {
    db.bookDao().insert(BookEntity(id, title, "$id.pdf", "sha-$id", 1, pageCount, 0L, null, null))
    if (page != null) db.readingPositionDao().upsert(ReadingPositionEntity(id, page, 0f, null, 0L))
  }

  private fun LibraryViewModel.await(condition: (LibraryUiState) -> Boolean): LibraryUiState =
    runBlocking { withTimeout(TIMEOUT_MS) { state.first(condition) } }

  private fun pdfUri(
    name: String,
    content: String = "%PDF-1.4 $name",
  ): Uri = Uri.fromFile(folder.newFile(name).apply { writeText(content) })

  @Test
  fun progressPercentComputed() {
    insertBook("a", "Kitap", pageCount = 100, page = 49)
    insertBook("b", "Yeni", pageCount = 100)

    val items = newViewModel().await { it.items.size == 2 }.items.associateBy { it.id }

    assertEquals(50, items.getValue("a").progressPercent)
    assertEquals(0, items.getValue("b").progressPercent)
  }

  @Test
  fun progressPercentHandlesEmptyAndOverrun() {
    assertEquals(0, LibraryViewModel.progressPercent(0, 0))
    assertEquals(100, LibraryViewModel.progressPercent(500, 10))
    assertEquals(0, LibraryViewModel.progressPercent(-5, 10))
  }

  @Test
  fun turkishCaseInsensitiveSearch() {
    insertBook("a", "IŞIK ÇAĞI")
    insertBook("b", "İSTANBUL")
    insertBook("c", "Başka")
    val vm = newViewModel()
    vm.await { it.items.size == 3 }

    vm.setQuery("ışık")
    assertEquals(listOf("a"), vm.await { it.query == "ışık" }.items.map { it.id })

    vm.setQuery(" istanbul ")
    assertEquals(listOf("b"), vm.await { it.query == " istanbul " }.items.map { it.id })

    vm.setQuery("")
    assertEquals(3, vm.await { it.query.isEmpty() }.items.size)
  }

  @Test
  fun searchIgnoresDiacriticsAndShowsReadableFileNameTitles() {
    insertBook("a", "Aşk-ı Memnu")
    insertBook("b", "en_jekyll_hyde_stevenson")
    val vm = newViewModel()
    val all = vm.await { it.items.size == 2 }.items.associateBy { it.id }
    assertEquals("Jekyll Hyde Stevenson", all.getValue("b").title)

    vm.setQuery("ask-i memnu")
    assertEquals(listOf("a"), vm.await { it.query == "ask-i memnu" }.items.map { it.id })

    vm.setQuery("jekyll hyde")
    assertEquals(listOf("b"), vm.await { it.query == "jekyll hyde" }.items.map { it.id })
  }

  @Test
  fun importingFlagWhileRunning() {
    val gate = CompletableDeferred<Unit>().also { openerGate = it }
    val vm = newViewModel()

    vm.import(context, pdfUri("a.pdf"))

    assertTrue(vm.await { it.importing }.importing)
    gate.complete(Unit)
    val done = vm.await { !it.importing && it.items.size == 1 }
    assertEquals("Untitled", done.items.single().title)
    assertFalse(done.isEmpty)
  }

  @Test
  fun alreadyInLibraryOpensAndMessages() =
    runBlocking {
      val vm = newViewModel()
      val uri = pdfUri("a.pdf")
      vm.import(context, uri)
      val first = withTimeout(TIMEOUT_MS) { vm.events.first() }
      assertTrue(first is LibraryEvent.OpenBook)
      val bookId = (first as LibraryEvent.OpenBook).bookId
      vm.await { !it.importing && it.items.size == 1 }

      vm.import(context, uri)

      val events = withTimeout(TIMEOUT_MS) { vm.events.take(2).toList() }
      assertEquals(LibraryEvent.ShowMessage(R.string.library_already_added, beforeOpen = true), events[0])
      assertEquals(LibraryEvent.OpenBook(bookId), events[1])
    }

  @Test
  fun addingTheBookThatEndedTheAppAgainShowsTheNoticeInsteadOfOpening() =
    runBlocking {
      val uri = pdfUri("a.pdf")
      val bookId = (newViewModel().also { it.import(context, uri) }.events.first() as LibraryEvent.OpenBook).bookId
      val prefs = context.getSharedPreferences("open-guard-library-test", Context.MODE_PRIVATE)
      prefs.edit().clear().commit()
      // The last process ended while this book was opening.
      OpenGuard(prefs).markOpening(bookId)
      val guard = OpenGuard(prefs)
      val vm = LibraryViewModel(repo, "Untitled", openGuard = guard)
      withTimeout(TIMEOUT_MS) { vm.crashLoop.first { it != null } }
      vm.dismissCrashLoop()
      // Closing the notice lets the reader open the book by choice.
      vm.import(context, uri)
      assertEquals(LibraryEvent.ShowMessage(R.string.library_already_added, beforeOpen = true), withTimeout(TIMEOUT_MS) { vm.events.first() })
      assertEquals(LibraryEvent.OpenBook(bookId), withTimeout(TIMEOUT_MS) { vm.events.first() })

      OpenGuard(prefs).markOpening(bookId)
      val again = LibraryViewModel(repo, "Untitled", openGuard = OpenGuard(prefs))
      withTimeout(TIMEOUT_MS) { again.crashLoop.first { it != null } }
      again.import(context, uri)
      assertEquals(LibraryEvent.ShowMessage(R.string.library_already_added, beforeOpen = true), withTimeout(TIMEOUT_MS) { again.events.first() })
      again.await { !it.importing }
      assertEquals(bookId, again.crashLoop.value?.bookId)
      assertTrue("no open event", runCatching { withTimeout(300) { again.events.first() } }.isFailure)
    }

  @Test
  fun continueRequestOpensTheBookOrShowsTheNoticeForTheBookThatEndedTheApp() =
    runBlocking {
      val uri = pdfUri("a.pdf")
      val bookId = (newViewModel().also { it.import(context, uri) }.events.first() as LibraryEvent.OpenBook).bookId
      val prefs = context.getSharedPreferences("open-guard-continue-test", Context.MODE_PRIVATE)
      prefs.edit().clear().commit()
      OpenGuard(prefs).markOpening(bookId)
      val vm = LibraryViewModel(repo, "Untitled", openGuard = OpenGuard(prefs))
      withTimeout(TIMEOUT_MS) { vm.crashLoop.first { it != null } }

      vm.requestOpen(bookId)
      assertTrue("no open event", runCatching { withTimeout(300) { vm.events.first() } }.isFailure)
      assertEquals(bookId, vm.crashLoop.value?.bookId)

      vm.dismissCrashLoop()
      vm.requestOpen(bookId)
      assertEquals(LibraryEvent.OpenBook(bookId), withTimeout(TIMEOUT_MS) { vm.events.first() })
    }

  @Test
  fun stateIsLoadedOnlyWithTheBookList() {
    insertBook("b1", "Kitap")
    val vm = newViewModel()
    // Every state that says "loaded" already carries the books: none reports an empty library.
    val loaded = vm.await { it.loaded }
    assertEquals(false, loaded.isEmpty)
    assertEquals(listOf("b1"), loaded.items.map { it.id })
  }

  @Test
  fun firstStateIsNotLoaded() {
    insertBook("b1", "Kitap")

    // The flow has not read the database yet: the screen must not say the library is empty.
    assertEquals(false, newViewModel().state.value.loaded)
  }

  @Test
  fun errorResultsMapToMessages() {
    assertNull(messageFor(ImportResult.Imported("x")))
    assertEquals(R.string.library_already_added, messageFor(ImportResult.AlreadyInLibrary("x")))
    assertEquals(R.string.library_error_not_pdf, messageFor(ImportResult.NotPdf))
    assertEquals(R.string.library_error_password, messageFor(ImportResult.PasswordProtected))
    assertEquals(R.string.library_error_unreadable, messageFor(ImportResult.Unreadable))
    assertEquals(R.string.library_error_storage, messageFor(ImportResult.InsufficientStorage))
    assertEquals(R.string.library_error_failed, messageFor(ImportResult.Failed(RuntimeException())))
  }

  @Test
  fun onlyAFullDiskOffersAButtonOnTheImportMessage() {
    assertEquals(ErrorAction.OPEN_STORAGE, importMessageAction(ImportResult.InsufficientStorage))
    listOf(
      ImportResult.Imported("x"),
      ImportResult.Imported("x", manyPages = true),
      ImportResult.AlreadyInLibrary("x"),
      ImportResult.NotPdf,
      ImportResult.PasswordProtected,
      ImportResult.Unreadable,
      ImportResult.TooLarge,
      ImportResult.Failed(RuntimeException()),
    ).forEach { assertNull("$it", importMessageAction(it)) }
  }

  @Test
  fun notPdfImportShowsMessageWithoutOpening() =
    runBlocking {
      val vm = newViewModel()

      vm.import(context, pdfUri("note.txt", content = "plain text"))

      val event = withTimeout(TIMEOUT_MS) { vm.events.first() }
      assertEquals(LibraryEvent.ShowMessage(R.string.library_error_not_pdf), event)
      assertTrue(vm.await { !it.importing }.items.isEmpty())
    }

  @Test
  fun deleteRemovesItem() {
    insertBook("a", "Bir")
    insertBook("b", "İki")
    val vm = newViewModel()
    vm.await { it.items.size == 2 }

    vm.delete("a")

    assertEquals(listOf("b"), vm.await { it.items.size == 1 }.items.map { it.id })
  }

  @Test
  fun deleteWithUndoHidesTheBookAndUndoBringsItBackWithItsFile() =
    runBlocking {
      insertBook("a", "Bir")
      insertBook("b", "İki")
      File(booksDir, "a.pdf").writeText("%PDF")
      val vm = newViewModel(undoWindowMs = 60_000L)
      vm.await { it.items.size == 2 }

      vm.deleteWithUndo("a")

      assertEquals(listOf("b"), vm.await { it.items.size == 1 }.items.map { it.id })
      assertEquals(LibraryEvent.Deleted("a", "Bir"), withTimeout(TIMEOUT_MS) { vm.events.first() })
      vm.undoDelete("a")
      assertEquals(setOf("a", "b"), vm.await { it.items.size == 2 }.items.map { it.id }.toSet())
      vm.finishDelete("a")
      assertTrue(File(booksDir, "a.pdf").isFile)
      assertTrue(db.bookDao().getById("a") != null)
    }

  @Test
  fun deleteWithUndoRemovesTheBookOnceTheMessageCloses() =
    runBlocking {
      insertBook("a", "Bir")
      File(booksDir, "a.pdf").writeText("%PDF")
      val vm = newViewModel(undoWindowMs = 60_000L)
      vm.await { it.items.size == 1 }

      vm.deleteWithUndo("a")
      vm.finishDelete("a")

      withTimeout(TIMEOUT_MS) { while (db.bookDao().getById("a") != null) delay(10) }
      withTimeout(TIMEOUT_MS) { while (File(booksDir, "a.pdf").exists()) delay(10) }
      assertTrue(vm.await { it.isEmpty }.items.isEmpty())
    }

  @Test
  fun deleteWithUndoRemovesTheBookAfterTheWindowWithoutTheMessage() =
    runBlocking {
      insertBook("a", "Bir")
      val vm = newViewModel(undoWindowMs = 50L)
      vm.await { it.items.size == 1 }

      vm.deleteWithUndo("a")

      withTimeout(TIMEOUT_MS) { while (db.bookDao().getById("a") != null) delay(10) }
    }

  @Test
  fun openingABookWaitingForRemovalKeepsItAndOpensIt() =
    runBlocking {
      insertBook("a", "Bir")
      File(booksDir, "a.pdf").writeText("%PDF")
      val vm = newViewModel(undoWindowMs = 200L)
      vm.await { it.items.size == 1 }
      vm.deleteWithUndo("a")
      assertEquals(LibraryEvent.Deleted("a", "Bir"), withTimeout(TIMEOUT_MS) { vm.events.first() })

      // As the home screen's "Continue" does while the undo message is still up.
      vm.requestOpen("a")

      assertEquals(LibraryEvent.OpenBook("a"), withTimeout(TIMEOUT_MS) { vm.events.first() })
      assertEquals(listOf("a"), vm.await { it.items.size == 1 }.items.map { it.id })
      // The window passes and the message closes: the opened book stays.
      delay(400L)
      vm.finishDelete("a")
      delay(100L)
      assertTrue(db.bookDao().getById("a") != null)
      assertTrue(File(booksDir, "a.pdf").isFile)
    }

  @Test
  fun aBookHiddenByOneScreenIsHiddenOnAnotherThatSharesTheRemovals() =
    runBlocking {
      insertBook("a", "Bir")
      insertBook("b", "İki")
      val deletes = PendingBookDeletes(60_000L) { repo.delete(it) }
      val library = LibraryViewModel(repo, "Untitled", deletes = deletes)
      val other = LibraryViewModel(repo, "Untitled", deletes = deletes)
      library.await { it.items.size == 2 }

      library.deleteWithUndo("a")

      assertEquals(listOf("b"), other.await { it.items.size == 1 }.items.map { it.id })
      assertEquals(setOf("a"), deletes.hidden.value)
    }

  @Test
  fun renameChangesTheShownTitleAndIgnoresABlankName() {
    insertBook("a", "en_jekyll_hyde_stevenson")
    val vm = newViewModel()
    vm.await { it.items.size == 1 }

    vm.rename("a", "  Dr. Jekyll ve Bay Hyde  ")
    assertEquals("Dr. Jekyll ve Bay Hyde", vm.await { it.items.single().title.startsWith("Dr.") }.items.single().title)

    vm.rename("a", "   ")
    runBlocking { delay(100) }
    assertEquals("Dr. Jekyll ve Bay Hyde", runBlocking { db.bookDao().getById("a")!!.title })
  }

  @Test
  fun sortOrdersByLastReadTitleOrAddedAndIsRemembered() {
    runBlocking {
      db.bookDao().insert(BookEntity("old", "Çalıkuşu", "old.pdf", "s1", 1, 10, addedAt = 1L, lastOpenedAt = 500L, coverFileName = null))
      db.bookDao().insert(BookEntity("new", "Ankara", "new.pdf", "s2", 1, 10, addedAt = 3L, lastOpenedAt = null, coverFileName = null))
      db.bookDao().insert(BookEntity("mid", "Zübük", "mid.pdf", "s3", 1, 10, addedAt = 2L, lastOpenedAt = 900L, coverFileName = null))
    }
    val store = MemorySortStore()
    val vm = newViewModel(sortStore = store)
    assertEquals(listOf("mid", "old", "new"), vm.await { it.items.size == 3 }.items.map { it.id })

    vm.setSort(LibrarySort.TITLE)
    assertEquals(listOf("new", "old", "mid"), vm.await { it.sort == LibrarySort.TITLE }.items.map { it.id })

    vm.setSort(LibrarySort.ADDED)
    assertEquals(listOf("new", "mid", "old"), vm.await { it.sort == LibrarySort.ADDED }.items.map { it.id })
    assertEquals(LibrarySort.ADDED, store.value)
    assertEquals(LibrarySort.ADDED, newViewModel(sortStore = store).await { it.items.size == 3 }.sort)
  }

  @Test
  fun aSearchThatFindsNothingSaysSo() {
    insertBook("a", "Sefiller")
    val vm = newViewModel()
    assertFalse(vm.await { it.items.size == 1 }.noMatches)

    vm.setQuery("savaş")

    val state = vm.await { it.query == "savaş" }
    assertTrue(state.items.isEmpty())
    assertTrue(state.noMatches)
    assertFalse(state.isEmpty)
  }

  private class MemorySortStore : LibrarySortStore {
    var value: LibrarySort? = null

    override fun load(): LibrarySort? = value

    override fun save(sort: LibrarySort) {
      value = sort
    }
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
  }
}
