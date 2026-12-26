package dev.davidv.translator.library

import android.database.sqlite.SQLiteFullException
import android.graphics.Bitmap
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteStatement
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.data.ReadingPositionEntity
import dev.davidv.translator.library.data.SegmentTranslationEntity
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.scan.recognize.PdfPageMeta
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class FakeHandle(
  override val pageCount: Int = 1,
) : PdfDocumentHandle {
  override val pageSizes = listOf(PdfPageSize(595f, 842f))

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(300, 424, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = Unit
}

private class FakeOpener(
  var result: () -> PdfOpenResult = { PdfOpenResult.Opened(FakeHandle()) },
) : PdfOpener {
  var calls = 0

  override suspend fun open(file: File): PdfOpenResult {
    calls++
    return result()
  }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryRepositoryTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var opener: FakeOpener
  private lateinit var repo: LibraryRepository

  @Before
  fun setUp() {
    booksDir = folder.newFolder("books")
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    opener = FakeOpener()
    repo = LibraryRepository(booksDir, db, opener, clock = { 1_000L })
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun pdfBytes(extra: String = "") = "%PDF-1.4\n$extra\n%%EOF".toByteArray()

  // Covers are drawn after the import returns; the helper waits for them so a test reads the row
  // and the files as they settle.
  private suspend fun import(
    bytes: ByteArray,
    name: String? = "Kitap Adı.PDF",
    sizeHint: Long? = null,
  ) = repo.import({ ByteArrayInputStream(bytes) }, name, sizeHint, "Başlıksız").also { repo.awaitCovers() }

  private suspend fun importedId(bytes: ByteArray = pdfBytes("a")): String = (import(bytes) as ImportResult.Imported).bookId

  private fun files(): List<String> {
    runBlocking { repo.awaitCovers() }
    return booksDir.listFiles().orEmpty().map { it.name }
  }

  @Test
  fun importCopiesFileAndInsertsBook() =
    runBlocking {
      val bytes = pdfBytes("content")
      val id = importedId(bytes)

      val book = repo.book(id)!!
      assertArrayEquals(bytes, repo.bookFile(book).readBytes())
      assertEquals(1, book.pageCount)
      assertEquals("Kitap Adı", book.title)
      assertEquals(bytes.size.toLong(), book.fileSizeBytes)
      assertNotNull(repo.coverFile(book))
      assertTrue(repo.coverFile(book)!!.isFile)
      assertEquals(listOf(id), repo.observeBooks().first().map { it.book.id })
    }

  @Test
  fun observeBookFollowsTheRowAndEndsAsNullAfterDelete() =
    runBlocking {
      val id = importedId()
      assertEquals(0, repo.observeBook(id).first()!!.textRevision)

      db.bookDao().replaceFile(id, "sha-new", 10, 2)
      assertEquals(1, repo.observeBook(id).first()!!.textRevision)

      repo.delete(id)
      assertNull(repo.observeBook(id).first())
    }

  @Test
  fun replaceFileClearingTextBumpsRevisionAndDropsOnlyThatBooksPageText() =
    runBlocking {
      val id = importedId(pdfBytes("a"))
      val other = importedId(pdfBytes("b"))
      db.pageTextDao().upsert(PageTextEntity(id, 0, "TEXT_LAYER", "{}", "1"))
      db.pageTextDao().upsert(PageTextEntity(id, 1, "OCR", "{}", "1"))
      db.pageTextDao().upsert(PageTextEntity(other, 0, "TEXT_LAYER", "{}", "1"))
      repo.savePosition(id, 1, 0.5f)

      assertTrue(repo.replaceFileClearingText(id, "sha-new", 10, 2))

      val book = repo.book(id)!!
      assertEquals(1, book.textRevision)
      assertEquals("sha-new", book.sha256)
      assertEquals(2, book.pageCount)
      assertNull(db.pageTextDao().get(id, 0))
      assertNull(db.pageTextDao().get(id, 1))
      assertNotNull(db.pageTextDao().get(other, 0))
      assertEquals(1, repo.position(id)!!.pageIndex)
      assertFalse(repo.replaceFileClearingText("missing", "sha-x", 1, 1))
    }

  @Test
  fun sameContentDifferentNameIsAlreadyInLibrary() =
    runBlocking {
      val bytes = pdfBytes("same")
      val firstId = importedId(bytes)

      val second = import(bytes, name = "Başka.pdf")

      assertEquals(ImportResult.AlreadyInLibrary(firstId), second)
      assertEquals(1, files().count { it.endsWith(".pdf") })
    }

  @Test
  fun nonPdfRejectedAndTempRemoved() =
    runBlocking {
      assertEquals(ImportResult.NotPdf, import("hello".toByteArray()))
      assertTrue(files().isEmpty())
    }

  @Test
  fun passwordProtectedLeavesNoTrace() =
    runBlocking {
      opener.result = { PdfOpenResult.PasswordProtected }

      assertEquals(ImportResult.PasswordProtected, import(pdfBytes()))
      assertTrue(files().isEmpty())
      assertTrue(repo.observeBooks().first().isEmpty())
    }

  @Test
  fun unreadableLeavesNoTrace() =
    runBlocking {
      opener.result = { PdfOpenResult.Unreadable }

      assertEquals(ImportResult.Unreadable, import(pdfBytes()))
      assertTrue(files().isEmpty())
      assertTrue(repo.observeBooks().first().isEmpty())
    }

  @Test
  fun emptyDocumentIsUnreadable() =
    runBlocking {
      opener.result = { PdfOpenResult.Empty }

      assertEquals(ImportResult.Unreadable, import(pdfBytes()))
      assertTrue(files().isEmpty())
    }

  @Test
  fun insufficientStorageWhenHintExceedsSpace() =
    runBlocking {
      // The size limit is lifted, so only the free space can refuse the declared size.
      val unlimited = LibraryRepository(booksDir, db, opener, importLimitBytes = Long.MAX_VALUE)
      val result = unlimited.import({ ByteArrayInputStream(pdfBytes()) }, "Kitap Adı.PDF", Long.MAX_VALUE / 2, "Başlıksız")
      assertEquals(ImportResult.InsufficientStorage, result)
      assertTrue(files().isEmpty())
    }

  /** Serves [served] bytes of a PDF, then blocks in read() until [release] is counted down. */
  private class BlockingStream(
    private val served: Int,
    val reached: CountDownLatch,
    val release: CountDownLatch,
  ) : InputStream() {
    private var position = 0

    override fun read(): Int = throw UnsupportedOperationException()

    override fun read(
      b: ByteArray,
      off: Int,
      len: Int,
    ): Int {
      if (position == 0) {
        val header = "%PDF-1.4\n".toByteArray()
        System.arraycopy(header, 0, b, off, header.size)
        position = header.size
        return header.size
      }
      if (position >= served) {
        reached.countDown()
        release.await(10, TimeUnit.SECONDS)
        java.util.Arrays.fill(b, off, off + len, 0)
        return len
      }
      val n = minOf(len, served - position)
      java.util.Arrays.fill(b, off, off + n, 0)
      position += n
      return n
    }
  }

  @Test
  fun cancelledImportLeavesNoTrace() =
    runBlocking {
      val reached = CountDownLatch(1)
      val release = CountDownLatch(1)
      val job =
        launch(Dispatchers.Default) {
          repo.import({ BlockingStream(1024 * 1024, reached, release) }, "Büyük.pdf", null, "Başlıksız")
        }
      assertTrue(reached.await(10, TimeUnit.SECONDS))

      job.cancel()
      release.countDown()
      job.join()

      assertTrue(job.isCancelled)
      assertTrue(files().isEmpty())
      assertTrue(repo.observeBooks().first().isEmpty())
    }

  /** A PDF header, then blocks until released, then ends. */
  private class GatedStream(
    val reached: CountDownLatch,
    val release: CountDownLatch,
  ) : InputStream() {
    private var sentHeader = false

    override fun read(): Int = throw UnsupportedOperationException()

    override fun read(
      b: ByteArray,
      off: Int,
      len: Int,
    ): Int {
      if (!sentHeader) {
        sentHeader = true
        val header = "%PDF-1.4\n".toByteArray()
        System.arraycopy(header, 0, b, off, header.size)
        return header.size
      }
      reached.countDown()
      release.await(10, TimeUnit.SECONDS)
      return -1
    }
  }

  @Test
  fun cleanupOrphansWaitsForRunningImport() =
    runBlocking {
      val reached = CountDownLatch(1)
      val release = CountDownLatch(1)
      val importJob =
        async(Dispatchers.Default) {
          repo.import({ GatedStream(reached, release) }, "Kitap.pdf", null, "Başlıksız")
        }
      assertTrue(reached.await(10, TimeUnit.SECONDS))
      val cleanupJob = launch(Dispatchers.Default) { repo.cleanupOrphans() }
      // Cleanup must be queued behind the import; give it time to run if it were not.
      delay(300)
      assertTrue(cleanupJob.isActive)

      release.countDown()
      val result = importJob.await()
      cleanupJob.join()

      val id = (result as ImportResult.Imported).bookId
      assertTrue(repo.bookFile(repo.book(id)!!).isFile)
    }

  @Test
  fun importCreatesMissingBooksDirBeforeSpaceCheck() =
    runBlocking {
      booksDir.deleteRecursively()

      val result = import(pdfBytes(), sizeHint = 1024)

      assertTrue(result is ImportResult.Imported)
    }

  @Test
  fun documentTitleIsStoredInsteadOfTheFileName() =
    runBlocking {
      val titled =
        LibraryRepository(booksDir, db, opener, clock = { 1_000L }, documentTitle = { "Dr Jekyll ve Mr Hyde | Gutenberg" })
      val result = titled.import({ ByteArrayInputStream(pdfBytes("t")) }, "en_jekyll_hyde_stevenson.pdf", null, "Başlıksız")

      assertEquals("Dr Jekyll ve Mr Hyde", titled.book((result as ImportResult.Imported).bookId)!!.title)
    }

  @Test
  fun fileNameIsMadeReadableWithoutADocumentTitle() =
    runBlocking {
      val id = (import(pdfBytes("f"), name = "en_jekyll_hyde_stevenson.pdf") as ImportResult.Imported).bookId

      assertEquals("Jekyll Hyde Stevenson", repo.book(id)!!.title)
    }

  @Test
  fun blankDisplayNameUsesFallbackTitle() =
    runBlocking {
      val id = (import(pdfBytes(), name = null) as ImportResult.Imported).bookId

      assertEquals("Başlıksız", repo.book(id)!!.title)
    }

  @Test
  fun deleteRemovesRowAndFiles() =
    runBlocking {
      val id = importedId()
      val book = repo.book(id)!!
      assertTrue(repo.coverFile(book)!!.isFile)

      repo.delete(id)

      assertNull(repo.book(id))
      assertFalse(repo.bookFile(book).exists())
      assertFalse(repo.coverFile(book)!!.exists())
    }

  @Test
  fun deleteRemovesTheBooksKeptScanOriginals() =
    runBlocking {
      val id = importedId()
      val kept = File(booksDir, "${id}_orig").apply { mkdirs() }
      File(kept, "orig_a.jpg").writeBytes(byteArrayOf(1))
      val otherBook = File(booksDir, "other_orig").apply { mkdirs() }

      repo.delete(id)

      assertFalse(kept.exists())
      assertTrue(otherBook.isDirectory)
    }

  @Test
  fun deleteTellsEveryListenerAfterTheBookIsGone() =
    runBlocking {
      val id = importedId()
      val book = repo.book(id)!!
      val seen = mutableListOf<String>()
      repo.addDeleteListener { deleted ->
        // A listener sees the book already removed, so nothing it drops is recreated from it.
        assertNull(repo.book(deleted))
        assertFalse(repo.bookFile(book).exists())
        seen += "first:$deleted"
      }
      repo.addDeleteListener { deleted -> seen += "second:$deleted" }

      repo.delete(id)
      repo.delete("not-a-book")

      assertEquals(listOf("first:$id", "second:$id"), seen)
    }

  @Test
  fun cleanupOrphansRemovesTempAndUnreferencedFiles() =
    runBlocking {
      val id = importedId()
      val book = repo.book(id)!!
      File(booksDir, "tmp_x.pdf").writeText("x")
      File(booksDir, "ghost.pdf").writeText("x")
      File(booksDir, "ghost_cover.png").writeText("x")

      repo.cleanupOrphans()

      assertEquals(setOf(book.fileName, book.coverFileName), files().toSet())
    }

  @Test
  fun savePositionPreservesSegmentId() =
    runBlocking {
      val id = importedId()
      db.readingPositionDao().upsert(ReadingPositionEntity(id, 0, 0f, "p0:s1", 1))

      repo.savePosition(id, 4, 0.25f)

      val position = repo.position(id)!!
      assertEquals(4, position.pageIndex)
      assertEquals(0.25f, position.pageOffsetFraction, 0f)
      assertEquals("p0:s1", position.segmentId)
    }

  @Test
  fun narrationPositionKeepsOffsetOnlyOnTheSamePage() =
    runBlocking {
      val id = importedId()
      repo.savePosition(id, 3, 0.4f)

      repo.saveNarrationPosition(id, 3, "p3:s1")
      assertEquals(ReadingPositionEntity(id, 3, 0.4f, "p3:s1", 1_000L), repo.position(id))

      repo.saveNarrationPosition(id, 4, "p4:s0")
      assertEquals(ReadingPositionEntity(id, 4, 0f, "p4:s0", 1_000L), repo.position(id))
    }

  @Test
  fun narrationPositionOfDeletedBookIsNotWritten() =
    runBlocking {
      val id = importedId()
      repo.delete(id)

      repo.saveNarrationPosition(id, 0, "p0:s0")

      assertNull(repo.position(id))
    }

  @Test
  fun toggleBookmarkAddsThenRemoves() =
    runBlocking {
      val id = importedId()

      assertTrue(repo.toggleBookmark(id, 3))
      assertEquals(listOf(3), repo.observeBookmarks(id).first().map { it.pageIndex })
      assertFalse(repo.toggleBookmark(id, 3))
      assertTrue(repo.observeBookmarks(id).first().isEmpty())
    }

  @Test
  fun openMissingFileIsUnreadable() =
    runBlocking {
      val id = importedId()
      repo.bookFile(repo.book(id)!!).delete()
      opener.calls = 0

      assertEquals(PdfOpenResult.Unreadable, repo.open(id))
      assertEquals(0, opener.calls)
    }

  @Test
  fun openUnknownBookIsUnreadable() =
    runBlocking {
      assertEquals(PdfOpenResult.Unreadable, repo.open("missing"))
      assertEquals(0, opener.calls)
    }

  @Test
  fun importScanSetsOriginAndMeta() =
    runBlocking {
      val pdf = folder.newFile("out.pdf").apply { writeBytes(pdfBytes("scan")) }

      val result = repo.importScan(pdf, "Tarama 23 Ara 2026 14.05", BookOrigin.SCAN, """{"pages":3}""")

      val id = (result as ImportResult.Imported).bookId
      val book = repo.book(id)!!
      assertEquals(BookOrigin.SCAN.dbValue, book.origin)
      assertEquals("""{"pages":3}""", book.originMeta)
      assertEquals("Tarama 23 Ara 2026 14.05", book.title)
      assertArrayEquals(pdf.readBytes(), repo.bookFile(book).readBytes())
    }

  @Test
  fun importScanOfKnownContentLeavesTheExistingBooksOrigin() =
    runBlocking {
      val bytes = pdfBytes("same")
      val first = importedId(bytes)
      val pdf = folder.newFile("again.pdf").apply { writeBytes(bytes) }

      val result = repo.importScan(pdf, "Tarama", BookOrigin.HANDWRITING, "{}")

      assertEquals(ImportResult.AlreadyInLibrary(first), result)
      assertEquals(BookOrigin.IMPORTED.dbValue, repo.book(first)!!.origin)
    }

  @Test
  fun deleteRemovesOriginalsDir() =
    runBlocking {
      val id = importedId()
      val dir = repo.originalsDir(id).apply { mkdirs() }
      File(dir, "orig_1.jpg").writeBytes(byteArrayOf(1, 2, 3))

      repo.delete(id)

      assertFalse(dir.exists())
    }

  @Test
  fun cleanupRemovesOrphanOriginalsDirsOnly() =
    runBlocking {
      val id = importedId()
      val kept = repo.originalsDir(id).apply { mkdirs() }
      File(kept, "orig_1.jpg").writeBytes(byteArrayOf(1))
      val orphan = File(booksDir, "gone-book_orig").apply { mkdirs() }
      File(orphan, "orig_2.jpg").writeBytes(byteArrayOf(2))
      val unrelatedDir = File(booksDir, "notes").apply { mkdirs() }

      repo.cleanupOrphans()

      assertTrue(File(kept, "orig_1.jpg").isFile)
      assertFalse(orphan.exists())
      assertTrue(unrelatedDir.isDirectory)
    }

  @Test
  fun originalsDirIsUnderBooksSoExcludedFromBackup() {
    val relative = repo.originalsDir("abc").relativeTo(booksDir.parentFile!!).invariantSeparatorsPath
    assertTrue(relative, relative.startsWith("books/"))
    assertEquals(booksDir, repo.originalsDir("abc").parentFile)

    for (name in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
      val xml = File("src/main/res/xml/$name").readText()
      val exclusions = Regex("""<exclude\s+domain="file"\s+path="books/"\s*/>""").findAll(xml).count()
      // Cloud backup and device transfer each need the exclusion in the newer rules file.
      val expected = if (name == "data_extraction_rules.xml") 2 else 1
      assertEquals(name, expected, exclusions)
    }
  }

  @Test
  fun aCoverOrTitleThatNeverFinishesDoesNotHoldTheImport() =
    runBlocking {
      val release = CountDownLatch(1)
      val closed = CountDownLatch(1)
      val hangingDocument =
        object : PdfDocumentHandle by FakeHandle() {
          override suspend fun renderPage(
            pageIndex: Int,
            widthPx: Int,
          ): Bitmap {
            kotlinx.coroutines.awaitCancellation()
          }

          override fun close() = closed.countDown()
        }
      opener.result = { PdfOpenResult.Opened(hangingDocument) }
      val bounded =
        LibraryRepository(
          booksDir,
          db,
          opener,
          clock = { 1_000L },
          documentTitle = {
            release.await(10, TimeUnit.SECONDS)
            "Geç Başlık"
          },
          importStepTimeoutMs = 100,
        )
      try {
        val start = System.nanoTime()
        val result = bounded.import({ ByteArrayInputStream(pdfBytes("hang")) }, "Kitap.pdf", null, "Başlıksız")
        assertTrue("import took too long", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 3_000)

        val book = bounded.book((result as ImportResult.Imported).bookId)!!
        assertEquals("Kitap", book.title)
        assertNull(book.coverFileName)
        // The document stays with the cover step, which still runs: it is not closed under it.
        assertEquals(1L, closed.count)
      } finally {
        release.countDown()
      }
    }

  private fun tempPdf(extra: String): File = folder.newFile("replace-$extra.pdf").apply { writeBytes(pdfBytes(extra)) }

  private suspend fun storeTextAndTranslation(id: String) {
    db.pageTextDao().upsert(PageTextEntity(id, 0, "TEXT_LAYER", "{}", "1"))
    db.segmentTranslationDao().upsertAll(listOf(SegmentTranslationEntity(id, 0, 0, "h", "tr-en", "v1", "Hello")))
  }

  @Test
  fun replaceScanFileKeepsIdAndPositionAndBumpsRevision() =
    runBlocking {
      val id = importedId(pdfBytes("old"))
      repo.savePosition(id, 0, 0.25f)
      val before = repo.book(id)!!
      opener.result = { PdfOpenResult.Opened(FakeHandle()) }

      assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, tempPdf("new"), originMeta = "{\"pages\":1}"))

      val book = repo.book(id)!!
      assertEquals(before.fileName, book.fileName)
      assertArrayEquals(pdfBytes("new"), repo.bookFile(book).readBytes())
      assertEquals(before.textRevision + 1, book.textRevision)
      assertTrue(book.sha256 != before.sha256)
      assertEquals(pdfBytes("new").size.toLong(), book.fileSizeBytes)
      assertEquals("{\"pages\":1}", book.originMeta)
      assertEquals(0.25f, repo.position(id)!!.pageOffsetFraction)
      // The temporary file is consumed and nothing is left beside the book.
      assertEquals(setOf("$id.pdf", "${id}_cover.png"), files().toSet())
    }

  @Test
  fun replaceDropsPageTextsAndTranslations() =
    runBlocking {
      val id = importedId(pdfBytes("a"))
      val other = importedId(pdfBytes("b"))
      storeTextAndTranslation(id)
      storeTextAndTranslation(other)

      assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, tempPdf("c")))

      assertNull(db.pageTextDao().get(id, 0))
      assertTrue(db.segmentTranslationDao().find(id, 0, "tr-en", "v1").isEmpty())
      assertNotNull(db.pageTextDao().get(other, 0))
      assertEquals(1, db.segmentTranslationDao().find(other, 0, "tr-en", "v1").size)
    }

  @Test
  fun replaceNotifiesListeners() =
    runBlocking {
      val id = importedId(pdfBytes("a"))
      val heard = mutableListOf<Pair<String, Int>>()
      repo.addReplaceListener { bookId, _ -> heard += bookId to repo.book(bookId)!!.textRevision }

      repo.replaceScanFile(id, tempPdf("b"))
      // A failed replacement tells nobody.
      opener.result = { PdfOpenResult.Unreadable }
      repo.replaceScanFile(id, tempPdf("c"))

      assertEquals(listOf(id to 1), heard)
    }

  @Test
  fun unreadableTempLeavesBookUntouched() =
    runBlocking {
      val id = importedId(pdfBytes("a"))
      storeTextAndTranslation(id)
      val before = repo.book(id)!!
      val notPdf = folder.newFile("broken.pdf").apply { writeText("not a pdf") }
      opener.result = { PdfOpenResult.Unreadable }

      assertEquals(ReplaceResult.Unreadable, repo.replaceScanFile(id, tempPdf("b")))
      assertEquals(ReplaceResult.Unreadable, repo.replaceScanFile(id, notPdf))
      assertEquals(ReplaceResult.NotFound, repo.replaceScanFile("missing", tempPdf("c")))

      assertEquals(before, repo.book(id))
      assertArrayEquals(pdfBytes("a"), repo.bookFile(before).readBytes())
      assertNotNull(db.pageTextDao().get(id, 0))
      assertEquals(setOf("$id.pdf", "${id}_cover.png"), files().toSet())
    }

  private fun replacingRepo(rename: (File, File) -> Boolean) =
    LibraryRepository(booksDir, db, opener, clock = {
      1_000L
    }, renameFile = rename)

  @Test
  fun replaceKeepsOldFileAndRowWhenTheMoveFails() =
    runBlocking {
      val failing = replacingRepo { _, _ -> false }
      val id =
        failing.import(
          { ByteArrayInputStream(pdfBytes("a")) },
          "Kitap.pdf",
          null,
          "Kitap",
        ).let { (it as ImportResult.Imported).bookId }
      failing.awaitCovers()
      storeTextAndTranslation(id)
      val before = failing.book(id)!!

      val result = failing.replaceScanFile(id, tempPdf("b"), originMeta = "{\"pages\":1}")

      assertTrue(result is ReplaceResult.Failed)
      assertEquals(before, failing.book(id))
      assertArrayEquals(pdfBytes("a"), failing.bookFile(before).readBytes())
      assertNotNull(db.pageTextDao().get(id, 0))
      assertEquals(setOf("$id.pdf", "${id}_cover.png"), files().toSet())
    }

  @Test
  fun replacePutsOldFileBackWhenTheCommitFailsAfterTheMove() =
    runBlocking {
      // The new file moves into place, then the transaction fails as a full disk fails its commit.
      val failing =
        replacingRepo { from, to ->
          check(from.renameTo(to))
          throw SQLiteFullException("database or disk is full")
        }
      val id =
        failing.import(
          { ByteArrayInputStream(pdfBytes("a")) },
          "Kitap.pdf",
          null,
          "Kitap",
        ).let { (it as ImportResult.Imported).bookId }
      failing.awaitCovers()
      failing.savePosition(id, 0, 0.5f)
      val before = failing.book(id)!!
      val heard = mutableListOf<String>()
      failing.addReplaceListener { bookId, _ -> heard += bookId }

      val result = failing.replaceScanFile(id, tempPdf("b"))

      assertTrue((result as ReplaceResult.Failed).e is SQLiteFullException)
      assertEquals(before, failing.book(id))
      assertArrayEquals(pdfBytes("a"), failing.bookFile(before).readBytes())
      assertEquals(0.5f, failing.position(id)!!.pageOffsetFraction)
      assertTrue(heard.isEmpty())
      assertEquals(setOf("$id.pdf", "${id}_cover.png"), files().toSet())
    }

  @Test
  fun replaceListenersGetATimeTakenAfterTheMove() =
    runBlocking {
      var movedAt = 0L
      val timed =
        replacingRepo { from, to ->
          from.renameTo(to).also { movedAt = System.nanoTime() }
        }
      val id =
        timed.import(
          { ByteArrayInputStream(pdfBytes("a")) },
          "Kitap.pdf",
          null,
          "Kitap",
        ).let { (it as ImportResult.Imported).bookId }
      timed.awaitCovers()
      var heard = 0L
      timed.addReplaceListener { _, replacedAt -> heard = replacedAt }

      assertEquals(ReplaceResult.Replaced, timed.replaceScanFile(id, tempPdf("b")))

      // An opening that started while the file moved is older than the time the listeners get.
      assertTrue(heard >= movedAt)
    }

  @Test
  fun replaceWithoutRoomForTheCopiesFailsAsOutOfSpaceBeforeWriting() =
    runBlocking {
      val id = importedId(pdfBytes("a"))
      val before = repo.book(id)!!
      // A sparse file larger than the free space: its length counts, its blocks are not written.
      val huge = folder.newFile("huge.pdf")
      RandomAccessFile(huge, "rw").use { it.setLength(booksDir.usableSpace + 1) }
      val heard = mutableListOf<String>()
      repo.addReplaceListener { bookId, _ -> heard += bookId }

      val result = repo.replaceScanFile(id, huge)

      assertTrue((result as ReplaceResult.Failed).e.message!!.contains("ENOSPC"))
      assertEquals(before, repo.book(id))
      assertArrayEquals(pdfBytes("a"), repo.bookFile(before).readBytes())
      assertTrue(heard.isEmpty())
      assertFalse(huge.exists())
      assertEquals(setOf("$id.pdf", "${id}_cover.png"), files().toSet())
    }

  @Test
  fun replaceMovesPositionAndBookmarksToTheSameScanPages() =
    runBlocking {
      val id = importedId(pdfBytes("old"))
      // Old file: scan page 0 (text, original), scan page 1 (text, original).
      val old =
        ScanOriginMeta(
          pdfPages =
            listOf(
              PdfPageMeta(scanPage = 0, mode = "TEXT", verified = true, flagged = 0, appendedOriginal = true),
              PdfPageMeta(scanPage = 1, mode = "TEXT", verified = true, flagged = 0, appendedOriginal = true),
            ),
        )
      db.bookDao().setOrigin(id, BookOrigin.HANDWRITING.dbValue, old.encode())
      repo.savePosition(id, 2, 0.3f)
      repo.toggleBookmark(id, 1)
      repo.toggleBookmark(id, 3)
      // The corrected text of scan page 0 now runs over two pages.
      val new = old.copy(pdfPages = listOf(old.pdfPages[0].copy(textPages = 2), old.pdfPages[1]))
      opener.result = { PdfOpenResult.Opened(FakeHandle(pageCount = 5)) }

      assertEquals(ReplaceResult.Replaced, repo.replaceScanFile(id, tempPdf("new"), originMeta = new.encode()))

      assertEquals(3, repo.position(id)!!.pageIndex)
      assertEquals(0.3f, repo.position(id)!!.pageOffsetFraction)
      assertEquals(listOf(2, 4), repo.observeBookmarks(id).first().map { it.pageIndex })
    }

  @Test
  fun replaceIsAtomicOnCrash() =
    runBlocking {
      val id = importedId(pdfBytes("a"))
      val before = repo.book(id)!!
      val failure = IllegalStateException("native crash")
      opener.result = { throw failure }

      val result = repo.replaceScanFile(id, tempPdf("b"))

      assertEquals(ReplaceResult.Failed(failure), result)
      assertEquals(before, repo.book(id))
      assertArrayEquals(pdfBytes("a"), repo.bookFile(before).readBytes())
      assertEquals(setOf("$id.pdf", "${id}_cover.png"), files().toSet())
    }

  @Test
  fun savePositionTriesAgainAfterADiskFullWrite() =
    runBlocking {
      val failOnce = FailFirstPositionWrite()
      val fullOnce =
        Room
          .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OkumaHaneDatabase::class.java)
          .openHelperFactory(failOnce)
          .build()
      try {
        val repo = LibraryRepository(booksDir, fullOnce, opener, clock = { 1_000L })
        val id = (repo.import({ ByteArrayInputStream(pdfBytes("a")) }, "Kitap.pdf", null, "Kitap") as ImportResult.Imported).bookId
        repo.awaitCovers()
        failOnce.armed = true

        repo.savePosition(id, 3, 0.25f)

        assertTrue("the first write must have failed", failOnce.failed)
        assertEquals(3, repo.position(id)!!.pageIndex)
        assertEquals(0.25f, repo.position(id)!!.pageOffsetFraction)
      } finally {
        fullOnce.close()
      }
    }
}

/**
 * Opens databases whose first write to `reading_positions` after [armed] is set fails as a full
 * disk fails it; later writes go through.
 */
private class FailFirstPositionWrite : SupportSQLiteOpenHelper.Factory {
  @Volatile var armed = false

  @Volatile var failed = false

  private val framework = FrameworkSQLiteOpenHelperFactory()

  override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
    val helper = framework.create(configuration)
    return object : SupportSQLiteOpenHelper by helper {
      override val writableDatabase: SupportSQLiteDatabase get() = wrap(helper.writableDatabase)
      override val readableDatabase: SupportSQLiteDatabase get() = wrap(helper.readableDatabase)
    }
  }

  private fun wrap(db: SupportSQLiteDatabase): SupportSQLiteDatabase =
    object : SupportSQLiteDatabase by db {
      override fun compileStatement(sql: String): SupportSQLiteStatement {
        if (armed && !failed && sql.contains("reading_positions") && !sql.trimStart().startsWith("SELECT", ignoreCase = true)) {
          failed = true
          throw SQLiteFullException("database or disk is full")
        }
        return db.compileStatement(sql)
      }
    }
}
