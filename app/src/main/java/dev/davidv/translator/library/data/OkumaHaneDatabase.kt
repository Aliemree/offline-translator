package dev.davidv.translator.library.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
  entities = [
    BookEntity::class,
    ReadingPositionEntity::class,
    BookmarkEntity::class,
    BookSettingsEntity::class,
    PageTextEntity::class,
    SegmentTranslationEntity::class,
    ScanSessionEntity::class,
    ScanPageEntity::class,
    UserWordEntity::class,
    CorrectionEntity::class,
    OtaFixEntity::class,
    OtaUserLexiconEntity::class,
  ],
  version = 4,
  autoMigrations = [AutoMigration(from = 1, to = 2)],
  exportSchema = true,
)
abstract class OkumaHaneDatabase : RoomDatabase() {
  abstract fun bookDao(): BookDao

  abstract fun readingPositionDao(): ReadingPositionDao

  abstract fun bookmarkDao(): BookmarkDao

  abstract fun bookSettingsDao(): BookSettingsDao

  abstract fun pageTextDao(): PageTextDao

  abstract fun segmentTranslationDao(): SegmentTranslationDao

  abstract fun scanSessionDao(): ScanSessionDao

  abstract fun scanPageDao(): ScanPageDao

  abstract fun userWordDao(): UserWordDao

  abstract fun correctionDao(): CorrectionDao

  abstract fun otaFixDao(): OtaFixDao

  abstract fun otaUserLexiconDao(): OtaUserLexiconDao

  abstract fun storageDao(): StorageDao

  companion object {
    @Volatile
    private var instance: OkumaHaneDatabase? = null

    fun get(context: Context): OkumaHaneDatabase =
      instance ?: synchronized(this) {
        instance ?: Room
          .databaseBuilder(context.applicationContext, OkumaHaneDatabase::class.java, "okumahane.db")
          .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
          .build()
          .also { instance = it }
      }

    /** A non-persistent database; queries must run off the main thread, as in production. */
    fun inMemory(context: Context): OkumaHaneDatabase =
      Room
        .inMemoryDatabaseBuilder(context.applicationContext, OkumaHaneDatabase::class.java)
        .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
        .build()
  }
}
