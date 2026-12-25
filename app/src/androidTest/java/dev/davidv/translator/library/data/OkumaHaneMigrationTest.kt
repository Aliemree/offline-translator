package dev.davidv.translator.library.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

  /** Every row of [table] in rowid order, each column read as text so REAL and NULL compare exactly. */
  private fun dump(
    db: androidx.sqlite.db.SupportSQLiteDatabase,
    table: String,
    columns: List<String>,
  ): List<List<String?>> =
    db.query("SELECT ${columns.joinToString { "`$it`" }} FROM $table ORDER BY rowid").use { c ->
      val rows = mutableListOf<List<String?>>()
      while (c.moveToNext()) rows += columns.indices.map { if (c.isNull(it)) null else c.getString(it) }
      rows
    }

  private val v2Columns =
    linkedMapOf(
      "books" to listOf("id", "title", "fileName", "sha256", "fileSizeBytes", "pageCount", "addedAt", "lastOpenedAt", "coverFileName"),
      "reading_positions" to listOf("bookId", "pageIndex", "pageOffsetFraction", "segmentId", "updatedAt"),
      "bookmarks" to listOf("id", "bookId", "pageIndex", "createdAt"),
      "book_settings" to listOf("bookId", "sourceLanguage", "translate", "viewMode", "voiceName", "speechSpeed", "readMode"),
      "page_texts" to listOf("bookId", "pageIndex", "origin", "json", "extractorVersion"),
      "segment_translations" to listOf("bookId", "pageIndex", "segmentIndex", "sourceHash", "pair", "modelVersion", "text"),
    )

  /** A v2 library as a reader who has used every feature leaves it: two books with all their state. */
  private fun insertV2Library(db: androidx.sqlite.db.SupportSQLiteDatabase) {
    db.execSQL(
      "INSERT INTO books (id, title, fileName, sha256, fileSizeBytes, pageCount, addedAt, lastOpenedAt, coverFileName) " +
        "VALUES ('b1', 'Kitap Bir', 'b1.pdf', 'sha-1', 2048, 12, 5, 1700000000123, 'b1_cover.png')",
    )
    db.execSQL(
      "INSERT INTO books (id, title, fileName, sha256, fileSizeBytes, pageCount, addedAt, lastOpenedAt, coverFileName) " +
        "VALUES ('b2', 'Kitap İki', 'b2.pdf', 'sha-2', 4096, 300, 6, NULL, NULL)",
    )
    db.execSQL(
      "INSERT INTO reading_positions (bookId, pageIndex, pageOffsetFraction, segmentId, updatedAt) " +
        "VALUES ('b1', 7, 0.375, 'p7:s3', 1700000000456)",
    )
    db.execSQL(
      "INSERT INTO reading_positions (bookId, pageIndex, pageOffsetFraction, segmentId, updatedAt) " +
        "VALUES ('b2', 0, 0.0, NULL, 9)",
    )
    db.execSQL("INSERT INTO bookmarks (bookId, pageIndex, createdAt) VALUES ('b1', 4, 7)")
    db.execSQL("INSERT INTO bookmarks (bookId, pageIndex, createdAt) VALUES ('b1', 9, 8)")
    db.execSQL(
      "INSERT INTO book_settings (bookId, sourceLanguage, translate, viewMode, voiceName, speechSpeed, readMode) " +
        "VALUES ('b1', 'en', 1, 'SIDE_BY_SIDE', 'piper-tr|tr_TR-dfki-medium', 1.25, 'ORIGINAL')",
    )
    db.execSQL(
      "INSERT INTO book_settings (bookId, sourceLanguage, translate, viewMode, voiceName, speechSpeed, readMode) " +
        "VALUES ('b2', NULL, 0, NULL, NULL, NULL, 'TRANSLATION')",
    )
    db.execSQL(
      "INSERT INTO page_texts (bookId, pageIndex, origin, json, extractorVersion) " +
        "VALUES ('b1', 7, 'TEXT_LAYER', '{\"segments\":[\"Hello.\"]}', '3')",
    )
    db.execSQL(
      "INSERT INTO page_texts (bookId, pageIndex, origin, json, extractorVersion) " +
        "VALUES ('b2', 0, 'OCR', '{\"segments\":[]}', '3')",
    )
    db.execSQL(
      "INSERT INTO segment_translations (bookId, pageIndex, segmentIndex, sourceHash, pair, modelVersion, text) " +
        "VALUES ('b1', 7, 0, 'h0', 'en>tr', 'v1', 'Merhaba.')",
    )
    db.execSQL(
      "INSERT INTO segment_translations (bookId, pageIndex, segmentIndex, sourceHash, pair, modelVersion, text) " +
        "VALUES ('b1', 7, 1, 'h1', 'en>tr', 'v1', 'Şöyle ğüzel ıı.')",
    )
  }

  private fun v2Snapshot(db: androidx.sqlite.db.SupportSQLiteDatabase): Map<String, List<List<String?>>> =
    v2Columns.mapValues { (table, columns) -> dump(db, table, columns) }

  private fun columns(
    db: androidx.sqlite.db.SupportSQLiteDatabase,
    table: String,
  ): Set<String> =
    db.query("PRAGMA table_info(`$table`)").use { c ->
      val name = c.getColumnIndexOrThrow("name")
      buildSet { while (c.moveToNext()) add(c.getString(name)) }
    }

  /**
   * The release path: a v2 library with books, reading positions, bookmarks, settings, page text
   * and translations goes through every exported schema (2, 3, 4), each step validated against
   * its json, and keeps every row byte for byte; the app's DAOs then read it back.
   */
  @Test
  fun migrates2To4StepByStepKeepingLibrary() =
    runBlocking {
      val before =
        helper.createDatabase(dbName, 2).run {
          insertV2Library(this)
          v2Snapshot(this).also { close() }
        }
      assertTrue(before.values.all { it.isNotEmpty() })

      helper.runMigrationsAndValidate(dbName, 3, true, MIGRATION_2_3).apply {
        assertEquals(before, v2Snapshot(this))
        assertTrue(columns(this, "user_words").containsAll(listOf("word", "source", "createdAt", "display")))
        assertTrue(columns(this, "scan_pages").containsAll(listOf("quadQuality", "pendingDeleteAt")))
        close()
      }
      helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4).apply {
        assertEquals(before, v2Snapshot(this))
        close()
      }

      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val db =
        Room
          .databaseBuilder(context, OkumaHaneDatabase::class.java, dbName)
          .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
          .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
          .build()
      try {
        assertEquals("Kitap Bir", db.bookDao().getById("b1")?.title)
        assertEquals("imported", db.bookDao().getById("b2")?.origin)
        db.readingPositionDao().get("b1").let {
          assertEquals(7, it?.pageIndex)
          assertEquals(0.375f, it?.pageOffsetFraction)
          assertEquals("p7:s3", it?.segmentId)
        }
        assertEquals(listOf(4, 9), db.bookmarkDao().list("b1").map { it.pageIndex }.sorted())
        db.bookSettingsDao().get("b1").let {
          assertEquals("piper-tr|tr_TR-dfki-medium", it?.voiceName)
          assertNull(it?.otaLayer)
        }
        assertEquals("{\"segments\":[\"Hello.\"]}", db.pageTextDao().get("b1", 7)?.json)
        assertEquals(
          listOf("Merhaba.", "Şöyle ğüzel ıı."),
          db.segmentTranslationDao().find("b1", 7, "en>tr", "v1").sortedBy { it.segmentIndex }.map { it.text },
        )
      } finally {
        db.close()
        context.deleteDatabase(dbName)
      }
    }

  @Test
  fun migrates2To4InOneOpenKeepingLibrary() {
    val before =
      helper.createDatabase(dbName, 2).run {
        insertV2Library(this)
        v2Snapshot(this).also { close() }
      }

    val migrated = helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_2_3, MIGRATION_3_4)

    assertEquals(before, v2Snapshot(migrated))
    migrated.close()
  }

  /** Every exported schema in turn, from the first one: 1 -> 2 (auto) -> 3 -> 4, each validated. */
  @Test
  fun migrates1To4StepByStep() {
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
    val v1Tables =
      linkedMapOf(
        "books" to v2Columns.getValue("books"),
        "reading_positions" to v2Columns.getValue("reading_positions"),
        "bookmarks" to v2Columns.getValue("bookmarks"),
      )
    val expected =
      listOf(
        listOf(listOf("b1", "Kitap", "b1.pdf", "sha", "2048", "12", "5", null, null)),
        listOf(listOf("b1", "2", "0.5", "p2:s1", "9")),
        listOf(listOf("1", "b1", "4", "7")),
      )

    helper.runMigrationsAndValidate(dbName, 2, true).apply {
      assertEquals(expected, v1Tables.map { (t, c) -> dump(this, t, c) })
      close()
    }
    helper.runMigrationsAndValidate(dbName, 3, true, MIGRATION_2_3).apply {
      assertEquals(expected, v1Tables.map { (t, c) -> dump(this, t, c) })
      close()
    }
    helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4).apply {
      assertEquals(expected, v1Tables.map { (t, c) -> dump(this, t, c) })
      close()
    }
  }

  @Test
  fun migrates2To3KeepingBooksAndAddingOrigin() {
    val before =
      helper.createDatabase(dbName, 2).run {
        insertV2Library(this)
        v2Snapshot(this).also { close() }
      }
    assertTrue(before.values.all { it.isNotEmpty() })

    val migrated = helper.runMigrationsAndValidate(dbName, 3, true, MIGRATION_2_3)

    assertEquals(before, v2Snapshot(migrated))
    migrated.query("SELECT origin, originMeta, textRevision FROM books ORDER BY rowid").use {
      var rows = 0
      while (it.moveToNext()) {
        assertEquals("imported", it.getString(0))
        assertTrue(it.isNull(1))
        assertEquals(0, it.getInt(2))
        rows++
      }
      assertEquals(2, rows)
    }
    assertEquals(0, count(migrated, "scan_sessions"))
    assertEquals(0, count(migrated, "scan_pages"))
    assertEquals(0, count(migrated, "user_words"))
    assertEquals(0, count(migrated, "corrections"))
    migrated.close()
  }

  @Test
  fun migrates1To3() {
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

    val migrated = helper.runMigrationsAndValidate(dbName, 3, true, MIGRATION_2_3)

    migrated.query("SELECT title, origin, textRevision FROM books WHERE id = 'b1'").use {
      assertTrue(it.moveToFirst())
      assertEquals("Kitap", it.getString(0))
      assertEquals("imported", it.getString(1))
      assertEquals(0, it.getInt(2))
    }
    migrated.query("SELECT pageIndex, segmentId FROM reading_positions WHERE bookId = 'b1'").use {
      assertTrue(it.moveToFirst())
      assertEquals(2, it.getInt(0))
      assertEquals("p2:s1", it.getString(1))
    }
    migrated.query("SELECT id, bookId, pageIndex, createdAt FROM bookmarks").use {
      assertTrue(it.moveToFirst())
      assertEquals(1, it.getLong(0))
      assertEquals("b1", it.getString(1))
      assertEquals(4, it.getInt(2))
      assertEquals(7, it.getLong(3))
      assertFalse(it.moveToNext())
    }
    assertEquals(0, count(migrated, "book_settings"))
    migrated.execSQL("INSERT INTO book_settings (bookId, sourceLanguage, translate, viewMode) VALUES ('b1', 'en', 1, NULL)")
    val settingsQuery =
      "SELECT sourceLanguage, translate, viewMode, voiceName, speechSpeed, readMode FROM book_settings WHERE bookId = 'b1'"
    migrated.query(settingsQuery).use {
      assertTrue(it.moveToFirst())
      assertEquals("en", it.getString(0))
      assertEquals(1, it.getInt(1))
      assertTrue(it.isNull(2))
      assertTrue(it.isNull(3))
      assertTrue(it.isNull(4))
      assertEquals("TRANSLATION", it.getString(5))
    }
    migrated.close()
  }

  @Test
  fun scanTablesExistAfterMigration() =
    runBlocking {
      helper.createDatabase(dbName, 2).apply {
        insertV2Library(this)
        close()
      }
      helper.runMigrationsAndValidate(dbName, 3, true, MIGRATION_2_3).close()

      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val db =
        Room
          .databaseBuilder(context, OkumaHaneDatabase::class.java, dbName)
          .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
          .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
          .build()
      try {
        db.scanSessionDao().insert(
          ScanSessionEntity("s1", "Tarama", "DOCUMENT", "DONE", "BALANCED", true, 1, 2, bookId = "b1"),
        )
        db.scanSessionDao().insert(
          ScanSessionEntity("s2", "Taslak", "HANDWRITING", "DRAFT", "SMALL", false, 1, 3, bookId = null),
        )
        db.scanPageDao().insert(
          ScanPageEntity(
            "p1", "s1", 0, "orig_p1.jpg", null, null, 0, "COLOR", "{}", null, 0, null,
            "NONE", "NOT_REVIEWED", null,
          ),
        )
        db.scanPageDao().insert(
          ScanPageEntity(
            "p2", "s2", 0, "orig_p2.jpg", "[]", "USER", 1, "GRAY", "{}", "proc_p2.jpg", 1, "rec_p2.json",
            "DONE", "REVIEWED", "HYBRID",
          ),
        )
        db.userWordDao().upsert(UserWordEntity("Okumahane", "ADDED", 1))
        db.correctionDao().bump("kltap", "kitap", 1)
        assertEquals("s1", db.scanSessionDao().byBook("b1")?.id)
        assertEquals(1, db.scanPageDao().count("s1"))

        db.bookDao().deleteById("b1")

        assertNull(db.scanSessionDao().get("s1"))
        assertEquals(0, db.scanPageDao().count("s1"))
        assertNotNull(db.scanSessionDao().get("s2"))
        assertEquals(1, db.scanPageDao().count("s2"))
        assertNull(db.bookSettingsDao().get("b1"))
        assertNotNull(db.bookSettingsDao().get("b2"))
        assertFalse(db.userWordDao().all().isEmpty())
        assertEquals(1, db.correctionDao().forRecognized("kltap").single().count)
      } finally {
        db.close()
        context.deleteDatabase(dbName)
      }
    }

  /** A v3 library: the v2 library plus a book from a scan, its session, and the scanner's word lists. */
  private fun insertV3Library(db: androidx.sqlite.db.SupportSQLiteDatabase) {
    insertV2Library(db)
    db.execSQL("UPDATE books SET origin = 'scan', originMeta = '{\"sessionId\":\"s1\"}', textRevision = 3 WHERE id = 'b1'")
    db.execSQL(
      "INSERT INTO scan_sessions (id, title, kind, state, preset, keepOriginals, createdAt, updatedAt, bookId) " +
        "VALUES ('s1', 'Tarama', 'DOCUMENT', 'DONE', 'BALANCED', 1, 1, 2, 'b1')",
    )
    db.execSQL(
      "INSERT INTO scan_sessions (id, title, kind, state, preset, keepOriginals, createdAt, updatedAt, bookId) " +
        "VALUES ('s2', 'Taslak', 'HANDWRITING', 'DRAFT', 'SMALL', 0, 3, 4, NULL)",
    )
    db.execSQL("INSERT INTO user_words (word, source, createdAt, display) VALUES ('okumahane', 'ADDED', 5, 'OkumaHane')")
    db.execSQL("INSERT INTO corrections (recognized, corrected, count, lastUsedAt) VALUES ('kltap', 'kitap', 2, 6)")
  }

  private val v3Columns =
    v2Columns +
      linkedMapOf(
        "books" to v2Columns.getValue("books") + listOf("origin", "originMeta", "textRevision"),
        "scan_sessions" to listOf("id", "title", "kind", "state", "preset", "keepOriginals", "createdAt", "updatedAt", "bookId"),
        "user_words" to listOf("word", "source", "createdAt", "display"),
        "corrections" to listOf("recognized", "corrected", "count", "lastUsedAt"),
      )

  private fun v3Snapshot(db: androidx.sqlite.db.SupportSQLiteDatabase): Map<String, List<List<String?>>> =
    v3Columns.mapValues { (table, columns) -> dump(db, table, columns) }

  @Test
  fun migratesToOttomanKeepingRows() {
    val before =
      helper.createDatabase(dbName, 3).run {
        insertV3Library(this)
        v3Snapshot(this).also { close() }
      }
    assertTrue(before.values.all { it.isNotEmpty() })

    val migrated = helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4)

    assertEquals(before, v3Snapshot(migrated))
    migrated.query("SELECT otaLayer, trustTextLayer FROM book_settings ORDER BY rowid").use {
      var rows = 0
      while (it.moveToNext()) {
        assertTrue(it.isNull(0))
        assertEquals(0, it.getInt(1))
        rows++
      }
      assertEquals(2, rows)
    }
    migrated.query("SELECT language FROM scan_sessions ORDER BY rowid").use {
      var rows = 0
      while (it.moveToNext()) {
        assertEquals("tr", it.getString(0))
        rows++
      }
      assertEquals(2, rows)
    }
    assertEquals(0, count(migrated, "ota_fixes"))
    assertEquals(0, count(migrated, "ota_user_lexicon"))
    migrated.close()
  }

  /**
   * Rebuilds `scan_pages` and `user_words` as the first v3 schema (identity c1cc93b3) created
   * them: no `quadQuality`, `pendingDeleteAt` or `display` columns. Devices that installed that
   * build store user_version 3 with these tables.
   */
  private fun downgradeToFirstV3Tables(db: androidx.sqlite.db.SupportSQLiteDatabase) {
    db.execSQL("DROP TABLE scan_pages")
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `scan_pages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL, " +
        "`position` INTEGER NOT NULL, `originalName` TEXT NOT NULL, `quadJson` TEXT, `quadSource` TEXT, " +
        "`rotation` INTEGER NOT NULL, `colorMode` TEXT NOT NULL, `filterJson` TEXT NOT NULL, " +
        "`processedName` TEXT, `processedVersion` INTEGER NOT NULL, `recognitionName` TEXT, " +
        "`recognitionStatus` TEXT NOT NULL, `reviewState` TEXT NOT NULL, `pdfMode` TEXT, PRIMARY KEY(`id`), " +
        "FOREIGN KEY(`sessionId`) REFERENCES `scan_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    )
    db.execSQL(
      "CREATE INDEX IF NOT EXISTS `index_scan_pages_sessionId_position` ON `scan_pages` (`sessionId`, `position`)",
    )
    db.execSQL("DROP TABLE user_words")
    db.execSQL(
      "CREATE TABLE IF NOT EXISTS `user_words` (`word` TEXT NOT NULL, `source` TEXT NOT NULL, " +
        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`word`))",
    )
  }

  @Test
  fun migratesFirstV3TablesToOttoman() {
    helper.createDatabase(dbName, 3).apply {
      downgradeToFirstV3Tables(this)
      insertV2Library(this)
      execSQL(
        "INSERT INTO scan_sessions (id, title, kind, state, preset, keepOriginals, createdAt, updatedAt, bookId) " +
          "VALUES ('s1', 'Tarama', 'DOCUMENT', 'DONE', 'BALANCED', 1, 1, 2, 'b1')",
      )
      execSQL(
        "INSERT INTO scan_pages (id, sessionId, position, originalName, rotation, colorMode, filterJson, " +
          "processedVersion, recognitionStatus, reviewState) " +
          "VALUES ('p1', 's1', 0, 'orig_p1.jpg', 90, 'GRAY', '{}', 2, 'DONE', 'REVIEWED')",
      )
      execSQL("INSERT INTO user_words (word, source, createdAt) VALUES ('okumahane', 'ADDED', 5)")
      close()
    }

    val migrated = helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4)

    migrated.query("SELECT originalName, rotation, quadQuality, pendingDeleteAt FROM scan_pages WHERE id = 'p1'").use {
      assertTrue(it.moveToFirst())
      assertEquals("orig_p1.jpg", it.getString(0))
      assertEquals(90, it.getInt(1))
      assertTrue(it.isNull(2))
      assertTrue(it.isNull(3))
    }
    migrated.query("SELECT source, createdAt, display FROM user_words WHERE word = 'okumahane'").use {
      assertTrue(it.moveToFirst())
      assertEquals("ADDED", it.getString(0))
      assertEquals(5, it.getLong(1))
      assertTrue(it.isNull(2))
    }
    migrated.query("SELECT language FROM scan_sessions WHERE id = 's1'").use {
      assertTrue(it.moveToFirst())
      assertEquals("tr", it.getString(0))
    }
    migrated.close()
  }

  @Test
  fun otaFixesCascadeOnBookDelete() =
    runBlocking {
      helper.createDatabase(dbName, 3).apply {
        insertV3Library(this)
        close()
      }
      helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4).close()

      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val db =
        Room
          .databaseBuilder(context, OkumaHaneDatabase::class.java, dbName)
          .openHelperFactory(FrameworkSQLiteOpenHelperFactory())
          .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
          .build()
      try {
        db.otaFixDao().insert(
          OtaFixEntity(bookId = "b1", pageIndex = 2, charStart = 10, layer = "LATN", source = "کتاب", corrected = "kitap", updatedAt = 1),
        )
        db.otaFixDao().insert(
          OtaFixEntity(bookId = "b2", pageIndex = 0, charStart = 0, layer = "ORIG", source = "ىك", corrected = "یک", updatedAt = 2),
        )
        db.otaUserLexiconDao().put("کتاب", "kitap", null, 3)
        assertEquals(1, db.otaFixDao().forBook("b1").size)

        db.bookDao().deleteById("b1")

        assertTrue(db.otaFixDao().forBook("b1").isEmpty())
        assertEquals(1, db.otaFixDao().forBook("b2").size)
        assertEquals("kitap", db.otaUserLexiconDao().all().single().latin)
        assertNull(db.bookSettingsDao().get("b1"))
        assertNull(db.scanSessionDao().get("s1"))
        assertEquals("tr", db.scanSessionDao().get("s2")?.language)
      } finally {
        db.close()
        context.deleteDatabase(dbName)
      }
    }

  @Test
  fun migrates1ToLatest() {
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

    val migrated = helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_2_3, MIGRATION_3_4)

    migrated.query("SELECT title, origin, textRevision FROM books WHERE id = 'b1'").use {
      assertTrue(it.moveToFirst())
      assertEquals("Kitap", it.getString(0))
      assertEquals("imported", it.getString(1))
      assertEquals(0, it.getInt(2))
    }
    migrated.query("SELECT pageIndex, segmentId FROM reading_positions WHERE bookId = 'b1'").use {
      assertTrue(it.moveToFirst())
      assertEquals(2, it.getInt(0))
      assertEquals("p2:s1", it.getString(1))
    }
    assertEquals(1, count(migrated, "bookmarks"))
    migrated.execSQL("INSERT INTO book_settings (bookId, sourceLanguage, translate, viewMode) VALUES ('b1', 'en', 1, NULL)")
    migrated.query("SELECT sourceLanguage, readMode, otaLayer, trustTextLayer FROM book_settings WHERE bookId = 'b1'").use {
      assertTrue(it.moveToFirst())
      assertEquals("en", it.getString(0))
      assertEquals("TRANSLATION", it.getString(1))
      assertTrue(it.isNull(2))
      assertEquals(0, it.getInt(3))
    }
    migrated.execSQL(
      "INSERT INTO scan_sessions (id, title, kind, state, preset, keepOriginals, createdAt, updatedAt, bookId) " +
        "VALUES ('s1', 'Tarama', 'DOCUMENT', 'DRAFT', 'BALANCED', 1, 1, 2, NULL)",
    )
    migrated.query("SELECT language FROM scan_sessions WHERE id = 's1'").use {
      assertTrue(it.moveToFirst())
      assertEquals("tr", it.getString(0))
    }
    migrated.execSQL("INSERT INTO ota_user_lexicon (form, latin, modern, updatedAt) VALUES ('کتاب', 'kitap', NULL, 1)")
    migrated.query("SELECT count FROM ota_user_lexicon WHERE form = 'کتاب'").use {
      assertTrue(it.moveToFirst())
      assertEquals(1, it.getInt(0))
    }
    migrated.close()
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
          .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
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
