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
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PackDownload
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.scan.recognize.RecognitionPacks
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
import org.robolectric.annotation.GraphicsMode
import uniffi.bindings.CancelToken
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.ScanException
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The recognition pack states of the export screen's [ExportViewModel]: a failed download with its
 * retry, a pack missing from the download list, the quality pack offer and handwriting, which has
 * no recognizer. [FakePacks] stands in for the download manager.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExportRecognitionPacksTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: ScanRepository
  private lateinit var runner: ScanExportRunner
  private val engine = FakeScanEngine()
  private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val main = StandardTestDispatcher()
  private val testScope = TestScope(main)
  private var store = ViewModelStore()
  private val packs = FakePacks()

  private class FakePacks : RecognitionPacks {
    @Volatile var available: Availability = Availability.NeedsPack("ppocr-tr", 9_000_000)

    @Volatile var upgrade: Long? = null

    @Volatile var listed = true

    @Volatile var broken = false
    val downloads = AtomicInteger()
    val repairs = AtomicInteger()
    override val downloading = MutableStateFlow(PackDownload())

    override fun availability(kind: ScanKind): Availability = if (kind == ScanKind.HANDWRITING) Availability.Unsupported else available

    override fun qualityUpgradeBytes(kind: ScanKind): Long? = upgrade

    override fun download(): Boolean {
      downloads.incrementAndGet()
      if (broken) throw IOException("catalog unreadable")
      return listed
    }

    override fun repair(): Boolean {
      repairs.incrementAndGet()
      return listed
    }
  }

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
    val library = LibraryRepository(booksDir, db, PlaceholderOpener(), clock = { 2_000L })
    runner = ScanExportRunner(ScanExporter(repo, library, engine, HeavyWorkQueue(), repo.files, clock = { 1_766_500_000_000L }), appScope)
  }

  @After
  fun tearDown() {
    store.clear()
    appScope.cancel()
    Dispatchers.resetMain()
    db.close()
  }

  private fun session(kind: ScanKind = ScanKind.DOCUMENT): String =
    runBlocking {
      val session = repo.createSession(kind, "Tarama")
      val bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
      bitmap.eraseColor(Color.GRAY)
      val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
      assertTrue(repo.addCapturedPage(session.id) { it.writeBytes(jpeg) } is AddPageResult.Added)
      session.id
    }

  private fun viewModel(sessionId: String): ExportViewModel {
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
            heavy = HeavyWorkQueue(),
            runner = runner,
            resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver,
            shareDir = File(tmp.root, "share"),
            savedState = SavedStateHandle(),
            packs = packs,
            writeScope = appScope,
          ) as T
      },
    )[sessionId, ExportViewModel::class.java]
  }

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

  @Test
  fun pagesWhoseCornersWaitForACheckAreCountedBeforeTheExport() {
    val id = session()
    runBlocking {
      val page = repo.pages(id).single()
      repo.updatePage(page.id) { it.copy(quadSource = "FALLBACK", quadQuality = "BAD") }
    }
    val vm = viewModel(id)
    waitFor { vm.state.value.pageCount == 1 }
    assertEquals(1, vm.state.value.uncheckedPages)
  }

  @Test
  fun packInstalledOutsideThisScreenIsSeenOnReturn() {
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition is Availability.NeedsPack && vm.state.value.pageCount == 1 }

    // Installed from Settings (the Ottoman pack) while the screen was in the background: no
    // download of this screen reports it.
    packs.available = Availability.Ready
    vm.recheckRecognition()

    waitFor { vm.state.value.recognition == Availability.Ready }
    assertEquals(1, vm.state.value.unreadPages)
  }

  @Test
  fun pageNotReadYetIsNotNamedAsTextBeforeTheExport() {
    packs.available = Availability.Ready
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition == Availability.Ready && vm.state.value.pageCount == 1 }

    // Whether the page holds text is known only once it is read while the PDF is made.
    assertEquals(0, vm.state.value.textPages)
    assertEquals(1, vm.state.value.unreadPages)
    assertEquals(0, vm.state.value.imagePages)
  }

  /** Reads every page as one stray letter, as a page of a script the recognizer does not know is read. */
  private class NoiseRecognizer : PageRecognizer {
    override val id = "noise"
    override val version = "1"

    override fun availability(): Availability = Availability.Ready

    override suspend fun recognize(
      page: ProcessedPage,
      cancel: CancelToken,
    ): RecognizedPage {
      val quad = DocumentQuad(DocumentPoint(10f, 20f), DocumentPoint(14f, 20f), DocumentPoint(14f, 32f), DocumentPoint(10f, 32f))
      val line = RecognizedLine(listOf(RecognizedWord("l", quad, 0.4f, WordLevel.CHECK)), TextDirection.LTR, "latin", 0.4f, quad)
      return RecognizedPage(id, version, page.width.toUInt(), page.height.toUInt(), listOf(line))
    }
  }

  @Test
  fun formCountsAgreeWithTheFinishedPdfAndTheReview() {
    packs.available = Availability.Ready
    val library = LibraryRepository(tmp.newFolder("books3"), db, PlaceholderOpener(), clock = { 2_000L })
    runner =
      ScanExportRunner(
        ScanExporter(repo, library, engine, HeavyWorkQueue(), repo.files, clock = { 1_766_500_000_000L }, recognizers = { NoiseRecognizer() }),
        appScope,
      )
    val id = session()
    val vm = viewModel(id)
    waitFor { vm.state.value.recognition == Availability.Ready && vm.state.value.pageCount == 1 }
    vm.setKeepOriginals(true)

    vm.start()
    waitFor { vm.state.value.progress is ExportProgress.Done }
    val result = (vm.state.value.progress as ExportProgress.Done).result
    assertEquals(0, result.searchablePages)
    assertEquals(1, result.unsearchablePages)

    // The form, opened again on the kept scan, counts the page as the PDF wrote it, and the review
    // has no recognized words to open on it.
    val pages = runBlocking { repo.pages(id) }
    assertEquals(PageTextCounts(text = 0, unread = 0, image = 1), pageTextCounts(pages, PdfType.AUTO, Availability.Ready))
    assertFalse(ScanFiles.hasCurrentRecognition(pages.single()))
  }

  @Test
  fun interruptedExportIsToldOnceOnItsScreen() {
    val id = session()
    runBlocking {
      repo.setState(id, ScanState.EXPORTING)
      assertEquals(1, repo.recoverInterrupted())
    }
    assertTrue(id in repo.interruptedExports.value)

    val vm = viewModel(id)
    waitFor { vm.state.value.interrupted }

    // Closing the screen that told it drops the notice.
    val again = viewModel(id)
    assertFalse(id in repo.interruptedExports.value)
    waitFor { again.state.value.loaded && again.state.value.recognition != null }
    testScope.testScheduler.runCurrent()
    assertFalse(again.state.value.interrupted)
  }

  @Test
  fun exportCutOffAfterTheScreenOpenedIsStillTold() {
    val id = session()
    val vm = viewModel(id)
    waitFor { vm.state.value.loaded }
    assertFalse(vm.state.value.interrupted)

    // The startup repair of a restored screen can end after the screen read its state.
    runBlocking {
      repo.setState(id, ScanState.EXPORTING)
      repo.recoverInterrupted()
    }
    waitFor { vm.state.value.interrupted && vm.state.value.draft }

    vm.start()
    assertFalse(vm.state.value.interrupted)
    assertFalse(id in repo.interruptedExports.value)
  }

  @Test
  fun recognizingExportRunsInServiceWhateverItsLength() {
    packs.available = Availability.Ready
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition == Availability.Ready && vm.state.value.pageCount == 1 }

    assertTrue(vm.state.value.runsInService())
    vm.setPdfType(PdfType.IMAGE)
    assertFalse(vm.state.value.runsInService())
  }

  @Test
  fun exportStartedBeforeTheRecognizerIsKnownRunsInService() {
    val unknown = ExportUiState(pageCount = 1, recognition = null)
    assertTrue(unknown.runsInService())
    assertFalse(unknown.copy(pdfType = PdfType.IMAGE).runsInService())
    assertFalse(unknown.copy(recognition = Availability.Unsupported).runsInService())
  }

  @Test
  fun damagedPackIsFetchedAgain() {
    packs.available = Availability.Ready
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition == Availability.Ready }

    vm.repairRecognitionPack()

    assertEquals(1, packs.repairs.get())
    assertFalse(vm.state.value.packNotListed)
  }

  @Test
  fun repairResultIsShownOnceItsDownloadEnds() {
    packs.available = Availability.Ready
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition == Availability.Ready }

    vm.repairRecognitionPack()
    assertEquals(PackRepair.QUEUED, vm.state.value.packRepair)
    // A state from before the repair started does not end it.
    packs.downloading.value = PackDownload(failed = false)
    testScope.testScheduler.runCurrent()
    assertEquals(PackRepair.QUEUED, vm.state.value.packRepair)

    packs.downloading.value = PackDownload(progress = 0.4f)
    waitFor { vm.state.value.packRepair == PackRepair.RUNNING }
    packs.downloading.value = PackDownload()
    waitFor { vm.state.value.packRepair == PackRepair.DONE }
  }

  @Test
  fun failedRepairIsNotShownAsDone() {
    packs.available = Availability.Ready
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition == Availability.Ready }

    vm.repairRecognitionPack()
    packs.downloading.value = PackDownload(progress = 0.4f)
    waitFor { vm.state.value.packRepair == PackRepair.RUNNING }
    packs.downloading.value = PackDownload(failed = true)
    waitFor { vm.state.value.packFailed }
    assertEquals(PackRepair.NONE, vm.state.value.packRepair)
  }

  /** Reads every page; page 0 fails with an engine error while [failing] is set. */
  private class FlakyRecognizer : PageRecognizer {
    @Volatile var failing = true
    val calls = AtomicInteger()
    override val id = "flaky"
    override val version = "1"

    override fun availability(): Availability = Availability.Ready

    override suspend fun recognize(
      page: ProcessedPage,
      cancel: CancelToken,
    ): RecognizedPage {
      calls.incrementAndGet()
      if (failing) throw ScanException.Engine("scripted engine failure")
      val quad = DocumentQuad(DocumentPoint(10f, 20f), DocumentPoint(60f, 20f), DocumentPoint(60f, 32f), DocumentPoint(10f, 32f))
      val words = listOf(RecognizedWord("Bugün", quad, 0.9f, WordLevel.OK), RecognizedWord("sabah", quad, 0.9f, WordLevel.OK))
      val line = RecognizedLine(words, TextDirection.LTR, "latin", 0.9f, quad)
      return RecognizedPage(id, version, page.width.toUInt(), page.height.toUInt(), listOf(line))
    }
  }

  @Test
  fun failedPagesOfALibraryBookAreRecognizedAgainFromTheResult() {
    packs.available = Availability.Ready
    val flaky = FlakyRecognizer()
    val library = LibraryRepository(tmp.newFolder("books2"), db, PlaceholderOpener(), clock = { 2_000L })
    runner =
      ScanExportRunner(
        ScanExporter(repo, library, engine, HeavyWorkQueue(), repo.files, clock = { 1_766_500_000_000L }, recognizers = { flaky }),
        appScope,
      )
    val id = session()
    val vm = viewModel(id)
    waitFor { vm.state.value.recognition == Availability.Ready && vm.state.value.pageCount == 1 }

    // The default options: into the library, originals not kept.
    vm.start()
    waitFor { vm.state.value.progress is ExportProgress.Done }
    val first = (vm.state.value.progress as ExportProgress.Done).result
    assertEquals(1, first.failedPages)
    assertEquals(RecognitionFailure.ENGINE, first.failure)
    // The book is in the library and the scan stays for another reading.
    waitFor { vm.state.value.sessionKept == true && !vm.state.value.draft }
    assertTrue(vm.state.value.canRecognizeAgain(first))

    flaky.failing = false
    vm.recognizeAgain()
    waitFor { (vm.state.value.progress as? ExportProgress.Done)?.result?.failedPages == 0 }
    val again = (vm.state.value.progress as ExportProgress.Done).result
    assertEquals(first.bookId, again.bookId)
    assertEquals(1, again.searchablePages)
    assertNull(again.failure)
    assertEquals(2, flaky.calls.get())
    assertFalse(vm.state.value.canRecognizeAgain(again))
  }

  @Test
  fun stoppedRecognitionKeepsTheLastResultOnScreen() {
    val done = ExportResult("book", File("x.pdf"), 2, 1, alreadyInLibrary = false, failedPages = 1, failure = RecognitionFailure.ENGINE)
    val cancelled = ExportProgress.Failed(ExportFailure.CANCELLED)
    val stopped = ExportUiState(draft = false, sessionKept = true, lastResult = done, progress = cancelled)
    assertEquals(done, stopped.shownResult())
    // A draft goes back to its options instead.
    assertNull(stopped.copy(draft = true).shownResult())
    assertEquals(done, ExportUiState(progress = ExportProgress.Done(done)).shownResult())
  }

  @Test
  fun failedDownloadStaysUntilTheRetryStarts() {
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition is Availability.NeedsPack }

    packs.downloading.value = PackDownload(failed = true, secureConnection = true)
    waitFor { vm.state.value.packFailed }
    assertTrue(vm.state.value.packSecureConnection)
    assertNull(vm.state.value.packProgress)

    // Tekrar dene queues the download again; the error goes once it starts.
    vm.downloadRecognitionPack()
    assertEquals(1, packs.downloads.get())
    assertFalse(vm.state.value.packNotListed)
    packs.downloading.value = PackDownload(progress = 0.1f)
    waitFor { vm.state.value.packProgress == 0.1f }
    assertFalse(vm.state.value.packFailed)
    assertFalse(vm.state.value.packSecureConnection)
  }

  @Test
  fun networkFailureIsNotASecureConnectionFailure() {
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition != null }

    packs.downloading.value = PackDownload(failed = true)
    waitFor { vm.state.value.packFailed }
    assertFalse(vm.state.value.packSecureConnection)
  }

  @Test
  fun packMissingFromTheListIsSaidUntilADownloadStarts() {
    packs.listed = false
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition != null }

    vm.downloadRecognitionPack()
    assertTrue(vm.state.value.packNotListed)

    // The list is fetched again; its download clears the message.
    packs.downloading.value = PackDownload(progress = 0f)
    waitFor { vm.state.value.packProgress == 0f }
    assertFalse(vm.state.value.packNotListed)
  }

  @Test
  fun downloadThatThrowsIsShownAsNotListed() {
    packs.broken = true
    val vm = viewModel(session())
    waitFor { vm.state.value.recognition != null }

    vm.downloadRecognitionPack()

    assertEquals(1, packs.downloads.get())
    assertTrue(vm.state.value.packNotListed)
  }

  @Test
  fun qualityPackIsOfferedBesideAReadyRecognizer() {
    packs.available = Availability.Ready
    packs.upgrade = 12_345_678L
    val vm = viewModel(session())

    waitFor { vm.state.value.recognition == Availability.Ready }
    assertEquals(12_345_678L, vm.state.value.upgradeBytes)
  }

  @Test
  fun qualityPackIsNotOfferedWhileTheBasePackIsMissing() {
    packs.upgrade = 12_345_678L
    val vm = viewModel(session())

    waitFor { vm.state.value.recognition is Availability.NeedsPack }
    assertNull(vm.state.value.upgradeBytes)
  }

  @Test
  fun handwritingHasNoRecognizerAndNoOffer() {
    packs.available = Availability.Ready
    packs.upgrade = 12_345_678L
    val vm = viewModel(session(ScanKind.HANDWRITING))

    waitFor { vm.state.value.recognition != null }
    assertEquals(Availability.Unsupported, vm.state.value.recognition)
    assertNull(vm.state.value.upgradeBytes)
    assertEquals(0, vm.state.value.textPages)
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
  }
}
