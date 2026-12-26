package dev.davidv.translator.library.ottoman

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.hostLikeTheApp
import dev.davidv.translator.library.scan.capture.CameraGate
import dev.davidv.translator.library.scan.capture.ScanCaptureScreen
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.editor.PageEditorScreen
import dev.davidv.translator.library.scan.export.ExportOptions
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.PdfType
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.review.ReviewScreen
import dev.davidv.translator.library.scan.review.ReviewViewModel
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.scan.testing.ScriptedRecognizer
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
 * Ottoman scanning on a device. The PDF test runs the packaged native scan engine and PDF writer:
 * a synthetic page photo is processed, "recognized" by a [ScriptedRecognizer] standing in for the
 * Ottoman printed recognizer (no OCR model is needed), written with its right-to-left text layer,
 * imported and read back through MuPDF. The scanner screen tests use [FakeScanEngine].
 */
@RunWith(AndroidJUnit4::class)
class OttomanScanEndToEndTest {
  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val repo = app.scanRepository
  private val sessions = mutableListOf<String>()
  private val books = mutableListOf<String>()
  private val temp = mutableListOf<File>()
  private lateinit var draftsBefore: Set<String>

  @Before
  fun setUp() {
    compose.hostLikeTheApp()
    app.scanEngineOverride = null
    runBlocking { repo.awaitStartupRepair() }
    draftsBefore = drafts().toSet()
  }

  @After
  fun tearDown() {
    app.scanEngineOverride = null
    app.ottomanScanRecognizerOverride = null
    runBlocking {
      sessions.forEach { app.scanExports.cancel(it) }
      sessions.forEach { repo.deleteDraft(it) }
      (drafts() - draftsBefore).forEach { repo.deleteDraft(it) }
      books.forEach { app.library.delete(it) }
    }
    temp.forEach { it.delete() }
  }

  // ---- fixtures ----------------------------------------------------------------------------

  private fun drafts(): List<String> =
    runBlocking { repo.observeDrafts().first().filter { it.state == ScanState.DRAFT.name }.map { it.id } }

  /** A light sheet with dark bars where text would be, on a dark desk. */
  private fun pagePhoto(name: String): File {
    val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(60, 45, 35))
    canvas.drawRect(420f, 90f, 1180f, 1110f, Paint().apply { color = Color.rgb(245, 243, 236) })
    val ink = Paint().apply { color = Color.rgb(30, 30, 30) }
    var y = 160f
    while (y < 1040f) {
      canvas.drawRect(480f, y, 1100f, y + 14f, ink)
      y += 36f
    }
    return File(context.cacheDir, name).apply {
      outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
      temp += this
    }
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

  /** One right-to-left line of [words] in reading order on a 1000 x 1400 px page, laid out from the right edge. */
  private fun ottomanPage(vararg words: String): RecognizedPage {
    var right = 900f
    val recognized =
      words.map { text ->
        val width = 40f * text.length
        RecognizedWord(text, quad(right - width, 120f, width, 50f), 0.9f, WordLevel.OK).also { right -= width + 30f }
      }
    return RecognizedPage(
      recognizerId = "ottoman-print",
      recognizerVersion = "scripted-1",
      width = 1000u,
      height = 1400u,
      lines = listOf(RecognizedLine(recognized, TextDirection.RTL, "arabic", 0.9f, quad(right, 120f, 900f - right, 50f))),
    )
  }

  /** Answers the photo picker with [uris]. */
  private class PickerRegistry(
    private val uris: List<Uri>,
  ) : ActivityResultRegistry() {
    override fun <I, O> onLaunch(
      requestCode: Int,
      contract: ActivityResultContract<I, O>,
      input: I,
      options: ActivityOptionsCompat?,
    ) {
      dispatchResult(requestCode, if (contract is ActivityResultContracts.PickMultipleVisualMedia) uris else null)
    }
  }

  private val grantedGate: CameraGate = { modifier, _, content -> Box(modifier) { content() } }

  private fun showScanner(registry: ActivityResultRegistry? = null) {
    compose.setContent {
      val owner =
        registry?.let {
          object : ActivityResultRegistryOwner {
            override val activityResultRegistry = it
          }
        }
      MaterialTheme {
        if (owner != null) {
          CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { Scanner() }
        } else {
          Scanner()
        }
      }
    }
  }

  @Composable
  private fun Scanner() {
    ScanCaptureScreen(
      sessionId = null,
      onOpenEditor = null,
      onBack = {},
      initialKind = ScanKind.DOCUMENT,
      viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
      cameraGate = grantedGate,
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

  // ---- tests -------------------------------------------------------------------------------

  @Test
  fun ottomanScanBecomesHybridPdfWithLogicalOriginal() {
    val words = listOf("بو", "کتاب", "عثمانلیجه", "یازلمشدر")
    val sessionId =
      runBlocking {
        val created = repo.createSession(ScanKind.DOCUMENT, "Osmanlıca tarama", language = AppLanguages.OTTOMAN)
        sessions += created.id
        val photo = pagePhoto("ota-scan-page.jpg")
        assertTrue(repo.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) } is AddPageResult.Added)
        created.id
      }
    val printed = ScriptedRecognizer(mapOf(0 to ottomanPage(*words.toTypedArray())), id = "ottoman-print", version = "scripted-1")
    app.ottomanScanRecognizerOverride = { kind -> OttomanScan.recognizer(kind, printed) }

    assertTrue(
      app.scanExports.start(
        sessionId,
        ExportOptions("Osmanlıca tarama", QualityPreset.BALANCED, keepOriginals = false, addToLibrary = true, pdfType = PdfType.AUTO),
      ),
    )
    val end =
      runBlocking {
        withTimeout(
          EXPORT_TIMEOUT_MS,
        ) { app.scanExports.progress(sessionId).first { it is ExportProgress.Done || it is ExportProgress.Failed } }
      }
    assertTrue("export ended with $end", end is ExportProgress.Done)
    val bookId = (end as ExportProgress.Done).result.bookId!!.also { books += it }
    assertEquals(listOf(0), printed.calls)
    assertEquals(1, end.result.searchablePages)

    val meta = ScanOriginMeta.decode(runBlocking { app.library.book(bookId) }!!.originMeta)!!
    assertEquals(AppLanguages.OTTOMAN, meta.lang)
    assertEquals("ottoman-print", meta.recognizer)
    assertEquals(listOf(PdfPageMode.HYBRID.name), meta.pdfPages.map { it.mode })
    val settings = runBlocking { OkumaHaneDatabase.get(context).bookSettingsDao().get(bookId) }!!
    assertEquals(AppLanguages.OTTOMAN, settings.sourceLanguage)
    assertTrue(settings.translate)

    // MuPDF reads the right-to-left layer back in reading order: the Original layer's text.
    val extracted =
      runBlocking {
        app.bookText
          .pageTextSource(bookId)
          .pageText(0, AppLanguages.OTTOMAN, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
      }.lines.joinToString(" ") { it.text }
    var from = 0
    for (word in words) {
      val at = extracted.indexOf(word, from)
      assertTrue("'$word' after $from in '$extracted'", at >= from)
      from = at + word.length
    }
  }

  @Test
  fun languageChoicePersistsInDraft() {
    app.scanEngineOverride = FakeScanEngine()
    showScanner(PickerRegistry(listOf(Uri.fromFile(pagePhoto("ota-pick.jpg")))))

    compose.onNodeWithTag("scan-language-tr").assertIsDisplayed()
    compose.onNodeWithTag("scan-language-ota").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
    compose.onNodeWithTag("scan-gallery").performClick()

    waitUntil { (drafts() - draftsBefore).size == 1 }
    val draft = (drafts() - draftsBefore).single().also { sessions += it }
    assertEquals(AppLanguages.OTTOMAN, runBlocking { repo.session(draft) }!!.language)
    // Once a page is stored the language shows with the kind and cannot change.
    val label = context.getString(R.string.scan_kind_document) + " · " + context.getString(R.string.scan_language_ottoman)
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("scan-kind-label")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText(label).assertIsDisplayed()
    compose.onNodeWithTag("scan-language-ota").assertDoesNotExist()
  }

  @Test
  fun rikaNoteShownForOttomanHandwriting() {
    app.scanEngineOverride = FakeScanEngine()
    showScanner()

    compose.onNodeWithTag("scan-ota-rika-note").assertDoesNotExist()
    compose.onNodeWithTag("scan-kind-handwriting").performClick()
    compose.onNodeWithTag("scan-ota-rika-note").assertDoesNotExist()
    compose.onNodeWithTag("scan-language-ota").performClick()
    compose.onNodeWithText(context.getString(R.string.scan_ota_rika_note)).assertIsDisplayed()
    compose.onNodeWithTag("scan-ota-rika-details").assertHeightIsAtLeast(48.dp).performClick()
    compose.onNodeWithText(context.getString(R.string.scan_ota_rika_details)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.common_ok)).performClick()
    // Printed Ottoman has a recognizer, which reads no handwriting: the document kind says so.
    compose.onNodeWithTag("scan-kind-document").performClick()
    compose.onNodeWithTag("scan-ota-rika-note").assertDoesNotExist()
    compose.onNodeWithText(context.getString(R.string.scan_ota_print_note)).assertIsDisplayed()
    compose.onNodeWithTag("scan-ota-print-details").assertHeightIsAtLeast(48.dp).performClick()
    compose.onNodeWithText(context.getString(R.string.scan_ota_print_details)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.common_ok)).performClick()
    // Turkish documents need no such note.
    compose.onNodeWithTag("scan-language-tr").performClick()
    compose.onNodeWithTag("scan-ota-print-note").assertDoesNotExist()
  }

  /** Saves what the screen shows as [name].png under the app's files, when the run asks for tour shots. */
  private fun shot(name: String) {
    if (InstrumentationRegistry.getArguments().getString("tourShots") != "1") return
    compose.waitForIdle()
    val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
    val dir = File(context.getExternalFilesDir(null), "tour").apply { mkdirs() }
    File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  @Test
  fun ottomanHandwritingTextIsTypedInReviewAndReachesTheBook() {
    // ایجون is typed as the recognizer would misread ایچون "için"; the user's Ottoman words hold ایچون.
    val misread = "ایجون"
    val known = "ایچون"
    val first = listOf("بو", "دفتر", misread)
    val second = listOf("عثمانلیجه", "یازلمشدر")
    val sessionId =
      runBlocking {
        val created = repo.createSession(ScanKind.HANDWRITING, "Osmanlıca defter", language = AppLanguages.OTTOMAN)
        sessions += created.id
        val photo = pagePhoto("ota-handwriting-page.jpg")
        assertTrue(repo.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) } is AddPageResult.Added)
        created.id
      }
    val wordsBefore = runBlocking { OkumaHaneDatabase.get(context).otaUserLexiconDao().all() }.map { it.form }.toSet()
    runBlocking { app.ottomanScanWords.add(known, UserLexicon.SOURCE_ADDED) }
    try {
      assertTrue(
        app.scanExports.start(
          sessionId,
          // The scan is kept, so its pages can be reviewed after the book is made.
          ExportOptions("Osmanlıca defter", QualityPreset.BALANCED, keepOriginals = true, addToLibrary = true, pdfType = PdfType.AUTO),
        ),
      )
      val end =
        runBlocking {
          withTimeout(EXPORT_TIMEOUT_MS) {
            app.scanExports.progress(sessionId).first { it is ExportProgress.Done || it is ExportProgress.Failed }
          }
        }
      assertTrue("export ended with $end", end is ExportProgress.Done)
      val bookId = (end as ExportProgress.Done).result.bookId!!.also { books += it }
      // No recognizer reads Ottoman handwriting: the page is an image.
      assertEquals(0, end.result.searchablePages)

      var closed = false
      compose.setContent {
        MaterialTheme {
          ReviewScreen(
            sessionId = sessionId,
            startPage = 0,
            onBack = { closed = true },
            viewModel = viewModel(key = "review-$sessionId", factory = ReviewViewModel.factory(sessionId, 0)),
          )
        }
      }
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("review-type-field")).fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithTag("review-type-note").assertIsDisplayed()
      shot("20-review-type-empty")
      compose.onNodeWithTag("review-type-field").performTextInput(first.joinToString(" ") + "\n" + second.joinToString(" "))
      // Save waits for the page image's size.
      compose.waitUntil(TIMEOUT_MS) {
        compose.onAllNodes(hasTestTag("review-type-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
      }
      shot("21-review-type-filled")
      compose.onNodeWithTag("review-type-save").performScrollTo().performClick()
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("review-word-0-0")).fetchSemanticsNodes().isNotEmpty() }

      // The word chips flow from the right: the first word in reading order is the rightmost.
      val firstChip = compose.onNodeWithTag("review-word-0-0").fetchSemanticsNode().boundsInRoot
      val secondChip = compose.onNodeWithTag("review-word-0-1").fetchSemanticsNode().boundsInRoot
      assertTrue("$firstChip vs $secondChip", firstChip.left > secondChip.left)
      shot("22-review-typed-rtl")

      // The misread word offers the user's Ottoman word.
      compose.onNodeWithTag("review-word-0-2").performClick()
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("review-suggestion-$known")).fetchSemanticsNodes().isNotEmpty() }
      shot("23-review-suggestion")
      compose.onNodeWithTag("review-suggestion-$known").performClick()
      compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasText(known)).fetchSemanticsNodes().isNotEmpty() }
      // On a short phone screen the second line is below the text pane's visible part, out of the
      // lazily composed list until it is scrolled to.
      compose.onNodeWithTag("review-lines").performScrollToNode(hasTestTag("review-edit-1"))
      compose.onNodeWithTag("review-edit-1").performClick()
      compose.onNodeWithTag("review-line-field-1").assertIsDisplayed()
      shot("24-review-line-editor")
      compose.onNodeWithTag("review-line-cancel-1").performClick()

      // "Update PDF" writes the typed text into the book, read back in reading order.
      compose.onNodeWithTag("review-update-pdf").performClick()
      compose.waitUntil(EXPORT_TIMEOUT_MS) { closed }
      val extracted =
        runBlocking {
          app.bookText
            .pageTextSource(bookId)
            .pageText(0, AppLanguages.OTTOMAN, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
        }.lines.joinToString(" ") { it.text }
      var from = 0
      for (word in listOf("بو", "دفتر", known) + second) {
        val at = extracted.indexOf(word, from)
        assertTrue("'$word' after $from in '$extracted'", at >= from)
        from = at + word.length
      }
      // The word went to the Ottoman lexicon, never to the Turkish handwriting dictionary.
      assertTrue(runBlocking { app.handwritingWords.all() }.none { it == known || it == misread })
    } finally {
      runBlocking {
        val dao = OkumaHaneDatabase.get(context).otaUserLexiconDao()
        dao.all().map { it.form }.filter { it !in wordsBefore }.forEach { dao.deleteWithoutReading(it) }
      }
    }
  }

  @Test
  fun typedOttomanTextStaysWhenThePageIsTurnedInTheEditor() {
    val words = listOf("بو", "دفتر", "عثمانلیجه")
    val sessionId =
      runBlocking {
        val created = repo.createSession(ScanKind.HANDWRITING, "Osmanlıca defter", language = AppLanguages.OTTOMAN)
        sessions += created.id
        val photo = pagePhoto("ota-handwriting-turn.jpg")
        assertTrue(repo.addCapturedPage(created.id) { photo.copyTo(it, overwrite = true) } is AddPageResult.Added)
        created.id
      }
    // A PDF that is not added to the library makes the processed page and leaves the scan a draft.
    assertTrue(
      app.scanExports.start(
        sessionId,
        ExportOptions("Osmanlıca defter", QualityPreset.BALANCED, keepOriginals = true, addToLibrary = false, pdfType = PdfType.AUTO),
      ),
    )
    runBlocking {
      withTimeout(
        EXPORT_TIMEOUT_MS,
      ) { app.scanExports.progress(sessionId).first { it is ExportProgress.Done || it is ExportProgress.Failed } }
    }
    compose.waitUntil(EXPORT_TIMEOUT_MS) { runBlocking { repo.session(sessionId) }?.state == ScanState.DRAFT.name }
    app.scanExports.clear(sessionId)

    var screen by mutableStateOf("review-1")
    compose.setContent {
      MaterialTheme {
        if (screen == "editor") {
          PageEditorScreen(sessionId = sessionId, onAddCapture = {}, onAddGallery = {}, onExport = null)
        } else {
          ReviewScreen(
            sessionId = sessionId,
            startPage = 0,
            onBack = {},
            viewModel = viewModel(key = "$screen-$sessionId", factory = ReviewViewModel.factory(sessionId, 0)),
          )
        }
      }
    }
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("review-type-field")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag("review-type-field").performTextInput(words.joinToString(" "))
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("review-type-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    // The typing editor scrolls; with the keyboard open on a short landscape window Save sits below
    // the visible part.
    compose.onNodeWithTag("review-type-save").performScrollTo().performClick()
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("review-word-0-0")).fetchSemanticsNodes().isNotEmpty() }
    shot("30-typed-before-turn")
    val typed = runBlocking { repo.pages(sessionId).single() }
    assertEquals(ReviewState.REVIEWED.name, typed.reviewState)

    // The reader turns the page a quarter in the editor; the scanner makes a new, turned image.
    screen = "editor"
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("editor-rotate") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag("editor-rotate").performClick()
    compose.waitUntil(EXPORT_TIMEOUT_MS) {
      runBlocking { repo.page(typed.id) }!!.let { it.processedVersion > typed.processedVersion && it.processedName != null }
    }
    shot("31-editor-turned")
    val turned = runBlocking { repo.page(typed.id) }!!
    assertEquals(1, turned.rotation)
    assertEquals(ScanFiles.recognitionName(turned.id, turned.processedVersion), turned.recognitionName)
    assertEquals(ReviewState.REVIEWED.name, turned.reviewState)
    // The typed rows lie on the turned image: the page is as large as the new image.
    val session = runBlocking { repo.session(sessionId) }!!
    val stored = RecognizedPageJson.decode(repo.files.recognition(session, turned.recognitionName!!).readText())
    val image = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(repo.files.processed(sessionId, turned.processedName!!).path, image)
    assertEquals(image.outWidth to image.outHeight, stored.width.toInt() to stored.height.toInt())
    assertEquals(words, stored.lines.flatMap { line -> line.words.map { it.text } })

    // Review shows the typed words again, and the book's PDF carries them in reading order.
    screen = "review-2"
    compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(hasTestTag("review-word-0-0")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText(words[0]).assertIsDisplayed()
    shot("32-review-after-turn")
    app.scanExports.clear(sessionId)
    assertTrue(
      app.scanExports.start(
        sessionId,
        ExportOptions("Osmanlıca defter", QualityPreset.BALANCED, keepOriginals = true, addToLibrary = true, pdfType = PdfType.AUTO),
      ),
    )
    val end =
      runBlocking {
        withTimeout(
          EXPORT_TIMEOUT_MS,
        ) { app.scanExports.progress(sessionId).first { it is ExportProgress.Done || it is ExportProgress.Failed } }
      }
    assertTrue("export ended with $end", end is ExportProgress.Done)
    val bookId = (end as ExportProgress.Done).result.bookId!!.also { books += it }
    assertEquals(1, end.result.searchablePages)
    val extracted =
      runBlocking {
        app.bookText
          .pageTextSource(bookId)
          .pageText(0, AppLanguages.OTTOMAN, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
      }.lines.joinToString(" ") { it.text }
    var from = 0
    for (word in words) {
      val at = extracted.indexOf(word, from)
      assertTrue("'$word' after $from in '$extracted'", at >= from)
      from = at + word.length
    }
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
    const val EXPORT_TIMEOUT_MS = 120_000L
  }
}
