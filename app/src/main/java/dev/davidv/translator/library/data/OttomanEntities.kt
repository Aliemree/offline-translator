package dev.davidv.translator.library.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One user correction on a page of an Ottoman book. [charStart] is the UTF-16 offset in the page's
 * body text, made by joining `PageText.lines` in order with `\n`. [layer] is the layer the fix
 * belongs to: `ORIG`, `LATN`, `MODERN`, or `QUOTE_OFF` (the user marked a quote as Turkish).
 * [source] is the word the fix replaced, so a fix whose word moved after a new text revision can
 * be recognised as stale. Deleting the book deletes its fixes.
 */
@Entity(
  tableName = "ota_fixes",
  foreignKeys = [
    ForeignKey(
      entity = BookEntity::class,
      parentColumns = ["id"],
      childColumns = ["bookId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [Index(value = ["bookId", "pageIndex"], name = "index_ota_fixes_book_page")],
)
data class OtaFixEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val bookId: String,
  val pageIndex: Int,
  val charStart: Int,
  val layer: String,
  val source: String,
  val corrected: String,
  val updatedAt: Long,
)

/**
 * A reading the user gave for an Ottoman word, shared by all books. [form] is the word's search key
 * form; [latin] and [modern] are the user's Latin-letter and present-day readings, null when not
 * given. [count] is how many times the user gave a reading for this form. [updatedAt] is a version
 * that rises on every save (see [OtaUserLexiconDao.put]), not a wall-clock time to show the user.
 */
@Entity(tableName = "ota_user_lexicon")
data class OtaUserLexiconEntity(
  @PrimaryKey val form: String,
  val latin: String?,
  val modern: String?,
  @ColumnInfo(defaultValue = "1") val count: Int = 1,
  val updatedAt: Long,
)
