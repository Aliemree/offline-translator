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

  /** Records the book's cover file, or null for the placeholder; returns 0 when the book is gone. */
  @Query("UPDATE books SET coverFileName = :fileName WHERE id = :id")
  suspend fun setCover(
    id: String,
    fileName: String?,
  ): Int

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

/** One library book with the bytes its cached page text and translations take in the database. */
data class BookCacheBytes(
  val id: String,
  val title: String,
  val fileName: String,
  val coverFileName: String?,
  val fileSizeBytes: Long,
  val lastOpenedAt: Long?,
  val textBytes: Long,
  val translationBytes: Long,
)

/** A model version that translations of [pair] were cached under. */
data class CachedPairVersion(
  val pair: String,
  val modelVersion: String,
)

/**
 * Size and cleanup queries over the rebuildable caches: `page_texts` and `segment_translations`.
 * No query here touches reading positions, bookmarks, book settings, scan sessions or pages, the
 * user's words and corrections, or the Ottoman tables; those hold the user's own work.
 */
@Dao
interface StorageDao {
  /**
   * Every book with its cache sizes. Text sizes are UTF-8 byte lengths of the stored values; a
   * translation row also counts its key columns, since they are as long as a short sentence.
   */
  @Query(
    "SELECT b.id, b.title, b.fileName, b.coverFileName, b.fileSizeBytes, b.lastOpenedAt, " +
      "(SELECT COALESCE(SUM(LENGTH(CAST(p.json AS BLOB))), 0) FROM page_texts p WHERE p.bookId = b.id) AS textBytes, " +
      "(SELECT COALESCE(SUM(LENGTH(CAST(t.text AS BLOB)) + LENGTH(t.sourceHash) + LENGTH(t.pair) + " +
      "LENGTH(CAST(t.modelVersion AS BLOB))), 0) FROM segment_translations t WHERE t.bookId = b.id) AS translationBytes " +
      "FROM books b ORDER BY b.title COLLATE NOCASE",
  )
  suspend fun bookCacheBytes(): List<BookCacheBytes>

  /** Page texts whose book is no longer in the library; returns the number of rows deleted. */
  @Query("DELETE FROM page_texts WHERE bookId NOT IN (SELECT id FROM books)")
  suspend fun deleteOrphanPageTexts(): Int

  /** Translations whose book is no longer in the library; returns the number of rows deleted. */
  @Query("DELETE FROM segment_translations WHERE bookId NOT IN (SELECT id FROM books)")
  suspend fun deleteOrphanTranslations(): Int

  @Query("SELECT DISTINCT pair, modelVersion FROM segment_translations")
  suspend fun cachedPairVersions(): List<CachedPairVersion>

  /** Translations of [pair] cached under [modelVersion]; returns the number of rows deleted. */
  @Query("DELETE FROM segment_translations WHERE pair = :pair AND modelVersion = :modelVersion")
  suspend fun deleteTranslations(
    pair: String,
    modelVersion: String,
  ): Int

  /**
   * Ids of books not opened since [openedBefore] (never-opened books included) that still have a
   * cached page text or translation, longest unopened first.
   */
  @Query(
    "SELECT id FROM books WHERE (lastOpenedAt IS NULL OR lastOpenedAt < :openedBefore) " +
      "AND (EXISTS (SELECT 1 FROM segment_translations t WHERE t.bookId = books.id) " +
      "OR EXISTS (SELECT 1 FROM page_texts p WHERE p.bookId = books.id)) " +
      "ORDER BY lastOpenedAt IS NOT NULL, lastOpenedAt ASC, addedAt ASC",
  )
  suspend fun cleanupCandidates(openedBefore: Long): List<String>

  /**
   * Deletes the translations of [bookId] only while the book is still unopened since
   * [openedBefore], checked in the same statement, so a book opened after it was picked keeps its
   * rows. Returns the number of rows deleted.
   */
  @Query(
    "DELETE FROM segment_translations WHERE bookId = :bookId AND EXISTS (SELECT 1 FROM books " +
      "WHERE id = :bookId AND (lastOpenedAt IS NULL OR lastOpenedAt < :openedBefore))",
  )
  suspend fun deleteTranslationsIfUnopened(
    bookId: String,
    openedBefore: Long,
  ): Int

  /** As [deleteTranslationsIfUnopened], for the book's cached page texts. */
  @Query(
    "DELETE FROM page_texts WHERE bookId = :bookId AND EXISTS (SELECT 1 FROM books " +
      "WHERE id = :bookId AND (lastOpenedAt IS NULL OR lastOpenedAt < :openedBefore))",
  )
  suspend fun deletePageTextsIfUnopened(
    bookId: String,
    openedBefore: Long,
  ): Int

  /** Deletes every cached translation; returns the number of rows deleted. */
  @Query("DELETE FROM segment_translations")
  suspend fun deleteAllTranslations(): Int
}
