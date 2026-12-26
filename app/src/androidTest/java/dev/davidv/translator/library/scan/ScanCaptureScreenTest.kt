package dev.davidv.translator.library.scan

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.assertTouchTargetAtLeast
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.narration.NarrationBooks
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import dev.davidv.translator.library.scan.capture.CameraGate
import dev.davidv.translator.library.scan.capture.ScanCaptureScreen
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.capture.ScanDraftsScreen
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.storage.TempFileJanitor
import dev.davidv.translator.ui.components.CameraPermissionGateContent
import dev.davidv.translator.ui.components.CameraPermissionUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.translator_align.QuadQuality
import java.io.File

/**
 * The scanner screens on a device with [FakeScanEngine] in place of the native engine. Gallery
 * picks come from a stand-in activity-result registry that answers the photo picker with
 * synthetic page photos. The camera permission is granted in [setUp]; the denied state is shown
 * through the gate's stateless body, because revoking a permission kills the test process.
 */
@RunWith(AndroidJUnit4::class)
class ScanCaptureScreenTest {
  @get:Rule
  val compose = createComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val engine = FakeScanEngine()
  private val tempFiles = mutableListOf<File>()
  private val books = mutableListOf<String>()
  private lateinit var draftsBefore: Set<String>
  private var remote: NarrationRemote? = null

  @Before
  fun setUp() {
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
    app.scanEngineOverride = engine
    runBlocking { app.scanRepository.awaitStartupRepair() }
    draftsBefore = drafts().toSet()
  }

  @After
  fun tearDown() {
    app.scanEngineOverride = null
    remote?.let { r ->
      app.narration.stop()
      instrumentation.runOnMainSync { r.release() }
      app.narrationSynthOverride = null
      app.narrationSinkOverride = null
      app.narrationHasVoiceOverride = null
    }
    runBlocking {
      (drafts() - draftsBefore).forEach { app.scanRepository.finishSession(it, bookId = "unused", keepOriginals = false) }
      books.forEach { app.library.delete(it) }
    }
    tempFiles.forEach { it.delete() }
  }

  // ---- fixtures ----------------------------------------------------------------------------

  private fun drafts(): List<String> =
    runBlocking { app.scanRepository.observeDrafts().first().filter { it.state == ScanState.DRAFT.name }.map { it.id } }

  private fun newDrafts(): List<String> = drafts() - draftsBefore

  private fun pageCount(sessionId: String): Int = runBlocking { app.scanRepository.pages(sessionId).size }

  /** A light page photo on a dark desk, written as JPEG. */
  private fun pagePhoto(name: String): File {
    val bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.DKGRAY)
    for (y in 80 until 720) for (x in 60 until 540) bitmap.setPixel(x, y, Color.WHITE)
    return File(context.cacheDir, name).apply {
      outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }.also { tempFiles += it }
  }

  /** Answers the photo picker with [uris]; any other launch gets no result. */
  private class PickerRegistry(
    private val uris: List<Uri>,
  ) : ActivityResultRegistry() {
    var launches = 0

    override fun <I, O> onLaunch(
      requestCode: Int,
      contract: ActivityResultContract<I, O>,
      input: I,
      options: ActivityOptionsCompat?,
    ) {
      launches++
      if (contract is ActivityResultContracts.PickMultipleVisualMedia) {
        dispatchResult(
          requestCode,
          uris,
        )
      } else {
        dispatchResult(requestCode, null)
      }
    }
  }

  private fun registryOwner(registry: ActivityResultRegistry) =
    object : ActivityResultRegistryOwner {
      override val activityResultRegistry = registry
    }

  /** Lays [content] out at [size] dp and [fontScale], scaling the density to fit the screen. */
  @Composable
  private fun Sized(
    size: DpSize,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
  ) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
      val scale = minOf(constraints.maxWidth / size.width.value, constraints.maxHeight / size.height.value)
      CompositionLocalProvider(LocalDensity provides Density(scale, fontScale)) {
        Box(Modifier.size(size)) { content() }
      }
    }
  }

  private val grantedGate: CameraGate = { modifier, _, content -> Box(modifier) { content() } }

  @Composable
  private fun Scanner(
    sessionId: String? = null,
    gate: CameraGate = grantedGate,
  ) {
    ScanCaptureScreen(
      sessionId = sessionId,
      onOpenEditor = null,
      onBack = {},
      initialKind = ScanKind.DOCUMENT,
      viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
      cameraGate = gate,
    )
  }

  private fun waitUntil(
    timeoutMs: Long = TIMEOUT_MS,
    condition: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) fail("condition not met within $timeoutMs ms")
      Thread.sleep(50)
    }
  }

  private val labelled =
    SemanticsMatcher("has a label") { node ->
      val config = node.config
      !config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty() ||
        !config.getOrNull(SemanticsProperties.Text).isNullOrEmpty()
    }

  // ---- tests -------------------------------------------------------------------------------

  @Test
  fun galleryPickAddsPages() {
    val uris = (1..3).map { Uri.fromFile(pagePhoto("pick-$it.jpg")) }
    val registry = PickerRegistry(uris)
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
        MaterialTheme { Sized(PHONE) { Scanner() } }
      }
    }

    compose.onNodeWithTag("scan-gallery").assertIsDisplayed().performClick()

    waitUntil { newDrafts().size == 1 && pageCount(newDrafts().single()) == 3 }
    assertEquals(1, registry.launches)
    compose.waitUntil(TIMEOUT_MS) {
      compose.onAllNodesWithContentDescription(context.getString(R.string.scan_open_pages, 3)).fetchSemanticsNodes().isNotEmpty()
    }
    val sessionId = newDrafts().single()
    // Outlines are stored after detection returns, one page at a time.
    waitUntil { runBlocking { app.scanRepository.pages(sessionId) }.all { it.quadSource != null } }
    assertEquals(3, engine.calls.count { it.startsWith("detect:") })
    val pages = runBlocking { app.scanRepository.pages(sessionId) }
    assertTrue(pages.all { it.quadSource == "CLASSIC" && it.quadJson != null })
    // Good outlines of picked pages need no confirmation.
    compose.waitForIdle()
    compose.onNodeWithTag("scan-quad-sheet").assertDoesNotExist()
  }

  @Test
  fun narrationBlockedWhileOpenAndNotResumedAfter() {
    app.narrationHost()
    val session = app.narration
    session.stop()
    app.narrationSynthOverride = FakeNarrationSynth(SAMPLE_RATE, framesFor = { _, speed -> (4.0 * SAMPLE_RATE / speed).toInt() })
    app.narrationSinkOverride = AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate * 2, PollSteppedClock(50L)) }
    app.narrationHasVoiceOverride = { true }
    val narrationRemote = NarrationRemote(context).also { remote = it }
    val book = NarrationBooks.import(context, app, tempFiles).also { books += it }
    var scannerOpen by mutableStateOf(false)
    compose.setContent {
      MaterialTheme {
        if (scannerOpen) Sized(PHONE) { Scanner() } else Box(Modifier.fillMaxSize())
      }
    }
    assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { narrationRemote.start(book, NarrationStart(0, null)) })
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PLAYING }

    scannerOpen = true
    compose.waitForIdle()
    waitUntil { session.state.value.snapshot.status == NarrationStatus.PAUSED }

    scannerOpen = false
    compose.waitForIdle()
    Thread.sleep(STAYS_PAUSED_MS)
    assertEquals("narration does not start again by itself", NarrationStatus.PAUSED, session.state.value.snapshot.status)
  }

  @Test
  fun draftsListedAndResumable() {
    val sessionId =
      runBlocking {
        val created = app.scanRepository.createSession(ScanKind.HANDWRITING, "Mektup taslağı")
        val photo = pagePhoto("draft-page.jpg")
        val added = app.scanRepository.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) }
        assertTrue(added is AddPageResult.Added)
        created.id
      }
    var resumed by mutableStateOf<String?>(null)
    var newKind: ScanKind? = null
    compose.setContent {
      MaterialTheme {
        Sized(PHONE) {
          val id = resumed
          if (id == null) {
            ScanDraftsScreen(onResume = { resumed = it }, onNew = { newKind = it })
          } else {
            Scanner(sessionId = id)
          }
        }
      }
    }

    compose.onNodeWithText(context.getString(R.string.scan_drafts), useUnmergedTree = true).assertExists()
    compose.onNodeWithTag("scan-new-handwriting").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(ScanKind.HANDWRITING, newKind)
    compose
      .onNodeWithTag("scan-draft-$sessionId")
      .performScrollTo()
      .assertIsDisplayed()
      .assertHeightIsAtLeast(48.dp)
      .assert(hasContentDescriptionOrText("Mektup taslağı"))
      .performClick()

    assertEquals(sessionId, resumed)
    compose.waitUntil(TIMEOUT_MS) {
      compose.onAllNodesWithContentDescription(context.getString(R.string.scan_open_pages, 1)).fetchSemanticsNodes().isNotEmpty()
    }
    // A resumed session keeps its kind and cannot be switched.
    compose.onNodeWithTag("scan-kind-label").assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.scan_kind_handwriting)).assertIsDisplayed()
  }

  @Test
  fun lastPageAndWholeDraftCanBeDeleted() {
    val sessionId =
      runBlocking {
        val created = app.scanRepository.createSession(ScanKind.DOCUMENT, "Silinecek taslak")
        repeat(2) { index ->
          val photo = pagePhoto("delete-$index.jpg")
          assertTrue(app.scanRepository.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) } is AddPageResult.Added)
        }
        created.id
      }
    val firstPage = runBlocking { app.scanRepository.pages(sessionId) }.first().id
    var scanning by mutableStateOf(true)
    compose.setContent {
      MaterialTheme {
        Sized(PHONE) {
          if (scanning) Scanner(sessionId = sessionId) else ScanDraftsScreen(onResume = {}, onNew = {})
        }
      }
    }
    compose.waitUntil(TIMEOUT_MS) {
      compose.onAllNodesWithContentDescription(context.getString(R.string.scan_open_pages, 2)).fetchSemanticsNodes().isNotEmpty()
    }

    // A bad shot is dropped from the scanner's menu, after a confirmation.
    compose.onNodeWithTag("scan-menu").assertWidthIsAtLeast(48.dp).performClick()
    compose.onNodeWithTag("scan-menu-delete-last").assertHeightIsAtLeast(48.dp).performClick()
    compose.onNodeWithTag("scan-delete-last-confirm").assertHeightIsAtLeast(48.dp).performClick()
    waitUntil { pageCount(sessionId) == 1 }
    assertEquals(firstPage, runBlocking { app.scanRepository.pages(sessionId) }.single().id)

    // The whole draft is deleted from the list of unfinished scans.
    scanning = false
    compose
      .onNodeWithTag("scan-draft-delete-$sessionId")
      .performScrollTo()
      .assertWidthIsAtLeast(48.dp)
      .assert(hasContentDescriptionOrText(context.getString(R.string.scan_draft_delete)))
      .performClick()
    compose.onNodeWithText(context.getString(R.string.scan_draft_delete_confirm, "Silinecek taslak")).assertIsDisplayed()
    compose.onNodeWithTag("scan-draft-delete-confirm").performClick()
    // The row goes first and the folder right after it, so the folder is waited for on its own.
    waitUntil { runBlocking { app.scanRepository.session(sessionId) } == null }
    waitUntil { !app.scanRepository.files.sessionDir(sessionId).exists() }
  }

  @Test
  fun draftDeleteThatCannotBeWrittenIsReportedAndSurvivesRotation() {
    val db = OkumaHaneDatabase.inMemory(context)
    val root = File(context.cacheDir, "scan-delete-failure").also { tempFiles += it }
    val repo =
      ScanRepository(
        db = db,
        scanRoot = File(root, "scan"),
        booksDir = File(root, "books"),
        stripper = MetadataStripper(TempFileJanitor(File(root, "tmp"))),
      )
    try {
      val sessionId =
        runBlocking {
          val created = repo.createSession(ScanKind.DOCUMENT, "Kilitli taslak")
          val photo = pagePhoto("locked-page.jpg")
          assertTrue(repo.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) } is AddPageResult.Added)
          created.id
        }
      // Every delete of a scan fails, as it does when the database cannot be written.
      db.openHelper.writableDatabase.execSQL(
        "CREATE TRIGGER fail_delete BEFORE DELETE ON scan_sessions BEGIN SELECT RAISE(ABORT, 'test failure'); END",
      )
      val restoration = StateRestorationTester(compose)
      restoration.setContent { MaterialTheme { Sized(PHONE) { ScanDraftsScreen(onResume = {}, onNew = {}, repo = repo) } } }

      compose.onNodeWithTag("scan-draft-delete-$sessionId").performScrollTo().performClick()
      val question = context.getString(R.string.scan_draft_delete_confirm, "Kilitli taslak")
      compose.onNodeWithText(question).assertIsDisplayed()
      // The open question stays through a rotation.
      restoration.emulateSavedInstanceStateRestore()
      compose.onNodeWithText(question).assertIsDisplayed()

      compose.onNodeWithTag("scan-draft-delete-confirm").performClick()

      compose.waitUntil(TIMEOUT_MS) {
        compose.onAllNodesWithText(context.getString(R.string.scan_write_failed)).fetchSemanticsNodes().isNotEmpty()
      }
      compose.onNodeWithTag("scan-draft-$sessionId").assertExists()
      assertTrue(runBlocking { repo.session(sessionId) } != null)
    } finally {
      db.close()
      root.deleteRecursively()
    }
  }

  @Test
  fun hardPagesCanBeLeftForLater() {
    engine.quality = QuadQuality.BAD
    val uris = (1..3).map { Uri.fromFile(pagePhoto("hard-$it.jpg")) }
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(PickerRegistry(uris))) {
        MaterialTheme { Sized(PHONE) { Scanner() } }
      }
    }

    compose.onNodeWithTag("scan-gallery").performClick()
    val fixLater = context.resources.getQuantityString(R.plurals.scan_quad_fix_later, 3, 3)
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(fixLater).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag("scan-quad-fix-later").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()

    compose.waitForIdle()
    compose.onNodeWithTag("scan-quad-sheet").assertDoesNotExist()
    val sessionId = newDrafts().single()
    assertTrue(runBlocking { app.scanRepository.pages(sessionId) }.all { it.quadSource != null })
  }

  @Test
  fun controlsAre48dpAndLabelledAtFontScale2() {
    var size by mutableStateOf(PHONE)
    compose.setContent {
      MaterialTheme { Sized(size, fontScale = 2f) { Scanner() } }
    }
    for (current in listOf(PHONE, TABLET)) {
      size = current
      compose.waitForIdle()
      for (tag in listOf("scan-back", "scan-shutter", "scan-gallery", "scan-pages", "scan-kind-document", "scan-kind-handwriting")) {
        try {
          compose
            .onNodeWithTag(tag)
            .assertIsDisplayed()
            .assertTouchTargetAtLeast(48.dp)
            .assert(labelled)
        } catch (e: AssertionError) {
          throw AssertionError("$tag at $current: ${e.message}", e)
        }
      }
    }
  }

  @Test
  fun permissionDeniedStillOffersGallery() {
    val rationale = context.getString(R.string.scan_camera_permission_rationale)
    val registry = PickerRegistry(listOf(Uri.fromFile(pagePhoto("denied-pick.jpg"))))
    val denied: CameraGate = { modifier, onGallery, content ->
      CameraPermissionGateContent(CameraPermissionUi.SETTINGS_ONLY, rationale, onAllow = {
      }, onOpenSettings = {}, onGallery = onGallery, modifier = modifier, content = content)
    }
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
        MaterialTheme { Sized(PHONE) { Scanner(gate = denied) } }
      }
    }

    compose.onNodeWithText(rationale).assertIsDisplayed()
    compose.onNodeWithTag("scan-preview").assertDoesNotExist()
    compose.onNodeWithTag("scan-shutter").assertIsDisplayed().assertIsNotEnabled()
    compose.onNodeWithTag("scan-gallery").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()

    waitUntil { newDrafts().size == 1 && pageCount(newDrafts().single()) == 1 }

    // The permission panel's own gallery button opens the same picker.
    compose
      .onNodeWithText(context.getString(R.string.scan_pick_from_gallery))
      .assertIsDisplayed()
      .assertHeightIsAtLeast(48.dp)
      .performClick()
    waitUntil { pageCount(newDrafts().single()) == 2 }
  }

  private fun hasContentDescriptionOrText(value: String) =
    SemanticsMatcher("mentions $value") { node ->
      val config = node.config
      config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { value in it } ||
        config.getOrNull(SemanticsProperties.Text).orEmpty().any { value in it.text }
    }

  @Test
  fun galleryOpenedFromThePageEditorAddsPagesAndReturns() {
    val sessionId =
      runBlocking {
        val created = app.scanRepository.createSession(ScanKind.DOCUMENT, "Taslak")
        val photo = pagePhoto("editor-draft-page.jpg")
        app.scanRepository.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) }
        created.id
      }
    val registry = PickerRegistry((1..2).map { Uri.fromFile(pagePhoto("editor-pick-$it.jpg")) })
    var backs = 0
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
        MaterialTheme {
          Sized(PHONE) {
            ScanCaptureScreen(
              sessionId = sessionId,
              onOpenEditor = null,
              onBack = { backs++ },
              initialKind = ScanKind.DOCUMENT,
              viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
              cameraGate = grantedGate,
              autoPick = true,
            )
          }
        }
      }
    }

    waitUntil { pageCount(sessionId) == 3 }
    compose.waitUntil(TIMEOUT_MS) { backs > 0 }
    compose.waitForIdle()
    assertEquals("the gallery opens once by itself", 1, registry.launches)
    assertEquals("the scanner returns once", 1, backs)
    runBlocking { app.scanRepository.deleteDraft(sessionId) }
  }

  @Test
  fun alwaysAcceptInATaskScannerOffersUndoBeforeItReturns() {
    val prefs = context.getSharedPreferences("scan_capture", Context.MODE_PRIVATE)
    prefs.edit().putBoolean("always_accept_quad", false).commit()
    engine.quality = QuadQuality.WEAK
    // An empty draft: the picked page is the only one whose outline waits for a check.
    val sessionId = runBlocking { app.scanRepository.createSession(ScanKind.DOCUMENT, "Taslak").id }
    val registry = PickerRegistry(listOf(Uri.fromFile(pagePhoto("task-pick.jpg"))))
    val notices = mutableListOf<String?>()
    try {
      compose.setContent {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
          MaterialTheme {
            Sized(PHONE) {
              ScanCaptureScreen(
                sessionId = sessionId,
                onOpenEditor = null,
                onBack = {},
                initialKind = ScanKind.DOCUMENT,
                viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
                cameraGate = grantedGate,
                autoPick = true,
                onTaskDone = { notices += it },
              )
            }
          }
        }
      }

      // The picked page's Weak outline waits for a check; "Always accept" ends the last one.
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("scan-quad-always").fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithTag("scan-quad-always").performClick()

      val undo = context.getString(R.string.scan_outline_check_undo)
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(undo).fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithText(context.getString(R.string.scan_outline_check_off)).assertIsDisplayed()
      assertTrue("the scanner stays while Undo is offered", notices.isEmpty())
      compose.onNodeWithTag("scan-shutter").assertIsNotEnabled()

      compose.onNodeWithText(undo).performClick()
      compose.waitUntil(TIMEOUT_MS) { notices.isNotEmpty() }
      assertEquals("the check is on again", false, prefs.getBoolean("always_accept_quad", true))
      assertEquals("the scanner returns once", 1, notices.size)
    } finally {
      prefs.edit().putBoolean("always_accept_quad", false).commit()
      runBlocking { app.scanRepository.deleteDraft(sessionId) }
    }
  }

  @Test
  fun pickProblemIsCarriedBackInsteadOfClosedOver() {
    val sessionId =
      runBlocking {
        val created = app.scanRepository.createSession(ScanKind.DOCUMENT, "Taslak")
        val photo = pagePhoto("editor-draft-page.jpg")
        app.scanRepository.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) }
        created.id
      }
    val unreadable = File(context.cacheDir, "not-a-photo.jpg").apply { writeText("not an image") }.also { tempFiles += it }
    // Nothing is added, so no outline search keeps the scanner open: it returns at once.
    val registry = PickerRegistry(listOf(Uri.fromFile(unreadable)))
    val notices = mutableListOf<String?>()
    var backs = 0
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner(registry)) {
        MaterialTheme {
          Sized(PHONE) {
            ScanCaptureScreen(
              sessionId = sessionId,
              onOpenEditor = null,
              onBack = { backs++ },
              initialKind = ScanKind.DOCUMENT,
              viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
              cameraGate = grantedGate,
              autoPick = true,
              onTaskDone = { notices += it },
            )
          }
        }
      }
    }

    compose.waitUntil(TIMEOUT_MS) { notices.isNotEmpty() }
    compose.waitForIdle()
    assertEquals("nothing is added", 1, pageCount(sessionId))
    assertEquals(listOf(context.getString(R.string.scan_pick_rejected, 1)), notices)
    assertEquals("the return goes through the task's end only", 0, backs)
    runBlocking { app.scanRepository.deleteDraft(sessionId) }
  }

  @Test
  fun nextStepOpensTheEditorAndAPageOpensAtItself() {
    val (sessionId, ids) = draftWithPages(2)
    val opened = mutableListOf<Pair<String, String?>>()
    var size by mutableStateOf(TABLET)
    compose.setContent {
      MaterialTheme {
        Sized(size) {
          ScanCaptureScreen(
            sessionId = sessionId,
            onOpenEditor = { id, pageId -> opened += id to pageId },
            onBack = {},
            initialKind = ScanKind.DOCUMENT,
            viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
            cameraGate = grantedGate,
          )
        }
      }
    }
    val next = context.resources.getQuantityString(R.plurals.scan_next_pages, 2, 2)
    for (current in listOf(TABLET, PHONE)) {
      size = current
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(next, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
      try {
        compose
          .onNodeWithTag("scan-next")
          .assertIsDisplayed()
          .assertHeightIsAtLeast(48.dp)
          .assertWidthIsAtLeast(48.dp)
          .performClick()
      } catch (e: AssertionError) {
        throw AssertionError("at $current: ${e.message}", e)
      }
    }
    assertEquals(listOf<Pair<String, String?>>(sessionId to null, sessionId to null), opened)

    size = TABLET
    compose.waitForIdle()
    compose.onNodeWithTag("scan-page-1").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(sessionId to ids[1], opened.last())
    runBlocking { app.scanRepository.deleteDraft(sessionId) }
  }

  @Test
  fun pagesPanelShowsThePhotoWhileProcessingThenTheProcessedPage() {
    // A narration job holds the queue, so the page waits for its outline and its processing.
    val release = CompletableDeferred<Unit>()
    val holder = GlobalScope.launch(Dispatchers.IO) { app.bookText.heavyWork.run(HeavyWorkQueue.PRIORITY_NARRATION) { release.await() } }
    try {
      val (sessionId, ids) = draftWithPages(1)
      val original = runBlocking { app.scanRepository.pages(sessionId) }.single().originalName
      compose.setContent { MaterialTheme { Sized(TABLET) { Scanner(sessionId = sessionId) } } }

      compose.waitUntil(TIMEOUT_MS) {
        compose.onAllNodesWithTag("scan-thumb:$original", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
      }
      compose.onNodeWithTag("scan-page-processing", useUnmergedTree = true).assertIsDisplayed()

      release.complete(Unit)
      waitUntil { runBlocking { app.scanRepository.pages(sessionId) }.single().processedName != null }
      val processed = runBlocking { app.scanRepository.pages(sessionId) }.single().processedName!!
      compose.waitUntil(TIMEOUT_MS) {
        compose.onAllNodesWithTag("scan-thumb:$processed", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
      }
      compose.waitUntil(
        TIMEOUT_MS,
      ) { compose.onAllNodesWithTag("scan-page-processing", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
      assertEquals(ids.single(), runBlocking { app.scanRepository.pages(sessionId) }.single().id)
      runBlocking { app.scanRepository.deleteDraft(sessionId) }
    } finally {
      release.complete(Unit)
      runBlocking { holder.join() }
    }
  }

  /** A draft of [count] page photos with no outline yet, and the ids of its pages in order. */
  private fun draftWithPages(count: Int): Pair<String, List<String>> =
    runBlocking {
      val created = app.scanRepository.createSession(ScanKind.DOCUMENT, "Taslak")
      val ids =
        (0 until count).map { index ->
          val photo = pagePhoto("draft-page-$index.jpg")
          (app.scanRepository.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) } as AddPageResult.Added).page.id
        }
      created.id to ids
    }

  private companion object {
    const val TIMEOUT_MS = 20_000L
    const val SAMPLE_RATE = 22050
    const val STAYS_PAUSED_MS = 1_500L
    val PHONE = DpSize(400.dp, 800.dp)
    val TABLET = DpSize(1006.dp, 600.dp)
  }
}
