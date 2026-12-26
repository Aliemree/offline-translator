package dev.davidv.translator.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import kotlinx.coroutines.delay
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
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * A document whose page 0 is drawn by [draw] on the caller's thread. [gate] holds every draw the
 * way a long native render does: it does not answer cancellation.
 */
private class CoverDocument(
  private val gate: CountDownLatch? = null,
  private val draw: (widthPx: Int) -> Bitmap = { Bitmap.createBitmap(it, it * 842 / 595, Bitmap.Config.ARGB_8888) },
) : PdfDocumentHandle {
  val renders = AtomicInteger()
  val widths = mutableListOf<Int>()
  val closed = CountDownLatch(1)

  override val pageCount = 1
  override val pageSizes = listOf(PdfPageSize(595f, 842f))

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap {
    renders.incrementAndGet()
    synchronized(widths) { widths += widthPx }
    gate?.await(10, TimeUnit.SECONDS)
    return draw(widthPx)
  }

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = closed.countDown()
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverJobTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    booksDir = folder.newFolder("books")
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun repository(
    document: PdfDocumentHandle,
    coverTimeoutMs: Long = COVER_TIMEOUT_MS,
  ): Pair<LibraryRepository, AtomicInteger> = repository(coverTimeoutMs) { document }

  private fun repository(
    coverTimeoutMs: Long = COVER_TIMEOUT_MS,
    document: () -> PdfDocumentHandle,
  ): Pair<LibraryRepository, AtomicInteger> {
    val opens = AtomicInteger()
    val opener = PdfOpener { opens.incrementAndGet().let { PdfOpenResult.Opened(document()) } }
    return LibraryRepository(booksDir, db, opener, clock = { 1_000L }, coverTimeoutMs = coverTimeoutMs) to opens
  }

  private suspend fun LibraryRepository.importOne(content: String = "harita"): String {
    val result = import({ ByteArrayInputStream("%PDF-1.4\n$content\n%%EOF".toByteArray()) }, "Harita.pdf", null, "Başlıksız")
    return (result as ImportResult.Imported).bookId
  }

  private fun coloured(color: Int): (Int) -> Bitmap =
    { width -> Bitmap.createBitmap(width, width * 842 / 595, Bitmap.Config.ARGB_8888).apply { eraseColor(color) } }

  private fun pdfFile(content: String): File = folder.newFile().apply { writeText("%PDF-1.4\n$content\n%%EOF") }

  @Test
  fun importFinishesBeforeCover() =
    runBlocking {
      val gate = CountDownLatch(1)
      val document = CoverDocument(gate)
      val (repo, _) = repository(document)
      try {
        val start = System.nanoTime()
        val id = repo.importOne()

        assertTrue("import waited for the cover", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2_000)
        // The book is in the library with a placeholder while its cover is still being drawn.
        assertNull(repo.book(id)!!.coverFileName)
      } finally {
        gate.countDown()
      }
      repo.awaitCovers()

      val book = repo.observeBooks().first().single().book
      assertEquals("${book.id}_cover.png", book.coverFileName)
      assertTrue(repo.coverFile(book)!!.isFile)
      assertTrue("the document is closed after the cover", document.closed.await(5, TimeUnit.SECONDS))
    }

  @Test
  fun coverTimeoutKeepsPlaceholderAndIsNotRetried() =
    runBlocking {
      val gate = CountDownLatch(1)
      val document = CoverDocument(gate)
      val (repo, _) = repository(document, coverTimeoutMs = 100)
      val id = repo.importOne()
      repo.awaitCovers()

      assertNull(repo.book(id)!!.coverFileName)
      assertEquals(1, document.renders.get())
      // A native render cannot be stopped; the document stays open until that call returns.
      assertEquals(1L, document.closed.count)

      // The render that missed its time finishes late; its picture is not stored.
      gate.countDown()
      assertTrue(document.closed.await(5, TimeUnit.SECONDS))
      repo.awaitCovers()
      assertNull(repo.book(id)!!.coverFileName)
      assertEquals(listOf("$id.pdf"), booksDir.list()!!.toList())

      // The next start of the app does not try again: a new repository over the same database
      // lists, cleans and opens nothing for the cover.
      val (again, opens) = repository(document, coverTimeoutMs = 100)
      again.cleanupOrphans()
      again.observeBooks().first()
      again.awaitCovers()
      assertEquals(0, opens.get())
      assertEquals(1, document.renders.get())
      assertNull(again.book(id)!!.coverFileName)
    }

  @Test
  fun coverAtMost320pxAnd200Kb() =
    runBlocking {
      // Noise does not compress, so a full 320 px picture of it is far over 200 KB as PNG.
      val noisy: (Int) -> Bitmap = { width ->
        val height = width * 842 / 595
        val random = Random(3)
        val pixels = IntArray(width * height) { random.nextInt() or (0xFF shl 24) }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
      }
      val document = CoverDocument(draw = noisy)
      val (repo, _) = repository(document)
      val id = repo.importOne()
      repo.awaitCovers()

      val cover = repo.coverFile(repo.book(id)!!)
      assertNotNull(cover)
      assertEquals(listOf(COVER_WIDTH_PX), document.widths)
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(cover!!.path, bounds)
      assertTrue("width ${bounds.outWidth}", bounds.outWidth in 1..COVER_WIDTH_PX)
      assertTrue("size ${cover.length()}", cover.length() in 1..COVER_MAX_BYTES.toLong())
      assertFalse(booksDir.list()!!.any { it.startsWith("tmp_") })
    }

  @Test
  fun olderReplaceFinishingLastDoesNotOverwriteNewerCover() =
    runBlocking {
      var current: PdfDocumentHandle = CoverDocument(draw = coloured(Color.WHITE))
      val (repo, _) = repository { current }
      val id = repo.importOne()
      repo.awaitCovers()
      val cover = repo.coverFile(repo.book(id)!!)!!

      // The first replacement's cover is slow, the second one's is quick.
      val slowGate = CountDownLatch(1)
      val slow = CoverDocument(slowGate, coloured(Color.RED))
      current = slow
      assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, pdfFile("first")))
      current = CoverDocument(draw = coloured(Color.BLUE))
      assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, pdfFile("second")))
      // The newer cover is stored before the older render returns.
      withTimeout(5_000) { while (BitmapFactory.decodeFile(cover.path).getPixel(0, 0) != Color.BLUE) delay(20) }

      slowGate.countDown()
      assertTrue(slow.closed.await(5, TimeUnit.SECONDS))
      repo.awaitCovers()
      assertEquals(Color.BLUE, BitmapFactory.decodeFile(cover.path).getPixel(0, 0))
    }

  @Test
  fun coverIsSkippedWhileAnEarlierRenderIsStuck() =
    runBlocking {
      val stuckGate = CountDownLatch(1)
      val stuck = CoverDocument(stuckGate)
      var current: PdfDocumentHandle = stuck
      val (repo, _) = repository(coverTimeoutMs = 100) { current }
      try {
        repo.importOne("stuck")
        repo.awaitCovers()

        // A page-0 render that never returns holds a thread and the file; while it does, the next
        // import keeps its placeholder instead of starting a second render that could hang too.
        val next = CoverDocument()
        current = next
        val id = repo.importOne("next")
        repo.awaitCovers()
        assertEquals(0, next.renders.get())
        assertTrue("the skipped document is closed", next.closed.await(5, TimeUnit.SECONDS))
        assertNull(repo.book(id)!!.coverFileName)
      } finally {
        stuckGate.countDown()
      }
      assertTrue(stuck.closed.await(5, TimeUnit.SECONDS))

      // Once the stuck render has returned, covers are drawn again.
      val after = CoverDocument()
      current = after
      val id = repo.importOne("after")
      repo.awaitCovers()
      assertEquals(1, after.renders.get())
      assertNotNull(repo.book(id)!!.coverFileName)
    }

  @Test
  fun replaceBeforeTheImportCoverIsDrawnShowsTheNewFile() =
    runBlocking {
      val importGate = CountDownLatch(1)
      val imported = CoverDocument(importGate, coloured(Color.RED))
      var current: PdfDocumentHandle = imported
      val (repo, _) = repository { current }
      val id = repo.importOne()
      try {
        // The file is replaced while the import's cover is still being drawn.
        current = CoverDocument(draw = coloured(Color.BLUE))
        assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, pdfFile("new")))
      } finally {
        importGate.countDown()
      }
      assertTrue(imported.closed.await(5, TimeUnit.SECONDS))
      repo.awaitCovers()

      val book = repo.book(id)!!
      assertEquals("${id}_cover.png", book.coverFileName)
      assertEquals(Color.BLUE, BitmapFactory.decodeFile(repo.coverFile(book)!!.path).getPixel(0, 0))
    }

  @Test
  fun replaceWhileACoverIsStuckShowsThePlaceholder() =
    runBlocking {
      var current: PdfDocumentHandle = CoverDocument(draw = coloured(Color.RED))
      val (repo, _) = repository(coverTimeoutMs = 100) { current }
      val id = repo.importOne("first")
      repo.awaitCovers()
      assertNotNull(repo.book(id)!!.coverFileName)

      val stuckGate = CountDownLatch(1)
      current = CoverDocument(stuckGate)
      repo.importOne("stuck")
      repo.awaitCovers()
      try {
        // No cover of the new file can start, so the old file's first page must not stay either.
        current = CoverDocument(draw = coloured(Color.BLUE))
        assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, pdfFile("new")))
        assertNull(repo.book(id)!!.coverFileName)
        assertFalse(File(booksDir, "${id}_cover.png").exists())
      } finally {
        stuckGate.countDown()
      }
    }

  @Test
  fun bookDeletedWhileItsReplacementCoverDrawsLeavesNoCover() =
    runBlocking {
      var current: PdfDocumentHandle = CoverDocument(draw = coloured(Color.RED))
      val (repo, _) = repository { current }
      val id = repo.importOne()
      repo.awaitCovers()

      val gate = CountDownLatch(1)
      val replacement = CoverDocument(gate, coloured(Color.BLUE))
      current = replacement
      try {
        assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, pdfFile("new")))
        repo.delete(id)
      } finally {
        gate.countDown()
      }
      assertTrue(replacement.closed.await(5, TimeUnit.SECONDS))
      repo.awaitCovers()

      // The first page of a deleted book, possibly of a password-protected file, is not left behind.
      assertFalse(booksDir.list()!!.toList().toString(), booksDir.list()!!.any { it.endsWith("_cover.png") })
    }
}
