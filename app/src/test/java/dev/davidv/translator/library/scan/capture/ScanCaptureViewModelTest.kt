package dev.davidv.translator.library.scan.capture

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.scan.DetectorPolicy
import dev.davidv.translator.library.scan.editor.PageEditorViewModel
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.PickedImage
import dev.davidv.translator.library.scan.session.QUAD_SOURCE_USER
import dev.davidv.translator.library.scan.session.QuadJson
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.outlineNeedsCheck
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * The capture flow against a real repository (in-memory Room, temporary directories), the real
 * heavy-work queue and [FakeScanEngine]. Room and the queue deliver on their own threads, so every
 * assertion waits on the state flow with a timeout.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanCaptureViewModelTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: ScanRepository
  private lateinit var prefs: SharedPreferences
  private val engine = FakeScanEngine()
  private val heavy = HeavyWorkQueue(Dispatchers.IO)
  private val viewModels = mutableListOf<ScanCaptureViewModel>()

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    context = ApplicationProvider.getApplicationContext()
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
    prefs = context.getSharedPreferences("scan-capture-test", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
  }

  @After
  fun tearDown() {
    // Work still running in a view model resumes on Dispatchers.Main; it must end before Main is
    // reset and the database closes, or it races the next test's setup.
    runBlocking { withTimeout(TIMEOUT_MS) { viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } } }
    db.close()
    Dispatchers.resetMain()
  }

  private fun track(vm: ScanCaptureViewModel): ScanCaptureViewModel = vm.also { viewModels += it }

  // ---- fixtures ----------------------------------------------------------------------------

  private fun newViewModel(
    policy: DetectorPolicy = DetectorPolicy(weightsLicenseVerified = false),
    scanEngine: ScanEngine = engine,
    savedState: SavedStateHandle = SavedStateHandle(),
    scanRepo: ScanRepository = repo,
  ) = track(ScanCaptureViewModel(scanRepo, scanEngine, heavy, policy, prefs, newTitle = { "Scan" }, savedState = savedState))

  private fun drafts(): List<String> = runBlocking { repo.observeDrafts().first().map { it.id } }

  private fun jpeg(
    width: Int = 60,
    height: Int = 80,
  ): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.WHITE)
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
  }

  private fun ScanCaptureViewModel.await(condition: (CaptureUiState) -> Boolean): CaptureUiState =
    runBlocking { withTimeout(TIMEOUT_MS) { state.first(condition) } }

  private fun waitUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (!condition()) {
      check(System.currentTimeMillis() < deadline) { "condition not met within $TIMEOUT_MS ms" }
      Thread.sleep(10)
    }
  }

  private fun capture(vm: ScanCaptureViewModel) {
    val bytes = jpeg()
    vm.onCaptured { it.writeBytes(bytes) }
  }

  private fun pages(sessionId: String): List<ScanPageEntity> = runBlocking { repo.pages(sessionId) }

  private fun detectCalls() = engine.calls.count { it.startsWith("detect:") }

  // ---- tests -------------------------------------------------------------------------------

  @Test
  fun captureAddsPageThenDetects() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    // A narration-priority job holds the queue, so detection can only wait for its turn.
    val release = CompletableDeferred<Unit>()
    val holder = GlobalScope.launch(Dispatchers.IO) { heavy.run(HeavyWorkQueue.PRIORITY_NARRATION) { release.await() } }
    waitUntil { !heavy.isIdle() && heavy.waitingCount() == 0 }
    var detectedBeforePrefetch: Boolean? = null
    val prefetch =
      GlobalScope.launch(Dispatchers.IO) {
        heavy.run(HeavyWorkQueue.PRIORITY_PREFETCH) { detectedBeforePrefetch = detectCalls() > 0 }
      }
    waitUntil { heavy.waitingCount() == 1 }

    capture(vm)

    val added = vm.await { it.pageCount == 1 }
    val sessionId = added.sessionId!!
    assertNotNull("the thumbnail shows before detection", added.lastThumbnail)
    // Detection is queued behind the held job, ahead of the prefetch job.
    waitUntil { heavy.waitingCount() == 2 }
    assertEquals("no detection before the page is stored and its turn comes", 0, detectCalls())
    assertNull(pages(sessionId).single().quadSource)

    release.complete(Unit)
    val confirming = vm.await { it.pendingQuad != null }
    runBlocking {
      holder.join()
      prefetch.join()
    }

    assertEquals(true, detectedBeforePrefetch)
    val page = pages(sessionId).single()
    assertEquals(QuadSource.CLASSIC.name, page.quadSource)
    assertEquals(confirming.pendingQuad!!.quad, QuadJson.decode(page.quadJson!!))
    assertEquals(page.id, confirming.pendingQuad!!.pageId)
    assertNull(confirming.message)
  }

  @Test
  fun badQualityShowsManualCornersMessage() {
    engine.quality = QuadQuality.BAD
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    capture(vm)

    val state = vm.await { it.pendingQuad != null }
    assertEquals(CaptureMessage.EDGES_NOT_FOUND, state.message)
    assertTrue("a bad outline opens straight in the corner editor", state.pendingQuad!!.editing)
  }

  @Test
  fun packOfferShownOnceWhenPolicyAllows() {
    engine.quality = QuadQuality.BAD
    val vm = newViewModel(DetectorPolicy(weightsLicenseVerified = true))
    vm.startSession(ScanKind.DOCUMENT)

    capture(vm)
    val first = vm.await { it.pendingQuad != null }
    assertEquals(CaptureMessage.OFFER_DETECT_PACK, first.message)
    vm.messageShown()
    vm.acceptQuad(first.pendingQuad!!.pageId, first.pendingQuad!!.quad, alwaysAccept = false)
    vm.await { it.pendingQuad == null && it.message == null }

    capture(vm)
    val second = vm.await { it.pageCount == 2 && it.pendingQuad != null }
    assertEquals("the offer is shown once", CaptureMessage.EDGES_NOT_FOUND, second.message)

    // A pack that cannot be offered is never offered, however bad the outlines are.
    prefs.edit().clear().commit()
    val closed = newViewModel(DetectorPolicy(weightsLicenseVerified = false))
    closed.startSession(ScanKind.DOCUMENT)
    repeat(2) {
      capture(closed)
      val state = closed.await { s -> s.pageCount == it + 1 && s.pendingQuad != null }
      assertEquals(CaptureMessage.EDGES_NOT_FOUND, state.message)
      closed.messageShown()
      closed.acceptQuad(state.pendingQuad!!.pageId, state.pendingQuad!!.quad, alwaysAccept = false)
      closed.await { s -> s.pendingQuad == null }
    }
  }

  @Test
  fun alwaysAcceptSkipsSheetNextTime() {
    val vm = newViewModel()
    vm.startSession(ScanKind.HANDWRITING)

    capture(vm)
    val first = vm.await { it.pendingQuad != null }
    vm.acceptQuad(first.pendingQuad!!.pageId, first.pendingQuad!!.quad, alwaysAccept = true)
    vm.await { it.pendingQuad == null }

    capture(vm)
    val sessionId = vm.await { it.pageCount == 2 }.sessionId!!
    waitUntil { pages(sessionId).all { it.quadSource != null } }
    assertNull("a good outline is accepted without asking", vm.state.value.pendingQuad)

    // The choice is remembered for the next scanner visit.
    val next = newViewModel()
    next.resume(sessionId)
    next.await { it.pageCount == 2 }
    capture(next)
    next.await { it.pageCount == 3 }
    waitUntil { pages(sessionId).all { it.quadSource != null } }
    assertNull(next.state.value.pendingQuad)
  }

  @Test
  fun weakOutlineIsCheckedEvenWhenAlwaysAccepted() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    capture(vm)
    val first = vm.await { it.pendingQuad != null }
    vm.acceptQuad(first.pendingQuad!!.pageId, first.pendingQuad!!.quad, alwaysAccept = true)
    vm.await { it.pendingQuad == null && !it.outlineCheck }

    engine.quality = QuadQuality.WEAK
    capture(vm)
    val weak = vm.await { it.pageCount == 2 && it.pendingQuad != null }.pendingQuad!!
    assertEquals(QuadQuality.WEAK, weak.quality)
    assertFalse("a weak outline opens in the confirmation sheet", weak.editing)
    vm.acceptQuad(weak.pageId, weak.quad, alwaysAccept = false)
    vm.await { it.pendingQuad == null }

    engine.quality = QuadQuality.GOOD
    capture(vm)
    val sessionId = vm.await { it.pageCount == 3 }.sessionId!!
    waitUntil { pages(sessionId).all { it.quadSource != null } }
    assertNull("a good outline is still accepted without asking", vm.state.value.pendingQuad)
  }

  @Test
  fun pickedRejectedCountShown() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    val good = jpeg()
    val items =
      listOf(
        PickedImage({ ByteArrayInputStream(good) }, "image/jpeg"),
        PickedImage({ ByteArrayInputStream("not an image".toByteArray()) }, "image/jpeg"),
        PickedImage({ ByteArrayInputStream(good) }, "image/jpeg"),
      )

    vm.onPicked(items)

    val state = vm.await { it.message != null && it.pageCount == 2 }
    assertEquals(CaptureMessage.PICK_REJECTED, state.message)
    assertEquals(1, state.messageCount)
    val sessionId = state.sessionId!!
    waitUntil { pages(sessionId).all { it.quadSource != null } }
    assertNull("good gallery outlines need no confirmation", vm.state.value.pendingQuad)
  }

  @Test
  fun sessionFullStopsCapture() {
    val sessionId =
      runBlocking {
        val session = repo.createSession(ScanKind.DOCUMENT, "Full")
        repeat(ScanRepository.MAX_PAGES) { index ->
          db.scanPageDao().insert(
            ScanPageEntity(
              id = "p$index",
              sessionId = session.id,
              position = index,
              originalName = "orig_p$index.jpg",
              quadJson = "{}",
              quadSource = QUAD_SOURCE_USER,
              rotation = 0,
              colorMode = "GRAY",
              filterJson = "{}",
              processedName = null,
              processedVersion = 0,
              recognitionName = null,
              recognitionStatus = "NONE",
              reviewState = "NOT_REVIEWED",
              pdfMode = null,
            ),
          )
        }
        session.id
      }
    val vm = newViewModel()
    vm.resume(sessionId)
    vm.await { it.pageCount == ScanRepository.MAX_PAGES }
    var cameraUsed = false

    vm.onCaptured { cameraUsed = true }

    val state = vm.await { it.message != null }
    assertEquals(CaptureMessage.SESSION_FULL, state.message)
    assertEquals(ScanRepository.MAX_PAGES, state.messageCount)
    assertFalse("no photo is taken for a full session", cameraUsed)
    assertTrue(state.full)
    assertEquals(ScanRepository.MAX_PAGES, pages(sessionId).size)
  }

  @Test
  fun detectorCrashFallsBackToManualCorners() {
    val crashing =
      object : ScanEngine by engine {
        override fun detectQuad(
          imagePath: String,
          useModel: Boolean,
        ) = throw IllegalStateException("native detector failed")
      }
    val vm = newViewModel(scanEngine = crashing)
    vm.startSession(ScanKind.DOCUMENT)

    capture(vm)

    val state = vm.await { it.pendingQuad != null }
    val pending = state.pendingQuad!!
    assertEquals(QuadSource.FALLBACK, pending.source)
    assertEquals(QuadQuality.BAD, pending.quality)
    assertTrue("a failed detection opens the corner editor", pending.editing)
    assertEquals(CaptureMessage.EDGES_NOT_FOUND, state.message)
    assertEquals(
      "the fallback is stored, so a resume does not detect again",
      QuadSource.FALLBACK.name,
      pages(state.sessionId!!).single().quadSource,
    )
  }

  @Test
  fun ottomanSessionStoresLanguageAndKeepsItAcrossKindAndRestore() {
    val saved = SavedStateHandle()
    val first = newViewModel(savedState = saved)
    first.open(null, ScanKind.DOCUMENT, language = "ota")
    assertEquals("ota", first.state.value.language)
    // Changing the kind before the first page keeps the chosen language.
    first.startSession(ScanKind.HANDWRITING, first.state.value.language)
    first.startSession(ScanKind.DOCUMENT, first.state.value.language)
    capture(first)
    val sessionId = first.await { it.pageCount == 1 }.sessionId!!
    assertEquals("ota", runBlocking { repo.session(sessionId)!!.language })
    waitUntil { pages(sessionId).all { it.quadSource != null } }

    // A restored scanner, and one reopened on the draft, show the draft's language.
    val restored = newViewModel(savedState = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
    restored.open(null, ScanKind.DOCUMENT)
    assertEquals("ota", restored.await { it.pageCount == 1 }.language)
    val reopened = newViewModel()
    reopened.open(sessionId, ScanKind.DOCUMENT)
    assertEquals("ota", reopened.await { it.pageCount == 1 }.language)
  }

  @Test
  fun turkishIsTheDefaultLanguage() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    assertEquals("tr", vm.state.value.language)
    capture(vm)
    val sessionId = vm.await { it.pageCount == 1 }.sessionId!!
    assertEquals("tr", runBlocking { repo.session(sessionId)!!.language })
  }

  @Test
  fun newSessionIsRestoredAfterProcessDeath() {
    val saved = SavedStateHandle()
    val first = newViewModel(savedState = saved)
    first.open(null, ScanKind.HANDWRITING)
    capture(first)
    val sessionId = first.await { it.pageCount == 1 }.sessionId!!
    waitUntil { pages(sessionId).all { it.quadSource != null } }

    // A new process restores the saved state into a new view model for the same screen.
    val restored = newViewModel(savedState = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
    restored.open(null, ScanKind.DOCUMENT)
    val state = restored.await { it.pageCount == 1 }
    assertEquals(sessionId, state.sessionId)
    assertEquals(ScanKind.HANDWRITING, state.kind)

    restored.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))
    restored.await { it.pageCount == 2 }
    assertEquals("the pick joins the restored draft", listOf(sessionId), drafts())
  }

  @Test
  fun pickRightAfterResumeJoinsTheResumedDraft() {
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val vm = newViewModel()

    vm.resume(sessionId)
    vm.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))

    vm.await { it.pageCount == 1 && !it.busy }
    assertEquals(listOf(sessionId), drafts())
    assertEquals(1, pages(sessionId).size)
  }

  @Test
  fun storageErrorsShowWriteFailedNotACameraFailure() {
    val sql = db.openHelper.writableDatabase
    sql.execSQL("CREATE TRIGGER fail_pages BEFORE INSERT ON scan_pages BEGIN SELECT RAISE(ABORT, 'test failure'); END")
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val vm = newViewModel()
    vm.resume(sessionId)
    vm.await { it.sessionId == sessionId }

    vm.onCaptured { it.writeBytes(jpeg()) }
    assertEquals(CaptureMessage.WRITE_FAILED, vm.await { it.message != null && !it.busy }.message)
    vm.messageShown()
    vm.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))
    assertEquals(CaptureMessage.WRITE_FAILED, vm.await { it.message != null && !it.busy }.message)

    // The first page of a new scan cannot even create its session.
    sql.execSQL("CREATE TRIGGER fail_sessions BEFORE INSERT ON scan_sessions BEGIN SELECT RAISE(ABORT, 'test failure'); END")
    val fresh = newViewModel()
    fresh.startSession(ScanKind.DOCUMENT)
    fresh.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))
    assertEquals(CaptureMessage.WRITE_FAILED, fresh.await { it.message != null && !it.busy }.message)
    fresh.messageShown()
    fresh.onCaptured { it.writeBytes(jpeg()) }
    assertEquals(CaptureMessage.WRITE_FAILED, fresh.await { it.message != null && !it.busy }.message)
  }

  @Test
  fun interruptedCaptureAsksToTryAgain() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    vm.onCaptured { throw CaptureInterruptedException() }

    val state = vm.await { it.message != null && !it.busy }
    assertEquals(CaptureMessage.CAPTURE_INTERRUPTED, state.message)
    assertEquals(0, state.pageCount)
  }

  @Test
  fun fullDiskWhileCopyingThePhotoShowsNoSpace() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    vm.onCaptured { throw IOException("write failed: ENOSPC (No space left on device)") }

    assertEquals(CaptureMessage.NO_SPACE, vm.await { it.message != null && !it.busy }.message)
  }

  @Test
  fun tooLargeAndUnreadableImagesAreCountedSeparately() {
    val small =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan2"),
        booksDir = tmp.newFolder("books2"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp2")), maxSourceBytes = 4_000),
        usableSpace = { Long.MAX_VALUE / 4 },
      ).also { runBlocking { it.repairAtStartup() } }
    val big = {
      object : InputStream() {
        private var left = 10_000

        override fun read(): Int = if (left-- > 0) 0 else -1
      }
    }
    val good = jpeg()
    val vm = newViewModel(scanRepo = small)
    vm.startSession(ScanKind.DOCUMENT)

    vm.onPicked(
      listOf(
        PickedImage(big, "image/jpeg"),
        PickedImage(big, "image/jpeg"),
        PickedImage({
          ByteArrayInputStream(good)
        }, "image/jpeg"),
      ),
    )
    val onlyLarge = vm.await { it.message != null && !it.busy }
    assertEquals(CaptureMessage.PICK_TOO_LARGE, onlyLarge.message)
    assertEquals(2, onlyLarge.messageCount)
    vm.messageShown()

    vm.onPicked(
      listOf(
        PickedImage(big, "image/jpeg"),
        PickedImage({ ByteArrayInputStream("not an image".toByteArray()) }, "image/jpeg"),
        PickedImage({ ByteArrayInputStream("still not".toByteArray()) }, "image/jpeg"),
      ),
    )
    val mixed = vm.await { it.message != null && !it.busy }
    assertEquals(CaptureMessage.PICK_REJECTED, mixed.message)
    assertEquals("unreadable images", 2, mixed.messageCount)
    assertEquals("too large images", 1, mixed.messageExtra)
  }

  @Test
  fun deleteLastPageRemovesOnlyTheNewestPage() {
    prefs.edit().putBoolean("always_accept_quad", true).commit()
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    capture(vm)
    vm.await { it.pageCount == 1 }
    capture(vm)
    val sessionId = vm.await { it.pageCount == 2 && !it.busy }.sessionId!!
    val keep = pages(sessionId).first().id

    vm.deleteLastPage()

    vm.await { it.pageCount == 1 }
    assertEquals(listOf(keep), pages(sessionId).map { it.id })
  }

  @Test
  fun outlineCheckCanBeTurnedBackOn() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    capture(vm)
    val first = vm.await { it.pendingQuad != null }
    vm.acceptQuad(first.pendingQuad!!.pageId, first.pendingQuad!!.quad, alwaysAccept = true)
    val off = vm.await { it.pendingQuad == null && !it.outlineCheck }
    assertEquals("turning the check off says how to undo it", CaptureMessage.OUTLINE_CHECK_OFF, off.message)

    vm.setOutlineCheck(true)
    assertTrue(vm.state.value.outlineCheck)
    capture(vm)
    assertNotNull("good outlines are shown again", vm.await { it.pageCount == 2 && it.pendingQuad != null }.pendingQuad)
    assertTrue(newViewModel().state.value.outlineCheck)
  }

  @Test
  fun autoCaptureIsOffAndRulingIgnoredByDefault() {
    val state = newViewModel().state.value
    assertFalse(state.autoCapture)
    assertTrue(state.ignoreRuling)
    assertTrue(ScanCaptureViewModel.ignoreRuling(prefs))
  }

  @Test
  fun scannerSettingsAreKeptForLaterVisitsAndNewSessions() {
    val vm = newViewModel()
    vm.setAutoCapture(true)
    vm.setIgnoreRuling(false)
    vm.startSession(ScanKind.HANDWRITING)
    assertTrue(vm.state.value.autoCapture)
    assertFalse(vm.state.value.ignoreRuling)
    val later = newViewModel().state.value
    assertTrue(later.autoCapture)
    assertFalse(later.ignoreRuling)
    assertFalse("the recognizer reads the same setting", ScanCaptureViewModel.ignoreRuling(prefs))
  }

  @Test
  fun sessionFinishedElsewhereStopsPicksWithWriteFailed() {
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val vm = newViewModel()
    vm.resume(sessionId)
    vm.await { it.sessionId == sessionId }
    runBlocking { repo.setState(sessionId, ScanState.EXPORTING) }

    vm.onCaptured { it.writeBytes(jpeg()) }

    assertEquals(CaptureMessage.WRITE_FAILED, vm.await { it.message != null && !it.busy }.message)
  }

  @Test
  fun failedCaptureWithAnOpenCameraAsksToTryAgain() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    vm.onCaptured { throw IOException("Camera capture timed out") }

    val state = vm.await { it.message != null && !it.busy }
    assertEquals(CaptureMessage.CAPTURE_FAILED, state.message)
    assertEquals(0, state.pageCount)
  }

  @Test
  fun photoNotStoredLeavesThePageToAutomaticCapture() {
    var now = 0L
    val policy = DetectorPolicy(weightsLicenseVerified = false)
    val vm = track(ScanCaptureViewModel(repo, engine, heavy, policy, prefs, clock = { now }))
    vm.startSession(ScanKind.DOCUMENT)
    val page =
      QuadDetection(
        DocumentQuad(DocumentPoint(10f, 10f), DocumentPoint(300f, 10f), DocumentPoint(300f, 400f), DocumentPoint(10f, 400f)),
        QuadSource.CLASSIC,
        QuadQuality.GOOD,
      )
    vm.autoShot.offer(page)
    // The shutter spends the page in view before the photo is taken.
    vm.autoShot.reset()
    now = 200
    vm.autoShot.offer(page)
    assertTrue(vm.autoShot.pageSpent)

    vm.onCaptured { throw IOException("Camera capture timed out") }
    vm.await { it.message != null && !it.busy }
    assertFalse("a failed photo does not spend the page", vm.autoShot.pageSpent)

    vm.messageShown()
    vm.autoShot.reset()
    now = 400
    vm.autoShot.offer(page)
    capture(vm)
    vm.await { it.pageCount == 1 && !it.busy }
    assertTrue("a stored photo keeps the page spent", vm.autoShot.pageSpent)
  }

  /** The live outline of a 290 × 390 px page (diagonal 487 px) moved [dx] px sideways. */
  private fun livePage(dx: Float = 0f) =
    QuadDetection(
      DocumentQuad(
        DocumentPoint(10f + dx, 10f),
        DocumentPoint(300f + dx, 10f),
        DocumentPoint(300f + dx, 400f),
        DocumentPoint(10f + dx, 400f),
      ),
      QuadSource.CLASSIC,
      QuadQuality.GOOD,
    )

  /** The content signature of printed page [seed]. */
  private fun content(seed: Int): PageSignature {
    val r = kotlin.random.Random(seed)
    return PageSignature(ByteArray(PageSignature.CELLS) { r.nextInt(-90, 91).toByte() })
  }

  /**
   * Takes page [seed] with the shutter as the scanner does (the page in view is spent with its
   * content first) and returns the session once the photo is stored.
   */
  private fun shootPage(
    vm: ScanCaptureViewModel,
    seed: Int,
    pages: Int,
  ): String {
    vm.autoShot.offer(livePage(), armed = false, signature = content(seed))
    vm.autoShot.userShot()
    capture(vm)
    return vm.await { it.pageCount == pages && !it.busy && !it.detecting }.sessionId!!
  }

  /**
   * Drives automatic capture as the scanner does, with a page held still under the camera for
   * 10 s at 5 frames per second; [write] makes each photo. Returns the message of each photo taken.
   */
  private fun holdPageStill(
    vm: ScanCaptureViewModel,
    clock: LongArray,
    signature: PageSignature? = null,
    shift: (Long) -> Float = { 0f },
    write: (File) -> Unit,
  ): List<CaptureMessage?> {
    val told = ArrayList<CaptureMessage?>()
    val end = clock[0] + 10_000
    while (clock[0] <= end) {
      val ready = vm.state.value.let { !it.busy && it.pendingQuad == null }
      if (vm.autoShot.offer(livePage(shift(clock[0])), armed = ready, signature = signature)) {
        vm.autoShot.reset()
        vm.onCaptured(automatic = true, write = write)
        told += vm.await { !it.busy && (it.message != null || it.pendingQuad != null || it.pageCount > 0) }.message
        vm.messageShown()
      }
      clock[0] += 200
    }
    return told
  }

  @Test
  fun fullStorageWithThePageHeldStillIsTriedOnce() {
    val clock = longArrayOf(0L)
    val full =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan-full"),
        booksDir = tmp.newFolder("books-full"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        usableSpace = { 0L },
      ).also { runBlocking { it.repairAtStartup() } }
    val vm = track(ScanCaptureViewModel(full, engine, heavy, DetectorPolicy(weightsLicenseVerified = false), prefs, clock = { clock[0] }))
    vm.startSession(ScanKind.DOCUMENT)
    val bytes = jpeg()

    val told = holdPageStill(vm, clock) { it.writeBytes(bytes) }

    assertEquals("a lasting failure is tried once", listOf(CaptureMessage.NO_SPACE), told)
    assertTrue("automatic capture says it does not work on this page", vm.autoShot.stalled)
  }

  @Test
  fun failedCameraWriteWithThePageHeldStillIsTriedTwice() {
    val clock = longArrayOf(0L)
    val vm = track(ScanCaptureViewModel(repo, engine, heavy, DetectorPolicy(weightsLicenseVerified = false), prefs, clock = { clock[0] }))
    vm.startSession(ScanKind.DOCUMENT)

    val told = holdPageStill(vm, clock) { throw IOException("Camera capture timed out") }

    assertEquals("a failure that may pass is tried again once", listOf(CaptureMessage.CAPTURE_FAILED, CaptureMessage.CAPTURE_FAILED), told)
    assertTrue(vm.autoShot.stalled)
  }

  private fun reopen(
    sessionId: String,
    clock: LongArray,
  ): ScanCaptureViewModel {
    val reopened =
      track(ScanCaptureViewModel(repo, engine, heavy, DetectorPolicy(weightsLicenseVerified = false), prefs, clock = { clock[0] }))
    reopened.open(sessionId, ScanKind.DOCUMENT)
    reopened.await { it.sessionId == sessionId && !it.busy && !it.detecting && it.pendingQuad == null }
    // The draft's last photo is compared once the draft is read, on Room's thread.
    waitUntil { !reopened.autoShot.draftPending }
    return reopened
  }

  @Test
  fun reopenedDraftDoesNotTakeTheSamePageStillInView() {
    // No outline check waits, so automatic capture is armed for the whole hold.
    prefs.edit().putBoolean("always_accept_quad", true).commit()
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    val sessionId = shootPage(vm, seed = 5, pages = 1)

    val clock = longArrayOf(0L)
    val reopened = reopen(sessionId, clock)
    val bytes = jpeg()

    assertEquals(
      "the page taken last, still in view when the draft opens, is not taken again",
      emptyList<CaptureMessage?>(),
      holdPageStill(reopened, clock, signature = content(5)) { it.writeBytes(bytes) },
    )
    assertTrue("the page is told as taken", reopened.autoShot.pageSpent)
    assertEquals(1, reopened.state.value.pageCount)
  }

  @Test
  fun reopenedDraftTakesTheNextPageTurnedWhileAway() {
    // Page 5 was taken last; while the app was away (a call, the process ended) the reader turned
    // to page 6. It is not told as taken and automatic capture takes it.
    prefs.edit().putBoolean("always_accept_quad", true).commit()
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    val sessionId = shootPage(vm, seed = 5, pages = 1)

    val clock = longArrayOf(0L)
    val reopened = reopen(sessionId, clock)
    val bytes = jpeg()

    assertEquals(listOf<CaptureMessage?>(null), holdPageStill(reopened, clock, signature = content(6)) { it.writeBytes(bytes) })
    assertEquals(2, reopened.state.value.pageCount)
  }

  @Test
  fun pageHeldStillWhileTheDraftLoadsIsNotTakenAgain() {
    // The draft is slow to read (the database is busy) while page 5, its last photo, is held
    // still under the camera; the frames come before the draft is known.
    prefs.edit().putBoolean("always_accept_quad", true).commit()
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    val sessionId = shootPage(vm, seed = 5, pages = 1)

    val busy = CountDownLatch(1)
    val release = CountDownLatch(1)
    val holder =
      thread {
        db.runInTransaction {
          busy.countDown()
          release.await()
        }
      }
    busy.await()
    val clock = longArrayOf(0L)
    val reopened =
      track(ScanCaptureViewModel(repo, engine, heavy, DetectorPolicy(weightsLicenseVerified = false), prefs, clock = { clock[0] }))
    reopened.open(sessionId, ScanKind.DOCUMENT)
    var fired = 0
    while (clock[0] <= 3_000) {
      if (reopened.autoShot.offer(livePage(), armed = true, signature = content(5))) fired++
      clock[0] += 200
    }
    assertEquals("the draft is still being read", null, reopened.state.value.sessionId)
    release.countDown()
    holder.join()
    reopened.await { it.sessionId == sessionId && !it.busy && !it.detecting && it.pendingQuad == null }
    waitUntil { !reopened.autoShot.draftPending }

    assertEquals("nothing is taken before the draft is read", 0, fired)
    val bytes = jpeg()
    assertEquals(emptyList<CaptureMessage?>(), holdPageStill(reopened, clock, signature = content(5)) { it.writeBytes(bytes) })
    assertEquals(1, reopened.state.value.pageCount)
  }

  @Test
  fun reopenedDraftWithoutAStoredSignatureDoesNotClaimThePageTaken() {
    // The last photo's content is not known (a page without content, or a draft from before
    // signatures were kept): the page in view is not told as taken.
    prefs.edit().putBoolean("always_accept_quad", true).commit()
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    capture(vm)
    val sessionId = vm.await { it.pageCount == 1 && !it.busy && !it.detecting }.sessionId!!

    val clock = longArrayOf(0L)
    val reopened = reopen(sessionId, clock)
    reopened.autoShot.offer(livePage(), armed = false, signature = content(5))
    assertFalse(reopened.autoShot.pageSpent)
  }

  @Test
  fun draftThatCannotBeReadDoesNotClaimThePageTaken() {
    val clock = longArrayOf(0L)
    val vm = track(ScanCaptureViewModel(repo, engine, heavy, DetectorPolicy(weightsLicenseVerified = false), prefs, clock = { clock[0] }))
    vm.open("no-such-draft", ScanKind.DOCUMENT)
    vm.await { it.message == CaptureMessage.WRITE_FAILED }
    vm.autoShot.offer(livePage(), armed = false, signature = content(5))
    assertFalse("the first page of the new, empty scan is not told as taken", vm.autoShot.pageSpent)
  }

  @Test
  fun olderDraftAfterAnotherScanDoesNotClaimThePageTaken() {
    // Draft A's last photo shows page 5; later draft B takes page 9. Only the latest photo is
    // remembered, so on reopening A the page in view is compared with nothing and not claimed.
    prefs.edit().putBoolean("always_accept_quad", true).commit()
    val a = newViewModel()
    a.startSession(ScanKind.DOCUMENT)
    val first = shootPage(a, seed = 5, pages = 1)
    val b = newViewModel()
    b.startSession(ScanKind.DOCUMENT)
    val second = shootPage(b, seed = 9, pages = 1)

    val clock = longArrayOf(0L)
    val reopenedA = reopen(first, clock)
    reopenedA.autoShot.offer(livePage(), armed = false, signature = content(5))
    assertFalse(reopenedA.autoShot.pageSpent)
    // Draft B, the latest photo, still knows its page.
    val reopenedB = reopen(second, clock)
    reopenedB.autoShot.offer(livePage(), armed = false, signature = content(9))
    assertTrue(reopenedB.autoShot.pageSpent)
  }

  @Test
  fun fullStorageWithAShakingHandIsTriedOnce() {
    // The tablet is held by hand: after the photo the page drifts back and forth by about 2 % of
    // its diagonal. The drift does not make the page new, so the photo is not tried again.
    val clock = longArrayOf(0L)
    val full =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan-full"),
        booksDir = tmp.newFolder("books-full"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        usableSpace = { 0L },
      ).also { runBlocking { it.repairAtStartup() } }
    val vm = track(ScanCaptureViewModel(full, engine, heavy, DetectorPolicy(weightsLicenseVerified = false), prefs, clock = { clock[0] }))
    vm.startSession(ScanKind.DOCUMENT)
    val bytes = jpeg()

    val told =
      holdPageStill(vm, clock, shift = { t -> if (t < 1_200) 0f else 10f * kotlin.math.sin(t / 700.0).toFloat() }) { it.writeBytes(bytes) }

    assertEquals(listOf(CaptureMessage.NO_SPACE), told)
    assertTrue(vm.autoShot.stalled)
  }

  @Test
  fun deletingTheOnlyPageLeavesNoEmptyDraft() {
    prefs.edit().putBoolean("always_accept_quad", true).commit()
    val vm = newViewModel()
    vm.startSession(ScanKind.HANDWRITING)
    capture(vm)
    val sessionId = vm.await { it.pageCount == 1 && !it.busy && !it.detecting }.sessionId!!

    vm.deleteLastPage()

    val reset = vm.await { it.sessionId == null && !it.busy }
    assertEquals(0, reset.pageCount)
    assertEquals("the kind chosen for the scan stays", ScanKind.HANDWRITING, reset.kind)
    assertTrue("no empty draft is left", drafts().isEmpty())
    assertNull(runBlocking { repo.session(sessionId) })

    // The next photo starts a new draft.
    capture(vm)
    val next = vm.await { it.pageCount == 1 && it.sessionId != null }
    assertTrue(next.sessionId != sessionId)
    assertEquals(listOf(next.sessionId), drafts())
  }

  @Test
  fun fixLaterKeepsEveryWaitingOutlineAndFreesTheShutter() {
    engine.quality = QuadQuality.BAD
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    vm.onPicked(List(3) { PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg") })

    val waiting = vm.await { it.pendingCount == 3 && !it.detecting }
    assertNotNull(waiting.pendingQuad)
    vm.fixLater()

    val done = vm.await { it.pendingQuad == null }
    assertEquals(0, done.pendingCount)
    val stored = pages(done.sessionId!!)
    assertEquals(3, stored.size)
    assertTrue("each page keeps its detected outline for the page editor", stored.all { it.quadSource == QuadSource.CLASSIC.name })
  }

  @Test
  fun uncheckedWeakOutlineIsAskedAgainWhenTheDraftIsResumed() {
    engine.quality = QuadQuality.WEAK
    val first = newViewModel()
    first.startSession(ScanKind.DOCUMENT)
    capture(first)
    val asked = first.await { it.pendingQuad != null }
    val sessionId = asked.sessionId!!
    val pageId = asked.pendingQuad!!.pageId
    assertEquals("the grade is stored with the outline", QuadQuality.WEAK.name, pages(sessionId).single().quadQuality)

    // The scanner is left without answering, as when the user opens the page editor.
    val resumed = newViewModel()
    resumed.open(sessionId, ScanKind.DOCUMENT)
    val again = resumed.await { it.pendingQuad != null }.pendingQuad!!
    assertEquals(pageId, again.pageId)
    assertEquals(QuadQuality.WEAK, again.quality)
    val before = pages(sessionId).single()

    resumed.acceptQuad(pageId, again.quad, alwaysAccept = false)
    waitUntil { pages(sessionId).single().quadSource == QUAD_SOURCE_USER }
    assertEquals("an unchanged outline is not processed again", before.processedVersion, pages(sessionId).single().processedVersion)

    val third = newViewModel()
    third.open(sessionId, ScanKind.DOCUMENT)
    third.await { it.pageCount == 1 }
    Thread.sleep(200)
    assertNull("a confirmed outline is not asked again", third.state.value.pendingQuad)
  }

  @Test
  fun dismissedCheckLeavesTheOutlineUnconfirmed() {
    engine.quality = QuadQuality.WEAK
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    capture(vm)
    val asked = vm.await { it.pendingQuad != null }
    val sessionId = asked.sessionId!!

    vm.dismissQuad(asked.pendingQuad!!.pageId)

    vm.await { it.pendingQuad == null }
    Thread.sleep(200)
    val page = pages(sessionId).single()
    assertEquals(QuadSource.CLASSIC.name, page.quadSource)
    assertTrue("the page editor still flags it", page.outlineNeedsCheck())
  }

  @Test
  fun scannerOpenedToPickOrFromTheEditorDoesNotAskAboutOlderOutlines() {
    engine.quality = QuadQuality.WEAK
    val first = newViewModel()
    first.startSession(ScanKind.DOCUMENT)
    capture(first)
    val sessionId = first.await { it.pendingQuad != null }.sessionId!!

    val picking = newViewModel(savedState = SavedStateHandle(mapOf(ScanCaptureViewModel.KEY_PICK to true)))
    picking.open(sessionId, ScanKind.DOCUMENT)
    picking.await { it.pageCount == 1 }
    val adding = newViewModel(savedState = SavedStateHandle(mapOf(ScanCaptureViewModel.KEY_FROM_EDITOR to true)))
    adding.open(sessionId, ScanKind.DOCUMENT)
    adding.await { it.pageCount == 1 }
    Thread.sleep(200)
    assertNull(picking.state.value.pendingQuad)
    assertNull("the editor that opened the scanner already flags it", adding.state.value.pendingQuad)
  }

  @Test
  fun replaceModeTakesThePageAgainInPlace() {
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val bytes = jpeg()
    val ids =
      List(3) {
        (runBlocking { repo.addCapturedPage(sessionId) { file -> file.writeBytes(bytes) } } as AddPageResult.Added).page.id
      }
    val before = pages(sessionId)
    val vm =
      newViewModel(savedState = SavedStateHandle(mapOf("sessionId" to sessionId, ScanCaptureViewModel.KEY_REPLACE to ids[1])))
    vm.open(sessionId, ScanKind.DOCUMENT)
    assertTrue(vm.replacing)
    assertEquals(2, vm.await { it.pageCount == 3 }.replacePageNumber)
    assertFalse(vm.state.value.taskDone)

    capture(vm)

    val done = vm.await { it.taskDone }
    assertEquals("no page is added", 3, done.pageCount)
    waitUntil { pages(sessionId)[1].quadSource != null }
    val after = pages(sessionId)
    assertEquals(ids, after.map { it.id })
    assertTrue("the page has a new photo", after[1].originalName != before[1].originalName)
    assertEquals(before[0].originalName, after[0].originalName)
    assertEquals(before[2].originalName, after[2].originalName)
    assertNotNull("the new photo is checked like a capture", vm.await { it.pendingQuad != null }.pendingQuad)
  }

  @Test
  fun replacedPhotoGetsItsOwnOutlineWhileTheOldOneIsStillBeingFound() {
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val old = jpeg(60, 80)
    val pageId = (runBlocking { repo.addCapturedPage(sessionId) { it.writeBytes(old) } } as AddPageResult.Added).page.id
    // A narration job holds the queue, so the resumed draft's detection of the old photo waits.
    val release = CompletableDeferred<Unit>()
    val holder = GlobalScope.launch(Dispatchers.IO) { heavy.run(HeavyWorkQueue.PRIORITY_NARRATION) { release.await() } }
    waitUntil { !heavy.isIdle() && heavy.waitingCount() == 0 }
    val vm = newViewModel(savedState = SavedStateHandle(mapOf("sessionId" to sessionId, ScanCaptureViewModel.KEY_REPLACE to pageId)))
    vm.open(sessionId, ScanKind.DOCUMENT)
    vm.await { it.pageCount == 1 && it.detecting }

    val replacement = jpeg(100, 50)
    vm.onCaptured { it.writeBytes(replacement) }
    vm.await { it.taskDone }
    release.complete(Unit)
    runBlocking { holder.join() }

    val pending = vm.await { it.pendingQuad != null && !it.detecting }.pendingQuad!!
    val stored = pages(sessionId).single()
    val quad = QuadJson.decode(stored.quadJson!!)!!
    assertEquals("the outline is the new photo's", 95f, quad.topRight.x, 0.01f)
    assertEquals(quad, pending.quad)
    assertEquals(stored.originalName, pending.image.name)
  }

  @Test
  fun checkLeftOpenDoesNotOverwriteAnOutlineSetInTheEditor() {
    engine.quality = QuadQuality.WEAK
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    capture(vm)
    val asked = vm.await { it.pendingQuad != null }
    val sessionId = asked.sessionId!!
    val pending = asked.pendingQuad!!
    // Meanwhile the user sets the corners in the page editor.
    val edited = DocumentQuad(DocumentPoint(1f, 1f), DocumentPoint(50f, 2f), DocumentPoint(55f, 70f), DocumentPoint(2f, 75f))
    runBlocking {
      repo.updatePage(pending.pageId) {
        it.copy(quadJson = QuadJson.encode(edited), quadSource = QUAD_SOURCE_USER, processedVersion = it.processedVersion + 1)
      }
    }
    val before = pages(sessionId).single()

    val moved = pending.quad.copy(topLeft = DocumentPoint(5f, 6f))
    vm.acceptQuad(pending.pageId, moved, alwaysAccept = false)

    vm.await { it.pendingQuad == null }
    Thread.sleep(200)
    val after = pages(sessionId).single()
    assertEquals("the editor's outline stays", edited, QuadJson.decode(after.quadJson!!))
    assertEquals(before.processedVersion, after.processedVersion)
  }

  @Test
  fun fullDraftStillLetsAPageBeTakenAgain() {
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Full").id }
    runBlocking {
      repeat(ScanRepository.MAX_PAGES) { index ->
        db.scanPageDao().insert(
          ScanPageEntity(
            id = "p$index",
            sessionId = sessionId,
            position = index,
            originalName = "orig_p$index.jpg",
            quadJson = "{}",
            quadSource = QUAD_SOURCE_USER,
            rotation = 0,
            colorMode = "GRAY",
            filterJson = "{}",
            processedName = null,
            processedVersion = 0,
            recognitionName = null,
            recognitionStatus = "NONE",
            reviewState = "NOT_REVIEWED",
            pdfMode = null,
          ),
        )
      }
    }
    val adding = newViewModel()
    adding.resume(sessionId)
    assertTrue("a full draft takes no new page", adding.await { it.pageCount == ScanRepository.MAX_PAGES }.full)

    val replacing = newViewModel(savedState = SavedStateHandle(mapOf("sessionId" to sessionId, ScanCaptureViewModel.KEY_REPLACE to "p7")))
    replacing.open(sessionId, ScanKind.DOCUMENT)
    val state = replacing.await { it.pageCount == ScanRepository.MAX_PAGES }
    assertFalse("taking a page again adds none", state.full)

    capture(replacing)
    replacing.await { it.taskDone }
    assertEquals(ScanRepository.MAX_PAGES, pages(sessionId).size)
    assertTrue(pages(sessionId).first { it.id == "p7" }.originalName != "orig_p7.jpg")
  }

  @Test
  fun pickReportsItsTaskDone() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    assertFalse(vm.replacing)

    vm.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))

    vm.await { it.taskDone && it.pageCount == 1 }
  }

  @Test
  fun pickProblemArrivesTogetherWithTheTaskDone() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    val seen = java.util.Collections.synchronizedList(ArrayList<CaptureUiState>())
    // The recorder itself stops at the end of the task; a second collector could see that state
    // first and cancel the recorder before the state reaches it.
    val recorder =
      GlobalScope.async(Dispatchers.Unconfined) {
        vm.state.onEach { seen += it }.first { it.taskDone && !it.busy }
      }

    vm.onPicked(listOf(PickedImage({ ByteArrayInputStream("not an image".toByteArray()) }, "image/jpeg")))

    runBlocking { withTimeout(TIMEOUT_MS) { recorder.await() } }
    // A scanner opened only for this pick returns once the task is done; the problem must be
    // known by then, so the screen can carry it back instead of closing over it.
    val first = synchronized(seen) { seen.first { it.message != null } }
    assertEquals(CaptureMessage.PICK_REJECTED, first.message)
    assertEquals(1, first.messageCount)
    assertTrue("the problem and the end of the task arrive together", first.taskDone)
  }

  @Test
  fun storedPagesAreProcessedAndShownProcessed() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    vm.onPicked(List(2) { PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg") })

    val state = vm.await { it.pageCount == 2 && it.pages.all { page -> page.processed != null && !page.processing } }
    val sessionId = state.sessionId!!
    val stored = pages(sessionId)
    assertTrue("the processed pages are stored", stored.all { it.processedName != null })
    state.pages.forEach { page -> assertTrue("${page.processed} exists", page.processed!!.isFile) }
    assertEquals("the pages button shows the processed last page", state.pages.last().processed, state.lastThumbnail)
    assertEquals(2, engine.calls.count { it.startsWith("process:") })
  }

  @Test
  fun processingWaitsForTheStartupRepair() {
    // Repair at start deletes partial files and files no row names yet; a page made while it runs
    // could lose its new file.
    val unrepaired =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan-unrepaired"),
        booksDir = tmp.newFolder("books-unrepaired"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        usableSpace = { Long.MAX_VALUE / 4 },
      )
    val vm = newViewModel(scanRepo = unrepaired)
    vm.startSession(ScanKind.DOCUMENT)

    vm.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))

    vm.await { it.pageCount == 1 && !it.busy && !it.detecting }
    Thread.sleep(300)
    waitUntil { heavy.isIdle() }
    assertEquals("no page is made before the repair ends", 0, engine.calls.count { it.startsWith("process:") })

    runBlocking { unrepaired.repairAtStartup() }

    val state = vm.await { it.pages.singleOrNull()?.processed != null }
    assertTrue(state.pages.single().processed!!.isFile)
  }

  @Test
  fun pageWaitingForItsCheckIsProcessedOnlyOnceAccepted() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    capture(vm)

    // The check is queued before the outline search ends, so once the search is over any run
    // started for the page is already on the queue; the queue empties only after it has run.
    val checking = vm.await { it.pendingQuad != null && !it.detecting }
    waitUntil { heavy.isIdle() }
    assertEquals("no page is made from an outline the user is still checking", 0, engine.calls.count { it.startsWith("process:") })
    assertTrue(vm.state.value.pages.single().processing)

    vm.acceptQuad(checking.pendingQuad!!.pageId, checking.pendingQuad!!.quad, alwaysAccept = false)

    vm.await { it.pages.singleOrNull()?.processed != null }
  }

  @Test
  fun failedProcessingShowsTheOriginalWithoutWaiting() {
    engine.failProcess = { true }
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    vm.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))

    val state = vm.await { it.pageCount == 1 && engine.calls.any { call -> call.startsWith("process:") } && !it.pages.single().processing }
    assertNull(state.pages.single().processed)
    assertEquals(state.pages.single().image, state.lastThumbnail)
    assertNull("the editor offers Retry; the scanner does not interrupt", state.message)
  }

  @Test
  fun failedProcessingIsShownAsFailed() {
    engine.failProcess = { true }
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)

    vm.onPicked(listOf(PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg")))

    val page = vm.await { it.pages.singleOrNull()?.failed == true }.pages.single()
    assertFalse(page.processing)
  }

  @Test
  fun unreadableStoredOutlineEndsAsFailedInsteadOfProcessingForever() {
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val bytes = jpeg()
    val pageId = (runBlocking { repo.addCapturedPage(sessionId) { it.writeBytes(bytes) } } as AddPageResult.Added).page.id
    runBlocking { repo.updatePage(pageId) { it.copy(quadJson = "not an outline", quadSource = QUAD_SOURCE_USER) } }
    val vm = newViewModel()

    vm.open(sessionId, ScanKind.DOCUMENT)

    val page = vm.await { it.pages.singleOrNull()?.failed == true }.pages.single()
    assertFalse(page.processing)
    assertEquals("nothing is sent to the engine", 0, engine.calls.count { it.startsWith("process:") })
  }

  @Test
  fun pageDeletedInTheEditorWithUndoOpenIsNotListedCountedOrProcessed() {
    val sessionId = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val bytes = jpeg()
    val ids = List(3) { (runBlocking { repo.addCapturedPage(sessionId) { it.writeBytes(bytes) } } as AddPageResult.Added).page.id }
    runBlocking { repo.markPendingDelete(ids[1], pending = true) }
    val vm = newViewModel()

    vm.open(sessionId, ScanKind.DOCUMENT)

    val state = vm.await { it.pageCount == 2 && it.pages.all { page -> page.processed != null } }
    assertEquals(listOf(ids[0], ids[2]), state.pages.map { it.id })
    waitUntil { heavy.isIdle() }
    assertNull("the deleted page is not made", pages(sessionId).single { it.id == ids[1] }.processedName)

    // Undo brings the page back, and it is made then.
    runBlocking { repo.markPendingDelete(ids[1], pending = false) }
    vm.await { it.pageCount == 3 && it.pages.all { page -> page.processed != null } }
  }

  @Test
  fun pageMadeByTheEditorIsNotMadeAgainByTheScanner() {
    val vm = newViewModel()
    vm.startSession(ScanKind.DOCUMENT)
    // A narration job holds the queue while the pages are stored and both screens queue their work.
    val first = CompletableDeferred<Unit>()
    val holder = GlobalScope.launch(Dispatchers.IO) { heavy.run(HeavyWorkQueue.PRIORITY_NARRATION) { first.await() } }
    waitUntil { !heavy.isIdle() }
    vm.onPicked(List(3) { PickedImage({ ByteArrayInputStream(jpeg()) }, "image/jpeg") })
    val sessionId = vm.await { it.pageCount == 3 }.sessionId!!
    // The editor opened over the scanner processes the same pages on the same queue.
    val editorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val editor = PageEditorViewModel(sessionId, repo, engine, heavy, editorScope)
    try {
      // The scanner's three outline searches and the editor's three.
      waitUntil { heavy.waitingCount() == 6 }
      // A second job runs right after the scanner's searches, so no page is made before both
      // screens have queued its run.
      val second = CompletableDeferred<Unit>()
      val gate = GlobalScope.launch(Dispatchers.IO) { heavy.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { second.await() } }
      waitUntil { heavy.waitingCount() == 7 }
      first.complete(Unit)
      // The editor's three searches, then three runs from each screen.
      waitUntil { heavy.waitingCount() == 9 && pages(sessionId).all { it.quadJson != null } }
      second.complete(Unit)
      runBlocking {
        holder.join()
        gate.join()
      }
      vm.await { it.pages.size == 3 && it.pages.all { page -> page.processed != null } }
      waitUntil { editor.pages.value.size == 3 && editor.pages.value.none { it.processing } && heavy.isIdle() }
      assertEquals("each page is made once", 3, engine.calls.count { it.startsWith("process:") })
    } finally {
      editorScope.cancel()
    }
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
  }
}
