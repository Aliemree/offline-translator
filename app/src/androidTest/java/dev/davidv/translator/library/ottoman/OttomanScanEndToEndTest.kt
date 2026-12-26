package dev.davidv.translator.library.ottoman

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.scan.capture.CameraGate
import dev.davidv.translator.library.scan.capture.ScanCaptureScreen
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.export.ExportOptions
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.PdfType
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.session.AddPageResult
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
  val compose = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val repo = app.scanRepository
  private val sessions = mutableListOf<String>()
  private val books = mutableListOf<String>()
  private val temp = mutableListOf<File>()
  private lateinit var draftsBefore: Set<String>

  @Before
  fun setUp() {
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
    // Printed Ottoman has a recognizer: no note.
    compose.onNodeWithTag("scan-kind-document").performClick()
    compose.onNodeWithTag("scan-ota-rika-note").assertDoesNotExist()
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
    const val EXPORT_TIMEOUT_MS = 120_000L
  }
}
