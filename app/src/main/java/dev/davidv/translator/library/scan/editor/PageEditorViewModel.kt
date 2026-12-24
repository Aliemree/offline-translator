package dev.davidv.translator.library.scan.editor

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.capture.CaptureMessage
import dev.davidv.translator.library.scan.capture.storageAction
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.session.FilterJson
import dev.davidv.translator.library.scan.session.QUAD_SOURCE_USER
import dev.davidv.translator.library.scan.session.QuadJson
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.colorModeOr
import dev.davidv.translator.library.scan.session.processRequest
import dev.davidv.translator.library.scan.session.scanDefaults
import dev.davidv.translator.library.scan.session.scanKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import uniffi.bindings.CancelToken
import uniffi.bindings.ColorMode
import uniffi.bindings.FilterParams
import uniffi.bindings.QuadSource
import uniffi.bindings.ScanException
import uniffi.translator_align.DocumentQuad
import java.io.File

/**
 * One page as the editor shows it. [index] is its place among the shown pages (from 0).
 * [thumbnail] is the processed page once it exists, else the original photo. [processing] is true
 * while the page waits for its outline or its processed image; [failed] when processing the
 * current settings failed (the page and its original stay). [needsCheck] marks an outline the
 * detector could not find, which the user should set with Crop.
 */
data class EditorPage(
  val id: String,
  val index: Int,
  val thumbnail: File?,
  val processing: Boolean,
  val mode: ColorMode,
  val rotation: Int,
  val failed: Boolean,
  val needsCheck: Boolean = false,
  val filters: FilterParams = FilterJson.DEFAULT,
  val original: File? = null,
  val quad: DocumentQuad? = null,
)

/**
 * Drives the page editor of scan session [sessionId]: order, rotation, outline, colour mode and
 * adjustments of each page, and deleting pages with an undo window.
 *
 * Every change of a page's settings raises its `processedVersion`, and the editor then makes the
 * processed page again from the original with [engine] on the heavy-work queue at
 * [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE], one page at a time. A run for settings that changed
 * meanwhile is cancelled (its queue place, and its native call through the cancel token), so
 * quick changes complete only the last one; [ScanRepository.setProcessed] also refuses a late
 * result.
 *
 * A deleted page is hidden at once and its row and files are deleted only when [undoWindowMs]
 * passes without [undoDelete]; one delete waits at a time, so a second delete commits the first.
 * When the editor is cleared while a delete waits, that delete is committed then. Pending deletes
 * and their commits run in [scope], which must outlive the editor (the app's process scope), so a
 * delete is never lost to a closed screen; all other work stops with the editor.
 */
class PageEditorViewModel(
  private val sessionId: String,
  private val repo: ScanRepository,
  private val engine: ScanEngine,
  private val heavy: HeavyWorkQueue,
  private val scope: CoroutineScope,
  private val undoWindowMs: Long = 5_000,
) : ViewModel() {
  private val job = SupervisorJob(scope.coroutineContext[Job])
  private val work = scope + job

  private val mutablePages = MutableStateFlow<List<EditorPage>>(emptyList())
  val pages: StateFlow<List<EditorPage>> = mutablePages.asStateFlow()

  private val mutablePendingDelete = MutableStateFlow<String?>(null)

  /** The page whose delete can still be undone, or null. */
  val pendingDelete: StateFlow<String?> = mutablePendingDelete.asStateFlow()

  private val mutableMessage = MutableStateFlow<CaptureMessage?>(null)

  /** A storage failure to tell the user once, then [messageShown]. */
  val message: StateFlow<CaptureMessage?> = mutableMessage.asStateFlow()

  private val mutableLoaded = MutableStateFlow(false)

  /** True once the session's pages have been read. */
  val loaded: StateFlow<Boolean> = mutableLoaded.asStateFlow()

  private val recaptures = Channel<String>(Channel.BUFFERED)

  /** Pages to take again with the camera; the screen opens the scanner in replace mode for each. */
  val recaptureRequests: Flow<String> = recaptures.receiveAsFlow()

  /** A processing run of one page for one settings version. */
  private class Run(
    val version: Int,
    val token: CancelToken,
  ) {
    var job: Job? = null
  }

  private class PendingDelete(
    val pageId: String,
    val timer: Job,
  )

  private val lock = Any()
  private var session: ScanSessionEntity? = null
  private var rows: List<ScanPageEntity> = emptyList()
  private val hidden = HashSet<String>()
  private val runs = HashMap<String, Run>()

  /** Settings version whose processing failed, by page. */
  private val failed = HashMap<String, Int>()
  private var pending: PendingDelete? = null

  init {
    work.launch {
      val found = guarded { repo.session(sessionId) } ?: return@launch
      synchronized(lock) { session = found }
      guarded { repo.observePages(sessionId).collect(::applyRows) }
    }
  }

  /** Moves page [pageId] to place [toIndex] among the shown pages and stores the new order. */
  fun move(
    pageId: String,
    toIndex: Int,
  ) {
    val order =
      synchronized(lock) {
        val all = rows.map { it.id }
        if (pageId !in all) return
        val shown = all.filter { it !in hidden }.toMutableList()
        if (!shown.remove(pageId)) return
        shown.add(toIndex.coerceIn(0, shown.size), pageId)
        // Hidden pages keep their slots; shown pages fill the others in their new order.
        val iterator = shown.iterator()
        val order = all.map { if (it in hidden) it else iterator.next() }
        if (order == all) return
        rows = order.mapIndexed { index, id -> rows.first { it.id == id }.copy(position = index) }
        order
      }
    publish()
    work.launch { guarded { repo.reorder(sessionId, order) } }
  }

  fun moveToFront(pageId: String) = move(pageId, 0)

  fun moveToEnd(pageId: String) = move(pageId, Int.MAX_VALUE)

  /** Turns the page a quarter clockwise. */
  fun rotate(pageId: String) = edit(pageId) { it.copy(rotation = (it.rotation + 1).mod(4)) }

  /** Keeps [quad] (pixels of the upright original) as the page's outline, set by the user. */
  fun setQuad(
    pageId: String,
    quad: DocumentQuad,
  ) = edit(pageId) { it.copy(quadJson = QuadJson.encode(quad), quadSource = QUAD_SOURCE_USER) }

  fun setMode(
    pageId: String,
    mode: ColorMode,
  ) = edit(pageId) { if (it.colorMode == mode.name) null else it.copy(colorMode = mode.name) }

  fun setFilters(
    pageId: String,
    params: FilterParams,
  ) = edit(pageId) { page ->
    val encoded = FilterJson.encode(params)
    if (FilterJson.decode(page.filterJson) == params) null else page.copy(filterJson = encoded)
  }

  /** Processes a page whose processing failed again with its current settings. */
  fun retry(pageId: String) {
    synchronized(lock) { failed.remove(pageId) }
    schedule()
    publish()
  }

  /**
   * Hides page [pageId] and deletes it for good once the undo window passes. A delete still
   * waiting for its window is committed now.
   */
  fun delete(pageId: String) {
    val previous =
      synchronized(lock) {
        if (rows.none { it.id == pageId } || pageId in hidden) return
        val previous = pending
        hidden += pageId
        cancelRun(pageId)
        val timer =
          work.launch {
            delay(undoWindowMs)
            commitDelete(pageId)
          }
        pending = PendingDelete(pageId, timer)
        previous
      }
    previous?.let {
      it.timer.cancel()
      commitDelete(it.pageId)
    }
    mutablePendingDelete.value = pageId
    publish()
  }

  /** Brings back the page whose delete is still waiting. */
  fun undoDelete() {
    val undone =
      synchronized(lock) {
        val current = pending ?: return
        pending = null
        current.timer.cancel()
        hidden -= current.pageId
        current
      }
    if (mutablePendingDelete.value == undone.pageId) mutablePendingDelete.value = null
    schedule()
    publish()
  }

  /** Asks the screen to open the scanner to take page [pageId] again in place. */
  fun recapture(pageId: String) {
    if (synchronized(lock) { rows.none { it.id == pageId } || pageId in hidden }) return
    recaptures.trySend(pageId)
  }

  fun messageShown() {
    mutableMessage.value = null
  }

  override fun onCleared() {
    val waiting =
      synchronized(lock) {
        runs.values.forEach { it.token.cancel() }
        runs.clear()
        pending.also { pending = null }
      }
    job.cancel()
    waiting?.let {
      it.timer.cancel()
      commitDelete(it.pageId)
    }
  }

  // ---- internals ---------------------------------------------------------------------------

  /**
   * Changes page [pageId] by [change] (null leaves it as it is) and marks it for processing again:
   * a new settings version and no processed image.
   */
  private fun edit(
    pageId: String,
    change: (ScanPageEntity) -> ScanPageEntity?,
  ) {
    work.launch {
      val updated =
        guarded {
          repo.updatePage(pageId) { page ->
            change(page)?.copy(processedName = null, processedVersion = page.processedVersion + 1)
          }
        } ?: return@launch
      applyRow(updated)
    }
  }

  /** Commits the delete of [pageId] in [scope], so it completes after the editor is gone. */
  private fun commitDelete(pageId: String) {
    scope.launch {
      storageAction { repo.deletePage(pageId) }?.let { mutableMessage.value = it }
      synchronized(lock) {
        hidden -= pageId
        rows = rows.filter { it.id != pageId }
        if (pending?.pageId == pageId) pending = null
      }
      if (mutablePendingDelete.value == pageId) mutablePendingDelete.value = null
      publish()
    }
  }

  private fun applyRows(stored: List<ScanPageEntity>) {
    synchronized(lock) { rows = stored.sortedBy { it.position } }
    mutableLoaded.value = true
    schedule()
    publish()
  }

  private fun applyRow(updated: ScanPageEntity) {
    synchronized(lock) {
      rows = rows.map { if (it.id == updated.id) updated else it }
    }
    schedule()
    publish()
  }

  /**
   * Starts processing for every shown page that has an outline but no processed image for its
   * current settings, and cancels runs for settings that are out of date or pages that are gone.
   */
  private fun schedule() {
    val start = ArrayList<Pair<ScanPageEntity, Run>>()
    synchronized(lock) {
      if (session == null) return
      val byId = rows.associateBy { it.id }
      runs.keys.toList().forEach { id ->
        val row = byId[id]
        if (row == null || id in hidden || runs[id]?.version != row.processedVersion) cancelRun(id)
      }
      rows.forEach { row ->
        val wanted = row.id !in hidden && row.quadJson != null && row.processedName == null && failed[row.id] != row.processedVersion
        if (wanted && row.id !in runs) {
          val run = Run(row.processedVersion, engine.newCancelToken())
          runs[row.id] = run
          start += row to run
        }
      }
    }
    start.forEach { (row, run) -> launchRun(row, run) }
  }

  private fun launchRun(
    row: ScanPageEntity,
    run: Run,
  ) {
    val launched =
      work.launch {
        try {
          val current = synchronized(lock) { session } ?: return@launch
          // A stored outline that cannot be read is reported like a failed run; Crop replaces it.
          val (request, name) = processRequest(repo.files, current, row) ?: throw ScanException.InvalidInput("unreadable outline")
          heavy.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) {
            if (run.token.isCancelled()) throw ScanException.Cancelled()
            engine.processPage(request, run.token)
          }
          guarded { repo.setProcessed(row, name) }
        } catch (e: CancellationException) {
          throw e
        } catch (_: ScanException.Cancelled) {
          // Superseded by newer settings; the newer run produces the page.
        } catch (e: Exception) {
          Log.w(TAG, "Page processing failed: ${e.javaClass.simpleName}")
          synchronized(lock) { failed[row.id] = row.processedVersion }
        } finally {
          synchronized(lock) { if (runs[row.id] === run) runs.remove(row.id) }
          publish()
        }
      }
    synchronized(lock) { run.job = launched }
  }

  /** Cancels the run of [pageId]; the caller holds [lock]. */
  private fun cancelRun(pageId: String) {
    val run = runs.remove(pageId) ?: return
    run.token.cancel()
    run.job?.cancel()
  }

  private fun publish() {
    val shown =
      synchronized(lock) {
        val current = session ?: return
        val fallbackMode = scanDefaults(current.scanKind).colorMode
        rows.filter { it.id !in hidden }.mapIndexed { index, row ->
          val original = repo.files.original(current, row.originalName)
          val processed = row.processedName?.let { repo.files.processed(current.id, it) }
          val hasFailed = failed[row.id] == row.processedVersion
          EditorPage(
            id = row.id,
            index = index,
            thumbnail = processed ?: original,
            processing = processed == null && !hasFailed,
            mode = row.colorModeOr(fallbackMode),
            rotation = row.rotation.mod(4),
            failed = hasFailed,
            needsCheck = row.quadSource == QuadSource.FALLBACK.name,
            filters = FilterJson.decode(row.filterJson),
            original = original,
            quad = row.quadJson?.let(QuadJson::decode),
          )
        }
      }
    mutablePages.value = shown
  }

  /** Runs a storage [block]; a failure becomes [message] instead of ending the app. */
  private suspend fun <T> guarded(block: suspend () -> T): T? {
    var result: T? = null
    storageAction { result = block() }?.let { mutableMessage.value = it }
    return result
  }

  companion object {
    private const val TAG = "PageEditor"

    private const val UNDO_WINDOW_MS = 5_000

    /**
     * Five seconds, or longer when the user asked the system for more time to act on messages
     * (Accessibility, "Time to take action"), so the undo bar stays as long as other controls.
     */
    private fun undoWindow(context: Context): Long {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return UNDO_WINDOW_MS.toLong()
      val manager = context.getSystemService(AccessibilityManager::class.java) ?: return UNDO_WINDOW_MS.toLong()
      val flags = AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS
      return manager.getRecommendedTimeoutMillis(UNDO_WINDOW_MS, flags).toLong().coerceAtLeast(UNDO_WINDOW_MS.toLong())
    }

    fun factory(sessionId: String): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = this[APPLICATION_KEY] as TranslatorApplication
          PageEditorViewModel(
            sessionId = sessionId,
            repo = app.scanRepository,
            engine = app.scanEngine,
            heavy = app.bookText.heavyWork,
            // Pending deletes must finish after the screen is gone, so they use the process scope.
            scope = ProcessLifecycleOwner.get().lifecycleScope,
            undoWindowMs = undoWindow(app),
          )
        }
      }
  }
}
