package dev.davidv.translator.library.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BookTextDaosTest {
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun insertBook(id: String = "A") {
    db.bookDao().insert(
      BookEntity(id, "Title", "$id.pdf", "sha-$id", 1024, 10, 0, null, null),
    )
  }

  private fun translation(
    segmentIndex: Int = 0,
    modelVersion: String = "v1",
    text: String = "merhaba",
  ) = SegmentTranslationEntity("A", 0, segmentIndex, "h$segmentIndex", "en>tr", modelVersion, text)

  @Test
  fun detectedLanguageNeverOverwritesAChoice() =
    runTest {
      insertBook()
      val dao = db.bookSettingsDao()
      assertEquals(0, dao.setLanguageIfUnset("A", "en", true))
      assertTrue(dao.insertIfAbsent(BookSettingsEntity("A", null, false, "DUAL")) != -1L)
      assertEquals(-1L, dao.insertIfAbsent(BookSettingsEntity("A", "de", true, null)))

      assertEquals(1, dao.setLanguageIfUnset("A", "en", true))
      assertEquals(BookSettingsEntity("A", "en", true, "DUAL"), dao.get("A"))
      assertEquals(0, dao.setLanguageIfUnset("A", "fr", true))
      assertEquals("en", dao.get("A")?.sourceLanguage)
    }

  @Test
  fun settingsUpsertAndObserve() =
    runTest {
      insertBook()
      val dao = db.bookSettingsDao()
      assertNull(dao.observe("A").first())

      val first = BookSettingsEntity("A", "en", true, "DUAL")
      dao.upsert(first)
      assertEquals(first, dao.observe("A").first())
      assertEquals("TRANSLATION", dao.get("A")?.readMode)

      val second = first.copy(translate = false, voiceName = "v", speechSpeed = 1.25f, readMode = "ORIGINAL")
      dao.upsert(second)
      assertEquals(second, dao.observe("A").first())
    }

  @Test
  fun pageTextRoundTrip() =
    runTest {
      insertBook()
      val page = PageTextEntity("A", 3, "TEXT_LAYER", "{\"segments\":[]}", "1")
      assertNull(db.pageTextDao().get("A", 3))

      db.pageTextDao().upsert(page)

      assertEquals(page, db.pageTextDao().get("A", 3))
      assertNull(db.pageTextDao().get("A", 4))
    }

  @Test
  fun translationsFoundOnlyForSamePairAndModel() =
    runTest {
      insertBook()
      db.segmentTranslationDao().upsertAll(listOf(translation(0), translation(1)))

      assertEquals(2, db.segmentTranslationDao().find("A", 0, "en>tr", "v1").size)
      assertTrue(db.segmentTranslationDao().find("A", 0, "en>tr", "v2").isEmpty())
      assertTrue(db.segmentTranslationDao().find("A", 0, "de>tr", "v1").isEmpty())
    }

  @Test
  fun replaceSegmentsDropsStaleRowsOfThePage() =
    runTest {
      insertBook()
      val dao = db.segmentTranslationDao()
      dao.upsertAll(listOf(translation(0), translation(0, modelVersion = "v0"), translation(1), translation(3)))
      dao.upsertAll(listOf(translation(1).copy(pair = "de>tr"), translation(0).copy(pageIndex = 1)))

      dao.replaceSegments("A", 0, "en>tr", 2, listOf(translation(0, text = "yeni")))

      assertEquals(listOf(0 to "yeni", 1 to "merhaba"), dao.find("A", 0, "en>tr", "v1").map { it.segmentIndex to it.text })
      assertTrue(dao.find("A", 0, "en>tr", "v0").isEmpty())
      assertTrue(dao.find("A", 0, "de>tr", "v1").isEmpty())
      assertEquals(1, dao.find("A", 1, "en>tr", "v1").size)
    }

  @Test
  fun failedReplaceKeepsTheOldRows() =
    runTest {
      insertBook()
      val dao = db.segmentTranslationDao()
      dao.upsertAll(listOf(translation(0)))
      val orphan = translation(1).copy(bookId = "missing")
      try {
        dao.replaceSegments("A", 0, "en>tr", 1, listOf(translation(0, text = "yeni"), orphan))
      } catch (e: IllegalArgumentException) {
        // Rows of another book are rejected before anything is deleted.
      }
      assertEquals(listOf("merhaba"), dao.find("A", 0, "en>tr", "v1").map { it.text })
    }

  @Test
  fun deletingBookCascadesTextTables() =
    runTest {
      insertBook()
      db.bookSettingsDao().upsert(BookSettingsEntity("A", null, true, null))
      db.pageTextDao().upsert(PageTextEntity("A", 0, "TEXT_LAYER", "{}", "1"))
      db.segmentTranslationDao().upsertAll(listOf(translation()))

      db.bookDao().deleteById("A")

      assertNull(db.bookSettingsDao().get("A"))
      assertNull(db.pageTextDao().get("A", 0))
      assertTrue(db.segmentTranslationDao().find("A", 0, "en>tr", "v1").isEmpty())
    }
}
