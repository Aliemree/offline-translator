package dev.davidv.translator.library.scan.export

import android.graphics.BitmapFactory
import android.util.Log
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.PdfModeRule
import dev.davidv.translator.library.scan.recognize.PdfPageMeta
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.session.OutlineResult
import dev.davidv.translator.library.scan.session.PageOutlines
import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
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
import kotlinx.coroutines.Dispatchers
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
import uniffi.bindings.CancelToken
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.RecognizedPage
import uniffi.bindings.ScanException
import uniffi.bindings.ScanPdfWriterInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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
 * Each page that may carry text (not an Image page) is recognized by the recognizer of the
 * session's kind ([recognizers]) unless it already has a recognition of its current processed
 * image by that recognizer's current version, and [PdfModeRule] picks its PDF mode from the
 * result. The words are stored next to the
 * page (`rec_<page>_v<version>.json`, [RecognizedPageJson]) and handed to the writer for a Hybrid
 * page's invisible text layer. A page whose recognition fails, finds no text or needs a missing
 * pack is written as an image and counted in [ExportResult.unsearchablePages]; the export goes on.
 * The book's origin data records the recognizer version of every page with a text layer
 * ([PdfPageMeta.recognizerVersion]); its document-level [ScanOriginMeta.recognizerVersion] names
 * the first such page's.
 *
 * Processing, recognition, page encoding and the check run one at a time on [heavy] at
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
  private val recognizers: (ScanKind) -> PageRecognizer? = { null },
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
    val result = ExportResult(bookId, library.bookFile(book), book.pageCount, 0, alreadyInLibrary = true, title = book.title)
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
      // A text layer adds a few kilobytes per page that may carry one.
      val textPages = pages.count { wantedMode(it) != PdfPageMode.IMAGE }
      val estimated = sample / sampled * total + textPages * TEXT_LAYER_BYTES
      // The library copies the file once more while it imports it.
      val pdfBytes = if (options.addToLibrary) estimated * 2 else estimated
      // Pages not yet processed get an image each, about as large as the sampled ones.
      val imageBytes = (0 until sampled).sumOf { index -> processedBytes(pages[index]) } / sampled
      val unprocessed = (sampled until total).count { index -> !hasProcessedFile(pages[index]) }
      if (!repo.hasSpaceFor(pdfBytes + imageBytes * unprocessed)) return ExportProgress.Failed(ExportFailure.NO_SPACE)

      withContext(NonCancellable) { output.delete() }
      val cancel = engine.newCancelToken().also { token = it }
      val recognizer = recognizers(session.scanKind)
      run {
        val pdf =
          withContext(NonCancellable) {
            engine.openWriter(output.path, meta(), options.preset)
          }.also { writer = it }
        var unsearchable = 0
        var searchable = 0
        val written = ArrayList<PdfPageMeta>(total)
        var used: RecognizedPage? = null
        for (index in 0 until total) {
          var page = ensureProcessed(pages[index], index, total, collector) ?: return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
          val wanted = wantedMode(page)
          var recognized: RecognizedPage? = null
          var status = RecognitionStatus.NONE
          if (wanted != PdfPageMode.IMAGE) {
            val outcome = recognition(page, index, total, collector, recognizer, cancel)
            page = outcome.page
            recognized = outcome.recognized
            status = outcome.status
          }
          pages[index] = page
          val review = ReviewState.entries.firstOrNull { it.name == page.reviewState } ?: ReviewState.NOT_REVIEWED
          // Text pages are written from T17 on; until then the rule never picks Text.
          val decision = PdfModeRule.decide(status, session.scanKind, recognized, review, wanted, textModeAvailable = false)
          val layer = recognized.takeIf { decision.mode == PdfPageMode.HYBRID }
          collector.emit(ExportProgress.Page(index, total, ExportStage.WRITING))
          val input =
            PdfPageInput(
              processedPath = files.processed(session.id, page.processedName!!).path,
              encoding = encodingOf(page.processedName),
              mode = decision.mode,
              verified = review == ReviewState.REVIEWED,
              recognizer = layer?.recognizerId,
              recognized = layer,
            )
          val result = heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { stoppable(cancel) { pdf.addPage(input, cancel) } }
          if (result.searchable) {
            searchable++
          } else if (wanted != PdfPageMode.IMAGE) {
            unsearchable++
          }
          if (layer != null && used == null) used = layer
          written +=
            PdfPageMeta(
              scanPage = index,
              // A page that got no text layer is a picture, whatever mode was asked for it.
              mode = if (result.searchable) decision.mode.name else PdfPageMode.IMAGE.name,
              verified = review == ReviewState.REVIEWED,
              flagged = recognized?.let(PdfModeRule::flaggedWords) ?: 0,
              appendedOriginal = false,
              recognizerVersion = layer?.recognizerVersion?.takeIf { result.searchable },
            )
        }
        heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { pdf.finish() }
        collector.emit(ExportProgress.Page(total, total, ExportStage.VERIFYING))
        try {
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { engine.verifyPdf(output.path, total) }
        } catch (e: ScanException) {
          if (e is ScanException.Cancelled) throw CancellationException("export cancelled")
          Log.w(TAG, "Scan export check failed: ${e.javaClass.simpleName}")
          return ExportProgress.Failed(ExportFailure.VERIFY_FAILED)
        }
        val stamp = pageStamp(pages)
        val origin =
          ScanOriginMeta(
            recognizer = used?.recognizerId,
            recognizerVersion = used?.recognizerVersion,
            pdfPages = written,
            sessionId = session.id,
            kind = session.kind,
            pages = total,
            preset = options.preset.name,
            pageStamp = stamp.joinToString(","),
          )
        val result = deliver(total, unsearchable, searchable, stamp, origin)
        Log.i(TAG, "Scan export of $total pages ($searchable with text, $unsearchable without) took ${clock() - started} ms")
        return result
      }
    }

    /**
     * The PDF mode asked for [page], or null to let its recognition decide: the export's override
     * for the page, else the page's own choice, else the document's [ExportOptions.pdfType].
     */
    private fun wantedMode(page: ScanPageEntity): PdfPageMode? =
      options.modeOverrides[page.id]
        ?: page.pdfMode?.let { mode -> PdfPageMode.entries.firstOrNull { it.name == mode } }
        ?: when (options.pdfType) {
          PdfType.AUTO -> null
          PdfType.IMAGE -> PdfPageMode.IMAGE
          PdfType.HYBRID -> PdfPageMode.HYBRID
        }

    /**
     * The recognition of [page]'s current processed image: the stored one when it was read from
     * this image by [recognizer] at its current [PageRecognizer.version], else a new one from
     * [recognizer], which is stored with the page under the recognizer's id and version. A stored
     * result (words or no text) of another recognizer or version is kept only while [recognizer]
     * cannot run or when the user reviewed the page. Without a recognizer, or when it needs a pack,
     * the page has none; a recognizer error is recorded as [RecognitionStatus.FAILED] and the
     * export goes on. Cancelling the export cancels the recognition.
     */
    private suspend fun recognition(
      page: ScanPageEntity,
      index: Int,
      total: Int,
      collector: FlowCollector<ExportProgress>,
      recognizer: PageRecognizer?,
      cancel: CancelToken,
    ): Recognition {
      val name = ScanFiles.recognitionName(page.id, page.processedVersion)
      val file = File(files.sessionDir(session.id), name)
      val storedStatus = RecognitionStatus.entries.firstOrNull { it.name == page.recognitionStatus }
      val earlier =
        if (page.recognitionName == name && (storedStatus == RecognitionStatus.DONE || storedStatus == RecognitionStatus.NO_TEXT)) {
          stored(file)
        } else {
          null
        }
      val availability = recognizer?.availability()
      if (earlier != null && storedStatus != null) {
        // A result of another recognizer or model is read again once that one can run; a page
        // the user reviewed keeps its words, and so does every page while no recognizer can run.
        val current = recognizer != null && earlier.recognizerId == recognizer.id && earlier.recognizerVersion == recognizer.version
        if (current || availability != Availability.Ready || page.reviewState == ReviewState.REVIEWED.name) {
          return Recognition(page, earlier.takeIf { storedStatus == RecognitionStatus.DONE }, storedStatus)
        }
      }
      if (recognizer == null) return Recognition(page, null, RecognitionStatus.NONE)
      when (availability) {
        Availability.Ready -> Unit
        is Availability.NeedsPack -> return Recognition(record(page, null, RecognitionStatus.NO_PACK), null, RecognitionStatus.NO_PACK)
        Availability.Unsupported, null -> return Recognition(page, null, RecognitionStatus.NONE)
      }
      collector.emit(ExportProgress.Page(index, total, ExportStage.RECOGNIZING))
      val image = files.processed(session.id, page.processedName!!)
      val recognized =
        try {
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) {
            val (width, height) = imageSize(image)
            stoppable(cancel) { recognizer.recognize(ProcessedPage(page.id, image.path, width, height, index), cancel) }
          }.copy(recognizerId = recognizer.id, recognizerVersion = recognizer.version)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // Native scan errors carry fixed reasons (no document text or file names), so they are logged.
          val reason = (e as? ScanException)?.message.orEmpty()
          Log.w(TAG, "Recognition of page $index failed: ${e.javaClass.simpleName} $reason")
          return Recognition(record(page, null, RecognitionStatus.FAILED), null, RecognitionStatus.FAILED)
        }
      val status = if (PdfModeRule.hasWritableWords(recognized)) RecognitionStatus.DONE else RecognitionStatus.NO_TEXT
      withContext(NonCancellable + Dispatchers.IO) { writeAtomically(file, RecognizedPageJson.encode(recognized)) }
      return Recognition(record(page, name, status), recognized.takeIf { status == RecognitionStatus.DONE }, status)
    }

    /** Stores [status] (and the file [name]) on the page; the stored row, or [page] when it changed meanwhile. */
    private suspend fun record(
      page: ScanPageEntity,
      name: String?,
      status: RecognitionStatus,
    ): ScanPageEntity {
      repo.setRecognition(page, name, status)
      return repo.page(page.id) ?: page
    }

    /** The recognition in [file], or null when it is missing or unreadable (it is then made again). */
    private suspend fun stored(file: File): RecognizedPage? =
      withContext(Dispatchers.IO) {
        try {
          if (file.isFile) RecognizedPageJson.decode(file.readText()) else null
        } catch (e: IOException) {
          null
        } catch (e: IllegalArgumentException) {
          Log.w(TAG, "Stored recognition is unreadable; the page is read again")
          null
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
      searchable: Int,
      stamp: List<String>,
      origin: ScanOriginMeta,
    ): ExportProgress {
      val done = { bookId: String?, pdf: File, already: Boolean ->
        ExportProgress.Done(
          ExportResult(bookId, pdf, total, unsearchable, already, stamp, searchablePages = searchable, title = options.title),
        )
      }
      if (!options.addToLibrary) {
        repo.setState(session.id, ScanState.DRAFT)
        return done(null, output, false)
      }
      currentCoroutineContext().ensureActive()
      val bookOrigin = if (session.scanKind == ScanKind.HANDWRITING) BookOrigin.HANDWRITING else BookOrigin.SCAN
      return withContext(NonCancellable) {
        // An earlier export of this session may have imported its book just before the process
        // ended. It stands for this export only when made from the same pages; after edits in the
        // restored draft the new PDF becomes a book of its own.
        library.scanBook(session.id)?.takeIf { madeFrom(it, stamp) }?.let { earlier ->
          output.delete()
          finish(earlier.id)
          return@withContext done(earlier.id, library.bookFile(earlier), true)
        }
        when (val imported = library.importScan(output, options.title, bookOrigin, origin.encode())) {
          is ImportResult.Imported -> {
            finish(imported.bookId)
            val book = library.book(imported.bookId)
            val pdf = book?.let(library::bookFile) ?: output
            done(imported.bookId, pdf, false)
          }
          is ImportResult.AlreadyInLibrary -> {
            // Identical bytes belong to another book; this session stays a draft of its own.
            output.delete()
            repo.setState(session.id, ScanState.DRAFT)
            val book = library.book(imported.bookId)
            val pdf = book?.let(library::bookFile) ?: output
            done(imported.bookId, pdf, true)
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
      var current = repo.page(page.id) ?: return null
      if (current.processedName != null && files.processed(session.id, current.processedName!!).isFile) return current
      collector.emit(ExportProgress.Page(index, total, ExportStage.PROCESSING))
      if (current.quadJson == null) {
        when (val found = outlines.findAndStore(current)) {
          is OutlineResult.Stored -> current = found.page
          OutlineResult.Skipped -> current = repo.page(page.id) ?: return null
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
      val stored = repo.page(page.id) ?: return null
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

    /** True when [book]'s origin data says it was made from the pages of [stamp]. */
    private fun madeFrom(
      book: BookEntity,
      stamp: List<String>,
    ): Boolean = ScanOriginMeta.decode(book.originMeta)?.pageStamp == stamp.joinToString(",")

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
    call: suspend () -> T,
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

    /** Bytes a page's invisible text layer adds to the PDF, about. */
    const val TEXT_LAYER_BYTES = 2048L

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

/** A page row with the recognition the export uses for it. */
private class Recognition(
  val page: ScanPageEntity,
  val recognized: RecognizedPage?,
  val status: RecognitionStatus,
)

/** Writes [text] to [file] through a `.part` file that is synced and renamed, so [file] is whole or absent. */
private fun writeAtomically(
  file: File,
  text: String,
) {
  val part = File(file.path + ScanFiles.PART_SUFFIX)
  try {
    FileOutputStream(part).use { out ->
      out.write(text.toByteArray(Charsets.UTF_8))
      out.fd.sync()
    }
    if (!part.renameTo(file)) throw IOException("rename failed")
  } finally {
    part.delete()
  }
}

/** Width and height in pixels of the image at [file]; throws [IOException] when it cannot be read. */
private fun imageSize(file: File): Pair<Int, Int> {
  val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(file.path, options)
  if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("processed page is not readable")
  return options.outWidth to options.outHeight
}
