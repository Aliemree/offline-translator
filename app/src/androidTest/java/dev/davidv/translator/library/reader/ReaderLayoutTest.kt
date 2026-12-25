package dev.davidv.translator.library.reader

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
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
import dev.davidv.translator.library.BookTextServices
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.ScriptedBookEngine
import dev.davidv.translator.library.TestPdfs
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.text.NativeBookEngine
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.ViewMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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
 * The reader with its text pane, against a real repository, an in-memory database, generated
 * text PDFs and the real page text pipeline. Translation is scripted ([ScriptedBookEngine]), so
 * no translation model is needed. Window sizes are forced with [ForcedSize], so the layout does
 * not depend on the test device.
 */
@RunWith(AndroidJUnit4::class)
class ReaderLayoutTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val preferences = ReaderPreferences(context)
  private val stores = mutableListOf<ViewModelStore>()
  private val persistJob = SupervisorJob()
  private val persistScope = CoroutineScope(persistJob + Dispatchers.IO)
  private val servicesJob = SupervisorJob()
  private val servicesScope =
    CoroutineScope(servicesJob + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "Background work failed", e) })
  private val tempFiles = mutableListOf<File>()
  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: LibraryRepository
  private lateinit var engine: ScriptedBookEngine
  private lateinit var services: BookTextServices

  @Before
  fun setUp() {
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
    repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
    val app = context.applicationContext as TranslatorApplication
    engine =
      ScriptedBookEngine(
        NativeBookEngine({ app.catalogRepository.catalog.value }, { app.catalogRepository.currentIndexJson() }, { app.catalogRepository.revision }),
        pairs = setOf("en" to "tr"),
      )
    services =
      BookTextServices(
        library = repo,
        engine = engine,
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { null },
        catalogLanguages = { setOf("en", "tr") },
        scope = servicesScope,
      )
    preferences.nightMode = false
    preferences.fitMode = FitMode.Width
  }

  @After
  fun tearDown() {
    // The stores are cleared on the main thread, where the view models hand their writes to
    // persistScope, so every position write is a child of persistJob before it is joined.
    InstrumentationRegistry.getInstrumentation().runOnMainSync { stores.forEach { it.clear() } }
    // Position writes and background text work finish before the database closes.
    runBlocking {
      persistJob.children.forEach { it.join() }
      servicesJob.cancelAndJoin()
    }
    db.close()
    booksDir.deleteRecursively()
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun tabletLandscapeShowsSideBySide() {
    val id = importBook()
    show(readerViewModel(id), textViewModel(id), LANDSCAPE)
    waitForTag("reader-pane")

    rule.onNodeWithTag("reader-layout-row").assertExists()
    val original = bounds("reader-original")
    val pane = bounds("reader-pane")
    assertTrue("page $original must be left of pane $pane", original.right <= pane.left + PX_TOLERANCE)
    assertTrue("page $original and pane $pane must share the width", abs(original.width - pane.width) <= PX_TOLERANCE)
  }

  @Test
  fun portraitStacksPanes() {
    val id = importBook()
    show(readerViewModel(id), textViewModel(id), PORTRAIT)
    waitForTag("reader-pane")

    rule.onNodeWithTag("reader-layout-column").assertExists()
    val original = bounds("reader-original")
    val pane = bounds("reader-pane")
    assertTrue("page $original must be above pane $pane", original.bottom <= pane.top + PX_TOLERANCE)
    assertTrue("page $original must be taller than pane $pane", original.height > pane.height)
  }

  @Test
  fun viewModeSelectorSwitchesPanels() {
    val id = importBook()
    var text by mutableStateOf(textViewModel(id))
    val reader = readerViewModel(id)
    rule.setContent { Reader(reader, LANDSCAPE, textViewModel = { _, _, _, _ -> text }) }
    waitForTag("reader-pane")

    chooseMode(ViewMode.ORIGINAL)
    waitForNoTag("reader-pane")
    rule.onNodeWithTag("reader-original").assertIsDisplayed()

    chooseMode(ViewMode.PANE)
    waitForNoTag("reader-original")
    rule.onNodeWithTag("reader-pane").assertIsDisplayed()

    // A new view model reads the stored mode, as when the book is opened again.
    waitUntil { runBlocking { db.bookSettingsDao().get(id) }?.viewMode == ViewMode.PANE.name }
    rule.runOnIdle { text = textViewModel(id, ViewModelStore().also { stores += it }) }
    waitUntil { text.settings.value?.viewMode == ViewMode.PANE }
    rule.waitForIdle()
    rule.onNodeWithTag("reader-original").assertDoesNotExist()
    rule.onNodeWithTag("reader-pane").assertIsDisplayed()
  }

  @Test
  fun tapSegmentHighlightsAndScrollsLeft() {
    val id = importBook()
    show(readerViewModel(id), textViewModel(id), LANDSCAPE)
    waitForTag("pane-segment-p0:s0")
    waitForIndicator(1)

    repeat(2) { rule.onNodeWithTag("pane-next").performClick() }
    waitForTag("pane-segment-p2:s0")
    waitForIndicator(3)
    rule.onNodeWithTag("pane-segment-p2:s0").performClick()

    waitForTag("highlight-2-0", unmerged = true)
    waitForIndicator(3)
    rule.onNodeWithTag("highlight-2-0", useUnmergedTree = true).assertIsDisplayed()
    val box = bounds("highlight-2-0", unmerged = true)
    val page = bounds("page-2", unmerged = true)
    assertTrue("highlight $box must lie inside page $page", page.inflate(PX_TOLERANCE).contains(box))
  }

  @Test
  fun leftPageChangeMovesPane() {
    val id = importBook()
    val reader = readerViewModel(id)
    show(reader, textViewModel(id), LANDSCAPE)
    waitForTag("pane-segment-p0:s0")

    rule.runOnIdle { reader.requestPage(4) }
    waitForIndicator(5)
    waitForText(context.getString(R.string.pane_page_label, 5))
    waitForTag("pane-segment-p4:s0")
  }

  @Test
  fun paneArrowsTurnTheBookPage() {
    val id = importBook()
    show(readerViewModel(id), textViewModel(id), LANDSCAPE)
    waitForTag("pane-segment-p0:s0")
    waitForIndicator(1)

    rule.onNodeWithTag("pane-next").performClick()
    waitForIndicator(2)
    waitForText(context.getString(R.string.pane_page_label, 2))
    waitForTag("pane-segment-p1:s0")
    rule.onNodeWithTag("pane-sync").assertDoesNotExist()

    rule.onNodeWithTag("pane-prev").performClick()
    waitForIndicator(1)
    waitForText(context.getString(R.string.pane_page_label, 1))
  }

  @Test
  fun rotationKeepsPaneAndSelection() {
    val id = importBook()
    val reader = readerViewModel(id)
    val text = textViewModel(id)
    setActivityContent(reader, text, LANDSCAPE)
    waitForTag("pane-segment-p0:s0")
    rule.onNodeWithTag("reader-layout-row").assertExists()

    rule.onNodeWithTag("pane-next").performClick()
    // The translation text is merged into its clickable sentence, so it is looked up unmerged.
    waitForTag("pane-translation-p1:s0", unmerged = true)
    rule.onNodeWithTag("pane-segment-p1:s0").performClick()
    waitForTag("highlight-1-0", unmerged = true)
    val calls = settledTranslateCalls()

    // Recreated with the other orientation, as a rotation does.
    rule.activityRule.scenario.recreate()
    setActivityContent(reader, text, PORTRAIT)

    waitForTag("reader-layout-column")
    waitForTag("highlight-1-0", unmerged = true)
    waitForText(context.getString(R.string.pane_page_label, 2))
    assertEquals(1, text.panePage.value)
    assertEquals("p1:s0", text.selection.value?.segmentId)
    rule.waitForIdle()
    assertEquals(calls, engine.translateCalls.size)
  }

  @Test
  fun missingPackOpensLanguageManager() {
    engine.pairs = emptySet()
    val id = importBook()
    var opened = false
    val reader = readerViewModel(id)
    val text = textViewModel(id)
    rule.setContent { Reader(reader, LANDSCAPE, onOpenLanguageManager = { opened = true }, textViewModel = { _, _, _, _ -> text }) }

    waitForTag("pane-download-pack")
    rule.onNodeWithTag("pane-download-pack").performClick()
    rule.runOnIdle { assertTrue(opened) }
  }

  @Test
  fun scannedBookWithoutOcrShowsThePane() {
    val id = importFile(TestPdfs.scannedPage(context, SCANNED_TEXT), language = null)
    var opened = false
    val reader = readerViewModel(id)
    val text = textViewModel(id, pageCount = 1)
    rule.setContent { Reader(reader, LANDSCAPE, onOpenLanguageManager = { opened = true }, textViewModel = { _, _, _, _ -> text }) }

    // Without OCR the language cannot be read from the page; the pane offers the pack or the choice.
    waitUntil { nodes("pane-download-pack").isNotEmpty() || nodes("pane-choose-language").isNotEmpty() }
    rule.onNodeWithTag("reader-pane").assertIsDisplayed()
    if (nodes("pane-download-pack").isNotEmpty()) {
      rule.onNodeWithTag("pane-download-pack").performClick()
      waitUntil { opened }
    }
  }

  @Test
  fun pageActionsWorkInTextOnlyMode() {
    val id = importBook()
    show(readerViewModel(id), textViewModel(id), LANDSCAPE)
    waitForTag("pane-segment-p0:s0")
    chooseMode(ViewMode.PANE)
    waitForNoTag("reader-original")

    rule.onNodeWithTag("pane-next").performClick()
    waitForText(context.getString(R.string.pane_page_label, 2))
    waitForIndicator(2)

    rule.onNodeWithTag("reader-page-indicator").performClick()
    rule.onNodeWithTag("reader-goto").performTextReplacement("5")
    rule.onNodeWithTag("reader-goto-confirm").performClick()
    waitForIndicator(5)
    waitForText(context.getString(R.string.pane_page_label, 5))

    // The page panel scrolls to the latest request once it is shown again.
    chooseMode(ViewMode.BOTH)
    waitForTag("page-4", unmerged = true)
    rule.onNodeWithTag("page-4", useUnmergedTree = true).assertIsDisplayed()
    waitForIndicator(5)
  }

  @Test
  fun tapOnSentenceFromThePreviousPageKeepsThePanePage() {
    val id = importBook(CROSS_PAGE_TEXTS)
    val reader = readerViewModel(id)
    val text = textViewModel(id)
    show(reader, text, LANDSCAPE)
    waitForTag("pane-segment-p0:s0")
    repeat(2) { rule.onNodeWithTag("pane-next").performClick() }
    waitForText(context.getString(R.string.pane_page_label, 3))
    waitUntil { textNodes(CROSS_PAGE_END).isNotEmpty() }

    rule.onAllNodes(hasText(CROSS_PAGE_END, substring = true))[0].performClick()

    waitForTag("highlight-2-0", unmerged = true)
    waitForIndicator(3)
    rule.waitForIdle()
    assertEquals(3, readerPaneLabelPage())
    // Both parts of the sentence are selected; its id names page 2, where it starts. The page is
    // scrolled to the part on the pane page.
    val selection = text.selection.value
    assertTrue("selected ${selection?.segmentId}", selection?.segmentId?.startsWith("p1:") == true)
    assertEquals(setOf(1, 2), selection?.rectsByPage?.filterValues { it.isNotEmpty() }?.keys)

    // Going back to page 2 moves the pane there too; the sentence is on both pages, so it stays
    // selected and its first part is drawn.
    rule.runOnIdle { reader.requestPage(1) }
    waitForIndicator(2)
    waitForText(context.getString(R.string.pane_page_label, 2))
    waitForTag("highlight-1-0", unmerged = true)
    rule.onNodeWithTag("highlight-1-0", useUnmergedTree = true).assertIsDisplayed()
    assertEquals(selection?.segmentId, text.selection.value?.segmentId)
  }

  @Test
  fun turkishBookOpensWithThePageAndOffersText() {
    val id = importBook(language = "tr")
    val text = textViewModel(id)
    show(readerViewModel(id), text, LANDSCAPE)
    // The page panel exists once the document is open; the book settings are read separately.
    waitForIndicator(1)
    waitUntil { text.settings.value != null }
    rule.waitForIdle()
    assertEquals(ViewMode.ORIGINAL, text.settings.value?.viewMode)
    rule.onNodeWithTag("reader-pane").assertDoesNotExist()
    rule.onNodeWithTag("reader-original").assertIsDisplayed()

    rule.onNodeWithTag("reader-view-mode").performClick()
    waitForTag("view-mode-PANE")
    rule.onNodeWithTag("view-mode-PANE").assert(hasText(context.getString(R.string.reader_view_text)))
  }

  @Test
  fun compactTopBarKeepsMainActionsApart() {
    val id = importBook()
    show(readerViewModel(id), textViewModel(id), PHONE)
    waitForIndicator(1)

    val back = rule.onNode(hasContentDescription(context.getString(R.string.a11y_back)))
    val actions =
      listOf(back) + listOf("reader-page-indicator", "reader-view-mode", "reader-bookmark", "reader-overflow").map { rule.onNodeWithTag(it) }
    actions.forEach { it.assertIsDisplayed().assertHasClickAction() }
    val boxes = actions.map { it.fetchSemanticsNode().boundsInRoot }
    for (i in boxes.indices) {
      for (j in i + 1 until boxes.size) {
        assertFalse("top bar actions ${boxes[i]} and ${boxes[j]} overlap", boxes[i].overlaps(boxes[j]))
      }
    }

    rule.onNodeWithTag("reader-overflow").performClick()
    waitForTag("reader-night")
    listOf("reader-bookmarks", "reader-fit", "reader-night").forEach { rule.onNodeWithTag(it).assertIsDisplayed() }
  }

  @Composable
  private fun Reader(
    reader: ReaderViewModel,
    size: DpSize,
    onOpenLanguageManager: () -> Unit = {},
    textViewModel: @Composable (String, Int, Int, Int) -> BookTextViewModel?,
  ) {
    ForcedSize(size) {
      MaterialTheme {
        ReaderScreen(
          reader,
          onBack = {},
          onRemoveFromLibrary = {},
          onOpenLanguageManager = onOpenLanguageManager,
          textViewModel = textViewModel,
        )
      }
    }
  }

  private fun show(
    reader: ReaderViewModel,
    text: BookTextViewModel,
    size: DpSize,
  ) {
    rule.setContent { Reader(reader, size, textViewModel = { _, _, _, _ -> text }) }
  }

  /** Sets the content on the current activity directly, so it can be set again after a recreation. */
  private fun setActivityContent(
    reader: ReaderViewModel,
    text: BookTextViewModel,
    size: DpSize,
  ) {
    rule.activityRule.scenario.onActivity { activity ->
      activity.setContent { Reader(reader, size, textViewModel = { _, _, _, _ -> text }) }
    }
  }

  private fun chooseMode(mode: ViewMode) {
    rule.onNodeWithTag("reader-view-mode").performClick()
    waitForTag("view-mode-${mode.name}")
    rule.onNodeWithTag("view-mode-${mode.name}").performClick()
  }

  /**
   * A book of [pages] whose language is stored as [language] (translated unless Turkish), so no
   * detection runs. Without [language] the book's language is detected.
   */
  private fun importBook(
    pages: List<String> = PAGE_TEXTS,
    language: String? = "en",
  ): String = importFile(TestPdfs.textPages(context, pages), language)

  private fun importFile(
    pdf: File,
    language: String?,
  ): String =
    runBlocking {
      tempFiles += pdf
      val result = repo.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "Başlıksız")
      val id = (result as ImportResult.Imported).bookId
      if (language != null) {
        db.bookSettingsDao().upsert(BookSettingsEntity(id, language, translate = language != "tr", viewMode = null))
      }
      id
    }

  private fun readerViewModel(bookId: String): ReaderViewModel =
    provide(ViewModelStore().also { stores += it }) {
      ReaderViewModel(bookId, repo, services.documents, preferences, SavedStateHandle(), persistScope)
    }

  private fun textViewModel(
    bookId: String,
    store: ViewModelStore = ViewModelStore().also { stores += it },
    pageCount: Int = PAGE_TEXTS.size,
  ): BookTextViewModel =
    provide(store) {
      BookTextViewModel(
        bookId = bookId,
        pageCount = pageCount,
        text = services.access(bookId),
        settingsDao = db.bookSettingsDao(),
        enqueueOcrQualityPack = {},
        ocrQualityInstalled = { false },
        ocrEngineReady = { false },
        ocrPromptDone = { true },
        markOcrPromptDone = {},
        savedStateHandle = SavedStateHandle(),
      )
    }

  private inline fun <reified T : ViewModel> provide(
    store: ViewModelStore,
    crossinline build: () -> T,
  ): T {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
      }
    return ViewModelProvider(store, factory)[T::class.java]
  }

  /** The number of translated batches once prefetching has stopped adding to it. */
  private fun settledTranslateCalls(): Int {
    var last = -1
    var stableSince = System.currentTimeMillis()
    waitUntil {
      val now = engine.translateCalls.size
      if (now != last) {
        last = now
        stableSince = System.currentTimeMillis()
      }
      System.currentTimeMillis() - stableSince >= SETTLE_MS
    }
    return last
  }

  private fun waitUntil(condition: () -> Boolean) {
    rule.waitUntil(TIMEOUT_MS) { condition() }
  }

  private fun nodes(
    tag: String,
    unmerged: Boolean = false,
  ) = rule
    .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag), useUnmergedTree = unmerged)
    .fetchSemanticsNodes()

  private fun waitForTag(
    tag: String,
    unmerged: Boolean = false,
  ) = waitUntil { nodes(tag, unmerged).isNotEmpty() }

  private fun waitForNoTag(tag: String) = waitUntil { nodes(tag).isEmpty() }

  private fun waitForText(text: String) =
    waitUntil {
      rule
        .onAllNodes(
          SemanticsMatcher("has text $text") { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true },
        )
        .fetchSemanticsNodes()
        .isNotEmpty()
    }

  private fun textNodes(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes()

  /** The page number in the pane's "Page N" label, read back from its text. */
  private fun readerPaneLabelPage(): Int? =
    (1..PAGE_TEXTS.size).firstOrNull { page ->
      rule.onAllNodes(hasText(context.getString(R.string.pane_page_label, page))).fetchSemanticsNodes().isNotEmpty()
    }

  private fun bounds(
    tag: String,
    unmerged: Boolean = false,
  ): Rect = rule.onNodeWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNode().boundsInRoot

  private fun Rect.contains(other: Rect): Boolean = other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

  private fun indicator(page: Int): String = context.getString(R.string.reader_page_indicator, page, PAGE_TEXTS.size)

  private fun waitForIndicator(page: Int) = waitUntil { indicatorText() == indicator(page) }

  private fun indicatorText(): String? =
    nodes("reader-page-indicator")
      .firstOrNull()
      ?.config
      ?.getOrNull(SemanticsProperties.Text)
      ?.joinToString("") { it.text }

  private companion object {
    const val TAG = "ReaderLayoutTest"
    const val TIMEOUT_MS = 20_000L
    const val SETTLE_MS = 1_500L
    const val PX_TOLERANCE = 2f
    val LANDSCAPE = DpSize(1005.dp, 628.dp)
    val PORTRAIT = DpSize(600.dp, 960.dp)
    val PHONE = DpSize(360.dp, 640.dp)

    const val SCANNED_TEXT = "The harbour was quiet before dawn. Fishermen checked their nets in silence."

    /** The end of the sentence that starts on page 2 and ends on page 3. */
    const val CROSS_PAGE_END = "slowly toward the shelter of the valley"

    /** Six pages of distinct sentences, so no line repeats as a running head. */
    val PAGE_TEXTS =
      listOf(
        "The harbour was quiet before dawn. Fishermen checked their nets in silence.\n\n" +
          "A gull circled above the old lighthouse.",
        "Morning light reached the market square. Traders opened their wooden stalls.\n\n" +
          "The baker sold warm bread to early visitors.",
        "Rain began to fall over the northern hills. Shepherds led their flocks into the valley.\n\n" +
          "The river rose slowly through the afternoon.",
        "Evening brought a cold wind from the sea. Children ran home along the narrow streets.\n\n" +
          "Lamps glowed in every kitchen window.",
        "The library stayed open late that winter. Students read by the warm stove.\n\n" +
          "An old map hung beside the reading desk.",
        "Spring returned with bright green fields. Farmers planted wheat along the eastern road.\n\n" +
          "Bees moved between the apple blossoms.",
      )

    /** Like [PAGE_TEXTS], but a sentence runs from the end of page 2 onto page 3. */
    val CROSS_PAGE_TEXTS =
      PAGE_TEXTS.toMutableList().apply {
        this[1] = "Morning light reached the market square. Traders opened their wooden stalls.\n\n" +
          "The baker sold warm bread to early visitors while the shepherds from the north walked"
        this[2] = "$CROSS_PAGE_END. Rain began to fall over the northern hills.\n\n" +
          "The river rose slowly through the afternoon."
      }
  }
}
