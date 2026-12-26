package dev.davidv.translator.library.scan

import android.graphics.Bitmap
import android.graphics.Color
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.assertTouchTargetAtLeast
import dev.davidv.translator.library.scan.editor.PageEditorScreen
import dev.davidv.translator.library.scan.editor.PageEditorViewModel
import dev.davidv.translator.library.scan.editor.PagePreviewScreen
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.QUAD_SOURCE_USER
import dev.davidv.translator.library.scan.session.QuadJson
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.io.IOException

/**
 * The page editor and the page preview on a device, with [FakeScanEngine] processing the pages of
 * a four-page draft. Page photos are synthetic: each is a white sheet of a different tint on a dark
 * desk, so the pages are told apart in screenshots.
 */
@RunWith(AndroidJUnit4::class)
class PageEditorScreenTest {
  @get:Rule
  val compose = createComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val repo = app.scanRepository
  private val engine = FakeScanEngine()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val tempFiles = mutableListOf<File>()
  private lateinit var sessionId: String
  private lateinit var ids: List<String>

  @Before
  fun setUp() {
    runBlocking {
      repo.awaitStartupRepair()
      val session = repo.createSession(ScanKind.DOCUMENT, "Editor test")
      sessionId = session.id
      ids =
        (0 until 4).map { index ->
          val photo = pagePhoto(index)
          val added = repo.addCapturedPage(session.id) { photo.copyTo(it, overwrite = true) } as AddPageResult.Added
          repo.updatePage(added.page.id) {
            it.copy(quadJson = QuadJson.encode(QUAD), quadSource = "CLASSIC", processedVersion = it.processedVersion + 1)
          }
          added.page.id
        }
    }
  }

  @After
  fun tearDown() {
    scope.cancel()
    runBlocking { repo.deleteDraft(sessionId) }
    tempFiles.forEach { it.delete() }
  }

  // ---- fixtures ----------------------------------------------------------------------------

  private fun pagePhoto(index: Int): File {
    val bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.DKGRAY)
    val sheet = Color.rgb(255, 255 - index * 30, 255 - index * 50)
    for (y in 80 until 720) for (x in 60 until 540) bitmap.setPixel(x, y, sheet)
    return File(context.cacheDir, "editor-page-$index.jpg").apply {
      outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }.also { tempFiles += it }
  }

  private fun order(): List<String> = runBlocking { repo.pages(sessionId) }.map { it.id }

  private fun newViewModel() = PageEditorViewModel(sessionId, repo, engine, HeavyWorkQueue(Dispatchers.IO), scope)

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

  @Composable
  private fun Editor(
    viewModel: PageEditorViewModel,
    onPreview: (String) -> Unit = {},
    notice: String? = null,
    onNoticeShown: () -> Unit = {},
  ) {
    PageEditorScreen(
      viewModel = viewModel,
      onAddCapture = {},
      onAddGallery = {},
      onExport = null,
      onRecapture = {},
      onPreview = onPreview,
      onBack = {},
      notice = notice,
      onNoticeShown = onNoticeShown,
    )
  }

  private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

  private fun showEditor(size: DpSize = PHONE): PageEditorViewModel {
    val viewModel = newViewModel()
    compose.setContent { MaterialTheme { Sized(size) { Editor(viewModel) } } }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 && viewModel.pages.value.none { it.processing } }
    compose.waitForIdle()
    return viewModel
  }

  private fun waitUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) fail("condition not met within $TIMEOUT_MS ms")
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
  fun exportingSessionShowsTheBannerAndLocksPageActions() {
    val viewModel = newViewModel()
    var progressShown = false
    compose.setContent {
      MaterialTheme {
        Sized(PHONE) {
          PageEditorScreen(
            viewModel = viewModel,
            onAddCapture = {},
            onAddGallery = {},
            onExport = { progressShown = true },
            onRecapture = {},
            onPreview = {},
            onBack = {},
          )
        }
      }
    }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 && viewModel.pages.value.none { it.processing } }
    compose.onNodeWithTag("editor-rotate").assertIsEnabled()

    runBlocking { repo.setState(sessionId, ScanState.EXPORTING) }

    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("editor-exporting").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText(context.getString(R.string.scan_editor_exporting)).assertIsDisplayed()
    compose.onNodeWithTag("editor-rotate").assertIsNotEnabled()
    compose.onNodeWithTag("editor-delete").assertIsNotEnabled()
    compose.onNodeWithTag("editor-add-gallery").assertIsNotEnabled()
    compose.onNodeWithTag("editor-show-progress").assertHeightIsAtLeast(48.dp).performClick()
    assertTrue(progressShown)

    runBlocking { repo.setState(sessionId, ScanState.DRAFT) }
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("editor-exporting").fetchSemanticsNodes().isEmpty() }
    compose.onNodeWithTag("editor-rotate").assertIsEnabled()
  }

  @Test
  fun undoBarIsWithdrawnWhileThePagesAreExported() {
    val viewModel = newViewModel()
    compose.setContent {
      MaterialTheme {
        Sized(PHONE) {
          PageEditorScreen(
            viewModel = viewModel,
            onAddCapture = {},
            onAddGallery = {},
            onExport = {},
            onRecapture = {},
            onPreview = {},
            onBack = {},
          )
        }
      }
    }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 }
    val deleted = viewModel.pages.value.first().id
    compose.onNodeWithTag("editor-delete").performClick()
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(context.getString(R.string.scan_undo)).fetchSemanticsNodes().isNotEmpty() }
    waitUntil { runBlocking { repo.pages(sessionId) }.first { it.id == deleted }.pendingDeleteAt != null }

    runBlocking { repo.setState(sessionId, ScanState.EXPORTING) }

    // The PDF being written leaves the page out, so the screen no longer offers to bring it back.
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(context.getString(R.string.scan_undo)).fetchSemanticsNodes().isEmpty() }
    // Still marked, or already deleted once the undo window ended; never brought back.
    assertTrue(runBlocking { repo.pages(sessionId) }.firstOrNull { it.id == deleted }.let { it == null || it.pendingDeleteAt != null })
  }

  @Test
  fun dragReorder() {
    // A short window makes the grid scrollable, so the drag has to win over the grid's scrolling.
    showEditor(DpSize(400.dp, 560.dp))
    val first = ids[0]
    // Page 4 starts the second row; the finger moves down onto its visible top part.
    val fourth = compose.onNodeWithTag("editor-page-3").fetchSemanticsNode().boundsInRoot
    val target = Offset(fourth.center.x, fourth.top + 40f)
    val start = compose.onNodeWithTag("editor-page-0").fetchSemanticsNode().boundsInRoot.center

    val grid = compose.onNodeWithTag("editor-grid").fetchSemanticsNode().boundsInRoot.topLeft
    compose.onNodeWithTag("editor-grid").performTouchInput {
      val from = start - grid
      val to = target - grid
      down(from)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
      val steps = 20
      for (step in 1..steps) {
        moveTo(from + (to - from) * (step / steps.toFloat()))
        advanceEventTime(16)
      }
      up()
    }

    waitUntil { order().indexOf(first) == 3 }
    assertEquals(listOf(ids[1], ids[2], ids[3], ids[0]), order())
  }

  @Test
  fun talkBackCustomActionsReorder() {
    showEditor()
    val front = context.getString(R.string.scan_move_front)
    val end = context.getString(R.string.scan_move_end)

    val actions = compose.onNodeWithTag("editor-page-3").fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(listOf(front, end), actions.map { it.label })
    compose.runOnIdle { actions.first { it.label == front }.action() }
    waitUntil { order().first() == ids[3] }

    val again = compose.onNodeWithTag("editor-page-1").fetchSemanticsNode().config[SemanticsActions.CustomActions]
    compose.runOnIdle { again.first { it.label == end }.action() }
    waitUntil { order().last() == ids[0] }
    assertEquals(listOf(ids[3], ids[1], ids[2], ids[0]), order())
  }

  @Test
  fun cropOpensQuadEditorAndSaves() {
    showEditor()
    val before = runBlocking { repo.pages(sessionId) }.first()

    compose.onNodeWithTag("editor-crop").assertIsDisplayed().performClick()
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("quad-corner-0").fetchSemanticsNodes().isNotEmpty() }
    val corner = compose.onNodeWithTag("quad-corner-0").fetchSemanticsNode().boundsInRoot.center
    val canvas = compose.onNodeWithTag("editor-crop-canvas").fetchSemanticsNode().boundsInRoot.topLeft
    compose.onNodeWithTag("editor-crop-canvas").performTouchInput {
      val from = corner - canvas
      down(from)
      for (step in 1..10) {
        moveTo(from + Offset(step * 4f, step * 5f))
        advanceEventTime(16)
      }
      up()
    }
    compose.onNodeWithTag("editor-crop-save").performClick()

    waitUntil { runBlocking { repo.pages(sessionId) }.first().quadSource == QUAD_SOURCE_USER }
    val after = runBlocking { repo.pages(sessionId) }.first()
    val quad = QuadJson.decode(after.quadJson!!)!!
    assertNotEquals(QUAD.topLeft, quad.topLeft)
    assertEquals("only the dragged corner moves", QUAD.bottomRight, quad.bottomRight)
    assertEquals(before.processedVersion + 1, after.processedVersion)
    compose.onNodeWithTag("editor-crop-overlay").assertDoesNotExist()
  }

  @Test
  fun cropSavedWithoutMovingACornerConfirmsTheOutline() {
    runBlocking { repo.updatePage(ids[0]) { it.copy(quadSource = "FALLBACK", quadQuality = "BAD") } }
    val viewModel = showEditor()
    val checkCorners = context.getString(R.string.scan_check_corners)
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.first().needsCheck }
    compose.onNodeWithTag("editor-page-0").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, checkCorners))
    val before = runBlocking { repo.pages(sessionId) }.first()

    compose.onNodeWithTag("editor-crop").performClick()
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("quad-corner-0").fetchSemanticsNodes().isNotEmpty() }
    // The editor behind the full-screen crop is hidden from TalkBack.
    compose.onNodeWithTag("editor-grid").assertDoesNotExist()
    compose.onNodeWithTag("editor-crop-save").performClick()

    waitUntil { runBlocking { repo.pages(sessionId) }.first().quadSource == QUAD_SOURCE_USER }
    val after = runBlocking { repo.pages(sessionId) }.first()
    assertEquals(QUAD, QuadJson.decode(after.quadJson!!))
    assertEquals("an unchanged outline is not processed again", before.processedVersion, after.processedVersion)
    compose.waitUntil(TIMEOUT_MS) { !viewModel.pages.value.first().needsCheck }
    compose.onNodeWithTag("editor-page-0").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, checkCorners).not())
  }

  @Test
  fun deleteLeavesNoPageSelectedSoARepeatedTapDeletesNothing() {
    val viewModel = showEditor()

    compose.onNodeWithTag("editor-page-1").performClick()
    compose.onNodeWithTag("editor-delete").performClick()
    // No page is selected now, so a second tap on Delete has nothing to act on.
    compose.onNodeWithTag("editor-delete").assertIsNotEnabled()
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 3 }
    compose.onNodeWithTag("editor-select-hint").assertIsDisplayed()
    Thread.sleep(300)
    assertEquals(listOf(ids[1]), viewModel.pendingDeletes.value)
    assertEquals(listOf(ids[0], ids[2], ids[3]), viewModel.pages.value.map { it.id })
  }

  @Test
  fun longPressOnThePageNumberStartsADrag() {
    // A tall window keeps the first row away from the grid's bottom edge, where the grid would scroll.
    showEditor(DpSize(400.dp, 1000.dp))
    val first = ids[0]
    val cell = compose.onNodeWithTag("editor-page-0").fetchSemanticsNode().boundsInRoot
    val second = compose.onNodeWithTag("editor-page-1").fetchSemanticsNode().boundsInRoot
    // The number row is the last few pixels of the cell, inside the grid's content padding band.
    val start = Offset(cell.center.x, cell.bottom - 6f)
    val target = Offset(second.center.x, second.bottom - 6f)
    val grid = compose.onNodeWithTag("editor-grid").fetchSemanticsNode().boundsInRoot.topLeft
    compose.onNodeWithTag("editor-grid").performTouchInput {
      val from = start - grid
      val to = target - grid
      down(from)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
      for (step in 1..10) {
        moveTo(from + (to - from) * (step / 10f))
        advanceEventTime(16)
      }
      up()
    }
    waitUntil { order().indexOf(first) == 1 }
  }

  @Test
  fun undoBarRestoresPage() {
    val viewModel = showEditor()

    compose.onNodeWithTag("editor-page-1").performClick()
    compose.onNodeWithTag("editor-delete").performClick()
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 3 }
    compose.onNodeWithText(context.getString(R.string.scan_page_deleted)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.scan_undo)).assertIsDisplayed().performClick()

    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 }
    assertEquals(ids, viewModel.pages.value.map { it.id })
    Thread.sleep(UNDO_WINDOW_MS + 1_000)
    assertEquals("an undone delete is never committed", ids, order())
    compose.waitForIdle()
    compose.onAllNodesWithText(context.getString(R.string.scan_page_deleted)).assertCountEquals(0)
  }

  @Test
  fun previewHoldShowsOriginal() {
    val viewModel = newViewModel()
    var previewing by mutableStateOf<String?>(null)
    compose.setContent {
      MaterialTheme {
        Sized(PHONE) {
          val page = previewing
          if (page == null) Editor(viewModel, onPreview = { previewing = it }) else PagePreviewScreen(repo, sessionId, page, onBack = {})
        }
      }
    }
    compose.waitUntil(TIMEOUT_MS) { runBlocking { repo.pages(sessionId) }.all { it.processedName != null } }
    // A tap selects a page and a second tap on the selected page opens it.
    compose.onNodeWithTag("editor-page-0").performClick()
    compose.waitUntil(TIMEOUT_MS) { previewing == ids[0] }

    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("preview-processed").fetchSemanticsNodes().isNotEmpty() }
    // Both images are loaded while the processed page is shown, so holding switches at once.
    Thread.sleep(1_000)
    compose.onNodeWithTag("preview-show-original").assertHeightIsAtLeast(48.dp).performTouchInput { down(center) }
    compose.waitForIdle()
    compose.onNodeWithTag("preview-original").assertExists()
    compose.onNodeWithTag("preview-show-original").performTouchInput { up() }
    compose.waitForIdle()
    compose.onNodeWithTag("preview-processed").assertExists()
  }

  @Test
  fun layoutPhoneAndTabletBothOrientations() {
    val viewModel = newViewModel()
    var size by mutableStateOf(PHONE)
    compose.setContent { MaterialTheme { Sized(size, fontScale = 1.3f) { Editor(viewModel) } } }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 }
    for (current in listOf(PHONE, PHONE_LANDSCAPE, TABLET, TABLET_PORTRAIT)) {
      size = current
      compose.waitForIdle()
      val tags =
        listOf(
          "editor-back",
          "editor-add-capture",
          "editor-add-gallery",
          "editor-rotate",
          "editor-crop",
          "editor-mode",
          "editor-adjust",
          "editor-recapture",
          "editor-delete",
          "editor-page-0",
        )
      for (tag in tags) {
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
      compose.onNodeWithText(context.getString(R.string.scan_pages_title, 4)).assertIsDisplayed()
    }
  }

  @Test
  fun thumbnailFollowsTheNewProcessedPage() {
    val viewModel = showEditor()
    val first = { runBlocking { repo.pages(sessionId) }.first() }
    val before = first().processedName!!
    compose.onNodeWithTag("editor-thumb:$before", useUnmergedTree = true).assertExists()

    compose.onNodeWithTag("editor-rotate").performClick()

    waitUntil { first().let { it.rotation == 1 && it.processedName != null } }
    val after = first().processedName!!
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.first().let { !it.processing && it.rotation == 1 } }
    compose.waitUntil(TIMEOUT_MS) {
      compose.onAllNodesWithTag("editor-thumb:$after", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag("editor-thumb:$before", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun undoBarNeverCoversTheActions() {
    val viewModel = newViewModel()
    var size by mutableStateOf(PHONE)
    compose.setContent { MaterialTheme { Sized(size) { Editor(viewModel) } } }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 }
    // PHONE_WIDE is a 1080 x 2400 phone at 420 dpi held sideways: the actions are in the side panel.
    for (current in listOf(PHONE, PHONE_WIDE, PHONE_LANDSCAPE, TABLET)) {
      size = current
      compose.waitForIdle()
      compose.onNodeWithTag("editor-page-1").performClick()
      compose.onNodeWithTag("editor-delete").performClick()
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("editor-snackbar").fetchSemanticsNodes().isNotEmpty() }
      compose.waitForIdle()
      val bar = bounds("editor-snackbar")
      try {
        for (tag in listOf("editor-delete", "editor-recapture", "editor-rotate")) {
          val action = bounds(tag)
          assertFalse("$tag $action under the undo bar $bar", action.overlaps(bar))
        }
        if (current == PHONE) {
          assertTrue("the bar ends above the action bar", bar.bottom <= bounds("editor-action-bar").top + 0.5f)
        } else {
          val panel = bounds("editor-panel")
          assertFalse("the bar $bar stays off the side panel $panel", panel.overlaps(bar))
        }
      } catch (e: AssertionError) {
        throw AssertionError("at $current: ${e.message}", e)
      }
      compose.onNodeWithText(context.getString(R.string.scan_undo)).performClick()
      compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 && viewModel.pendingDeletes.value.isEmpty() }
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("editor-snackbar").fetchSemanticsNodes().isEmpty() }
    }
    assertEquals("every delete was undone", ids, order())
  }

  @Test
  fun movedCropCornersSurviveARecreatedScreen() {
    val viewModel = newViewModel()
    val restore = StateRestorationTester(compose)
    restore.setContent { MaterialTheme { Sized(PHONE) { Editor(viewModel) } } }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 && viewModel.pages.value.none { it.processing } }

    compose.onNodeWithTag("editor-crop").performClick()
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("quad-corner-0").fetchSemanticsNodes().isNotEmpty() }
    val corner = bounds("quad-corner-0").center
    val canvas = bounds("editor-crop-canvas").topLeft
    compose.onNodeWithTag("editor-crop-canvas").performTouchInput {
      val from = corner - canvas
      down(from)
      for (step in 1..10) {
        moveTo(from + Offset(step * 4f, step * 5f))
        advanceEventTime(16)
      }
      up()
    }
    compose.waitForIdle()
    val moved = bounds("quad-corner-0").center

    restore.emulateSavedInstanceStateRestore()
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithTag("quad-corner-0").fetchSemanticsNodes().isNotEmpty() }
    compose.waitForIdle()
    val restored = bounds("quad-corner-0").center
    assertEquals("the moved corner comes back where it was", moved.x, restored.x, 1f)
    assertEquals(moved.y, restored.y, 1f)
    compose.onNodeWithTag("editor-crop-save").performClick()

    waitUntil { runBlocking { repo.pages(sessionId) }.first().quadSource == QUAD_SOURCE_USER }
    val saved = QuadJson.decode(runBlocking { repo.pages(sessionId) }.first().quadJson!!)!!
    assertNotEquals("the moved corner is saved", QUAD.topLeft, saved.topLeft)
  }

  @Test
  fun noticeFromTheScannerIsShownUntilDismissed() {
    val viewModel = newViewModel()
    var notice by mutableStateOf<String?>(null)
    var shown = 0
    compose.setContent {
      MaterialTheme {
        Sized(PHONE) {
          Editor(viewModel, notice = notice, onNoticeShown = {
            shown++
            notice = null
          })
        }
      }
    }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 }

    val text = context.resources.getQuantityString(R.plurals.scan_pick_too_large, 1, 1)
    notice = text
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    // Taking the notice up does not close the bar that shows it.
    Thread.sleep(1_500)
    compose.onNodeWithText(text).assertIsDisplayed()
    assertEquals(1, shown)
  }

  @Test
  fun pageNamedByTheScannerIsSelectedWhenTheEditorOpens() {
    val viewModel = newViewModel()
    var focus by mutableStateOf<String?>(ids[3])
    compose.setContent {
      MaterialTheme {
        Sized(PHONE) { PageEditorScreen(viewModel, {}, {}, null, {}, {}, {}, focusPageId = focus, onFocusShown = { focus = null }) }
      }
    }
    compose.waitUntil(TIMEOUT_MS) { focus == null }
    compose.onNodeWithTag("editor-page-3").assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    compose.onNodeWithTag("editor-page-0").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
  }

  @Test
  fun undoBarShowsAtOnceAfterManyFailedPagesOnAFullDisk() {
    // Thirty pages in all, each failing for lack of space, as on a device whose storage the pick filled.
    runBlocking {
      repeat(26) { index ->
        val photo = pagePhoto(index % 4)
        val added = repo.addCapturedPage(sessionId) { photo.copyTo(it, overwrite = true) } as AddPageResult.Added
        repo.updatePage(added.page.id) {
          it.copy(quadJson = QuadJson.encode(QUAD), quadSource = "CLASSIC", processedVersion = it.processedVersion + 1)
        }
      }
    }
    engine.failProcess = { throw IOException("No space left on device") }
    val viewModel = newViewModel()
    compose.setContent { MaterialTheme { Sized(PHONE) { Editor(viewModel) } } }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 30 && viewModel.pages.value.all { it.failed } }
    val noSpace = context.getString(R.string.scan_no_space)
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(noSpace).fetchSemanticsNodes().isNotEmpty() }
    assertEquals("one bar tells of the full disk", 1, compose.onAllNodesWithText(noSpace).fetchSemanticsNodes().size)

    compose.onNodeWithTag("editor-page-1").performClick()
    compose.onNodeWithTag("editor-delete").performClick()

    val deleted = context.getString(R.string.scan_page_deleted)
    compose.waitUntil(UNDO_SHOWS_WITHIN_MS) { compose.onAllNodesWithText(deleted).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText(context.getString(R.string.scan_undo)).assertIsDisplayed().performClick()
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 30 && viewModel.pendingDeletes.value.isEmpty() }
    assertEquals("the undone page is kept", 30, order().size)
  }

  @Test
  fun noticeFromTheScannerComesBackAfterTheUndoBar() {
    val viewModel = newViewModel()
    var notice by mutableStateOf<String?>(null)
    compose.setContent {
      MaterialTheme { Sized(PHONE) { Editor(viewModel, notice = notice, onNoticeShown = { notice = null }) } }
    }
    compose.waitUntil(TIMEOUT_MS) { viewModel.pages.value.size == 4 }
    val text = context.getString(R.string.scan_pick_rejected, 1)
    notice = text
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    compose.onNodeWithTag("editor-page-1").performClick()
    compose.onNodeWithTag("editor-delete").performClick()
    compose.waitUntil(UNDO_SHOWS_WITHIN_MS) {
      compose.onAllNodesWithText(context.getString(R.string.scan_page_deleted)).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithText(context.getString(R.string.scan_undo)).performClick()

    // The undo bar took the notice's place; once it closes, the notice is shown again.
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(count: Int) {
    assertEquals(count, fetchSemanticsNodes().size)
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
    const val UNDO_WINDOW_MS = PageEditorViewModel.UNDO_WINDOW_MS.toLong()
    const val UNDO_SHOWS_WITHIN_MS = 1_000L
    val PHONE = DpSize(400.dp, 800.dp)
    val PHONE_LANDSCAPE = DpSize(800.dp, 400.dp)
    val PHONE_WIDE = DpSize(914.dp, 411.dp)
    val TABLET = DpSize(1006.dp, 600.dp)
    val TABLET_PORTRAIT = DpSize(600.dp, 1006.dp)
    val QUAD = DocumentQuad(DocumentPoint(60f, 80f), DocumentPoint(540f, 80f), DocumentPoint(540f, 720f), DocumentPoint(60f, 720f))
  }
}
