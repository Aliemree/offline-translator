package dev.davidv.translator.library.data

import androidx.room.Dao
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
}
