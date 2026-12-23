package dev.davidv.translator.library

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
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
import dev.davidv.translator.library.TestPdfs.TextBox
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.reader.FitMode
import dev.davidv.translator.library.reader.ForcedSize
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.reader.catalogLanguageName
import dev.davidv.translator.library.reader.clickFlowSentence
import dev.davidv.translator.library.reader.flowSentences
import dev.davidv.translator.library.text.NativeBookEngine
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlin.math.abs

/**
 * End-to-end reading of synthetic books: PDFs drawn by the platform [android.graphics.pdf.PdfDocument]
 * (and one owner-locked fixture), the real renderer, the real native text extraction, cleanup,
 * page furniture, segmentation, translation cache, view models and reader screen. Only the
 * translator is scripted ([ScriptedBookEngine] wraps every translation in "⟦" and "⟧"), so the
 * tests run without language models. The two tests that need installed models are skipped by
 * [assumeTrue] when the models are missing.
 *
 * Positions on the page are checked in PDF points against the layout the PDFs are drawn with: a
 * [TestPdfs.TEXT_MARGIN_PT] margin and 16 pt text, whose first line box starts within one font size
 * below the margin.
 */
@RunWith(AndroidJUnit4::class)
class BookTextEndToEndTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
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
  private lateinit var nativeEngine: NativeBookEngine
  private lateinit var engine: ScriptedBookEngine
  private lateinit var services: BookTextServices

  /** OCR models handed to the page text source; only the real-OCR test sets them. */
  @Volatile private var ocrModels: OcrModelPaths? = null

  @Before
  fun setUp() {
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
    repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
    nativeEngine =
      NativeBookEngine(
        { app.catalogRepository.catalog.value },
        { app.catalogRepository.currentIndexJson() },
        { app.catalogRepository.revision },
      )
    engine = ScriptedBookEngine(nativeEngine, pairs = setOf("en" to "tr", "he" to "tr"))
    services =
      BookTextServices(
        library = repo,
        engine = engine,
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { ocrModels },
        catalogLanguages = { setOf("en", "tr", "he") },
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
  fun englishBookShowsOrderedTranslationsSideBySide() {
    val id = importPdf(TestPdfs.textPages(context, ENGLISH_PAGES), "en")
    show(id, pageCount = 2)
    waitForTag("reader-layout-row")

    waitForTranslations(
      listOf(
        "⟦The river was calm in the morning.⟧",
        "⟦Yes.⟧",
        "⟦The old man walked to the bridge and waited for his friend who had promised to come before noon.⟧",
      ),
    )
    assertEquals(listOf("p0:s0", "p0:s1", "p0:s2"), segmentIds())

    // The sentence that runs onto page 2 is highlighted where it starts: after "Yes." on the first
    // line, then from the margin on the second line.
    rule.onNodeWithTag("pane-segment-p0:s2").performClick()
    waitForTag("highlight-0-1", unmerged = true)
    val first = boxInPage("highlight-0-0", "page-0")
    val second = boxInPage("highlight-0-1", "page-0")
    assertFirstLine(first)
    assertTrue("sentence start $first must follow the first two sentences", first.left > HALF_LINE_PT)
    assertNear("second line start", TestPdfs.TEXT_MARGIN_PT, second.left)
    assertTrue("second line $second must be one line below $first", second.top - first.top in LINE_STEP_RANGE)

    rule.onNodeWithTag("pane-next").performClick()
    waitForText(context.getString(R.string.pane_page_label, 2))
    waitForTranslations(
      listOf(
        "⟦The old man walked to the bridge and waited for his friend who had promised to come before noon.⟧",
        "⟦Yes.⟧",
        "⟦Nobody came.⟧",
      ),
    )
    assertEquals(listOf("p0:s2", "p1:s0", "p1:s1"), segmentIds())

    // Sync moves the page panel to page 2, where the end of the selected sentence starts the page.
    rule.onNodeWithTag("pane-sync").performClick()
    waitForTag("highlight-1-0", unmerged = true)
    val end = boxInPage("highlight-1-0", "page-1")
    assertFirstLine(end)
    assertNear("sentence end start", TestPdfs.TEXT_MARGIN_PT, end.left)
    assertTrue("sentence end $end must stop before \"Yes.\"", end.right < TestPdfs.A4.widthPt - TestPdfs.TEXT_MARGIN_PT - HALF_LINE_PT)
  }

  @Test
  fun hebrewBookShowsLogicalOrderRtlSource() {
    engine.pairs = emptySet()
    val id = importPdf(TestPdfs.textPages(context, listOf(HEBREW)), "he")
    var opened = false
    val text = show(id, pageCount = 1, onOpenLanguageManager = { opened = true })

    waitForTag("pane-missing-pack")
    waitForText(context.getString(R.string.pane_missing_translation_pack, catalogLanguageName(emptyList())("he")))
    rule.onNodeWithTag("pane-download-pack").performClick()
    waitUntil { opened }

    // Read without translation, the default view is the page alone; "Metin" shows the sentences.
    rule.runOnIdle { text.setSourceLanguage("he", translate = false) }
    waitUntil { text.settings.value?.translate == false }
    rule.waitForIdle()
    rule.onNodeWithTag("reader-pane").assertDoesNotExist()
    rule.onNodeWithTag("reader-view-mode").performClick()
    waitForTag("view-mode-PANE")
    rule.onNodeWithTag("view-mode-PANE").assert(hasText(context.getString(R.string.reader_view_text))).performClick()

    // Without translations the sentences flow as one paragraph text.
    waitUntil { rule.flowSentences().isNotEmpty() }
    assertEquals(listOf("שלום עולם.", "זה ספר בדיקה."), rule.flowSentences().map { it.text })
    assertRightToLeft("pane-paragraph-p0:s0")
    assertTrue(translatedBatches().isEmpty())

    // The first sentence is the right half of the line on the page.
    chooseMode(ViewMode.BOTH)
    waitUntil { rule.flowSentences().any { it.id == "p0:s0" } }
    rule.clickFlowSentence("p0:s0")
    waitForTag("highlight-0-0", unmerged = true)
    val box = boxInPage("highlight-0-0", "page-0")
    assertFirstLine(box)
    assertNear("right edge of the first sentence", TestPdfs.A4.widthPt - TestPdfs.TEXT_MARGIN_PT, box.right)
    assertTrue("first sentence $box must lie in the right half", box.left > TestPdfs.A4.widthPt / 2)
  }

  @Test
  fun hebrewDigitsKeepTheirOrderInTranslationAndSource() {
    val id = importPdf(TestPdfs.textPages(context, listOf(HEBREW_WITH_DIGITS)), "he")
    show(id, pageCount = 1)

    waitForTranslations(listOf("⟦הספר נכתב בשנת 1948 בירושלים.⟧", "⟦יש בו 12 פרקים.⟧"))
    assertEquals(listOf("הספר נכתב בשנת 1948 בירושלים.", "יש בו 12 פרקים."), texts("pane-source-"))
    val layout = assertRightToLeft("pane-source-p0:s0")
    // The number reads left to right inside the right-to-left sentence.
    val start = "הספר נכתב בשנת 1948 בירושלים.".indexOf("1948")
    assertTrue("1 must be drawn left of 8", layout.getBoundingBox(start).left < layout.getBoundingBox(start + 3).left)
    assertTrue(
      "1948 must be drawn left of the word before it",
      layout.getBoundingBox(start + 3).right <= layout.getBoundingBox(start - 2).left + 1f,
    )
  }

  @Test
  fun turkishBookDefaultsToOriginalAndNeverTranslates() {
    val id = importPdf(TestPdfs.textPages(context, listOf(TURKISH)), "tr")
    val text = show(id, pageCount = 1)
    // The book settings are read apart from the document; the page panel is laid out once the
    // document is open and the window's first frame is drawn, which can come later.
    waitForTag("reader-page-indicator")
    waitUntil { text.settings.value != null }
    waitUntil { rule.onNodeWithTag("reader-original").isDisplayed() }
    rule.onNodeWithTag("reader-pane").assertDoesNotExist()
    rule.onNodeWithTag("reader-original").assertIsDisplayed()

    rule.onNodeWithTag("reader-view-mode").performClick()
    waitForTag("view-mode-PANE")
    rule.onNodeWithTag("view-mode-PANE").assert(hasText(context.getString(R.string.reader_view_text))).performClick()

    waitUntil { rule.flowSentences().isNotEmpty() }
    assertEquals(listOf("Kışın İstanbul'da güneş erken batar.", "Çocuklar okuldan döner."), rule.flowSentences().map { it.text })
    assertTrue(nodesWithTagPrefix("pane-translation-").isEmpty())
    settle()
    val batches = translatedBatches()
    assertTrue("a Turkish book must never reach the translator: $batches", batches.isEmpty())
  }

  @Test
  fun scannedPageWithoutOcrPackShowsMissingPack() {
    engine.ocrReadyValue = false
    val id = importPdf(TestPdfs.scannedPage(context, SCANNED), "en")
    var opened = false
    show(id, pageCount = 1, onOpenLanguageManager = { opened = true })

    waitForTag("pane-missing-pack")
    waitForText(context.getString(R.string.pane_missing_ocr_pack))
    rule.onNodeWithTag("pane-download-pack").performClick()
    waitUntil { opened }
    assertTrue(translatedBatches().isEmpty())
  }

  @Test
  fun scannedPageOcrWhenModelsInstalled() {
    assumeTrue("OCR models are not installed", app.catalogRepository.catalog.value.ocrEngineReady())
    ocrModels = OcrQualityPack.models(app.catalogRepository.currentIndexJson(), File(app.catalogRepository.catalog.value.baseDir))
    engine.ocrReadyValue = true
    val id = importPdf(TestPdfs.scannedPage(context, "The river was calm."), "en")
    show(id, pageCount = 1, ocrEngineReady = true)

    rule.waitUntil(OCR_TIMEOUT_MS) { texts("pane-translation-").any { it.contains("river") } }
    assertTrue(texts("pane-translation-").all { it.startsWith("⟦") && it.endsWith("⟧") })
  }

  @Test
  fun realNativeTranslationWhenModelsInstalled() {
    assumeTrue("es→en models are not installed", nativeEngine.canTranslate("es", "en"))
    val out = nativeEngine.translateOrdered("es", "en", listOf("Sí.", "El río estaba tranquilo.", "Sí."))
    assertEquals(3, out.size)
    assertTrue("every sentence must be translated: $out", out.all { it.isNotBlank() })
    assertEquals(out[0], out[2])
  }

  @Test
  fun twoColumnPageReadsLeftColumnThenRight() {
    val pdf =
      TestPdfs.boxPages(
        context,
        listOf(
          listOf(
            TextBox(
              "The first column opens the story. The ferry left the harbour and slowly crossed",
              LEFT_COLUMN_PT,
              TestPdfs.TEXT_MARGIN_PT,
              COLUMN_WIDTH_PT,
            ),
            TextBox("the wide river at dusk. The second column ends the story.", RIGHT_COLUMN_PT, TestPdfs.TEXT_MARGIN_PT, COLUMN_WIDTH_PT),
          ),
        ),
      )
    val id = importPdf(pdf, "en")
    show(id, pageCount = 1)

    waitForTranslations(
      listOf(
        "⟦The first column opens the story.⟧",
        "⟦The ferry left the harbour and slowly crossed the wide river at dusk.⟧",
        "⟦The second column ends the story.⟧",
      ),
    )

    // The sentence that continues at the top of the right column is highlighted in both columns.
    rule.onNodeWithTag("pane-segment-p0:s1").performClick()
    waitForTag("highlight-0-2", unmerged = true)
    val left = boxInPage("highlight-0-1", "page-0")
    val right = boxInPage("highlight-0-2", "page-0")
    assertNear("left column", LEFT_COLUMN_PT, left.left)
    assertTrue("left column box $left must end before the right column", left.right < RIGHT_COLUMN_PT)
    assertNear("right column", RIGHT_COLUMN_PT, right.left)
    assertFirstLine(right)
  }

  @Test
  fun runningHeadsAndPageNumbersStayOutOfThePane() {
    // Left and right pages carry different running heads, as printed books do.
    val pages =
      RUNNING_BODIES.mapIndexed { index, body ->
        listOf(
          TextBox(
            if (index % 2 == 0) "THE QUIET RIVER" else "Chapter One: Market Day",
            TestPdfs.TEXT_MARGIN_PT,
            HEAD_TOP_PT,
            BODY_WIDTH_PT,
            FURNITURE_SIZE_PT,
          ),
          TextBox(body, TestPdfs.TEXT_MARGIN_PT, BODY_TOP_PT, BODY_WIDTH_PT),
          TextBox("${index + 1}", PAGE_NUMBER_LEFT_PT, PAGE_NUMBER_TOP_PT, PAGE_NUMBER_WIDTH_PT, FURNITURE_SIZE_PT),
        )
      }
    val id = importPdf(TestPdfs.boxPages(context, pages), "en")
    show(id, pageCount = pages.size)
    waitForTag("pane-segment-p0:s0")

    // Pages 3 and 4 have both of their neighbours on each side, so each head is seen three times.
    repeat(2) { rule.onNodeWithTag("pane-next").performClick() }
    waitForText(context.getString(R.string.pane_page_label, 3))
    waitForTranslations(listOf("⟦${RUNNING_BODIES[2]}⟧"))
    assertEquals(listOf(RUNNING_BODIES[2]), texts("pane-source-"))

    rule.onNodeWithTag("pane-next").performClick()
    waitForText(context.getString(R.string.pane_page_label, 4))
    waitForTranslations(listOf("⟦${RUNNING_BODIES[3]}⟧"))
    assertEquals(listOf(RUNNING_BODIES[3]), texts("pane-source-"))
    // A page number alone is furniture on every page, including the first and last ones.
    settle()
    val batches = translatedBatches()
    assertTrue(
      "no page number may reach the translator: $batches",
      batches.flatten().none { it.isNotBlank() && it.trim().all(Char::isDigit) },
    )
  }

  @Test
  fun footnoteMarkerDoesNotSplitTheSentence() {
    val body =
      TestPdfs.superscript(
        "The bridge was built by the old guild",
        "2",
        " and it still carries the main road. Travellers cross it every day.",
      )
    val pdf =
      TestPdfs.boxPages(
        context,
        listOf(
          listOf(
            TextBox(body, TestPdfs.TEXT_MARGIN_PT, TestPdfs.TEXT_MARGIN_PT, BODY_WIDTH_PT),
            TextBox("2 The guild records were lost in a fire.", TestPdfs.TEXT_MARGIN_PT, FOOTNOTE_TOP_PT, BODY_WIDTH_PT, FURNITURE_SIZE_PT),
          ),
        ),
      )
    val id = importPdf(pdf, "en")
    show(id, pageCount = 1)

    waitUntil { texts("pane-translation-").size == 3 }
    val translations = texts("pane-translation-")
    assertTrue("first sentence: ${translations[0]}", translations[0].startsWith("⟦The bridge was built by the old guild"))
    assertTrue("first sentence: ${translations[0]}", translations[0].endsWith("and it still carries the main road.⟧"))
    assertEquals("⟦Travellers cross it every day.⟧", translations[1])
    assertEquals("⟦2 The guild records were lost in a fire.⟧", translations[2])
  }

  @Test
  fun ownerLockedPdfOpensAndTranslates() {
    val id = importAsset("library/owner-locked.pdf", "en")
    show(id, pageCount = 1)

    waitForTranslations(listOf("⟦The lock only guards the owner.⟧", "⟦Readers open it freely.⟧"))
    rule.onNodeWithTag("reader-error").assertDoesNotExist()
    rule.onNodeWithTag("pane-segment-p0:s1").performClick()
    waitForTag("highlight-0-0", unmerged = true)
    assertTrue("highlight must follow the first sentence", boxInPage("highlight-0-0", "page-0").left > HALF_LINE_PT)
  }

  private fun show(
    bookId: String,
    pageCount: Int,
    onOpenLanguageManager: () -> Unit = {},
    ocrEngineReady: Boolean = false,
  ): BookTextViewModel {
    val reader = readerViewModel(bookId)
    val text = textViewModel(bookId, pageCount, ocrEngineReady)
    rule.setContent {
      ForcedSize(LANDSCAPE) {
        MaterialTheme {
          ReaderScreen(
            reader,
            onBack = {},
            onRemoveFromLibrary = {},
            onOpenLanguageManager = onOpenLanguageManager,
            textViewModel = { _, _, _ -> text },
          )
        }
      }
    }
    return text
  }

  private fun chooseMode(mode: ViewMode) {
    rule.onNodeWithTag("reader-view-mode").performClick()
    waitForTag("view-mode-${mode.name}")
    rule.onNodeWithTag("view-mode-${mode.name}").performClick()
  }

  /** Imports [pdf] with its language stored as [language], so no detection runs. */
  private fun importPdf(
    pdf: File,
    language: String,
  ): String {
    tempFiles += pdf
    return importBook({ pdf.inputStream() }, pdf.length(), language)
  }

  private fun importAsset(
    path: String,
    language: String,
  ): String {
    val assets = InstrumentationRegistry.getInstrumentation().context.assets
    return importBook({ assets.open(path) }, null, language)
  }

  private fun importBook(
    open: () -> InputStream,
    size: Long?,
    language: String,
  ): String =
    runBlocking {
      val result = repo.import(open, "Kitap.pdf", size, "Başlıksız")
      assertTrue("import failed: $result", result is ImportResult.Imported)
      val id = (result as ImportResult.Imported).bookId
      db.bookSettingsDao().upsert(BookSettingsEntity(id, language, translate = language != "tr", viewMode = null))
      id
    }

  private fun readerViewModel(bookId: String): ReaderViewModel =
    provide { ReaderViewModel(bookId, repo, services.documents, preferences, SavedStateHandle(), persistScope) }

  private fun textViewModel(
    bookId: String,
    pageCount: Int,
    ocrEngineReady: Boolean,
  ): BookTextViewModel =
    provide {
      BookTextViewModel(
        bookId = bookId,
        pageCount = pageCount,
        text = services.access(bookId),
        settingsDao = db.bookSettingsDao(),
        enqueueOcrQualityPack = {},
        ocrQualityInstalled = { ocrModels != null },
        ocrEngineReady = { ocrEngineReady },
        ocrPromptDone = { true },
        markOcrPromptDone = {},
        savedStateHandle = SavedStateHandle(),
      )
    }

  private inline fun <reified T : ViewModel> provide(crossinline build: () -> T): T {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
      }
    return ViewModelProvider(ViewModelStore().also { stores += it }, factory)[T::class.java]
  }

  /** Checks that [tag]'s text is laid out right to left and returns its layout. */
  private fun assertRightToLeft(tag: String): TextLayoutResult {
    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    val results = mutableListOf<TextLayoutResult>()
    rule.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) }
    val layout = results.single()
    assertEquals(ResolvedTextDirection.Rtl, layout.getParagraphDirection(0))
    val length = layout.layoutInput.text.length
    assertTrue(
      "the first character of $tag must be drawn right of the last one",
      layout.getBoundingBox(0).left > layout.getBoundingBox(length - 1).left,
    )
    return layout
  }

  /** The box of [boxTag] in PDF points from the top-left of the page drawn by [pageTag]. */
  private fun boxInPage(
    boxTag: String,
    pageTag: String,
  ): Rect {
    val page = bounds(pageTag)
    val box = bounds(boxTag)
    val pxPerPt = page.width / TestPdfs.A4.widthPt
    return Rect(
      (box.left - page.left) / pxPerPt,
      (box.top - page.top) / pxPerPt,
      (box.right - page.left) / pxPerPt,
      (box.bottom - page.top) / pxPerPt,
    )
  }

  private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

  /** A box on the first text line: its top within one font size below the top margin. */
  private fun assertFirstLine(box: Rect) {
    assertTrue("box $box must start on the first line", box.top >= TestPdfs.TEXT_MARGIN_PT - POSITION_TOLERANCE_PT)
    assertTrue("box $box must start on the first line", box.top <= TestPdfs.TEXT_MARGIN_PT + FONT_SIZE_PT)
  }

  private fun assertNear(
    what: String,
    expectedPt: Float,
    actualPt: Float,
  ) {
    assertTrue(
      "$what: expected $expectedPt pt ± $POSITION_TOLERANCE_PT, was $actualPt",
      abs(expectedPt - actualPt) <= POSITION_TOLERANCE_PT,
    )
  }

  private fun nodesWithTagPrefix(prefix: String): List<SemanticsNode> =
    rule
      .onAllNodes(
        SemanticsMatcher("test tag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true },
        useUnmergedTree = true,
      ).fetchSemanticsNodes()
      .sortedBy { it.boundsInRoot.top }

  /** Texts of the nodes whose tag starts with [prefix], from top to bottom. */
  private fun texts(prefix: String): List<String> =
    nodesWithTagPrefix(prefix).map { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty() }

  private fun segmentIds(): List<String> =
    nodesWithTagPrefix("pane-segment-").mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag)?.removePrefix("pane-segment-") }

  private fun waitForTranslations(expected: List<String>) {
    try {
      waitUntil { texts("pane-translation-") == expected }
    } catch (e: Throwable) {
      throw AssertionError("pane translations were ${texts("pane-translation-")}, expected $expected", e)
    }
  }

  /** A copy of the translated batches, taken under the list's lock. */
  private fun translatedBatches(): List<List<String>> = synchronized(engine.translateCalls) { engine.translateCalls.toList() }

  /** Waits until the translator has not been called for [SETTLE_MS]. */
  private fun settle() {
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
  }

  private fun waitUntil(condition: () -> Boolean) {
    rule.waitUntil(TIMEOUT_MS) { condition() }
  }

  private fun waitForTag(
    tag: String,
    unmerged: Boolean = false,
  ) = waitUntil {
    rule
      .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag), useUnmergedTree = unmerged)
      .fetchSemanticsNodes()
      .isNotEmpty()
  }

  private fun waitForText(text: String) =
    waitUntil {
      rule
        .onAllNodes(
          SemanticsMatcher("has text $text") { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true },
          useUnmergedTree = true,
        ).fetchSemanticsNodes()
        .isNotEmpty()
    }

  private companion object {
    const val TAG = "BookTextEndToEndTest"
    const val TIMEOUT_MS = 20_000L
    const val OCR_TIMEOUT_MS = 120_000L
    const val SETTLE_MS = 1_500L
    val LANDSCAPE = DpSize(1005.dp, 628.dp)

    const val FONT_SIZE_PT = 16f
    const val POSITION_TOLERANCE_PT = 4f

    /** Half of the text line width; a box starting beyond it starts in the second half of a line. */
    const val HALF_LINE_PT = 200f

    /** The step between two 16 pt lines drawn by StaticLayout, with room for font metrics. */
    val LINE_STEP_RANGE = 14f..26f

    const val LEFT_COLUMN_PT = TestPdfs.TEXT_MARGIN_PT
    const val RIGHT_COLUMN_PT = 309f
    const val COLUMN_WIDTH_PT = 230f
    const val BODY_WIDTH_PT = 483f
    const val FURNITURE_SIZE_PT = 10f
    const val HEAD_TOP_PT = 24f
    const val BODY_TOP_PT = 90f
    const val PAGE_NUMBER_LEFT_PT = 290f
    const val PAGE_NUMBER_TOP_PT = 800f
    const val PAGE_NUMBER_WIDTH_PT = 60f
    const val FOOTNOTE_TOP_PT = 760f

    val ENGLISH_PAGES =
      listOf(
        "The river was calm in the morning. Yes. The old man walked to the bridge and waited for his friend who",
        "had promised to come before noon. Yes. Nobody came.",
      )
    const val HEBREW = "שלום עולם. זה ספר בדיקה."
    const val HEBREW_WITH_DIGITS = "הספר נכתב בשנת 1948 בירושלים. יש בו 12 פרקים."
    const val TURKISH = "Kışın İstanbul'da güneş erken batar. Çocuklar okuldan döner."
    const val SCANNED = "The harbour was quiet before dawn. Fishermen checked their nets in silence."

    val RUNNING_BODIES =
      listOf(
        "Morning fog covered the fields.",
        "The miller opened his doors early.",
        "Carts arrived from the southern villages.",
        "Prices were written on a slate.",
        "By noon the square was full.",
        "Evening came with a cold wind.",
      )
  }
}
