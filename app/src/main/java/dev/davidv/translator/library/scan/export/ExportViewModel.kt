package dev.davidv.translator.library.scan.export

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PackDownload
import dev.davidv.translator.library.scan.recognize.RecognitionPacks
import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.isNoSpace
import dev.davidv.translator.library.scan.session.outlineNeedsCheck
import dev.davidv.translator.library.scan.session.scanKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.bindings.PdfPageMode
import uniffi.bindings.QualityPreset
import java.io.File
import java.io.IOException

/**
 * Keeps a long export going when the app leaves the screen; see [ScanExportRunner] for which
 * exports it gets. [start] returns false when the system refused the start (for example while
 * the app is in the background); it is then tried again with the export's next progress.
 */
fun interface ExportForeground {
  fun start(sessionId: String): Boolean
}

/**
 * Runs scan exports in the application's scope, one per session, so an export survives its
 * screen: a rotated or reopened export screen reads the same progress from [progress]. The last
 * progress of a session is kept until [clear] or the next [start]. Every export ends with a
 * [ExportProgress.Done] or [ExportProgress.Failed]: an error the exporter did not turn into a
 * failure is published as one here, never passed to the app's crash handler.
 *
 * An export that may take long ([runsInService]: text recognition, or more than
 * [IN_APP_MAX_PAGES] pages) is handed to [foreground] (a foreground service with its progress and
 * a Cancel action in a notification) as it starts, while the screen that started it is visible,
 * so the system keeps the process while the user does something else. A refused start is tried
 * again with each progress until it succeeds. A rewrite is handed over once its page count is
 * known to be above [IN_APP_MAX_PAGES]. Other exports run as an in-app coroutine only.
 * [ExportProgress.Page.inService] tells the screen which of the two runs.
 *
 * [onIdle] runs after the last running export ended, so the recognition models it loaded can be
 * freed at once instead of staying resident next to the reader.
 */
class ScanExportRunner(
  private val exporter: ScanExporter,
  private val scope: CoroutineScope,
  private val foreground: ExportForeground? = null,
  private val onIdle: () -> Unit = {},
) {
  private val states = MutableStateFlow<Map<String, ExportProgress>>(emptyMap())
  private val jobs = HashMap<String, Job>()

  // Sessions whose running export is to run under [foreground], and those it was handed to; both
  // are cleared when the next export of the session starts.
  private val wantsService = HashSet<String>()
  private val inForeground = HashSet<String>()

  /** The latest progress of [sessionId]'s export, null when none ran since the app started. */
  fun progress(sessionId: String): Flow<ExportProgress?> = states.map { it[sessionId] }

  /** The latest progress of [sessionId]'s export now; see [progress]. */
  fun current(sessionId: String): ExportProgress? = states.value[sessionId]

  /**
   * Follows the export of [sessionId] until it ends and returns its result, passing each page
   * progress to [onPage]. Returns null at once when no export of it runs and no result is kept
   * ([clear] forgot it); while an export runs, a missing progress means its first is not yet
   * published.
   */
  suspend fun awaitEnd(
    sessionId: String,
    onPage: (ExportProgress.Page) -> Unit,
  ): ExportProgress? =
    progress(sessionId)
      .onEach { if (it is ExportProgress.Page) onPage(it) }
      .first { progress -> if (progress == null) !isRunning(sessionId) else progress !is ExportProgress.Page }

  /** True while an export of [sessionId] runs. */
  fun isRunning(sessionId: String): Boolean = synchronized(jobs) { jobs[sessionId]?.isActive == true }

  /**
   * Starts exporting [sessionId] unless an export of it already runs; returns whether it started.
   * [inService] runs it under the foreground service from its start; see [runsInService].
   */
  fun start(
    sessionId: String,
    options: ExportOptions,
    inService: Boolean = false,
  ): Boolean = launch(sessionId, inService) { exporter.export(sessionId, options) }

  /**
   * Writes the book of finished session [sessionId] again after a review, or to read its failed
   * pages again ([ScanExporter.rewrite]), unless an export or rewrite of it already runs; returns
   * whether it started. Its progress is [progress] of the same session. [inService] runs it under
   * the foreground service from its start, for a rewrite that recognizes pages.
   */
  fun startRewrite(
    sessionId: String,
    inService: Boolean = false,
  ): Boolean = launch(sessionId, inService) { exporter.rewrite(sessionId) }

  private fun launch(
    sessionId: String,
    inService: Boolean,
    work: () -> Flow<ExportProgress>,
  ): Boolean {
    synchronized(jobs) {
      if (jobs[sessionId]?.isActive == true) return false
      inForeground.remove(sessionId)
      wantsService.remove(sessionId)
      if (inService) wantsService.add(sessionId)
      // A new export never inherits the stopping state of the one before it.
      states.update { it - sessionId }
      val job =
        scope.launch {
          try {
            work().collect { publish(sessionId, it) }
          } catch (e: CancellationException) {
            if (isActive) {
              // Not a stop: an error the export reported as a cancellation.
              Log.w(TAG, "Scan export ended with ${e.javaClass.simpleName}")
              publish(sessionId, ExportProgress.Failed(ExportFailure.WRITE_FAILED))
            } else {
              publish(sessionId, ExportProgress.Failed(ExportFailure.CANCELLED))
              throw e
            }
          } catch (e: Exception) {
            Log.w(TAG, "Scan export ended with ${e.javaClass.simpleName}")
            publish(sessionId, ExportProgress.Failed(if (e.isNoSpace()) ExportFailure.NO_SPACE else ExportFailure.WRITE_FAILED))
          }
        }
      jobs[sessionId] = job
      job.invokeOnCompletion { cause ->
        val idle =
          synchronized(jobs) {
            if (jobs[sessionId] === job) jobs.remove(sessionId)
            // An export that ended without a result (an Error) must not leave a progress bar behind.
            if (states.value[sessionId] is ExportProgress.Page) {
              if (cause != null) Log.w(TAG, "Scan export stopped by ${cause.javaClass.simpleName}")
              publish(sessionId, ExportProgress.Failed(ExportFailure.WRITE_FAILED))
            }
            // Every job leaves the map only in its own handler, under this lock, so exactly one
            // handler sees it empty, even when several exports end at the same moment.
            jobs.isEmpty()
          }
        if (idle) onIdle()
      }
    }
    // Outside the lock: the hand-over calls into the system. The job's own progress waits for
    // nothing here, so the first progress may already be published.
    publish(sessionId, ExportProgress.Page(0, 0, ExportStage.PROCESSING), first = true)
    return true
  }

  /**
   * Stops the export of [sessionId]; the session returns to a draft. Once the PDF is written and
   * being checked or added to the library ([ExportStage.VERIFYING]) the export is no longer
   * stopped: the book may already be in the library. Returns whether the export was stopped.
   *
   * The native step in progress (a page's recognition can take half a minute on a slow device)
   * returns before the export ends, so the progress is published at once with
   * [ExportProgress.Page.cancelling] set, and keeps it until the export ends.
   */
  fun cancel(sessionId: String): Boolean =
    synchronized(jobs) {
      val job = jobs[sessionId] ?: return false
      val shown = states.value[sessionId] as? ExportProgress.Page
      if (shown == null || !stoppable(shown)) return false
      job.cancel()
      states.update { it + (sessionId to shown.copy(cancelling = true)) }
      true
    }

  /** Forgets the finished export of [sessionId], so its screen shows the options again. */
  fun clear(sessionId: String) {
    synchronized(jobs) { if (jobs[sessionId]?.isActive != true) states.update { it - sessionId } }
  }

  private fun publish(
    sessionId: String,
    progress: ExportProgress,
    first: Boolean = false,
  ) {
    val handOver =
      progress is ExportProgress.Page &&
        foreground != null &&
        synchronized(jobs) {
          if (progress.total > IN_APP_MAX_PAGES) wantsService.add(sessionId)
          sessionId in wantsService && sessionId !in inForeground
        }
    if (handOver && foreground?.start(sessionId) == true) synchronized(jobs) { inForeground.add(sessionId) }
    // Under the same lock as cancel, so a stop is decided on the stage the screen showed.
    synchronized(jobs) {
      val current = states.value[sessionId]
      // The first progress of a start never replaces what the export itself published meanwhile.
      if (first && current != null) {
        if (current is ExportProgress.Page && sessionId in inForeground && !current.inService) {
          states.update { it + (sessionId to current.copy(inService = true)) }
        }
        return
      }
      val stopping = (current as? ExportProgress.Page)?.cancelling == true
      val shown =
        if (progress is ExportProgress.Page) {
          progress.copy(cancelling = progress.cancelling || stopping, inService = sessionId in inForeground)
        } else {
          progress
        }
      states.update { it + (sessionId to shown) }
    }
  }

  companion object {
    private const val TAG = "ScanExportRunner"

    /**
     * Exports of at most this many pages without text recognition run in the app only; longer
     * ones, and every export that recognizes text, run under the foreground service.
     */
    const val IN_APP_MAX_PAGES = 5

    /**
     * Whether an export of [pageCount] pages runs under the foreground service: with text
     * recognition ([recognizes]) a page can take half a minute on a slow device, so even a short
     * export may outlast the user's wait on the screen.
     */
    fun runsInService(
      pageCount: Int,
      recognizes: Boolean,
    ): Boolean = recognizes || pageCount > IN_APP_MAX_PAGES

    /** Whether an export at [progress] can still be stopped and is not stopping already; see [cancel]. */
    fun stoppable(progress: ExportProgress?): Boolean =
      progress is ExportProgress.Page && progress.stage != ExportStage.VERIFYING && !progress.cancelling
  }
}

/**
 * What the export screen shows. [estimates] holds the PDF size per preset once it is known, for
 * image pages; [textPages] pages were read with text and get a text layer, [unreadPages] are read
 * when the PDF is made and [imagePages] stay pictures ([pageTextCounts]), from [pdfType], each
 * page's stored recognition and [recognition], the availability of text recognition (null until
 * known). [packProgress] is the progress of a recognition pack
 * download while one runs; [packFailed] says the last one ended with an error,
 * [packSecureConnection] that the error was a secure-connection failure, and [packNotListed]
 * that the download list has no recognition pack to fetch. [upgradeBytes] is the size of the OCR
 * quality pack while recognition is ready without it and it can be fetched, else null. [draft]
 * is true while the session is still a draft (a new PDF can be made from it), false once an export
 * finished it into the library or it was deleted. [sessionKept] is true while the session row
 * exists, so its recognized text can still be reviewed (an export into the library without the
 * originals removes it), and null until the first look at the row. [textModeAvailable] says that a
 * permitted font for Text pages exists on the device; [appendOriginals] puts each Text page's
 * original image after it. [interrupted] says that this draft's last export was cut off when the
 * app's process ended, so the screen tells the user once that the PDF was not made.
 * [reviewablePages] counts the pages whose recognized text is stored, which the review can open.
 * [packRepair] follows a repair of the recognition pack the screen started, so its card can say
 * that the pack was fetched again. [lastResult] is the last finished export or rewrite shown, kept
 * while a later rewrite of the book is stopped or fails ([shownResult]). [language] is the
 * session's language (`tr` or `ota`), which picks its recognizer. [uncheckedPages] counts the
 * pages whose outline may be wrong and was not checked in the editor, which the form names before
 * the PDF is made.
 */
data class ExportUiState(
  val loaded: Boolean = false,
  val missing: Boolean = false,
  val kind: ScanKind = ScanKind.DOCUMENT,
  val language: String = AppLanguages.TURKISH,
  val title: String = "",
  val preset: QualityPreset = QualityPreset.BALANCED,
  val keepOriginals: Boolean = false,
  val addToLibrary: Boolean = true,
  val pageCount: Int = 0,
  val estimates: Map<QualityPreset, Long> = emptyMap(),
  val originalsBytes: Long = 0,
  val progress: ExportProgress? = null,
  val draft: Boolean = false,
  val sessionKept: Boolean? = null,
  val pdfType: PdfType = PdfType.AUTO,
  val recognition: Availability? = null,
  val packProgress: Float? = null,
  val packFailed: Boolean = false,
  val packSecureConnection: Boolean = false,
  val packNotListed: Boolean = false,
  val upgradeBytes: Long? = null,
  val textPages: Int = 0,
  val unreadPages: Int = 0,
  val imagePages: Int = 0,
  val textModeAvailable: Boolean = false,
  val appendOriginals: Boolean = true,
  val interrupted: Boolean = false,
  val reviewablePages: Int = 0,
  val packRepair: PackRepair = PackRepair.NONE,
  val lastResult: ExportResult? = null,
  val uncheckedPages: Int = 0,
) {
  /**
   * Whether the failed pages of [result] can be read again into its library book: the book was
   * made and its scan is kept, so the pages are still there ([ExportViewModel.recognizeAgain]).
   */
  fun canRecognizeAgain(result: ExportResult): Boolean = result.bookId != null && result.failedPages > 0 && sessionKept == true && !draft

  /**
   * Whether this is an Ottoman handwriting scan, whose pages no recognizer reads: the reader types
   * their text on the review screen instead.
   */
  fun typesText(): Boolean = kind == ScanKind.HANDWRITING && AppLanguages.isOttoman(language)

  /**
   * The finished result to show: the current one, or the last one while a later rewrite of the
   * finished scan was stopped or failed, so the book's result and its actions stay on screen.
   * Null for a draft without a finished result, which shows its options.
   */
  fun shownResult(): ExportResult? =
    when (val current = progress) {
      is ExportProgress.Done -> current.result
      is ExportProgress.Failed -> lastResult.takeIf { !draft }
      else -> null
    }

  /**
   * Whether an export started now runs under the foreground service; see
   * [ScanExportRunner.runsInService]. While the recognizer is not yet known ([recognition] null)
   * the export counts as recognizing, so a quick tap never leaves a long export in the app only.
   */
  fun runsInService(): Boolean =
    ScanExportRunner.runsInService(
      pageCount,
      recognizes = (recognition == null || recognition == Availability.Ready) && pdfType != PdfType.IMAGE,
    )

  /** Estimated PDF size with [preset], text layers included; null while unknown. */
  fun estimate(preset: QualityPreset): Long? = estimates[preset]?.let { it + (textPages + unreadPages) * ScanExporter.TEXT_LAYER_BYTES }
}

/**
 * A repair of the recognition pack started from the export screen: [QUEUED] until its download is
 * seen running, [RUNNING] while it runs, [DONE] once it ended without an error. A failed repair
 * goes back to [NONE]; the download's failure is shown on its own.
 */
enum class PackRepair { NONE, QUEUED, RUNNING, DONE }

/**
 * The pages of an export by what their PDF page will hold. [text] pages were read and hold
 * writable text, so they get a text layer; [unread] pages are read only when the PDF is made, so
 * whether they hold text is not known yet; [image] pages stay pictures.
 */
data class PageTextCounts(
  val text: Int,
  val unread: Int,
  val image: Int,
)

/**
 * The counts of [pages] exported as [type]. A page has text only when its current processed image
 * was read with writable text ([ScanFiles.hasCurrentRecognition]), the same stored status the
 * review and the exporter use, so the form never names as text a page the PDF then writes as a
 * picture. A page read without text, or asked to be Image, is a picture; a page not read yet is
 * [PageTextCounts.unread] while [recognition] is ready, else a picture.
 */
fun pageTextCounts(
  pages: List<ScanPageEntity>,
  type: PdfType,
  recognition: Availability?,
): PageTextCounts {
  var text = 0
  var unread = 0
  for (page in pages) {
    val wanted = page.pdfMode ?: type.name
    val current = page.recognitionName == ScanFiles.recognitionName(page.id, page.processedVersion)
    when {
      wanted == PdfPageMode.IMAGE.name || wanted == PdfType.IMAGE.name -> Unit
      ScanFiles.hasCurrentRecognition(page) -> text++
      current && page.recognitionStatus == RecognitionStatus.NO_TEXT.name -> Unit
      recognition == Availability.Ready -> unread++
    }
  }
  return PageTextCounts(text, unread, pages.size - text - unread)
}

/**
 * The export screen of one scan session. The options live in [savedState], so rotation and
 * process death keep them; the export itself runs in [runner], outside this view model.
 * Size estimates are made from the session's processed pages on the heavy-work queue at
 * prefetch priority, so they never hold up the page on screen.
 *
 * A finished PDF of a draft is shown again when the screen is opened again, unless the pages
 * changed since it was made: then the options are shown, so the next PDF holds the changes.
 *
 * The title is also stored on the session: [TITLE_SAVE_DELAY_MS] after the user stops typing, at
 * [start] and when the screen closes, in [writeScope] so the write outlives the screen. A screen
 * opened again, the draft list and the exported book then use the typed title. A blank title is
 * never stored.
 */
class ExportViewModel(
  private val sessionId: String,
  private val repo: ScanRepository,
  private val engine: ScanEngine,
  private val heavy: HeavyWorkQueue,
  private val runner: ScanExportRunner,
  private val resolver: ContentResolver,
  private val shareDir: File,
  private val savedState: SavedStateHandle,
  private val packs: RecognitionPacks? = null,
  private val writeScope: CoroutineScope? = null,
  private val textModeAvailable: () -> Boolean = { false },
) : ViewModel() {
  private val mutableState = MutableStateFlow(ExportUiState())
  val state: StateFlow<ExportUiState> = mutableState.asStateFlow()

  private val mutableMessage = MutableStateFlow<Int?>(null)

  // The trimmed title typed and not yet stored on the session; taken by [storeTitle].
  @Volatile private var unsavedTitle: String? = null
  private var titleSave: Job? = null
  private val titleLock = Mutex()

  // Whether this screen showed that the draft's last export was cut off; the notice is then
  // dropped when the screen closes or a new export starts.
  @Volatile private var interruptedShown = false

  // Bumped by [recheckRecognition]; each change reads the recognizer's availability again.
  private val recognitionChecks = MutableStateFlow(0)

  // Pages of the session as last read, for the expected Hybrid/Image counts.
  @Volatile private var pageRows: List<ScanPageEntity> = emptyList()

  /** A one-shot message (string resource) for the snackbar; [messageShown] clears it. */
  val message: StateFlow<Int?> = mutableMessage.asStateFlow()

  init {
    viewModelScope.launch {
      // A result made from pages changed since is dropped before the progress is shown, so the
      // screen never offers an outdated PDF.
      dropStaleResult()
      // Progress is followed on its own: the size estimates below wait behind the export's own
      // jobs on the heavy-work queue and must not hold the progress back.
      launch {
        runner.progress(sessionId).collectLatest { p ->
          mutableState.update { it.copy(progress = p, lastResult = (p as? ExportProgress.Done)?.result ?: it.lastResult) }
          // A stopped, failed or finished export may have stored recognized pages since the screen
          // opened; the review entry counts them again.
          if (p !is ExportProgress.Page) countReviewable()
        }
      }
      // Read before the options, so a Text choice is never restored where it cannot be written.
      val available = withContext(Dispatchers.IO) { textModeAvailable() }
      mutableState.update { it.copy(textModeAvailable = available) }
      load()?.let { (session, pages) ->
        launch { estimate(session, pages.mapNotNull { it.processedName }, pages.size) }
        packs?.let { recognition -> launch { followRecognition(recognition) } }
      }
    }
    viewModelScope.launch {
      // Followed rather than read once: the startup repair that finds a cut-off export may end
      // after this screen was restored.
      repo.interruptedExports.collect { ids ->
        if (sessionId in ids) {
          interruptedShown = true
          mutableState.update { it.copy(interrupted = true) }
        }
      }
    }
    viewModelScope.launch {
      repo.observeSession(sessionId).collect { stored ->
        mutableState.update { it.copy(draft = stored?.state == ScanState.DRAFT.name, sessionKept = stored != null) }
      }
    }
  }

  /**
   * Reads text recognition again; the screen calls this when it comes back to the foreground, so a
   * pack installed meanwhile in Settings (the Ottoman pack) is seen.
   */
  fun recheckRecognition() {
    recognitionChecks.update { it + 1 }
  }

  /**
   * Keeps [ExportUiState.recognition] current: it is read again whenever a recognition pack
   * download starts, moves or ends, and on [recheckRecognition], so the screen offers Hybrid as
   * soon as the pack is installed.
   */
  private suspend fun followRecognition(recognition: RecognitionPacks) {
    combine(recognition.downloading, recognitionChecks) { download, _ -> download }.collectLatest { download ->
      val kind = mutableState.value.kind
      val language = mutableState.value.language
      val (available, upgrade) =
        withContext(Dispatchers.IO) {
          try {
            // The quality pack reads Latin letters; it is never offered for another language.
            val turkish = AppLanguages.isTurkish(language)
            recognition.availability(kind, language) to recognition.qualityUpgradeBytes(kind)?.takeIf { turkish }
          } catch (e: Exception) {
            Log.w(TAG, "Recognition availability unknown: ${e.javaClass.simpleName}")
            Availability.Unsupported to null
          }
        }
      mutableState.update {
        it
          .copy(
            recognition = available,
            packProgress = download.progress,
            packFailed = download.failed,
            packSecureConnection = download.secureConnection,
            // A download that starts shows that the list had the pack after all.
            packNotListed = it.packNotListed && download.progress == null,
            // The quality pack is offered only beside a recognizer that already reads pages.
            upgradeBytes = upgrade.takeIf { available == Availability.Ready },
            packRepair = it.packRepair.after(download),
          ).withCounts()
      }
    }
  }

  /**
   * The repair state once [download] is seen. A repair that was queued ends only after its download
   * was seen running, so a state from before it started cannot end it.
   */
  private fun PackRepair.after(download: PackDownload): PackRepair =
    when (this) {
      PackRepair.QUEUED -> if (download.progress != null) PackRepair.RUNNING else this
      PackRepair.RUNNING ->
        when {
          download.progress != null -> this
          download.failed -> PackRepair.NONE
          else -> PackRepair.DONE
        }
      else -> this
    }

  /** [this] with the expected Hybrid and Image counts of the session's pages. */
  private fun ExportUiState.withCounts(): ExportUiState {
    val counts = pageTextCounts(pageRows, pdfType, recognition)
    return copy(textPages = counts.text, unreadPages = counts.unread, imagePages = counts.image)
  }

  /** Clears a finished export of this draft whose pages have changed since it was written. */
  private suspend fun dropStaleResult() {
    val last = runner.current(sessionId) as? ExportProgress.Done ?: return
    val session = repo.session(sessionId) ?: return
    if (session.state == ScanState.DRAFT.name && last.result.pageStamp != pageStamp(repo.pages(sessionId))) {
      runner.clear(sessionId)
    }
  }

  /** Counts again the pages whose recognized words the review can open. */
  private suspend fun countReviewable() {
    if (repo.session(sessionId) == null) return
    val count = repo.pages(sessionId).filter { it.pendingDeleteAt == null }.count(ScanFiles::hasCurrentRecognition)
    mutableState.update { it.copy(reviewablePages = count) }
  }

  /** Reads the session into the state; returns it with its pages, or null when it is gone. */
  private suspend fun load(): Pair<String, List<ScanPageEntity>>? {
    val session = repo.session(sessionId)
    if (session == null) {
      // A session finished into the library still shows its result; without one there is nothing to show.
      val finished = runner.current(sessionId)
      mutableState.update { it.copy(loaded = true, missing = finished !is ExportProgress.Done) }
      return null
    }
    val pages = repo.pages(sessionId).filter { it.pendingDeleteAt == null }
    pageRows = pages
    val originals =
      withContext(Dispatchers.IO) {
        pages.sumOf { repo.files.original(session, it.originalName).length() }
      }
    mutableState.update {
      it.copy(
        loaded = true,
        kind = session.scanKind,
        language = session.language,
        title = savedState[KEY_TITLE] ?: session.title,
        preset = savedState.get<String>(KEY_PRESET)?.let(QualityPreset::valueOf) ?: QualityPreset.valueOf(session.preset),
        keepOriginals = savedState[KEY_KEEP] ?: session.keepOriginals,
        addToLibrary = savedState[KEY_LIBRARY] ?: true,
        pageCount = pages.size,
        originalsBytes = originals,
        draft = session.state == ScanState.DRAFT.name,
        pdfType =
          savedState.get<String>(KEY_TYPE)?.let { name -> PdfType.entries.firstOrNull { it.name == name } }
            ?.takeIf { type -> type != PdfType.TEXT || it.textModeAvailable } ?: PdfType.AUTO,
        appendOriginals = savedState[KEY_APPEND] ?: true,
        reviewablePages = pages.count(ScanFiles::hasCurrentRecognition),
        uncheckedPages = pages.count { page -> page.outlineNeedsCheck() },
      ).withCounts()
    }
    return session.id to pages
  }

  private suspend fun estimate(
    sessionId: String,
    processed: List<String>,
    total: Int,
  ) {
    val sample = processed.take(SAMPLE).map { repo.files.processed(sessionId, it) }.filter { it.isFile }
    if (sample.isEmpty() || total == 0) return
    val estimates = HashMap<QualityPreset, Long>()
    for (preset in QualityPreset.entries) {
      try {
        val bytes =
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_PREFETCH)) {
            sample.sumOf { file ->
              val encoding = if (file.name.endsWith(".png")) uniffi.bindings.PageEncoding.BILEVEL else uniffi.bindings.PageEncoding.JPEG
              engine.estimatePageBytes(file.path, encoding, preset)
            }
          }
        estimates[preset] = bytes / sample.size * total
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // A page processed again meanwhile has a new file; the size stays unknown then.
        Log.w(TAG, "Size estimate failed: ${e.javaClass.simpleName}")
        return
      }
      mutableState.update { it.copy(estimates = HashMap(estimates)) }
    }
  }

  fun setTitle(title: String) {
    savedState[KEY_TITLE] = title
    mutableState.update { it.copy(title = title) }
    titleSave?.cancel()
    unsavedTitle = title.trim().ifEmpty { null }
    if (unsavedTitle != null) {
      titleSave =
        viewModelScope.launch {
          delay(TITLE_SAVE_DELAY_MS)
          storeTitle(writeScope ?: viewModelScope)
        }
    }
  }

  /** Writes the title not yet stored to the session in [scope]; later writes always win. */
  private fun storeTitle(scope: CoroutineScope) {
    scope.launch {
      titleLock.withLock {
        val title = unsavedTitle ?: return@withLock
        unsavedTitle = null
        try {
          repo.setTitle(sessionId, title)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Storing the scan title failed: ${e.javaClass.simpleName}")
        }
      }
    }
  }

  fun setPreset(preset: QualityPreset) {
    savedState[KEY_PRESET] = preset.name
    mutableState.update { it.copy(preset = preset) }
  }

  fun setPdfType(type: PdfType) {
    savedState[KEY_TYPE] = type.name
    mutableState.update { it.copy(pdfType = type).withCounts() }
  }

  /**
   * Starts downloading the text recognition pack; the screen follows its progress. When the
   * download list has no pack to fetch the screen says so, instead of a button that does nothing.
   */
  fun downloadRecognitionPack() {
    val queued =
      try {
        packs?.download() ?: false
      } catch (e: Exception) {
        Log.w(TAG, "Recognition pack download not started: ${e.javaClass.simpleName}")
        false
      }
    mutableState.update { it.copy(packNotListed = !queued) }
  }

  /**
   * Fetches the recognition pack again after an export in which recognition failed with an error
   * (for example a damaged model file); the screen follows its progress like [downloadRecognitionPack].
   */
  fun repairRecognitionPack() {
    val queued =
      try {
        packs?.repair() ?: false
      } catch (e: Exception) {
        Log.w(TAG, "Recognition pack repair not started: ${e.javaClass.simpleName}")
        false
      }
    mutableState.update { it.copy(packNotListed = !queued, packRepair = if (queued) PackRepair.QUEUED else PackRepair.NONE) }
  }

  /**
   * Reads the pages whose recognition failed again and writes the library book again with their
   * text ([ScanExportRunner.startRewrite]); the screen follows it like an export. A pack repair told
   * on the result is done with: the next result says whether the pages were read.
   */
  fun recognizeAgain() {
    mutableState.update { it.copy(packRepair = PackRepair.NONE) }
    runner.startRewrite(sessionId, inService = true)
  }

  fun setAppendOriginals(append: Boolean) {
    savedState[KEY_APPEND] = append
    mutableState.update { it.copy(appendOriginals = append) }
  }

  fun setKeepOriginals(keep: Boolean) {
    savedState[KEY_KEEP] = keep
    mutableState.update { it.copy(keepOriginals = keep) }
  }

  fun setAddToLibrary(add: Boolean) {
    savedState[KEY_LIBRARY] = add
    mutableState.update { it.copy(addToLibrary = add) }
  }

  fun start() {
    val current = mutableState.value
    val title = current.title.trim().ifEmpty { return }
    titleSave?.cancel()
    unsavedTitle = title
    storeTitle(writeScope ?: viewModelScope)
    repo.takeInterruptedExport(sessionId)
    mutableState.update { it.copy(interrupted = false) }
    runner.start(
      sessionId,
      ExportOptions(
        title,
        current.preset,
        current.keepOriginals,
        current.addToLibrary,
        pdfType = current.pdfType,
        appendOriginals = current.appendOriginals,
      ),
      inService = current.runsInService(),
    )
  }

  fun cancel() {
    runner.cancel(sessionId)
  }

  /** Back to the options after a finished or failed export, for a new PDF of the draft. */
  fun reset() = runner.clear(sessionId)

  /** Copies the finished PDF to [uri], a document the user created in the system file picker. */
  fun saveTo(uri: Uri) {
    val pdf = finishedPdf() ?: return
    viewModelScope.launch {
      val ok =
        withContext(Dispatchers.IO) {
          try {
            val output = resolver.openOutputStream(uri, "w") ?: return@withContext false
            output.use { out -> pdf.inputStream().use { it.copyTo(out) } }
            true
          } catch (e: IOException) {
            Log.w(TAG, "Saving the PDF failed: ${e.javaClass.simpleName}")
            false
          } catch (e: SecurityException) {
            Log.w(TAG, "Saving the PDF was refused: ${e.javaClass.simpleName}")
            false
          }
        }
      mutableMessage.value = if (ok) R.string.scan_export_saved else R.string.scan_export_save_failed
    }
  }

  /**
   * A copy of the finished PDF named after its title in a new share directory ([ShareDirs]), for a
   * share intent; null when there is none or it cannot be written.
   */
  suspend fun shareCopy(): File? {
    val pdf = finishedPdf() ?: return null
    val name = shareFileName(finishedTitle())
    return withContext(Dispatchers.IO) {
      try {
        File(ShareDirs.fresh(shareDir), name).also { target -> pdf.copyTo(target, overwrite = true) }
      } catch (e: IOException) {
        Log.w(TAG, "Preparing the PDF to share failed: ${e.javaClass.simpleName}")
        null
      }
    }
  }

  override fun onCleared() {
    if (interruptedShown) repo.takeInterruptedExport(sessionId)
    titleSave?.cancel()
    if (unsavedTitle != null) writeScope?.let(::storeTitle)
  }

  fun showMessage(res: Int) {
    mutableMessage.value = res
  }

  fun messageShown() {
    mutableMessage.value = null
  }

  /**
   * The title the finished PDF was made with. A screen opened again after the export started has
   * only the session's stored title in its options, so the result's own title is used.
   */
  fun finishedTitle(): String {
    val current = mutableState.value
    return current.shownResult()?.title?.takeIf { it.isNotBlank() } ?: current.title
  }

  private fun finishedPdf(): File? = mutableState.value.shownResult()?.pdf?.takeIf { it.isFile }

  companion object {
    private const val TAG = "ExportViewModel"
    private const val SAMPLE = 3
    private const val KEY_TITLE = "export_title"
    private const val KEY_PRESET = "export_preset"
    private const val KEY_KEEP = "export_keep"
    private const val KEY_LIBRARY = "export_library"
    private const val KEY_TYPE = "export_pdf_type"
    private const val KEY_APPEND = "export_append_originals"

    /** A file name made of [title] without path or reserved characters, ending in `.pdf`. */
    internal fun shareFileName(title: String): String {
      val clean =
        title
          .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), " ")
          .trim()
          .trim('.')
          .take(MAX_NAME)
          .trim()
      return (clean.ifEmpty { "scan" }) + ".pdf"
    }

    private const val MAX_NAME = 80

    /** How long after the last keystroke the typed title is stored on the session. */
    const val TITLE_SAVE_DELAY_MS = 600L

    fun factory(sessionId: String): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as TranslatorApplication
          ExportViewModel(
            sessionId = sessionId,
            repo = app.scanRepository,
            engine = app.scanEngine,
            heavy = app.bookText.heavyWork,
            runner = app.scanExports,
            resolver = app.contentResolver,
            shareDir = File(app.cacheDir, "okumahane-tmp/share"),
            savedState = createSavedStateHandle(),
            packs = app.scanRecognitionPacks,
            writeScope = app.appScope,
            textModeAvailable = { uniffi.bindings.textModeFont() != null },
          )
        }
      }
  }
}
