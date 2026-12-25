package dev.davidv.translator.library.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface OtaFixDao {
  @Insert
  suspend fun insert(fix: OtaFixEntity): Long

  /** The fixes of one page in text order. */
  @Query("SELECT * FROM ota_fixes WHERE bookId = :bookId AND pageIndex = :pageIndex ORDER BY charStart, id")
  suspend fun forPage(
    bookId: String,
    pageIndex: Int,
  ): List<OtaFixEntity>

  @Query("SELECT * FROM ota_fixes WHERE bookId = :bookId ORDER BY pageIndex, charStart, id")
  suspend fun forBook(bookId: String): List<OtaFixEntity>

  @Query("DELETE FROM ota_fixes WHERE id = :id")
  suspend fun delete(id: Long): Int

  @Query("DELETE FROM ota_fixes")
  suspend fun clear(): Int
}

/** An abstract class rather than an interface so that [put] can run as one Room transaction. */
@Dao
abstract class OtaUserLexiconDao {
  @Query("SELECT * FROM ota_user_lexicon WHERE form = :form")
  protected abstract suspend fun get(form: String): OtaUserLexiconEntity?

  @Insert
  protected abstract suspend fun insert(entry: OtaUserLexiconEntity)

  @Query("UPDATE ota_user_lexicon SET latin = :latin, modern = :modern, count = count + 1, updatedAt = :now WHERE form = :form")
  protected abstract suspend fun bump(
    form: String,
    latin: String?,
    modern: String?,
    now: Long,
  ): Int

  /**
   * Records the user's readings of [form]. A form already present takes the new readings and
   * counts one more use; the read and the write are one transaction, so two quick saves of the
   * same word count twice.
   */
  @Transaction
  open suspend fun put(
    form: String,
    latin: String?,
    modern: String?,
    now: Long,
  ) {
    if (get(form) == null) {
      insert(OtaUserLexiconEntity(form = form, latin = latin, modern = modern, count = 1, updatedAt = now))
    } else {
      bump(form, latin, modern, now)
    }
  }

  @Query("SELECT * FROM ota_user_lexicon ORDER BY form")
  abstract suspend fun all(): List<OtaUserLexiconEntity>

  /**
   * The latest [OtaUserLexiconEntity.updatedAt], 0 when the lexicon is empty. It changes on every
   * put with a later time and on clear, so readers can key their caches on it.
   */
  @Query("SELECT COALESCE(MAX(updatedAt), 0) FROM ota_user_lexicon")
  abstract fun observeVersion(): Flow<Long>

  @Query("DELETE FROM ota_user_lexicon")
  abstract suspend fun clear(): Int
}
