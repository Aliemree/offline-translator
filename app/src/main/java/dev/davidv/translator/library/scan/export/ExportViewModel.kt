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
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.isNoSpace
import dev.davidv.translator.library.scan.session.scanKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.bindings.QualityPreset
import java.io.File
import java.io.IOException

/**
 * Runs scan exports in the application's scope, one per session, so an export survives its
 * screen: a rotated or reopened export screen reads the same progress from [progress]. The last
 * progress of a session is kept until [clear] or the next [start]. Every export ends with a
 * [ExportProgress.Done] or [ExportProgress.Failed]: an error the exporter did not turn into a
 * failure is published as one here, never passed to the app's crash handler.
 */
class ScanExportRunner(
  private val exporter: ScanExporter,
  private val scope: CoroutineScope,
) {
  private val states = MutableStateFlow<Map<String, ExportProgress>>(emptyMap())
  private val jobs = HashMap<String, Job>()

  /** The latest progress of [sessionId]'s export, null when none ran since the app started. */
  fun progress(sessionId: String): Flow<ExportProgress?> = states.map { it[sessionId] }

  /** The latest progress of [sessionId]'s export now; see [progress]. */
  fun current(sessionId: String): ExportProgress? = states.value[sessionId]

  /** True while an export of [sessionId] runs. */
  fun isRunning(sessionId: String): Boolean = synchronized(jobs) { jobs[sessionId]?.isActive == true }

  /** Starts exporting [sessionId] unless an export of it already runs; returns whether it started. */
  fun start(
    sessionId: String,
    options: ExportOptions,
  ): Boolean =
    synchronized(jobs) {
      if (jobs[sessionId]?.isActive == true) return false
      publish(sessionId, ExportProgress.Page(0, 0, ExportStage.PROCESSING))
      val job =
        scope.launch {
          try {
            exporter.export(sessionId, options).collect { publish(sessionId, it) }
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
        synchronized(jobs) {
          if (jobs[sessionId] === job) jobs.remove(sessionId)
          // An export that ended without a result (an Error) must not leave a progress bar behind.
          if (states.value[sessionId] is ExportProgress.Page) {
            if (cause != null) Log.w(TAG, "Scan export stopped by ${cause.javaClass.simpleName}")
            publish(sessionId, ExportProgress.Failed(ExportFailure.WRITE_FAILED))
          }
        }
      }
      true
    }

  /**
   * Stops the export of [sessionId]; the session returns to a draft. Once the PDF is written and
   * being checked or added to the library ([ExportStage.VERIFYING]) the export is no longer
   * stopped: the book may already be in the library. Returns whether the export was stopped.
   */
  fun cancel(sessionId: String): Boolean =
    synchronized(jobs) {
      val job = jobs[sessionId] ?: return false
      if (!stoppable(states.value[sessionId])) return false
      job.cancel()
      true
    }

  /** Forgets the finished export of [sessionId], so its screen shows the options again. */
  fun clear(sessionId: String) {
    synchronized(jobs) { if (jobs[sessionId]?.isActive != true) states.update { it - sessionId } }
  }

  private fun publish(
    sessionId: String,
    progress: ExportProgress,
  ) {
    // Under the same lock as cancel, so a stop is decided on the stage the screen showed.
    synchronized(jobs) { states.update { it + (sessionId to progress) } }
  }

  companion object {
    private const val TAG = "ScanExportRunner"

    /** Whether an export at [progress] can still be stopped; see [cancel]. */
    fun stoppable(progress: ExportProgress?): Boolean = progress is ExportProgress.Page && progress.stage != ExportStage.VERIFYING
  }
}

/**
 * What the export screen shows. [estimates] holds the PDF size per preset once it is known.
 * [draft] is true while the session is still a draft (a new PDF can be made from it), false once
 * an export finished it into the library or it was deleted.
 */
data class ExportUiState(
  val loaded: Boolean = false,
  val missing: Boolean = false,
  val kind: ScanKind = ScanKind.DOCUMENT,
  val title: String = "",
  val preset: QualityPreset = QualityPreset.BALANCED,
  val keepOriginals: Boolean = false,
  val addToLibrary: Boolean = true,
  val pageCount: Int = 0,
  val estimates: Map<QualityPreset, Long> = emptyMap(),
  val originalsBytes: Long = 0,
  val progress: ExportProgress? = null,
  val draft: Boolean = false,
)

/**
 * The export screen of one scan session. The options live in [savedState], so rotation and
 * process death keep them; the export itself runs in [runner], outside this view model.
 * Size estimates are made from the session's processed pages on the heavy-work queue at
 * prefetch priority, so they never hold up the page on screen.
 *
 * A finished PDF of a draft is shown again when the screen is opened again, unless the pages
 * changed since it was made: then the options are shown, so the next PDF holds the changes.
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
) : ViewModel() {
  private val mutableState = MutableStateFlow(ExportUiState())
  val state: StateFlow<ExportUiState> = mutableState.asStateFlow()

  private val mutableMessage = MutableStateFlow<Int?>(null)

  /** A one-shot message (string resource) for the snackbar; [messageShown] clears it. */
  val message: StateFlow<Int?> = mutableMessage.asStateFlow()

  init {
    viewModelScope.launch {
      // A result made from pages changed since is dropped before the progress is shown, so the
      // screen never offers an outdated PDF.
      dropStaleResult()
      // Progress is followed on its own: the size estimates below wait behind the export's own
      // jobs on the heavy-work queue and must not hold the progress back.
      launch { runner.progress(sessionId).collectLatest { p -> mutableState.update { it.copy(progress = p) } } }
      load()?.let { (session, pages) -> launch { estimate(session, pages.mapNotNull { it.processedName }, pages.size) } }
    }
    viewModelScope.launch {
      repo.observeSession(sessionId).collect { stored -> mutableState.update { it.copy(draft = stored?.state == ScanState.DRAFT.name) } }
    }
  }

  /** Clears a finished export of this draft whose pages have changed since it was written. */
  private suspend fun dropStaleResult() {
    val last = runner.current(sessionId) as? ExportProgress.Done ?: return
    val session = repo.session(sessionId) ?: return
    if (session.state == ScanState.DRAFT.name && last.result.pageStamp != pageStamp(repo.pages(sessionId))) {
      runner.clear(sessionId)
    }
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
    val originals =
      withContext(Dispatchers.IO) {
        pages.sumOf { repo.files.original(session, it.originalName).length() }
      }
    mutableState.update {
      it.copy(
        loaded = true,
        kind = session.scanKind,
        title = savedState[KEY_TITLE] ?: session.title,
        preset = savedState.get<String>(KEY_PRESET)?.let(QualityPreset::valueOf) ?: QualityPreset.valueOf(session.preset),
        keepOriginals = savedState[KEY_KEEP] ?: session.keepOriginals,
        addToLibrary = savedState[KEY_LIBRARY] ?: true,
        pageCount = pages.size,
        originalsBytes = originals,
        draft = session.state == ScanState.DRAFT.name,
      )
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
  }

  fun setPreset(preset: QualityPreset) {
    savedState[KEY_PRESET] = preset.name
    mutableState.update { it.copy(preset = preset) }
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
    runner.start(sessionId, ExportOptions(title, current.preset, current.keepOriginals, current.addToLibrary))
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
    val name = shareFileName(mutableState.value.title)
    return withContext(Dispatchers.IO) {
      try {
        File(ShareDirs.fresh(shareDir), name).also { target -> pdf.copyTo(target, overwrite = true) }
      } catch (e: IOException) {
        Log.w(TAG, "Preparing the PDF to share failed: ${e.javaClass.simpleName}")
        null
      }
    }
  }

  fun showMessage(res: Int) {
    mutableMessage.value = res
  }

  fun messageShown() {
    mutableMessage.value = null
  }

  private fun finishedPdf(): File? = ((mutableState.value.progress as? ExportProgress.Done)?.result?.pdf)?.takeIf { it.isFile }

  companion object {
    private const val TAG = "ExportViewModel"
    private const val SAMPLE = 3
    private const val KEY_TITLE = "export_title"
    private const val KEY_PRESET = "export_preset"
    private const val KEY_KEEP = "export_keep"
    private const val KEY_LIBRARY = "export_library"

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
          )
        }
      }
  }
}
