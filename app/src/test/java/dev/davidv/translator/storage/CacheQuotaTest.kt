package dev.davidv.translator.storage

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.BookmarkEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.data.ReadingPositionEntity
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.data.SegmentTranslationEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CacheQuotaTest {
  private lateinit var db: OkumaHaneDatabase

  private val now = 1_000L * DAY_MS

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun book(
    id: String,
    openedDaysAgo: Int?,
  ) {
    db.bookDao().insert(
      BookEntity(id, "Title $id", "$id.pdf", "sha-$id", 1024, 10, 0, openedDaysAgo?.let { now - it * DAY_MS }, null),
    )
  }

  /** One translation row of about [ROW_BYTES] bytes. */
  private suspend fun translation(
    bookId: String,
    page: Int = 0,
    version: String = CURRENT,
  ) {
    db.segmentTranslationDao().upsertAll(
      listOf(SegmentTranslationEntity(bookId, page, 0, "h$page$version", PAIR, version, filler())),
    )
  }

  /** One page text row of about [ROW_BYTES] bytes. */
  private suspend fun pageText(
    bookId: String,
    page: Int = 0,
  ) {
    db.pageTextDao().upsert(PageTextEntity(bookId, page, "TEXT_LAYER", filler(), "x1"))
  }

  private fun filler() = "a".repeat(ROW_BYTES)

  private fun count(sql: String): Int =
    db.openHelper.writableDatabase.query(sql).use {
      it.moveToFirst()
      it.getInt(0)
    }

  private fun translations(bookId: String) = count("SELECT COUNT(*) FROM segment_translations WHERE bookId = '$bookId'")

  private fun pageTexts(bookId: String) = count("SELECT COUNT(*) FROM page_texts WHERE bookId = '$bookId'")

  /** A book removed while foreign keys were off, so its cache rows stay behind as orphans. */
  private suspend fun orphanWithTranslation(id: String) {
    book(id, openedDaysAgo = 1)
    translation(id)
    val sqlite = db.openHelper.writableDatabase
    sqlite.execSQL("PRAGMA foreign_keys = OFF")
    sqlite.execSQL("DELETE FROM books WHERE id = '$id'")
    sqlite.execSQL("PRAGMA foreign_keys = ON")
  }

  private fun quota(
    quotaBytes: Long,
    protected: () -> Set<String> = { emptySet() },
    vacuumMin: Long = VACUUM_MIN_FREED_BYTES,
    canVacuum: () -> Boolean = { true },
  ) = CacheQuota(
    db = db,
    protectedBooks = protected,
    clock = { now },
    quotaBytes = quotaBytes,
    modelVersionOf = { pair -> if (pair == PAIR) CURRENT else null },
    vacuumMinFreedBytes = vacuumMin,
    canVacuum = canVacuum,
  )

  /** Orphan rows, a stale model version, then the oldest books' translations, then their page texts. */
  private suspend fun specLibrary() {
    orphanWithTranslation("gone")
    book("old", openedDaysAgo = 30)
    book("older", openedDaysAgo = 60)
    book("fresh", openedDaysAgo = 1)
    translation("old", page = 0)
    translation("old", page = 1, version = STALE)
    pageText("old")
    translation("older")
    pageText("older")
    translation("fresh")
    pageText("fresh")
  }

  @Test
  fun underQuotaDeletesNothing() =
    runBlocking {
      specLibrary()
      val report = quota(quotaBytes = Long.MAX_VALUE).enforce()
      assertEquals(QuotaReport(0, false), report)
      assertEquals(1, count("SELECT COUNT(*) FROM segment_translations WHERE bookId = 'gone'"))
    }

  @Test
  fun deletesInSpecOrder() =
    runBlocking {
      // Orphans and the stale model version cover a 1.5-row overshoot; the books keep everything.
      specLibrary()
      var used = quota(0).usedBytes()
      quota(used - ROW_BYTES * 3 / 2).enforce()
      assertEquals(0, translations("gone"))
      assertEquals(0, count("SELECT COUNT(*) FROM segment_translations WHERE modelVersion = '$STALE'"))
      assertEquals(1, translations("older"))
      assertEquals(1, translations("old"))
      tearDown()
      setUp()

      // A 2.5-row overshoot also takes the longest unopened book's translations, not the next one's.
      specLibrary()
      used = quota(0).usedBytes()
      quota(used - ROW_BYTES * 5 / 2).enforce()
      assertEquals(0, translations("older"))
      assertEquals(1, translations("old"))
      assertEquals(1, pageTexts("older"))
      tearDown()
      setUp()

      // Every old book's translations go before any page text; then the oldest page text goes.
      specLibrary()
      used = quota(0).usedBytes()
      quota(used - ROW_BYTES * 9 / 2).enforce()
      assertEquals(0, translations("older"))
      assertEquals(0, translations("old"))
      assertEquals(0, pageTexts("older"))
      assertEquals(1, pageTexts("old"))
      assertEquals(1, translations("fresh"))
      assertEquals(1, pageTexts("fresh"))
    }

  @Test
  fun protectsOpenNarratedAndRecentBooks() =
    runBlocking {
      book("open", openedDaysAgo = 40)
      book("narrated", openedDaysAgo = 40)
      book("recent", openedDaysAgo = RECENT_BOOK_DAYS - 1)
      book("idle", openedDaysAgo = RECENT_BOOK_DAYS + 1)
      for (id in listOf("open", "narrated", "recent", "idle")) {
        translation(id)
        pageText(id)
      }

      quota(0, protected = { setOf("open", "narrated") }).enforce()

      for (id in listOf("open", "narrated", "recent")) {
        assertEquals(id, 1, translations(id))
        assertEquals(id, 1, pageTexts(id))
      }
      assertEquals(0, translations("idle"))
      assertEquals(0, pageTexts("idle"))
    }

  @Test
  fun cleanupSkipsBookOpenedDuringRun() =
    runBlocking {
      // The reader takes "second" while the run deletes "first": the next protected-book check sees it.
      book("first", openedDaysAgo = 50)
      book("second", openedDaysAgo = 40)
      translation("first")
      translation("second")
      var calls = 0
      quota(0, protected = { if (++calls == 1) emptySet() else setOf("second") }).enforce()
      assertEquals(0, translations("first"))
      assertEquals(1, translations("second"))
      tearDown()
      setUp()

      // The book is opened between the protected-book check and the delete: the delete itself sees it.
      book("first", openedDaysAgo = 50)
      book("second", openedDaysAgo = 40)
      translation("first")
      translation("second")
      pageText("second")
      quota(0, protected = {
        runBlocking { db.bookDao().markOpened("second", now) }
        emptySet()
      }).enforce()
      assertEquals(0, translations("first"))
      assertEquals(1, translations("second"))
      assertEquals(1, pageTexts("second"))
    }

  @Test
  fun cleanupNeverTouchesScanDraftsOrUserData() =
    runBlocking {
      book("old", openedDaysAgo = 90)
      translation("old")
      pageText("old")
      db.scanSessionDao().insert(ScanSessionEntity("s1", "Taslak", "PRINTED", "CAPTURING", "AUTO", false, 0, 0, null))
      db.scanPageDao().insert(
        ScanPageEntity("p1", "s1", 0, "orig_p1.jpg", null, null, 0, "COLOR", "{}", null, 0, null, "NONE", "NOT_REVIEWED", null),
      )
      val sqlite = db.openHelper.writableDatabase
      sqlite.execSQL("INSERT INTO user_words (word, source, createdAt) VALUES ('kelime', 'user', 0)")
      sqlite.execSQL("INSERT INTO corrections (recognized, corrected, count, lastUsedAt) VALUES ('kelme', 'kelime', 1, 0)")
      sqlite.execSQL(
        "INSERT INTO ota_fixes (bookId, pageIndex, charStart, layer, source, corrected, updatedAt) " +
          "VALUES ('old', 0, 0, 'LATN', 'a', 'b', 0)",
      )
      sqlite.execSQL("INSERT INTO ota_user_lexicon (form, latin, modern, count, updatedAt) VALUES ('f', 'l', 'm', 1, 0)")
      val tables = listOf("scan_sessions", "scan_pages", "user_words", "corrections", "ota_fixes", "ota_user_lexicon")

      quota(0).enforce()

      assertEquals(0, translations("old"))
      assertEquals(0, pageTexts("old"))
      for (table in tables) assertEquals(table, 1, count("SELECT COUNT(*) FROM $table"))
    }

  @Test
  fun vacuumOnlyAfter50MbFreed() =
    runBlocking {
      assertEquals(50L * 1024 * 1024, VACUUM_MIN_FREED_BYTES)
      book("old", openedDaysAgo = 90)
      repeat(4) { translation("old", page = it) }

      // About four rows are freed: below a five-row threshold nothing is rewritten.
      val small = quota(0, vacuumMin = ROW_BYTES * 5L).enforce()
      assertFalse(small.vacuumed)
      assertTrue(small.freedBytes >= ROW_BYTES * 3L)
      tearDown()
      setUp()

      book("old", openedDaysAgo = 90)
      repeat(4) { translation("old", page = it) }
      val before = quota(0).fileBytes()
      val large = quota(0, vacuumMin = ROW_BYTES * 2L).enforce()
      assertTrue(large.vacuumed)
      assertTrue("VACUUM returns the freed pages", quota(0).fileBytes() < before - ROW_BYTES * 3L)
    }

  @Test
  fun vacuumSkippedWhenTheAppBecameBusy() =
    runBlocking {
      book("old", openedDaysAgo = 90)
      repeat(4) { translation("old", page = it) }
      var asked = 0

      val busy = {
        asked++
        false
      }
      val report = quota(0, vacuumMin = ROW_BYTES * 2L, canVacuum = busy).enforce()

      assertEquals(1, asked)
      assertFalse(report.vacuumed)
      assertTrue("rows are still freed", report.freedBytes >= ROW_BYTES * 3L)
    }

  @Test
  fun positionsBookmarksSettingsNeverDeleted() =
    runBlocking {
      book("old", openedDaysAgo = 90)
      translation("old")
      pageText("old")
      db.readingPositionDao().upsert(ReadingPositionEntity("old", 3, 0.5f, "p3:s1", 0))
      db.bookmarkDao().add(BookmarkEntity(bookId = "old", pageIndex = 3, createdAt = 0))
      db.bookSettingsDao().upsert(BookSettingsEntity("old", "en", true, "DUAL"))

      quota(0).enforce()

      assertEquals(0, translations("old"))
      assertEquals(ReadingPositionEntity("old", 3, 0.5f, "p3:s1", 0), db.readingPositionDao().get("old"))
      assertEquals(listOf(3), db.bookmarkDao().list("old").map { it.pageIndex })
      assertEquals(BookSettingsEntity("old", "en", true, "DUAL"), db.bookSettingsDao().get("old"))
      assertEquals(1, count("SELECT COUNT(*) FROM books"))
    }

  private companion object {
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val ROW_BYTES = 200_000
    const val PAIR = "en>tr"
    const val CURRENT = "v1"
    const val STALE = "v0"
  }
}
