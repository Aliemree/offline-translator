package dev.davidv.translator.library.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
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

  /** Sets only the view mode of [bookId]'s row; returns the number of rows changed. */
  @Query("UPDATE book_settings SET viewMode = :viewMode WHERE bookId = :bookId")
  suspend fun setViewMode(
    bookId: String,
    viewMode: String,
  ): Int

  /**
   * Sets only the narration voice ([voiceName] in `packId|voice` form, see
   * `encodeVoiceOverride`) and speed of [bookId]'s row; null follows the global speech settings.
   * Returns the number of rows changed, 0 when the book has no row yet.
   */
  @Query("UPDATE book_settings SET voiceName = :voiceName, speechSpeed = :speed WHERE bookId = :bookId")
  suspend fun setNarrationVoice(
    bookId: String,
    voiceName: String?,
    speed: Float?,
  ): Int

  /** Sets only the narration read mode of [bookId]'s row; returns the number of rows changed. */
  @Query("UPDATE book_settings SET readMode = :mode WHERE bookId = :bookId")
  suspend fun setReadMode(
    bookId: String,
    mode: String,
  ): Int

  /** Sets only the Ottoman layer of [bookId]'s row; returns the number of rows changed. */
  @Query("UPDATE book_settings SET otaLayer = :layer WHERE bookId = :bookId")
  suspend fun setOtaLayer(
    bookId: String,
    layer: String?,
  ): Int

  /** Sets only the text-layer trust of [bookId]'s row; returns the number of rows changed. */
  @Query("UPDATE book_settings SET trustTextLayer = :trust WHERE bookId = :bookId")
  suspend fun setTrustTextLayer(
    bookId: String,
    trust: Boolean,
  ): Int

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

  /** Deletes the stored text of page [pageIndex] of [bookId]; returns the number of rows deleted. */
  @Query("DELETE FROM page_texts WHERE bookId = :bookId AND pageIndex = :pageIndex")
  suspend fun delete(
    bookId: String,
    pageIndex: Int,
  ): Int

  /** Deletes every stored page text of [bookId]; returns the number of rows deleted. */
  @Query("DELETE FROM page_texts WHERE bookId = :bookId")
  suspend fun deleteForBook(bookId: String): Int
}

/**
 * An abstract class rather than an interface so that [replaceSegments] can run as one Room
 * transaction.
 */
@Dao
abstract class SegmentTranslationDao {
  @Query(
    "SELECT * FROM segment_translations WHERE bookId = :bookId AND pageIndex = :pageIndex " +
      "AND pair = :pair AND modelVersion = :modelVersion ORDER BY segmentIndex",
  )
  abstract suspend fun find(
    bookId: String,
    pageIndex: Int,
    pair: String,
    modelVersion: String,
  ): List<SegmentTranslationEntity>

  @Upsert
  abstract suspend fun upsertAll(rows: List<SegmentTranslationEntity>)

  /**
   * Deletes the rows of one page that can no longer be read: rows of another pair, rows of a
   * segment after [lastSegmentIndex], and every row of [segmentIndices] whatever its source hash
   * or model version.
   */
  @Query(
    "DELETE FROM segment_translations WHERE bookId = :bookId AND pageIndex = :pageIndex " +
      "AND (pair != :pair OR segmentIndex > :lastSegmentIndex OR segmentIndex IN (:segmentIndices))",
  )
  protected abstract suspend fun deleteStale(
    bookId: String,
    pageIndex: Int,
    pair: String,
    lastSegmentIndex: Int,
    segmentIndices: List<Int>,
  ): Int

  /**
   * Stores [rows] for page [pageIndex] in place of the page's stale rows (see [deleteStale]), in
   * one transaction: when a write fails nothing is deleted. [lastSegmentIndex] is the index of
   * the page's last sentence. Every row must belong to [bookId], [pageIndex] and [pair].
   */
  @Transaction
  open suspend fun replaceSegments(
    bookId: String,
    pageIndex: Int,
    pair: String,
    lastSegmentIndex: Int,
    rows: List<SegmentTranslationEntity>,
  ) {
    require(rows.all { it.bookId == bookId && it.pageIndex == pageIndex && it.pair == pair })
    deleteStale(bookId, pageIndex, pair, lastSegmentIndex, rows.map { it.segmentIndex })
    upsertAll(rows)
  }

  /** Deletes every translation of [bookId]; used when the book's file is replaced in place. */
  @Query("DELETE FROM segment_translations WHERE bookId = :bookId")
  abstract suspend fun deleteForBook(bookId: String): Int
}
