package dev.davidv.translator.library.reader

import android.os.SystemClock
import android.util.Log
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.OutlinedPdf
import dev.davidv.translator.library.OutlinedPdf.Entry
import dev.davidv.translator.library.text.BookOutlineEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The reader's contents sheet on generated PDFs imported into the app's own library, so the
 * outline is read by the real book engine through [dev.davidv.translator.library.BookTextServices].
 */
@RunWith(AndroidJUnit4::class)
class TocSheetTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val store = ViewModelStore()
  private val persistJob = SupervisorJob()
  private val persistScope = CoroutineScope(persistJob + Dispatchers.IO)
  private val books = mutableListOf<String>()
  private val tempFiles = mutableListOf<File>()

  @Before
  fun setUp() {
    ReaderPreferences(context).apply {
      nightMode = false
      fitMode = FitMode.Width
    }
  }

  @After
  fun tearDown() {
    InstrumentationRegistry.getInstrumentation().runOnMainSync { store.clear() }
    runBlocking {
      persistJob.children.forEach { it.join() }
      books.forEach { app.library.delete(it) }
    }
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun tocOpensAndJumpsToChapter() {
    val book = importBook(30, CHAPTERS)
    val vm = show(book)
    waitForToc(vm) { it is TocModel.Outline }

    openToc()
    composeRule.onNodeWithTag("toc-item-3").assertIsDisplayed().performClick()

    waitForIndicator("21 / 30")
    composeRule.waitUntil(TIMEOUT_MS) { !hasTag("reader-toc") }
    // The chapter being read is named under the book title.
    composeRule.onNodeWithTag("reader-chapter").assertTextEquals("İkinci Bölüm")
    // The jump is stored as the reading position.
    vm.flushPosition()
    composeRule.waitUntil(TIMEOUT_MS) { runBlocking { app.library.position(book)?.pageIndex } == 20 }
  }

  @Test
  fun currentChapterHighlightedAndVisible() {
    val outline = (0 until 120).map { Entry("Bölüm ${it + 1}", it * 2) }
    val book = importBook(240, outline)
    val vm = show(book, openAt = 151)
    waitForToc(vm) { it is TocModel.Outline }

    openToc()

    // Page 152 (index 151) lies in chapter 76, which starts on index 150.
    composeRule.onNodeWithTag("toc-item-75").assertIsDisplayed().assertIsSelected()
    assertEquals(listOf("toc-item-75"), selectedRows())
  }

  @Test
  fun noOutlineShowsRangesAndGoToPage() {
    val book = importBook(40, emptyList())
    val vm = show(book)
    waitForToc(vm) { it is TocModel.PageRanges }

    openToc()
    composeRule.onNodeWithText(context.getString(R.string.toc_no_outline)).assertIsDisplayed()
    composeRule.onNodeWithTag("toc-item-1").assertTextEquals(context.getString(R.string.toc_range, 11, 20))
    composeRule.onNodeWithTag("toc-item-2").performClick()
    waitForIndicator("21 / 40")

    openToc()
    composeRule.onNodeWithTag("toc-item-2").assertIsSelected()
    composeRule.onNodeWithTag("toc-go-to-page").performClick()
    composeRule.onNodeWithTag("reader-goto").performTextReplacement("33")
    composeRule.onNodeWithTag("reader-goto-confirm").performClick()
    waitForIndicator("33 / 40")
  }

  @Test
  fun sheetOpensWhileTheOutlineIsReadAndTellsAnUnreadableOne() {
    // The sheet opens at once with a progress row; the model that arrives replaces it, and page
    // ranges given because the outline could not be read do not claim the book has none.
    var model by mutableStateOf<TocModel?>(null)
    composeRule.setContent {
      MaterialTheme { TocSheet(model, pageCount = 40, currentPage = 25, onGo = {}, onDismiss = {}) }
    }
    composeRule.onNodeWithTag("toc-loading").assertIsDisplayed()

    composeRule.runOnUiThread { model = unavailableToc(40) }
    composeRule.waitUntil(TIMEOUT_MS) { hasTag("toc-item-2") }
    assertTrue(!hasTag("toc-loading"))
    composeRule.onNodeWithText(context.getString(R.string.toc_unavailable)).assertIsDisplayed()
    composeRule.onNodeWithTag("toc-item-2").assertIsSelected()

    composeRule.runOnUiThread {
      model = TocModel.Outline(listOf(TocItem("Bir", 0, 0, false), TocItem("İki", 20, 0, false)))
    }
    composeRule.waitUntil(TIMEOUT_MS) { hasTag("toc-item-1") && !hasTag("toc-item-2") }
    composeRule.onNodeWithTag("toc-item-1").assertIsDisplayed().assertIsSelected()
  }

  @Test
  fun longTitleTakesAtMostTwoLines() {
    val title = List(400) { "kelime" }.joinToString(" ")
    val model = buildToc(listOf(BookOutlineEntry(title, 0, 0), BookOutlineEntry("İki", 1, 0)), pageCount = 2)
    composeRule.setContent {
      MaterialTheme { TocSheet(model, pageCount = 2, currentPage = 0, onGo = {}, onDismiss = {}) }
    }
    composeRule.waitUntil(TIMEOUT_MS) { hasTag("toc-item-1") }
    val first = composeRule.onNodeWithTag("toc-item-0").fetchSemanticsNode().boundsInRoot.height
    val second = composeRule.onNodeWithTag("toc-item-1").fetchSemanticsNode().boundsInRoot.height
    assertTrue("row heights $first and $second", first <= second * 1.5f)
  }

  @Test
  fun hugeOutlineIsLazyAndFast() {
    // The sheet alone, so the time is the contents' own: building the model from 2 000 entries,
    // composing the list and its first frame, without a book rendering behind it.
    val entries = (0 until 2_000).map { BookOutlineEntry("Kısım ${it + 1}", it / 4, 0) }
    var open by mutableStateOf(false)
    var model: TocModel? = null
    composeRule.setContent {
      MaterialTheme {
        if (open) {
          val toc = remember { buildToc(entries, pageCount = 500).also { model = it } }
          TocSheet(toc, pageCount = 500, currentPage = 0, onGo = {}, onDismiss = { open = false })
        }
      }
    }
    composeRule.waitForIdle()

    val started = SystemClock.elapsedRealtime()
    composeRule.runOnUiThread { open = true }
    composeRule.waitUntil(TIMEOUT_MS) { hasTag("toc-item-3") }
    val elapsed = SystemClock.elapsedRealtime() - started
    Log.i(TAG, "Contents with 2 000 entries composed in $elapsed ms")
    assertTrue("Contents took $elapsed ms", elapsed <= OPEN_LIMIT_MS)
    // Page 1 holds four entries; the last of them is the current one.
    composeRule.onNodeWithTag("toc-item-3").assertIsDisplayed().assertIsSelected()

    // Only the rows on screen are composed, and the list ends at the cap.
    val composed = composeRule.onAllNodes(IS_TOC_ROW).fetchSemanticsNodes().size
    assertTrue("$composed rows composed", composed < 60)
    assertEquals(MAX_TOC_ITEMS, (model as TocModel.Outline).items.size)
    composeRule.onNodeWithTag("reader-toc").performScrollToIndex(MAX_TOC_ITEMS - 1)
    composeRule.onNodeWithTag("toc-item-${MAX_TOC_ITEMS - 1}").assertIsDisplayed()
    assertTrue(!hasTag("toc-item-$MAX_TOC_ITEMS"))
  }

  @Test
  fun fullHeightSheetStaysBelowTheStatusBar() {
    // A long contents list opens the sheet to the full height of the window; its top, with the
    // drag handle, must stay clear of the status bar at the largest font.
    val entries = (0 until 200).map { BookOutlineEntry("Uzun bir bölüm başlığı ${it + 1}", it, 0) }
    composeRule.setContent {
      ForcedSize(PHONE) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
          MaterialTheme {
            TocSheet(buildToc(entries, pageCount = 200), pageCount = 200, currentPage = 0, onGo = {}, onDismiss = {})
          }
        }
      }
    }
    composeRule.waitUntil(TIMEOUT_MS) { hasTag(TOC_SHEET_TAG) }
    composeRule.waitForIdle()
    val resources = context.resources
    val id = resources.getIdentifier("status_bar_height", "dimen", "android")
    val statusBar = if (id != 0) resources.getDimensionPixelSize(id) else 0
    val top = composeRule.onNodeWithTag(TOC_SHEET_TAG).fetchSemanticsNode().positionOnScreen.y
    assertTrue("sheet top $top under the status bar ($statusBar px)", top >= statusBar - 1)
  }

  @Test
  fun hugeOutlineFromTheBookOpensInTheReader() {
    val outline = (0 until 2_000).map { Entry("Kısım ${it + 1}", it / 4) }
    val book = importBook(500, outline)
    val vm = show(book, openAt = 300)
    waitForToc(vm) { it is TocModel.Outline }
    assertEquals(MAX_TOC_ITEMS, (vm.toc.value as TocModel.Outline).items.size)

    openToc()
    // Page 301 is past the last kept entry (page 250), so the last row is the current one.
    composeRule.onNodeWithTag("toc-item-${MAX_TOC_ITEMS - 1}").assertIsDisplayed().assertIsSelected()
    composeRule.onNodeWithTag("toc-item-${MAX_TOC_ITEMS - 1}").performClick()
    waitForIndicator("250 / 500")
  }

  @Test
  fun rowsAre48dpAtFontScale2() {
    val book = importBook(30, CHAPTERS)
    val vm = show(book, size = PHONE, fontScale = 2f)
    waitForToc(vm) { it is TocModel.Outline }

    openToc()
    val rows = composeRule.onAllNodes(IS_TOC_ROW).fetchSemanticsNodes()
    assertTrue(rows.isNotEmpty())
    for (row in rows) {
      val tag = row.config.getOrNull(SemanticsProperties.TestTag)!!
      composeRule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
    }
  }

  @Test
  fun rightToLeftChapterTitleIsShown() {
    val book = importBook(10, listOf(Entry("مقدمه", 0), Entry("فصل اول", 4)))
    val vm = show(book, openAt = 5)
    waitForToc(vm) { it is TocModel.Outline }

    composeRule.waitUntil(TIMEOUT_MS) { hasTag("reader-chapter") }
    composeRule.onNodeWithTag("reader-chapter").assertTextEquals("فصل اول")
    val items = (vm.toc.value as TocModel.Outline).items
    assertEquals(listOf(true, true), items.map { it.rtl })

    // A right-to-left row reads from the right: its page number stands left of the title.
    openToc()
    val inRow = hasAnyAncestor(hasTestTag("toc-item-1"))
    val title = composeRule.onNode(hasText("فصل اول") and inRow, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val number = composeRule.onNode(hasText("5") and inRow, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    assertTrue("number $number, title $title", number.right <= title.left)
  }

  private fun importBook(
    pages: Int,
    outline: List<Entry>,
  ): String =
    runBlocking {
      val pdf = OutlinedPdf.create(context, pages, outline).also { tempFiles += it }
      val result = app.library.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "İçindekiler")
      (result as ImportResult.Imported).bookId.also { books += it }
    }

  private fun show(
    bookId: String,
    size: DpSize = TABLET,
    fontScale: Float? = null,
    openAt: Int? = null,
  ): ReaderViewModel {
    val saved = if (openAt == null) SavedStateHandle() else SavedStateHandle(mapOf("page" to openAt, "offset" to 0f))
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ReaderViewModel(
            bookId,
            app.library,
            app.bookText.documents,
            ReaderPreferences(context),
            saved,
            persistScope,
            loadToc = { id, pages -> app.bookText.tableOfContents(id, pages) },
          ) as T
      }
    val vm = ViewModelProvider(store, factory)[bookId, ReaderViewModel::class.java]
    composeRule.setContent {
      ForcedSize(size) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
          MaterialTheme {
            ReaderScreen(vm, onBack = {}, onRemoveFromLibrary = {}, onOpenLanguageManager = {}, textViewModel = { _, _, _, _ -> null })
          }
        }
      }
    }
    return vm
  }

  private fun waitForToc(
    vm: ReaderViewModel,
    expected: (TocModel) -> Boolean,
  ) = composeRule.waitUntil(TIMEOUT_MS) { vm.toc.value?.let(expected) == true }

  /** Opens the contents from the top bar, or from its overflow menu on a narrow window. */
  private fun openToc() {
    composeRule.waitUntil(TIMEOUT_MS) { hasTag("reader-toc-button") || hasTag("reader-overflow") }
    if (!hasTag("reader-toc-button")) {
      composeRule.onNodeWithTag("reader-overflow").performClick()
      composeRule.waitUntil(TIMEOUT_MS) { hasTag("reader-toc-button") }
    }
    composeRule.onNodeWithTag("reader-toc-button").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { hasTag("reader-toc") }
  }

  private fun selectedRows(): List<String> =
    composeRule
      .onAllNodes(IS_TOC_ROW and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
      .fetchSemanticsNodes()
      .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

  private fun hasTag(tag: String): Boolean =
    composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag)).fetchSemanticsNodes().isNotEmpty()

  private fun waitForIndicator(expected: String) =
    composeRule.waitUntil(TIMEOUT_MS) {
      composeRule
        .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "reader-page-indicator"))
        .fetchSemanticsNodes()
        .firstOrNull()
        ?.config
        ?.getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text } == expected
    }

  private companion object {
    const val TAG = "TocSheetTest"
    const val TIMEOUT_MS = 15_000L
    const val OPEN_LIMIT_MS = 500L
    val TABLET = DpSize(1005.dp, 628.dp)
    val PHONE = DpSize(360.dp, 640.dp)
    val CHAPTERS =
      listOf(
        Entry("Önsöz", 0),
        Entry("Birinci Bölüm", 2),
        Entry("1.1 Giriş", 3, 1),
        Entry("İkinci Bölüm", 20),
        Entry("Sonsöz", 28),
      )
    val IS_TOC_ROW =
      SemanticsMatcher("is a contents row") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("toc-item-") == true
      }
  }
}
