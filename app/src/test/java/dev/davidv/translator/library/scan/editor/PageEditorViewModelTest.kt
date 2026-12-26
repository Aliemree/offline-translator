package dev.davidv.translator.library.scan.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.scan.capture.CaptureMessage
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.FilterJson
import dev.davidv.translator.library.scan.session.QUAD_SOURCE_USER
import dev.davidv.translator.library.scan.session.QuadJson
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import uniffi.bindings.CancelToken
import uniffi.bindings.CancelTokenInterface
import uniffi.bindings.ColorMode
import uniffi.bindings.ProcessRequest
import uniffi.bindings.ProcessedPageInfo
import uniffi.bindings.ScanException
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The page editor against a real repository (in-memory Room, temporary directories), the real
 * heavy-work queue and [FakeScanEngine]. The view model runs in a [TestScope] whose clock is
 * virtual, so the undo window is stepped exactly; Room and the queue still finish on their own
 * threads, so every wait pumps the test dispatcher until the condition holds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageEditorViewModelTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: ScanRepository
  private val engine = FakeScanEngine()
  private val heavy = HeavyWorkQueue(Dispatchers.IO)
  private val testScope = TestScope(StandardTestDispatcher())
  private val store = ViewModelStore()

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    db = OkumaHaneDatabase.inMemory(context)
    repo =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan"),
        booksDir = tmp.newFolder("books"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        usableSpace = { Long.MAX_VALUE / 4 },
      )
    // The app runs this repair at start; scan work waits for it.
    runBlocking { repo.repairAtStartup() }
  }

  @After
  fun tearDown() {
    store.clear()
    // Work the editor left on the test dispatcher (commits, delete marks) is run before the
    // database closes, so a test that failed midway does not leave a write holding it open.
    val deadline = System.currentTimeMillis() + 500
    while (System.currentTimeMillis() < deadline) {
      testScope.testScheduler.advanceUntilIdle()
      Thread.sleep(10)
    }
    db.close()
  }

  // ---- fixtures ----------------------------------------------------------------------------

  private fun jpeg(): ByteArray {
    val bitmap = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.WHITE)
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
  }

  private val quad =
    DocumentQuad(DocumentPoint(3f, 4f), DocumentPoint(57f, 4f), DocumentPoint(57f, 76f), DocumentPoint(3f, 76f))

  /**
   * A draft with [count] pages whose outlines are already found, as the scanner leaves them, from
   * [source] graded [quality]; a null [source] leaves the outlines unfound.
   */
  private fun session(
    count: Int,
    source: String? = "CLASSIC",
    quality: String? = "GOOD",
  ): Pair<String, List<String>> =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Scan")
      val bytes = jpeg()
      val ids =
        (0 until count).map {
          val added = repo.addCapturedPage(session.id) { file -> file.writeBytes(bytes) } as AddPageResult.Added
          if (source != null) {
            repo.updatePage(added.page.id) { page ->
              page.copy(
                quadJson = QuadJson.encode(quad),
                quadSource = source,
                quadQuality = quality,
                processedVersion = page.processedVersion + 1,
              )
            }
          }
          added.page.id
        }
      session.id to ids
    }

  private fun newViewModel(
    sessionId: String,
    scanEngine: ScanEngine = engine,
  ): PageEditorViewModel =
    ViewModelProvider(
      store,
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          PageEditorViewModel(sessionId, repo, scanEngine, heavy, testScope, undoWindowMs = UNDO_MS) as T
      },
    )[sessionId, PageEditorViewModel::class.java]

  /** Runs the test dispatcher's due work until [condition] holds, without moving the virtual clock. */
  private fun pumpUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (true) {
      testScope.testScheduler.runCurrent()
      if (condition()) return
      check(System.currentTimeMillis() < deadline) { "condition not met within $TIMEOUT_MS ms" }
      Thread.sleep(5)
    }
  }

  private fun rows(sessionId: String): List<ScanPageEntity> = runBlocking { repo.pages(sessionId) }

  private fun row(
    sessionId: String,
    pageId: String,
  ): ScanPageEntity? = rows(sessionId).firstOrNull { it.id == pageId }

  private fun processedFile(
    sessionId: String,
    page: ScanPageEntity,
  ): File = repo.files.processed(sessionId, page.processedName!!)

  private fun allProcessed(sessionId: String): Boolean = rows(sessionId).all { it.processedName != null }

  private fun PageEditorViewModel.order(): List<String> = pages.value.map { it.id }

  /**
   * Marks the session as exported straight in the database. [ScanRepository.setState] would wait
   * for the storage lock, which a change the editor made may hold until the test dispatcher runs.
   */
  private fun startExport(sessionId: String) = runBlocking { db.scanSessionDao().setState(sessionId, ScanState.EXPORTING.name, 0L) }

  // ---- tests -------------------------------------------------------------------------------

  @Test
  fun processingWaitsForTheStartupRepair() {
    // Repair at start deletes partial files and files no row names yet; a page made while it runs
    // could lose its new file.
    repo =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan-unrepaired"),
        booksDir = tmp.newFolder("books-unrepaired"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        usableSpace = { Long.MAX_VALUE / 4 },
      )
    val (sessionId, _) = session(1)
    val vm = newViewModel(sessionId)
    pumpUntil { vm.pages.value.size == 1 }
    val deadline = System.currentTimeMillis() + 300
    while (System.currentTimeMillis() < deadline) {
      testScope.testScheduler.runCurrent()
      Thread.sleep(10)
    }
    assertEquals("no page is made before the repair ends", 0, engine.calls.count { it.startsWith("process:") })

    runBlocking { repo.repairAtStartup() }

    pumpUntil { allProcessed(sessionId) }
    assertTrue(processedFile(sessionId, rows(sessionId).single()).isFile)
  }

  @Test
  fun moveReordersAndPersists() {
    val (sessionId, ids) = session(4)
    val vm = newViewModel(sessionId)
    pumpUntil { vm.pages.value.size == 4 }

    vm.move(ids[0], 2)

    val expected = listOf(ids[1], ids[2], ids[0], ids[3])
    pumpUntil { vm.order() == expected && rows(sessionId).map { it.id } == expected }
    assertEquals(listOf(0, 1, 2, 3), vm.pages.value.map { it.index })
    assertEquals("positions are stored", listOf(0, 1, 2, 3), rows(sessionId).map { it.position })

    // A new editor reads the stored order.
    store.clear()
    val reopened = newViewModel(sessionId)
    pumpUntil { reopened.pages.value.size == 4 }
    assertEquals(expected, reopened.order())
  }

  @Test
  fun accessibilityMovesToFrontAndEnd() {
    val (sessionId, ids) = session(4)
    val vm = newViewModel(sessionId)
    pumpUntil { vm.pages.value.size == 4 }

    vm.moveToFront(ids[2])
    pumpUntil { rows(sessionId).map { it.id } == listOf(ids[2], ids[0], ids[1], ids[3]) }

    vm.moveToEnd(ids[0])
    val expected = listOf(ids[2], ids[1], ids[3], ids[0])
    pumpUntil { rows(sessionId).map { it.id } == expected && vm.order() == expected }
  }

  @Test
  fun rotateReprocessesWithNewVersion() {
    val (sessionId, ids) = session(1)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) }
    val before = row(sessionId, ids[0])!!
    val oldFile = processedFile(sessionId, before)
    assertTrue(oldFile.isFile)
    pumpUntil { vm.pages.value.single().let { !it.processing && it.thumbnail == oldFile } }

    vm.rotate(ids[0])

    pumpUntil { row(sessionId, ids[0])!!.let { it.rotation == 1 && it.processedName != null } }
    val after = row(sessionId, ids[0])!!
    assertEquals(before.processedVersion + 1, after.processedVersion)
    assertEquals(ScanFiles.processedName(ids[0], after.processedVersion, "jpg"), after.processedName)
    assertTrue(processedFile(sessionId, after).isFile)
    assertFalse("the result of the old settings is removed", oldFile.exists())
    val requests = engine.calls.filter { it.startsWith("process:") }
    assertEquals("processed once per settings version", 2, requests.size)
    pumpUntil { vm.pages.value.single().let { it.rotation == 1 && !it.processing } }
  }

  @Test
  fun settingChangeCancelsPreviousProcessing() {
    val (sessionId, ids) = session(1)
    val gate = GatedEngine(engine)
    val vm = newViewModel(sessionId, gate)
    // The first run (stored settings) is held inside the engine.
    pumpUntil { gate.started.get() == 1 }

    val first = FilterJson.DEFAULT.copy(brightness = 0.2f)
    val second = FilterJson.DEFAULT.copy(brightness = 0.4f, contrast = 1.5f)
    vm.setFilters(ids[0], first)
    vm.setFilters(ids[0], second)
    // Released once the editor has seen the last setting, so every older run is known to be stale.
    pumpUntil { vm.pages.value.single().filters == second && FilterJson.decode(row(sessionId, ids[0])!!.filterJson) == second }
    gate.release.countDown()

    pumpUntil { row(sessionId, ids[0])!!.processedName != null && heavy.isIdle() }
    val done = row(sessionId, ids[0])!!
    assertEquals("only the run with the last settings completes", 1, gate.completed.size)
    assertEquals(second, gate.completed.single().params)
    assertEquals(ScanFiles.processedName(ids[0], done.processedVersion, "jpg"), done.processedName)
    assertEquals(1, repo.files.sessionDir(sessionId).listFiles()!!.count { it.name.startsWith(ScanFiles.PROCESSED_PREFIX) })
    pumpUntil { !vm.pages.value.single().processing }
  }

  @Test
  fun deletedPageCanBeBroughtBackForTenSeconds() {
    // A slow reader needs time to find "Undo"; a delete is not confirmed first.
    assertTrue(PageEditorViewModel.UNDO_WINDOW_MS >= 10_000)
  }

  @Test
  fun twoFacingPagesAreOfferedAndSplitIntoLeftAndRightPages() {
    val (sessionId, ids) = session(2)
    val spread =
      DocumentQuad(DocumentPoint(0f, 10f), DocumentPoint(60f, 10f), DocumentPoint(60f, 50f), DocumentPoint(0f, 50f))
    runBlocking { repo.updatePage(ids[0]) { it.copy(quadJson = QuadJson.encode(spread), processedVersion = it.processedVersion + 1) } }
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 2 }
    assertTrue("a wide outline is offered as two pages", vm.pages.value[0].spread)
    assertFalse("an upright page is not", vm.pages.value[1].spread)

    vm.split(ids[0])
    pumpUntil { vm.pages.value.size == 3 && allProcessed(sessionId) }
    val stored = rows(sessionId)
    assertEquals(ids[0], stored[0].id)
    assertEquals("the right page follows the left one", ids[1], stored[2].id)
    assertEquals(
      DocumentQuad(DocumentPoint(0f, 10f), DocumentPoint(30f, 10f), DocumentPoint(30f, 50f), DocumentPoint(0f, 50f)),
      QuadJson.decode(stored[0].quadJson!!),
    )
    assertEquals(
      DocumentQuad(DocumentPoint(30f, 10f), DocumentPoint(60f, 10f), DocumentPoint(60f, 50f), DocumentPoint(30f, 50f)),
      QuadJson.decode(stored[1].quadJson!!),
    )
    assertEquals(listOf(0, 1, 2), stored.map { it.position })
    assertTrue("each half has its own photo", stored[0].originalName != stored[1].originalName)
    val session = runBlocking { repo.session(sessionId)!! }
    assertTrue(repo.files.original(session, stored[1].originalName).isFile)
    assertFalse(vm.pages.value.any { it.spread })
  }

  @Test
  fun deleteIsOnlyCommittedAfterUndoWindow() {
    val (sessionId, ids) = session(3)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 3 }
    val original = row(sessionId, ids[1])!!
    val originalFile = repo.files.original(runBlocking { repo.session(sessionId)!! }, original.originalName)

    vm.delete(ids[1])
    pumpUntil { vm.order() == listOf(ids[0], ids[2]) }
    assertEquals(listOf(ids[1]), vm.pendingDeletes.value)

    testScope.testScheduler.advanceTimeBy(UNDO_MS - 100)
    pumpUntil { true }
    assertNotNull("the row stays during the undo window", row(sessionId, ids[1]))
    assertTrue("the file stays during the undo window", originalFile.isFile)

    vm.undoDelete()
    pumpUntil { vm.order() == ids && row(sessionId, ids[1])!!.pendingDeleteAt == null }
    assertTrue(vm.pendingDeletes.value.isEmpty())
    testScope.testScheduler.advanceTimeBy(UNDO_MS * 2)
    pumpUntil { true }
    assertNotNull("an undone delete is never committed", row(sessionId, ids[1]))

    vm.delete(ids[1])
    testScope.testScheduler.advanceTimeBy(UNDO_MS + 1)
    // The repository deletes the row first and the files right after it.
    pumpUntil { row(sessionId, ids[1]) == null && !originalFile.exists() }
    assertEquals(listOf(0, 1), rows(sessionId).map { it.position })
    pumpUntil { vm.pendingDeletes.value.isEmpty() && vm.order() == listOf(ids[0], ids[2]) }

    // A delete still waiting when the editor goes away is committed then.
    vm.delete(ids[2])
    pumpUntil { vm.pendingDeletes.value == listOf(ids[2]) }
    store.clear()
    pumpUntil { row(sessionId, ids[2]) == null }
    assertEquals(listOf(ids[0]), rows(sessionId).map { it.id })
  }

  @Test
  fun processingFailureMarksPageNotLost() {
    val (sessionId, ids) = session(2)
    val failing = row(sessionId, ids[0])!!.originalName
    engine.failProcess = { File(it.originalPath).name == failing }
    val vm = newViewModel(sessionId)

    pumpUntil { vm.pages.value.size == 2 && vm.pages.value[0].failed && !vm.pages.value[1].processing }
    val failed = vm.pages.value[0]
    assertFalse(failed.processing)
    assertNotNull("the original stays visible", failed.thumbnail)
    assertNotNull("the page is kept", row(sessionId, ids[0]))
    assertNull(row(sessionId, ids[0])!!.processedName)
    assertFalse(vm.pages.value[1].failed)

    // A new setting tries again.
    engine.failProcess = { false }
    vm.setMode(ids[0], ColorMode.BLACK_WHITE)
    pumpUntil { row(sessionId, ids[0])!!.processedName?.endsWith(".png") == true }
    pumpUntil { vm.pages.value[0].let { !it.failed && it.mode == ColorMode.BLACK_WHITE && !it.processing } }
  }

  @Test
  fun cropStoresTheUsersOutline() {
    val (sessionId, ids) = session(1)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) }
    val edited = DocumentQuad(DocumentPoint(0f, 0f), DocumentPoint(60f, 2f), DocumentPoint(58f, 80f), DocumentPoint(1f, 79f))

    vm.setQuad(ids[0], edited)

    pumpUntil { row(sessionId, ids[0])!!.quadSource == QUAD_SOURCE_USER && row(sessionId, ids[0])!!.processedName != null }
    assertEquals(edited, QuadJson.decode(row(sessionId, ids[0])!!.quadJson!!))
  }

  @Test
  fun deletesWithinTheWindowWaitAndUndoTogether() {
    val (sessionId, ids) = session(4)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 4 }

    vm.delete(ids[3])
    testScope.testScheduler.advanceTimeBy(UNDO_MS - 1_000)
    vm.delete(ids[0])
    pumpUntil { vm.pendingDeletes.value == listOf(ids[3], ids[0]) && vm.order() == listOf(ids[1], ids[2]) }
    // The window restarts with the second delete, so the first is not committed on its own time.
    testScope.testScheduler.advanceTimeBy(UNDO_MS - 100)
    pumpUntil { true }
    assertEquals(4, rows(sessionId).size)

    vm.undoDelete()
    pumpUntil { vm.order() == ids && rows(sessionId).all { it.pendingDeleteAt == null } }
    testScope.testScheduler.advanceTimeBy(UNDO_MS * 2)
    pumpUntil { true }
    assertEquals("both deletes are undone", 4, rows(sessionId).size)

    vm.delete(ids[1])
    vm.delete(ids[2])
    testScope.testScheduler.advanceTimeBy(UNDO_MS + 1)
    pumpUntil { rows(sessionId).map { it.id } == listOf(ids[0], ids[3]) && vm.pendingDeletes.value.isEmpty() }
    // An undo after the window finds nothing to bring back.
    vm.undoDelete()
    pumpUntil { vm.order() == listOf(ids[0], ids[3]) }
  }

  @Test
  fun deleteWaitingWhenTheProcessEndsIsCommittedAtNextStart() {
    val (sessionId, ids) = session(2)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 2 }

    vm.delete(ids[0])
    pumpUntil { row(sessionId, ids[0])?.pendingDeleteAt != null }

    // A new start finds the mark and finishes the delete the user saw. It runs on its own thread,
    // since the editor's work still needs this thread to pump the test dispatcher.
    val committed = java.util.concurrent.atomic.AtomicBoolean(false)
    kotlin.concurrent.thread { runBlocking { repo.commitPendingDeletes() }.also { committed.set(true) } }
    pumpUntil { committed.get() }
    assertEquals(listOf(ids[1]), rows(sessionId).map { it.id })
  }

  @Test
  fun pageStillMarkedWhenTheEditorOpensIsNotShownAndIsDeleted() {
    val (sessionId, ids) = session(3)
    runBlocking { repo.markPendingDelete(ids[1], true) }

    val vm = newViewModel(sessionId)

    pumpUntil { rows(sessionId).map { it.id } == listOf(ids[0], ids[2]) && vm.order() == listOf(ids[0], ids[2]) }
  }

  @Test
  fun weakOrFallbackOutlineNeedsCheckUntilTheUserSavesIt() {
    // Every draft is stored before any editor runs: an editor's work holds the storage lock until
    // the test dispatcher is pumped, so a blocking store after it would wait forever.
    val (weakSession, _) = session(1, quality = "WEAK")
    val (goodSession, _) = session(1)
    val (fallbackSession, fallbackIds) = session(1, source = "FALLBACK", quality = "BAD")

    val weak = newViewModel(weakSession)
    pumpUntil { weak.pages.value.size == 1 }
    assertTrue("a Weak outline the user has not seen is flagged", weak.pages.value.single().needsCheck)

    val good = newViewModel(goodSession)
    pumpUntil { good.pages.value.size == 1 }
    assertFalse(good.pages.value.single().needsCheck)

    val fallback = newViewModel(fallbackSession)
    pumpUntil { allProcessed(fallbackSession) && fallback.pages.value.singleOrNull()?.needsCheck == true }
    val before = row(fallbackSession, fallbackIds[0])!!

    // Crop saved without moving a corner keeps the outline and confirms it.
    fallback.setQuad(fallbackIds[0], quad)
    pumpUntil { row(fallbackSession, fallbackIds[0])!!.quadSource == QUAD_SOURCE_USER && !fallback.pages.value.single().needsCheck }
    val after = row(fallbackSession, fallbackIds[0])!!
    assertEquals("an unchanged outline is not processed again", before.processedVersion, after.processedVersion)
    assertEquals(before.processedName, after.processedName)
  }

  @Test
  fun pageWithoutAnOutlineGetsOneInTheEditor() {
    val (sessionId, ids) = session(1, source = null)
    val vm = newViewModel(sessionId)

    pumpUntil { row(sessionId, ids[0])!!.let { it.quadSource == "CLASSIC" && it.processedName != null } }
    assertEquals("GOOD", row(sessionId, ids[0])!!.quadQuality)
    pumpUntil { vm.pages.value.single().let { !it.processing && !it.findingOutline && !it.needsCheck } }
  }

  @Test
  fun outlineFoundInTheEditorIsFlaggedWhenWeak() {
    engine.quality = uniffi.translator_align.QuadQuality.WEAK
    val (sessionId, ids) = session(1, source = null)
    val vm = newViewModel(sessionId)

    pumpUntil { row(sessionId, ids[0])!!.processedName != null }
    pumpUntil { vm.pages.value.single().needsCheck }
  }

  @Test
  fun fullStorageDuringProcessingSaysSo() {
    val (sessionId, _) = session(1)
    engine.failProcess = { true }
    val noSpace = NoSpaceEngine(engine)
    val vm = newViewModel(sessionId, noSpace)

    pumpUntil { vm.pages.value.singleOrNull()?.failed == true }
    assertEquals(CaptureMessage.NO_SPACE, vm.message.value)
  }

  @Test
  fun editedPageIsProcessedBeforeThePagesQueuedWhenTheEditorOpened() {
    val (sessionId, ids) = session(5)
    val gate = GatedEngine(engine)
    val vm = newViewModel(sessionId, gate)
    // The first page's run holds the queue; the other four wait behind it.
    pumpUntil { gate.started.get() == 1 && heavy.waitingCount() == 4 }

    vm.rotate(ids[4])
    pumpUntil { vm.pages.value[4].rotation == 1 }
    // The superseded run leaves the queue and the run for the new settings joins it.
    repeat(20) {
      testScope.testScheduler.runCurrent()
      Thread.sleep(5)
    }
    pumpUntil { heavy.waitingCount() == 4 }
    gate.release.countDown()

    pumpUntil { allProcessed(sessionId) && heavy.isIdle() }
    val order = gate.completed.map { request -> ids.indexOfFirst { it in request.outputPath } }
    assertEquals("the page the user changed comes right after the run in progress", listOf(0, 4, 1, 2, 3), order)
  }

  @Test
  fun outlineThatCannotBeStoredOffersRetry() {
    val (sessionId, ids) = session(1, source = null)
    // The page table is gone once the detector returns, so storing the outline fails.
    val failing =
      object : ScanEngine by engine {
        override fun newCancelToken(): CancelToken = engine.newCancelToken()

        override fun detectQuad(
          imagePath: String,
          useModel: Boolean,
        ) = engine.detectQuad(imagePath, useModel).also {
          db.openHelper.writableDatabase.execSQL("ALTER TABLE scan_pages RENAME TO scan_pages_gone")
        }
      }
    val vm = newViewModel(sessionId, failing)

    pumpUntil { vm.pages.value.singleOrNull()?.failed == true }
    val page = vm.pages.value.single()
    assertEquals(ids[0], page.id)
    assertFalse("the search has ended", page.findingOutline)
    assertEquals(CaptureMessage.WRITE_FAILED, vm.message.value)

    db.openHelper.writableDatabase.execSQL("ALTER TABLE scan_pages_gone RENAME TO scan_pages")
    vm.retry(ids[0])
    pumpUntil { engine.calls.count { it.startsWith("detect:") } == 2 }
  }

  /** Fails every processing run the way the native engine reports a full disk. */
  private class NoSpaceEngine(
    private val inner: FakeScanEngine,
  ) : ScanEngine by inner {
    override fun newCancelToken(): CancelToken = inner.newCancelToken()

    override fun processPage(
      request: ProcessRequest,
      cancel: CancelTokenInterface,
    ): ProcessedPageInfo = throw ScanException.Io("No space left on device (os error 28)")
  }

  /** Holds every processing run until [release] opens, then answers as [inner] unless cancelled. */
  private class GatedEngine(
    private val inner: FakeScanEngine,
  ) : ScanEngine by inner {
    val release = CountDownLatch(1)
    val started = AtomicInteger()
    val completed = java.util.Collections.synchronizedList(ArrayList<ProcessRequest>())

    override fun newCancelToken(): CancelToken = inner.newCancelToken()

    override fun processPage(
      request: ProcessRequest,
      cancel: CancelTokenInterface,
    ): ProcessedPageInfo {
      started.incrementAndGet()
      check(release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "gate never opened" }
      if (cancel.isCancelled()) throw ScanException.Cancelled()
      return inner.processPage(request, cancel).also { completed += request }
    }
  }

  @Test
  fun changesWaitWhileThePagesAreExported() {
    val (sessionId, ids) = session(2)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 2 }
    val before = rows(sessionId)
    runBlocking { repo.setState(sessionId, ScanState.EXPORTING) }
    pumpUntil { vm.editLock.value == EditorLock.EXPORTING }

    vm.rotate(ids[0])
    vm.delete(ids[1])
    vm.move(ids[1], 0)
    testScope.testScheduler.advanceTimeBy(UNDO_MS * 2)
    pumpUntil { true }

    assertEquals(before, rows(sessionId))
    assertEquals(ids, vm.order())
    assertTrue(vm.pendingDeletes.value.isEmpty())

    runBlocking { repo.setState(sessionId, ScanState.DRAFT) }
    pumpUntil { vm.editLock.value == EditorLock.EDITABLE }
    vm.rotate(ids[0])
    pumpUntil { row(sessionId, ids[0])!!.rotation == 1 }
  }

  @Test
  fun undoIsRefusedOnceTheExportHasStartedAndThePageStaysOut() {
    val (sessionId, ids) = session(3)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 3 }
    vm.delete(ids[1])
    pumpUntil { row(sessionId, ids[1])!!.pendingDeleteAt != null }
    startExport(sessionId)
    pumpUntil { vm.editLock.value == EditorLock.EXPORTING }

    vm.undoDelete()
    pumpUntil { true }

    assertEquals(CaptureMessage.PAGES_LOCKED, vm.message.value)
    assertEquals(listOf(ids[0], ids[2]), vm.order())
    assertNotNull(row(sessionId, ids[1])!!.pendingDeleteAt)
    // The window ends during the export: the page the PDF left out is deleted as the user asked.
    testScope.testScheduler.advanceTimeBy(UNDO_MS + 1)
    pumpUntil { row(sessionId, ids[1]) == null }
  }

  @Test
  fun undoStoredAfterTheExportStartedIsTurnedBackIntoADelete() {
    val (sessionId, ids) = session(3)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 3 }
    vm.delete(ids[1])
    pumpUntil { row(sessionId, ids[1])!!.pendingDeleteAt != null }

    // The export starts while the editor has not yet seen it; the undo is refused when stored.
    startExport(sessionId)
    vm.undoDelete()
    pumpUntil { vm.message.value == CaptureMessage.PAGES_LOCKED }

    pumpUntil { vm.order() == listOf(ids[0], ids[2]) }
    assertEquals(listOf(ids[1]), vm.pendingDeletes.value)
    assertNotNull(row(sessionId, ids[1])!!.pendingDeleteAt)
    testScope.testScheduler.advanceTimeBy(UNDO_MS + 1)
    pumpUntil { row(sessionId, ids[1]) == null && vm.pendingDeletes.value.isEmpty() }
  }

  @Test
  fun moveRefusedByAStartedExportShowsTheStoredOrderAgain() {
    val (sessionId, ids) = session(3)
    val vm = newViewModel(sessionId)
    pumpUntil { vm.pages.value.size == 3 }

    startExport(sessionId)
    vm.move(ids[0], 2)
    pumpUntil { vm.message.value == CaptureMessage.PAGES_LOCKED }

    pumpUntil { vm.order() == ids }
    assertEquals(ids, rows(sessionId).map { it.id })
  }

  @Test
  fun editRefusedByAStartedExportSaysSo() {
    val (sessionId, ids) = session(1)
    val vm = newViewModel(sessionId)
    pumpUntil { allProcessed(sessionId) && vm.pages.value.size == 1 }

    startExport(sessionId)
    vm.rotate(ids[0])
    pumpUntil { vm.message.value == CaptureMessage.PAGES_LOCKED }

    assertEquals(0, row(sessionId, ids[0])!!.rotation)
  }

  @Test
  fun finishedSessionClosesTheEditor() {
    val (sessionId, _) = session(1)
    val vm = newViewModel(sessionId)
    pumpUntil { vm.pages.value.size == 1 }

    runBlocking { db.scanSessionDao().delete(sessionId) }

    pumpUntil { vm.editLock.value == EditorLock.CLOSED }
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
    const val UNDO_MS = 5_000L
  }
}
