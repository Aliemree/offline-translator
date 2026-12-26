package dev.davidv.translator.library.scan.export

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.ottoman.OttomanScan
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.review.ReviewText
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakePdfWriter
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.scan.testing.ScriptedRecognizer
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.bindings.PdfPageMode
import uniffi.bindings.QualityPreset
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.ScanException
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Opens the fake writer's placeholder as a document with the page count of its first line. */
internal class PlaceholderOpener : PdfOpener {
  override suspend fun open(file: File): PdfOpenResult {
    val pages =
      file
        .readText()
        .lineSequence()
        .first()
        .substringAfter(' ')
        .toInt()
    return PdfOpenResult.Opened(PlaceholderHandle(pages))
  }
}

internal class PlaceholderHandle(
  override val pageCount: Int,
) : PdfDocumentHandle {
  override val pageSizes = List(pageCount) { PdfPageSize(595f, 842f) }

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(widthPx, widthPx * 4 / 3, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = Unit
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanExporterTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var booksDir: File
  private lateinit var repo: ScanRepository
  private lateinit var library: LibraryRepository
  private lateinit var engine: FakeScanEngine
  private lateinit var exporter: ScanExporter
  private var freeBytes = Long.MAX_VALUE / 4

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    booksDir = tmp.newFolder("books")
    repo = newRepo()
    runBlocking { repo.repairAtStartup() }
    library = LibraryRepository(booksDir, db, PlaceholderOpener(), clock = { 2_000L })
    engine = FakeScanEngine()
    exporter = newExporter(repo)
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun newRepo() =
    ScanRepository(
      db = db,
      scanRoot = File(tmp.root, "scan"),
      booksDir = booksDir,
      stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
      clock = { 1_000L },
      ioDispatcher = Dispatchers.IO,
      usableSpace = { freeBytes },
    )

  private fun newExporter(scanRepo: ScanRepository) =
    ScanExporter(
      repo = scanRepo,
      library = library,
      engine = engine,
      heavy = HeavyWorkQueue(),
      files = scanRepo.files,
      clock = { 1_766_500_000_000L },
    )

  private fun jpeg(shade: Int): ByteArray {
    val bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.rgb(shade, shade, shade))
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
  }

  private suspend fun sessionWithPages(count: Int): String {
    val session = repo.createSession(ScanKind.DOCUMENT, "Tarama")
    repeat(count) { index ->
      val added = repo.addCapturedPage(session.id) { it.writeBytes(jpeg(40 + index * 30)) }
      assertTrue(added is AddPageResult.Added)
    }
    return session.id
  }

  private fun options(
    addToLibrary: Boolean = true,
    keepOriginals: Boolean = false,
  ) = ExportOptions(
    title = "Tarama 23 Ara 2026 14.05",
    preset = QualityPreset.BALANCED,
    keepOriginals = keepOriginals,
    addToLibrary = addToLibrary,
  )

  private fun sessionFiles(sessionId: String): List<String> =
    repo.files
      .sessionDir(sessionId)
      .listFiles()
      .orEmpty()
      .map { it.name }

  private suspend fun state(sessionId: String) = repo.session(sessionId)?.state

  @Test
  fun exportWritesVerifiesImportsAndFinishes() =
    runBlocking {
      val id = sessionWithPages(3)
      val statesSeen = mutableListOf(state(id))

      val events =
        exporter
          .export(id, options())
          .onEach { statesSeen += state(id) }
          .toList()

      val done = events.last() as ExportProgress.Done
      val bookId = done.result.bookId
      assertNotNull(bookId)
      bookId!!
      val book = library.book(bookId)!!
      assertEquals(BookOrigin.SCAN.dbValue, book.origin)
      assertEquals(3, book.pageCount)
      assertEquals(library.bookFile(book), done.result.pdf)
      assertEquals(3, done.result.pageCount)
      assertEquals(0, done.result.unsearchablePages)
      assertFalse(done.result.alreadyInLibrary)
      // Without kept originals the finished session and its files are gone.
      assertNull(repo.session(id))
      assertFalse(repo.files.sessionDir(id).exists())
      assertEquals(listOf(ScanState.DRAFT.name, ScanState.EXPORTING.name), statesSeen.distinct().take(2))

      val pages = events.filterIsInstance<ExportProgress.Page>()
      val written = pages.filter { it.stage == ExportStage.WRITING }.map { it.index }
      assertEquals(listOf(0, 1, 2), written)
      assertTrue(pages.all { it.total == 3 })
      assertEquals(ExportStage.VERIFYING, pages.last().stage)
      val writer = engine.writers.single()
      assertEquals(3, writer.pages.size)
      assertTrue(writer.pages.all { it.mode == PdfPageMode.IMAGE })
      assertEquals("scan", writer.meta.origin)
      assertEquals("Tarama 23 Ara 2026 14.05", writer.meta.title)
      assertEquals(1_766_500_000L, writer.meta.createdAtEpochS)
    }

  @Test
  fun keepOriginalsMovesThemToTheBookAndKeepsTheSessionDone() =
    runBlocking {
      val id = sessionWithPages(2)
      val originals = repo.pages(id).map { it.originalName }

      val done = exporter.export(id, options(keepOriginals = true)).toList().last() as ExportProgress.Done

      val bookId = done.result.bookId!!
      val session = repo.session(id)!!
      assertEquals(ScanState.DONE.name, session.state)
      assertEquals(bookId, session.bookId)
      assertEquals(originals.toSet(), library.originalsDir(bookId).list()!!.toSet())
    }

  @Test
  fun verifyFailureDeletesPdfAndKeepsDraft() =
    runBlocking {
      val id = sessionWithPages(2)
      engine.failVerify = true

      val last = exporter.export(id, options()).toList().last()

      assertEquals(ExportProgress.Failed(ExportFailure.VERIFY_FAILED), last)
      assertEquals(ScanState.DRAFT.name, state(id))
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
      assertEquals(2, repo.pages(id).size)
      assertTrue(library.observeBooksOnce().isEmpty())
    }

  @Test
  fun cancelMidwayAbortsWriterKeepsDraft() =
    runBlocking {
      val id = sessionWithPages(4)
      val secondPage = CountDownLatch(1)
      val release = CountDownLatch(1)
      val writes = AtomicInteger()
      engine.onAddPage = {
        if (writes.incrementAndGet() == 2) {
          secondPage.countDown()
          release.await(5, TimeUnit.SECONDS)
        }
      }

      val job = launch(Dispatchers.Default) { exporter.export(id, options()).collect {} }
      assertTrue(secondPage.await(5, TimeUnit.SECONDS))
      val cancelled = async(Dispatchers.Default) { job.cancelAndJoin() }
      release.countDown()
      withTimeout(5_000) { cancelled.await() }

      // The page being written when the user cancelled is the last one the writer saw.
      assertTrue(writes.get() <= 2)
      val writer = engine.writers.single()
      assertTrue(writer.aborted)
      assertFalse(writer.part.exists())
      assertEquals(ScanState.DRAFT.name, state(id))
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
      assertEquals(4, repo.pages(id).size)
      assertTrue(library.observeBooksOnce().isEmpty())
    }

  @Test
  fun writerIoErrorRemovesPartAndKeepsDraft() =
    runBlocking {
      val id = sessionWithPages(3)
      val calls = AtomicInteger()
      engine.failAddPage = { calls.incrementAndGet() == 2 }

      val last = exporter.export(id, options()).toList().last()

      assertEquals(ExportProgress.Failed(ExportFailure.WRITE_FAILED), last)
      assertFalse(engine.writers.single().part.exists())
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
      assertEquals(ScanState.DRAFT.name, state(id))
      assertEquals(3, repo.pages(id).size)
    }

  @Test
  fun collectorErrorReachesTheCollectorAndTheSessionReturnsToADraft() =
    runBlocking {
      val id = sessionWithPages(3)
      val failure = IllegalArgumentException("collector failed")

      val thrown =
        try {
          exporter.export(id, options()).collect { if (it is ExportProgress.Page && it.stage == ExportStage.WRITING) throw failure }
          null
        } catch (e: Throwable) {
          e
        }

      // The collector's own error comes back unchanged; the flow does not emit after it.
      assertSame(failure, thrown)
      assertEquals(ScanState.DRAFT.name, state(id))
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
      assertTrue(library.observeBooksOnce().isEmpty())
    }

  @Test
  fun collectorThatStopsEarlyEndsTheExportAsADraft() =
    runBlocking {
      val id = sessionWithPages(3)

      val first = exporter.export(id, options()).first()

      assertTrue(first is ExportProgress.Page)
      assertEquals(ScanState.DRAFT.name, state(id))
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
      assertTrue(library.observeBooksOnce().isEmpty())
    }

  @Test
  fun noSpaceStopsBeforeWriting() =
    runBlocking {
      val id = sessionWithPages(3)
      freeBytes = LibraryRepository.MIN_FREE_BYTES + 10

      val last = exporter.export(id, options()).toList().last()

      assertEquals(ExportProgress.Failed(ExportFailure.NO_SPACE), last)
      assertTrue(engine.writers.isEmpty())
      assertEquals(ScanState.DRAFT.name, state(id))
      assertTrue(library.observeBooksOnce().isEmpty())
    }

  @Test
  fun exportingSameSessionTwiceOpensExistingBook() =
    runBlocking {
      val id = sessionWithPages(2)
      val first = exporter.export(id, options(keepOriginals = true)).toList().last() as ExportProgress.Done
      val bookId = first.result.bookId!!
      val kept = library.originalsDir(bookId).list()!!.toSet()

      val second = exporter.export(id, options(keepOriginals = true)).toList()

      val done = second.single() as ExportProgress.Done
      assertTrue(done.result.alreadyInLibrary)
      assertEquals(bookId, done.result.bookId)
      assertEquals(1, library.observeBooksOnce().size)
      assertEquals(1, engine.writers.size)
      assertEquals(kept, library.originalsDir(bookId).list()!!.toSet())
      assertEquals(ScanState.DONE.name, state(id))
    }

  @Test
  fun processDeathDuringExportRecoversToDraft() =
    runBlocking {
      val id = sessionWithPages(2)
      // A killed export leaves the session marked as exporting and the writer's partial file.
      repo.setState(id, ScanState.EXPORTING)
      val part = File(repo.files.sessionDir(id), "out.pdf.part").apply { writeText("%PDF-partial") }

      val restarted = newRepo()
      restarted.repairAtStartup()

      assertEquals(ScanState.DRAFT.name, restarted.session(id)!!.state)
      assertFalse(part.exists())
      val done = newExporter(restarted).export(id, options()).toList().last()
      assertTrue(done is ExportProgress.Done)
    }

  @Test
  fun addToLibraryOffWritesOnlyFile() =
    runBlocking {
      val id = sessionWithPages(2)

      val done = exporter.export(id, options(addToLibrary = false)).toList().last() as ExportProgress.Done

      assertNull(done.result.bookId)
      assertEquals(File(repo.files.sessionDir(id), "out.pdf"), done.result.pdf)
      assertTrue(done.result.pdf.isFile)
      assertTrue(library.observeBooksOnce().isEmpty())
      assertEquals(ScanState.DRAFT.name, state(id))
      assertEquals(2, repo.pages(id).size)

      // A second file-only export replaces the first file instead of failing on it.
      val again = exporter.export(id, options(addToLibrary = false)).toList().last()
      assertTrue(again is ExportProgress.Done)
    }

  @Test
  fun pagesAwaitingDeleteAreLeftOut() =
    runBlocking {
      val id = sessionWithPages(3)
      val doomed = repo.pages(id)[1]
      repo.markPendingDelete(doomed.id, pending = true)

      val done = exporter.export(id, options()).toList().last() as ExportProgress.Done

      assertEquals(2, done.result.pageCount)
      assertEquals(2, engine.writers.single().pages.size)
    }

  @Test
  fun databaseErrorEndsAsFailureInsteadOfThrowing() =
    runBlocking {
      val id = sessionWithPages(1)
      db.close()

      val events = exporter.export(id, options()).toList()

      assertEquals(listOf(ExportProgress.Failed(ExportFailure.WRITE_FAILED)), events)
    }

  @Test
  fun failingCleanupStillDeletesTheFileAndReturnsDraft() =
    runBlocking {
      val id = sessionWithPages(2)
      engine.failVerify = true
      engine.failAbort = true

      val last = exporter.export(id, options()).toList().last()

      assertEquals(ExportProgress.Failed(ExportFailure.VERIFY_FAILED), last)
      assertTrue(engine.writers.single().aborted)
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
      assertEquals(ScanState.DRAFT.name, state(id))
    }

  @Test
  fun missingSessionIsReportedAsGone() =
    runBlocking {
      val last = exporter.export("no-such-session", options()).toList().single()

      assertEquals(ExportProgress.Failed(ExportFailure.SESSION_GONE), last)
    }

  @Test
  fun bookImportedBeforeTheProcessEndedIsLinkedNotDuplicated() =
    runBlocking {
      val id = sessionWithPages(2)
      // The book of an earlier export reached the library, then the process ended before the
      // session was finished; at the next start the session is a draft again.
      val earlierPdf = File(tmp.root, "earlier.pdf").apply { writeText("${FakePdfWriter.HEADER} 2\n") }
      // A file-only export leaves the pages as the earlier export saw them (outlines found, processed).
      val fileOnly = exporter.export(id, options(addToLibrary = false)).toList().last() as ExportProgress.Done
      val stamp = fileOnly.result.pageStamp.joinToString(",")
      val meta = JSONObject().put("sessionId", id).put("kind", "DOCUMENT").put("pageStamp", stamp).toString()
      val earlier = library.importScan(earlierPdf, "Tarama", BookOrigin.SCAN, meta) as ImportResult.Imported

      val done = exporter.export(id, options(keepOriginals = true)).toList().last() as ExportProgress.Done

      assertEquals(earlier.bookId, done.result.bookId)
      assertTrue(done.result.alreadyInLibrary)
      assertEquals(1, library.observeBooksOnce().size)
      val session = repo.session(id)!!
      assertEquals(ScanState.DONE.name, session.state)
      assertEquals(earlier.bookId, session.bookId)
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
    }

  @Test
  fun pagesChangedAfterAnEarlierImportBecomeANewBook() =
    runBlocking {
      val id = sessionWithPages(2)
      // The earlier book was made before the process ended; back in the draft the user rotated a page.
      // A file-only export leaves the pages as the earlier export saw them (outlines found, processed).
      val fileOnly = exporter.export(id, options(addToLibrary = false)).toList().last() as ExportProgress.Done
      val stamp = fileOnly.result.pageStamp.joinToString(",")
      val earlierPdf = File(tmp.root, "earlier.pdf").apply { writeText("${FakePdfWriter.HEADER} 2\n") }
      val meta = JSONObject().put("sessionId", id).put("kind", "DOCUMENT").put("pageStamp", stamp).toString()
      val earlier = library.importScan(earlierPdf, "Tarama", BookOrigin.SCAN, meta) as ImportResult.Imported
      val page = repo.pages(id).first()
      repo.editPage(page.id) { it.copy(rotation = 1, processedName = null, processedVersion = it.processedVersion + 1) }

      val done = exporter.export(id, options(keepOriginals = true)).toList().last() as ExportProgress.Done

      assertFalse(done.result.alreadyInLibrary)
      assertTrue(done.result.bookId != earlier.bookId)
      assertEquals(2, library.observeBooksOnce().size)
      assertEquals(done.result.bookId, repo.session(id)!!.bookId)
    }

  @Test
  fun spaceCheckCountsTheImagesStillToBeMade() =
    runBlocking {
      val id = sessionWithPages(6)
      val sizes = repo.pages(id).take(3).map { repo.files.original(repo.session(id)!!, it.originalName).length() }
      // The fake engine's processed page is a copy of the original and its PDF page is that size.
      val sample = sizes.sum()
      val pdf = sample / 3 * 6 * 2
      val images = sample / 3 * 3
      freeBytes = LibraryRepository.MIN_FREE_BYTES + pdf + images - 1

      val last = exporter.export(id, options()).toList().last()

      assertEquals(ExportProgress.Failed(ExportFailure.NO_SPACE), last)
      assertTrue(engine.writers.isEmpty())

      freeBytes = LibraryRepository.MIN_FREE_BYTES + pdf + images
      assertTrue(exporter.export(id, options()).toList().last() is ExportProgress.Done)
    }

  @Test
  fun resultStampChangesWithThePages() =
    runBlocking {
      val id = sessionWithPages(2)

      val done = exporter.export(id, options(addToLibrary = false)).toList().last() as ExportProgress.Done

      assertEquals(pageStamp(repo.pages(id)), done.result.pageStamp)
      val first = repo.pages(id).first()
      repo.editPage(first.id) { it.copy(rotation = 1, processedVersion = it.processedVersion + 1) }
      assertFalse(pageStamp(repo.pages(id)) == done.result.pageStamp)
    }

  // ---- recognition and PDF modes ----------------------------------------------------------

  private fun scripted(vararg words: String): RecognizedPage =
    RecognizedPage(
      recognizerId = "scripted",
      recognizerVersion = "1",
      width = 120u,
      height = 160u,
      lines =
        listOf(
          RecognizedLine(
            words = words.mapIndexed { i, text -> RecognizedWord(text, quad(10f + i * 30f, 20f, 25f, 12f), 0.9f, WordLevel.OK) },
            direction = TextDirection.LTR,
            script = "latin",
            lineConfidence = 0.9f,
            quad = quad(10f, 20f, 30f * words.size, 12f),
          ),
        ),
    )

  private fun quad(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
  ) = DocumentQuad(DocumentPoint(x, y), DocumentPoint(x + w, y), DocumentPoint(x + w, y + h), DocumentPoint(x, y + h))

  private fun recognizing(recognizer: PageRecognizer) =
    ScanExporter(
      repo = repo,
      library = library,
      engine = engine,
      heavy = HeavyWorkQueue(),
      files = repo.files,
      clock = { 1_766_500_000_000L },
      recognizers = { kind -> recognizer.takeIf { kind == ScanKind.DOCUMENT } },
    )

  private fun auto(addToLibrary: Boolean = true) = options(addToLibrary).copy(pdfType = PdfType.AUTO)

  /** Words of the text layer the fake writer recorded per page, null for a page without one. */
  private fun layerWords(): List<String?> =
    engine.writers.last().pages.map { page ->
      page.recognized?.lines?.flatMap { line -> line.words.map { it.text } }?.joinToString(" ")?.takeIf { page.mode == PdfPageMode.HYBRID }
    }

  // ---- Ottoman sessions -------------------------------------------------------------------

  private suspend fun ottomanSession(
    kind: ScanKind,
    count: Int,
  ): String {
    val session = repo.createSession(kind, "Mecelle", language = "ota")
    repeat(count) { index ->
      assertTrue(repo.addCapturedPage(session.id) { it.writeBytes(jpeg(60 + index * 30)) } is AddPageResult.Added)
    }
    return session.id
  }

  private fun ottomanPage(vararg words: String): RecognizedPage {
    val page = scripted(*words)
    return page.copy(lines = page.lines.map { it.copy(direction = TextDirection.RTL, script = "arabic") })
  }

  /** An exporter whose Turkish recognizer is [turkish] and whose Ottoman printed recognizer is [printed]. */
  private val chosenOttoman = mutableListOf<String>()

  private fun bothLanguages(
    turkish: PageRecognizer,
    printed: PageRecognizer,
  ) = ScanExporter(
    repo = repo,
    library = library,
    engine = engine,
    heavy = HeavyWorkQueue(),
    files = repo.files,
    clock = { 1_766_500_000_000L },
    recognizers = { turkish },
    ottomanRecognizers = { kind -> OttomanScan.recognizer(kind, printed) },
    ottomanBookChosen = { chosenOttoman += it },
  )

  @Test
  fun ottomanDocumentUsesOttomanRecognizer() =
    runBlocking {
      val id = ottomanSession(ScanKind.DOCUMENT, 1)
      val turkish = ScriptedRecognizer(mapOf(0 to scripted("yanlış")))
      val printed = ScriptedRecognizer(mapOf(0 to ottomanPage("\u0645\u062C\u0644\u0647")), id = "ottoman-print", version = "ota-1")

      val done = bothLanguages(turkish, printed).export(id, auto()).toList().last() as ExportProgress.Done

      assertTrue(turkish.calls.isEmpty())
      assertEquals(listOf(0), printed.calls)
      assertEquals(listOf("\u0645\u062C\u0644\u0647"), layerWords())
      val meta = ScanOriginMeta.decode(library.book(done.result.bookId!!)!!.originMeta)!!
      assertEquals("ottoman-print", meta.recognizer)
      assertEquals("ota", meta.lang)
    }

  @Test
  fun typedOttomanTextSurvivesATurnAndReachesThePdf() =
    runBlocking {
      val id = ottomanSession(ScanKind.HANDWRITING, 1)
      val printed = ScriptedRecognizer(emptyMap(), id = "ottoman-print")
      val exporter = bothLanguages(ScriptedRecognizer(emptyMap()), printed)
      exporter.export(id, auto(addToLibrary = false)).toList()
      // The reader types the Rika page in review: a typed, reviewed recognition of its image.
      val row = repo.pages(id).single()
      val typed = ReviewText.typedPage("\u0628\u0631 \u0627\u06cc\u0643\u06cc", 60, 80, rightToLeft = true)!!
      val name = ScanFiles.recognitionName(row.id, row.processedVersion)
      repo.files.recognition(repo.session(id)!!, name).writeText(RecognizedPageJson.encode(typed))
      repo.updatePage(row.id) {
        it.copy(recognitionName = name, recognitionStatus = RecognitionStatus.DONE.name, reviewState = ReviewState.REVIEWED.name)
      }

      // The page is turned in the editor, which makes a new image of it.
      repo.editPage(row.id) { it.copy(rotation = 1, processedName = null, processedVersion = it.processedVersion + 1) }!!
      val done = exporter.export(id, options(keepOriginals = true).copy(pdfType = PdfType.AUTO)).toList().last() as ExportProgress.Done

      assertEquals(listOf(PdfPageMode.HYBRID), engine.writers.last().pages.map { it.mode })
      assertEquals(listOf("\u0628\u0631 \u0627\u06cc\u0643\u06cc"), layerWords())
      assertEquals(ReviewState.REVIEWED.name, repo.pages(id).single().reviewState)
      // The book records that the page's layer holds words the reader wrote.
      val meta = ScanOriginMeta.decode(library.book(done.result.bookId!!)!!.originMeta)!!
      assertEquals(listOf(true), meta.pdfPages.map { it.readerText })
    }

  @Test
  fun ottomanHandwritingWithoutRikaIsImage() =
    runBlocking {
      val id = ottomanSession(ScanKind.HANDWRITING, 2)
      val turkish = ScriptedRecognizer(mapOf(0 to scripted("yanlış"), 1 to scripted("yanlış")))
      val printed = ScriptedRecognizer(mapOf(0 to ottomanPage("\u0645\u06A9\u062A\u0648\u0628")), id = "ottoman-print")

      val done = bothLanguages(turkish, printed).export(id, auto()).toList().last() as ExportProgress.Done

      // No Rika recognizer exists: neither the Turkish handwriting nor the printed Ottoman one reads the pages.
      assertNull(OttomanScan.recognizer(ScanKind.HANDWRITING, printed))
      assertTrue(turkish.calls.isEmpty())
      assertTrue(printed.calls.isEmpty())
      assertEquals(List(2) { PdfPageMode.IMAGE }, engine.writers.single().pages.map { it.mode })
      assertEquals(2, done.result.unsearchablePages)
    }

  @Test
  fun importedOttomanScanSetsSourceLanguage() =
    runBlocking {
      val id = ottomanSession(ScanKind.DOCUMENT, 1)
      val printed = ScriptedRecognizer(mapOf(0 to ottomanPage("\u0628\u0631")), id = "ottoman-print")

      val done = bothLanguages(ScriptedRecognizer(emptyMap()), printed).export(id, auto()).toList().last() as ExportProgress.Done

      val settings = db.bookSettingsDao().get(done.result.bookId!!)!!
      assertEquals("ota", settings.sourceLanguage)
      assertTrue(settings.translate)
      // The language was chosen, not detected: the reader's detected note is not due.
      assertEquals(listOf(done.result.bookId), chosenOttoman)
      // A Turkish scan leaves the language to detection.
      val turkishId = sessionWithPages(1)
      val turkishDone =
        bothLanguages(ScriptedRecognizer(mapOf(0 to scripted("metin"))), printed).export(turkishId, auto()).toList().last()
          as ExportProgress.Done
      assertNull(db.bookSettingsDao().get(turkishDone.result.bookId!!)?.sourceLanguage)
      assertEquals(1, chosenOttoman.size)
      assertEquals("tr", ScanOriginMeta.decode(library.book(turkishDone.result.bookId!!)!!.originMeta)!!.lang)
    }

  @Test
  fun failedLanguageWriteStillFinishesTheSession() =
    runBlocking {
      val id = ottomanSession(ScanKind.DOCUMENT, 1)
      val printed = ScriptedRecognizer(mapOf(0 to ottomanPage("\u0628\u0631")), id = "ottoman-print")
      val exporter =
        ScanExporter(
          repo = repo,
          library = library,
          engine = engine,
          heavy = HeavyWorkQueue(),
          files = repo.files,
          clock = { 1_766_500_000_000L },
          recognizers = { ScriptedRecognizer(emptyMap()) },
          ottomanRecognizers = { kind -> OttomanScan.recognizer(kind, printed) },
          ottomanBookChosen = { throw IllegalStateException("language store unavailable") },
        )

      val done = exporter.export(id, auto()).toList().last() as ExportProgress.Done

      assertNotNull(library.book(done.result.bookId!!))
      // The session is finished, not left exporting until the next start repairs it.
      assertNull(repo.session(id))
    }

  @Test
  fun failedRecognitionFallsBackToImageAndCounts() =
    runBlocking {
      val id = sessionWithPages(3)
      val recognizer =
        ScriptedRecognizer(
          pages = mapOf(0 to scripted("Bugün", "sabah"), 2 to scripted("çarşıya", "gittik.")),
          fail = setOf(1),
        )

      val done = recognizing(recognizer).export(id, auto()).toList().last() as ExportProgress.Done

      assertEquals(listOf(PdfPageMode.HYBRID, PdfPageMode.IMAGE, PdfPageMode.HYBRID), engine.writers.single().pages.map { it.mode })
      assertEquals(listOf("Bugün sabah", null, "çarşıya gittik."), layerWords())
      assertEquals(1, done.result.unsearchablePages)
      assertEquals(2, done.result.searchablePages)
      // The book records how each page was written.
      val meta = ScanOriginMeta.decode(library.book(done.result.bookId!!)!!.originMeta)!!
      assertEquals(listOf("HYBRID", "IMAGE", "HYBRID"), meta.pdfPages.map { it.mode })
      assertEquals(id, meta.sessionId)
      assertEquals("scripted", meta.recognizer)
    }

  @Test
  fun recognitionIsStoredAndReusedForTheSameImage() =
    runBlocking {
      val id = sessionWithPages(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa"), 1 to scripted("İki", "sayfa")))
      val exporter = recognizing(recognizer)

      exporter.export(id, auto(addToLibrary = false)).toList()
      val rows = repo.pages(id)
      for (row in rows) {
        assertEquals(RecognitionStatus.DONE.name, row.recognitionStatus)
        assertEquals(ScanFiles.recognitionName(row.id, row.processedVersion), row.recognitionName)
        assertTrue(File(repo.files.sessionDir(id), row.recognitionName!!).isFile)
      }
      exporter.export(id, auto(addToLibrary = false)).toList()

      // The second PDF reads the stored words; nothing is recognized again.
      assertEquals(listOf(0, 1), recognizer.calls)
      assertEquals(listOf("Bir sayfa", "İki sayfa"), layerWords())
    }

  @Test
  fun rotatedPageDiscardsOldRecognition() =
    runBlocking {
      val id = sessionWithPages(1)
      val script = HashMap<Int, RecognizedPage>()
      script[0] = scripted("eski", "kutular")
      val recognizer = ScriptedRecognizer(script)
      val exporter = recognizing(recognizer)
      exporter.export(id, auto(addToLibrary = false)).toList()
      val before = repo.pages(id).single()
      val oldFile = File(repo.files.sessionDir(id), before.recognitionName!!)
      assertTrue(oldFile.isFile)

      // A 180° turn keeps the page size, so only the version tells the image apart.
      val turned = repo.editPage(before.id) { it.copy(rotation = 2, processedName = null, processedVersion = it.processedVersion + 1) }!!

      assertNull(turned.recognitionName)
      assertEquals(RecognitionStatus.NONE.name, turned.recognitionStatus)
      assertFalse(oldFile.exists())

      script[0] = scripted("yeni", "kutular")
      exporter.export(id, auto(addToLibrary = false)).toList()

      assertEquals(listOf(0, 0), recognizer.calls)
      assertEquals(listOf("yeni kutular"), layerWords())
    }

  @Test
  fun staleRecognitionFileIsNotUsedForANewImage() =
    runBlocking {
      val id = sessionWithPages(1)
      val script = HashMap<Int, RecognizedPage>()
      script[0] = scripted("eski")
      val recognizer = ScriptedRecognizer(script)
      val exporter = recognizing(recognizer)
      exporter.export(id, auto(addToLibrary = false)).toList()
      val row = repo.pages(id).single()
      // A row that names a recognition of an earlier image (as an older app version could leave).
      db.scanPageDao().update(row.copy(processedName = null, processedVersion = row.processedVersion + 1))
      File(repo.files.sessionDir(id), row.recognitionName!!).writeText(RecognizedPageJson.encode(scripted("eski")))
      script[0] = scripted("yeni")

      exporter.export(id, auto(addToLibrary = false)).toList()

      assertEquals(listOf("yeni"), layerWords())
    }

  @Test
  fun missingPackPagesAreImagesAndCounted() =
    runBlocking {
      val id = sessionWithPages(3)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("metin")), available = Availability.NeedsPack("ocr-ppocr-latin", 9_000_000))

      val done = recognizing(recognizer).export(id, auto()).toList().last() as ExportProgress.Done

      assertTrue(recognizer.calls.isEmpty())
      assertEquals(List(3) { PdfPageMode.IMAGE }, engine.writers.single().pages.map { it.mode })
      assertEquals(3, done.result.unsearchablePages)
      assertEquals(0, done.result.searchablePages)
      // The finished screen says the pack was missing, not that the pages hold no text.
      assertEquals(3, done.result.noPackPages)
    }

  @Test
  fun imageTypeSkipsRecognition() =
    runBlocking {
      val id = sessionWithPages(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("metin"), 1 to scripted("metin")))

      val done = recognizing(recognizer).export(id, options()).toList().last() as ExportProgress.Done

      assertTrue(recognizer.calls.isEmpty())
      assertEquals(0, done.result.unsearchablePages)
      assertEquals(List(2) { PdfPageMode.IMAGE }, engine.writers.single().pages.map { it.mode })
    }

  @Test
  fun newRecognizerVersionReadsThePageAgain() =
    runBlocking {
      val id = sessionWithPages(1)
      val catalog = ScriptedRecognizer(mapOf(0 to scripted("kanalin", "akardi")), version = "catalog")
      recognizing(catalog).export(id, auto(addToLibrary = false)).toList()
      assertEquals(listOf("kanalin akardi"), layerWords())

      // The quality pack is installed: the same recognizer id reports another version.
      val latin = ScriptedRecognizer(mapOf(0 to scripted("kanalın", "akardı")), version = "latin-v5:7340032")
      recognizing(latin).export(id, auto(addToLibrary = false)).toList()

      assertEquals(listOf(0), latin.calls)
      assertEquals(listOf("kanalın akardı"), layerWords())
      val stored = RecognizedPageJson.decode(File(repo.files.sessionDir(id), repo.pages(id).single().recognitionName!!).readText())
      assertEquals("latin-v5:7340032", stored.recognizerVersion)

      // The new reading is reused by the next export, and the book records its version.
      val done = recognizing(latin).export(id, auto()).toList().last() as ExportProgress.Done
      assertEquals(listOf(0), latin.calls)
      val meta = ScanOriginMeta.decode(library.book(done.result.bookId!!)!!.originMeta)!!
      assertEquals("latin-v5:7340032", meta.recognizerVersion)
      assertEquals(listOf("latin-v5:7340032"), meta.pdfPages.map { it.recognizerVersion })
    }

  @Test
  fun noTextUnderAnOlderVersionIsTriedAgain() =
    runBlocking {
      val id = sessionWithPages(1)
      // The catalog recognizer read nothing on the page.
      val catalog = ScriptedRecognizer(emptyMap(), version = "catalog")
      recognizing(catalog).export(id, auto(addToLibrary = false)).toList()
      assertEquals(RecognitionStatus.NO_TEXT.name, repo.pages(id).single().recognitionStatus)

      val latin = ScriptedRecognizer(mapOf(0 to scripted("Bugün", "sabah")), version = "latin-v5:7340032")
      recognizing(latin).export(id, auto(addToLibrary = false)).toList()

      assertEquals(listOf(0), latin.calls)
      assertEquals(listOf("Bugün sabah"), layerWords())
      assertEquals(RecognitionStatus.DONE.name, repo.pages(id).single().recognitionStatus)
    }

  @Test
  fun olderResultStaysWhileTheNewRecognizerCannotRun() =
    runBlocking {
      val id = sessionWithPages(1)
      val catalog = ScriptedRecognizer(mapOf(0 to scripted("eski", "metin")), version = "catalog")
      recognizing(catalog).export(id, auto(addToLibrary = false)).toList()

      val missing =
        ScriptedRecognizer(mapOf(0 to scripted("yeni")), version = "latin-v5:1", available = Availability.NeedsPack("ocr-quality", 0))
      recognizing(missing).export(id, auto(addToLibrary = false)).toList()

      assertTrue(missing.calls.isEmpty())
      assertEquals(listOf("eski metin"), layerWords())
    }

  @Test
  fun reviewedPageKeepsItsWordsUnderANewVersion() =
    runBlocking {
      val id = sessionWithPages(1)
      val reviewed = ScriptedRecognizer(mapOf(0 to scripted("gözden", "geçti")), version = "catalog")
      recognizing(reviewed).export(id, auto(addToLibrary = false)).toList()
      val row = repo.pages(id).single()
      db.scanPageDao().update(row.copy(reviewState = ReviewState.REVIEWED.name))

      val latin = ScriptedRecognizer(mapOf(0 to scripted("başka")), version = "latin-v5:1")
      recognizing(latin).export(id, auto(addToLibrary = false)).toList()

      assertTrue(latin.calls.isEmpty())
      assertEquals(listOf("gözden geçti"), layerWords())
    }

  @Test
  fun partlyReviewedPageKeepsItsWordsWhenTheWordListChangesTheVersion() =
    runBlocking {
      val id = sessionWithPages(1)
      val first = ScriptedRecognizer(mapOf(0 to scripted("Ayşe'ye", "mektup")), version = "latin-v5:1;t=0.8/0.45")
      recognizing(first).export(id, auto(addToLibrary = false)).toList()
      val row = repo.pages(id).single()
      db.scanPageDao().update(row.copy(reviewState = ReviewState.PARTIAL.name))

      val withList = ScriptedRecognizer(mapOf(0 to scripted("Ayse'ye", "mektub")), version = "latin-v5:1;t=0.8/0.45;w=16050330")
      recognizing(withList).export(id, auto(addToLibrary = false)).toList()

      assertTrue(withList.calls.isEmpty())
      assertEquals(listOf("Ayşe'ye mektup"), layerWords())
    }

  @Test
  fun pageWithAUserWordKeepsItsWordsWhenItsReviewStateWasNotStored() =
    runBlocking {
      val id = sessionWithPages(1)
      val first = ScriptedRecognizer(mapOf(0 to scripted("eski", "metin")), version = "latin-v5:1;t=0.8/0.45")
      recognizing(first).export(id, auto(addToLibrary = false)).toList()
      val row = repo.pages(id).single()
      val file = repo.files.recognition(repo.session(id)!!, row.recognitionName!!)
      val page = RecognizedPageJson.decode(file.readText())
      val line = page.lines.single()
      val userWord = line.words[0].copy(text = "düzeltilmiş", confidence = ReviewText.USER_CONFIDENCE)
      val edited = page.copy(lines = listOf(line.copy(words = listOf(userWord) + line.words.drop(1))))
      file.writeText(RecognizedPageJson.encode(edited))
      assertEquals(ReviewState.NOT_REVIEWED.name, repo.pages(id).single().reviewState)

      val withList = ScriptedRecognizer(mapOf(0 to scripted("yeni")), version = "latin-v5:1;t=0.8/0.45;w=16050330")
      recognizing(withList).export(id, auto(addToLibrary = false)).toList()

      assertTrue(withList.calls.isEmpty())
      assertEquals(listOf("düzeltilmiş metin"), layerWords())
    }

  @Test
  fun unreviewedPageIsReadAgainUnderANewVersion() =
    runBlocking {
      val id = sessionWithPages(1)
      val first = ScriptedRecognizer(mapOf(0 to scripted("eski")), version = "latin-v5:1;t=0.8/0.45")
      recognizing(first).export(id, auto(addToLibrary = false)).toList()

      val withList = ScriptedRecognizer(mapOf(0 to scripted("yeni")), version = "latin-v5:1;t=0.8/0.45;w=16050330")
      recognizing(withList).export(id, auto(addToLibrary = false)).toList()

      assertEquals(1, withList.calls.size)
      assertEquals(listOf("yeni"), layerWords())
    }

  // ---- Text mode and rewrite -----------------------------------------------------------

  private suspend fun handwritingSession(count: Int): String {
    val session = repo.createSession(ScanKind.HANDWRITING, "Mektup")
    repeat(count) { index ->
      assertTrue(repo.addCapturedPage(session.id) { it.writeBytes(jpeg(40 + index * 30)) } is AddPageResult.Added)
    }
    return session.id
  }

  private fun handwriting(
    recognizer: PageRecognizer,
    font: String? = "/system/fonts/Roboto-Regular.ttf",
  ) = ScanExporter(
    repo = repo,
    library = library,
    engine = engine,
    heavy = HeavyWorkQueue(),
    files = repo.files,
    clock = { 1_766_500_000_000L },
    subject = "Scanned",
    recognizers = { kind -> recognizer.takeIf { kind == ScanKind.HANDWRITING } },
    unverifiedSubject = "Unverified",
    textFont = { font },
    rewriteDir = File(tmp.root, "rewrite"),
  )

  private suspend fun markReviewed(
    id: String,
    index: Int,
  ) {
    val row = repo.pages(id)[index]
    db.scanPageDao().update(row.copy(reviewState = ReviewState.REVIEWED.name))
  }

  @Test
  fun textModeOnlyWithFontAndReview() =
    runBlocking {
      val id = handwritingSession(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Sevgili", "annem"), 1 to scripted("Çarşıya", "gittik")))
      // The first run reads both pages; only page 0 is then reviewed.
      handwriting(recognizer).export(id, options(addToLibrary = false).copy(pdfType = PdfType.AUTO)).toList()
      markReviewed(id, 0)

      handwriting(recognizer).export(id, options(addToLibrary = false).copy(pdfType = PdfType.TEXT)).toList()
      val written = engine.writers.last()
      assertEquals(listOf(PdfPageMode.TEXT, PdfPageMode.HYBRID), written.pages.map { it.mode })
      assertEquals(listOf("Sevgili annem"), written.pages[0].textParagraphs)
      assertTrue(written.pages[0].appendOriginal)
      assertEquals("/system/fonts/Roboto-Regular.ttf", written.meta.textFont)
      assertEquals("Sevgili annem".toSortedSet(), written.meta.textGlyphs!!.toSortedSet())
      // Page 1 is not reviewed, so the PDF says its text is not verified.
      assertEquals("Unverified", written.meta.subject)

      // Without a permitted font no page is Text and no font is named.
      handwriting(recognizer, font = null).export(id, options(addToLibrary = false).copy(pdfType = PdfType.TEXT)).toList()
      assertEquals(listOf(PdfPageMode.HYBRID, PdfPageMode.HYBRID), engine.writers.last().pages.map { it.mode })
      assertNull(engine.writers.last().meta.textFont)

      // Originals left out on request.
      handwriting(recognizer).export(id, options(addToLibrary = false).copy(pdfType = PdfType.TEXT, appendOriginals = false)).toList()
      assertFalse(engine.writers.last().pages[0].appendOriginal)
    }

  @Test
  fun rewriteMarksReviewedPagesVerified() =
    runBlocking {
      val id = handwritingSession(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Sevgili", "anem"), 1 to scripted("Çarşıya", "gittik")))
      val first = handwriting(recognizer).export(id, options(keepOriginals = true).copy(pdfType = PdfType.AUTO)).toList().last()
      val bookId = (first as ExportProgress.Done).result.bookId!!
      val before = library.book(bookId)!!
      library.savePosition(bookId, 1, 0.4f)
      val meta = ScanOriginMeta.decode(before.originMeta)!!
      assertEquals(listOf(false, false), meta.pdfPages.map { it.verified })
      assertEquals(ScanState.DONE.name, state(id))

      // The user corrects page 0 in the review: its recognition file changes and it is reviewed.
      val session = repo.session(id)!!
      val row = repo.pages(id)[0]
      val file = repo.files.recognition(session, row.recognitionName!!)
      file.writeText(RecognizedPageJson.encode(scripted("Sevgili", "annem")))
      markReviewed(id, 0)

      val rewritten = handwriting(recognizer).rewrite(id).toList()

      val done = rewritten.last() as ExportProgress.Done
      assertEquals(bookId, done.result.bookId)
      val after = library.book(bookId)!!
      assertEquals(before.textRevision + 1, after.textRevision)
      assertEquals(before.title, after.title)
      assertEquals(1, library.position(bookId)!!.pageIndex)
      val newMeta = ScanOriginMeta.decode(after.originMeta)!!
      assertEquals(listOf(true, false), newMeta.pdfPages.map { it.verified })
      // A review approves recognizer words; only words the reader wrote mark a page as the reader's.
      assertEquals(listOf(false, false), newMeta.pdfPages.map { it.readerText })
      assertEquals(listOf("HYBRID", "HYBRID"), newMeta.pdfPages.map { it.mode })
      assertEquals(id, newMeta.sessionId)
      // The corrected words are in the new file; nothing was recognized again.
      assertTrue(library.bookFile(after).readText().contains("Sevgili annem"))
      assertEquals(2, recognizer.calls.size)
      // The session stays finished with its book, and the rewrite leaves no file behind.
      assertEquals(ScanState.DONE.name, state(id))
      assertEquals(bookId, repo.session(id)!!.bookId)
      assertTrue(File(tmp.root, "rewrite").walkTopDown().none { it.isFile })
      assertEquals(1, library.observeBooksOnce().size)
    }

  @Test
  fun aFewCorrectedWordsKeepARecognizerPageTheRecognizers() =
    runBlocking {
      val id = handwritingSession(1)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Sevgili", "anem", "merhaba")))
      handwriting(recognizer).export(id, options(addToLibrary = false).copy(pdfType = PdfType.AUTO)).toList()
      // The reader corrects one of three words in review.
      val row = repo.pages(id).single()
      val read = scripted("Sevgili", "anem", "merhaba")
      val corrected = read.copy(lines = listOf(ReviewText.applyLineEdit(read.lines[0], "Sevgili annem merhaba")))
      repo.files.recognition(repo.session(id)!!, row.recognitionName!!).writeText(RecognizedPageJson.encode(corrected))
      markReviewed(id, 0)

      val export = options(keepOriginals = true).copy(pdfType = PdfType.AUTO)
      val done = handwriting(recognizer).export(id, export).toList().last() as ExportProgress.Done

      // Most words are still the recognizer's reading, so the layer is not marked as the reader's.
      val meta = ScanOriginMeta.decode(library.book(done.result.bookId!!)!!.originMeta)!!
      assertEquals(listOf(false), meta.pdfPages.map { it.readerText })
    }

  @Test
  fun rewriteKeepsTheTextChoiceOfAnUnreviewedExport() =
    runBlocking {
      val id = handwritingSession(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Sevgili", "annem"), 1 to scripted("Çarşıya", "gittik")))
      // Text with originals asked before any review: no page can be Text yet, so both are Hybrid.
      val first =
        handwriting(recognizer)
          .export(id, options(keepOriginals = true).copy(pdfType = PdfType.TEXT, appendOriginals = true))
          .toList()
          .last()
      val bookId = (first as ExportProgress.Done).result.bookId!!
      val before = ScanOriginMeta.decode(library.book(bookId)!!.originMeta)!!
      assertEquals(listOf("HYBRID", "HYBRID"), before.pdfPages.map { it.mode })
      assertEquals(listOf(false, false), before.pdfPages.map { it.appendedOriginal })
      assertEquals("TEXT", before.pdfType)
      assertEquals(true, before.appendOriginals)

      markReviewed(id, 0)
      markReviewed(id, 1)
      val rewritten = handwriting(recognizer).rewrite(id).toList().last()

      assertTrue(rewritten is ExportProgress.Done)
      val written = engine.writers.last()
      assertEquals(listOf(PdfPageMode.TEXT, PdfPageMode.TEXT), written.pages.map { it.mode })
      assertEquals(listOf(true, true), written.pages.map { it.appendOriginal })
      val after = ScanOriginMeta.decode(library.book(bookId)!!.originMeta)!!
      assertEquals(listOf("TEXT", "TEXT"), after.pdfPages.map { it.mode })
      assertEquals(listOf(true, true), after.pdfPages.map { it.appendedOriginal })
      assertEquals(4, library.book(bookId)!!.pageCount)
      assertEquals("TEXT", after.pdfType)
    }

  @Test
  fun rewriteKeepsAPageChoiceAndOriginalsLeftOut() =
    runBlocking {
      val id = handwritingSession(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Sevgili", "annem"), 1 to scripted("Çarşıya", "gittik")))
      val pageOne = repo.pages(id)[1].id
      val options =
        options(keepOriginals = true).copy(
          pdfType = PdfType.AUTO,
          appendOriginals = false,
          modeOverrides = mapOf(pageOne to PdfPageMode.TEXT),
        )
      val bookId = (handwriting(recognizer).export(id, options).toList().last() as ExportProgress.Done).result.bookId!!
      assertEquals("TEXT", ScanOriginMeta.decode(library.book(bookId)!!.originMeta)!!.pdfPages[1].requested)

      markReviewed(id, 0)
      markReviewed(id, 1)
      handwriting(recognizer).rewrite(id).toList()

      val written = engine.writers.last()
      // Page 0 followed the document's automatic choice; page 1 was asked to be Text on its own.
      assertEquals(listOf(PdfPageMode.HYBRID, PdfPageMode.TEXT), written.pages.map { it.mode })
      assertEquals(listOf(false, false), written.pages.map { it.appendOriginal })
    }

  @Test
  fun textPageTheWriterRefusesGetsItsAutomaticMode() =
    runBlocking {
      val id = handwritingSession(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Sevgili", "annem"), 1 to scripted("Çarşıya", "gittik")))
      handwriting(recognizer).export(id, options(addToLibrary = false).copy(pdfType = PdfType.AUTO)).toList()
      markReviewed(id, 0)
      markReviewed(id, 1)
      // As the native writer for a character the font cannot draw: page 0's Text is refused.
      engine.onAddPage = { page ->
        if (page.mode == PdfPageMode.TEXT && page.textParagraphs.any { "annem" in it }) {
          throw ScanException.InvalidInput("text page holds characters not prepared")
        }
      }

      val done = handwriting(recognizer).export(id, options(addToLibrary = false).copy(pdfType = PdfType.TEXT)).toList().last()

      assertTrue(done is ExportProgress.Done)
      val written = engine.writers.last()
      assertEquals(listOf(PdfPageMode.HYBRID, PdfPageMode.TEXT), written.pages.map { it.mode })
      assertFalse(written.pages[0].appendOriginal)
      assertTrue(written.pages[1].appendOriginal)
    }

  @Test
  fun rewriteWithoutBookFails() =
    runBlocking {
      val id = handwritingSession(1)
      val result = handwriting(ScriptedRecognizer(emptyMap())).rewrite(id).toList()
      assertEquals(ExportProgress.Failed(ExportFailure.SESSION_GONE), result.last())
      assertEquals(ScanState.DRAFT.name, state(id))
    }

  @Test
  fun singleLetterNoiseKeepsThePageAPicture() =
    runBlocking {
      val id = sessionWithPages(3)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("l", "|"), 1 to scripted("nee"), 2 to scripted("o", "ev", "su")))

      val done = recognizing(recognizer).export(id, auto(addToLibrary = false)).toList().last() as ExportProgress.Done

      assertEquals(listOf(PdfPageMode.IMAGE, PdfPageMode.IMAGE, PdfPageMode.HYBRID), engine.writers.single().pages.map { it.mode })
      assertEquals(RecognitionStatus.NO_TEXT.name, repo.pages(id).sortedBy { it.position }.first().recognitionStatus)
      assertEquals(2, done.result.unsearchablePages)
    }

  @Test
  fun hybridAskedWithoutRecognizerIsRecordedAsImage() =
    runBlocking {
      val id = sessionWithPages(2)
      val exporter = recognizing(ScriptedRecognizer(emptyMap(), available = Availability.Unsupported))

      val done = exporter.export(id, options().copy(pdfType = PdfType.HYBRID)).toList().last() as ExportProgress.Done

      val meta = ScanOriginMeta.decode(library.book(done.result.bookId!!)!!.originMeta)!!
      assertEquals(listOf("IMAGE", "IMAGE"), meta.pdfPages.map { it.mode })
      assertEquals(listOf(null, null), meta.pdfPages.map { it.recognizerVersion })
      assertEquals(2, done.result.unsearchablePages)
    }

  // ---- foreground service hand-over ------------------------------------------------------

  private class RecordingForeground(
    private val refusals: Int = 0,
  ) : ExportForeground {
    val started = Collections.synchronizedList(ArrayList<String>())
    val attempts = java.util.concurrent.atomic.AtomicInteger()

    override fun start(sessionId: String): Boolean {
      if (attempts.incrementAndGet() <= refusals) return false
      started += sessionId
      return true
    }
  }

  private fun awaitEnd(
    runner: ScanExportRunner,
    id: String,
  ): ExportProgress =
    runBlocking {
      withTimeout(20_000) { runner.progress(id).first { it is ExportProgress.Done || it is ExportProgress.Failed }!! }
    }

  @Test
  fun moreThanFivePagesRunsInForegroundService() {
    val id = runBlocking { sessionWithPages(ScanExportRunner.IN_APP_MAX_PAGES + 1) }
    val foreground = RecordingForeground()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val runner = ScanExportRunner(exporter, scope, foreground)

      assertTrue(runner.start(id, options()))
      assertTrue(awaitEnd(runner, id) is ExportProgress.Done)

      assertEquals(listOf(id), foreground.started.toList())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun fivePagesWithoutRecognitionStayInApp() {
    val id = runBlocking { sessionWithPages(ScanExportRunner.IN_APP_MAX_PAGES) }
    val foreground = RecordingForeground()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val runner = ScanExportRunner(exporter, scope, foreground)

      assertTrue(runner.start(id, options()))
      assertTrue(awaitEnd(runner, id) is ExportProgress.Done)

      assertTrue(foreground.started.isEmpty())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun exportAskedToRunInServiceIsHandedOverBeforeItsFirstPage() {
    val id = runBlocking { sessionWithPages(1) }
    val foreground = RecordingForeground()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    try {
      val runner = ScanExportRunner(exporter, scope, foreground)

      assertTrue(runner.start(id, options(), inService = true))
      // The hand-over happens inside start, while the screen that started the export is visible.
      assertEquals(listOf(id), foreground.started.toList())
      assertTrue(writing.await(10, TimeUnit.SECONDS))
      assertTrue((runner.current(id) as ExportProgress.Page).inService)
      release.countDown()
      assertTrue(awaitEnd(runner, id) is ExportProgress.Done)
      assertEquals(1, foreground.started.size)
    } finally {
      release.countDown()
      scope.cancel()
    }
  }

  @Test
  fun refusedServiceStartIsTriedAgainWithTheNextProgress() {
    val id = runBlocking { sessionWithPages(2) }
    val foreground = RecordingForeground(refusals = 1)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    try {
      val runner = ScanExportRunner(exporter, scope, foreground)

      assertTrue(runner.start(id, options(), inService = true))
      assertTrue(writing.await(10, TimeUnit.SECONDS))
      release.countDown()
      assertTrue(awaitEnd(runner, id) is ExportProgress.Done)

      assertEquals(listOf(id), foreground.started.toList())
      assertEquals(2, foreground.attempts.get())
    } finally {
      release.countDown()
      scope.cancel()
    }
  }

  @Test
  fun inAppExportDoesNotSayItGoesOnOutsideTheApp() {
    val id = runBlocking { sessionWithPages(1) }
    val foreground = RecordingForeground()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val seen = Collections.synchronizedList(ArrayList<ExportProgress.Page>())
    try {
      val runner = ScanExportRunner(exporter, scope, foreground)
      engine.onAddPage = { (runner.current(id) as? ExportProgress.Page)?.let { seen += it } }

      assertTrue(runner.start(id, options()))
      assertTrue(awaitEnd(runner, id) is ExportProgress.Done)

      assertTrue(foreground.started.isEmpty())
      assertTrue(seen.isNotEmpty())
      assertTrue(seen.none { it.inService })
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun recognitionModelsAreReleasedWhenTheLastExportEnds() {
    val first = runBlocking { sessionWithPages(1) }
    val second = runBlocking { sessionWithPages(1) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val idle = java.util.concurrent.atomic.AtomicInteger()
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    try {
      val runner = ScanExportRunner(exporter, scope, onIdle = { idle.incrementAndGet() })
      assertTrue(runner.start(first, options()))
      assertTrue(runner.start(second, options()))
      assertTrue(writing.await(10, TimeUnit.SECONDS))
      assertTrue(runner.isRunning(first) && runner.isRunning(second))
      assertEquals(0, idle.get())

      release.countDown()
      awaitEnd(runner, first)
      awaitEnd(runner, second)
      runBlocking { withTimeout(5_000) { while (idle.get() == 0) kotlinx.coroutines.delay(10) } }
      // Both completion handlers have had time to run: the release happens once.
      Thread.sleep(200)

      assertEquals(1, idle.get())
    } finally {
      release.countDown()
      scope.cancel()
    }
  }

  @Test
  fun recognitionErrorsAreCountedApartFromPagesWithoutText() =
    runBlocking {
      val id = sessionWithPages(3)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa")), fail = setOf(1))

      val done = recognizing(recognizer).export(id, auto()).toList().last() as ExportProgress.Done

      assertEquals(1, done.result.searchablePages)
      assertEquals(2, done.result.unsearchablePages)
      assertEquals(1, done.result.failedPages)
      // An unreadable page image is no reason to download the pack again.
      assertEquals(RecognitionFailure.IMAGE, done.result.failure)
    }

  @Test
  fun modelErrorsAreToldApartFromOtherRecognitionErrors() =
    runBlocking {
      val id = sessionWithPages(3)
      val recognizer = ScriptedRecognizer(emptyMap(), fail = setOf(0), failModel = setOf(2))

      val done = recognizing(recognizer).export(id, auto()).toList().last() as ExportProgress.Done

      assertEquals(2, done.result.failedPages)
      // The pack's error is the one a download fixes, so it is the cause told.
      assertEquals(RecognitionFailure.PACK, done.result.failure)
    }

  @Test
  fun engineErrorsAreToldApartFromPackAndImageErrors() =
    runBlocking {
      val id = sessionWithPages(3)
      val engineOnly = ScriptedRecognizer(emptyMap(), failEngine = setOf(1))
      val engineDone = recognizing(engineOnly).export(id, auto(addToLibrary = false)).toList().last() as ExportProgress.Done
      assertEquals(1, engineDone.result.failedPages)
      assertEquals(RecognitionFailure.ENGINE, engineDone.result.failure)

      // An unreadable page among engine failures is told: trying again alone cannot read it.
      val other = sessionWithPages(3)
      val mixed = ScriptedRecognizer(emptyMap(), fail = setOf(0), failEngine = setOf(1, 2))
      val mixedDone = recognizing(mixed).export(other, auto(addToLibrary = false)).toList().last() as ExportProgress.Done
      assertEquals(3, mixedDone.result.failedPages)
      assertEquals(RecognitionFailure.IMAGE, mixedDone.result.failure)
    }

  @Test
  fun pagesWithoutFailuresHaveNoFailureCause() =
    runBlocking {
      val id = sessionWithPages(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa")))
      val done = recognizing(recognizer).export(id, auto()).toList().last() as ExportProgress.Done
      assertEquals(0, done.result.failedPages)
      assertNull(done.result.failure)
    }

  @Test
  fun failedPagesKeepTheScanSoTheirTextCanBeReadAgain() =
    runBlocking {
      val id = sessionWithPages(3)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa"), 2 to scripted("Son", "sayfa")), failEngine = setOf(1))

      // The default options: into the library, originals not kept.
      val done = recognizing(recognizer).export(id, auto()).toList().last() as ExportProgress.Done

      assertEquals(1, done.result.failedPages)
      val session = repo.session(id)
      assertNotNull(session)
      assertEquals(ScanState.DONE.name, session!!.state)
      assertEquals(done.result.bookId, session.bookId)
      assertEquals(3, repo.pages(id).size)
    }

  @Test
  fun scanWithoutFailedPagesIsRemovedWhenOriginalsAreNotKept() =
    runBlocking {
      val id = sessionWithPages(2)
      val recognizer = ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa")))
      recognizing(recognizer).export(id, auto()).toList()
      assertNull(repo.session(id))
    }

  @Test
  fun rewriteReadsOnlyTheFailedPagesAgain() =
    runBlocking {
      val id = sessionWithPages(3)
      val failing = ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa"), 2 to scripted("Son", "sayfa")), failEngine = setOf(1))
      val first = recognizing(failing).export(id, auto()).toList().last() as ExportProgress.Done
      val bookId = first.result.bookId!!
      assertEquals(listOf("HYBRID", "IMAGE", "HYBRID"), ScanOriginMeta.decode(library.book(bookId)!!.originMeta)!!.pdfPages.map { it.mode })

      // Memory is free again: the same recognizer reads page 1 now.
      val working = ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa"), 1 to scripted("Orta", "sayfa"), 2 to scripted("Son", "sayfa")))
      val again = recognizing(working).rewrite(id).toList().last() as ExportProgress.Done

      assertEquals(listOf(1), working.calls)
      assertEquals(bookId, again.result.bookId)
      assertEquals(0, again.result.failedPages)
      assertNull(again.result.failure)
      assertEquals(3, again.result.searchablePages)
      assertEquals(listOf("Bir sayfa", "Orta sayfa", "Son sayfa"), layerWords())
      val modes = ScanOriginMeta.decode(library.book(bookId)!!.originMeta)!!.pdfPages.map { it.mode }
      assertEquals(listOf("HYBRID", "HYBRID", "HYBRID"), modes)
      val page = repo.pages(id).sortedBy { it.position }[1]
      assertEquals(RecognitionStatus.DONE.name, page.recognitionStatus)
    }

  @Test
  fun rewriteThatFailsAgainTellsTheCause() =
    runBlocking {
      val id = sessionWithPages(2)
      recognizing(ScriptedRecognizer(mapOf(0 to scripted("Bir", "sayfa")), failEngine = setOf(1))).export(id, auto()).toList()

      val damaged = ScriptedRecognizer(emptyMap(), failModel = setOf(1))
      val again = recognizing(damaged).rewrite(id).toList().last() as ExportProgress.Done

      assertEquals(listOf(1), damaged.calls)
      assertEquals(1, again.result.failedPages)
      assertEquals(RecognitionFailure.PACK, again.result.failure)
      assertEquals(RecognitionStatus.FAILED.name, repo.pages(id).sortedBy { it.position }[1].recognitionStatus)
    }

  @Test
  fun cancelFromNotificationKeepsDraft() {
    val id = runBlocking { sessionWithPages(21) }
    val foreground = RecordingForeground()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    engine.onAddPage = {
      writing.countDown()
      release.await(5, TimeUnit.SECONDS)
    }
    try {
      val runner = ScanExportRunner(exporter, scope, foreground)
      assertTrue(runner.start(id, options()))
      assertTrue(writing.await(10, TimeUnit.SECONDS))
      assertEquals(listOf(id), foreground.started.toList())

      // The notification's Cancel action.
      assertTrue(ScanExportService.cancel(runner, id))
      release.countDown()

      assertEquals(ExportProgress.Failed(ExportFailure.CANCELLED), awaitEnd(runner, id))
      runBlocking {
        withTimeout(5_000) { while (state(id) != ScanState.DRAFT.name) kotlinx.coroutines.delay(20) }
        assertEquals(21, repo.pages(id).size)
        assertTrue(library.observeBooksOnce().isEmpty())
      }
      assertFalse(sessionFiles(id).any { it.startsWith("out.pdf") })
      assertTrue(engine.writers.single().aborted)
    } finally {
      release.countDown()
      scope.cancel()
    }
  }

  private suspend fun LibraryRepository.observeBooksOnce() = observeBooks().first()
}
