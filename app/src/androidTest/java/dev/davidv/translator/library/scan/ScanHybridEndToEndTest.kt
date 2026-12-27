package dev.davidv.translator.library.scan

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.narration.NarrationSession
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import dev.davidv.translator.library.narration.ui.rememberReaderNarration
import dev.davidv.translator.library.reader.ForcedSize
import dev.davidv.translator.library.reader.NarrationActiveKey
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.reader.clickFlowSentence
import dev.davidv.translator.library.reader.flowSentences
import dev.davidv.translator.library.scan.export.ExportOptions
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.ExportSheet
import dev.davidv.translator.library.scan.export.PdfType
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.review.ReviewRewrite
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.ScriptedRecognizer
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.PanePacks
import dev.davidv.translator.library.translate.ViewMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.PdfPageMode
import uniffi.bindings.QualityPreset
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File

/**
 * Hybrid PDFs end to end on a device with the packaged native engine: synthetic page photos are
 * processed by the real scan engine, "recognized" by a [ScriptedRecognizer] (no OCR model is
 * needed), written with the real invisible text layer, imported into the library and read back by
 * the reader through MuPDF. Narration uses [FakeNarrationSynth] on a [VirtualClockAudioSink], so
 * no voice pack or audio device is needed.
 */
@RunWith(AndroidJUnit4::class)
class ScanHybridEndToEndTest {
  @get:Rule
  val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val repo = app.scanRepository
  private val sessions = mutableListOf<String>()
  private val books = mutableListOf<String>()
  private val temp = mutableListOf<File>()
  private val stores = mutableListOf<ViewModelStore>()
  private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val synth = FakeNarrationSynth()
  private lateinit var session: NarrationSession

  @Before
  fun setUp() {
    app.scanEngineOverride = null
    runBlocking { repo.awaitStartupRepair() }
    app.narrationHost()
    session = app.narration
    session.stop()
    app.narrationSynthOverride = synth
    app.narrationSinkOverride = AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate * SINK_SECONDS, PollSteppedClock(POLL_MS)) }
    app.narrationHasVoiceOverride = { true }
    ReaderPreferences(context).nightMode = false
  }

  @After
  fun tearDown() {
    session.stop()
    app.scanRecognizerOverride = null
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    app.narrationHasVoiceOverride = null
    stores.forEach { it.clear() }
    runBlocking {
      sessions.forEach { app.scanExports.cancel(it) }
      sessions.forEach { repo.deleteDraft(it) }
      books.forEach { app.library.delete(it) }
    }
    temp.forEach { it.delete() }
  }

  // ---- fixtures ----------------------------------------------------------------------------

  /** A light sheet with dark bars where text would be, on a dark desk. */
  private fun pagePhoto(index: Int): File {
    val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(60, 45, 35))
    canvas.drawRect(420f, 90f, 1180f, 1110f, Paint().apply { color = Color.rgb(245, 243, 236) })
    val ink = Paint().apply { color = Color.rgb(30, 30, 30) }
    var y = 160f + index * 6
    while (y < 1040f) {
      canvas.drawRect(480f, y, 1100f, y + 14f, ink)
      y += 36f
    }
    return File(context.cacheDir, "hybrid-page-$index.jpg").apply {
      outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
      temp += this
    }
  }

  private fun newSession(pages: Int): String =
    runBlocking {
      val created = repo.createSession(ScanKind.DOCUMENT, "Hibrit tarama")
      sessions += created.id
      repeat(pages) { index ->
        val photo = pagePhoto(index)
        assertTrue(repo.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) } is AddPageResult.Added)
      }
      created.id
    }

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

  /**
   * A scripted page of 1000 x 1400 px (scaled to the processed page) with one line per entry of
   * [lines], words in reading order. A right-to-left line is laid out from the right edge.
   */
  private fun scripted(
    vararg lines: List<Pair<String, WordLevel>>,
    direction: TextDirection = TextDirection.LTR,
  ): RecognizedPage =
    RecognizedPage(
      recognizerId = "scripted",
      recognizerVersion = "1",
      width = 1000u,
      height = 1400u,
      lines =
        lines.mapIndexed { row, words ->
          val top = 120f + row * 70f
          var x = if (direction == TextDirection.LTR) 100f else 900f
          val recognized =
            words.map { (text, level) ->
              val width = 30f * text.length
              val left = if (direction == TextDirection.LTR) x else x - width
              x = if (direction == TextDirection.LTR) x + width + 30f else x - width - 30f
              RecognizedWord(text, quad(left, top, width, 50f), if (level == WordLevel.OK) 0.95f else 0.3f, level)
            }
          RecognizedLine(recognized, direction, if (direction == TextDirection.LTR) "latin" else "arabic", 0.9f, quad(100f, top, 800f, 50f))
        },
    )

  private fun ok(vararg words: String) = words.map { it to WordLevel.OK }

  private fun export(
    sessionId: String,
    type: PdfType = PdfType.AUTO,
  ): ExportProgress.Done {
    assertTrue(
      app.scanExports.start(
        sessionId,
        ExportOptions("Hibrit tarama", QualityPreset.BALANCED, keepOriginals = false, addToLibrary = true, pdfType = type),
      ),
    )
    val end =
      runBlocking {
        withTimeout(EXPORT_TIMEOUT_MS) {
          app.scanExports.progress(sessionId).first { it is ExportProgress.Done || it is ExportProgress.Failed }
        }
      }
    assertTrue("export ended with $end", end is ExportProgress.Done)
    return (end as ExportProgress.Done).also { done -> done.result.bookId?.let { books += it } }
  }

  private fun pageText(
    bookId: String,
    page: Int,
    language: String,
  ) = runBlocking { app.bookText.pageTextSource(bookId).pageText(page, language, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }

  /** Opens [bookId] in the reader with both panels, untranslated, in Turkish. */
  private fun showReader(bookId: String) {
    runBlocking {
      OkumaHaneDatabase.get(
        context,
      ).bookSettingsDao().upsert(BookSettingsEntity(bookId, "tr", translate = false, viewMode = ViewMode.BOTH.name))
    }
    val book = runBlocking { app.library.book(bookId) }!!
    val reader =
      provide {
        ReaderViewModel(
          bookId,
          app.library,
          app.bookText.documents,
          ReaderPreferences(context),
          SavedStateHandle(),
          persistScope,
          failedRecognition = { id -> app.scanRepository.failedRecognition(id) },
          rewriter =
            object : ReviewRewrite {
              override fun start(sessionId: String): Boolean = app.scanExports.startRewrite(sessionId, inService = true)

              override fun progress(sessionId: String): Flow<ExportProgress?> = app.scanExports.progress(sessionId)
            },
        )
      }
    val text =
      provide {
        BookTextViewModel(
          bookId = bookId,
          pageCount = book.pageCount,
          text = app.bookText.access(bookId),
          settingsDao = OkumaHaneDatabase.get(context).bookSettingsDao(),
          enqueueOcrQualityPack = {},
          ocrQualityInstalled = { false },
          ocrEngineReady = { false },
          ocrPromptDone = { true },
          markOcrPromptDone = {},
          savedStateHandle = SavedStateHandle(),
          packs = PanePacks.None,
        )
      }
    rule.setContent {
      ForcedSize(DpSize(1005.dp, 628.dp)) {
        MaterialTheme {
          ReaderScreen(
            reader,
            onBack = {},
            onRemoveFromLibrary = {},
            onOpenLanguageManager = {},
            narration = rememberReaderNarration(),
            textViewModel = { _, _, _, _ -> text },
          )
        }
      }
    }
  }

  private inline fun <reified T : ViewModel> provide(crossinline build: () -> T): T {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
      }
    val store = ViewModelStore().also { stores += it }
    return ViewModelProvider(store, factory)[T::class.java]
  }

  private fun nodes(
    tag: String,
    unmerged: Boolean = false,
  ) = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag), useUnmergedTree = unmerged).fetchSemanticsNodes()

  private fun waitUntil(
    timeoutMs: Long = TIMEOUT_MS,
    condition: () -> Boolean,
  ) = rule.waitUntil(timeoutMs, condition)

  private fun paneText(): String = rule.flowSentences().joinToString(" ") { it.text.trim() }

  // ---- tests -------------------------------------------------------------------------------

  @Test
  fun hybridPdfTextReachesPaneAndNarrationHighlights() {
    val sessionId = newSession(1)
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(ok("Bugün", "sabah", "çarşıya", "gittik.")))) }

    val done = export(sessionId)

    assertEquals(1, done.result.searchablePages)
    assertEquals(0, done.result.unsearchablePages)
    val bookId = done.result.bookId!!
    val meta = ScanOriginMeta.decode(runBlocking { app.library.book(bookId) }!!.originMeta)!!
    assertEquals(listOf(PdfPageMode.HYBRID.name), meta.pdfPages.map { it.mode })

    showReader(bookId)
    waitUntil { paneText().contains(SENTENCE) }

    rule.onNodeWithTag("narration-play").performClick()
    waitUntil { session.state.value.bookId == bookId && session.state.value.snapshot.status == NarrationStatus.PLAYING }
    waitUntil { nodes("narration-highlight-0-0", unmerged = true).isNotEmpty() }
    waitUntil {
      rule.onAllNodes(SemanticsMatcher.expectValue(NarrationActiveKey, true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    assertEquals(SENTENCE, session.state.value.snapshot.active?.spokenText?.trim())
  }

  @Test
  fun unreadableWordSkippedByNarration() {
    val sessionId = newSession(1)
    val words =
      listOf(
        "Bugün" to WordLevel.OK,
        "QZX" to WordLevel.UNREADABLE,
        "sabah" to WordLevel.OK,
        "çarşıya" to WordLevel.CHECK,
        "gittik." to WordLevel.OK,
      )
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(words))) }

    val bookId = export(sessionId).result.bookId!!

    val extracted = pageText(bookId, 0, "tr").lines.joinToString(" ") { it.text }
    assertFalse(extracted, extracted.contains("QZX"))
    assertTrue(extracted, extracted.contains("çarşıya"))

    showReader(bookId)
    waitUntil { paneText().contains("gittik") }
    assertFalse(paneText().contains("QZX"))
    rule.onNodeWithTag("narration-play").performClick()
    waitUntil { synth.calls.isNotEmpty() }
    assertTrue(synth.calls.none { (text, _) -> "QZX" in text })
    assertTrue(synth.calls.any { (text, _) -> "çarşıya" in text })
  }

  @Test
  fun missingPackFallsBackToImageWithSummary() {
    val sessionId = newSession(3)
    app.scanRecognizerOverride = { ScriptedRecognizer(emptyMap(), available = Availability.NeedsPack("ocr-ppocr-latin", 9_000_000)) }
    var shown by mutableStateOf(true)
    rule.setContent { if (shown) ExportSheet(sessionId = sessionId, onBack = {}, onOpenBook = {}) }

    waitUntil(LOAD_TIMEOUT_MS) { nodes("export-start").isNotEmpty() }
    // Automatic is the default; the screen says what the missing pack means before anything is made.
    waitUntil(LOAD_TIMEOUT_MS) {
      rule.onAllNodes(hasText(context.getString(R.string.scan_mode_summary, 0, 3))).fetchSemanticsNodes().isNotEmpty()
    }
    assertTrue(nodes("export-pack-offer").isNotEmpty())
    rule.onNodeWithTag("export-start").performClick()

    waitUntil(EXPORT_TIMEOUT_MS) { nodes("export-done").isNotEmpty() }
    val done = app.scanExports.current(sessionId) as ExportProgress.Done
    done.result.bookId?.let { books += it }
    assertEquals(3, done.result.unsearchablePages)
    // Pages left unread for lack of the pack are told apart from pages that hold no text.
    val summary = context.resources.getQuantityString(R.plurals.scan_no_pack_pages, 3, 3)
    waitUntil { rule.onAllNodes(hasText(summary)).fetchSemanticsNodes().isNotEmpty() }
    shown = false
  }

  /**
   * A page whose recognition failed in a library book: the result card names the cause and the
   * action this screen offers, and Metni yeniden tanı reads that page again into the same book.
   * Screenshots of both cards go to the app's files (`t13/`), named by the window size.
   */
  @Test
  fun failedPageOfALibraryBookIsRecognizedAgainFromTheResult() {
    val sessionId = newSession(2)
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(ok("Bir", "sayfa"))), failEngine = setOf(1)) }
    var shown by mutableStateOf(true)
    rule.setContent { if (shown) ExportSheet(sessionId = sessionId, onBack = {}, onOpenBook = {}) }

    waitUntil(LOAD_TIMEOUT_MS) { nodes("export-start").isNotEmpty() }
    rule.onNodeWithTag("export-start").performClick()
    waitUntil(EXPORT_TIMEOUT_MS) { nodes("export-recognize-again").isNotEmpty() }
    val first = app.scanExports.current(sessionId) as ExportProgress.Done
    val bookId = first.result.bookId!!
    books += bookId
    assertEquals(1, first.result.failedPages)
    val note = context.getString(R.string.scan_recognition_failed_retry_note_book)
    assertTrue(rule.onAllNodes(hasText(note)).fetchSemanticsNodes().isNotEmpty())
    // The finished scan offers no new PDF, so no note may ask for one.
    assertTrue(nodes("export-again").isEmpty())
    rule.onNodeWithTag("export-recognize-again").performScrollTo()
    screenshot("failed-note")

    // Memory is free again: the same page reads now.
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(ok("Bir", "sayfa")), 1 to scripted(ok("İki", "sayfa")))) }
    rule.onNodeWithTag("export-recognize-again").performClick()
    waitUntil(EXPORT_TIMEOUT_MS) {
      (app.scanExports.current(sessionId) as? ExportProgress.Done)?.result?.failedPages == 0 && nodes("export-done").isNotEmpty()
    }
    val again = (app.scanExports.current(sessionId) as ExportProgress.Done).result
    assertEquals(bookId, again.bookId)
    assertEquals(2, again.searchablePages)
    assertTrue(nodes("export-recognize-again").isEmpty())
    assertTrue("İki sayfa" in pageText(bookId, 1, "tr").lines.joinToString(" ") { it.text })
    rule.onNodeWithTag("export-done").performScrollTo()
    screenshot("read-again")
    shown = false
  }

  /**
   * A library book whose page failed to be recognized, opened later in the reader: the reader's
   * note offers to read the page again, and once it is read the note goes and the page has text.
   */
  @Test
  fun failedPageIsRecognizedAgainFromTheReader() {
    val sessionId = newSession(2)
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(ok("Bir", "sayfa"))), failEngine = setOf(1)) }
    val bookId = export(sessionId).result.bookId!!

    showReader(bookId)
    waitUntil(LOAD_TIMEOUT_MS) { nodes("failed-pages-recognize").isNotEmpty() }
    val note = context.resources.getQuantityString(R.plurals.scan_failed_pages_note, 1, 1)
    assertTrue(rule.onAllNodes(hasText(note)).fetchSemanticsNodes().isNotEmpty())
    screenshot("reader-failed-note")

    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(ok("Bir", "sayfa")), 1 to scripted(ok("İki", "sayfa")))) }
    rule.onNodeWithTag("failed-pages-recognize").performClick()
    waitUntil(EXPORT_TIMEOUT_MS) {
      (app.scanExports.current(sessionId) as? ExportProgress.Done)?.result?.failedPages == 0 && nodes("failed-pages-note").isEmpty()
    }
    assertTrue("İki sayfa" in pageText(bookId, 1, "tr").lines.joinToString(" ") { it.text })
    screenshot("reader-read-again")
  }

  private fun screenshot(name: String) {
    rule.waitForIdle()
    val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
    val dir = File(context.getExternalFilesDir(null), "t13").apply { mkdirs() }
    File(dir, "$name-${shot.width}x${shot.height}.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  @Test
  fun processDeathKeepsDraft() {
    // A process killed mid-export leaves the session EXPORTING and a partial PDF; the next start
    // repairs it (here called directly, as the app does at startup).
    val sessionId = newSession(2)
    runBlocking {
      repo.setState(sessionId, ScanState.EXPORTING)
      File(repo.files.sessionDir(sessionId), "out.pdf.part").writeText("%PDF-1.7 partial")

      // The repair resets every EXPORTING session in the shared database, so a session another test
      // left exporting counts too; this session's own state is checked below.
      assertTrue(repo.recoverInterrupted() >= 1)

      assertEquals(ScanState.DRAFT.name, repo.session(sessionId)?.state)
      assertEquals(2, repo.pages(sessionId).size)
      assertFalse(File(repo.files.sessionDir(sessionId), "out.pdf.part").exists())
    }
    // The restored draft exports as usual.
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(ok("Bir", "sayfa")), 1 to scripted(ok("İki", "sayfa")))) }
    assertEquals(2, export(sessionId).result.searchablePages)
  }

  @Test
  fun selectionComesFromTextLayer() {
    val sessionId = newSession(1)
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(ok("Bugün", "sabah", "çarşıya", "gittik.")))) }
    val bookId = export(sessionId).result.bookId!!

    val extracted = pageText(bookId, 0, "tr")
    assertTrue(extracted.lines.joinToString(" ") { it.text }.contains("çarşıya"))

    showReader(bookId)
    waitUntil { rule.flowSentences().isNotEmpty() }
    val sentence = rule.flowSentences().first()
    rule.clickFlowSentence(sentence.id)
    waitUntil { nodes("highlight-0-0", unmerged = true).isNotEmpty() }
    assertEquals(SENTENCE, sentence.text.trim())
    assertEquals(extracted.lines.joinToString(" ") { it.text }, sentence.text.trim())
  }

  @Test
  fun rtlLineReadsInLogicalOrder() {
    val sessionId = newSession(1)
    val line = listOf("كتاب" to WordLevel.OK, "سنة" to WordLevel.OK, "1290" to WordLevel.OK)
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to scripted(line, direction = TextDirection.RTL))) }

    val bookId = export(sessionId).result.bookId!!

    assertNotNull(bookId)
    assertEquals(listOf("كتاب سنة 1290"), pageText(bookId, 0, "ar").lines.map { it.text })
  }

  private companion object {
    const val SENTENCE = "Bugün sabah çarşıya gittik."
    const val EXPORT_TIMEOUT_MS = 120_000L
    const val LOAD_TIMEOUT_MS = 30_000L
    const val TIMEOUT_MS = 30_000L
    const val POLL_MS = 50L
    const val SINK_SECONDS = 10
  }
}
