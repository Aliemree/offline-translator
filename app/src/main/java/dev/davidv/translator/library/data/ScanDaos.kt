package dev.davidv.translator.library.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanSessionDao {
  @Insert
  suspend fun insert(session: ScanSessionEntity)

  @Update
  suspend fun update(session: ScanSessionEntity)

  @Query("SELECT * FROM scan_sessions WHERE id = :id")
  suspend fun get(id: String): ScanSessionEntity?

  /** The session [id] as it changes; null once it is deleted. */
  @Query("SELECT * FROM scan_sessions WHERE id = :id")
  fun observe(id: String): Flow<ScanSessionEntity?>

  /** Sessions that are not finished, most recently changed first. */
  @Query("SELECT * FROM scan_sessions WHERE state != 'DONE' ORDER BY updatedAt DESC")
  fun observeDrafts(): Flow<List<ScanSessionEntity>>

  /** Every session, drafts and finished ones alike. */
  @Query("SELECT * FROM scan_sessions")
  suspend fun all(): List<ScanSessionEntity>

  /** Marks the session as changed at [now], so the draft list shows it first. */
  @Query("UPDATE scan_sessions SET updatedAt = :now WHERE id = :id")
  suspend fun touch(
    id: String,
    now: Long,
  )

  /** The session exported to [bookId], or null when the book did not come from a scan. */
  @Query("SELECT * FROM scan_sessions WHERE bookId = :bookId ORDER BY updatedAt DESC LIMIT 1")
  suspend fun byBook(bookId: String): ScanSessionEntity?

  @Query("UPDATE scan_sessions SET title = :title, updatedAt = :now WHERE id = :id")
  suspend fun setTitle(
    id: String,
    title: String,
    now: Long,
  )

  @Query("UPDATE scan_sessions SET state = :state, updatedAt = :now WHERE id = :id")
  suspend fun setState(
    id: String,
    state: String,
    now: Long,
  )

  /**
   * Returns sessions left in `EXPORTING` by a process that died mid-export to `DRAFT` at [now], so
   * they can be exported again. Returns the number of sessions changed.
   */
  @Query("UPDATE scan_sessions SET state = 'DRAFT', updatedAt = :now WHERE state = 'EXPORTING'")
  suspend fun resetExporting(now: Long): Int

  /** Deletes the session; its pages go with it. */
  @Query("DELETE FROM scan_sessions WHERE id = :id")
  suspend fun delete(id: String)
}

/** An abstract class rather than an interface so that [updatePositions] can run as one transaction. */
@Dao
abstract class ScanPageDao {
  @Insert
  abstract suspend fun insert(page: ScanPageEntity)

  @Update
  abstract suspend fun update(page: ScanPageEntity)

  @Query("SELECT * FROM scan_pages WHERE id = :id")
  abstract suspend fun get(id: String): ScanPageEntity?

  @Query("SELECT * FROM scan_pages WHERE sessionId = :sessionId ORDER BY position")
  abstract suspend fun pages(sessionId: String): List<ScanPageEntity>

  @Query("SELECT * FROM scan_pages WHERE sessionId = :sessionId ORDER BY position")
  abstract fun observe(sessionId: String): Flow<List<ScanPageEntity>>

  /** Pages whose delete was waiting for its undo window, in every session. */
  @Query("SELECT * FROM scan_pages WHERE pendingDeleteAt IS NOT NULL")
  abstract suspend fun pendingDeletes(): List<ScanPageEntity>

  @Query("SELECT COUNT(*) FROM scan_pages WHERE sessionId = :sessionId")
  abstract suspend fun count(sessionId: String): Int

  /** The largest page position of the session, or null when it has no pages. */
  @Query("SELECT MAX(position) FROM scan_pages WHERE sessionId = :sessionId")
  abstract suspend fun maxPosition(sessionId: String): Int?

  @Query("UPDATE scan_pages SET position = :position WHERE id = :id")
  protected abstract suspend fun setPosition(
    id: String,
    position: Int,
  ): Int

  /**
   * Sets each page id's position in one transaction. A page id that does not exist throws
   * [IllegalArgumentException] and leaves every position unchanged, so a reorder is never
   * half-applied.
   */
  @Transaction
  open suspend fun updatePositions(positions: List<Pair<String, Int>>) {
    for ((id, position) in positions) {
      require(setPosition(id, position) == 1) { "Unknown scan page" }
    }
  }

  @Query("DELETE FROM scan_pages WHERE id = :id")
  abstract suspend fun delete(id: String)

  @Query("UPDATE scan_pages SET position = position - 1 WHERE sessionId = :sessionId AND position > :position")
  protected abstract suspend fun shiftUpAfter(
    sessionId: String,
    position: Int,
  )

  /** Deletes [page] and moves the pages after it one position up, in one transaction. */
  @Transaction
  open suspend fun deleteAndClosePositions(page: ScanPageEntity) {
    delete(page.id)
    shiftUpAfter(page.sessionId, page.position)
  }
}

/** An abstract class rather than an interface so that [upsert] can run as one transaction. */
@Dao
abstract class UserWordDao {
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  protected abstract suspend fun insertIfAbsent(word: UserWordEntity): Long

  @Query("UPDATE user_words SET source = :source, display = COALESCE(:display, display) WHERE word = :word")
  protected abstract suspend fun setSource(
    word: String,
    source: String,
    display: String?,
  )

  /**
   * Adds [word] or, when it is already stored, updates only its source and its written form. The
   * first `createdAt` is kept so the word keeps its original place in time-ordered lists.
   */
  @Transaction
  open suspend fun upsert(word: UserWordEntity) {
    if (insertIfAbsent(word) == -1L) setSource(word.word, word.source, word.display)
  }

  @Query("SELECT * FROM user_words ORDER BY createdAt, word")
  abstract suspend fun all(): List<UserWordEntity>

  @Query("SELECT EXISTS(SELECT 1 FROM user_words WHERE word = :word)")
  abstract suspend fun contains(word: String): Boolean

  @Query("DELETE FROM user_words WHERE word = :word")
  abstract suspend fun delete(word: String)

  @Query("DELETE FROM user_words")
  abstract suspend fun clear()
}

/** An abstract class rather than an interface so that [bump] can run as one transaction. */
@Dao
abstract class CorrectionDao {
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  protected abstract suspend fun insertIfAbsent(correction: CorrectionEntity): Long

  @Query(
    "UPDATE corrections SET count = count + 1, lastUsedAt = :now " +
      "WHERE recognized = :recognized AND corrected = :corrected",
  )
  protected abstract suspend fun increment(
    recognized: String,
    corrected: String,
    now: Long,
  )

  @Query("UPDATE corrections SET count = count - 1 WHERE recognized = :recognized AND corrected = :corrected")
  protected abstract suspend fun decrement(
    recognized: String,
    corrected: String,
  )

  @Query("DELETE FROM corrections WHERE recognized = :recognized AND corrected = :corrected AND count <= 0")
  protected abstract suspend fun deleteUnused(
    recognized: String,
    corrected: String,
  )

  /** Takes back one replacement of [recognized] by [corrected]; the pair goes when none is left. */
  @Transaction
  open suspend fun unbump(
    recognized: String,
    corrected: String,
  ) {
    decrement(recognized, corrected)
    deleteUnused(recognized, corrected)
  }

  /** Records one more replacement of [recognized] by [corrected] at [now]. */
  @Transaction
  open suspend fun bump(
    recognized: String,
    corrected: String,
    now: Long,
  ) {
    if (insertIfAbsent(CorrectionEntity(recognized, corrected, 1, now)) == -1L) {
      increment(recognized, corrected, now)
    }
  }

  /** The corrections of [recognized], most frequent first, then most recent. */
  @Query("SELECT * FROM corrections WHERE recognized = :recognized ORDER BY count DESC, lastUsedAt DESC")
  abstract suspend fun forRecognized(recognized: String): List<CorrectionEntity>

  @Query("DELETE FROM corrections")
  abstract suspend fun clear()
}
