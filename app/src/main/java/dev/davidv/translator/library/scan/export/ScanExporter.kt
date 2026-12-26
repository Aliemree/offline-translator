package dev.davidv.translator.library.scan.export

import android.graphics.BitmapFactory
import android.util.Log
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.ReplaceResult
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.ModeDecision
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.PdfModeRule
import dev.davidv.translator.library.scan.recognize.PdfPageMeta
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.review.ReviewText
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
import uniffi.bindings.PageWriteResult
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.QualityPreset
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
 * session's kind: [recognizers] for a Turkish session, [ottomanRecognizers] for an Ottoman one
 * ([ScanSessionEntity.language]). An Ottoman book also gets Ottoman as its source language
 * ([ScanRepository.setBookLanguage]) when it reaches the library, and [ottomanBookChosen] hears
 * of it, since the language was the user's choice and no "detected as Ottoman" note is due.
 * A page is recognized unless it already has a recognition of its current processed image by
 * that recognizer's current version, and [PdfModeRule] picks its PDF mode from the result. The
 * words are stored next to the page (`rec_<page>_v<version>.json`, [RecognizedPageJson]) and handed to the writer for a Hybrid
 * page's invisible text layer. A page whose recognition fails, finds no text or needs a missing
 * pack is written as an image and counted in [ExportResult.unsearchablePages]; the export goes on.
 * The book's origin data records the recognizer version of every page with a text layer
 * ([PdfPageMeta.recognizerVersion]); its document-level [ScanOriginMeta.recognizerVersion] names
 * the first such page's.
 *
 * A page the user asked to be Text (the document's [PdfType.TEXT] or the page's own choice) is
 * written as a Text page only when a permitted font exists ([textFont]) and the user reviewed the
 * page; its verified text ([TextParagraphs]) then shows as plain text, with the page image after
 * it when [ExportOptions.appendOriginals] is on. Every other page gets its automatic mode. The
 * text of all Text pages is gathered before the first page is written, so the font is embedded
 * once.
 *
 * [rewrite] writes the book of a finished session again with the options it was made with, after
 * the user reviewed its text, and replaces the book's file in place
 * ([LibraryRepository.replaceScanFile]); the book keeps its id and reading position.
 *
 * Processing, recognition, page encoding and the check run one at a time on [heavy] at
 * [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE], so the export never runs next to page OCR or
 * narration work. [subject] is the PDF's `/Subject` text, taken from the app's resources;
 * [unverifiedSubject] replaces it for handwriting whose text nobody checked yet.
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
  private val ottomanRecognizers: (ScanKind) -> PageRecognizer? = { null },
  private val ottomanBookChosen: (bookId: String) -> Unit = {},
  private val unverifiedSubject: String? = subject,
  private val textFont: () -> String? = { null },
  private val rewriteDir: File = File(files.root, REWRITE_DIR),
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

  /**
   * Writes the book of finished session [sessionId] again from its originals and (reviewed)
   * recognition, with the preset, page modes and appended originals its origin data records, and
   * replaces the book's file in place. Pages the user reviewed are marked verified. A page whose
   * recognition failed ([RecognitionStatus.FAILED]) is read again; every other page keeps the
   * words stored with it. Fails with [ExportFailure.SESSION_GONE] when the session has no book any
   * more.
   */
  fun rewrite(sessionId: String): Flow<ExportProgress> =
    flow {
      var run: Run? = null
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
          val book = session?.bookId?.let { library.book(it) }
          if (session == null || book == null) {
            ExportProgress.Failed(ExportFailure.SESSION_GONE)
          } else {
            val started = Run(session, rewriteOptions(session, book), target = book).also { run = it }
            started.execute(progress)
          }
        } catch (e: CollectorFailure) {
          withContext(NonCancellable) { run?.cleanUp() }
          throw e.cause
        } catch (e: CancellationException) {
          withContext(NonCancellable) { run?.cleanUp() }
          if (!currentCoroutineContext().isActive) throw e
          Log.w(TAG, "Scan rewrite failed: ${e.javaClass.simpleName}")
          ExportProgress.Failed(ExportFailure.WRITE_FAILED)
        } catch (e: Exception) {
          Log.w(TAG, "Scan rewrite failed: ${e.javaClass.simpleName}")
          ExportProgress.Failed(if (e.isNoSpace()) ExportFailure.NO_SPACE else ExportFailure.WRITE_FAILED)
        }
      withContext(NonCancellable) { run?.cleanUp() }
      emit(outcome)
    }

  /** The options [book] was written with, read from its origin data. */
  private suspend fun rewriteOptions(
    session: ScanSessionEntity,
    book: BookEntity,
  ): ExportOptions {
    val meta = ScanOriginMeta.decode(book.originMeta)
    val pages = repo.pages(session.id).filter { it.pendingDeleteAt == null }
    val chosen = meta?.pdfType?.let { name -> PdfType.entries.firstOrNull { it.name == name } }
    val overrides =
      meta
        ?.pdfPages
        .orEmpty()
        .mapNotNull { written ->
          val page = pages.getOrNull(written.scanPage) ?: return@mapNotNull null
          // The user's own choice for the page when the book records it; a book written before
          // the choices were recorded keeps the modes its pages were written in.
          val name = if (chosen != null) written.requested ?: return@mapNotNull null else written.mode
          val mode = PdfPageMode.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
          page.id to mode
        }.toMap()
    return ExportOptions(
      title = book.title,
      preset = QualityPreset.entries.firstOrNull { it.name == meta?.preset } ?: QualityPreset.BALANCED,
      keepOriginals = true,
      addToLibrary = true,
      modeOverrides = overrides,
      pdfType = chosen ?: PdfType.AUTO,
      appendOriginals =
        meta?.appendOriginals
          ?: meta?.pdfPages?.let { written -> written.isEmpty() || written.any { it.appendedOriginal } }
          ?: true,
    )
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

  /**
   * One export of one session; [cleanUp] undoes everything it wrote. With [target] it is a rewrite
   * of that book: the session is finished, so pages are not changed and only pages whose
   * recognition failed are recognized, processed images missing from the session are made in
   * [rewriteDir] and deleted afterwards, and the PDF replaces the book's file.
   */
  private inner class Run(
    private val session: ScanSessionEntity,
    private val options: ExportOptions,
    private val target: BookEntity? = null,
  ) {
    private val output =
      if (target == null) File(files.sessionDir(session.id), OUTPUT_NAME) else File(rewriteDir, "${session.id}.pdf")
    private val rebuiltDir = File(rewriteDir, session.id)
    private var writer: ScanPdfWriterInterface? = null
    private var token: CancelToken? = null

    /** Processed images made for a rewrite, by page id. */
    private val rebuilt = HashMap<String, File>()

    private fun imageOf(page: ScanPageEntity): File = rebuilt[page.id] ?: files.processed(session.id, page.processedName!!)

    suspend fun execute(collector: FlowCollector<ExportProgress>): ExportProgress {
      val started = clock()
      // Pages still inside the editor's undo window count as deleted.
      val initial = repo.pages(session.id).filter { it.pendingDeleteAt == null }
      if (initial.isEmpty()) return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
      val total = initial.size
      val pages = initial.toMutableList()

      if (target != null) {
        // The new file is about as large as the book's; it is copied once more beside the book, and
        // the pages' processed images are made again while it is written.
        withContext(NonCancellable + Dispatchers.IO) { rebuiltDir.mkdirs() }
        if (!repo.hasSpaceFor(target.fileSizeBytes * 3)) return ExportProgress.Failed(ExportFailure.NO_SPACE)
        return write(pages, total, started, collector)
      }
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
      return write(pages, total, started, collector)
    }

    /** Writes [pages] into [output] and delivers the result; the space check has passed. */
    private suspend fun write(
      pages: MutableList<ScanPageEntity>,
      total: Int,
      started: Long,
      collector: FlowCollector<ExportProgress>,
    ): ExportProgress {
      withContext(NonCancellable) { output.delete() }
      val cancel = engine.newCancelToken().also { token = it }
      val recognizer =
        if (AppLanguages.isOttoman(session.language)) ottomanRecognizers(session.scanKind) else recognizers(session.scanKind)
      val text = textPages(pages)
      run {
        val pdf =
          withContext(NonCancellable) {
            engine.openWriter(output.path, meta(pages, text), options.preset)
          }.also { writer = it }
        var unsearchable = 0
        var searchable = 0
        var failed = 0
        var noPack = 0
        var failure: RecognitionFailure? = null
        val written = ArrayList<PdfPageMeta>(total)
        var used: RecognizedPage? = null
        for (index in 0 until total) {
          var page = ensureProcessed(pages[index], index, total, collector) ?: return ExportProgress.Failed(ExportFailure.WRITE_FAILED)
          val wanted = wantedMode(page)
          var recognized: RecognizedPage? = null
          var status = RecognitionStatus.NONE
          if (wanted != PdfPageMode.IMAGE) {
            // A rewrite reads only the pages whose recognition failed; the others keep their words.
            val reader = recognizer.takeIf { target == null || page.recognitionStatus == RecognitionStatus.FAILED.name }
            val outcome = recognition(page, index, total, collector, reader, cancel)
            page = outcome.page
            recognized = outcome.recognized
            status = outcome.status
            failure = RecognitionFailure.first(failure, outcome.failure)
          }
          pages[index] = page
          val review = ReviewState.entries.firstOrNull { it.name == page.reviewState } ?: ReviewState.NOT_REVIEWED
          val paragraphs = text.paragraphs[page.id]
          var decision = PdfModeRule.decide(status, session.scanKind, recognized, review, wanted, text.font != null)
          // Text is written only for a page whose reviewed text was prepared; any other page asked
          // to be Text gets its automatic mode.
          if (decision.mode == PdfPageMode.TEXT && paragraphs == null) {
            decision = PdfModeRule.decide(status, session.scanKind, recognized, review, null, text.font != null)
          }
          collector.emit(ExportProgress.Page(index, total, ExportStage.WRITING))
          val add: suspend (ModeDecision) -> PageWriteResult = { chosen ->
            val asText = chosen.mode == PdfPageMode.TEXT
            val input =
              PdfPageInput(
                processedPath = imageOf(page).path,
                encoding = encodingOf(page.processedName),
                mode = chosen.mode,
                verified = review == ReviewState.REVIEWED,
                recognizer = (recognized.takeIf { chosen.mode == PdfPageMode.HYBRID || asText })?.recognizerId,
                recognized = recognized.takeIf { chosen.mode == PdfPageMode.HYBRID },
                textParagraphs = if (asText) paragraphs.orEmpty() else emptyList(),
                appendOriginal = asText && options.appendOriginals,
              )
            heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { stoppable(cancel) { pdf.addPage(input, cancel) } }
          }
          val result =
            try {
              add(decision)
            } catch (e: ScanException.InvalidInput) {
              // The writer refuses a Text page whose text holds a character the font cannot draw
              // and leaves the document unchanged; the page then gets its automatic mode.
              if (decision.mode != PdfPageMode.TEXT) throw e
              Log.w(TAG, "Text page refused, written in its automatic mode")
              decision = PdfModeRule.decide(status, session.scanKind, recognized, review, null, false)
              add(decision)
            }
          val asText = decision.mode == PdfPageMode.TEXT
          val layer = recognized.takeIf { decision.mode == PdfPageMode.HYBRID }
          if (result.searchable) {
            searchable++
          } else if (wanted != PdfPageMode.IMAGE) {
            unsearchable++
            if (status == RecognitionStatus.FAILED) failed++
            if (status == RecognitionStatus.NO_PACK || (recognizer == null && status == RecognitionStatus.NONE)) noPack++
          }
          if (layer != null && used == null) used = layer
          val appended = asText && options.appendOriginals
          written +=
            PdfPageMeta(
              scanPage = index,
              // A page that got no text layer is a picture, whatever mode was asked for it.
              mode = if (result.searchable) decision.mode.name else PdfPageMode.IMAGE.name,
              verified = review == ReviewState.REVIEWED,
              flagged = recognized?.let(PdfModeRule::flaggedWords) ?: 0,
              appendedOriginal = appended,
              recognizerVersion = (layer ?: recognized.takeIf { asText })?.recognizerVersion?.takeIf { result.searchable },
              textPages = if (asText) (result.pdfPages.toInt() - if (appended) 1 else 0).coerceAtLeast(1) else 1,
              requested = options.modeOverrides[page.id]?.name,
              readerText = result.searchable && (layer ?: recognized.takeIf { asText })?.let(ReviewText::holdsMostlyWrittenText) == true,
            )
        }
        heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { pdf.finish() }
        collector.emit(ExportProgress.Page(total, total, ExportStage.VERIFYING))
        try {
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { engine.verifyPdf(output.path, pdfPageTotal(written)) }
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
            pdfType = options.pdfType.name,
            appendOriginals = options.appendOriginals,
            lang = session.language,
          )
        val result =
          if (target != null) {
            replace(
              target,
              total,
              unsearchable,
              searchable,
              stamp,
              origin,
            )
          } else {
            deliver(total, unsearchable, searchable, stamp, origin, keepScan = failed > 0)
          }.withFailedPages(failed, failure, noPack)
        Log.i(TAG, "Scan export of $total pages ($searchable with text, $unsearchable without) took ${clock() - started} ms")
        return result
      }
    }

    /**
     * The verified text of every page that may be written as Text: a page asked to be Text that
     * the user reviewed and whose recognition of its current image is stored with words. Empty, and
     * no font is looked up, when no page asks for Text.
     */
    private suspend fun textPages(pages: List<ScanPageEntity>): PreparedText {
      val candidates = pages.filter { wantedMode(it) == PdfPageMode.TEXT && it.reviewState == ReviewState.REVIEWED.name }
      if (candidates.isEmpty()) return PreparedText(null, emptyMap())
      val font = withContext(Dispatchers.IO) { textFont() } ?: return PreparedText(null, emptyMap())
      val paragraphs = HashMap<String, List<String>>()
      for (page in candidates) {
        val name = ScanFiles.recognitionName(page.id, page.processedVersion)
        if (page.recognitionName != name || page.recognitionStatus != RecognitionStatus.DONE.name) continue
        val recognized = stored(files.recognition(session, name)) ?: continue
        val text = TextParagraphs.of(recognized)
        if (text.isNotEmpty()) paragraphs[page.id] = text
      }
      return PreparedText(font, paragraphs)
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
          PdfType.TEXT -> PdfPageMode.TEXT
        }

    /**
     * The recognition of [page]'s current processed image: the stored one when it was read from
     * this image by [recognizer] at its current [PageRecognizer.version], else a new one from
     * [recognizer], which is stored with the page under the recognizer's id and version. A stored
     * result (words or no text) of another recognizer or version is kept only while [recognizer]
     * cannot run or when the user changed the page in review (reviewed or partly reviewed, or a word
     * carries [ReviewText.USER_CONFIDENCE]), so a
     * new model, threshold or word list never replaces the user's corrections. Without a
     * recognizer, or when it needs a pack, the page has none; a recognizer error is recorded as
     * [RecognitionStatus.FAILED] and the export goes on. Cancelling the export cancels the
     * recognition.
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
      val file = files.recognition(session, name)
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
        // the user corrected in review keeps its words, and so does every page while no
        // recognizer can run. A word with the user's confidence also marks the page corrected, so
        // an edit whose review-state update failed (a full disk) is not replaced either.
        val current = recognizer != null && earlier.recognizerId == recognizer.id && earlier.recognizerVersion == recognizer.version
        val corrected =
          page.reviewState == ReviewState.REVIEWED.name ||
            page.reviewState == ReviewState.PARTIAL.name ||
            earlier.lines.any { line -> line.words.any { it.confidence == ReviewText.USER_CONFIDENCE } }
        if (current || availability != Availability.Ready || corrected) {
          return Recognition(page, earlier.takeIf { storedStatus == RecognitionStatus.DONE }, storedStatus)
        }
      }
      if (recognizer == null) {
        // No recognizer, or a rewrite of a page that did not fail: without a stored recognition
        // the page stays a picture.
        return Recognition(page, null, RecognitionStatus.NONE)
      }
      when (availability) {
        Availability.Ready -> Unit
        is Availability.NeedsPack -> return Recognition(record(page, null, RecognitionStatus.NO_PACK), null, RecognitionStatus.NO_PACK)
        Availability.Unsupported, null -> return Recognition(page, null, RecognitionStatus.NONE)
      }
      collector.emit(ExportProgress.Page(index, total, ExportStage.RECOGNIZING))
      val image = imageOf(page)
      val recognized =
        try {
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) {
            val (width, height) = imageSize(image)
            val start = System.nanoTime()
            stoppable(cancel) { recognizer.recognize(ProcessedPage(page.id, image.path, width, height, index), cancel) }
              .also { Log.i(TAG, "Page $index recognized by ${recognizer.id} in ${(System.nanoTime() - start) / 1_000_000} ms") }
          }.copy(recognizerId = recognizer.id, recognizerVersion = recognizer.version)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // Native scan errors carry fixed reasons (no document text or file names), so they are logged.
          val reason = (e as? ScanException)?.message.orEmpty()
          Log.w(TAG, "Recognition of page $index failed: ${e.javaClass.simpleName} $reason")
          return Recognition(
            record(page, null, RecognitionStatus.FAILED),
            null,
            RecognitionStatus.FAILED,
            failure = RecognitionFailure.of(e),
          )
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
     * reaches the library is always reported as done. With [keepScan] the finished session keeps its
     * pages and originals even when the user did not ask to keep them, so pages whose recognition
     * failed can be read again into the book ([rewrite]).
     */
    private suspend fun deliver(
      total: Int,
      unsearchable: Int,
      searchable: Int,
      stamp: List<String>,
      origin: ScanOriginMeta,
      keepScan: Boolean,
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
          finish(earlier.id, keepScan)
          return@withContext done(earlier.id, library.bookFile(earlier), true)
        }
        when (val imported = library.importScan(output, options.title, bookOrigin, origin.encode())) {
          is ImportResult.Imported -> {
            finish(imported.bookId, keepScan)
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
     * Replaces [book]'s file with the written PDF and stores the new origin data with it. Not
     * cancelled: once the file replaced the book's, the rewrite is done.
     */
    private suspend fun replace(
      book: BookEntity,
      total: Int,
      unsearchable: Int,
      searchable: Int,
      stamp: List<String>,
      origin: ScanOriginMeta,
    ): ExportProgress {
      currentCoroutineContext().ensureActive()
      return withContext(NonCancellable) {
        when (val replaced = library.replaceScanFile(book.id, output, origin.encode())) {
          ReplaceResult.Replaced ->
            ExportProgress.Done(
              ExportResult(
                book.id,
                library.bookFile(book),
                total,
                unsearchable,
                alreadyInLibrary = false,
                pageStamp = stamp,
                searchablePages = searchable,
                title = book.title,
              ),
            )
          ReplaceResult.NotFound -> ExportProgress.Failed(ExportFailure.SESSION_GONE)
          is ReplaceResult.Failed ->
            ExportProgress.Failed(if (replaced.e.isNoSpace()) ExportFailure.NO_SPACE else ExportFailure.WRITE_FAILED)
          ReplaceResult.Unreadable -> ExportProgress.Failed(ExportFailure.VERIFY_FAILED)
        }
      }
    }

    /**
     * Ends the session with its book [bookId], keeping its pages when the user asked to or
     * [keepScan] says so. The book is in the library already, so a failure here is logged and the
     * export still counts as done: a session left `EXPORTING` returns to a draft at the next start,
     * and its next export finds this book ([LibraryRepository.scanBook]).
     */
    private suspend fun finish(
      bookId: String,
      keepScan: Boolean,
    ) {
      // An Ottoman book is read as Ottoman from its first opening; detection is not asked. A failed
      // language write leaves the book to detection and still lets the session finish.
      if (AppLanguages.isOttoman(session.language)) {
        try {
          repo.setBookLanguage(bookId, AppLanguages.OTTOMAN)
          ottomanBookChosen(bookId)
        } catch (e: Exception) {
          Log.w(TAG, "Storing the scanned book's language failed: ${e.javaClass.simpleName}")
        }
      }
      try {
        repo.finishSession(session.id, bookId, options.keepOriginals || keepScan)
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
      if (target != null) return rebuild(current)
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

    /**
     * [page] of a finished session with its processed image made again from its original with the
     * stored settings into [rebuiltDir], so the stored words still fit it; the page row is not
     * changed. Null when the image cannot be made.
     */
    private suspend fun rebuild(page: ScanPageEntity): ScanPageEntity? {
      val (request, name) = processRequest(files, session, page) ?: return null
      if (name != page.processedName) return null
      val out = File(rebuiltDir, name)
      val cancel = engine.newCancelToken()
      heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) {
        stoppable(cancel) { engine.processPage(request.copy(outputPath = out.path), cancel) }
      }
      if (!out.isFile) return null
      rebuilt[page.id] = out
      return page
    }

    private fun hasProcessedFile(page: ScanPageEntity): Boolean = page.processedName?.let { files.processed(session.id, it).isFile } == true

    private fun processedBytes(page: ScanPageEntity): Long = page.processedName?.let { files.processed(session.id, it).length() } ?: 0

    private suspend fun estimate(page: ScanPageEntity): Long =
      heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) {
        engine.estimatePageBytes(files.processed(session.id, page.processedName!!).path, encodingOf(page.processedName), options.preset)
      }

    /**
     * The document information: the unverified subject for handwriting with a page whose text may
     * be written and that nobody reviewed, and the Text page font with every character of [text].
     */
    private fun meta(
      pages: List<ScanPageEntity>,
      text: PreparedText,
    ): PdfMeta {
      val unverified =
        session.scanKind == ScanKind.HANDWRITING &&
          pages.any { it.reviewState != ReviewState.REVIEWED.name && wantedMode(it) != PdfPageMode.IMAGE }
      return PdfMeta(
        title = options.title,
        createdAtEpochS = clock() / 1000,
        origin = if (session.scanKind == ScanKind.HANDWRITING) BookOrigin.HANDWRITING.dbValue else BookOrigin.SCAN.dbValue,
        subject = if (unverified) unverifiedSubject else subject,
        textFont = text.font.takeIf { text.paragraphs.isNotEmpty() },
        textGlyphs = TextParagraphs.glyphs(text.paragraphs.values).takeIf { text.paragraphs.isNotEmpty() },
      )
    }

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
        if (target != null) rebuiltDir.deleteRecursively()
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

    /** Directory under the scan root where a rewrite writes its PDF and remade page images. */
    const val REWRITE_DIR = "rewrite"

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

/** The Text page font ([font], null without one) and the verified paragraphs by page id. */
private class PreparedText(
  val font: String?,
  val paragraphs: Map<String, List<String>>,
)

/** Number of PDF pages [written] describes. */
private fun pdfPageTotal(written: List<PdfPageMeta>): Int = written.sumOf { it.textPages + if (it.appendedOriginal) 1 else 0 }

/**
 * A page row with the recognition the export uses for it. [failure] is why a
 * [RecognitionStatus.FAILED] page failed.
 */
private class Recognition(
  val page: ScanPageEntity,
  val recognized: RecognizedPage?,
  val status: RecognitionStatus,
  val failure: RecognitionFailure? = null,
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

/**
 * [this] with [failed] pages whose recognition ended with an error, when it is a finished export;
 * [failure] is the cause told for them.
 */
private fun ExportProgress.withFailedPages(
  failed: Int,
  failure: RecognitionFailure?,
  noPack: Int,
): ExportProgress =
  if (this is ExportProgress.Done && (failed > 0 || noPack > 0)) {
    copy(result = result.copy(failedPages = failed, failure = failure, noPackPages = noPack))
  } else {
    this
  }
