package dev.davidv.translator.library.reader

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.TestPdfs
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.SharedDocuments
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * Drives the reader against a real repository, an in-memory database and generated PDFs.
 *
 * Page rendering finishes on the document's own thread, outside the Compose test clock, so tests
 * wait for the [PageRenderedKey] semantics property instead of idling.
 */
@RunWith(AndroidJUnit4::class)
class ReaderScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val preferences = ReaderPreferences(context)
  private val store = ViewModelStore()
  private val persistJob = SupervisorJob()
  private val persistScope = CoroutineScope(persistJob + Dispatchers.IO)
  private val tempFiles = mutableListOf<File>()
  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: LibraryRepository

  @Before
  fun setUp() {
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
    repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
    preferences.nightMode = false
    preferences.fitMode = FitMode.Width
  }

  @After
  fun tearDown() {
    // Every position write runs on persistScope and must finish before the database closes. The
    // store is cleared on the main thread, where the view model hands its writes to persistScope.
    InstrumentationRegistry.getInstrumentation().runOnMainSync { store.clear() }
    runBlocking { persistJob.children.forEach { it.join() } }
    db.close()
    booksDir.deleteRecursively()
    tempFiles.forEach { it.delete() }
    preferences.nightMode = false
    preferences.fitMode = FitMode.Width
  }

  @Test
  fun opensAtSavedPage() {
    val id = importBook(List(50) { TestPdfs.A4 })
    runBlocking { repo.savePosition(id, 20, 0f) }

    showReader(viewModel(id))

    waitForIndicator("21 / 50")
    composeRule.onNodeWithTag("page-20", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun firstPageVisibleWithinOneSecond() {
    val id = importBook(List(50) { TestPdfs.A4 })

    val started = SystemClock.elapsedRealtime()
    showReader(viewModel(id))
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) }
    val elapsedMs = SystemClock.elapsedRealtime() - started

    Log.i(TAG, "First page drawn after $elapsedMs ms")
    assertTrue("First page took $elapsedMs ms", elapsedMs <= FIRST_PAGE_LIMIT_MS)
  }

  @Test
  fun pageIndicatorClickActionIsLabelledGoToPage() {
    val id = importBook(List(3) { TestPdfs.A4 })
    showReader(viewModel(id))
    waitForIndicator("1 / 3")

    val action =
      composeRule
        .onNodeWithTag("reader-page-indicator")
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsActions.OnClick)
    assertEquals(context.getString(R.string.reader_go_to_page), action?.label)
  }

  @Test
  fun goToPageScrollsAndUpdatesIndicator() {
    val id = importBook(List(50) { TestPdfs.A4 })
    showReader(viewModel(id))
    waitForIndicator("1 / 50")

    composeRule.onNodeWithTag("reader-page-indicator").performClick()
    composeRule.onNodeWithTag("reader-goto").performTextReplacement("35")
    composeRule.onNodeWithTag("reader-goto-confirm").assertIsEnabled().performClick()
    waitForIndicator("35 / 50")
    composeRule.onNodeWithTag("page-34", useUnmergedTree = true).assertIsDisplayed()

    composeRule.onNodeWithTag("reader-page-indicator").performClick()
    composeRule.onNodeWithTag("reader-goto").performTextReplacement("0")
    composeRule.onNodeWithTag("reader-goto-confirm").assertIsNotEnabled()
    composeRule.onNodeWithTag("reader-goto").performTextReplacement("51")
    composeRule.onNodeWithTag("reader-goto-confirm").assertIsNotEnabled()
  }

  @Test
  fun goToPageFieldIsFocusedWhenTheDialogOpens() {
    val id = importBook(List(20) { TestPdfs.A4 })
    showReader(viewModel(id))
    waitForIndicator("1 / 20")

    composeRule.onNodeWithTag("reader-page-indicator").performClick()
    composeRule.waitUntil(5_000) {
      composeRule.onAllNodesWithTag("reader-goto").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.waitUntil(5_000) {
      composeRule.onNodeWithTag("reader-goto").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true
    }
    composeRule.onNodeWithTag("reader-goto").assertIsFocused()
  }

  @Test
  fun goToPageSubmitsFromTheKeyboard() {
    val id = importBook(List(20) { TestPdfs.A4 })
    showReader(viewModel(id))
    waitForIndicator("1 / 20")

    composeRule.onNodeWithTag("reader-page-indicator").performClick()
    composeRule.onNodeWithTag("reader-goto-confirm").assertHeightIsAtLeast(48.dp)
    composeRule.onNodeWithTag("reader-goto-cancel").assertHeightIsAtLeast(48.dp)
    composeRule.onNodeWithTag("reader-goto").performTextReplacement("12")
    composeRule.onNodeWithTag("reader-goto").performImeAction()
    waitForIndicator("12 / 20")
  }

  @Test
  fun bookmarkToggleAndJump() {
    val id = importBook(List(50) { TestPdfs.A4 })
    val vm = viewModel(id)
    showReader(vm)
    waitForIndicator("1 / 50")

    composeRule.runOnIdle { vm.requestPage(10) }
    waitForIndicator("11 / 50")
    assertEquals(ToggleableState.Off, toggleState("reader-bookmark"))
    composeRule.onNodeWithTag("reader-bookmark").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { toggleState("reader-bookmark") == ToggleableState.On }

    composeRule.runOnIdle { vm.requestPage(0) }
    waitForIndicator("1 / 50")
    composeRule.waitUntil(TIMEOUT_MS) { toggleState("reader-bookmark") == ToggleableState.Off }

    action("reader-bookmarks").performClick()
    composeRule.onNodeWithTag("reader-bookmarks-list").assertIsDisplayed()
    composeRule.onNodeWithText(context.getString(R.string.reader_bookmark_page, 11)).performClick()
    waitForIndicator("11 / 50")
  }

  @Test
  fun mixedSizeDocumentScrollsToLastPage() {
    val landscape = PdfPageSize(842f, 595f)
    val id = importBook(List(10) { listOf(TestPdfs.A4, landscape, TestPdfs.A4) }.flatten())
    val vm = viewModel(id)
    showReader(vm)
    waitForIndicator("1 / 30")

    composeRule.runOnIdle { vm.requestPage(29) }
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(29) }
    composeRule.onNodeWithTag("page-29", useUnmergedTree = true).assertIsDisplayed()

    composeRule.runOnIdle { vm.requestPage(28) }
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(28) }
    val size = composeRule.onNodeWithTag("page-28", useUnmergedTree = true).fetchSemanticsNode().size
    val expected = size.width * 595f / 842f
    assertTrue("Landscape page is ${size.width}x${size.height}", abs(size.height - expected) <= PX_TOLERANCE)
  }

  @Test
  fun rotationKeepsPage() {
    val id = importBook(List(50) { TestPdfs.A4 })
    val vm = viewModel(id)
    val restoration = StateRestorationTester(composeRule)
    restoration.setContent { MaterialTheme { PageOnlyReader(vm) } }
    waitForIndicator("1 / 50")

    composeRule.runOnIdle { vm.requestPage(30) }
    waitForIndicator("31 / 50")
    restoration.emulateSavedInstanceStateRestore()

    waitForIndicator("31 / 50")
    composeRule.onNodeWithTag("page-30", useUnmergedTree = true).assertIsDisplayed()
    composeRule.runOnIdle { assertEquals(30, vm.currentPage.value) }
  }

  @Test
  fun pinchZoomClampedAtThree() {
    val id = importBook(List(50) { TestPdfs.A4 })
    showReader(viewModel(id))
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) }
    val viewport = viewportWidth()

    composeRule.onNodeWithTag("reader-document").performTouchInput {
      pinch(
        start0 = center + Offset(-10f, 0f),
        end0 = Offset(width * 0.02f, centerY),
        start1 = center + Offset(10f, 0f),
        end1 = Offset(width * 0.98f, centerY),
      )
    }
    composeRule.waitForIdle()

    val pageWidth = firstVisiblePage().size.width
    Log.i(TAG, "Pinch: viewport $viewport px, page $pageWidth px")
    assertTrue("Page did not zoom: $pageWidth px", pageWidth > viewport * 2)
    assertTrue("Zoom exceeded 3x: $pageWidth px", pageWidth <= viewport * MAX_ZOOM + PX_TOLERANCE)
  }

  @Test
  fun doubleTapTogglesZoom() {
    val id = importBook(List(50) { TestPdfs.A4 })
    showReader(viewModel(id))
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) }
    val viewport = viewportWidth()

    composeRule.onNodeWithTag("reader-document").performTouchInput { doubleClick() }
    composeRule.waitForIdle()
    val zoomed = firstVisiblePage().size.width
    assertTrue("Double tap gave $zoomed px for viewport $viewport", abs(zoomed - viewport * 2) <= PX_TOLERANCE)

    composeRule.onNodeWithTag("reader-document").performTouchInput { doubleClick() }
    composeRule.waitForIdle()
    val restored = firstVisiblePage().size.width
    assertTrue("Second double tap gave $restored px for viewport $viewport", abs(restored - viewport) <= PX_TOLERANCE)
  }

  @Test
  fun zoomOutFromRightEdgeKeepsPageAligned() {
    val id = importBook(List(50) { TestPdfs.A4 })
    showReader(viewModel(id))
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) }
    val viewport = viewportWidth()

    composeRule.onNodeWithTag("reader-document").performTouchInput { doubleClick() }
    composeRule.waitForIdle()
    repeat(2) {
      composeRule.onNodeWithTag("reader-document").performTouchInput { swipeLeft() }
      composeRule.waitForIdle()
    }
    val scrolledLeft = pageLeftInViewport()
    assertTrue(
      "Page not scrolled to the right edge: left $scrolledLeft px, viewport $viewport",
      abs(scrolledLeft + viewport) <= PX_TOLERANCE,
    )

    composeRule.onNodeWithTag("reader-document").performTouchInput { doubleClick() }
    composeRule.waitForIdle()
    val left = pageLeftInViewport()
    assertTrue("Page shifted after zoom-out: left $left px", abs(left) <= PX_TOLERANCE)
  }

  @Test
  fun highlightOverlayDrawnInPageCoordinates() {
    val pdf = TestPdfs.uniform(context, 1).also { tempFiles += it }
    val document = runBlocking { (AndroidPdfOpener().open(pdf) as PdfOpenResult.Opened).document }
    try {
      val cache = PageBitmapCache(CACHE_BYTES)
      val highlight = PdfRect(59.5f, 84.2f, 297.5f, 168.4f)
      var widthPx by mutableIntStateOf(1190)
      composeRule.setContent {
        Box(Modifier.wrapContentSize(align = Alignment.TopStart, unbounded = true)) {
          PdfPageView(
            document = document,
            pageIndex = 0,
            size = TestPdfs.A4,
            pageWidthPx = widthPx,
            cache = cache,
            highRes = null,
            highResSizePx = null,
            highlights = listOf(highlight),
            nightMode = false,
          )
        }
      }

      assertHighlightBounds(floatArrayOf(119f, 168f, 595f, 337f))
      composeRule.runOnIdle { widthPx = 2380 }
      assertHighlightBounds(floatArrayOf(238f, 336f, 1190f, 674f))
    } finally {
      document.close()
    }
  }

  @Test
  fun nightModeToggles() {
    val id = importBook(List(5) { TestPdfs.A4 })
    showReader(viewModel(id))
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) }
    assertEquals(ToggleableState.Off, actionToggleState("reader-night"))

    action("reader-night").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { ReaderPreferences(context).nightMode }
    assertEquals(ToggleableState.On, actionToggleState("reader-night"))

    action("reader-night").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { !ReaderPreferences(context).nightMode }
    assertEquals(ToggleableState.Off, actionToggleState("reader-night"))
  }

  @Test
  fun fitPageShowsWholePageCentredAndTogglesBack() {
    val id = importBook(List(5) { TestPdfs.A4 })
    val vm = viewModel(id)
    composeRule.setContent {
      // Wider than tall on any emulator orientation, like a landscape tablet.
      val width = LocalConfiguration.current.screenWidthDp.dp
      MaterialTheme { Box(Modifier.size(width, width / 2)) { PageOnlyReader(vm) } }
    }
    // Opening the document and rendering its first page are awaited separately, so a timeout names the step.
    waitForIndicator("1 / 5")
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) }
    val document = composeRule.onNodeWithTag("reader-document").fetchSemanticsNode()
    val viewport = document.size
    val fitWidthPage = firstPage().size
    assertTrue("Fit-width page $fitWidthPage already fits viewport $viewport", fitWidthPage.height > viewport.height)

    action("reader-fit")
      .assert(isLabelled(context.getString(R.string.reader_fit_page)))
      .performClick()
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) && firstPage().size.height <= viewport.height }

    val page = firstPage()
    val left = page.positionInRoot.x - document.positionInRoot.x
    val expectedLeft = (viewport.width - page.size.width) / 2f
    assertTrue("Fit-page page is ${page.size}, viewport $viewport", page.size.height <= viewport.height)
    assertTrue("Page left $left px, centred would be $expectedLeft px", abs(left - expectedLeft) <= PX_TOLERANCE)
    assertEquals(FitMode.Page, ReaderPreferences(context).fitMode)

    action("reader-fit")
      .assert(isLabelled(context.getString(R.string.reader_fit_width)))
      .performClick()
    composeRule.waitUntil(TIMEOUT_MS) { abs(firstPage().size.width - viewport.width) <= PX_TOLERANCE }
    assertEquals(FitMode.Width, ReaderPreferences(context).fitMode)
  }

  @Test
  fun fitPageRestoresSavedPositionAndToggleKeepsPage() {
    preferences.fitMode = FitMode.Page
    val id = importBook(List(50) { TestPdfs.A4 })
    runBlocking { repo.savePosition(id, 20, 0.5f) }
    val vm = viewModel(id)

    showReader(vm)

    waitForIndicator("21 / 50")
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(20) }
    assertEquals("page-20", firstVisiblePage().config.getOrNull(SemanticsProperties.TestTag))

    action("reader-fit").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { preferences.fitMode == FitMode.Width && pageRendered(20) }
    composeRule.waitForIdle()
    assertEquals("page-20", firstVisiblePage().config.getOrNull(SemanticsProperties.TestTag))
    waitForIndicator("21 / 50")
    composeRule.runOnIdle { assertEquals(20, vm.currentPage.value) }

    action("reader-fit").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { preferences.fitMode == FitMode.Page && pageRendered(20) }
    composeRule.waitForIdle()
    assertEquals("page-20", firstVisiblePage().config.getOrNull(SemanticsProperties.TestTag))
    composeRule.runOnIdle { assertEquals(20, vm.currentPage.value) }
  }

  @Test
  fun missingFileShowsError() {
    val id = importBook(List(3) { TestPdfs.A4 })
    runBlocking { assertTrue(repo.bookFile(repo.book(id)!!).delete()) }
    var removeRequested = false

    showReader(viewModel(id), onRemove = { removeRequested = true })

    composeRule.waitUntil(TIMEOUT_MS) {
      composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "reader-error")).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithText(context.getString(R.string.error_book_file_missing)).assertIsDisplayed()
    composeRule.onNodeWithText(context.getString(R.string.error_action_remove_from_library)).assertIsDisplayed().performClick()
    // Removal asks first; cancelling keeps the book.
    composeRule.onNodeWithTag("reader-remove-dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("reader-remove-cancel").performClick()
    composeRule.runOnIdle { assertFalse(removeRequested) }
    composeRule.onNodeWithText(context.getString(R.string.error_action_remove_from_library)).performClick()
    composeRule.onNodeWithTag("reader-remove-confirm").performClick()
    composeRule.runOnIdle { assertTrue(removeRequested) }
  }

  @Test
  fun missingFileErrorCloseLeavesTheReader() {
    val id = importBook(List(3) { TestPdfs.A4 })
    runBlocking { assertTrue(repo.bookFile(repo.book(id)!!).delete()) }
    var closed = false

    showReader(viewModel(id), onBack = { closed = true })

    composeRule.waitUntil(TIMEOUT_MS) {
      composeRule.onAllNodes(
        SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "error-action-CLOSE"),
      ).fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("error-action-CLOSE").assertHeightIsAtLeast(48.dp).performClick()
    composeRule.runOnIdle { assertTrue(closed) }
  }

  @Test
  fun scrolling300PagesNoBlankBeyondBudget() {
    val id = importBook(List(300) { TestPdfs.A4 })
    showReader(viewModel(id))
    composeRule.waitUntil(TIMEOUT_MS) { pageRendered(0) }

    var worstMs = 0L
    repeat(SWIPES) { swipe ->
      composeRule.onNodeWithTag("reader-document").performTouchInput { swipeUp(durationMillis = 100) }
      composeRule.waitForIdle()
      val started = SystemClock.elapsedRealtime()
      composeRule.waitUntil(TIMEOUT_MS) { visiblePagesRendered() }
      val elapsedMs = SystemClock.elapsedRealtime() - started
      worstMs = maxOf(worstMs, elapsedMs)
      Log.i(TAG, "Swipe $swipe: visible pages drawn after $elapsedMs ms")
      assertTrue("Swipe $swipe left visible pages blank for $elapsedMs ms", elapsedMs <= BLANK_LIMIT_MS)
    }

    val runtime = Runtime.getRuntime()
    val usedBytes = runtime.totalMemory() - runtime.freeMemory()
    Log.i(TAG, "300-page scroll: worst blank $worstMs ms, heap ${usedBytes / MIB} MiB")
    assertTrue("Heap use ${usedBytes / MIB} MiB", usedBytes <= HEAP_LIMIT_BYTES)
  }

  private fun importBook(pageSizes: List<PdfPageSize>): String =
    runBlocking {
      val pdf = TestPdfs.create(context, pageSizes).also { tempFiles += it }
      val result = repo.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "Başlıksız")
      (result as ImportResult.Imported).bookId
    }

  private fun viewModel(bookId: String): ReaderViewModel {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ReaderViewModel(bookId, repo, SharedDocuments(repo::open), preferences, SavedStateHandle(), persistScope) as T
      }
    return ViewModelProvider(store, factory)[ReaderViewModel::class.java]
  }

  private fun showReader(
    vm: ReaderViewModel,
    onRemove: () -> Unit = {},
    onBack: () -> Unit = {},
  ) {
    composeRule.setContent { MaterialTheme { PageOnlyReader(vm, onRemove, onBack) } }
  }

  /**
   * The reader without the text pane, so these tests measure the page panel alone; the pane and
   * the panel layout are covered by ReaderLayoutTest.
   */
  @Composable
  private fun PageOnlyReader(
    vm: ReaderViewModel,
    onRemove: () -> Unit = {},
    onBack: () -> Unit = {},
  ) {
    ReaderScreen(vm, onBack = onBack, onRemoveFromLibrary = onRemove, onOpenLanguageManager = {}, textViewModel = { _, _, _, _ -> null })
  }

  private fun waitForIndicator(expected: String) {
    composeRule.waitUntil(TIMEOUT_MS) { indicatorText() == expected }
  }

  private fun indicatorText(): String? =
    composeRule
      .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "reader-page-indicator"))
      .fetchSemanticsNodes()
      .firstOrNull()
      ?.config
      ?.getOrNull(SemanticsProperties.Text)
      ?.joinToString("") { it.text }

  private fun hasTag(tag: String): Boolean =
    composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag)).fetchSemanticsNodes().isNotEmpty()

  /**
   * The top-bar action [tag]. On a compact top bar it is an item of the overflow menu, which is
   * opened first.
   */
  private fun action(tag: String): SemanticsNodeInteraction {
    if (!hasTag(tag) && hasTag("reader-overflow")) {
      composeRule.onNodeWithTag("reader-overflow").performClick()
      composeRule.waitUntil(TIMEOUT_MS) { hasTag(tag) }
    }
    return composeRule.onNodeWithTag(tag)
  }

  /** Toggle state of the top-bar action [tag]; an overflow menu opened to read it is closed again. */
  private fun actionToggleState(tag: String): ToggleableState? {
    val opened = !hasTag(tag)
    action(tag)
    val state = toggleState(tag)
    if (opened) {
      Espresso.pressBack()
      composeRule.waitUntil(TIMEOUT_MS) { !hasTag(tag) }
    }
    return state
  }

  /** A button labelled by its icon description or a menu item labelled by its text. */
  private fun isLabelled(label: String): SemanticsMatcher = hasContentDescription(label) or hasText(label)

  private fun toggleState(tag: String): ToggleableState? =
    composeRule
      .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag))
      .fetchSemanticsNodes()
      .firstOrNull()
      ?.config
      ?.getOrNull(SemanticsProperties.ToggleableState)

  private fun pageNodes(): List<SemanticsNode> = composeRule.onAllNodes(IS_PAGE, useUnmergedTree = true).fetchSemanticsNodes()

  /** Left edge of the first visible page relative to the viewport, including layer transforms. */
  private fun pageLeftInViewport(): Float {
    val document = composeRule.onNodeWithTag("reader-document").fetchSemanticsNode()
    return firstVisiblePage().positionInRoot.x - document.positionInRoot.x
  }

  private fun SemanticsNode.isRendered(): Boolean = config.getOrNull(PageRenderedKey) == true

  private fun SemanticsNode.isOnScreen(): Boolean = layoutInfo.isPlaced && boundsInRoot.width > 0f && boundsInRoot.height > 0f

  private fun pageRendered(index: Int): Boolean =
    pageNodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == "page-$index" && it.isRendered() }

  private fun visiblePagesRendered(): Boolean {
    val visible = pageNodes().filter { it.isOnScreen() }
    return visible.isNotEmpty() && visible.all { it.isRendered() }
  }

  private fun firstVisiblePage(): SemanticsNode = pageNodes().filter { it.isOnScreen() }.minBy { it.boundsInRoot.top }

  private fun firstPage(): SemanticsNode = composeRule.onNodeWithTag("page-0", useUnmergedTree = true).fetchSemanticsNode()

  private fun viewportWidth(): Int = composeRule.onNodeWithTag("reader-document").fetchSemanticsNode().size.width

  /** Compares highlight bounds relative to the page, in unclipped pixels, with [expected] (l, t, r, b). */
  private fun assertHighlightBounds(expected: FloatArray) {
    composeRule.waitForIdle()
    val page = composeRule.onNodeWithTag("page-0", useUnmergedTree = true).fetchSemanticsNode()
    val box = composeRule.onNodeWithTag("highlight-0-0", useUnmergedTree = true).fetchSemanticsNode()
    val left = box.positionInRoot.x - page.positionInRoot.x
    val top = box.positionInRoot.y - page.positionInRoot.y
    val actual = floatArrayOf(left, top, left + box.size.width, top + box.size.height)
    for (i in expected.indices) {
      assertTrue(
        "Highlight ${actual.toList()} differs from ${expected.toList()}",
        abs(actual[i] - expected[i]) <= PX_TOLERANCE,
      )
    }
  }

  private companion object {
    const val TAG = "ReaderScreenTest"
    const val TIMEOUT_MS = 10_000L
    const val FIRST_PAGE_LIMIT_MS = 1_000L
    const val BLANK_LIMIT_MS = 300L
    const val SWIPES = 30
    const val PX_TOLERANCE = 2f
    const val CACHE_BYTES = 32 * 1024 * 1024
    const val MIB = 1024L * 1024L
    const val HEAP_LIMIT_BYTES = 256L * MIB

    val IS_PAGE =
      SemanticsMatcher("is a reader page") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("page-") == true
      }
  }
}
