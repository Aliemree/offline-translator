package dev.davidv.translator.library.scan

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.ExportSheet
import dev.davidv.translator.library.scan.export.ExportViewModel
import dev.davidv.translator.library.scan.export.PageImageShare
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.ui.LibraryScreen
import dev.davidv.translator.library.ui.LibraryViewModel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.ColorMode
import uniffi.bindings.ProcessRequest
import java.io.File

/**
 * The image PDF export on a device with the packaged native engine: synthetic page photos (a
 * light sheet with dark text lines on a dark desk, drawn on a Canvas) are processed, written,
 * checked and imported through the export screen and [TranslatorApplication.scanExports].
 */
@RunWith(AndroidJUnit4::class)
class ScanImagePdfEndToEndTest {
  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val repo = app.scanRepository
  private val sessions = mutableListOf<String>()
  private val books = mutableListOf<String>()
  private val temp = mutableListOf<File>()

  @Before
  fun setUp() {
    app.scanEngineOverride = null
    runBlocking { repo.awaitStartupRepair() }
  }

  @After
  fun tearDown() {
    runBlocking {
      sessions.forEach { app.scanExports.cancel(it) }
      sessions.forEach { repo.deleteDraft(it) }
      books.forEach { app.library.delete(it) }
    }
    temp.forEach { it.delete() }
  }

  // ---- fixtures ----------------------------------------------------------------------------

  private fun pagePhoto(index: Int): File {
    val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(60, 45, 35))
    canvas.drawRect(420f, 90f, 1180f, 1110f, Paint().apply { color = Color.rgb(245, 243, 236) })
    val ink = Paint().apply { color = Color.rgb(30, 30, 30) }
    var y = 160f + index * 6
    while (y < 1040f) {
      var x = 480f
      var word = 0
      while (x < 1120f) {
        val width = 30f + ((word * 37 + index * 11) % 70)
        canvas.drawRect(x, y, minOf(x + width, 1120f), y + 14f, ink)
        x += width + 18f
        word++
      }
      y += 36f
    }
    return File(context.cacheDir, "e2e-page-$index.jpg").apply {
      outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
      temp += this
    }
  }

  private fun newSession(pages: Int): String =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Uçtan uca tarama")
      sessions += session.id
      repeat(pages) { index ->
        val photo = pagePhoto(index)
        val added = repo.addCapturedPage(session.id) { photo.copyTo(it, overwrite = true) }
        assertTrue("page $index: $added", added is AddPageResult.Added)
      }
      session.id
    }

  private fun awaitDone(sessionId: String): ExportProgress.Done =
    runBlocking {
      withTimeout(EXPORT_TIMEOUT_MS) {
        app.scanExports
          .progress(sessionId)
          .first { it is ExportProgress.Done || it is ExportProgress.Failed }
      }
    }.let { progress ->
      assertTrue("export ended with $progress", progress is ExportProgress.Done)
      (progress as ExportProgress.Done).also { done -> done.result.bookId?.let { books += it } }
    }

  // ---- tests -------------------------------------------------------------------------------

  @Test
  fun imagePdfEntersLibraryAndOpensInReader() {
    val sessionId = newSession(3)
    val showLibrary = mutableStateOf(false)
    compose.setContent {
      if (showLibrary.value) {
        LibraryScreen(
          viewModel = androidx.lifecycle.viewmodel.compose.viewModel<LibraryViewModel>(factory = LibraryViewModel.factory()),
          onOpenBook = {},
          onBack = {},
        )
      } else {
        ExportSheet(sessionId = sessionId, onBack = {}, onOpenBook = {})
      }
    }
    compose.waitUntil(LOAD_TIMEOUT_MS) { exists("export-start") }
    compose.onNodeWithTag("export-start").performClick()

    val done = awaitDone(sessionId)
    compose.waitUntil(LOAD_TIMEOUT_MS) { exists("export-done") }
    assertNotNull(done.result.bookId)
    val bookId = done.result.bookId!!
    val book = runBlocking { app.library.book(bookId) }!!
    assertEquals(BookOrigin.SCAN.dbValue, book.origin)
    assertEquals(3, book.pageCount)
    assertTrue(app.library.bookFile(book).isFile)
    // Without kept originals the finished session is gone with its files.
    assertNull(runBlocking { repo.session(sessionId) })
    assertFalse(repo.files.sessionDir(sessionId).exists())

    // Every page of the book opens and renders content, as the reader draws it.
    val opened = runBlocking { app.library.open(bookId) }
    assertTrue("open result $opened", opened is PdfOpenResult.Opened)
    (opened as PdfOpenResult.Opened).document.use { document ->
      assertEquals(3, document.pageCount)
      for (index in 0 until 3) {
        val page = runBlocking { document.renderPage(index, 300) }
        assertTrue("page $index is blank", hasDarkAndLight(page))
        page.recycle()
      }
    }

    // The library card marks the book as a scan, in words for TalkBack too.
    // Opening the book puts it first in the library, where the card is on screen.
    runBlocking { app.library.markOpened(bookId) }
    showLibrary.value = true
    compose.waitUntil(LOAD_TIMEOUT_MS) { exists("library-item-$bookId") }
    compose.onNode(
      hasTestTag("library-origin-scan") and hasAnyAncestor(hasTestTag("library-item-$bookId")),
      useUnmergedTree = true,
    ).assertExists()
    compose
      .onAllNodesWithContentDescription(context.getString(R.string.library_origin_scan), useUnmergedTree = true)
      .fetchSemanticsNodes()
      .let { assertTrue(it.isNotEmpty()) }
  }

  @Test
  fun rotationDuringExportKeepsProgress() {
    val sessionId = newSession(6)
    val before = runBlocking { app.library.observeBooks().first() }.map { it.book.id }.toSet()
    // The screen that started the export is gone (as on rotation) while the export runs.
    val first = viewModel(sessionId)
    runBlocking { first.state.filterIsInstanceLoaded() }
    first.start()
    runBlocking {
      withTimeout(LOAD_TIMEOUT_MS) { app.scanExports.progress(sessionId).filterIsInstance<ExportProgress.Page>().first { it.total > 0 } }
    }
    assertTrue(app.scanExports.isRunning(sessionId))
    first.clearForTest()

    // The recreated screen shows the same export and its end.
    val second = viewModel(sessionId)
    val done = awaitDone(sessionId)
    runBlocking { withTimeout(LOAD_TIMEOUT_MS) { second.state.first { it.progress is ExportProgress.Done } } }
    val after = runBlocking { app.library.observeBooks().first() }.map { it.book.id }.toSet()
    assertEquals(setOf(done.result.bookId), after - before)
    assertEquals(6, done.result.pageCount)
    second.clearForTest()
  }

  @Test
  fun shareProducesMetadataFreeJpeg() {
    val photo = pagePhoto(0)
    ExifInterface(photo.path).apply {
      setAttribute(ExifInterface.TAG_MAKE, "Make Co")
      setAttribute(ExifInterface.TAG_MODEL, "Model X")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE, "41/1,0/1,0/1")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
      saveAttributes()
    }
    val processed = File(context.cacheDir, "e2e-processed.jpg").also { temp += it }
    val quad =
      uniffi.translator_align.DocumentQuad(
        uniffi.translator_align.DocumentPoint(420f, 90f),
        uniffi.translator_align.DocumentPoint(1180f, 90f),
        uniffi.translator_align.DocumentPoint(1180f, 1110f),
        uniffi.translator_align.DocumentPoint(420f, 1110f),
      )
    app.scanEngine.processPage(
      ProcessRequest(photo.path, quad, 0u, ColorMode.GRAY, dev.davidv.translator.library.scan.session.FilterJson.DEFAULT, processed.path),
      app.scanEngine.newCancelToken(),
    )

    val shareDir = File(context.cacheDir, "okumahane-tmp/share")
    val shared = PageImageShare.prepare(processed, shareDir, 1)
    temp += shared

    val exif = ExifInterface(shared.path)
    for (tag in listOf(ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LONGITUDE)) {
      assertNull(tag, exif.getAttribute(tag))
    }
    assertNull(exif.latLong)
    // The share goes through the app's file provider, which covers the share directory.
    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", shared)
    assertEquals("content", uri.scheme)
    context.contentResolver.openInputStream(uri)!!.use { assertTrue(it.read() >= 0) }
  }

  @Test
  fun saveAsUsesSafOnly() {
    val sessionId = newSession(2)
    val ownedBefore = ownSharedFiles()
    val externalBefore = externalAppFiles()
    val model = viewModel(sessionId)
    runBlocking { model.state.filterIsInstanceLoaded() }
    model.setAddToLibrary(false)
    model.start()
    val done = awaitDone(sessionId)
    assertNull(done.result.bookId)
    runBlocking { withTimeout(LOAD_TIMEOUT_MS) { model.state.first { it.progress is ExportProgress.Done } } }

    // The system file picker hands back a document; a file URI stands in for it here.
    val chosen = File(context.cacheDir, "e2e-chosen.pdf").also { temp += it }
    model.saveTo(Uri.fromFile(chosen))
    runBlocking { withTimeout(LOAD_TIMEOUT_MS) { model.message.first { it != null } } }
    assertEquals(R.string.scan_export_saved, model.message.value)
    assertTrue(chosen.readBytes().copyOfRange(0, 5).contentEquals("%PDF-".toByteArray()))
    assertEquals(done.result.pdf.length(), chosen.length())
    // Nothing was written to shared storage or the app's external directory by the save.
    assertEquals(ownedBefore, ownSharedFiles())
    assertEquals(externalBefore, externalAppFiles())
    assertEquals(ScanState.DRAFT.name, runBlocking { repo.session(sessionId) }!!.state)
    model.clearForTest()
  }

  // ---- helpers -----------------------------------------------------------------------------

  private fun viewModel(sessionId: String): ExportViewModel {
    val made =
      ExportViewModel(
        sessionId = sessionId,
        repo = repo,
        engine = app.scanEngine,
        heavy = HeavyWorkQueue(),
        runner = app.scanExports,
        resolver = context.contentResolver,
        shareDir = File(context.cacheDir, "okumahane-tmp/share"),
        savedState = SavedStateHandle(),
      )
    // Owned by a store of its own, so clearing the store ends it as a destroyed screen does.
    val store = ViewModelStore()
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = made as T
      }
    ViewModelProvider(store, factory)[ExportViewModel::class.java]
    stores[made] = store
    return made
  }

  private val stores = HashMap<ExportViewModel, ViewModelStore>()

  /** Ends the view model's scope, as its screen being destroyed does. */
  private fun ExportViewModel.clearForTest() {
    stores.remove(this)?.clear()
  }

  private fun exists(tag: String): Boolean = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

  private suspend fun kotlinx.coroutines.flow.StateFlow<dev.davidv.translator.library.scan.export.ExportUiState>.filterIsInstanceLoaded() {
    withTimeout(LOAD_TIMEOUT_MS) { first { it.loaded } }
  }

  /** Names of shared-storage files this app owns, by MediaStore; empty before API 29. */
  private fun ownSharedFiles(): Set<String> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptySet()
    val names = HashSet<String>()
    context.contentResolver
      .query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
        "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
        arrayOf(context.packageName),
        null,
      )?.use { cursor ->
        while (cursor.moveToNext()) names += cursor.getString(0)
      }
    return names
  }

  private fun externalAppFiles(): Set<String> =
    context
      .getExternalFilesDir(null)
      ?.walkTopDown()
      ?.filter { it.isFile }
      ?.map { it.path }
      ?.toSet()
      .orEmpty()

  private fun hasDarkAndLight(bitmap: Bitmap): Boolean {
    var dark = false
    var light = false
    for (y in 0 until bitmap.height step 4) {
      for (x in 0 until bitmap.width step 4) {
        val pixel = bitmap.getPixel(x, y)
        val level = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3
        if (level < 90) dark = true
        if (level > 200) light = true
      }
    }
    return dark && light
  }

  private companion object {
    const val EXPORT_TIMEOUT_MS = 120_000L
    const val LOAD_TIMEOUT_MS = 30_000L
  }
}
