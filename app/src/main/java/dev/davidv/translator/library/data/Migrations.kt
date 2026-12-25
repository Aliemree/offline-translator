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
