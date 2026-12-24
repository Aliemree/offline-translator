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
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.bindings.QualityPreset
import java.io.File
import java.io.IOException

/**
 * Runs scan exports in the application's scope, one per session, so an export survives its
 * screen: a rotated or reopened export screen reads the same progress from [progress]. The last
 * progress of a session is kept until [clear] or the next [start].
 */
class ScanExportRunner(
  private val exporter: ScanExporter,
  private val scope: CoroutineScope,
) {
  private val states = MutableStateFlow<Map<String, ExportProgress>>(emptyMap())
  private val jobs = HashMap<String, Job>()

  /** The latest progress of [sessionId]'s export, null when none ran since the app started. */
  fun progress(sessionId: String): Flow<ExportProgress?> = states.map { it[sessionId] }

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
            publish(sessionId, ExportProgress.Failed(ExportFailure.CANCELLED))
            throw e
          }
        }
      jobs[sessionId] = job
      job.invokeOnCompletion { synchronized(jobs) { if (jobs[sessionId] === job) jobs.remove(sessionId) } }
      true
    }

  /** Stops the export of [sessionId]; the session returns to a draft. */
  fun cancel(sessionId: String) {
    synchronized(jobs) { jobs[sessionId] }?.cancel()
  }

  /** Forgets the finished export of [sessionId], so its screen shows the options again. */
  fun clear(sessionId: String) {
    if (!isRunning(sessionId)) states.update { it - sessionId }
  }

  private fun publish(
    sessionId: String,
    progress: ExportProgress,
  ) {
    states.update { it + (sessionId to progress) }
  }
}

/** What the export screen shows. [estimates] holds the PDF size per preset once it is known. */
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
)

/**
 * The export screen of one scan session. The options live in [savedState], so rotation and
 * process death keep them; the export itself runs in [runner], outside this view model.
 * Size estimates are made from the session's processed pages on the heavy-work queue at
 * prefetch priority, so they never hold up the page on screen.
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
    viewModelScope.launch { load() }
    viewModelScope.launch { runner.progress(sessionId).collectLatest { p -> mutableState.update { it.copy(progress = p) } } }
  }

  private suspend fun load() {
    val session = repo.session(sessionId)
    if (session == null) {
      mutableState.update { it.copy(loaded = true, missing = true) }
      return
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
      )
    }
    estimate(session.id, pages.mapNotNull { it.processedName }, pages.size)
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

  fun cancel() = runner.cancel(sessionId)

  /** Back to the options after a finished or failed export. */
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
   * A copy of the finished PDF named after its title in the share directory, for a share intent;
   * null when there is none or it cannot be written. Earlier shared copies are removed first.
   */
  suspend fun shareCopy(): File? {
    val pdf = finishedPdf() ?: return null
    val name = shareFileName(mutableState.value.title)
    return withContext(Dispatchers.IO) {
      try {
        shareDir.listFiles().orEmpty().forEach { it.delete() }
        if (!shareDir.isDirectory && !shareDir.mkdirs()) throw IOException("cannot create share directory")
        File(shareDir, name).also { target -> pdf.copyTo(target, overwrite = true) }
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
