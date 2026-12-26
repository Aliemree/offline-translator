package dev.davidv.translator.storage

import android.database.sqlite.SQLiteFullException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.data.SegmentTranslationDao
import dev.davidv.translator.library.data.SegmentTranslationEntity
import dev.davidv.translator.library.text.FakeBookEngine
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.TranslationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class StorageViewModelTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var booksDir: File
  private lateinit var packDir: File
  private lateinit var scanRoot: File

  @Before
  fun setUp() {
    Dispatchers.setMain(Dispatchers.Unconfined)
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    packDir = tmp.newFolder("files")
    booksDir = File(packDir, "books").apply { mkdirs() }
    scanRoot = tmp.newFolder("scan")
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  private fun sizes() = StorageSizes(db, booksDir, { packDir }, scanRoot, usableBytes = { FREE })

  private fun write(
    file: File,
    bytes: Int,
  ) {
    file.parentFile?.mkdirs()
    file.writeBytes(ByteArray(bytes))
  }

  private suspend fun book(
    id: String,
    title: String,
    cover: Boolean = false,
  ) {
    db.bookDao().insert(BookEntity(id, title, "$id.pdf", "sha-$id", 0, 1, 0, null, if (cover) "${id}_cover.png" else null))
  }

  private suspend fun translation(
    bookId: String,
    page: Int,
    text: String,
  ) {
    db.segmentTranslationDao().upsertAll(listOf(SegmentTranslationEntity(bookId, page, 0, "h", "en>tr", "v1", text)))
  }

  private suspend fun waitUntil(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(5) }
  }

  @Test
  fun sizesPerBook() =
    runBlocking {
      book("a", "Alfa", cover = true)
      book("b", "Beta")
      write(File(booksDir, "a.pdf"), 1000)
      write(File(booksDir, "a_cover.png"), 50)
      write(File(booksDir, "a_orig/orig_1.jpg"), 300)
      write(File(booksDir, "b.pdf"), 2000)
      db.pageTextDao().upsert(PageTextEntity("a", 0, "TEXT_LAYER", "ç".repeat(100), "x1"))
      translation("a", 0, "ü".repeat(50))
      // Packs: everything under the pack directory except the library's books.
      write(File(packDir, "bin/model.bin"), 4000)
      write(File(packDir, "dictionaries/en.dict"), 500)
      db.scanSessionDao().insert(ScanSessionEntity("s1", "Taslak", "PRINTED", "CAPTURING", "AUTO", false, 0, 0, null))
      db.scanSessionDao().insert(ScanSessionEntity("s2", "Bitti", "PRINTED", "DONE", "AUTO", false, 0, 0, null))
      write(File(scanRoot, "s1/orig_1.jpg"), 700)
      write(File(scanRoot, "s2/orig_1.jpg"), 9000)

      val snapshot = sizes().snapshot()

      assertEquals(listOf("Alfa", "Beta"), snapshot.books.map { it.title })
      val a = snapshot.books.first()
      assertEquals(1350L, a.fileBytes)
      // UTF-8: "ç" and "ü" are two bytes each; a translation row also counts its key columns.
      assertEquals(200L, a.textBytes)
      assertEquals(100L + "h".length + "en>tr".length + "v1".length, a.translationBytes)
      val b = snapshot.books.last()
      assertEquals(BookStorage("b", "Beta", 2000, 0, 0), b)
      assertEquals(4500L, snapshot.packBytes)
      assertEquals(1, snapshot.draftCount)
      assertEquals(700L, snapshot.draftBytes)
      assertEquals(FREE, snapshot.freeBytes)
      assertTrue(snapshot.databaseBytes > 0)
    }

  @Test
  fun booksAreListedAndSortedByTheTitleTheLibraryShows() =
    runBlocking {
      book("a", "Zeytin dalı")
      book("b", "osmanli_tarihi_cilt_1")

      val snapshot = sizes().snapshot()

      assertEquals(listOf("Osmanli Tarihi Cilt 1", "Zeytin dalı"), snapshot.books.map { it.title })
    }

  @Test
  fun aFirstReadThatFailsSaysSoAndCanBeTriedAgain() =
    runBlocking {
      var broken = true
      val sizes = StorageSizes(db, booksDir, { if (broken) throw java.io.IOException("listing failed") else packDir }, scanRoot, { FREE })
      val viewModel = StorageViewModel(sizes, Dispatchers.IO)
      waitUntil { viewModel.state.value.loadFailed }
      assertNull(viewModel.state.value.snapshot)

      broken = false
      viewModel.refresh()
      waitUntil { viewModel.state.value.snapshot != null }
      assertFalse(viewModel.state.value.loadFailed)
    }

  @Test
  fun clearAllNeedsConfirmation() =
    runBlocking {
      book("a", "Alfa")
      book("b", "Beta")
      translation("a", 0, "bir")
      translation("b", 0, "iki")
      val viewModel = StorageViewModel(sizes(), Dispatchers.IO)
      waitUntil { viewModel.state.value.snapshot != null }

      viewModel.requestClear(ClearTarget.All)
      assertEquals(ClearTarget.All, viewModel.state.value.confirming)
      assertEquals(
        2,
        db.segmentTranslationDao().find("a", 0, "en>tr", "v1").size + db.segmentTranslationDao().find("b", 0, "en>tr", "v1").size,
      )

      viewModel.dismissClear()
      assertNull(viewModel.state.value.confirming)
      assertEquals(1, db.segmentTranslationDao().find("a", 0, "en>tr", "v1").size)

      viewModel.requestClear(ClearTarget.Book("a", "Alfa"))
      viewModel.confirmClear()
      waitUntil { viewModel.state.value.snapshot?.books?.first()?.translationBytes == 0L && !viewModel.state.value.clearing }
      assertEquals(0, db.segmentTranslationDao().find("a", 0, "en>tr", "v1").size)
      assertEquals(1, db.segmentTranslationDao().find("b", 0, "en>tr", "v1").size)

      viewModel.requestClear(ClearTarget.All)
      viewModel.confirmClear()
      waitUntil { viewModel.state.value.snapshot?.books?.all { it.translationBytes == 0L } == true && !viewModel.state.value.clearing }
      assertEquals(0, db.segmentTranslationDao().find("b", 0, "en>tr", "v1").size)
      assertNull(viewModel.state.value.confirming)
    }

  @Test
  fun sqliteFullShowsWarningOncePerSession() =
    runBlocking {
      book("a", "Alfa")
      val real = db.segmentTranslationDao()
      var writes = 0
      val full =
        object : SegmentTranslationDao() {
          override suspend fun find(
            bookId: String,
            pageIndex: Int,
            pair: String,
            modelVersion: String,
          ) = real.find(bookId, pageIndex, pair, modelVersion)

          override suspend fun upsertAll(rows: List<SegmentTranslationEntity>) {
            writes++
            throw SQLiteFullException("database or disk is full")
          }

          override suspend fun deleteStale(
            bookId: String,
            pageIndex: Int,
            pair: String,
            lastSegmentIndex: Int,
            segmentIndices: List<Int>,
          ) = 0

          override suspend fun deleteForBook(bookId: String) = real.deleteForBook(bookId)
        }
      val notice = DiskFullNotice()
      val engine = FakeBookEngine().apply { pairs = setOf("en" to "tr") }
      val repository = TranslationRepository(full, engine, HeavyWorkQueue(Dispatchers.IO), Dispatchers.IO, notice)

      // The translation is shown although it could not be cached.
      val first = repository.translations("a", listOf(Segment("p0:s0", 0, 0, "One.", 0, emptyList())), "en", 0)
      assertEquals(1, first.size)
      assertTrue(writes >= 1)
      assertTrue(notice.pending.value)

      notice.consume()
      assertFalse(notice.pending.value)
      repository.translations("a", listOf(Segment("p1:s0", 1, 0, "Two.", 0, emptyList())), "en", 0)
      assertTrue(writes >= 2)
      assertFalse("the warning is shown once per session", notice.pending.value)
    }

  @Test
  fun positionWriteRetriedSilently() =
    runBlocking {
      var tries = 0
      val stored =
        retryOnDiskFull(delaysMs = listOf(1, 1, 1)) {
          tries++
          if (tries < 3) throw SQLiteFullException("database or disk is full")
          "saved"
        }
      assertEquals("saved", stored)
      assertEquals(3, tries)

      // Other database errors are not retried.
      tries = 0
      try {
        retryOnDiskFull(delaysMs = listOf(1, 1, 1)) {
          tries++
          throw android.database.sqlite.SQLiteConstraintException("x")
        }
        fail("expected the constraint error")
      } catch (_: android.database.sqlite.SQLiteConstraintException) {
      }
      assertEquals(1, tries)

      // A disk that stays full fails after the last wait, so the caller can log it.
      tries = 0
      try {
        retryOnDiskFull(delaysMs = listOf(1, 1)) {
          tries++
          throw SQLiteFullException("database or disk is full")
        }
        fail("expected the full-disk error")
      } catch (_: SQLiteFullException) {
      }
      assertEquals(3, tries)
    }

  private companion object {
    const val FREE = 123_456_789L
  }
}
