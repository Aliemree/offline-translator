package dev.davidv.translator.library

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.data.SegmentTranslationEntity
import dev.davidv.translator.library.pdf.BookUnlocks
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.PdfUnlocker
import dev.davidv.translator.library.pdf.UnlockResult
import dev.davidv.translator.library.pdf.UnlockedPdf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

private class TwoPageHandle : PdfDocumentHandle {
  override val pageCount = 2
  override val pageSizes = listOf(PdfPageSize(595f, 842f), PdfPageSize(595f, 842f))

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(10, 14, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = Unit
}

/** A decrypted copy that is a plain file; [closed] records its release. */
private class FakeCopy(
  override val path: File,
) : UnlockedPdf {
  var closed = false

  override fun close() {
    closed = true
  }
}

/**
 * Password handling of the library: an encrypted file is stored as it came, opened through its
 * decrypted copy while unlocked, and asks again after a relock.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LibraryPasswordTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var booksDir: File
  private lateinit var copyDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var unlocks: BookUnlocks
  private lateinit var repo: LibraryRepository
  private val copies = mutableListOf<FakeCopy>()
  private val opened = mutableListOf<File>()
  private val relocked = mutableListOf<String>()
  private var unlockCalls = 0
  private var needsPasswordCalls = 0

  private val password = "gizli"
  private val encryptedBytes = "%PDF-1.7\n/Encrypt locked\n%%EOF".toByteArray()

  // Files under [copyDir] are decrypted copies and open; any other file is the encrypted book.
  private val opener =
    PdfOpener { file ->
      opened += file
      if (file.parentFile == copyDir) PdfOpenResult.Opened(TwoPageHandle()) else PdfOpenResult.PasswordProtected
    }

  private val unlocker =
    object : PdfUnlocker {
      override fun needsPassword(file: File): Boolean {
        needsPasswordCalls++
        return file.readBytes().contentEquals(encryptedBytes)
      }

      override fun unlock(
        file: File,
        password: String,
      ): UnlockResult {
        unlockCalls++
        if (password != this@LibraryPasswordTest.password) return UnlockResult.WrongPassword
        val copy = FakeCopy(File(copyDir, "copy-${copies.size}.pdf").apply { writeText("%PDF-1.7 plain") })
        copies += copy
        return UnlockResult.Unlocked(copy)
      }
    }

  @Before
  fun setUp() {
    booksDir = folder.newFolder("books")
    copyDir = folder.newFolder("copies")
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    unlocks = BookUnlocks(CoroutineScope(Dispatchers.Unconfined), closeDelayMs = 0)
    unlocks.addChangeListener { relocked += it }
    repo = LibraryRepository(booksDir, db, opener, clock = { 1_000L }, unlocker = unlocker, unlocks = unlocks)
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun import(
    bytes: ByteArray = encryptedBytes,
    password: String? = null,
  ) = repo.import({ ByteArrayInputStream(bytes) }, "Gizli.pdf", null, "Başlıksız", password)

  private fun bookFiles() = booksDir.listFiles().orEmpty().map { it.name }

  @Test
  fun importWithoutPasswordAsksForOneAndKeepsNothing() =
    runBlocking {
      assertEquals(ImportResult.PasswordProtected, import())
      assertTrue(bookFiles().isEmpty())
      assertEquals(0, unlockCalls)
    }

  @Test
  fun wrongPasswordIsReportedAndKeepsNothing() =
    runBlocking {
      assertEquals(ImportResult.WrongPassword, import(password = "yanlış"))
      assertTrue(bookFiles().isEmpty())
      assertTrue(repo.observeBooks().first().isEmpty())
    }

  @Test
  fun rightPasswordStoresTheEncryptedFileAndLeavesTheBookOpen() =
    runBlocking {
      val id = (import(password = password) as ImportResult.Imported).bookId
      val book = repo.book(id)!!

      assertArrayEquals(encryptedBytes, repo.bookFile(book).readBytes())
      assertEquals(2, book.pageCount)
      assertEquals(copies.single().path, unlocks.path(id))
      assertFalse(copies.single().closed)
      assertTrue(repo.open(id) is PdfOpenResult.Opened)
      assertEquals(copies.single().path, opened.last())
    }

  @Test
  fun unreadableCopyIsClosedAndNothingKept() =
    runBlocking {
      val byCopy =
        LibraryRepository(
          booksDir,
          db,
          { file -> if (file.parentFile == copyDir) PdfOpenResult.Unreadable else PdfOpenResult.PasswordProtected },
          unlocker = unlocker,
          unlocks = unlocks,
        )
      val result = byCopy.import({ ByteArrayInputStream(encryptedBytes) }, "Gizli.pdf", null, "Başlıksız", password)

      assertEquals(ImportResult.Unreadable, result)
      assertTrue(copies.single().closed)
      assertTrue(bookFiles().isEmpty())
    }

  @Test
  fun relockedBookAsksAgainAndTheCopyIsClosed() =
    runBlocking {
      val id = (import(password = password) as ImportResult.Imported).bookId

      relocked.clear()
      repo.relock(id)

      assertEquals(listOf(id), relocked)
      assertTrue(copies.single().closed)
      assertNull(unlocks.path(id))
      assertEquals(PdfOpenResult.PasswordProtected, repo.open(id))
    }

  private suspend fun cacheText(bookId: String) {
    db.pageTextDao().upsert(PageTextEntity(bookId, 0, "TEXT_LAYER", "gizli metin", "x1"))
    db.segmentTranslationDao().upsertAll(listOf(SegmentTranslationEntity(bookId, 0, 0, "h", "en>tr", "v1", "gizli çeviri")))
  }

  private suspend fun hasCachedText(bookId: String): Boolean =
    db.pageTextDao().get(bookId, 0) != null || db.segmentTranslationDao().find(bookId, 0, "en>tr", "v1").isNotEmpty()

  @Test
  fun aLockedBookGetsNoCoverDrawnFromItsDecryptedCopy() =
    runBlocking {
      val id = (import(password = password) as ImportResult.Imported).bookId
      repo.awaitCovers()

      assertNull(repo.book(id)!!.coverFileName)
      assertFalse(File(booksDir, "${id}_cover.png").exists())
    }

  @Test
  fun relockDropsTheTextAndTranslationsReadWhileUnlocked() =
    runBlocking {
      val id = (import(password = password) as ImportResult.Imported).bookId
      cacheText(id)
      assertTrue("text read while unlocked is kept while the book stays open", hasCachedText(id))

      repo.relock(id)

      assertFalse(hasCachedText(id))
    }

  @Test
  fun startupCleanupDropsTheCoverTextAndTranslationsOfLockedBooksOnly() =
    runBlocking {
      val locked = (import(password = password) as ImportResult.Imported).bookId
      val plainRepo = LibraryRepository(booksDir, db, { PdfOpenResult.Opened(TwoPageHandle()) }, unlocker = unlocker, unlocks = unlocks)
      val plain =
        (plainRepo.import({ ByteArrayInputStream("%PDF-1.4 plain".toByteArray()) }, "Açık.pdf", null, "x") as ImportResult.Imported)
          .bookId
      plainRepo.awaitCovers()
      // A cover and cached text left by an earlier version or by a process that ended while unlocked.
      File(booksDir, "${locked}_cover.png").writeBytes(byteArrayOf(1, 2, 3))
      db.bookDao().setCover(locked, "${locked}_cover.png")
      cacheText(locked)
      cacheText(plain)
      val restarted =
        LibraryRepository(
          booksDir,
          db,
          opener,
          unlocker = unlocker,
          unlocks = BookUnlocks(CoroutineScope(Dispatchers.Unconfined), closeDelayMs = 0),
        )

      restarted.cleanupOrphans()

      assertNull(restarted.book(locked)!!.coverFileName)
      assertFalse(File(booksDir, "${locked}_cover.png").exists())
      assertFalse(hasCachedText(locked))
      assertTrue(hasCachedText(plain))
      assertTrue(restarted.book(plain)!!.coverFileName != null)
    }

  @Test
  fun unlockOpensTheStoredBookOnlyWithTheRightPassword() =
    runBlocking {
      val id = (import(password = password) as ImportResult.Imported).bookId
      repo.relock(id)

      assertEquals(UnlockResult.WrongPassword, repo.unlock(id, "yanlış"))
      assertEquals(PdfOpenResult.PasswordProtected, repo.open(id))

      assertTrue(repo.unlock(id, password) is UnlockResult.Unlocked)
      assertTrue(repo.open(id) is PdfOpenResult.Opened)
      assertEquals(copies.last().path, repo.readableFile(repo.book(id)!!))
    }

  @Test
  fun unlockOfAnUnknownBookFails() =
    runBlocking {
      assertEquals(UnlockResult.Failed, repo.unlock("missing", password))
    }

  @Test
  fun deleteForgetsTheUnlockedCopy() =
    runBlocking {
      val id = (import(password = password) as ImportResult.Imported).bookId

      repo.delete(id)

      assertNull(unlocks.path(id))
      assertTrue(copies.single().closed)
    }

  @Test
  fun lockedBooksAreFoundOnceAndPlainBooksAreNot() =
    runBlocking {
      val locked = (import(password = password) as ImportResult.Imported).bookId
      val plainRepo = LibraryRepository(booksDir, db, { PdfOpenResult.Opened(TwoPageHandle()) }, unlocker = unlocker, unlocks = unlocks)
      val plain =
        (
          plainRepo.import({
            ByteArrayInputStream("%PDF-1.4 plain".toByteArray())
          }, "Açık.pdf", null, "x") as ImportResult.Imported
        ).bookId
      val books = listOfNotNull(repo.book(locked), repo.book(plain))

      assertEquals(setOf(locked), repo.lockedBookIds(books))
      val calls = needsPasswordCalls
      assertEquals(setOf(locked), repo.lockedBookIds(books))
      assertEquals("the answer is kept per file content", calls, needsPasswordCalls)
    }

  @Test
  fun ownerPasswordOnlyFileImportsWithoutAPrompt() =
    runBlocking {
      // The platform renderer opens a file locked only by an owner password, so no password is asked.
      val plainRepo = LibraryRepository(booksDir, db, { PdfOpenResult.Opened(TwoPageHandle()) }, unlocker = unlocker, unlocks = unlocks)
      val result = plainRepo.import({ ByteArrayInputStream("%PDF-1.7 owner".toByteArray()) }, "Sahip.pdf", null, "x")

      assertTrue(result is ImportResult.Imported)
      assertEquals(0, unlockCalls)
    }
}
