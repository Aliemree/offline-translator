package dev.davidv.translator.library.scan.export

import dev.davidv.translator.library.data.ScanPageEntity
import uniffi.bindings.PdfPageMode
import uniffi.bindings.QualityPreset
import uniffi.bindings.ScanException
import java.io.File
import java.io.IOException

/**
 * The PDF type the user chose for the whole document. [AUTO] lets each page's recognition decide
 * ([dev.davidv.translator.library.scan.recognize.PdfModeRule]); [IMAGE] writes every page as a
 * picture without recognizing it; [HYBRID] asks for a text layer on every page; [TEXT] writes each
 * reviewed page as plain text and every other page in its automatic mode.
 */
enum class PdfType { AUTO, IMAGE, HYBRID, TEXT }

/**
 * What the user chose for one PDF export. [pdfType] applies to every page; [modeOverrides] maps a
 * page id to the PDF page type of that page and wins over [pdfType] and the page's own choice.
 * [appendOriginals] puts the page image after each Text page, so the handwriting itself stays in
 * the PDF.
 */
data class ExportOptions(
  val title: String,
  val preset: QualityPreset,
  val keepOriginals: Boolean,
  val addToLibrary: Boolean,
  val modeOverrides: Map<String, PdfPageMode> = emptyMap(),
  val pdfType: PdfType = PdfType.IMAGE,
  val appendOriginals: Boolean = true,
)

/** Step of an export that a [ExportProgress.Page] reports. */
enum class ExportStage { PROCESSING, RECOGNIZING, WRITING, VERIFYING }

/**
 * Why an export ended without a PDF. The session's pages are unchanged in every case but
 * [SESSION_GONE]: the session no longer exists, because an earlier export finished it into the
 * library or it was deleted.
 */
enum class ExportFailure { NO_SPACE, WRITE_FAILED, VERIFY_FAILED, CANCELLED, SESSION_GONE }

/** Progress of one export, ending with exactly one [Done] or [Failed]. */
sealed interface ExportProgress {
  /**
   * Page [index] (0-based) of [total] is at [stage]; [VERIFYING] reports `index == total`.
   * [cancelling] says that the user stopped the export and it ends once the native step in
   * progress returns. [inService] says that the export runs under the foreground service, so it
   * goes on while the user leaves the app; it is set by [ScanExportRunner].
   */
  data class Page(
    val index: Int,
    val total: Int,
    val stage: ExportStage,
    val cancelling: Boolean = false,
    val inService: Boolean = false,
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
 * returned instead of writing a second one. [pageStamp] names the written pages with their settings
 * version, in order ([pageStamp] of the session's pages), so a screen can tell that the pages
 * changed after the PDF was made.
 *
 * [unsearchablePages] counts the pages that were to carry text (Automatic or Hybrid) but were
 * written as pictures only, because no text was recognized on them; [searchablePages] counts the
 * pages written with a text layer. [title] is the title the PDF was made with. [failedPages] counts
 * the [unsearchablePages] whose recognition ended with an error (for example a damaged model
 * file), as opposed to pages on which no text was found. [failure] is the cause of those errors
 * the user can act on first, null when there were none; see [RecognitionFailure]. [noPackPages]
 * counts the [unsearchablePages] that were not read at all because no text recognition pack was
 * installed, so their text may well be there.
 */
data class ExportResult(
  val bookId: String?,
  val pdf: File,
  val pageCount: Int,
  val unsearchablePages: Int,
  val alreadyInLibrary: Boolean,
  val pageStamp: List<String> = emptyList(),
  val searchablePages: Int = 0,
  val title: String = "",
  val failedPages: Int = 0,
  val failure: RecognitionFailure? = null,
  val noPackPages: Int = 0,
)

/**
 * Why text recognition failed on a page, by what the user can do about it. When pages failed for
 * different causes, the one earlier in this order is told: [PACK] has its own fix (a new download),
 * and [IMAGE] is not fixed by only trying again.
 */
enum class RecognitionFailure {
  /** A recognition model is missing or cannot be loaded; fetching its pack again can fix it. */
  PACK,

  /** The page image could not be read (a damaged or cut-off file, for example on a full disk). */
  IMAGE,

  /** The loaded models failed while reading the page, usually because memory ran short. */
  ENGINE,
  ;

  companion object {
    /** The cause [error], thrown by a page recognizer, stands for. */
    fun of(error: Exception): RecognitionFailure =
      when (error) {
        is ScanException.Model -> PACK
        is ScanException.Io, is ScanException.InvalidInput, is IOException -> IMAGE
        else -> ENGINE
      }

    /** The cause of [a] and [b] the user acts on first; null when neither is known. */
    fun first(
      a: RecognitionFailure?,
      b: RecognitionFailure?,
    ): RecognitionFailure? = listOfNotNull(a, b).minByOrNull { it.ordinal }
  }
}

/**
 * The pages a PDF of [pages] holds, as `id:processedVersion` in page order: pages awaiting their
 * delete are left out. Any reorder, delete or settings change gives a different list.
 */
fun pageStamp(pages: List<ScanPageEntity>): List<String> =
  pages.filter { it.pendingDeleteAt == null }.sortedBy { it.position }.map { "${it.id}:${it.processedVersion}" }
