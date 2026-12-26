package dev.davidv.translator.library.scan

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.hostLikeTheApp
import dev.davidv.translator.library.reader.ForcedSize
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderUiState
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.reader.flowSentences
import dev.davidv.translator.library.scan.export.ExportOptions
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.PdfType
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.review.ReviewScreen
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanFiles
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
import uniffi.bindings.textModeFont
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File

/**
 * Handwriting scans end to end on a device with the packaged native engine: synthetic page
 * photos are processed by the real scan engine and "recognized" by a [ScriptedRecognizer] whose
 * result carries words to check and an unreadable word, as the handwriting recognizer gives them.
 * The book is written by the real PDF writer, read back through MuPDF, reviewed on the review
 * screen and written again in place.
 */
@RunWith(AndroidJUnit4::class)
class HandwritingEndToEndTest {
  @get:Rule
  val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val repo = app.scanRepository
  private val books = mutableListOf<String>()
  private val temp = mutableListOf<File>()
  private val stores = mutableListOf<ViewModelStore>()
  private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  @Before
  fun setUp() {
    rule.hostLikeTheApp()
    app.scanEngineOverride = null
    runBlocking { repo.awaitStartupRepair() }
    ReaderPreferences(context).nightMode = false
  }

  @After
  fun tearDown() {
    app.scanRecognizerOverride = null
    stores.forEach { it.clear() }
    runBlocking { books.forEach { app.library.delete(it) } }
    temp.forEach { it.delete() }
  }

  // ---- fixtures ----------------------------------------------------------------------------

  /** A light sheet with dark strokes where the handwriting would be, on a dark desk. */
  private fun pagePhoto(index: Int): File {
    val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(60, 45, 35))
    canvas.drawRect(420f, 90f, 1180f, 1110f, Paint().apply { color = Color.rgb(245, 243, 236) })
    val ink = Paint().apply { color = Color.rgb(30, 30, 90) }
    var y = 170f + index * 8
    while (y < 1040f) {
      canvas.drawRect(480f, y, 1080f, y + 10f, ink)
      y += 44f
    }
    return File(context.cacheDir, "handwriting-page-$index.jpg").apply {
      outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
      temp += this
    }
  }

  private fun newSession(pages: Int): String =
    runBlocking {
      val created = repo.createSession(ScanKind.HANDWRITING, "Mektup")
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

  /** A 1000 x 1400 px scripted page, one line per entry of [lines]. */
  private fun scripted(vararg lines: List<Pair<String, WordLevel>>): RecognizedPage =
    RecognizedPage(
      recognizerId = "scripted",
      recognizerVersion = "1",
      width = 1000u,
      height = 1400u,
      lines =
        lines.mapIndexed { row, words ->
          val top = 120f + row * 70f
          var x = 100f
          val recognized =
            words.map { (text, level) ->
              val width = 30f * text.length.coerceAtLeast(2)
              val left = x
              x += width + 30f
              RecognizedWord(text, quad(left, top, width, 50f), if (level == WordLevel.OK) 0.95f else 0.3f, level)
            }
          RecognizedLine(recognized, TextDirection.LTR, "latin", 0.9f, quad(100f, top, 800f, 50f))
        },
    )

  /** The recognizer's reading: "annem" read as "anem" (to check) and an unreadable last word. */
  private val letter =
    scripted(
      listOf("Sevgili" to WordLevel.OK, "anem" to WordLevel.CHECK, "bugün" to WordLevel.OK, "??" to WordLevel.UNREADABLE),
    )

  private fun export(
    sessionId: String,
    type: PdfType = PdfType.AUTO,
    keepOriginals: Boolean = true,
    addToLibrary: Boolean = true,
  ): ExportProgress.Done {
    assertTrue(
      app.scanExports.start(
        sessionId,
        ExportOptions("Mektup", QualityPreset.BALANCED, keepOriginals = keepOriginals, addToLibrary = addToLibrary, pdfType = type),
      ),
    )
    return awaitDone(sessionId).also { done -> done.result.bookId?.let { if (addToLibrary) books += it } }
  }

  private fun awaitDone(sessionId: String): ExportProgress.Done {
    val end =
      runBlocking {
        withTimeout(EXPORT_TIMEOUT_MS) {
          app.scanExports.progress(sessionId).first { it is ExportProgress.Done || it is ExportProgress.Failed }
        }
      }
    assertTrue("export ended with $end", end is ExportProgress.Done)
    return end as ExportProgress.Done
  }

  private fun meta(bookId: String) = ScanOriginMeta.decode(runBlocking { app.library.book(bookId) }!!.originMeta)!!

  private fun pageText(
    bookId: String,
    page: Int,
  ) = runBlocking { app.bookText.pageTextSource(bookId).pageText(page, "tr", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }

  private fun plain(bookId: String) = pageText(bookId, 0).lines.joinToString(" ") { it.text.trim() }

  private inline fun <reified T : ViewModel> provide(crossinline build: () -> T): T {
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
      }
    val store = ViewModelStore().also { stores += it }
    return ViewModelProvider(store, factory)[T::class.java]
  }

  private fun textModel(bookId: String): BookTextViewModel {
    val book = runBlocking { app.library.book(bookId) }!!
    return provide {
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
  }

  private fun untranslated(bookId: String) =
    runBlocking {
      OkumaHaneDatabase.get(
        context,
      ).bookSettingsDao().upsert(BookSettingsEntity(bookId, "tr", translate = false, viewMode = ViewMode.BOTH.name))
    }

  private fun nodes(tag: String) =
    rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag), useUnmergedTree = true).fetchSemanticsNodes()

  /**
   * Waits for [condition]; on a timeout it first saves what the screen showed, so an intermittent
   * failure can be told apart: a screenshot, whether the soft keyboard is up (window insets and
   * the input method service) and the focused node, all under `files/e2e-failures` and in logcat.
   */
  private fun waitUntil(
    timeoutMs: Long = TIMEOUT_MS,
    condition: () -> Boolean,
  ) {
    try {
      rule.waitUntil(timeoutMs, condition)
    } catch (timeout: ComposeTimeoutException) {
      dumpScreen()
      throw timeout
    }
  }

  private fun imeVisible(): Boolean {
    var visible = false
    rule.activityRule.scenario.onActivity {
      visible = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }
    return visible
  }

  private fun dumpScreen() {
    val dir = File(context.filesDir, "e2e-failures").apply { mkdirs() }
    val stamp = System.currentTimeMillis()
    runCatching {
      val shot = rule.onRoot().captureToImage().asAndroidBitmap()
      File(dir, "$stamp.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    val focused =
      runCatching {
        rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
          .fetchSemanticsNodes()
          .joinToString { it.config.getOrElseNullable(SemanticsProperties.TestTag) { null } ?: "node ${it.id}" }
      }.getOrElse { "unknown: ${it.message}" }
    val inputShown =
      runCatching {
        val out = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys input_method")
        val lines = ParcelFileDescriptor.AutoCloseInputStream(out).bufferedReader().use { it.readLines() }
        lines.filter { "mInputShown" in it }.joinToString { it.trim() }
      }.getOrElse { "unknown: ${it.message}" }
    val report = "imeVisible=${runCatching { imeVisible() }.getOrNull()} focused=[$focused] $inputShown"
    File(dir, "$stamp.txt").writeText(report)
    Log.e(TAG, "wait timed out: $report (screenshot ${dir.path}/$stamp.png)")
  }

  /**
   * Types [text] into the review's word field the way a reader does: tap, wait for the soft
   * keyboard, then write. Tapping "Apply" while the keyboard is still on its way could let it open
   * after the strip has closed it, which no reader can do. On a small display the field can start
   * below the text pane's visible part, or lie under the "Saved" snackbar of the last correction;
   * as a reader would, the snackbar is closed and the field scrolled into view first.
   */
  private fun writeWord(text: String) {
    closeSnackbar()
    rule.onNodeWithTag("review-word-field").performScrollTo().performClick()
    waitUntil { imeVisible() }
    rule.onNodeWithTag("review-word-field").performTextReplacement(text)
  }

  /** Closes a shown review snackbar with its close button. */
  private fun closeSnackbar() {
    val close =
      rule.onAllNodes(
        hasAnyAncestor(hasTestTag("review-snackbar")) and hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
      )
    if (close.fetchSemanticsNodes().isEmpty()) return
    close.onFirst().performClick()
    waitUntil { close.fetchSemanticsNodes().isEmpty() }
  }

  private fun paneText(): String = rule.flowSentences().joinToString(" ") { it.text.trim() }

  // ---- tests -------------------------------------------------------------------------------

  @Test
  fun unverifiedNoteInReaderAndPaneThenGoneAfterReview() {
    val sessionId = newSession(1)
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to letter)) }
    val bookId = export(sessionId).result.bookId!!
    assertEquals(listOf(PdfPageMode.HYBRID.name), meta(bookId).pdfPages.map { it.mode })
    assertFalse(meta(bookId).pdfPages.single().verified)
    runBlocking { app.library.savePosition(bookId, 0, 0.2f) }
    untranslated(bookId)

    val reader =
      provide {
        ReaderViewModel(
          bookId,
          app.library,
          app.bookText.documents,
          ReaderPreferences(context),
          SavedStateHandle(),
          persistScope,
          reviewSessionExists = { id -> runBlocking { repo.session(id) } != null },
        )
      }
    var reviewing by mutableStateOf<Pair<String, Int>?>(null)
    val texts = HashMap<Int, BookTextViewModel>()
    rule.setContent {
      MaterialTheme {
        val review = reviewing
        if (review == null) {
          // The reader is laid out as on a tablet held sideways, with page and pane side by side.
          ForcedSize(DpSize(1005.dp, 628.dp)) {
            ReaderScreen(
              reader,
              onBack = {},
              onRemoveFromLibrary = {},
              onOpenLanguageManager = {},
              onReview = { session, page -> reviewing = session to page },
              textViewModel = { id, _, _, revision -> texts.getOrPut(revision) { textModel(id) } },
            )
          }
        } else {
          // The review is typed with the soft keyboard, so it fills the display: on a small display
          // the scaled-down tablet window is a strip that the keyboard's inset would cover whole.
          ReviewScreen(
            sessionId = review.first,
            startPage = review.second,
            onBack = { reviewing = null },
          )
        }
      }
    }
    // Page and pane show the same page side by side: the note stands once, over the pane, with "Review".
    waitUntil { nodes("unverified-note").size == 1 }
    waitUntil { paneText().contains("Sevgili anem bugün") }
    rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "unverified-review")).onFirst().performClick()
    assertEquals(sessionId to 0, reviewing)

    // The review: correct the word to check and write the unreadable one, then update the PDF.
    waitUntil { nodes("review-next-flag").isNotEmpty() }
    rule.onNodeWithTag("review-next-flag").performClick()
    waitUntil { nodes("review-word-field").isNotEmpty() }
    writeWord("annem")
    rule.onNodeWithTag("review-word-apply").performClick()
    waitUntil { nodes("review-next-flag").isNotEmpty() }
    rule.onNodeWithTag("review-next-flag").performClick()
    waitUntil { nodes("review-word-field").isNotEmpty() }
    writeWord("geldik")
    rule.onNodeWithTag("review-word-apply").performClick()
    waitUntil { runBlocking { repo.pages(sessionId) }.single().reviewState == ReviewState.REVIEWED.name }
    // The update bar returns once the keyboard has closed after the last correction.
    waitUntil { nodes("review-update-pdf").isNotEmpty() }
    rule.onNodeWithTag("review-update-pdf").performClick()

    // Done: back in the reader, same book, same place, corrected text and no note.
    waitUntil(EXPORT_TIMEOUT_MS) { reviewing == null }
    waitUntil { (reader.state.value as? ReaderUiState.Ready)?.revision == 1 }
    waitUntil { paneText().contains("Sevgili annem bugün geldik") }
    waitUntil { nodes("unverified-note").isEmpty() }
    assertTrue(meta(bookId).pdfPages.single().verified)
    assertEquals(listOf(bookId), books)
    assertEquals(0, runBlocking { app.library.position(bookId) }!!.pageIndex)
    assertEquals(sessionId, meta(bookId).sessionId)
  }

  @Test
  fun rewriteReopensDocumentWithNewText() {
    val sessionId = newSession(2)
    app.scanRecognizerOverride = {
      ScriptedRecognizer(mapOf(0 to letter, 1 to scripted(listOf("İkinci" to WordLevel.OK, "sayfa" to WordLevel.OK))))
    }
    val bookId = export(sessionId).result.bookId!!
    assertTrue(plain(bookId).contains("Sevgili anem bugün"))
    val before = runBlocking { app.library.book(bookId) }!!

    // A correction stored by the review: page 0 now reads "annem" and is reviewed.
    runBlocking {
      val session = repo.session(sessionId)!!
      val row = repo.pages(sessionId)[0]
      val file = repo.files.recognition(session, row.recognitionName!!)
      // The stored words keep their boxes on the processed page; only the text and marks change.
      val stored = RecognizedPageJson.decode(file.readText())
      val corrected =
        stored.copy(
          lines =
            stored.lines.map { line ->
              line.copy(words = line.words.map { if (it.text == "anem") it.copy(text = "annem", level = WordLevel.OK) else it })
            },
        )
      file.writeText(RecognizedPageJson.encode(corrected))
      repo.updatePage(row.id) { it.copy(reviewState = ReviewState.REVIEWED.name) }
    }
    assertTrue(app.scanExports.startRewrite(sessionId))
    val done = awaitDone(sessionId)

    assertEquals(bookId, done.result.bookId)
    val after = runBlocking { app.library.book(bookId) }!!
    assertEquals(before.textRevision + 1, after.textRevision)
    assertEquals(2, after.pageCount)
    // The page text is read from the new file, not from the text stored for the old one.
    assertTrue(plain(bookId), plain(bookId).contains("Sevgili annem bugün"))
    assertEquals(listOf(true, false), meta(bookId).pdfPages.map { it.verified })
  }

  @Test
  fun textModePdfReadsVerifiedText() {
    assumeTrue("no permitted Text-mode font on this device", textModeFont() != null)
    val sessionId = newSession(1)
    val clean =
      scripted(listOf("Sevgili" to WordLevel.OK, "annem," to WordLevel.OK), listOf("çarşıya" to WordLevel.OK, "gittik." to WordLevel.OK))
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to clean)) }
    // A first PDF reads the page; the user then reviews it.
    export(sessionId, keepOriginals = false, addToLibrary = false)
    runBlocking {
      val row = repo.pages(sessionId).single()
      repo.updatePage(row.id) { it.copy(reviewState = ReviewState.REVIEWED.name) }
    }

    val bookId = export(sessionId, type = PdfType.TEXT).result.bookId!!

    val written = meta(bookId).pdfPages.single()
    assertEquals(PdfPageMode.TEXT.name, written.mode)
    assertTrue(written.verified)
    assertTrue(written.appendedOriginal)
    val book = runBlocking { app.library.book(bookId) }!!
    assertEquals(2, book.pageCount)
    assertEquals(book.pageCount, meta(bookId).pdfPageCount)
    // The Text page holds the verified words, in reading order, as real text.
    assertEquals("Sevgili annem, çarşıya gittik.", plain(bookId).replace(Regex("\\s+"), " "))
  }

  @Test
  fun keptOriginalsLiveUnderBooksOrig() {
    val sessionId = newSession(2)
    app.scanRecognizerOverride = { ScriptedRecognizer(mapOf(0 to letter)) }
    val bookId = export(sessionId).result.bookId!!

    val session = runBlocking { repo.session(sessionId) }!!
    assertEquals(ScanState.DONE.name, session.state)
    assertEquals(bookId, session.bookId)
    val kept = app.library.originalsDir(bookId)
    val names = kept.list().orEmpty().toSet()
    val pages = runBlocking { repo.pages(sessionId) }
    assertTrue(names.toString(), pages.all { it.originalName in names })
    assertTrue(names.toString(), names.any { it.startsWith(ScanFiles.RECOGNITION_PREFIX) })
    assertFalse(repo.files.sessionDir(sessionId).exists())

    // A rewrite reads them there, keeps them, and leaves no scratch file behind.
    assertTrue(app.scanExports.startRewrite(sessionId))
    awaitDone(sessionId)
    assertEquals(names, kept.list().orEmpty().toSet())
    assertTrue(File(context.cacheDir, "okumahane-tmp/rewrite").walkTopDown().none { it.isFile })
    assertFalse(repo.files.sessionDir(sessionId).exists())
  }

  private companion object {
    const val TAG = "HandwritingE2E"
    const val TIMEOUT_MS = 20_000L
    const val EXPORT_TIMEOUT_MS = 120_000L
  }
}
