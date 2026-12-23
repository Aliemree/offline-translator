package dev.davidv.translator.library.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A document or handwriting scan. [kind] is `DOCUMENT` or `HANDWRITING`, [state] is `DRAFT`,
 * `EXPORTING` or `DONE`, and [preset] is the PDF quality `SMALL`, `BALANCED` or `HIGH`.
 *
 * [bookId] is the library book the scan was exported to, null until the first export. It is the
 * only link from a scan to its book: exporting a session that already has a book updates that
 * book instead of adding another. Deleting the book deletes the session and its pages.
 */
@Entity(
  tableName = "scan_sessions",
  foreignKeys = [
    ForeignKey(
      entity = BookEntity::class,
      parentColumns = ["id"],
      childColumns = ["bookId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [Index(value = ["bookId"])],
)
data class ScanSessionEntity(
  @PrimaryKey val id: String,
  val title: String,
  val kind: String,
  val state: String,
  val preset: String,
  val keepOriginals: Boolean,
  val createdAt: Long,
  val updatedAt: Long,
  val bookId: String?,
)

/**
 * One page of a scan session; file names are relative to the session's directory.
 *
 * [position] orders the pages within the session. [quadJson] is the page outline chosen by
 * [quadSource] (`MODEL`, `CLASSIC`, `FALLBACK` or `USER`), [rotation] counts clockwise quarter
 * turns 0..3, [colorMode] is `COLOR`, `GRAY` or `BLACK_WHITE`. [processedName] is the processed
 * image made from those settings at [processedVersion]. [recognitionStatus] is `NONE`, `DONE`,
 * `FAILED`, `CANCELLED`, `NO_PACK` or `NO_TEXT`; [reviewState] is `NOT_REVIEWED`, `PARTIAL` or
 * `REVIEWED`. [pdfMode] is `IMAGE`, `HYBRID` or `TEXT`; null lets the exporter choose.
 */
@Entity(
  tableName = "scan_pages",
  foreignKeys = [
    ForeignKey(
      entity = ScanSessionEntity::class,
      parentColumns = ["id"],
      childColumns = ["sessionId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [Index(value = ["sessionId", "position"])],
)
data class ScanPageEntity(
  @PrimaryKey val id: String,
  val sessionId: String,
  val position: Int,
  val originalName: String,
  val quadJson: String?,
  val quadSource: String?,
  val rotation: Int,
  val colorMode: String,
  val filterJson: String,
  val processedName: String?,
  val processedVersion: Int,
  val recognitionName: String?,
  val recognitionStatus: String,
  val reviewState: String,
  val pdfMode: String?,
)

/** A word the user taught the recognizer; [source] is `ADDED` or `CORRECTED`. */
@Entity(tableName = "user_words")
data class UserWordEntity(
  @PrimaryKey val word: String,
  val source: String,
  val createdAt: Long,
)

/** How often the user replaced the recognized text [recognized] with [corrected]. */
@Entity(tableName = "corrections", primaryKeys = ["recognized", "corrected"])
data class CorrectionEntity(
  val recognized: String,
  val corrected: String,
  val count: Int,
  val lastUsedAt: Long,
)
