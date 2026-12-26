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
import dev.davidv.translator.library.scan.DetectorPolicy
import dev.davidv.translator.library.scan.capture.CaptureMessage
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.capture.storageAction
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.FilterJson
import dev.davidv.translator.library.scan.session.OutlineResult
import dev.davidv.translator.library.scan.session.PageOutlines
import dev.davidv.translator.library.scan.session.QUAD_SOURCE_USER
import dev.davidv.translator.library.scan.session.QuadJson
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.colorModeOr
import dev.davidv.translator.library.scan.session.isNoSpace
import dev.davidv.translator.library.scan.session.outlineNeedsCheck
import dev.davidv.translator.library.scan.session.processRequest
import dev.davidv.translator.library.scan.session.scanDefaults
import dev.davidv.translator.library.scan.session.scanKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import uniffi.bindings.CancelToken
import uniffi.bindings.ColorMode
import uniffi.bindings.FilterParams
import uniffi.bindings.ScanException
import uniffi.translator_align.DocumentQuad
import java.io.File

/**
 * One page as the editor shows it. [index] is its place among the shown pages (from 0).
 * [thumbnail] is the processed page once it exists, else the original photo. [processing] is true
 * while the page waits for its outline or its processed image, [findingOutline] while it waits
 * for its outline; [failed] when processing the current settings failed (the page and its
 * original stay). [needsCheck] marks an outline the user has not seen that may be wrong (the
 * detector's fallback, or a Weak or Bad grade), which the user should check with Crop. [spread]
 * marks an outline shaped like two facing pages ([PageSpread]), which the editor offers to split.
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
  val findingOutline: Boolean = false,
  val spread: Boolean = false,
)

/**
 * Whether the editor may change the session's pages: [EDITABLE] for a draft; [EXPORTING] while a
 * PDF is made from them, when every change waits for the export to end; [CLOSED] once the session
 * is finished into the library or deleted, when the editor has nothing left to show.
 */
enum class EditorLock { EDITABLE, EXPORTING, CLOSED }

/**
 * Drives the page editor of scan session [sessionId]: order, rotation, outline, colour mode and
 * adjustments of each page, and deleting pages with an undo window.
 *
 * Every change of a page's settings raises its `processedVersion`, and the editor then makes the
 * processed page again from the original with [engine] on the heavy-work queue, one page at a
 * time. The pages waiting when the editor opens are queued at [HeavyWorkQueue.PRIORITY_PREFETCH];
 * a page the user changes is queued, or moved ahead, at [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE], so
 * the user's change is never stuck behind the rest of a long session. A run for settings that changed
 * meanwhile is cancelled (its queue place, and its native call through the cancel token), so
 * quick changes complete only the last one; [ScanRepository.setProcessed] also refuses a late
 * result.
 *
 * A page without an outline (the scanner was closed before its detection finished) gets one
 * here, through [PageOutlines] with the learned detector when [useModel] says so.
 *
 * A deleted page is hidden at once and marked in its row, and its row and files are deleted only
 * when [undoWindowMs] passes after the last delete without [undoDelete]. Deletes made within the
 * window wait together and [undoDelete] brings all of them back. When the editor is cleared while
 * deletes wait, they are committed then; a page still marked when the process ends is deleted at
 * the next start ([ScanRepository.repairAtStartup]) or when an editor opens the session. Pending deletes and their commits run in
 * [scope], which must outlive the editor (the app's process scope), so a delete is never lost to
 * a closed screen; all other work stops with the editor.
 *
 * While the session is exported ([editLock] is [EditorLock.EXPORTING]) the user's changes are ignored
 * here and refused by [ScanRepository], so the PDF holds the pages as they were when it started.
 */
class PageEditorViewModel(
  private val sessionId: String,
  private val repo: ScanRepository,
  private val engine: ScanEngine,
  private val heavy: HeavyWorkQueue,
  private val scope: CoroutineScope,
  private val undoWindowMs: Long = UNDO_WINDOW_MS.toLong(),
  useModel: () -> Boolean = { false },
) : ViewModel() {
  private val job = SupervisorJob(scope.coroutineContext[Job])
  private val work = scope + job

  private val mutablePages = MutableStateFlow<List<EditorPage>>(emptyList())
  val pages: StateFlow<List<EditorPage>> = mutablePages.asStateFlow()

  private val mutablePendingDeletes = MutableStateFlow<List<String>>(emptyList())

  /** The pages whose delete can still be undone, in the order they were deleted. */
  val pendingDeletes: StateFlow<List<String>> = mutablePendingDeletes.asStateFlow()

  private val mutableMessage = MutableStateFlow<CaptureMessage?>(null)

  /** A storage failure to tell the user once, then [messageShown]. */
  val message: StateFlow<CaptureMessage?> = mutableMessage.asStateFlow()

  private val mutableLoaded = MutableStateFlow(false)

  /** True once the session's pages have been read. */
  val loaded: StateFlow<Boolean> = mutableLoaded.asStateFlow()

  private val mutableEditLock = MutableStateFlow(EditorLock.EDITABLE)

  /** Whether the pages can be changed now; see [EditorLock]. */
  val editLock: StateFlow<EditorLock> = mutableEditLock.asStateFlow()

  private val recaptures = Channel<String>(Channel.BUFFERED)

  /** Pages to take again with the camera; the screen opens the scanner in replace mode for each. */
  val recaptureRequests: Flow<String> = recaptures.receiveAsFlow()

  /** A processing run of one page for one settings version. */
  private class Run(
    val version: Int,
    val token: CancelToken,
    val priority: WorkPriority,
  ) {
    var job: Job? = null
  }

  /** Deletes waiting together for the end of the undo window. */
  private class PendingDeletes(
    var pageIds: List<String>,
    val timer: Job,
  )

  private val lock = Any()
  private var session: ScanSessionEntity? = null
  private var rows: List<ScanPageEntity> = emptyList()
  private val hidden = HashSet<String>()
  private val runs = HashMap<String, Run>()
  private val outlines = PageOutlines(repo, engine, heavy, useModel)

  /** Photos whose outline is being found, as page id and original name. */
  private val detecting = HashSet<String>()

  /** Queue priority of each outline search, by page. */
  private val detectPriorities = HashMap<String, WorkPriority>()

  /** Pages the user changed in this editor; their work goes ahead of the other pages'. */
  private val urgent = HashSet<String>()

  /** Settings version whose processing failed, by page. */
  private val failed = HashMap<String, Int>()
  private var pending: PendingDeletes? = null

  /**
   * Delete marks to store, in the order they were made, so an undo right after a delete is never
   * overtaken by the delete's mark. Written in [scope], so marks still queued when the editor is
   * cleared are stored too.
   */
  private val deleteMarks = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)

  init {
    scope.launch {
      for ((pageId, marked) in deleteMarks) {
        var stored = true
        storageAction { stored = repo.markPendingDelete(pageId, marked) }?.let { mutableMessage.value = it }
        if (!stored) {
          if (marked) {
            showAgain(pageId)
          } else {
            // The export started before the undo was stored and has left the page out: the page
            // stays deleted, and the user is told why.
            hide(pageId)
            mutableMessage.value = CaptureMessage.PAGES_LOCKED
          }
        }
      }
    }
    work.launch {
      guarded {
        repo.observeSession(sessionId).collect { stored ->
          mutableEditLock.value =
            when (stored?.state) {
              ScanState.DRAFT.name -> EditorLock.EDITABLE
              ScanState.EXPORTING.name -> EditorLock.EXPORTING
              else -> EditorLock.CLOSED
            }
        }
      }
    }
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
    if (!editable()) return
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
    // A page whose delete finishes before this write is left out of the stored order.
    work.launch {
      val stored = guarded { repo.reorder(sessionId, order, skipDeleted = true) }
      if (stored == false) {
        // The export started first and keeps the stored order: the editor shows that order again.
        guarded { repo.pages(sessionId) }?.let(::applyRows)
        mutableMessage.value = CaptureMessage.PAGES_LOCKED
      }
    }
  }

  fun moveToFront(pageId: String) = move(pageId, 0)

  fun moveToEnd(pageId: String) = move(pageId, Int.MAX_VALUE)

  /** Turns the page a quarter clockwise. */
  fun rotate(pageId: String) = edit(pageId) { it.copy(rotation = (it.rotation + 1).mod(4)) }

  /**
   * Keeps [quad] (pixels of the upright original) as the page's outline, set by the user. The
   * stored outline unchanged is only marked as confirmed, so the page is not processed again.
   */
  fun setQuad(
    pageId: String,
    quad: DocumentQuad,
  ) {
    if (!editable()) return
    hurry(pageId)
    work.launch {
      val updated =
        guarded {
          repo.editPage(pageId) { page ->
            when {
              page.quadJson?.let(QuadJson::decode) != quad ->
                page.copy(
                  quadJson = QuadJson.encode(quad),
                  quadSource = QUAD_SOURCE_USER,
                  processedName = null,
                  processedVersion = page.processedVersion + 1,
                )
              page.quadSource != QUAD_SOURCE_USER -> page.copy(quadSource = QUAD_SOURCE_USER)
              else -> null
            }
          }
        } ?: return@launch refusedIfExported()
      applyRow(updated)
    }
  }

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
    hurry(pageId)
    synchronized(lock) { failed.remove(pageId) }
    schedule()
    publish()
  }

  /**
   * Hides page [pageId] and deletes it for good once the undo window passes after the last
   * delete. Deletes still waiting join this one, so one undo brings all of them back.
   */
  fun delete(pageId: String) {
    if (!editable()) return
    if (!hide(pageId)) return
    deleteMarks.trySend(pageId to true)
  }

  /**
   * Hides page [pageId] and adds it to the deletes waiting for the undo window, which starts again.
   * Returns false when the page is not shown. The page's delete mark is stored by the caller.
   */
  private fun hide(pageId: String): Boolean {
    val ids =
      synchronized(lock) {
        if (rows.none { it.id == pageId } || pageId in hidden) return false
        hidden += pageId
        cancelRun(pageId)
        pending?.timer?.cancel()
        val ids = pending?.pageIds.orEmpty() + pageId
        lateinit var batch: PendingDeletes
        val timer =
          work.launch {
            delay(undoWindowMs)
            // Taken under the lock, so an undo that comes later finds nothing to bring back.
            val due = synchronized(lock) { if (pending === batch) pending.also { pending = null } else null } ?: return@launch
            // The window is over: the undo bar closes now, not page by page as the commits finish.
            mutablePendingDeletes.compareAndSet(due.pageIds, emptyList())
            due.pageIds.forEach(::commitDelete)
          }
        batch = PendingDeletes(ids, timer)
        pending = batch
        ids
      }
    mutablePendingDeletes.value = ids
    publish()
    return true
  }

  /**
   * Brings back every page whose delete is still waiting. While the session is exported the
   * export has already left those pages out, so they stay deleted and the user is told so.
   */
  fun undoDelete() {
    if (!editable()) {
      mutableMessage.value = CaptureMessage.PAGES_LOCKED
      return
    }
    val undone =
      synchronized(lock) {
        val current = pending ?: return
        pending = null
        current.timer.cancel()
        hidden -= current.pageIds.toSet()
        current
      }
    mutablePendingDeletes.value = emptyList()
    undone.pageIds.forEach { deleteMarks.trySend(it to false) }
    schedule()
    publish()
  }

  /**
   * Splits page [pageId], two facing pages in one photo, into its left and right page at the
   * middle of its outline as shown; the right page follows it. Storage that is full or a session
   * that is full is reported in [message] and changes nothing.
   */
  fun split(pageId: String) {
    if (!editable()) return
    val row = synchronized(lock) { rows.firstOrNull { it.id == pageId && it.id !in hidden } } ?: return
    val quad = row.quadJson?.let(QuadJson::decode) ?: return
    val (first, second) = PageSpread.split(quad, row.rotation)
    hurry(pageId)
    work.launch {
      when (guarded { repo.splitPage(pageId, first, second) }) {
        // The stored pages reach the grid through the page list the editor follows.
        is AddPageResult.Added -> Unit
        AddPageResult.NoSpace -> mutableMessage.value = CaptureMessage.NO_SPACE
        null -> refusedIfExported()
        else -> mutableMessage.value = CaptureMessage.WRITE_FAILED
      }
    }
  }

  /** Asks the screen to open the scanner to take page [pageId] again in place. */
  fun recapture(pageId: String) {
    if (!editable()) return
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
    deleteMarks.close()
    waiting?.let {
      it.timer.cancel()
      it.pageIds.forEach(::commitDelete)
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
    if (!editable()) return
    hurry(pageId)
    work.launch {
      val updated =
        guarded {
          repo.editPage(pageId) { page ->
            change(page)?.copy(processedName = null, processedVersion = page.processedVersion + 1)
          }
        } ?: return@launch refusedIfExported()
      applyRow(updated)
    }
  }

  /**
   * Marks [pageId] as changed by the user: its outline search and processing run, waiting or
   * started later, go ahead of the pages queued when the editor opened.
   */
  private fun hurry(pageId: String) {
    synchronized(lock) {
      urgent += pageId
      detectPriorities[pageId]?.boost(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
      runs[pageId]?.priority?.boost(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
    }
  }

  private fun priorityOf(pageId: String): WorkPriority =
    WorkPriority(if (pageId in urgent) HeavyWorkQueue.PRIORITY_VISIBLE_PAGE else HeavyWorkQueue.PRIORITY_PREFETCH)

  /** Commits the delete of [pageId] in [scope], so it completes after the editor is gone. */
  private fun commitDelete(pageId: String) {
    scope.launch {
      var deleted = false
      val failure = storageAction { deleted = repo.deletePage(pageId) }
      failure?.let { mutableMessage.value = it }
      synchronized(lock) {
        // The page stays hidden until the stored pages no longer list it (see applyRows), so a
        // list read just before the delete cannot show it again; a failed or refused delete (the
        // session is being exported) shows it now.
        if (!deleted) hidden -= pageId else rows = rows.filter { it.id != pageId }
      }
      mutablePendingDeletes.update { ids -> ids - pageId }
      publish()
    }
  }

  /** Whether the user may change pages now; changes made while it is false are dropped. */
  private fun editable(): Boolean = mutableEditLock.value == EditorLock.EDITABLE

  /** Tells the user a change was not made when the repository refused it because of an export. */
  private suspend fun refusedIfExported() {
    if (guarded { repo.session(sessionId) }?.state == ScanState.EXPORTING.name) {
      mutableMessage.value = CaptureMessage.PAGES_LOCKED
    }
  }

  /** Shows page [pageId] again after its delete mark was refused. */
  private fun showAgain(pageId: String) {
    synchronized(lock) {
      hidden -= pageId
      pending?.let { batch -> batch.pageIds -= pageId }
    }
    mutablePendingDeletes.update { ids -> ids - pageId }
    publish()
  }

  private fun applyRows(stored: List<ScanPageEntity>) {
    val leftover =
      synchronized(lock) {
        rows = stored.sortedBy { it.position }
        // A hidden page that is no longer stored has been deleted for good.
        val ids = stored.mapTo(HashSet()) { it.id }
        hidden.retainAll(ids)
        // Pages still marked when the editor opens were deleted by the user in an editor whose
        // process ended before the undo window did; their delete is finished now.
        if (mutableLoaded.value) emptyList() else stored.filter { it.pendingDeleteAt != null }.map { it.id }.also { hidden += it }
      }
    leftover.forEach(::commitDelete)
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
    val find = ArrayList<ScanPageEntity>()
    synchronized(lock) {
      if (session == null) return
      val byId = rows.associateBy { it.id }
      runs.keys.toList().forEach { id ->
        val row = byId[id]
        if (row == null || id in hidden || runs[id]?.version != row.processedVersion) cancelRun(id)
      }
      rows.forEach { row ->
        val open = row.id !in hidden && failed[row.id] != row.processedVersion
        if (open && row.quadSource == null && detecting.add(detectKey(row))) {
          detectPriorities[row.id] = priorityOf(row.id)
          find += row
        }
        val wanted = open && row.quadJson != null && row.processedName == null
        if (wanted && row.id !in runs) {
          val run = Run(row.processedVersion, engine.newCancelToken(), priorityOf(row.id))
          runs[row.id] = run
          start += row to run
        }
      }
    }
    start.forEach { (row, run) -> launchRun(row, run) }
    find.forEach(::launchFind)
  }

  private fun detectKey(row: ScanPageEntity): String = row.id + "/" + row.originalName

  /**
   * Finds and stores the outline of [row], which has none; the stored row then starts processing.
   * A photo that cannot be read, or an outline that cannot be stored, marks the page failed, so
   * "Retry" tries again.
   */
  private fun launchFind(row: ScanPageEntity) {
    val priority = synchronized(lock) { detectPriorities[row.id] } ?: priorityOf(row.id)
    work.launch {
      try {
        when (val result = guarded { outlines.findAndStore(row, priority) }) {
          is OutlineResult.Stored -> applyRow(result.page)
          OutlineResult.Unreadable, null -> synchronized(lock) { failed[row.id] = row.processedVersion }
          OutlineResult.Skipped -> Unit
        }
      } finally {
        synchronized(lock) {
          detecting.remove(detectKey(row))
          if (detectPriorities[row.id] === priority) detectPriorities.remove(row.id)
        }
        publish()
      }
    }
  }

  private fun launchRun(
    row: ScanPageEntity,
    run: Run,
  ) {
    val launched =
      work.launch {
        try {
          // Repair at start deletes partial files and files no row names yet, as this run's are.
          repo.awaitStartupRepair()
          val current = synchronized(lock) { session } ?: return@launch
          // A stored outline that cannot be read is reported like a failed run; Crop replaces it.
          val (request, name) = processRequest(repo.files, current, row) ?: throw ScanException.InvalidInput("unreadable outline")
          // The scanner may have made this page while the run waited; its stored row then arrives.
          // The result is stored inside the turn, so a run queued after this one sees it.
          heavy.run(run.priority) {
            if (run.token.isCancelled()) throw ScanException.Cancelled()
            if (repo.needsProcessing(row)) {
              engine.processPage(request, run.token)
              guarded { repo.setProcessed(row, name) }
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (_: ScanException.Cancelled) {
          // Superseded by newer settings; the newer run produces the page.
        } catch (e: Exception) {
          Log.w(TAG, "Page processing failed: ${e.javaClass.simpleName}")
          synchronized(lock) { failed[row.id] = row.processedVersion }
          // Full storage is told as such, since trying again cannot help until space is freed.
          if (e.isNoSpace() || !repo.hasSpaceFor(0)) mutableMessage.value = CaptureMessage.NO_SPACE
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
            findingOutline = row.quadSource == null && !hasFailed,
            mode = row.colorModeOr(fallbackMode),
            rotation = row.rotation.mod(4),
            failed = hasFailed,
            needsCheck = row.outlineNeedsCheck(),
            filters = FilterJson.decode(row.filterJson),
            original = original,
            quad = row.quadJson?.let(QuadJson::decode),
            spread = row.quadJson?.let(QuadJson::decode)?.let { PageSpread.looksLikeSpread(it, row.rotation) } == true,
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

    /**
     * How long a deleted page can be brought back. Ten seconds leave a slow reader time to find
     * and press "Undo" on the bar; a delete is not confirmed first, so the undo is its safety.
     */
    internal const val UNDO_WINDOW_MS = 10_000

    /**
     * [UNDO_WINDOW_MS], or longer when the user asked the system for more time to act on messages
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
            useModel = {
              val policy = DetectorPolicy.PRODUCTION
              // The pack check reads the catalog, so it is skipped while the model may not run at all.
              policy.weightsLicenseVerified &&
                policy.useModel(app.catalogRepository.catalog.value?.supportInstalledByKind(ScanCaptureViewModel.DOC_DETECT_KIND) == true)
            },
          )
        }
      }
  }
}
