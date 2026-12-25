package dev.davidv.translator.library.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A document or handwriting scan. [kind] is `DOCUMENT` or `HANDWRITING`, [state] is `DRAFT`,
 * `EXPORTING` or `DONE`, and [preset] is the PDF quality `SMALL`, `BALANCED` or `HIGH`.
 *
 * [bookId] is the library book the scan was exported to, null until the first export. It is the
 * only link from a scan to its book, so a later export or rewrite of the session can find the
 * existing book. Deleting the book deletes the session and its pages.
 *
 * [language] is the script the session is recognised in: `tr` for Latin-letter Turkish, `ota` for
 * Ottoman Turkish in Arabic script.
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
  @ColumnInfo(defaultValue = "'tr'") val language: String = "tr",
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
 *
 * [quadQuality] is the detector's grade of the outline (`GOOD`, `WEAK` or `BAD`), kept so that an
 * outline the user has not seen is still flagged after the scanner is closed; `USER` in
 * [quadSource] means the user set or confirmed the outline. [pendingDeleteAt] is set while a
 * delete can still be undone; such a page is hidden, and a page still marked at app start is
 * deleted then.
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
  val quadQuality: String? = null,
  val pendingDeleteAt: Long? = null,
)

/**
 * A word the user taught the recognizer; [source] is `ADDED` or `CORRECTED`. [word] is the folded
 * key; [display] is the word as the user last wrote it, shown in lists (null for rows that have
 * none, which then show the key).
 */
@Entity(tableName = "user_words")
data class UserWordEntity(
  @PrimaryKey val word: String,
  val source: String,
  val createdAt: Long,
  val display: String? = null,
)

/** How often the user replaced the recognized text [recognized] with [corrected]. */
@Entity(tableName = "corrections", primaryKeys = ["recognized", "corrected"])
data class CorrectionEntity(
  val recognized: String,
  val corrected: String,
  val count: Int,
  val lastUsedAt: Long,
)
