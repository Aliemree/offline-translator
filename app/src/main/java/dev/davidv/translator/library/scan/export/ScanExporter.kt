package dev.davidv.translator.library.scan.export

import android.util.Log
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uniffi.bindings.CancelToken
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.ScanException
import uniffi.bindings.ScanPdfWriterInterface
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Turns a draft scan session into a PDF and, when asked, a library book.
 *
 * [export] marks the session `EXPORTING`, so no page is added or changed meanwhile, then makes the
 * outlines and processed images that are still missing, checks free space against an estimate,
 * writes `out.pdf` in the session directory page by page through the engine's writer and checks
 * the result with [ScanEngine.verifyPdf]. With "add to library" the PDF is imported as a book
 * marked with the session's origin and the session is finished ([ScanRepository.finishSession]),
 * which keeps or deletes the originals. Without, the session stays a draft and the file stays in
 * its directory for saving or sharing until the next export or the startup cleanup.
 *
 * Any failure or cancellation aborts the writer, deletes the partial and the written file and
 * returns the session to `DRAFT` with its pages untouched. Cancellation stops the native work
 * within the page being processed or written. A session that already has a book is not written
 * again: its book is returned as [ExportResult.alreadyInLibrary].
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
      repo.awaitStartupRepair()
      val session = repo.session(sessionId)
      if (session == null) {
        emit(ExportProgress.Failed(ExportFailure.WRITE_FAILED))
        return@flow
      }
      session.bookId?.let { bookId ->
        emit(existingBook(session, bookId))
        return@flow
      }
      if (session.state != ScanState.DRAFT.name) {
        emit(ExportProgress.Failed(ExportFailure.WRITE_FAILED))
        return@flow
      }
      repo.setState(sessionId, ScanState.EXPORTING)
      val run = Run(session, options)
      val outcome =
        try {
          run.execute(this)
        } catch (e: CancellationException) {
          withContext(NonCancellable) { run.cleanUp() }
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Scan export failed: ${e.javaClass.simpleName}")
          ExportProgress.Failed(if (e.isNoSpace()) ExportFailure.NO_SPACE else ExportFailure.WRITE_FAILED)
        }
      if (outcome is ExportProgress.Failed) withContext(NonCancellable) { run.cleanUp() }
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
      val needed = if (options.addToLibrary) estimated * 2 else estimated
      if (!repo.hasSpaceFor(needed)) return ExportProgress.Failed(ExportFailure.NO_SPACE)

      withContext(NonCancellable) { output.delete() }
      val cancel = engine.newCancelToken().also { token = it }
      run {
        val pdf =
          withContext(NonCancellable) {
            engine.openWriter(output.path, meta(), options.preset)
          }.also { writer = it }
        for (index in 0 until total) {
          val page = ensureProcessed(pages[index], index, total, collector) ?: return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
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
        val result = deliver(total, unsearchable.coerceAtLeast(0))
        Log.i(TAG, "Scan export of $total pages took ${clock() - started} ms")
        return result
      }
    }

    /** Adds the file to the library and finishes the session, or leaves it as a draft with the file. */
    private suspend fun deliver(
      total: Int,
      unsearchable: Int,
    ): ExportProgress {
      if (!options.addToLibrary) {
        repo.setState(session.id, ScanState.DRAFT)
        return ExportProgress.Done(ExportResult(null, output, total, unsearchable, alreadyInLibrary = false))
      }
      val origin = if (session.scanKind == ScanKind.HANDWRITING) BookOrigin.HANDWRITING else BookOrigin.SCAN
      return withContext(NonCancellable) {
        when (val imported = library.importScan(output, options.title, origin, originMeta(total))) {
          is ImportResult.Imported -> {
            repo.finishSession(session.id, imported.bookId, options.keepOriginals)
            val book = library.book(imported.bookId)
            val pdf = book?.let(library::bookFile) ?: output
            ExportProgress.Done(ExportResult(imported.bookId, pdf, total, unsearchable, alreadyInLibrary = false))
          }
          is ImportResult.AlreadyInLibrary -> {
            // Identical bytes belong to another book; this session stays a draft of its own.
            output.delete()
            repo.setState(session.id, ScanState.DRAFT)
            val book = library.book(imported.bookId)
            val pdf = book?.let(library::bookFile) ?: output
            ExportProgress.Done(ExportResult(imported.bookId, pdf, total, unsearchable, alreadyInLibrary = true))
          }
          ImportResult.InsufficientStorage -> ExportProgress.Failed(ExportFailure.NO_SPACE)
          else -> ExportProgress.Failed(ExportFailure.WRITE_FAILED)
        }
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

    private fun originMeta(total: Int): String =
      JSONObject()
        .put("sessionId", session.id)
        .put("kind", session.kind)
        .put("pages", total)
        .put("preset", options.preset.name)
        .toString()

    /** Aborts the writer, removes what it wrote and returns the session to a draft. */
    suspend fun cleanUp() {
      token?.cancel()
      writer?.abort()
      try {
        output.delete()
        File(output.path + ScanFiles.PART_SUFFIX).delete()
        if (repo.session(session.id)?.state == ScanState.EXPORTING.name) repo.setState(session.id, ScanState.DRAFT)
      } catch (e: IOException) {
        Log.w(TAG, "Scan export cleanup failed: ${e.javaClass.simpleName}")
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

    /** Black and white pages are stored as bilevel PNGs, every other mode as JPEG. */
    private fun encodingOf(processedName: String?): PageEncoding =
      if (processedName?.endsWith(".png") == true) PageEncoding.BILEVEL else PageEncoding.JPEG
  }
}
