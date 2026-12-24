package dev.davidv.translator.library.scan.capture

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.DetectorPolicy
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ImportPickedResult
import dev.davidv.translator.library.scan.session.PickedImage
import dev.davidv.translator.library.scan.session.QUAD_SOURCE_USER
import dev.davidv.translator.library.scan.session.QuadJson
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.scanKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.bindings.ScanException
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the capture screen tells the user once; [CaptureUiState.messageCount] carries its number. */
enum class CaptureMessage {
  CAMERA_FAILED,
  PICK_REJECTED,
  SESSION_FULL,
  NO_SPACE,
  EDGES_NOT_FOUND,
  OFFER_DETECT_PACK,

  /** Every rejected picked image was over the source size limit. */
  PICK_TOO_LARGE,

  /** A page could not be stored for a storage reason other than low space. */
  WRITE_FAILED,
}

/** A stored page as the capture screen shows it: its id and its upright original. */
data class CapturedPage(
  val id: String,
  val image: File,
)

/**
 * A detected outline waiting for the user: "Accept" keeps [quad], "Adjust" opens the corner
 * editor ([editing]). A bad or missing outline opens in the editor straight away.
 */
data class PendingQuad(
  val pageId: String,
  val image: File,
  val quad: DocumentQuad,
  val source: QuadSource,
  val quality: QuadQuality,
  val editing: Boolean,
)

/**
 * State of the capture screen. [sessionId] stays null until the first page is stored, so leaving
 * the scanner without a page leaves no empty draft behind. [pages] are in page order and
 * [lastThumbnail] is the last one's image. [detecting] is true while page outlines are being found.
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
) {
  val full: Boolean get() = pageCount >= ScanRepository.MAX_PAGES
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
 */
class ScanCaptureViewModel(
  private val repo: ScanRepository,
  private val engine: ScanEngine,
  private val heavy: HeavyWorkQueue,
  private val policy: DetectorPolicy,
  private val prefs: SharedPreferences,
  private val detectPackInstalled: () -> Boolean = { false },
  private val newTitle: () -> String = { "" },
) : ViewModel() {
  private val mutableState = MutableStateFlow(CaptureUiState(null, ScanKind.DOCUMENT, 0, null, null, null, busy = false))
  val state: StateFlow<CaptureUiState> = mutableState.asStateFlow()

  private val sessionLock = Mutex()
  private val lock = Any()
  private val confirmQueue = ArrayList<PendingQuad>()
  private val detecting = HashSet<String>()
  private var session: ScanSessionEntity? = null
  private var pagesJob: Job? = null
  private var opened = false

  /** Opens draft [sessionId], or a new session of [kind] when null; later calls do nothing. */
  fun open(
    sessionId: String?,
    kind: ScanKind,
  ) {
    if (opened) return
    opened = true
    if (sessionId != null) resume(sessionId) else startSession(kind)
  }

  /** Starts a new session of [kind]; its row is created with the first stored page. */
  fun startSession(kind: ScanKind) {
    opened = true
    pagesJob?.cancel()
    pagesJob = null
    session = null
    synchronized(lock) { confirmQueue.clear() }
    mutableState.value = CaptureUiState(null, kind, 0, null, null, null, busy = false)
  }

  /** Continues draft [sessionId]; pages whose outline was never found are detected again. */
  fun resume(sessionId: String) {
    opened = true
    viewModelScope.launch {
      val found = repo.session(sessionId)?.takeIf { it.state == ScanState.DRAFT.name }
      if (found == null) {
        show(CaptureMessage.WRITE_FAILED)
        return@launch
      }
      session = found
      mutableState.update { it.copy(sessionId = found.id, kind = found.scanKind) }
      observe(found)
      refreshPages(found)
      detectMissing(found.id, confirm = false)
    }
  }

  /**
   * Stores a camera photo as the next page. [write] receives the file the photo goes to and must
   * leave a complete image in it; it is not called when the session is full or storage is low.
   */
  fun onCaptured(write: (File) -> Unit) {
    viewModelScope.launch {
      mutableState.update { it.copy(busy = true) }
      try {
        val current = ensureSession()
        val result =
          try {
            repo.addCapturedPage(current.id, write)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            val stillDraft = repo.session(current.id)?.state == ScanState.DRAFT.name
            show(if (stillDraft) CaptureMessage.CAMERA_FAILED else CaptureMessage.WRITE_FAILED)
            return@launch
          }
        when (result) {
          is AddPageResult.Added -> {
            refreshPages(current)
            detect(result.page, confirm = true)
          }
          AddPageResult.SessionFull -> show(CaptureMessage.SESSION_FULL, ScanRepository.MAX_PAGES)
          AddPageResult.NoSpace -> show(CaptureMessage.NO_SPACE)
          AddPageResult.WriteFailed -> show(CaptureMessage.WRITE_FAILED)
          is AddPageResult.Rejected -> show(CaptureMessage.CAMERA_FAILED)
        }
      } finally {
        mutableState.update { it.copy(busy = false) }
      }
    }
  }

  /** Imports picked images as pages in their order and reports what was skipped. */
  fun onPicked(items: List<PickedImage>) {
    if (items.isEmpty()) return
    viewModelScope.launch {
      mutableState.update { it.copy(busy = true) }
      try {
        val current = ensureSession()
        val result = repo.importPickedImages(current.id, items)
        refreshPages(current)
        report(result)
        detectMissing(current.id, confirm = false)
      } finally {
        mutableState.update { it.copy(busy = false) }
      }
    }
  }

  /**
   * Keeps [quad] as the outline of page [pageId] and closes its confirmation. A quad that differs
   * from the detected one is stored as the user's. [alwaysAccept] skips later confirmations of
   * good outlines, also in later scanner visits.
   */
  fun acceptQuad(
    pageId: String,
    quad: DocumentQuad,
    alwaysAccept: Boolean,
  ) {
    if (alwaysAccept) prefs.edit().putBoolean(KEY_ALWAYS_ACCEPT, true).apply()
    val pending = synchronized(lock) { confirmQueue.firstOrNull { it.pageId == pageId } }
    if (pending != null && pending.quad != quad) {
      viewModelScope.launch {
        repo.updatePage(pageId) {
          it.copy(
            quadJson = QuadJson.encode(quad),
            quadSource = QUAD_SOURCE_USER,
            processedName = null,
            processedVersion = it.processedVersion + 1,
          )
        }
      }
    }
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

  /** The current message has been shown. */
  fun messageShown() {
    mutableState.update { it.copy(message = null, messageCount = 0) }
  }

  /** Shows that the camera could not be used. */
  fun cameraFailed() = show(CaptureMessage.CAMERA_FAILED)

  // ---- internals ---------------------------------------------------------------------------

  private suspend fun ensureSession(): ScanSessionEntity =
    sessionLock.withLock {
      session?.let { return@withLock it }
      val created = repo.createSession(mutableState.value.kind, newTitle())
      session = created
      mutableState.update { it.copy(sessionId = created.id) }
      observe(created)
      created
    }

  private fun observe(current: ScanSessionEntity) {
    pagesJob?.cancel()
    pagesJob = viewModelScope.launch { repo.observePages(current.id).collect { applyPages(current, it) } }
  }

  private suspend fun refreshPages(current: ScanSessionEntity) = applyPages(current, repo.pages(current.id))

  private fun applyPages(
    current: ScanSessionEntity,
    rows: List<ScanPageEntity>,
  ) {
    if (session?.id != current.id) return
    val pages = rows.map { CapturedPage(it.id, repo.files.original(current, it.originalName)) }
    mutableState.update { it.copy(pageCount = pages.size, pages = pages, lastThumbnail = pages.lastOrNull()?.image) }
  }

  private fun report(result: ImportPickedResult) {
    when {
      result.stoppedNoSpace -> show(CaptureMessage.NO_SPACE)
      result.stoppedWriteFailed || result.stoppedSessionClosed -> show(CaptureMessage.WRITE_FAILED)
      result.stoppedFull -> show(CaptureMessage.SESSION_FULL, ScanRepository.MAX_PAGES)
      result.rejected > 0 && result.tooLarge == result.rejected -> show(CaptureMessage.PICK_TOO_LARGE, result.rejected)
      result.rejected > 0 -> show(CaptureMessage.PICK_REJECTED, result.rejected)
    }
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
      if (!detecting.add(page.id)) return
      mutableState.update { it.copy(detecting = true) }
    }
    viewModelScope.launch {
      try {
        val current = repo.session(page.sessionId) ?: return@launch
        val image = repo.files.original(current, page.originalName)
        // The pack check reads the catalog, so it is skipped while the model may not run at all.
        val useModel = policy.weightsLicenseVerified && policy.useModel(detectPackInstalled())
        val detection =
          try {
            heavy.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { engine.detectQuad(image.path, useModel) }
          } catch (e: ScanException) {
            withContext(Dispatchers.IO) { insetOutline(image) } ?: return@launch
          }
        val stored =
          repo.updatePage(page.id) {
            if (it.quadSource != null) {
              null
            } else {
              it.copy(
                quadJson = QuadJson.encode(detection.quad),
                quadSource = detection.source.name,
                processedName = null,
                processedVersion = it.processedVersion + 1,
              )
            }
          } ?: return@launch
        val bad = detection.source == QuadSource.FALLBACK || detection.quality == QuadQuality.BAD
        if (bad) showEdgesMessage()
        if (bad || (confirm && !prefs.getBoolean(KEY_ALWAYS_ACCEPT, false))) {
          val pending = PendingQuad(stored.id, image, detection.quad, detection.source, detection.quality, editing = bad)
          synchronized(lock) { confirmQueue.add(pending) }
          publishPending()
        }
      } finally {
        synchronized(lock) {
          detecting.remove(page.id)
          if (detecting.isEmpty()) mutableState.update { it.copy(detecting = false) }
        }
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
    val first = synchronized(lock) { confirmQueue.firstOrNull() }
    mutableState.update { it.copy(pendingQuad = first) }
  }

  private fun show(
    message: CaptureMessage,
    count: Int = 0,
  ) {
    mutableState.update { it.copy(message = message, messageCount = count) }
  }

  companion object {
    private const val PREFS = "scan_capture"
    private const val KEY_ALWAYS_ACCEPT = "always_accept_quad"
    private const val KEY_PACK_OFFERED = "detect_pack_offered"
    private const val DOC_DETECT_KIND = "doc_detect"
    private const val INSET = 0.05f

    /**
     * The outline 5 % inside the image edges, graded bad: what the user starts from when no
     * detector could read the image. Null when the image size cannot be read.
     */
    internal fun insetOutline(image: File): QuadDetection? {
      val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(image.path, options)
      if (options.outWidth <= 0 || options.outHeight <= 0) return null
      val width = options.outWidth.toFloat()
      val height = options.outHeight.toFloat()
      val dx = width * INSET
      val dy = height * INSET
      val quad =
        DocumentQuad(
          topLeft = DocumentPoint(dx, dy),
          topRight = DocumentPoint(width - dx, dy),
          bottomRight = DocumentPoint(width - dx, height - dy),
          bottomLeft = DocumentPoint(dx, height - dy),
        )
      return QuadDetection(quad, QuadSource.FALLBACK, QuadQuality.BAD)
    }

    /** Default title of a new scan, such as "Scan 23 Dec 2026 14.05". */
    fun defaultTitle(context: Context): String =
      context.getString(R.string.scan_default_title, SimpleDateFormat("d MMM yyyy HH.mm", Locale.getDefault()).format(Date()))

    fun factory(): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = this[APPLICATION_KEY] as TranslatorApplication
          ScanCaptureViewModel(
            repo = app.scanRepository,
            engine = app.scanEngine,
            heavy = app.bookText.heavyWork,
            policy = DetectorPolicy.PRODUCTION,
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
            detectPackInstalled = { app.catalogRepository.catalog.value?.supportInstalledByKind(DOC_DETECT_KIND) == true },
            newTitle = { defaultTitle(app) },
          )
        }
      }
  }
}
