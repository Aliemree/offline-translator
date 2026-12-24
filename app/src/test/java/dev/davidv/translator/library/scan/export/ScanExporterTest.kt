package dev.davidv.translator.library.scan.export

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.testing.FakePdfWriter
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import java.io.ByteArrayOutputStream
import java.io.File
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

  private suspend fun LibraryRepository.observeBooksOnce() = observeBooks().first()
}
