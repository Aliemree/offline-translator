package dev.davidv.translator.library.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * Per-book reading and narration settings. [readMode] is `TRANSLATION` or `ORIGINAL`; null
 * [sourceLanguage], [viewMode], [voiceName] and [speechSpeed] mean "use the default".
 */
@Entity(
  tableName = "book_settings",
  foreignKeys = [
    ForeignKey(
      entity = BookEntity::class,
      parentColumns = ["id"],
      childColumns = ["bookId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
data class BookSettingsEntity(
  @PrimaryKey val bookId: String,
  val sourceLanguage: String?,
  val translate: Boolean,
  val viewMode: String?,
  val voiceName: String? = null,
  val speechSpeed: Float? = null,
  @ColumnInfo(defaultValue = "'TRANSLATION'") val readMode: String = "TRANSLATION",
)

/** Extracted text of one page as JSON, tagged with where it came from and the extractor version. */
@Entity(
  tableName = "page_texts",
  primaryKeys = ["bookId", "pageIndex"],
  foreignKeys = [
    ForeignKey(
      entity = BookEntity::class,
      parentColumns = ["id"],
      childColumns = ["bookId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
data class PageTextEntity(
  val bookId: String,
  val pageIndex: Int,
  val origin: String,
  val json: String,
  val extractorVersion: String,
)

/** Cached translation of one segment. [pair] is `"$from>$to"`; a new [modelVersion] misses the cache. */
@Entity(
  tableName = "segment_translations",
  primaryKeys = ["bookId", "pageIndex", "segmentIndex", "sourceHash", "pair", "modelVersion"],
  foreignKeys = [
    ForeignKey(
      entity = BookEntity::class,
      parentColumns = ["id"],
      childColumns = ["bookId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
data class SegmentTranslationEntity(
  val bookId: String,
  val pageIndex: Int,
  val segmentIndex: Int,
  val sourceHash: String,
  val pair: String,
  val modelVersion: String,
  val text: String,
)
