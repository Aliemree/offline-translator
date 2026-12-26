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

  @Query(
    "UPDATE ota_user_lexicon SET latin = COALESCE(:latin, latin), modern = COALESCE(:modern, modern), " +
      "count = count + 1, updatedAt = :now WHERE form = :form",
  )
  protected abstract suspend fun bump(
    form: String,
    latin: String?,
    modern: String?,
    now: Long,
  ): Int

  @Query("SELECT COALESCE(MAX(updatedAt), 0) FROM ota_user_lexicon")
  protected abstract suspend fun latestUpdate(): Long

  /**
   * Records the user's readings of [form]. A form already present takes each reading that is not
   * null and keeps the stored one where the new reading is null, so saving only the present-day
   * reading does not erase the Latin one; it counts one more use. The read and the write are one
   * transaction, so two quick saves of the same word count twice.
   *
   * The stored [OtaUserLexiconEntity.updatedAt] is [now], raised to one past the latest stored
   * value when [now] is not later, so every put raises [observeVersion] even within one
   * millisecond or after the clock went back. It is therefore a version, not the time of the edit:
   * after one put with a clock set ahead, later puts keep counting up from that value until a clear.
   */
  @Transaction
  open suspend fun put(
    form: String,
    latin: String?,
    modern: String?,
    now: Long,
  ) {
    val stamp = maxOf(now, latestUpdate() + 1)
    if (get(form) == null) {
      insert(OtaUserLexiconEntity(form = form, latin = latin, modern = modern, count = 1, updatedAt = stamp))
    } else {
      bump(form, latin, modern, stamp)
    }
  }

  @Query("SELECT * FROM ota_user_lexicon ORDER BY form")
  abstract suspend fun all(): List<OtaUserLexiconEntity>

  /** Whether [form] is stored, with or without readings. */
  @Query("SELECT EXISTS(SELECT 1 FROM ota_user_lexicon WHERE form = :form)")
  abstract suspend fun has(form: String): Boolean

  /** Removes [form] only while it carries no Latin or present-day reading; returns the rows removed. */
  @Query("DELETE FROM ota_user_lexicon WHERE form = :form AND latin IS NULL AND modern IS NULL")
  abstract suspend fun deleteWithoutReading(form: String): Int

  /**
   * The latest [OtaUserLexiconEntity.updatedAt], 0 when the lexicon is empty. It rises on every
   * put and drops to 0 on clear, so readers can key their caches on it. After a clear, a put with
   * a clock set earlier than before the clear can repeat an old version; callers that cache across
   * a clear drop their cache when the version reaches 0.
   */
  @Query("SELECT COALESCE(MAX(updatedAt), 0) FROM ota_user_lexicon")
  abstract fun observeVersion(): Flow<Long>

  @Query("DELETE FROM ota_user_lexicon")
  abstract suspend fun clear(): Int
}
