package dev.davidv.translator.library.scan.export

import android.util.Log
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.session.OutlineResult
import dev.davidv.translator.library.scan.session.PageOutlines
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.isNoSpace
import dev.davidv.translator.library.scan.session.processRequest
import dev.davidv.translator.library.scan.session.scanKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import uniffi.bindings.CancelToken
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.ScanException
import uniffi.bindings.ScanPdfWriterInterface
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Turns a draft scan session into a PDF and, when asked, a library book.
 *
 * [export] marks the session `EXPORTING`, so the user adds, replaces, reorders, deletes or edits no
 * page meanwhile ([ScanRepository.setState]), then makes the outlines and processed images that are
 * still missing, checks free space against an estimate,
 * writes `out.pdf` in the session directory page by page through the engine's writer and checks
 * the result with [ScanEngine.verifyPdf]. With "add to library" the PDF is imported as a book
 * marked with the session's origin and the session is finished ([ScanRepository.finishSession]),
 * which keeps or deletes the originals. Without, the session stays a draft and the file stays in
 * its directory for saving or sharing until the next export or the startup cleanup.
 *
 * Any failure or cancellation before the import aborts the writer, deletes the partial and the
 * written file and returns the session to `DRAFT` with its pages untouched; every error, a database
 * one included, ends as [ExportProgress.Failed]. Cancellation stops the native work within the page
 * being processed or written. Once the library has the book the export is done whatever follows: a
 * failure to finish the session is logged, never undone. A session that already has a book is not
 * written again: its book is returned as [ExportResult.alreadyInLibrary], and so is a book an
 * earlier export of the session imported before the process ended (found by its origin data).
 *
 * Processing, page encoding and the check run one at a time on [heavy] at
 * [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE], so the export never runs next to page OCR or
 * narration work. [subject] is the PDF's `/Subject` text, taken from the app's resources.
 */
class ScanExporter(
  private val repo: ScanRepository,
  private val library: LibraryRepository,
  private val engine: ScanEngine,
  private val heavy: HeavyWorkQueue,
  private val files: ScanFiles,
  private val clock: () -> Long,
  private val subject: String? = null,
) {
  private val outlines = PageOutlines(repo, engine, heavy) { false }

  fun export(
    sessionId: String,
    options: ExportOptions,
  ): Flow<ExportProgress> =
    flow {
      var run: Run? = null
      // Progress goes through this wrapper so an error raised by the collector is never taken for
      // an export failure: it is cleaned up after and rethrown as is, and nothing is emitted after it.
      val progress =
        FlowCollector<ExportProgress> { value ->
          try {
            emit(value)
          } catch (e: Throwable) {
            throw CollectorFailure(e)
          }
        }
      val outcome =
        try {
          repo.awaitStartupRepair()
          val session = repo.session(sessionId)
          when {
            session == null -> ExportProgress.Failed(ExportFailure.SESSION_GONE)
            session.bookId != null -> existingBook(session, session.bookId)
            session.state != ScanState.DRAFT.name -> ExportProgress.Failed(ExportFailure.WRITE_FAILED)
            else -> {
              val started = Run(session, options).also { run = it }
              repo.setState(sessionId, ScanState.EXPORTING)
              started.execute(progress)
            }
          }
        } catch (e: CollectorFailure) {
          withContext(NonCancellable) { run?.cleanUp() }
          throw e.cause
        } catch (e: CancellationException) {
          withContext(NonCancellable) { run?.cleanUp() }
          // A cancellation thrown while this export is still active is an error of the call that
          // threw it (Room reports some database failures so), not the user's stop.
          if (!currentCoroutineContext().isActive) throw e
          Log.w(TAG, "Scan export failed: ${e.javaClass.simpleName}")
          ExportProgress.Failed(ExportFailure.WRITE_FAILED)
        } catch (e: Exception) {
          Log.w(TAG, "Scan export failed: ${e.javaClass.simpleName}")
          ExportProgress.Failed(if (e.isNoSpace()) ExportFailure.NO_SPACE else ExportFailure.WRITE_FAILED)
        }
      if (outcome is ExportProgress.Failed) withContext(NonCancellable) { run?.cleanUp() }
      emit(outcome)
    }

  private suspend fun existingBook(
    session: ScanSessionEntity,
    bookId: String,
  ): ExportProgress {
    val book = library.book(bookId) ?: return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
    val result = ExportResult(bookId, library.bookFile(book), book.pageCount, 0, alreadyInLibrary = true)
    Log.i(TAG, "Session ${session.id.take(8)} already exported")
    return ExportProgress.Done(result)
  }

  /** One export of one session; [cleanUp] undoes everything it wrote. */
  private inner class Run(
    private val session: ScanSessionEntity,
    private val options: ExportOptions,
  ) {
    private val output = File(files.sessionDir(session.id), OUTPUT_NAME)
    private var writer: ScanPdfWriterInterface? = null
    private var token: CancelToken? = null

    suspend fun execute(collector: FlowCollector<ExportProgress>): ExportProgress {
      val started = clock()
      // Pages still inside the editor's undo window count as deleted.
      val initial = repo.pages(session.id).filter { it.pendingDeleteAt == null }
      if (initial.isEmpty()) return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
      val total = initial.size
      val pages = initial.toMutableList()

      // The estimate needs processed pages, so the first ones are made before anything is written.
      val sampled = minOf(ESTIMATE_SAMPLE, total)
      for (index in 0 until sampled) {
        pages[index] = ensureProcessed(pages[index], index, total, collector) ?: return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
      }
      val sample = (0 until sampled).sumOf { index -> estimate(pages[index]) }
      val estimated = sample / sampled * total
      // The library copies the file once more while it imports it.
      val pdfBytes = if (options.addToLibrary) estimated * 2 else estimated
      // Pages not yet processed get an image each, about as large as the sampled ones.
      val imageBytes = (0 until sampled).sumOf { index -> processedBytes(pages[index]) } / sampled
      val unprocessed = (sampled until total).count { index -> !hasProcessedFile(pages[index]) }
      if (!repo.hasSpaceFor(pdfBytes + imageBytes * unprocessed)) return ExportProgress.Failed(ExportFailure.NO_SPACE)

      withContext(NonCancellable) { output.delete() }
      val cancel = engine.newCancelToken().also { token = it }
      run {
        val pdf =
          withContext(NonCancellable) {
            engine.openWriter(output.path, meta(), options.preset)
          }.also { writer = it }
        for (index in 0 until total) {
          val page = ensureProcessed(pages[index], index, total, collector) ?: return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
          pages[index] = page
          collector.emit(ExportProgress.Page(index, total, ExportStage.WRITING))
          val input =
            PdfPageInput(
              processedPath = files.processed(session.id, page.processedName!!).path,
              encoding = encodingOf(page.processedName),
              mode = options.modeOverrides[page.id] ?: PdfPageMode.IMAGE,
              verified = false,
              recognizer = null,
            )
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { stoppable(cancel) { pdf.addPage(input, cancel) } }
        }
        val summary = heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { pdf.finish() }
        collector.emit(ExportProgress.Page(total, total, ExportStage.VERIFYING))
        try {
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { engine.verifyPdf(output.path, total) }
        } catch (e: ScanException) {
          if (e is ScanException.Cancelled) throw CancellationException("export cancelled")
          Log.w(TAG, "Scan export check failed: ${e.javaClass.simpleName}")
          return ExportProgress.Failed(ExportFailure.VERIFY_FAILED)
        }
        val unsearchable = options.modeOverrides.values.count { it != PdfPageMode.IMAGE } - summary.searchablePages.toInt()
        val result = deliver(total, unsearchable.coerceAtLeast(0), pageStamp(pages))
        Log.i(TAG, "Scan export of $total pages took ${clock() - started} ms")
        return result
      }
    }

    /**
     * Adds the file to the library and finishes the session, or leaves it as a draft with the file.
     * Nothing here is cancelled: the import and the session's end run as one step, so a book that
     * reaches the library is always reported as done.
     */
    private suspend fun deliver(
      total: Int,
      unsearchable: Int,
      stamp: List<String>,
    ): ExportProgress {
      if (!options.addToLibrary) {
        repo.setState(session.id, ScanState.DRAFT)
        return ExportProgress.Done(ExportResult(null, output, total, unsearchable, alreadyInLibrary = false, pageStamp = stamp))
      }
      currentCoroutineContext().ensureActive()
      val origin = if (session.scanKind == ScanKind.HANDWRITING) BookOrigin.HANDWRITING else BookOrigin.SCAN
      return withContext(NonCancellable) {
        // An earlier export of this session may have imported its book just before the process
        // ended. It stands for this export only when made from the same pages; after edits in the
        // restored draft the new PDF becomes a book of its own.
        library.scanBook(session.id)?.takeIf { madeFrom(it, stamp) }?.let { earlier ->
          output.delete()
          finish(earlier.id)
          return@withContext ExportProgress.Done(
            ExportResult(earlier.id, library.bookFile(earlier), total, unsearchable, alreadyInLibrary = true, pageStamp = stamp),
          )
        }
        when (val imported = library.importScan(output, options.title, origin, originMeta(total, stamp))) {
          is ImportResult.Imported -> {
            finish(imported.bookId)
            val book = library.book(imported.bookId)
            val pdf = book?.let(library::bookFile) ?: output
            ExportProgress.Done(ExportResult(imported.bookId, pdf, total, unsearchable, alreadyInLibrary = false, pageStamp = stamp))
          }
          is ImportResult.AlreadyInLibrary -> {
            // Identical bytes belong to another book; this session stays a draft of its own.
            output.delete()
            repo.setState(session.id, ScanState.DRAFT)
            val book = library.book(imported.bookId)
            val pdf = book?.let(library::bookFile) ?: output
            ExportProgress.Done(ExportResult(imported.bookId, pdf, total, unsearchable, alreadyInLibrary = true, pageStamp = stamp))
          }
          ImportResult.InsufficientStorage -> ExportProgress.Failed(ExportFailure.NO_SPACE)
          else -> ExportProgress.Failed(ExportFailure.WRITE_FAILED)
        }
      }
    }

    /**
     * Ends the session with its book [bookId]. The book is in the library already, so a failure
     * here is logged and the export still counts as done: a session left `EXPORTING` returns to a
     * draft at the next start, and its next export finds this book ([LibraryRepository.scanBook]).
     */
    private suspend fun finish(bookId: String) {
      try {
        repo.finishSession(session.id, bookId, options.keepOriginals)
      } catch (e: Exception) {
        Log.w(TAG, "Finishing the scan session failed: ${e.javaClass.simpleName}")
      }
    }

    /**
     * [page] with a current processed image, making its outline and image first when missing;
     * null when the page is gone or its image cannot be made.
     */
    private suspend fun ensureProcessed(
      page: ScanPageEntity,
      index: Int,
      total: Int,
      collector: FlowCollector<ExportProgress>,
    ): ScanPageEntity? {
      var current = repo.pages(session.id).firstOrNull { it.id == page.id } ?: return null
      if (current.processedName != null && files.processed(session.id, current.processedName!!).isFile) return current
      collector.emit(ExportProgress.Page(index, total, ExportStage.PROCESSING))
      if (current.quadJson == null) {
        when (val found = outlines.findAndStore(current)) {
          is OutlineResult.Stored -> current = found.page
          OutlineResult.Skipped -> current = repo.pages(session.id).firstOrNull { it.id == page.id } ?: return null
          OutlineResult.Unreadable -> return null
        }
      }
      if (current.processedName != null) {
        // The row named an image whose file is gone; it is made again under a new version.
        current = repo.updatePage(current.id) { it.copy(processedName = null, processedVersion = it.processedVersion + 1) } ?: return null
      }
      val fresh = repo.session(session.id) ?: return null
      val (request, name) = processRequest(files, fresh, current) ?: return null
      val row = current
      val cancel = engine.newCancelToken()
      heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) {
        // The scanner or the editor may have made this page while the export waited for its turn.
        if (repo.needsProcessing(row)) {
          stoppable(cancel) { engine.processPage(request, cancel) }
          repo.setProcessed(row, name)
        }
      }
      val stored = repo.pages(session.id).firstOrNull { it.id == page.id } ?: return null
      val processed = stored.processedName ?: return null
      return stored.takeIf { files.processed(session.id, processed).isFile }
    }

    private fun hasProcessedFile(page: ScanPageEntity): Boolean = page.processedName?.let { files.processed(session.id, it).isFile } == true

    private fun processedBytes(page: ScanPageEntity): Long = page.processedName?.let { files.processed(session.id, it).length() } ?: 0

    private suspend fun estimate(page: ScanPageEntity): Long =
      heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) {
        engine.estimatePageBytes(files.processed(session.id, page.processedName!!).path, encodingOf(page.processedName), options.preset)
      }

    private fun meta(): PdfMeta =
      PdfMeta(
        title = options.title,
        createdAtEpochS = clock() / 1000,
        origin = if (session.scanKind == ScanKind.HANDWRITING) BookOrigin.HANDWRITING.dbValue else BookOrigin.SCAN.dbValue,
        subject = subject,
      )

    private fun originMeta(
      total: Int,
      stamp: List<String>,
    ): String =
      JSONObject()
        .put("sessionId", session.id)
        .put("kind", session.kind)
        .put("pages", total)
        .put("preset", options.preset.name)
        .put(META_PAGE_STAMP, stamp.joinToString(","))
        .toString()

    /** True when [book]'s origin data says it was made from the pages of [stamp]. */
    private fun madeFrom(
      book: BookEntity,
      stamp: List<String>,
    ): Boolean =
      try {
        JSONObject(book.originMeta ?: "{}").optString(META_PAGE_STAMP, "") == stamp.joinToString(",")
      } catch (e: JSONException) {
        false
      }

    /**
     * Aborts the writer, removes what it wrote and returns the session to a draft. Each step runs
     * even when an earlier one fails; failures are logged, never thrown.
     */
    suspend fun cleanUp() {
      quietly("cancel") { token?.cancel() }
      quietly("abort") { writer?.abort() }
      quietly("delete") {
        output.delete()
        File(output.path + ScanFiles.PART_SUFFIX).delete()
      }
      quietly("state") {
        if (repo.session(session.id)?.state == ScanState.EXPORTING.name) repo.setState(session.id, ScanState.DRAFT)
      }
    }

    private suspend fun quietly(
      step: String,
      block: suspend () -> Unit,
    ) {
      try {
        block()
      } catch (e: Exception) {
        Log.w(TAG, "Scan export cleanup ($step) failed: ${e.javaClass.simpleName}")
      }
    }
  }

  /**
   * Runs the blocking native [call] so that cancelling the calling coroutine cancels [token],
   * which the native code polls, instead of waiting for the whole call. A native cancellation is
   * reported as the coroutine's cancellation.
   */
  private suspend fun <T> stoppable(
    token: CancelToken,
    call: () -> T,
  ): T =
    coroutineScope {
      val finished = AtomicBoolean(false)
      val watcher =
        launch {
          try {
            awaitCancellation()
          } finally {
            if (!finished.get()) token.cancel()
          }
        }
      try {
        call()
      } catch (e: ScanException.Cancelled) {
        throw CancellationException("export cancelled")
      } finally {
        finished.set(true)
        watcher.cancel()
      }
    }

  companion object {
    /** Name of the written PDF inside the session directory. */
    const val OUTPUT_NAME = "out.pdf"

    /** Pages whose encoded size the space estimate averages. */
    private const val ESTIMATE_SAMPLE = 3
    private const val TAG = "ScanExporter"

    /** Origin-data key of the pages a scan book was made from (see [pageStamp]). */
    private const val META_PAGE_STAMP = "pageStamp"

    /** Black and white pages are stored as bilevel PNGs, every other mode as JPEG. */
    private fun encodingOf(processedName: String?): PageEncoding =
      if (processedName?.endsWith(".png") == true) PageEncoding.BILEVEL else PageEncoding.JPEG
  }
}

/**
 * Carries an error thrown by the collector of an export's progress past the export's own error
 * handling. It extends [Throwable] so no `catch (e: Exception)` on the way takes it.
 */
private class CollectorFailure(
  override val cause: Throwable,
) : Throwable(cause)
