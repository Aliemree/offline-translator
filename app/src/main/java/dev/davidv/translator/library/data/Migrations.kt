package dev.davidv.translator.library.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Adds book origin metadata and the scan and handwriting tables.
 *
 * Existing rows are only extended: the three new `books` columns get defaults (`imported`, null,
 * 0) and no other table is touched, so reading positions, bookmarks, settings and cached text and
 * translations survive unchanged. The `CREATE` statements are the ones Room exported in schema 3,
 * character for character, so the migrated database validates against the entities.
 */
val MIGRATION_2_3: Migration =
  object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
      db.execSQL("ALTER TABLE books ADD COLUMN origin TEXT NOT NULL DEFAULT 'imported'")
      db.execSQL("ALTER TABLE books ADD COLUMN originMeta TEXT")
      db.execSQL("ALTER TABLE books ADD COLUMN textRevision INTEGER NOT NULL DEFAULT 0")
      db.execSQL(
        "CREATE TABLE IF NOT EXISTS `scan_sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
          "`kind` TEXT NOT NULL, `state` TEXT NOT NULL, `preset` TEXT NOT NULL, " +
          "`keepOriginals` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
          "`updatedAt` INTEGER NOT NULL, `bookId` TEXT, PRIMARY KEY(`id`), " +
          "FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
      )
      db.execSQL("CREATE INDEX IF NOT EXISTS `index_scan_sessions_bookId` ON `scan_sessions` (`bookId`)")
      db.execSQL(
        "CREATE TABLE IF NOT EXISTS `scan_pages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL, " +
          "`position` INTEGER NOT NULL, `originalName` TEXT NOT NULL, `quadJson` TEXT, " +
          "`quadSource` TEXT, `rotation` INTEGER NOT NULL, `colorMode` TEXT NOT NULL, " +
          "`filterJson` TEXT NOT NULL, `processedName` TEXT, `processedVersion` INTEGER NOT NULL, " +
          "`recognitionName` TEXT, `recognitionStatus` TEXT NOT NULL, `reviewState` TEXT NOT NULL, " +
          "`pdfMode` TEXT, `quadQuality` TEXT, `pendingDeleteAt` INTEGER, PRIMARY KEY(`id`), " +
          "FOREIGN KEY(`sessionId`) REFERENCES `scan_sessions`(`id`) " +
          "ON UPDATE NO ACTION ON DELETE CASCADE )",
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_scan_pages_sessionId_position` " +
          "ON `scan_pages` (`sessionId`, `position`)",
      )
      db.execSQL(
        "CREATE TABLE IF NOT EXISTS `user_words` (`word` TEXT NOT NULL, `source` TEXT NOT NULL, " +
          "`createdAt` INTEGER NOT NULL, `display` TEXT, PRIMARY KEY(`word`))",
      )
      db.execSQL(
        "CREATE TABLE IF NOT EXISTS `corrections` (`recognized` TEXT NOT NULL, " +
          "`corrected` TEXT NOT NULL, `count` INTEGER NOT NULL, `lastUsedAt` INTEGER NOT NULL, " +
          "PRIMARY KEY(`recognized`, `corrected`))",
      )
    }
  }

/**
 * Adds the Ottoman reading state: the layer and text-layer trust per book, the script of a scan
 * session, the user's page fixes and the user's word readings.
 *
 * Existing rows are only extended: `otaLayer` is null, `trustTextLayer` 0 and `language` `tr`, so
 * every book and scan reads as before. The `CREATE` statements are the ones Room exported in
 * schema 4, character for character, so the migrated database validates against the entities.
 *
 * Schema 3 gained `scan_pages.quadQuality`, `scan_pages.pendingDeleteAt` and `user_words.display`
 * without a version bump, so a version-3 database may lack them; each one is added only when the
 * table does not have it yet.
 */
val MIGRATION_3_4: Migration =
  object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
      addColumnIfMissing(db, "scan_pages", "quadQuality", "TEXT")
      addColumnIfMissing(db, "scan_pages", "pendingDeleteAt", "INTEGER")
      addColumnIfMissing(db, "user_words", "display", "TEXT")
      db.execSQL("ALTER TABLE book_settings ADD COLUMN otaLayer TEXT")
      db.execSQL("ALTER TABLE book_settings ADD COLUMN trustTextLayer INTEGER NOT NULL DEFAULT 0")
      db.execSQL("ALTER TABLE scan_sessions ADD COLUMN language TEXT NOT NULL DEFAULT 'tr'")
      db.execSQL(
        "CREATE TABLE IF NOT EXISTS `ota_fixes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
          "`bookId` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, `charStart` INTEGER NOT NULL, " +
          "`layer` TEXT NOT NULL, `source` TEXT NOT NULL, `corrected` TEXT NOT NULL, " +
          "`updatedAt` INTEGER NOT NULL, " +
          "FOREIGN KEY(`bookId`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
      )
      db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_ota_fixes_book_page` ON `ota_fixes` (`bookId`, `pageIndex`)",
      )
      db.execSQL(
        "CREATE TABLE IF NOT EXISTS `ota_user_lexicon` (`form` TEXT NOT NULL, `latin` TEXT, " +
          "`modern` TEXT, `count` INTEGER NOT NULL DEFAULT 1, `updatedAt` INTEGER NOT NULL, " +
          "PRIMARY KEY(`form`))",
      )
    }
  }

private fun addColumnIfMissing(
  db: SupportSQLiteDatabase,
  table: String,
  column: String,
  type: String,
) {
  val present =
    db.query("PRAGMA table_info(`$table`)").use { c ->
      val name = c.getColumnIndexOrThrow("name")
      generateSequence { if (c.moveToNext()) c.getString(name) else null }.any { it == column }
    }
  if (!present) db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $type")
}
