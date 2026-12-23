package dev.davidv.translator.library.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * A library book. Only the file name is stored; the file lives under `filesDir/books/`.
 *
 * [origin] is a [BookOrigin.dbValue] and [originMeta] holds origin-specific JSON (null for
 * imported books). [textRevision] grows each time the book's file is replaced in place through
 * [BookDao.replaceFile], so a reader or cache holding data from the old file can notice the
 * change.
 */
@Entity(
  tableName = "books",
  indices = [Index(value = ["sha256"], unique = true)],
)
data class BookEntity(
  @PrimaryKey val id: String,
  val title: String,
  val fileName: String,
  val sha256: String,
  val fileSizeBytes: Long,
  val pageCount: Int,
  val addedAt: Long,
  val lastOpenedAt: Long?,
  val coverFileName: String?,
  @ColumnInfo(defaultValue = "'imported'") val origin: String = BookOrigin.IMPORTED.dbValue,
  val originMeta: String? = null,
  @ColumnInfo(defaultValue = "0") val textRevision: Int = 0,
)

/** Where a library book came from; stored in [BookEntity.origin]. */
enum class BookOrigin(
  val dbValue: String,
) {
  IMPORTED("imported"),
  SCAN("scan"),
  HANDWRITING("handwriting"),
  ;

  companion object {
    /** An unknown value, such as one written by a newer app version, reads as [IMPORTED]. */
    fun of(value: String): BookOrigin = entries.firstOrNull { it.dbValue == value } ?: IMPORTED
  }
}

/**
 * The last reading position of a book, shared by the reader and narration. [pageIndex] and
 * [pageOffsetFraction] are where the reader or narration last was. [segmentId] is the last
 * sentence narration reached, in `p{page}:s{index}` form; the reader keeps it when it saves a
 * page position, so narration resumes at that sentence. It is null until the book is narrated.
 */
@Entity(
  tableName = "reading_positions",
  foreignKeys = [
    ForeignKey(
      entity = BookEntity::class,
      parentColumns = ["id"],
      childColumns = ["bookId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
data class ReadingPositionEntity(
  @PrimaryKey val bookId: String,
  val pageIndex: Int,
  val pageOffsetFraction: Float,
  val segmentId: String?,
  val updatedAt: Long,
)

/** A bookmarked page. A page can be bookmarked once per book. */
@Entity(
  tableName = "bookmarks",
  foreignKeys = [
    ForeignKey(
      entity = BookEntity::class,
      parentColumns = ["id"],
      childColumns = ["bookId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [Index(value = ["bookId", "pageIndex"], unique = true)],
)
data class BookmarkEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val bookId: String,
  val pageIndex: Int,
  val createdAt: Long,
)

data class BookWithPosition(
  @Embedded val book: BookEntity,
  @Relation(parentColumn = "id", entityColumn = "bookId")
  val position: ReadingPositionEntity?,
)
