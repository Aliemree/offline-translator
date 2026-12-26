package dev.davidv.translator.library.reader

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.OpenGuard
import dev.davidv.translator.library.ReplaceResult
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.SharedDocuments
import dev.davidv.translator.library.scan.export.ExportFailure
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.ExportStage
import dev.davidv.translator.library.scan.review.ReviewRewrite
import dev.davidv.translator.library.scan.session.FailedRecognition
import dev.davidv.translator.library.ui.PendingBookDeletes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private class FakeHandle(
  override val pageCount: Int = 10,
  private val onClose: () -> Unit = {},
) : PdfDocumentHandle {
  override val pageSizes = List(pageCount) { PdfPageSize(595f, 842f) }

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = onClose()
}

/**
 * The view model runs on a virtual clock: `Dispatchers.Main` and the persist scope share one
 * [TestCoroutineScheduler], and debounce timing is driven with `advanceTimeBy`.
 *
 * Room executes its queries on its own threads, outside virtual time. Assertions that a write
 * happened therefore poll the real database through [awaitUntil], which alternates
 * `runCurrent` with a short real sleep and fails after [AWAIT_TIMEOUT_MS], so no test can hang.
 * Assertions that a write has not happened read the database directly after `runCurrent`: the
 * save coroutine cannot have started before its virtual deadline, so that read is reliable.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReaderViewModelTest {
  @get:Rule val folder = TemporaryFolder()

  private val scheduler = TestCoroutineScheduler()
  private val dispatcher = StandardTestDispatcher(scheduler)
  private val persistScope = CoroutineScope(SupervisorJob() + dispatcher)
  private val clockCalls = AtomicInteger()

  // When set, the repository clock (read inside the position-write transaction) waits for it, so
  // a test can observe a write while it is still in flight.
  @Volatile private var clockGate: CountDownLatch? = null

  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: LibraryRepository
  private lateinit var documents: SharedDocuments
  private val opens = AtomicInteger()

  // When set, every later opening of the book file fails as an unreadable file does.
  @Volatile private var openFails = false
  private val closes = AtomicInteger()
  private lateinit var preferences: ReaderPreferences
  private val bookId = "book-1"

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    booksDir = folder.newFolder("books")
    val context = ApplicationProvider.getApplicationContext<Context>()
    db = OkumaHaneDatabase.inMemory(context)
    repo =
      LibraryRepository(
        booksDir,
        db,
        PdfOpener {
          opens.incrementAndGet()
          if (openFails) PdfOpenResult.Unreadable else PdfOpenResult.Opened(FakeHandle(onClose = { closes.incrementAndGet() }))
        },
        clock = {
          clockGate?.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
          clockCalls.incrementAndGet()
          1_234L
        },
      )
    documents = SharedDocuments(repo::open)
    preferences = ReaderPreferences(context)
    runBlocking { insertBook(bookId, createFile = true) }
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  private suspend fun insertBook(
    id: String,
    createFile: Boolean,
  ) {
    val fileName = "$id.pdf"
    if (createFile) File(booksDir, fileName).writeBytes("%PDF-1.4".toByteArray())
    db.bookDao().insert(
      BookEntity(id, "Başlık", fileName, "sha-$id", 8, 10, 0L, null, null),
    )
  }

  private fun newViewModel(handle: SavedStateHandle = SavedStateHandle()) =
    ReaderViewModel(
      bookId,
      repo,
      documents,
      preferences,
      handle,
      persistScope,
    )

  private fun awaitUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
    while (true) {
      scheduler.runCurrent()
      if (condition()) return
      check(System.currentTimeMillis() < deadline) { "Condition not met within ${AWAIT_TIMEOUT_MS}ms" }
      Thread.sleep(10)
    }
  }

  private fun position() = runBlocking { repo.position(bookId) }

  private fun ready(vm: ReaderViewModel): ReaderUiState.Ready {
    awaitUntil { vm.state.value !is ReaderUiState.Loading }
    return vm.state.value as ReaderUiState.Ready
  }

  @Test
  fun restoresSavedPositionOnOpen() {
    runBlocking { repo.savePosition(bookId, 7, 0.4f) }
    val state = ready(newViewModel())
    assertEquals(7, state.initialPageIndex)
    assertEquals(0.4f, state.initialOffsetFraction, 0f)
  }

  @Test
  fun newBookStartsAtFirstPage() {
    val state = ready(newViewModel())
    assertEquals(0, state.initialPageIndex)
    assertEquals(0f, state.initialOffsetFraction, 0f)
  }

  @Test
  fun positionSavedAfterDebounce() {
    val vm = newViewModel()
    ready(vm)
    vm.onVisiblePositionChanged(3, 0.2f)
    scheduler.runCurrent()

    scheduler.advanceTimeBy(400)
    scheduler.runCurrent()
    assertNull(position())

    scheduler.advanceTimeBy(200)
    awaitUntil { position() != null }
    assertEquals(3, position()!!.pageIndex)
    assertEquals(0.2f, position()!!.pageOffsetFraction, 0f)
  }

  @Test
  fun rapidChangesWriteOnlyLast() {
    val vm = newViewModel()
    ready(vm)
    val callsAfterOpen = clockCalls.get()
    for (i in 0 until 10) {
      vm.onVisiblePositionChanged(i, i / 10f)
      scheduler.runCurrent()
      scheduler.advanceTimeBy(100)
    }
    scheduler.advanceTimeBy(300)
    scheduler.runCurrent()
    assertNull(position())

    scheduler.advanceTimeBy(200)
    awaitUntil { position() != null }
    scheduler.advanceTimeBy(2_000)
    scheduler.runCurrent()

    assertEquals(9, position()!!.pageIndex)
    assertEquals(0.9f, position()!!.pageOffsetFraction, 0f)
    assertEquals("exactly one write", callsAfterOpen + 1, clockCalls.get())
  }

  @Test
  fun flushWritesImmediately() {
    val vm = newViewModel()
    ready(vm)
    vm.onVisiblePositionChanged(4, 0.5f)
    scheduler.runCurrent()

    vm.flushPosition()
    awaitUntil { position() != null }

    assertEquals(4, position()!!.pageIndex)
    assertEquals(0.5f, position()!!.pageOffsetFraction, 0f)
    scheduler.advanceTimeBy(2_000)
    scheduler.runCurrent()
    assertEquals(4, position()!!.pageIndex)
  }

  @Test
  fun savedStateWinsOverDatabase() {
    runBlocking { repo.savePosition(bookId, 2, 0f) }
    val handle = SavedStateHandle(mapOf("page" to 5, "offset" to 0.1f))
    val state = ready(newViewModel(handle))
    assertEquals(5, state.initialPageIndex)
    assertEquals(0.1f, state.initialOffsetFraction, 0f)
  }

  @Test
  fun missingFileGivesError() {
    runBlocking { insertBook("ghost", createFile = false) }
    val vm = ReaderViewModel("ghost", repo, documents, preferences, SavedStateHandle(), persistScope)
    awaitUntil { vm.state.value !is ReaderUiState.Loading }
    assertEquals(ReaderUiState.Error(ReaderError.FileMissingOrUnreadable), vm.state.value)
    assertNull(vm.document)
  }

  @Test
  fun requestFocusClampsPageAndEmits() {
    val vm = newViewModel()
    ready(vm)
    val rect = PdfRect(10f, 20f, 30f, 40f)
    vm.requestFocus(FocusTarget(999, rect))
    vm.requestFocus(FocusTarget(-4, rect))
    val emitted = runBlocking { withTimeout(AWAIT_TIMEOUT_MS) { vm.focusRequests.take(2).toList() } }
    assertEquals(listOf(FocusTarget(9, rect), FocusTarget(0, rect)), emitted)
  }

  @Test
  fun requestPageClampsAndEmits() {
    val vm = newViewModel()
    ready(vm)
    vm.requestPage(999)
    assertEquals(9, vm.pageRequest.value?.pageIndex)
  }

  @Test
  fun requestPageMovesCurrentPageAndKeepsOnlyTheLatestScroll() {
    val vm = newViewModel()
    ready(vm)
    vm.requestPage(3)
    val first = vm.pageRequest.value!!
    vm.requestPage(5)
    val latest = vm.pageRequest.value!!

    assertEquals(5, vm.currentPage.value)
    assertEquals(5, latest.pageIndex)
    vm.onPageRequestApplied(first)
    assertEquals(latest, vm.pageRequest.value)
    vm.onPageRequestApplied(latest)
    assertNull(vm.pageRequest.value)
    scheduler.runCurrent()
    scheduler.advanceTimeBy(ReaderViewModel.POSITION_DEBOUNCE_MS + 1)
    awaitUntil { position()?.pageIndex == 5 }
  }

  @Test
  fun bookmarkToggleReflectedInState() {
    val vm = newViewModel()
    ready(vm)

    vm.toggleBookmark(3)
    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.bookmarks == setOf(3) }

    vm.toggleBookmark(3)
    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.bookmarks?.isEmpty() == true }
  }

  @Test
  fun nightModePersistsAcrossInstances() {
    val vm = newViewModel()
    assertEquals(false, ready(vm).nightMode)

    vm.toggleNightMode()

    assertTrue((vm.state.value as ReaderUiState.Ready).nightMode)
    val second = ready(newViewModel())
    assertTrue(second.nightMode)
    assertTrue(ReaderPreferences(ApplicationProvider.getApplicationContext()).nightMode)
  }

  @Test
  fun fitModePersistsAcrossInstances() {
    val vm = newViewModel()
    assertEquals(FitMode.Width, ready(vm).fitMode)

    vm.toggleFitMode()

    assertEquals(FitMode.Page, (vm.state.value as ReaderUiState.Ready).fitMode)
    assertEquals(FitMode.Page, ready(newViewModel()).fitMode)
    assertEquals(FitMode.Page, ReaderPreferences(ApplicationProvider.getApplicationContext()).fitMode)

    vm.toggleFitMode()

    assertEquals(FitMode.Width, (vm.state.value as ReaderUiState.Ready).fitMode)
    assertEquals(FitMode.Width, ReaderPreferences(ApplicationProvider.getApplicationContext()).fitMode)
  }

  @Test
  fun positionWriteForDeletedBookDoesNotThrow() {
    val failure = AtomicReference<Throwable?>(null)
    val writes = SupervisorJob()
    val scope = CoroutineScope(writes + dispatcher + CoroutineExceptionHandler { _, e -> failure.set(e) })
    val vm = ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), scope)
    ready(vm)
    vm.onVisiblePositionChanged(2, 0.3f)
    scheduler.runCurrent()
    runBlocking { repo.delete(bookId) }

    vm.flushPosition()
    awaitUntil { writes.children.none() }

    assertNull(failure.get())
    assertNull(position())
  }

  @Test
  fun openingMarksBookOpened() {
    ready(newViewModel())
    val opened = runBlocking { repo.book(bookId)!!.lastOpenedAt }
    assertNotNull(opened)
    assertEquals(1_234L, opened)
  }

  @Test
  fun readerSharesDocumentWithBackgroundWork() {
    ready(newViewModel())
    val lease = runBlocking { (documents.acquire(bookId) as PdfOpenResult.Opened).document }
    assertEquals(1, opens.get())
    lease.close()
    assertEquals("the reader still holds the document", 0, closes.get())
  }

  @Test
  fun clearedReaderReleasesDocument() {
    val store = ViewModelStore()
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = newViewModel() as T
      }
    ready(ViewModelProvider(store, factory)[ReaderViewModel::class.java])
    assertEquals(1, documents.openCount())

    store.clear()

    assertEquals(1, closes.get())
    assertEquals(0, documents.openCount())
  }

  /**
   * The owner of the persist scope closes the database once that scope's writes are joined, so a
   * debounced write must belong to that scope and not to the view model's own scope.
   */
  @Test
  fun debouncedWriteBelongsToPersistScopeAndOutlivesTheViewModel() {
    val writes = SupervisorJob()
    val scope = CoroutineScope(writes + dispatcher)
    val store = ViewModelStore()
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), scope) as T
      }
    val vm = ViewModelProvider(store, factory)[ReaderViewModel::class.java]
    ready(vm)
    vm.onVisiblePositionChanged(6, 0.25f)
    scheduler.runCurrent()

    // Holds the write inside its transaction, so it is still a child of the persist scope when
    // checked; Room's own threads would otherwise finish it at an unpredictable moment.
    val gate = CountDownLatch(1)
    clockGate = gate
    scheduler.advanceTimeBy(ReaderViewModel.POSITION_DEBOUNCE_MS + 1)
    scheduler.runCurrent()
    assertTrue("the debounced write must run on the persist scope", writes.children.any())

    store.clear()
    assertTrue("clearing the view model must not cancel the write", writes.children.any())
    gate.countDown()
    awaitUntil { writes.children.none() }

    assertEquals(6, position()!!.pageIndex)
    assertEquals(0.25f, position()!!.pageOffsetFraction, 0f)
  }

  /**
   * The reader closes while its opening flag is being written on the IO thread. The flag must not
   * survive: a process that ends now would otherwise report this healthy book as crashing.
   */
  @Test
  fun closingWhileTheOpeningFlagIsWrittenLeavesNoFlag() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val stored = context.getSharedPreferences("open-guard-race", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    val entered = CountDownLatch(1)
    val proceed = CountDownLatch(1)
    val guard = OpenGuard(BlockingFirstCommit(stored, entered, proceed))
    val store = ViewModelStore()
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, openGuard = guard) as T
      }
    ViewModelProvider(store, factory)[ReaderViewModel::class.java]
    val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
    while (entered.count > 0L) {
      scheduler.runCurrent()
      check(System.currentTimeMillis() < deadline) { "the opening flag was never written" }
      entered.await(10, TimeUnit.MILLISECONDS)
    }

    val closer = Thread { store.clear() }.apply { start() }
    // The write completes only once the closing reader has either finished or is waiting for it.
    val closing = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
    while (closer.isAlive && closer.state != Thread.State.BLOCKED) {
      check(System.currentTimeMillis() < closing) { "the reader never closed" }
      Thread.sleep(5)
    }
    proceed.countDown()
    closer.join(AWAIT_TIMEOUT_MS)

    assertTrue(stored.all.keys.none { it.startsWith("opening_book") })
    assertNull(OpenGuard(stored).crashedLastTime())
  }

  @Test
  fun replacedFileReopensOnTheSamePageWithTheNewDocument() {
    val vm = newViewModel()
    val first = ready(vm)
    vm.onVisiblePositionChanged(4, 0.3f)
    val before = vm.document
    val opened = opens.get()

    runBlocking { db.bookDao().replaceFile(bookId, "sha-new", 9, 10) }

    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.revision == first.revision + 1 }
    val again = vm.state.value as ReaderUiState.Ready
    assertEquals(4, again.initialPageIndex)
    assertEquals(4, vm.currentPage.value)
    assertEquals(opened + 1, opens.get())
    assertTrue(vm.document !== before)
    // The old lease was released once the new document was in place.
    assertTrue(closes.get() >= 1)
  }

  @Test
  fun replacedFileThatCannotBeOpenedStillStoresThePageTurnedTo() {
    val vm = newViewModel()
    ready(vm)
    vm.onVisiblePositionChanged(5, 0.4f)
    openFails = true

    // The book changes within the debounce window, and its new file cannot be opened.
    runBlocking { db.bookDao().replaceFile(bookId, "sha-new", 9, 10) }

    awaitUntil { vm.state.value == ReaderUiState.Error(ReaderError.FileMissingOrUnreadable) }
    awaitUntil { position()?.pageIndex == 5 }
    assertEquals(0.4f, position()!!.pageOffsetFraction, 0f)
  }

  @Test
  fun rewrittenScanKeepsThePageAndBookmarksOnTheSameScanPage() {
    val page = { scan: Int, textPages: Int, original: Boolean ->
      dev.davidv.translator.library.scan.recognize.PdfPageMeta(scan, "TEXT", true, 0, original, textPages = textPages)
    }
    val old =
      dev.davidv.translator.library.scan.recognize.ScanOriginMeta(
        pdfPages = listOf(page(0, 1, false), page(1, 1, false), page(2, 1, false)),
      )
    runBlocking {
      db.bookDao().setOrigin(bookId, "handwriting", old.encode())
      repo.toggleBookmark(bookId, 2)
    }
    val vm = newViewModel()
    val first = ready(vm)
    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.bookmarks == setOf(2) }
    vm.onVisiblePositionChanged(2, 0.5f)

    // Scan page 1 now runs over two pages and gets its original: scan page 2 moves from 2 to 4.
    val new = old.copy(pdfPages = listOf(page(0, 1, false), page(1, 2, true), page(2, 1, false)))
    val temp = File(booksDir.parentFile, "rewrite.pdf").apply { writeBytes("%PDF-1.4 new".toByteArray()) }
    runBlocking { assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(bookId, temp, new.encode())) }

    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.revision == first.revision + 1 }
    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.bookmarks == setOf(4) }
    val again = vm.state.value as ReaderUiState.Ready
    assertEquals(4, again.initialPageIndex)
    assertEquals(0.5f, again.initialOffsetFraction, 0f)
    assertEquals(4, vm.currentPage.value)
    awaitUntil { position()?.pageIndex == 4 }
  }

  @Test
  fun handwritingBookExposesUnverifiedPagesAndItsReview() {
    val meta =
      dev.davidv.translator.library.scan.recognize.ScanOriginMeta(
        sessionId = "s-1",
        pdfPages =
          listOf(
            dev.davidv.translator.library.scan.recognize.PdfPageMeta(0, "HYBRID", verified = false, flagged = 2, appendedOriginal = false),
            dev.davidv.translator.library.scan.recognize.PdfPageMeta(1, "HYBRID", verified = true, flagged = 0, appendedOriginal = false),
          ),
      )
    runBlocking { db.bookDao().setOrigin(bookId, "handwriting", meta.encode()) }
    val vm =
      ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, reviewSessionExists = { it == "s-1" })
    val scan = ready(vm).scan!!
    assertEquals("s-1", scan.reviewSessionId)
    assertTrue(scan.unverified(0))
    assertFalse(scan.unverified(1))
    assertEquals(1, scan.scanPage(1))
    // A book that is not from handwriting has no note.
    runBlocking { db.bookDao().setOrigin(bookId, "scan", meta.encode()) }
    assertNull(ready(newViewModel()).scan)
  }

  @Test
  fun failedPagesOfTheBookScanCanBeRecognizedAgainFromTheReader() {
    val failed = AtomicReference<FailedRecognition?>(FailedRecognition("s-2", 3))
    val progress = MutableStateFlow<ExportProgress?>(null)
    val started = mutableListOf<String>()
    val rewriter =
      object : ReviewRewrite {
        override fun start(sessionId: String): Boolean {
          started += sessionId
          progress.value = ExportProgress.Page(0, 3, ExportStage.RECOGNIZING)
          return true
        }

        override fun progress(sessionId: String): Flow<ExportProgress?> = progress
      }
    val vm =
      ReaderViewModel(
        bookId,
        repo,
        documents,
        preferences,
        SavedStateHandle(),
        persistScope,
        failedRecognition = { failed.get() },
        rewriter = rewriter,
      )
    assertEquals(FailedPagesNote("s-2", 3, running = false), ready(vm).failedPages)

    vm.recognizeFailedPagesAgain()

    assertEquals(listOf("s-2"), started)
    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.failedPages?.running == true }
    // The pages were read: the note goes once the rewrite is done.
    failed.set(null)
    progress.value = ExportProgress.Failed(ExportFailure.WRITE_FAILED)
    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.failedPages == null }
  }

  @Test
  fun failedRewriteKeepsTheNoteWithItsButton() {
    val progress = MutableStateFlow<ExportProgress?>(ExportProgress.Page(1, 3, ExportStage.RECOGNIZING))
    val vm =
      ReaderViewModel(
        bookId,
        repo,
        documents,
        preferences,
        SavedStateHandle(),
        persistScope,
        failedRecognition = { FailedRecognition("s-2", 2) },
        rewriter =
          object : ReviewRewrite {
            override fun start(sessionId: String): Boolean = false

            override fun progress(sessionId: String): Flow<ExportProgress?> = progress
          },
      )
    // A rewrite already running when the book opens is shown as running.
    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.failedPages?.running == true }

    progress.value = ExportProgress.Failed(ExportFailure.WRITE_FAILED)

    awaitUntil { (vm.state.value as? ReaderUiState.Ready)?.failedPages == FailedPagesNote("s-2", 2, running = false) }
  }

  @Test
  fun bookWithoutFailedPagesHasNoFailedPagesNote() {
    assertNull(ready(newViewModel()).failedPages)
  }

  @Test
  fun tableOfContentsLoadsForTheOpenDocument() {
    val asked = AtomicReference<Pair<String, Int>>()
    val outline =
      TocModel.Outline(listOf(TocItem("Bir", 0, 0, false), TocItem("İki", 6, 0, false)))
    val vm =
      ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, loadToc = { id, pages ->
        asked.set(id to pages)
        outline
      })
    ready(vm)
    awaitUntil { vm.toc.value != null }
    assertEquals(outline, vm.toc.value)
    // The page count is the open document's, not the stored one.
    assertEquals(bookId to 10, asked.get())
  }

  @Test
  fun tableOfContentsFallsBackToPageRangesWhenTheOutlineFails() {
    val vm =
      ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, loadToc = { _, _ ->
        throw dev.davidv.translator.library.text.PageExtractionException("outline")
      })
    ready(vm)
    awaitUntil { vm.toc.value != null }
    assertEquals(TocModel.PageRanges(listOf(0..9), outlineUnavailable = true), vm.toc.value)
  }

  @Test
  fun openingTheContentsRereadsOnlyAnOutlineThatCouldNotBeRead() {
    val calls = AtomicInteger()
    val noOutline =
      ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, loadToc = { _, pages ->
        calls.incrementAndGet()
        buildToc(emptyList(), pages)
      })
    ready(noOutline)
    awaitUntil { noOutline.toc.value != null }
    noOutline.onTocOpened()
    scheduler.runCurrent()
    // A book that has no outline is not read again each time the sheet opens.
    assertEquals(1, calls.get())

    val outline = TocModel.Outline(listOf(TocItem("Bir", 0, 0, false), TocItem("İki", 6, 0, false)))
    val attempts = AtomicInteger()
    val reread = CompletableDeferred<Unit>()
    val busy =
      ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, loadToc = { _, pages ->
        if (attempts.incrementAndGet() == 1) {
          unavailableToc(pages)
        } else {
          reread.await()
          outline
        }
      })
    ready(busy)
    awaitUntil { busy.toc.value != null }
    assertEquals(unavailableToc(10), busy.toc.value)
    busy.onTocOpened()
    // While the outline is read again the sheet shows its progress row, not the old "cannot be read" note.
    assertNull(busy.toc.value)
    reread.complete(Unit)
    awaitUntil { busy.toc.value == outline }
  }

  @Test
  fun aBookWaitingForRemovalIsKeptWhenTheReaderOpensIt() {
    // As when the PDF is opened again from a file manager or the narration notice during the undo window.
    val deletes = PendingBookDeletes(60_000L) { repo.delete(it) }
    assertTrue(deletes.hide(bookId, persistScope))
    val vm = ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, keepForOpen = deletes::keepForOpen)
    ready(vm)

    scheduler.advanceTimeBy(120_000L)
    scheduler.runCurrent()

    assertNotNull(runBlocking { repo.book(bookId) })
    assertTrue(File(booksDir, "$bookId.pdf").exists())
    assertFalse(bookId in deletes.hidden.value)
    assertTrue(vm.state.value is ReaderUiState.Ready)
  }

  @Test
  fun aBookWhoseRemovalAlreadyRunsIsNotOpened() {
    val removing = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val deletes =
      PendingBookDeletes(60_000L) {
        removing.complete(Unit)
        release.await()
        repo.delete(it)
      }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    deletes.hide(bookId, scope)
    deletes.finish(bookId, scope)
    runBlocking { withTimeout(AWAIT_TIMEOUT_MS) { removing.await() } }

    val vm = ReaderViewModel(bookId, repo, documents, preferences, SavedStateHandle(), persistScope, keepForOpen = deletes::keepForOpen)
    awaitUntil { vm.state.value !is ReaderUiState.Loading }

    assertEquals(ReaderUiState.Error(ReaderError.FileMissingOrUnreadable), vm.state.value)
    assertEquals(0, opens.get())
    assertTrue("hidden until the removal ends", bookId in deletes.hidden.value)
    release.complete(Unit)
    awaitUntil { bookId !in deletes.hidden.value }
  }

  @Test
  fun theReaderLetsGoOfABookRemovedWhileItIsOpen() {
    val vm = newViewModel()
    ready(vm)
    vm.onVisiblePositionChanged(3, 0.2f)

    runBlocking { repo.delete(bookId) }
    awaitUntil { vm.state.value is ReaderUiState.Error }

    assertEquals(ReaderUiState.Error(ReaderError.FileMissingOrUnreadable), vm.state.value)
    assertNull(vm.document)
    assertEquals(1, closes.get())
  }

  private companion object {
    const val AWAIT_TIMEOUT_MS = 5_000L
  }
}

/** Preferences whose first commit signals [entered] and waits for [proceed], as a slow disk write does. */
private class BlockingFirstCommit(
  private val delegate: SharedPreferences,
  private val entered: CountDownLatch,
  private val proceed: CountDownLatch,
) : SharedPreferences by delegate {
  private val first = java.util.concurrent.atomic.AtomicBoolean(true)

  override fun edit(): SharedPreferences.Editor {
    val editor = delegate.edit()
    return object : SharedPreferences.Editor by editor {
      override fun putString(
        key: String?,
        value: String?,
      ): SharedPreferences.Editor = apply { editor.putString(key, value) }

      override fun remove(key: String?): SharedPreferences.Editor = apply { editor.remove(key) }

      override fun commit(): Boolean {
        if (first.getAndSet(false)) {
          entered.countDown()
          proceed.await(10, TimeUnit.SECONDS)
        }
        return editor.commit()
      }
    }
  }
}
