package dev.davidv.translator.library.scan.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import org.robolectric.annotation.GraphicsMode
import uniffi.bindings.QualityPreset
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [ScanExportRunner] and the export screen's [ExportViewModel] over a real [ScanExporter],
 * [ScanRepository] and in-memory database, with [FakeScanEngine]. Exports run on
 * [Dispatchers.Default] as in the app; the view model's main dispatcher is a test dispatcher that
 * every wait pumps.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanExportRunnerTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: ScanRepository
  private lateinit var library: LibraryRepository
  private val engine = FakeScanEngine()
  private val uncaught = Collections.synchronizedList(ArrayList<Throwable>())
  private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> uncaught += e })
  private lateinit var runner: ScanExportRunner
  private val main = StandardTestDispatcher()
  private val testScope = TestScope(main)

  @Before
  fun setUp() {
    Dispatchers.setMain(main)
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val booksDir = tmp.newFolder("books")
    repo =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan"),
        booksDir = booksDir,
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        ioDispatcher = Dispatchers.IO,
        usableSpace = { Long.MAX_VALUE / 4 },
      )
    runBlocking { repo.repairAtStartup() }
    library = LibraryRepository(booksDir, db, PlaceholderOpener(), clock = { 2_000L })
    val exporter = ScanExporter(repo, library, engine, HeavyWorkQueue(), repo.files, clock = { 1_766_500_000_000L })
    runner = ScanExportRunner(exporter, appScope)
  }

  @After
  fun tearDown() {
    store.clear()
    appScope.cancel()
    Dispatchers.resetMain()
    db.close()
  }

  private fun jpeg(shade: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.rgb(shade, shade, shade))
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
  }

  private fun sessionWithPages(count: Int): String =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Tarama")
      repeat(count) { index ->
        assertTrue(repo.addCapturedPage(session.id) { it.writeBytes(jpeg(40 + index * 30)) } is AddPageResult.Added)
      }
      session.id
    }

  private fun options(addToLibrary: Boolean = true) =
    ExportOptions("Tarama 24 Ara 2026", QualityPreset.BALANCED, keepOriginals = false, addToLibrary = addToLibrary)

  /** Waits, pumping the main test dispatcher, until [condition] holds. */
  private fun waitFor(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (true) {
      testScope.testScheduler.runCurrent()
      if (condition()) return
      check(System.currentTimeMillis() < deadline) { "condition not met within $TIMEOUT_MS ms" }
      Thread.sleep(5)
    }
  }

  private var store = ViewModelStore()

  /** A new export screen of [sessionId]; the one shown before is closed first. */
  private fun newViewModel(
    sessionId: String,
    heavy: HeavyWorkQueue = HeavyWorkQueue(),
  ): ExportViewModel {
    store.clear()
    store = ViewModelStore()
    return ViewModelProvider(
      store,
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ExportViewModel(
            sessionId = sessionId,
            repo = repo,
            engine = engine,
            heavy = heavy,
            runner = runner,
            resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver,
            shareDir = File(tmp.root, "share"),
            savedState = SavedStateHandle(),
            writeScope = appScope,
          ) as T
      },
    )[sessionId, ExportViewModel::class.java]
  }

  @Test
  fun followingARunningExportEndsWithItsResult() {
    val id = sessionWithPages(1)
    assertTrue(runner.start(id, options()))
    val pages = Collections.synchronizedList(ArrayList<ExportProgress.Page>())

    val last = runBlocking { withTimeout(TIMEOUT_MS) { runner.awaitEnd(id) { pages += it } } }

    assertTrue("ended with $last", last is ExportProgress.Done)
    assertTrue(pages.isNotEmpty())
  }

  @Test
  fun followingAnExportWhoseResultWasClearedEndsAtOnce() {
    val id = sessionWithPages(1)
    assertTrue(runner.start(id, options()))
    waitFor { !runner.isRunning(id) && runner.current(id) is ExportProgress.Done }
    // The export screen asked for a new PDF before the service came to follow the export.
    runner.clear(id)

    assertNull(runBlocking { withTimeout(TIMEOUT_MS) { runner.awaitEnd(id) {} } })
  }

  @Test
  fun databaseErrorEndsAsFailureWithoutReachingTheCrashHandler() {
    val id = sessionWithPages(1)
    db.close()

    assertTrue(runner.start(id, options()))

    waitFor { !runner.isRunning(id) && runner.current(id) !is ExportProgress.Page }
    assertEquals(ExportProgress.Failed(ExportFailure.WRITE_FAILED), runner.current(id))
    assertTrue("uncaught: $uncaught", uncaught.isEmpty())
  }

  @Test
  fun stopIsRefusedOnceThePdfIsBeingCheckedAndTheBookStillArrives() {
    val id = sessionWithPages(2)
    val verifying = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onVerify = {
      verifying.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    runner.start(id, options())
    assertTrue(verifying.await(5, TimeUnit.SECONDS))
    waitFor { (runner.current(id) as? ExportProgress.Page)?.stage == ExportStage.VERIFYING }

    assertFalse(runner.cancel(id))
    release.countDown()

    waitFor { runner.current(id) is ExportProgress.Done }
    val done = runner.current(id) as ExportProgress.Done
    assertNotNull(done.result.bookId)
    assertEquals(1, runBlocking { library.observeBooks().first() }.size)
  }

  @Test
  fun stopWhileWritingReturnsTheSessionToADraft() {
    val id = sessionWithPages(3)
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    runner.start(id, options())
    assertTrue(writing.await(5, TimeUnit.SECONDS))
    waitFor { (runner.current(id) as? ExportProgress.Page)?.stage == ExportStage.WRITING }

    assertTrue(runner.cancel(id))
    release.countDown()

    waitFor { !runner.isRunning(id) && runner.current(id) !is ExportProgress.Page }
    assertEquals(ExportProgress.Failed(ExportFailure.CANCELLED), runner.current(id))
    assertEquals(ScanState.DRAFT.name, runBlocking { repo.session(id) }!!.state)
  }

  @Test
  fun stopShowsStoppingUntilTheNativeStepReturns() {
    val id = sessionWithPages(3)
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    runner.start(id, options())
    assertTrue(writing.await(5, TimeUnit.SECONDS))
    waitFor { (runner.current(id) as? ExportProgress.Page)?.stage == ExportStage.WRITING }

    assertTrue(runner.cancel(id))

    // The page write still runs; the screen and the notification show that the export is stopping.
    val stopping = runner.current(id) as ExportProgress.Page
    assertTrue(stopping.cancelling)
    assertFalse(ScanExportRunner.stoppable(stopping))
    assertFalse(runner.cancel(id))
    release.countDown()

    waitFor { !runner.isRunning(id) && runner.current(id) !is ExportProgress.Page }
    assertEquals(ExportProgress.Failed(ExportFailure.CANCELLED), runner.current(id))

    // A new export starts without the stopping mark.
    engine.onAddPage = {}
    assertTrue(runner.start(id, options(addToLibrary = false)))
    assertFalse((runner.current(id) as? ExportProgress.Page)?.cancelling ?: false)
    waitFor { runner.current(id) is ExportProgress.Done }
  }

  @Test
  fun reopenedScreenShowsOptionsAgainAfterThePagesChanged() {
    val id = sessionWithPages(2)
    runner.start(id, options(addToLibrary = false))
    waitFor { runner.current(id) is ExportProgress.Done }

    // Opened again with the same pages, the screen shows the finished PDF for saving or sharing.
    val same = newViewModel(id)
    waitFor { same.state.value.loaded }
    assertTrue(same.state.value.progress is ExportProgress.Done)
    assertTrue(same.state.value.draft)

    // The user goes back, rotates a page and asks for a PDF again: the options come back.
    val page = runBlocking { repo.pages(id) }.first()
    runBlocking { repo.editPage(page.id) { it.copy(rotation = 1, processedName = null, processedVersion = it.processedVersion + 1) } }
    val changed = newViewModel(id)
    waitFor { changed.state.value.loaded }
    assertNull(changed.state.value.progress)
    assertNull(runner.current(id))

    // A new PDF holds the rotated page.
    changed.setAddToLibrary(false)
    changed.start()
    waitFor { runner.current(id) is ExportProgress.Done }
    assertEquals(runBlocking { pageStamp(repo.pages(id)) }, (runner.current(id) as ExportProgress.Done).result.pageStamp)
  }

  @Test
  fun newPdfActionReturnsToTheOptions() {
    val id = sessionWithPages(1)
    runner.start(id, options(addToLibrary = false))
    waitFor { runner.current(id) is ExportProgress.Done }
    val vm = newViewModel(id)
    waitFor { vm.state.value.progress is ExportProgress.Done }

    vm.reset()

    waitFor { vm.state.value.progress == null }
  }

  @Test
  fun progressIsShownWhileTheSizeEstimateWaitsForTheHeavyQueue() {
    val id = sessionWithPages(2)
    // A first export leaves processed pages, so the screen has sizes to estimate.
    runner.start(id, options(addToLibrary = false))
    waitFor { runner.current(id) is ExportProgress.Done }
    runner.clear(id)
    val heavy = HeavyWorkQueue()
    val busy = CompletableDeferred<Unit>()
    val holding = CountDownLatch(1)
    appScope.launch {
      heavy.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) {
        holding.countDown()
        busy.await()
      }
    }
    assertTrue(holding.await(5, TimeUnit.SECONDS))
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }

    val vm = newViewModel(id, heavy)
    waitFor { vm.state.value.loaded }
    vm.setAddToLibrary(false)
    vm.start()

    // The estimate still waits for the queue; the progress of the export is shown regardless.
    assertTrue(writing.await(5, TimeUnit.SECONDS))
    waitFor { (vm.state.value.progress as? ExportProgress.Page)?.stage == ExportStage.WRITING }
    assertTrue(vm.state.value.estimates.isEmpty())

    // A screen made again during the export (rotation) follows the same progress.
    val rebuilt = newViewModel(id, heavy)
    waitFor { (rebuilt.state.value.progress as? ExportProgress.Page)?.stage == ExportStage.WRITING }
    engine.onAddPage = {}
    release.countDown()
    waitFor { rebuilt.state.value.progress is ExportProgress.Done }

    busy.complete(Unit)
    waitFor { rebuilt.state.value.estimates.isNotEmpty() }
  }

  @Test
  fun typedTitleIsStoredOnTheSessionAfterAPauseAndAReopenedScreenShowsIt() {
    val id = sessionWithPages(1)
    val vm = newViewModel(id)
    waitFor { vm.state.value.loaded }

    vm.setTitle("Annemin mektup")
    vm.setTitle("Annemin mektupları")
    assertEquals("Tarama", runBlocking { repo.session(id) }!!.title)
    testScope.testScheduler.advanceTimeBy(ExportViewModel.TITLE_SAVE_DELAY_MS + 1)

    waitFor { runBlocking { repo.session(id) }!!.title == "Annemin mektupları" }
    val reopened = newViewModel(id)
    waitFor { reopened.state.value.loaded }
    assertEquals("Annemin mektupları", reopened.state.value.title)
  }

  @Test
  fun titleTypedJustBeforeLeavingTheScreenIsStillStored() {
    val id = sessionWithPages(1)
    val vm = newViewModel(id)
    waitFor { vm.state.value.loaded }

    vm.setTitle("Annemin mektupları")
    val reopened = newViewModel(id)

    waitFor { runBlocking { repo.session(id) }!!.title == "Annemin mektupları" }
    waitFor { reopened.state.value.loaded }
  }

  @Test
  fun screenReopenedDuringAnExportKeepsTheTypedTitleForTheBookAndTheSharedFile() {
    val id = sessionWithPages(2)
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    val vm = newViewModel(id)
    waitFor { vm.state.value.loaded }
    vm.setTitle("  Annemin mektupları ")
    vm.start()
    assertTrue(writing.await(5, TimeUnit.SECONDS))

    // The user goes back to the editor and opens the export screen again from its banner.
    val reopened = newViewModel(id)
    waitFor { reopened.state.value.loaded }
    assertEquals("Annemin mektupları", reopened.state.value.title)
    engine.onAddPage = {}
    release.countDown()

    waitFor { reopened.state.value.progress is ExportProgress.Done }
    assertEquals("Annemin mektupları", reopened.finishedTitle())
    assertEquals("Annemin mektupları", runBlocking { library.observeBooks().first() }.single().book.title)
    assertEquals("Annemin mektupları.pdf", runBlocking { reopened.shareCopy() }!!.name)
  }

  @Test
  fun fileOnlyExportReopenedKeepsTheTypedTitleForSaveAndShare() {
    val id = sessionWithPages(2)
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    val vm = newViewModel(id)
    waitFor { vm.state.value.loaded }
    vm.setTitle("Annemin mektupları")
    vm.setAddToLibrary(false)
    vm.start()
    assertTrue(writing.await(5, TimeUnit.SECONDS))

    val reopened = newViewModel(id)
    waitFor { reopened.state.value.loaded }
    engine.onAddPage = {}
    release.countDown()

    waitFor { reopened.state.value.progress is ExportProgress.Done }
    val result = (reopened.state.value.progress as ExportProgress.Done).result
    assertNull(result.bookId)
    assertEquals("Annemin mektupları", result.title)
    assertEquals("Annemin mektupları", reopened.finishedTitle())
    assertEquals("Annemin mektupları.pdf", runBlocking { reopened.shareCopy() }!!.name)
    assertEquals("Annemin mektupları.pdf", ExportViewModel.shareFileName(reopened.finishedTitle()))
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
  }
}
