package dev.davidv.translator.library.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BookSettingsDao {
  @Query("SELECT * FROM book_settings WHERE bookId = :bookId")
  suspend fun get(bookId: String): BookSettingsEntity?

  @Query("SELECT * FROM book_settings WHERE bookId = :bookId")
  fun observe(bookId: String): Flow<BookSettingsEntity?>

  @Upsert
  suspend fun upsert(settings: BookSettingsEntity)

  /** Inserts [settings] unless the book already has a row; returns -1 when it had one. */
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertIfAbsent(settings: BookSettingsEntity): Long

  /**
   * Sets a detected language only while the book has none, so a choice the user made meanwhile is
   * never overwritten. Returns the number of rows changed.
   */
  @Query(
    "UPDATE book_settings SET sourceLanguage = :language, translate = :translate " +
      "WHERE bookId = :bookId AND sourceLanguage IS NULL",
  )
  suspend fun setLanguageIfUnset(
    bookId: String,
    language: String,
    translate: Boolean,
  ): Int
}

@Dao
interface PageTextDao {
  @Query("SELECT * FROM page_texts WHERE bookId = :bookId AND pageIndex = :pageIndex")
  suspend fun get(
    bookId: String,
    pageIndex: Int,
  ): PageTextEntity?

  @Upsert
  suspend fun upsert(page: PageTextEntity)
}

@Dao
interface SegmentTranslationDao {
  @Query(
    "SELECT * FROM segment_translations WHERE bookId = :bookId AND pageIndex = :pageIndex " +
      "AND pair = :pair AND modelVersion = :modelVersion ORDER BY segmentIndex",
  )
  suspend fun find(
    bookId: String,
    pageIndex: Int,
    pair: String,
    modelVersion: String,
  ): List<SegmentTranslationEntity>

  @Upsert
  suspend fun upsertAll(rows: List<SegmentTranslationEntity>)

  /**
   * Deletes every cached translation of the given segments of one page for [pair], whatever its
   * source hash or model version, so a re-translated segment leaves no stale row behind.
   */
  @Query(
    "DELETE FROM segment_translations WHERE bookId = :bookId AND pageIndex = :pageIndex " +
      "AND pair = :pair AND segmentIndex IN (:segmentIndices)",
  )
  suspend fun deleteSegments(
    bookId: String,
    pageIndex: Int,
    pair: String,
    segmentIndices: List<Int>,
  ): Int
}
