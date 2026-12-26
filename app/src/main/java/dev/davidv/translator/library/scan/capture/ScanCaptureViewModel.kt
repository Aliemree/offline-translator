package dev.davidv.translator.library.scan.capture

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.DetectorPolicy
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ImportPickedResult
import dev.davidv.translator.library.scan.session.OutlineResult
import dev.davidv.translator.library.scan.session.PageOutlines
import dev.davidv.translator.library.scan.session.PickedImage
import dev.davidv.translator.library.scan.session.QUAD_SOURCE_USER
import dev.davidv.translator.library.scan.session.QuadJson
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.isNoSpace
import dev.davidv.translator.library.scan.session.outlineNeedsCheck
import dev.davidv.translator.library.scan.session.processRequest
import dev.davidv.translator.library.scan.session.scanKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.bindings.CancelToken
import uniffi.bindings.QuadSource
import uniffi.bindings.ScanException
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the capture screen tells the user once; [CaptureUiState.messageCount] carries its number.
 * For [PICK_REJECTED] the count is the unreadable images and [CaptureUiState.messageExtra] the
 * images skipped as too large.
 */
enum class CaptureMessage {
  CAMERA_FAILED,
  PICK_REJECTED,
  SESSION_FULL,
  NO_SPACE,
  EDGES_NOT_FOUND,
  OFFER_DETECT_PACK,

  /** Every rejected picked image was over the source size limit; the count is how many. */
  PICK_TOO_LARGE,

  /** A page could not be stored for a storage reason other than low space. */
  WRITE_FAILED,

  /** The camera was closed while a photo was taken (screen rotated or left); nothing was stored. */
  CAPTURE_INTERRUPTED,

  /** The camera was open but the photo could not be taken (timeout, capture error); nothing was stored. */
  CAPTURE_FAILED,

  /** No app is available to pick images from the gallery. */
  GALLERY_UNAVAILABLE,

  /** "Always accept" was chosen; the message offers to undo it. */
  OUTLINE_CHECK_OFF,

  /** The session's pages are being exported, so a change to them was not made. */
  PAGES_LOCKED,
}

/**
 * A stored page as the capture screen shows it: its id, its upright original [image] and, once it
 * is made, its [processed] page. [processing] is true while the processed page is still to come
 * (its outline is being found, or the page waits for or is in processing). [failed] is true when
 * the page could not be made (its photo or outline is unreadable, or processing failed); it then
 * shows its original and the page editor offers "Retry".
 */
data class CapturedPage(
  val id: String,
  val image: File,
  val processed: File? = null,
  val processing: Boolean = false,
  val failed: Boolean = false,
) {
  /** The image to show for the page: the processed page once it exists, else the original. */
  val thumbnail: File get() = processed ?: image
}

/**
 * A detected outline waiting for the user: "Accept" keeps [quad], "Adjust" opens the corner
 * editor ([editing]). A bad or missing outline opens in the editor straight away.
 */
data class PendingQuad(
  val pageId: String,
  val image: File,
  val originalName: String,
  val quad: DocumentQuad,
  val source: QuadSource,
  val quality: QuadQuality,
  val editing: Boolean,
)

/**
 * State of the capture screen. [sessionId] stays null until the first page is stored, and deleting
 * the only page deletes the draft again, so leaving the scanner without a page leaves no empty
 * draft behind. [pages] are in page order and [lastThumbnail] is the last one's thumbnail. [detecting]
 * is true while page outlines are being found. [outlineCheck] is false once the user chose "Always
 * accept" for good outlines. [pendingCount] is how many outlines wait for a check, [pendingQuad]
 * the first of them included. [language] is the session's language: `tr` for Turkish, `ota` for
 * Ottoman Turkish in Arabic script, which picks its recognizer.
 *
 * [autoCapture] is true when a photo is taken by itself once the live page outline holds still;
 * [ignoreRuling] is true when handwriting pages are read with the lines of ruled or squared paper
 * removed. Both are the user's settings, kept for later scanner visits.
 *
 * [replacePageNumber] is the number of the page a photo will replace, in replace mode
 * ([replaceMode]); a full session ([full]) still lets a page be taken again there. [taskDone]
 * turns true once the photo of replace mode or the images of a pick are stored, so a scanner
 * opened for that one task can return when nothing waits for the user any more.
 */
data class CaptureUiState(
  val sessionId: String?,
  val kind: ScanKind,
  val pageCount: Int,
  val lastThumbnail: File?,
  val pendingQuad: PendingQuad?,
  val message: CaptureMessage?,
  val busy: Boolean,
  val messageCount: Int = 0,
  val pages: List<CapturedPage> = emptyList(),
  val detecting: Boolean = false,
  val messageExtra: Int = 0,
  val outlineCheck: Boolean = true,
  val pendingCount: Int = 0,
  val replacePageNumber: Int? = null,
  val taskDone: Boolean = false,
  val replaceMode: Boolean = false,
  val autoCapture: Boolean = false,
  val ignoreRuling: Boolean = true,
  val language: String = AppLanguages.TURKISH,
) {
  /** True when no new page can be added; replacing a page adds none, so it is never full. */
  val full: Boolean get() = !replaceMode && pageCount >= ScanRepository.MAX_PAGES
}

/**
 * Drives the scanner: stores captured and picked pages through [repo], then finds each page's
 * outline with [engine] on the heavy-work queue at [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE], one
 * page at a time and never before the page and its row are stored. The outline is written to the
 * page row ([ScanPageEntity.quadSource] names its detector) unless the user set one meanwhile.
 *
 * A captured page's outline is shown for confirmation unless the user chose "Always accept"
 * ([prefs]); a bad or missing outline is always shown, in the corner editor. Picked pages are only
 * shown when their outline is bad. The detector pack is offered once, and only when [policy]
 * allows it and [detectPackInstalled] says it is missing.
 *
 * Each stored page whose outline is set and not waiting for a check is then processed here as well,
 * at [HeavyWorkQueue.PRIORITY_PREFETCH] and only while no photo is being stored and no outline is
 * being found, so the pages panel shows the finished page and the editor opens with it ready. A
 * new photo cancels the run in progress, which starts again once the photo's outline is found.
 * A run whose page was made meanwhile by the page editor is skipped. Pages deleted in the page
 * editor whose undo is still open are neither listed, counted nor processed.
 *
 * The session id and kind are kept in [savedState], so a scan started here continues in the same
 * draft when the process is recreated (for example after the photo picker or the system camera).
 * Under the navigation route `scan/{sessionId}` the handle already holds the id. When the handle
 * holds `replace` (a page id of that session), a photo replaces that page's original in place
 * instead of being added; the old original stays until the new one is stored.
 */
class ScanCaptureViewModel(
  private val repo: ScanRepository,
  private val engine: ScanEngine,
  private val heavy: HeavyWorkQueue,
  private val policy: DetectorPolicy,
  private val prefs: SharedPreferences,
  private val detectPackInstalled: () -> Boolean = { false },
  private val newTitle: () -> String = { "" },
  private val savedState: SavedStateHandle = SavedStateHandle(),
  clock: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
  private val mutableState =
    MutableStateFlow(
      CaptureUiState(
        null,
        savedKind() ?: ScanKind.DOCUMENT,
        0,
        null,
        null,
        null,
        busy = false,
        outlineCheck = !prefs.getBoolean(KEY_ALWAYS_ACCEPT, false),
        replaceMode = savedState.get<String>(KEY_REPLACE) != null,
        autoCapture = prefs.getBoolean(KEY_AUTO_CAPTURE, false),
        ignoreRuling = ignoreRuling(prefs),
      ),
    )
  val state: StateFlow<CaptureUiState> = mutableState.asStateFlow()

  private val sessionLock = Mutex()
  private val lock = Any()
  private val confirmQueue = ArrayList<PendingQuad>()
  private val detecting = HashSet<String>()
  private var session: ScanSessionEntity? = null
  private var pagesJob: Job? = null
  private var restoring: Job? = null
  private var opened = false
  private val replacePageId: String? = savedState.get<String>(KEY_REPLACE)
  private val outlines = PageOutlines(repo, engine, heavy) { policy.weightsLicenseVerified && policy.useModel(detectPackInstalled()) }

  /** A processing run of one page for one settings version. */
  private class ProcessRun(
    val version: Int,
    val token: CancelToken,
  ) {
    var job: Job? = null
  }

  /** The session's stored pages as last read, in page order. */
  private var rows: List<ScanPageEntity> = emptyList()
  private val processRuns = HashMap<String, ProcessRun>()

  /**
   * Settings version whose page could not be made, by page: its photo or outline is unreadable or
   * processing failed. Such a page is left to the editor's "Retry".
   */
  private val processFailed = HashMap<String, Int>()

  /** True when a photo replaces an existing page instead of adding one. */
  val replacing: Boolean get() = replacePageId != null

  /**
   * Automatic capture's view of the live page. It lives as long as the scan, not the screen, so a
   * screen rebuilt after a rotation does not take the page already taken. Used on the main thread only.
   */
  val autoShot = StableQuadDetector(clock = clock)

  init {
    savedState.get<String>(KEY_SESSION)?.let(::resume)
  }

  /**
   * Opens draft [sessionId], or a new session of [kind] in [language] when null; later calls, and
   * calls after the saved state already restored a session, do nothing.
   */
  fun open(
    sessionId: String?,
    kind: ScanKind,
    language: String = AppLanguages.TURKISH,
  ) {
    if (opened) return
    opened = true
    // A kind and language chosen before the process was recreated win over the route's.
    if (sessionId != null) resume(sessionId) else startSession(savedKind() ?: kind, savedState.get<String>(KEY_LANGUAGE) ?: language)
  }

  /**
   * Starts a new session of [kind] in [language] (`tr` or `ota`); its row is created with the first
   * stored page.
   */
  fun startSession(
    kind: ScanKind,
    language: String = AppLanguages.TURKISH,
  ) {
    opened = true
    pagesJob?.cancel()
    pagesJob = null
    session = null
    stopProcessing()
    synchronized(lock) { rows = emptyList() }
    savedState.remove<String>(KEY_SESSION)
    savedState[KEY_KIND] = kind.name
    savedState[KEY_LANGUAGE] = language
    synchronized(lock) { confirmQueue.clear() }
    val settings = mutableState.value
    mutableState.value =
      CaptureUiState(
        null,
        kind,
        0,
        null,
        null,
        null,
        busy = false,
        outlineCheck = settings.outlineCheck,
        replaceMode = replacing,
        autoCapture = settings.autoCapture,
        ignoreRuling = settings.ignoreRuling,
        language = language,
      )
  }

  /**
   * Continues draft [sessionId]; pages whose outline was never found are detected again, and
   * outlines that still wait for the user's check ([outlineNeedsCheck]) are shown again, except
   * when the scanner was opened from the page editor (which flags them itself), to replace a page
   * or to pick images. A photo or pick that
   * arrives before the draft is loaded waits for it and joins it.
   */
  fun resume(sessionId: String) {
    opened = true
    // Automatic capture waits for the draft: its last photo may show the page in view.
    autoShot.waitForDraft()
    restoring =
      viewModelScope.launch {
        try {
          continueDraft(sessionId)
        } finally {
          // A draft that cannot be read, or a page being replaced, claims no page as taken.
          autoShot.draftLoaded(null)
        }
      }
  }

  private suspend fun continueDraft(sessionId: String) {
    val found =
      sessionLock.withLock {
        val draft =
          try {
            repo.session(sessionId)?.takeIf { it.state == ScanState.DRAFT.name }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "Draft could not be read: ${e.javaClass.simpleName}")
            null
          }
        if (draft != null) {
          session = draft
          keepInSavedState(draft)
          mutableState.update { it.copy(sessionId = draft.id, kind = draft.scanKind, language = draft.language) }
          observe(draft)
        } else {
          savedState.remove<String>(KEY_SESSION)
        }
        draft
      }
    if (found == null) {
      show(CaptureMessage.WRITE_FAILED)
      return
    }
    guarded {
      refreshPages(found)
      // The draft's last page may still be under the camera, also after the process was ended
      // in the background: the page in view counts as taken only when its content matches the
      // last photo's. A page being replaced is meant to be taken again.
      if (replacePageId == null) autoShot.draftLoaded(lastPhotoSignature(found.id))
      if (replacePageId == null && savedState.get<Boolean>(KEY_PICK) != true && savedState.get<Boolean>(KEY_FROM_EDITOR) != true) {
        requeueUnchecked(found)
      }
      detectMissing(found.id, confirm = false)
    }
  }

  /**
   * Stores a camera photo as the next page, or in replace mode as the new photo of the page being
   * replaced. [write] receives the file the photo goes to and must leave a complete image in it;
   * it is not called when the session is full or storage is low. [automatic] is true for a photo
   * automatic capture took; its failures are counted so a lasting failure is not tried again and again.
   */
  fun onCaptured(
    automatic: Boolean = false,
    write: (File) -> Unit,
  ) {
    // The new photo's outline comes first; the run stopped here starts again afterwards.
    stopProcessing()
    // What the page in view looked like when the shutter spent it.
    val shotSignature = autoShot.spentSignature
    viewModelScope.launch {
      mutableState.update { it.copy(busy = true) }
      var stored = false
      // Only a failed write of the camera may pass on its own; storage and session failures stay.
      var mayPass = false
      try {
        val current = guarded { ensureSession() } ?: return@launch
        val result =
          try {
            // Failures of the camera's write are told apart from storage failures of the repository.
            val cameraWrite: (File) -> Unit = { file ->
              try {
                write(file)
              } catch (e: Exception) {
                throw CameraWriteFailure(e)
              }
            }
            val replacing = replacePageId
            if (replacing != null) repo.replaceOriginal(replacing, cameraWrite) else repo.addCapturedPage(current.id, cameraWrite)
          } catch (e: CancellationException) {
            throw e
          } catch (e: CameraWriteFailure) {
            val message = captureFailure(current, e.error)
            mayPass = message == CaptureMessage.CAPTURE_FAILED || message == CaptureMessage.CAPTURE_INTERRUPTED
            show(message)
            return@launch
          } catch (e: Exception) {
            Log.w(TAG, "Photo could not be stored: ${e.javaClass.simpleName}")
            show(storageFailureMessage(e))
            return@launch
          }
        when (result) {
          is AddPageResult.Added -> {
            stored = true
            if (replacePageId == null) rememberLastPhoto(current.id, result.page.id, shotSignature)
            guarded { refreshPages(current) }
            if (replacePageId != null) {
              // A check still waiting for the old photo no longer describes the page.
              synchronized(lock) { confirmQueue.removeAll { it.pageId == result.page.id } }
              publishPending()
            }
            detect(result.page, confirm = true)
            if (replacePageId != null) mutableState.update { it.copy(taskDone = true) }
          }
          AddPageResult.SessionFull -> show(CaptureMessage.SESSION_FULL, ScanRepository.MAX_PAGES)
          AddPageResult.NoSpace -> show(CaptureMessage.NO_SPACE)
          AddPageResult.WriteFailed -> show(CaptureMessage.WRITE_FAILED)
          is AddPageResult.Rejected -> show(CaptureMessage.CAPTURE_FAILED)
        }
      } finally {
        if (stored) autoShot.captureStored() else autoShot.captureFailed(automatic, mayPass)
        mutableState.update { it.copy(busy = false) }
        scheduleProcessing()
      }
    }
  }

  /**
   * Keeps what the page of the photo stored as [pageId] of [sessionId] looked like, so a reopened
   * scan can tell whether the page in view is that page. Only the latest photo is kept.
   */
  private fun rememberLastPhoto(
    sessionId: String,
    pageId: String,
    signature: PageSignature?,
  ) {
    val edit = prefs.edit()
    if (signature == null) edit.remove(KEY_LAST_PHOTO) else edit.putString(KEY_LAST_PHOTO, "$sessionId|$pageId|${signature.encode()}")
    edit.apply()
  }

  /**
   * The content of draft [sessionId]'s last photo when it is still the draft's last page, or null
   * when it is not known.
   */
  private fun lastPhotoSignature(sessionId: String): PageSignature? {
    val parts = prefs.getString(KEY_LAST_PHOTO, null)?.split('|') ?: return null
    if (parts.size != 3 || parts[0] != sessionId) return null
    val lastPage = synchronized(lock) { rows.lastOrNull { it.pendingDeleteAt == null }?.id }
    if (parts[1] != lastPage) return null
    return PageSignature.decode(parts[2])
  }

  /** Imports picked images as pages in their order and reports what was skipped. */
  fun onPicked(items: List<PickedImage>) {
    if (items.isEmpty()) return
    viewModelScope.launch {
      mutableState.update { it.copy(busy = true) }
      try {
        guarded {
          val current = ensureSession()
          val result = repo.importPickedImages(current.id, items)
          refreshPages(current)
          detectMissing(current.id, confirm = false)
          // Told in the same update that ends the task, so a scanner opened only for this pick
          // knows of the problem before it returns.
          val problem = problemOf(result)
          mutableState.update {
            if (problem == null) {
              it.copy(taskDone = true)
            } else {
              it.copy(message = problem.message, messageCount = problem.count, messageExtra = problem.extra, taskDone = true)
            }
          }
        }
      } finally {
        mutableState.update { it.copy(busy = false) }
        scheduleProcessing()
      }
    }
  }

  /**
   * Keeps [quad] as the outline of page [pageId] and closes its confirmation. The outline is then
   * the user's ([QUAD_SOURCE_USER]): a changed quad is stored and processed again, an unchanged
   * one is only marked as confirmed. [alwaysAccept] skips later confirmations of good outlines,
   * also in later scanner visits.
   */
  fun acceptQuad(
    pageId: String,
    quad: DocumentQuad,
    alwaysAccept: Boolean,
  ) {
    if (alwaysAccept) {
      setOutlineCheck(false)
      show(CaptureMessage.OUTLINE_CHECK_OFF)
    }
    val pending = synchronized(lock) { confirmQueue.firstOrNull { it.pageId == pageId } }
    if (pending != null) {
      viewModelScope.launch {
        guarded {
          repo.editPage(pageId) {
            when {
              it.originalName != pending.originalName -> null
              // The user saw the outline and kept it: it is confirmed and need not be processed again.
              pending.quad == quad -> if (it.quadSource == QUAD_SOURCE_USER) null else it.copy(quadSource = QUAD_SOURCE_USER)
              // The user set other corners elsewhere (the page editor) after this check was shown.
              it.quadSource == QUAD_SOURCE_USER && it.quadJson != QuadJson.encode(pending.quad) -> null
              else ->
                it.copy(
                  quadJson = QuadJson.encode(quad),
                  quadSource = QUAD_SOURCE_USER,
                  processedName = null,
                  processedVersion = it.processedVersion + 1,
                )
            }
          }
        }
      }
    }
    synchronized(lock) { confirmQueue.removeAll { it.pageId == pageId } }
    publishPending()
  }

  /**
   * Closes the check of page [pageId] without confirming its outline: the outline stays as stored
   * and unchecked, so the page editor flags it and a later visit asks again.
   */
  fun dismissQuad(pageId: String) {
    synchronized(lock) { confirmQueue.removeAll { it.pageId == pageId } }
    publishPending()
  }

  /** Opens the corner editor for the outline of page [pageId] waiting for confirmation. */
  fun correctQuad(pageId: String) {
    synchronized(lock) {
      val index = confirmQueue.indexOfFirst { it.pageId == pageId }
      if (index >= 0) confirmQueue[index] = confirmQueue[index].copy(editing = true)
    }
    publishPending()
  }

  /**
   * Leaves every outline waiting for a check as it is stored, the one shown included, so the user
   * can go on taking photos; such outlines are corrected later in the page editor. A page whose
   * outline was never checked keeps its detector's source, a bad one [QuadSource.FALLBACK].
   */
  fun fixLater() {
    synchronized(lock) { confirmQueue.clear() }
    publishPending()
  }

  /** The current message has been shown. */
  fun messageShown() {
    mutableState.update { it.copy(message = null, messageCount = 0, messageExtra = 0) }
  }

  /** Shows that the camera could not be used. */
  fun cameraFailed() = show(CaptureMessage.CAMERA_FAILED)

  /** Shows that no app can pick images from the gallery. */
  fun galleryUnavailable() = show(CaptureMessage.GALLERY_UNAVAILABLE)

  /**
   * Whether every captured page's outline is shown for a check ([enabled]) or good outlines are
   * accepted without asking. Kept for later scanner visits. Bad outlines are always shown.
   */
  fun setOutlineCheck(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_ALWAYS_ACCEPT, !enabled).apply()
    mutableState.update { it.copy(outlineCheck = enabled) }
  }

  /** Whether a photo is taken by itself once the live page outline holds still. Kept for later scanner visits. */
  fun setAutoCapture(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_AUTO_CAPTURE, enabled).apply()
    mutableState.update { it.copy(autoCapture = enabled) }
  }

  /**
   * Whether handwriting pages are read with the lines of ruled or squared paper removed. Kept for
   * later scanner visits. The setting is part of the recognizer's version, so handwriting pages
   * whose text the user did not correct are read again with it on their next export.
   */
  fun setIgnoreRuling(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_IGNORE_RULING, enabled).apply()
    mutableState.update { it.copy(ignoreRuling = enabled) }
  }

  /**
   * Deletes the newest page of the session, with its files; used to drop a bad shot right away.
   * When it was the only page the whole draft is deleted and the scanner starts a new scan of the
   * same kind, so no empty draft is left in the list of unfinished scans.
   */
  fun deleteLastPage() {
    val current = session ?: return
    val last = mutableState.value.pages.lastOrNull() ?: return
    viewModelScope.launch {
      mutableState.update { it.copy(busy = true) }
      try {
        guarded {
          val remaining = repo.pages(current.id).filter { it.id != last.id }
          if (remaining.isEmpty()) {
            repo.deleteDraft(current.id)
            sessionLock.withLock { if (session?.id == current.id) startSession(current.scanKind, current.language) }
          } else {
            repo.deletePage(last.id)
            synchronized(lock) { confirmQueue.removeAll { it.pageId == last.id } }
            publishPending()
            refreshPages(current)
          }
        }
      } finally {
        mutableState.update { it.copy(busy = false) }
      }
    }
  }

  override fun onCleared() {
    // The native run stops at its next stage instead of finishing a page nobody waits for.
    stopProcessing()
  }

  // ---- internals ---------------------------------------------------------------------------

  private fun detectKey(page: ScanPageEntity): String = page.id + "/" + page.originalName

  private suspend fun ensureSession(): ScanSessionEntity {
    restoring?.join()
    return sessionLock.withLock {
      session?.let { return@withLock it }
      val created = mutableState.value.let { repo.createSession(it.kind, newTitle(), it.language) }
      session = created
      keepInSavedState(created)
      mutableState.update { it.copy(sessionId = created.id) }
      observe(created)
      created
    }
  }

  /** Keeps [current] in the saved state, so a recreated process continues it. */
  private fun keepInSavedState(current: ScanSessionEntity) {
    savedState[KEY_SESSION] = current.id
    savedState[KEY_KIND] = current.scanKind.name
    savedState[KEY_LANGUAGE] = current.language
  }

  private fun savedKind(): ScanKind? = savedState.get<String>(KEY_KIND)?.let { name -> ScanKind.entries.firstOrNull { it.name == name } }

  /**
   * Runs [block] and turns an unexpected storage or database error into a message
   * ([storageFailureMessage]) instead of ending the app; returns null then. Cancellation passes
   * through.
   */
  private suspend fun <T> guarded(block: suspend () -> T): T? {
    var result: T? = null
    storageAction { result = block() }?.let { message ->
      show(message)
      return null
    }
    return result
  }

  /** Carries an exception of the camera's write through the repository. */
  private class CameraWriteFailure(
    val error: Exception,
  ) : RuntimeException(error)

  /**
   * The message for a photo that could not be stored because [error] came from the camera's write.
   * The camera was open when the photo was asked for, so a failure is told as a photo to take again,
   * not as a camera that could not be opened.
   */
  private suspend fun captureFailure(
    current: ScanSessionEntity,
    error: Exception,
  ): CaptureMessage =
    when {
      error is CaptureInterruptedException -> CaptureMessage.CAPTURE_INTERRUPTED
      error is IOException && (error.isNoSpace() || !repo.hasSpaceFor(0)) -> CaptureMessage.NO_SPACE
      runCatching { repo.session(current.id)?.state }.getOrNull() != ScanState.DRAFT.name -> CaptureMessage.WRITE_FAILED
      else -> CaptureMessage.CAPTURE_FAILED
    }

  private fun observe(current: ScanSessionEntity) {
    pagesJob?.cancel()
    pagesJob = viewModelScope.launch { guarded { repo.observePages(current.id).collect { applyPages(current, it) } } }
  }

  private suspend fun refreshPages(current: ScanSessionEntity) = applyPages(current, repo.pages(current.id))

  private fun applyPages(
    current: ScanSessionEntity,
    rows: List<ScanPageEntity>,
  ) {
    if (session?.id != current.id) return
    // A page deleted in the editor while its undo is open is gone for the user.
    val listed = rows.filter { it.pendingDeleteAt == null }
    val pages =
      synchronized(lock) {
        this.rows = rows
        listed.map { row ->
          val failed = row.processedName == null && processFailed[row.id] == row.processedVersion
          CapturedPage(
            id = row.id,
            image = repo.files.original(current, row.originalName),
            processed = row.processedName?.let { repo.files.processed(current.id, it) },
            processing = row.processedName == null && !failed,
            failed = failed,
          )
        }
      }
    val replaceNumber = replacePageId?.let { id -> listed.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.plus(1) }
    mutableState.update {
      it.copy(pageCount = pages.size, pages = pages, lastThumbnail = pages.lastOrNull()?.thumbnail, replacePageNumber = replaceNumber)
    }
    scheduleProcessing()
  }

  /**
   * Queues processing for every stored page that has an outline, no processed image for its
   * current settings and no check waiting, and cancels runs for settings that are out of date.
   */
  private fun scheduleProcessing() {
    val start = ArrayList<Pair<ScanPageEntity, ProcessRun>>()
    val stale = ArrayList<ProcessRun>()
    synchronized(lock) {
      val current = session ?: return
      val byId = rows.associateBy { it.id }
      processRuns.entries.toList().forEach { (id, run) ->
        val row = byId[id]
        val checking = confirmQueue.any { it.pageId == id }
        val outdated =
          row == null || row.sessionId != current.id || row.pendingDeleteAt != null || row.processedVersion != run.version
        if (outdated || checking) stale += processRuns.remove(id)!!
      }
      rows.forEach { row ->
        val wanted =
          row.sessionId == current.id &&
            row.quadJson != null &&
            row.processedName == null &&
            row.pendingDeleteAt == null &&
            processFailed[row.id] != row.processedVersion &&
            confirmQueue.none { it.pageId == row.id } &&
            row.id !in processRuns
        if (wanted) {
          val run = ProcessRun(row.processedVersion, engine.newCancelToken())
          processRuns[row.id] = run
          start += row to run
        }
      }
    }
    // Cancelled outside the lock: the queue's own lock is taken by a cancelled job.
    stale.forEach(::cancel)
    start.forEach { (row, run) -> launchProcess(row, run) }
    // Runs already queued wait for the end of a capture or an outline search; that may be now.
    heavy.reevaluate()
  }

  /** Cancels every processing run; [scheduleProcessing] queues them again. */
  private fun stopProcessing() {
    val stopped = synchronized(lock) { processRuns.values.toList().also { processRuns.clear() } }
    stopped.forEach(::cancel)
  }

  private fun cancel(run: ProcessRun) {
    run.token.cancel()
    run.job?.cancel()
  }

  /** Processing waits while a photo is being stored or an outline is being found. */
  private fun processingMayStart(): Boolean = mutableState.value.let { !it.busy && !it.detecting }

  private fun launchProcess(
    row: ScanPageEntity,
    run: ProcessRun,
  ) {
    val launched =
      viewModelScope.launch {
        try {
          // Repair at start deletes partial files and files no row names yet, as this run's are.
          repo.awaitStartupRepair()
          val current = synchronized(lock) { session } ?: return@launch
          val prepared = processRequest(repo.files, current, row)
          if (prepared == null) {
            // The stored outline cannot be read; the editor offers "Retry" as for a failed run.
            markFailed(row)
            return@launch
          }
          val (request, name) = prepared
          // The result is stored inside the turn, so the editor's run for the same page, queued
          // behind this one, finds the page made. The stored row arrives through the page list.
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_PREFETCH), admit = ::processingMayStart) {
            if (run.token.isCancelled()) throw ScanException.Cancelled()
            if (repo.needsProcessing(row)) {
              engine.processPage(request, run.token)
              repo.setProcessed(row, name)
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (_: ScanException.Cancelled) {
          // Stopped for a new photo or newer settings; a later run makes the page.
        } catch (e: Exception) {
          Log.w(TAG, "Page processing failed: ${e.javaClass.simpleName}")
          if (e.isNoSpace() || !repo.hasSpaceFor(0)) show(CaptureMessage.NO_SPACE)
          markFailed(row)
        } finally {
          synchronized(lock) { if (processRuns[row.id] === run) processRuns.remove(row.id) }
        }
      }
    synchronized(lock) { run.job = launched }
  }

  /** Records that [row] cannot be made at its settings version and shows it so. */
  private suspend fun markFailed(row: ScanPageEntity) {
    synchronized(lock) { processFailed[row.id] = row.processedVersion }
    session?.let { current -> guarded { refreshPages(current) } }
  }

  /** A message with its count and extra number, as [show] takes them. */
  private class Notice(
    val message: CaptureMessage,
    val count: Int = 0,
    val extra: Int = 0,
  )

  /** What the user must be told about a pick, or null when every image was added. */
  private fun problemOf(result: ImportPickedResult): Notice? =
    when {
      result.stoppedNoSpace -> Notice(CaptureMessage.NO_SPACE)
      result.stoppedWriteFailed || result.stoppedSessionClosed -> Notice(CaptureMessage.WRITE_FAILED)
      result.stoppedFull -> Notice(CaptureMessage.SESSION_FULL, ScanRepository.MAX_PAGES)
      result.rejected > 0 && result.tooLarge == result.rejected -> Notice(CaptureMessage.PICK_TOO_LARGE, result.tooLarge)
      result.rejected > 0 -> Notice(CaptureMessage.PICK_REJECTED, result.rejected - result.tooLarge, extra = result.tooLarge)
      else -> null
    }

  /** Queues the check of every stored outline of [current] that the user has not seen yet. */
  private suspend fun requeueUnchecked(current: ScanSessionEntity) {
    val waiting =
      repo.pages(current.id).filter { it.outlineNeedsCheck() }.mapNotNull { page ->
        val quad = page.quadJson?.let(QuadJson::decode) ?: return@mapNotNull null
        val source = QuadSource.entries.firstOrNull { it.name == page.quadSource } ?: QuadSource.FALLBACK
        val quality = QuadQuality.entries.firstOrNull { it.name == page.quadQuality } ?: QuadQuality.BAD
        val bad = source == QuadSource.FALLBACK || quality == QuadQuality.BAD
        PendingQuad(page.id, repo.files.original(current, page.originalName), page.originalName, quad, source, quality, editing = bad)
      }
    if (waiting.isEmpty()) return
    synchronized(lock) {
      waiting.forEach { pending -> if (confirmQueue.none { it.pageId == pending.pageId }) confirmQueue.add(pending) }
    }
    publishPending()
  }

  private suspend fun detectMissing(
    sessionId: String,
    confirm: Boolean,
  ) {
    repo.pages(sessionId).filter { it.quadSource == null }.forEach { detect(it, confirm) }
  }

  private fun detect(
    page: ScanPageEntity,
    confirm: Boolean,
  ) {
    synchronized(lock) {
      // Keyed by photo: a page whose photo was replaced is detected again even while the
      // detection of its old photo is still running.
      if (!detecting.add(detectKey(page))) return
      mutableState.update { it.copy(detecting = true) }
    }
    viewModelScope.launch {
      try {
        val result = guarded { outlines.findAndStore(page) }
        if (result == OutlineResult.Unreadable) {
          // Not even a starting outline exists, so the page cannot be made until the editor retries.
          markFailed(page)
          return@launch
        }
        val found = result as? OutlineResult.Stored ?: return@launch
        val detection = found.detection
        val stored = found.page
        val image = found.image
        val bad = detection.source == QuadSource.FALLBACK || detection.quality == QuadQuality.BAD
        if (bad) showEdgesMessage()
        // Only a Good outline may be accepted unseen; a Weak one may cut the page and always waits
        // for the user, whatever the "Always accept" choice.
        val weak = detection.quality == QuadQuality.WEAK
        if (bad || weak || (confirm && mutableState.value.outlineCheck)) {
          val pending =
            PendingQuad(stored.id, image, stored.originalName, detection.quad, detection.source, detection.quality, editing = bad)
          synchronized(lock) { confirmQueue.add(pending) }
          publishPending()
        }
      } finally {
        synchronized(lock) {
          detecting.remove(detectKey(page))
          if (detecting.isEmpty()) mutableState.update { it.copy(detecting = false) }
        }
        // Processing waits while outlines are being found; it may start now.
        heavy.reevaluate()
      }
    }
  }

  private fun showEdgesMessage() {
    if (policy.offerPack() && !detectPackInstalled() && !prefs.getBoolean(KEY_PACK_OFFERED, false)) {
      prefs.edit().putBoolean(KEY_PACK_OFFERED, true).apply()
      show(CaptureMessage.OFFER_DETECT_PACK)
    } else {
      show(CaptureMessage.EDGES_NOT_FOUND)
    }
  }

  private fun publishPending() {
    val (first, count) = synchronized(lock) { confirmQueue.firstOrNull() to confirmQueue.size }
    mutableState.update { it.copy(pendingQuad = first, pendingCount = count) }
    // A page whose check closed may be processed now.
    scheduleProcessing()
  }

  private fun show(
    message: CaptureMessage,
    count: Int = 0,
    extra: Int = 0,
  ) {
    mutableState.update { it.copy(message = message, messageCount = count, messageExtra = extra) }
  }

  companion object {
    /** Shared preferences of the scanner's settings. */
    const val PREFS = "scan_capture"
    private const val KEY_ALWAYS_ACCEPT = "always_accept_quad"
    private const val KEY_AUTO_CAPTURE = "auto_capture"

    /** Session, page and [PageSignature] of the latest stored camera photo, separated by '|'. */
    private const val KEY_LAST_PHOTO = "auto_capture_last_photo"
    private const val KEY_IGNORE_RULING = "ignore_ruling"
    private const val KEY_PACK_OFFERED = "detect_pack_offered"
    private const val KEY_SESSION = "sessionId"
    private const val KEY_KIND = "captureKind"
    private const val KEY_LANGUAGE = "captureLanguage"

    /** Navigation argument naming the page a photo replaces. */
    const val KEY_REPLACE = "replace"

    /** Navigation argument that opens the gallery at once. */
    const val KEY_PICK = "pick"

    /** Navigation argument set when the page editor opened the scanner to add pages. */
    const val KEY_FROM_EDITOR = "fromEditor"
    private const val TAG = "ScanCapture"

    /** The "ignore lines on ruled paper" setting in [prefs] (the scanner's [PREFS]); on by default. */
    fun ignoreRuling(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_IGNORE_RULING, true)

    /** Catalog kind of the document outline detector pack. */
    const val DOC_DETECT_KIND = "doc_detect"

    /** Default title of a new scan, such as "Scan 23 Dec 2026 14.05". */
    fun defaultTitle(context: Context): String =
      context.getString(R.string.scan_default_title, SimpleDateFormat("d MMM yyyy HH.mm", Locale.getDefault()).format(Date()))

    fun factory(): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = this[APPLICATION_KEY] as TranslatorApplication
          val savedState = createSavedStateHandle()
          ScanCaptureViewModel(
            repo = app.scanRepository,
            engine = app.scanEngine,
            heavy = app.bookText.heavyWork,
            policy = DetectorPolicy.PRODUCTION,
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
            detectPackInstalled = { app.catalogRepository.catalog.value?.supportInstalledByKind(DOC_DETECT_KIND) == true },
            newTitle = { defaultTitle(app) },
            savedState = savedState,
          )
        }
      }
  }
}
