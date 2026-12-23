package dev.davidv.translator.library.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OkumaHaneMigrationTest {
  private val dbName = "okumahane-migration-test.db"

  @get:Rule
  val helper =
    MigrationTestHelper(
      InstrumentationRegistry.getInstrumentation(),
      OkumaHaneDatabase::class.java,
    )

  private fun count(
    db: androidx.sqlite.db.SupportSQLiteDatabase,
    table: String,
  ): Int =
    db.query("SELECT COUNT(*) FROM $table").use {
      it.moveToFirst()
      it.getInt(0)
    }

  @Test
  fun migrates1To2KeepingLibraryData() {
    helper.createDatabase(dbName, 1).apply {
      execSQL(
        "INSERT INTO books (id, title, fileName, sha256, fileSizeBytes, pageCount, addedAt, lastOpenedAt, coverFileName) " +
          "VALUES ('b1', 'Kitap', 'b1.pdf', 'sha', 2048, 12, 5, NULL, NULL)",
      )
      execSQL(
        "INSERT INTO reading_positions (bookId, pageIndex, pageOffsetFraction, segmentId, updatedAt) " +
          "VALUES ('b1', 2, 0.5, 'p2:s1', 9)",
      )
      execSQL("INSERT INTO bookmarks (bookId, pageIndex, createdAt) VALUES ('b1', 4, 7)")
      close()
    }

    val migrated = helper.runMigrationsAndValidate(dbName, 2, true)

    assertEquals(1, count(migrated, "books"))
    migrated.query("SELECT pageIndex, segmentId FROM reading_positions WHERE bookId = 'b1'").use {
      assertTrue(it.moveToFirst())
      assertEquals(2, it.getInt(0))
      assertEquals("p2:s1", it.getString(1))
    }
    migrated.query("SELECT pageIndex FROM bookmarks WHERE bookId = 'b1'").use {
      assertTrue(it.moveToFirst())
      assertEquals(4, it.getInt(0))
    }
    assertEquals(0, count(migrated, "book_settings"))
    assertEquals(0, count(migrated, "page_texts"))
    assertEquals(0, count(migrated, "segment_translations"))
    migrated.close()
  }

  @Test
  fun migratedDatabaseCascadesNewTables() =
    runBlocking {
      helper.createDatabase(dbName, 1).apply {
        execSQL(
          "INSERT INTO books (id, title, fileName, sha256, fileSizeBytes, pageCount, addedAt, lastOpenedAt, coverFileName) " +
            "VALUES ('b1', 'Kitap', 'b1.pdf', 'sha', 2048, 12, 5, NULL, NULL)",
        )
        close()
      }
      helper.runMigrationsAndValidate(dbName, 2, true).close()

      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val db =
        Room
          .databaseBuilder(context, OkumaHaneDatabase::class.java, dbName)
          .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
          .build()
      try {
        db.bookSettingsDao().upsert(BookSettingsEntity("b1", "en", true, null))
        db.pageTextDao().upsert(PageTextEntity("b1", 0, "TEXT_LAYER", "{}", "1"))
        db.segmentTranslationDao().upsertAll(
          listOf(SegmentTranslationEntity("b1", 0, 0, "h", "en>tr", "v1", "merhaba")),
        )
        assertNotNull(db.bookSettingsDao().get("b1"))

        db.bookDao().deleteById("b1")

        assertNull(db.bookSettingsDao().get("b1"))
        assertNull(db.pageTextDao().get("b1", 0))
        assertTrue(db.segmentTranslationDao().find("b1", 0, "en>tr", "v1").isEmpty())
      } finally {
        db.close()
        context.deleteDatabase(dbName)
      }
    }
}
