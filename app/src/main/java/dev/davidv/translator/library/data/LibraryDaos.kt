package dev.davidv.translator.library.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {
  /**
   * Recently opened books first, then never-opened books by newest addition. `IS NULL` sorts
   * unopened rows last because SQLite on API 23 has no `NULLS LAST`.
   */
  @Transaction
  @Query("SELECT * FROM books ORDER BY lastOpenedAt IS NULL, lastOpenedAt DESC, addedAt DESC")
  fun observeAll(): Flow<List<BookWithPosition>>

  @Query("SELECT * FROM books WHERE id = :id")
  suspend fun getById(id: String): BookEntity?

  @Query("SELECT * FROM books WHERE id = :id")
  fun observeById(id: String): Flow<BookEntity?>

  @Query("SELECT * FROM books WHERE sha256 = :sha")
  suspend fun findBySha256(sha: String): BookEntity?

  /** Fails with a constraint exception when a book with the same SHA-256 already exists. */
  @Insert
  suspend fun insert(book: BookEntity)

  @Query("DELETE FROM books WHERE id = :id")
  suspend fun deleteById(id: String)

  /** Sets the title the library shows for the book; the file and its metadata are unchanged. */
  @Query("UPDATE books SET title = :title WHERE id = :id")
  suspend fun rename(
    id: String,
    title: String,
  )

  @Query("UPDATE books SET lastOpenedAt = :at WHERE id = :id")
  suspend fun markOpened(
    id: String,
    at: Long,
  )

  /**
   * Books made from a scan or handwriting whose origin data mentions [text]; the caller checks the
   * data itself, since this is a substring match.
   */
  @Query("SELECT * FROM books WHERE origin IN ('scan', 'handwriting') AND originMeta LIKE '%' || :text || '%'")
  suspend fun scanBooksMentioning(text: String): List<BookEntity>

  /** Sets where the book came from; [origin] is a [BookOrigin.dbValue]. */
  @Query("UPDATE books SET origin = :origin, originMeta = :meta WHERE id = :id")
  suspend fun setOrigin(
    id: String,
    origin: String,
    meta: String?,
  )

  /**
   * Records that the book's file was replaced in place by one with [sha256], [size] bytes and
   * [pageCount] pages, and increments `textRevision` so caches of the old file are dropped. The
   * file name and every other column are kept. Returns the number of rows changed.
   */
  @Query(
    "UPDATE books SET sha256 = :sha256, fileSizeBytes = :size, pageCount = :pageCount, " +
      "textRevision = textRevision + 1 WHERE id = :id",
  )
  suspend fun replaceFile(
    id: String,
    sha256: String,
    size: Long,
    pageCount: Int,
  ): Int
}

@Dao
interface ReadingPositionDao {
  @Query("SELECT * FROM reading_positions WHERE bookId = :bookId")
  suspend fun get(bookId: String): ReadingPositionEntity?

  @Upsert
  suspend fun upsert(position: ReadingPositionEntity)
}

@Dao
interface BookmarkDao {
  @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY pageIndex ASC")
  fun observe(bookId: String): Flow<List<BookmarkEntity>>

  @Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE bookId = :bookId AND pageIndex = :pageIndex)")
  suspend fun exists(
    bookId: String,
    pageIndex: Int,
  ): Boolean

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun add(b: BookmarkEntity)

  @Query("DELETE FROM bookmarks WHERE bookId = :bookId AND pageIndex = :pageIndex")
  suspend fun remove(
    bookId: String,
    pageIndex: Int,
  )

  @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY pageIndex ASC")
  suspend fun list(bookId: String): List<BookmarkEntity>

  @Query("DELETE FROM bookmarks WHERE bookId = :bookId")
  suspend fun deleteForBook(bookId: String)
}
