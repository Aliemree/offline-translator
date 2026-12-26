package dev.davidv.translator.library.ottoman

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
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
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.reader.TranslationPane
import dev.davidv.translator.library.scan.testing.ScriptedRecognizer
import dev.davidv.translator.library.text.NativeBookEngine
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.library.translate.ViewMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.util.UUID

/**
 * Reading the synthetic Ottoman PDFs in `assets/ota` through the reader's real path: import, the
 * native text extraction, the quality gate, the Ottoman OCR path with a scripted recognizer,
 * stored page rows, the text view model and the pane. Only the recognizer is scripted.
 *
 * - `ota_digital.pdf`: a typeset page whose text layer passes the gate.
 * - `ota_hidden_layer.pdf`: the page as an image with that text layer over it, like a library scan
 *   with a hidden OCR layer; the gate rejects a layer over a page image, so the page is read from
 *   its image, and the user may choose the layer.
 * - `ota_broken_tounicode.pdf`: the typeset page with every letter mapped into the Private Use
 *   Area: a layer without letters, read from the page image and never offered.
 * - `ota_scanned.pdf`: the same page as an image only.
 * - `ota_broken_latin_head.pdf`: three such pages without letters under a running head in a
 *   working Latin font; the head is furniture and does not make the body readable.
 * - `ota_no_tounicode.pdf`, `ota_no_tounicode_latin_head.pdf`: the same cases with an Arabic font
 *   that has no ToUnicode map, so every glyph extracts as U+FFFD; the glyphs' own ids show that
 *   letters were lost.
 */
@RunWith(AndroidJUnit4::class)
class OttomanReadingEndToEndTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val stores = mutableListOf<ViewModelStore>()
  private val servicesJob = SupervisorJob()
  private val servicesScope =
    CoroutineScope(servicesJob + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "Background work failed", e) })
  private lateinit var booksDir: File
  private lateinit var imageDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: LibraryRepository
  private lateinit var services: BookTextServices
  private lateinit var recognizer: ScriptedRecognizer

  @Before
  fun setUp() {
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    imageDir = File(context.cacheDir, "ota-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
    repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
    recognizer = ScriptedRecognizer(mapOf(0 to RECOGNIZED), version = "scripted:1")
    services =
      BookTextServices(
        library = repo,
        engine =
          NativeBookEngine(
            { app.catalogRepository.catalog.value },
            { app.catalogRepository.currentIndexJson() },
            { app.catalogRepository.revision },
          ),
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { null },
        catalogLanguages = { setOf("tr", "ar", "fa") },
        scope = servicesScope,
        ottomanRecognizer = recognizer,
        ottomanImageDir = imageDir,
      )
  }

  @After
  fun tearDown() {
    instrumentation.runOnMainSync { stores.forEach { it.clear() } }
    runBlocking { servicesJob.cancelAndJoin() }
    db.close()
    booksDir.deleteRecursively()
    imageDir.deleteRecursively()
  }

  @Test
  fun digitalOttomanPdfShowsRtlOriginal() {
    val id = importAsset("ota/ota_digital.pdf")
    val text = show(id)

    val ready = awaitReady(text)
    assertEquals(false, ready.ota?.recognized)
    assertTrue("the typeset layer must not be read from its image", recognizer.calls.isEmpty())
    val first = ready.segments.first()
    assertEquals(expectedFirstSentence(), first.source)
    assertEquals(first.source, first.ota?.original)
    val layout = textLayout("pane-source-${first.id}")
    assertEquals(ResolvedTextDirection.Rtl, layout.getParagraphDirection(0))
    rule.onNodeWithTag("pane-ota-gate").assertDoesNotExist()
    rule.onNodeWithTag("pane-ota-summary").assertDoesNotExist()
    assertEquals(PageOrigin.TEXT, storedPage(id).origin)
  }

  @Test
  fun brokenTextLayerShowsGateNoteAndUseLayerWorks() {
    val id = importAsset("ota/ota_hidden_layer.pdf")
    val text = show(id)

    // The gate rejects the layer: the page is read from its image and says so.
    var ready = awaitReady(text) { it.ota?.recognized == true }
    assertEquals(listOf(0), recognizer.calls)
    assertEquals(RECOGNIZED_TEXT, ready.segments.joinToString(" ") { it.source })
    assertEquals(false, storedPage(id).gate?.passed)
    waitForTag("pane-ota-gate")
    rule.onNodeWithTag("pane-ota-summary").assertTextEquals(context.resources.getQuantityString(R.plurals.ota_summary_checks, 2, 2))

    // The choice covers the whole book, so it is confirmed first; the page is then read from its layer.
    rule.onNodeWithTag("pane-use-text-layer").performClick()
    rule.onNodeWithTag("pane-use-text-layer-dialog").assertIsDisplayed()
    rule.onNodeWithTag("pane-use-text-layer-confirm").performClick()
    ready = awaitReady(text) { it.ota?.layerKept == true }
    assertEquals(PageOrigin.TEXT, storedPage(id).origin)
    assertEquals(1, recognizer.calls.size)
    waitForTag("pane-ota-layer-kept")
    rule.onNodeWithTag("pane-ota-gate").assertDoesNotExist()

    // The note on the kept layer undoes the choice: the page is read from its image again.
    rule.onNodeWithTag("pane-read-from-image").performClick()
    awaitReady(text) { it.ota?.recognized == true }
    assertEquals(2, recognizer.calls.size)
    assertEquals(false, runBlocking { db.bookSettingsDao().get(id) }?.trustTextLayer)

    // A page recognized again at the user's request still follows "use the text layer".
    rule.runOnIdle { text.recognizeAgain() }
    rule.waitUntil(TIMEOUT_MS) { recognizer.calls.size == 3 }
    awaitReady(text) { it.ota?.recognized == true }
    waitForTag("pane-use-text-layer")
    rule.onNodeWithTag("pane-use-text-layer").performClick()
    rule.onNodeWithTag("pane-use-text-layer-confirm").performClick()
    awaitReady(text) { it.ota?.layerKept == true }
    assertEquals(PageOrigin.TEXT, storedPage(id).origin)
    assertEquals(ready.segments.map { it.source }, (text.pane.value as PaneState.Ready).segments.map { it.source })
  }

  @Test
  fun layerWithoutLettersIsReadFromTheImageAndNotOffered() {
    val id = importAsset("ota/ota_broken_tounicode.pdf")
    val text = show(id)

    val ready = awaitReady(text) { it.ota?.recognized == true }
    assertEquals(listOf(0), recognizer.calls)
    assertEquals(RECOGNIZED_TEXT, ready.segments.joinToString(" ") { it.source })
    assertEquals(true, storedPage(id).gate?.emptyLayer)
    waitForTag("pane-ota-gate")
    rule.onNodeWithTag("pane-use-text-layer").assertDoesNotExist()
  }

  @Test
  fun soundLayerRecognizedAgainGoesBackToItsLayer() {
    val id = importAsset("ota/ota_digital.pdf")
    val text = show(id)
    val layer = awaitReady(text) { it.ota?.recognized == false }

    rule.runOnIdle { text.recognizeAgain() }
    awaitReady(text) { it.ota?.recognized == true }
    assertEquals(listOf(0), recognizer.calls)
    // The layer passed the gate, so only the note of the user's request offers the way back.
    rule.onNodeWithTag("pane-ota-gate").assertDoesNotExist()
    waitForTag("pane-ota-read-on-request")

    rule.onNodeWithTag("pane-read-from-layer").performClick()
    val back = awaitReady(text) { it.ota?.recognized == false }
    assertEquals(layer.segments.map { it.source }, back.segments.map { it.source })
    val stored = storedPage(id)
    assertEquals(PageOrigin.TEXT, stored.origin)
    assertEquals(true, stored.gate?.passed)
    assertEquals(1, recognizer.calls.size)
    rule.onNodeWithTag("pane-ota-read-on-request").assertDoesNotExist()
  }

  @Test
  fun layerWithoutLettersUnderALatinRunningHeadIsReadFromTheImage() {
    val id = importAsset("ota/ota_broken_latin_head.pdf")
    val text = show(id)

    val ready = awaitReady(text) { it.ota?.recognized == true }
    // Other pages of the book may be read as well; the pane page is read from its image.
    assertTrue(0 in recognizer.calls)
    assertEquals(RECOGNIZED_TEXT, ready.segments.joinToString(" ") { it.source })
    assertEquals(true, storedPage(id).gate?.emptyLayer)
    rule.onNodeWithTag("pane-use-text-layer").assertDoesNotExist()
  }

  @Test
  fun bodyOfAFontWithoutToUnicodeIsReadFromTheImage() {
    val id = importAsset("ota/ota_no_tounicode.pdf")
    val text = show(id)

    val ready = awaitReady(text) { it.ota?.recognized == true }
    assertEquals(listOf(0), recognizer.calls)
    assertEquals(RECOGNIZED_TEXT, ready.segments.joinToString(" ") { it.source })
    assertEquals(true, storedPage(id).gate?.emptyLayer)
    rule.onNodeWithTag("pane-use-text-layer").assertDoesNotExist()
  }

  @Test
  fun bodyOfAFontWithoutToUnicodeUnderALatinRunningHeadIsReadFromTheImage() {
    val id = importAsset("ota/ota_no_tounicode_latin_head.pdf")
    val text = show(id)

    val ready = awaitReady(text) { it.ota?.recognized == true }
    assertTrue(0 in recognizer.calls)
    assertEquals(RECOGNIZED_TEXT, ready.segments.joinToString(" ") { it.source })
    assertEquals(true, storedPage(id).gate?.emptyLayer)
  }

  @Test
  fun scannedPageShowsMarksWithIcons() {
    val id = importAsset("ota/ota_scanned.pdf")
    val text = show(id)

    val ready = awaitReady(text) { it.ota?.recognized == true }
    assertEquals(listOf(0), recognizer.calls)
    // A page without a text layer has nothing for the gate to reject.
    rule.onNodeWithTag("pane-ota-gate").assertDoesNotExist()
    val marked = ready.segments.flatMap { segment -> segment.ota!!.originalMarks.map { segment to it } }
    assertEquals(listOf(WordLevel.CHECK, WordLevel.UNREADABLE), marked.map { it.second.level })
    val (segment, mark) = marked.first()
    assertEquals("ممالك", segment.source.substring(mark.start, mark.end))
    val check = context.getString(R.string.ota_mark_check)
    val unreadable = context.getString(R.string.ota_mark_unreadable)
    val spoken = ready.segments.joinToString(" ") { spoken("pane-source-${it.id}") }
    assertTrue("spoken text must name both marks: $spoken", spoken.contains("ممالك ($check)") && spoken.contains("قطعات ($unreadable)"))
    rule.onNodeWithTag("pane-ota-summary").assertTextEquals(context.resources.getQuantityString(R.plurals.ota_summary_checks, 2, 2))
  }

  private fun importAsset(path: String): String =
    runBlocking {
      val assets = instrumentation.context.assets
      val result = repo.import({ assets.open(path) }, "Osmanlica.pdf", null, "Başlıksız")
      assertTrue("import failed: $result", result is ImportResult.Imported)
      val id = (result as ImportResult.Imported).bookId
      db.bookSettingsDao().upsert(BookSettingsEntity(id, AppLanguages.OTTOMAN, translate = false, viewMode = ViewMode.BOTH.name))
      id
    }

  private fun show(bookId: String): BookTextViewModel {
    val text =
      provide {
        BookTextViewModel(
          bookId = bookId,
          pageCount = 1,
          text = services.access(bookId),
          settingsDao = db.bookSettingsDao(),
          enqueueOcrQualityPack = {},
          ocrQualityInstalled = { true },
          ocrEngineReady = { true },
          ocrPromptDone = { true },
          markOcrPromptDone = {},
          savedStateHandle = SavedStateHandle(),
          ottomanOcrMissing = { false },
        )
      }
    rule.setContent {
      val state by text.pane.collectAsState()
      MaterialTheme {
        TranslationPane(
          state = state,
          panePage = 0,
          readerPage = 0,
          pageCount = 1,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = {},
          pairs = false,
          onUseTextLayer = text::useTextLayer,
          onReadFromImage = text::readFromImage,
          onReadFromLayer = text::readFromLayer,
        )
      }
    }
    return text
  }

  private inline fun <reified T : ViewModel> provide(crossinline build: () -> T): T {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
      }
    return ViewModelProvider(ViewModelStore().also { stores += it }, factory)[T::class.java]
  }

  private fun awaitReady(
    text: BookTextViewModel,
    condition: (PaneState.Ready) -> Boolean = { true },
  ): PaneState.Ready {
    try {
      rule.waitUntil(TIMEOUT_MS) { (text.pane.value as? PaneState.Ready)?.let(condition) == true }
    } catch (e: ComposeTimeoutException) {
      throw AssertionError("pane stayed ${text.pane.value}", e)
    }
    rule.waitForIdle()
    return text.pane.value as PaneState.Ready
  }

  private fun storedPage(bookId: String): PageText {
    val row = runBlocking { db.pageTextDao().get(bookId, 0) }!!
    return Json { ignoreUnknownKeys = true }.decodeFromString(PageText.serializer(), row.json)
  }

  /**
   * The first pane sentence of the ground truth, as the reader joins its lines: one space, no ZWNJ.
   * The third line of the page is short, so the reader ends the paragraph there.
   */
  private fun expectedFirstSentence(): String {
    val truth = instrumentation.context.assets.open("ota/ota_digital.gt.txt").bufferedReader().use { it.readText() }
    return truth.replace(ZWNJ, "").lines().take(FIRST_PARAGRAPH_LINES).joinToString(" ") { it.trim() }
  }

  private fun waitForTag(tag: String) =
    rule.waitUntil(TIMEOUT_MS) {
      rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag)).fetchSemanticsNodes().isNotEmpty()
    }

  private fun textLayout(tag: String): TextLayoutResult {
    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    val results = mutableListOf<TextLayoutResult>()
    rule.runOnIdle { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) }
    return results.single()
  }

  private fun spoken(tag: String): String =
    rule
      .onNodeWithTag(tag, useUnmergedTree = true)
      .fetchSemanticsNode()
      .config
      .getOrNull(SemanticsProperties.ContentDescription)
      ?.joinToString(" ")
      .orEmpty()

  private companion object {
    const val TAG = "OttomanReadingE2E"
    const val TIMEOUT_MS = 30_000L
    const val ZWNJ = "\u200C"
    const val FIRST_PARAGRAPH_LINES = 3

    /** What the scripted recognizer reads on page 1: two lines, one CHECK word and one UNREADABLE word. */
    val RECOGNIZED_LINES =
      listOf(
        listOf("دولت" to WordLevel.OK, "عثمانیه" to WordLevel.OK, "ممالك" to WordLevel.CHECK),
        listOf("و" to WordLevel.OK, "قطعات" to WordLevel.UNREADABLE, "حاضره" to WordLevel.OK, "ایتمز." to WordLevel.OK),
      )
    val RECOGNIZED_TEXT = RECOGNIZED_LINES.joinToString(" ") { line -> line.joinToString(" ") { it.first } }

    private fun quad(
      left: Float,
      top: Float,
      width: Float,
      height: Float,
    ) = DocumentQuad(
      DocumentPoint(left, top),
      DocumentPoint(left + width, top),
      DocumentPoint(left + width, top + height),
      DocumentPoint(left, top + height),
    )

    /** Words placed right to left on a 1000 × 1400 page, one line every 70 pixels. */
    val RECOGNIZED =
      RecognizedPage(
        recognizerId = "scripted",
        recognizerVersion = "scripted:1",
        width = 1000u,
        height = 1400u,
        lines =
          RECOGNIZED_LINES.mapIndexed { row, words ->
            val top = 120f + row * 70f
            var right = 900f
            val recognized =
              words.map { (text, level) ->
                val width = 30f * text.length
                val left = right - width
                right = left - 30f
                RecognizedWord(text, quad(left, top, width, 50f), if (level == WordLevel.OK) 0.95f else 0.3f, level)
              }
            RecognizedLine(recognized, TextDirection.RTL, "arabic", 0.9f, quad(100f, top, 800f, 50f))
          },
      )
  }
}
