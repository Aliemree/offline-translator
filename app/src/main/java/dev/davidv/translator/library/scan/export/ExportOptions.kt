package dev.davidv.translator.library.scan.export

import uniffi.bindings.PdfPageMode
import uniffi.bindings.QualityPreset
import java.io.File

/**
 * What the user chose for one PDF export. [modeOverrides] maps a page id to the PDF page type of
 * that page; pages without an entry are image pages.
 */
data class ExportOptions(
  val title: String,
  val preset: QualityPreset,
  val keepOriginals: Boolean,
  val addToLibrary: Boolean,
  val modeOverrides: Map<String, PdfPageMode> = emptyMap(),
)

/** Step of an export that a [ExportProgress.Page] reports. */
enum class ExportStage { PROCESSING, RECOGNIZING, WRITING, VERIFYING }

/** Why an export ended without a PDF; the session's pages are unchanged in every case. */
enum class ExportFailure { NO_SPACE, WRITE_FAILED, VERIFY_FAILED, CANCELLED }

/** Progress of one export, ending with exactly one [Done] or [Failed]. */
sealed interface ExportProgress {
  /** Page [index] (0-based) of [total] is at [stage]; [VERIFYING] reports `index == total`. */
  data class Page(
    val index: Int,
    val total: Int,
    val stage: ExportStage,
  ) : ExportProgress

  data class Done(
    val result: ExportResult,
  ) : ExportProgress

  data class Failed(
    val reason: ExportFailure,
  ) : ExportProgress
}

/**
 * A finished export. [bookId] is the library book, null when the PDF was not added to the library;
 * [pdf] is the library's file of that book or, without a book, the written file in the session's
 * directory. [alreadyInLibrary] says that the session had been exported before and its book was
 * returned instead of writing a second one.
 */
data class ExportResult(
  val bookId: String?,
  val pdf: File,
  val pageCount: Int,
  val unsearchablePages: Int,
  val alreadyInLibrary: Boolean,
)
