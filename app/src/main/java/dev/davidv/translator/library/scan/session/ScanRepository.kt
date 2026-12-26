package dev.davidv.translator.library.scan.session

import android.database.sqlite.SQLiteFullException
import android.graphics.BitmapFactory
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.room.withTransaction
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.files.RejectReason
import dev.davidv.translator.library.scan.files.StripResult
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.review.ReviewText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.bindings.QualityPreset
import uniffi.bindings.RecognizedPage
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Owns scan sessions: their rows and their files under [ScanFiles.root] (`noBackupFilesDir/scan`).
 *
 * A page image always reaches its final name whole before its row exists: the capture or picked
 * image goes through [MetadataStripper], which writes `orig_<id>.jpg.part`, syncs it and renames
 * it, and only then is the row inserted. A failure at any step leaves neither a row nor a file.
 * Replacing an original keeps the old image and row until the new image is stored.
 *
 * Drafts are never deleted on their own; [cleanupOrphans] removes only files and directories that
 * no row refers to. Every page row change and every file change runs under one lock, so cleanup
 * never sees a page whose image is written but whose row is not yet inserted, and no change is
 * lost to another made from an older copy of the row.
 *
 * Once a photo is being stored, the store and its row complete even when the caller is cancelled
 * (for example when the user leaves the camera screen): the page then appears in [observePages]
 * although the caller's call ends with a cancellation. A picked image is first copied from its
 * provider outside the lock and can be cancelled while it is read; it leaves no page then.
 *
 * Processing and export write files outside the lock, so they must not start before the startup
 * repair is done: they call [awaitStartupRepair] first, and the app runs [repairAtStartup] once.
 */
class ScanRepository(
  private val db: OkumaHaneDatabase,
  scanRoot: File,
  booksDir: File,
  private val stripper: MetadataStripper,
  private val clock: () -> Long = System::currentTimeMillis,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val usableSpace: () -> Long = { nearestExisting(scanRoot).usableSpace },
) {
  val files = ScanFiles(scanRoot, booksDir)

  private val sessionDao get() = db.scanSessionDao()
  private val pageDao get() = db.scanPageDao()
  private val storageLock = Mutex()
  private val startupRepaired = CompletableDeferred<Unit>()
  private val interrupted = MutableStateFlow<Set<String>>(emptySet())

  /**
   * Drafts whose export was cut off when the process ended (found by [recoverInterrupted]) and
   * whose export screen has not yet told the user so; see [takeInterruptedExport]. Each is also
   * marked in its session directory ([ScanFiles.exportCutOffMarker]), so a draft the user does
   * not open is still listed after later starts of the app.
   */
  val interruptedExports: StateFlow<Set<String>> = interrupted.asStateFlow()

  /**
   * Removes [sessionId] from [interruptedExports] and deletes its marker; returns whether it was
   * listed.
   */
  fun takeInterruptedExport(sessionId: String): Boolean {
    var found = false
    interrupted.update { ids ->
      found = sessionId in ids
      ids - sessionId
    }
    val marker = files.exportCutOffMarker(sessionId)
    if (marker.exists() && !marker.delete()) Log.w(TAG, "Could not clear a cut-off export marker")
    return found
  }

  /**
   * Creates a draft session of [kind] named [title], recognised in [language] (`tr` for Turkish in
   * Latin letters, `ota` for Ottoman Turkish in Arabic script).
   */
  suspend fun createSession(
    kind: ScanKind,
    title: String,
    language: String = AppLanguages.TURKISH,
  ): ScanSessionEntity {
    val now = clock()
    val session =
      ScanSessionEntity(
        id = UUID.randomUUID().toString(),
        title = title,
        kind = kind.name,
        state = ScanState.DRAFT.name,
        preset = QualityPreset.BALANCED.name,
        keepOriginals = scanDefaults(kind).keepOriginals,
        createdAt = now,
        updatedAt = now,
        bookId = null,
        language = language,
      )
    sessionDao.insert(session)
    withContext(ioDispatcher) { ensureDir(files.sessionDir(session.id)) }
    return session
  }

  suspend fun session(sessionId: String): ScanSessionEntity? = sessionDao.get(sessionId)

  /**
   * Stores [language] as the source language of library book [bookId], so the reader takes it as
   * the user's choice and does not detect the language. A new book is translated; a book that
   * already has settings keeps them, its translation choice included, so finishing a scan again
   * never turns translation back on.
   */
  suspend fun setBookLanguage(
    bookId: String,
    language: String,
  ) {
    val dao = db.bookSettingsDao()
    db.withTransaction {
      val current = dao.get(bookId)
      dao.upsert(
        current?.copy(sourceLanguage = language)
          ?: BookSettingsEntity(bookId, language, translate = true, viewMode = null),
      )
    }
  }

  /** Session [sessionId] as it changes (state, title, book link); null once it is deleted. */
  fun observeSession(sessionId: String): Flow<ScanSessionEntity?> = sessionDao.observe(sessionId)

  /** Sessions not yet finished, most recently changed first. */
  fun observeDrafts(): Flow<List<ScanSessionEntity>> = sessionDao.observeDrafts()

  fun observePages(sessionId: String): Flow<List<ScanPageEntity>> = pageDao.observe(sessionId)

  suspend fun pages(sessionId: String): List<ScanPageEntity> = pageDao.pages(sessionId)

  /** The stored row of page [pageId], null when it does not exist. */
  suspend fun page(pageId: String): ScanPageEntity? = pageDao.get(pageId)

  /**
   * Adds a camera capture as the last page. [write] receives a scratch file in the session
   * directory and must leave the complete image in it (CameraX writes there directly). The image
   * is then made upright and stripped of camera metadata into the page's original. When [write]
   * throws, the exception reaches the caller and nothing is kept. Only a draft takes new pages;
   * another session state throws [IllegalStateException].
   */
  suspend fun addCapturedPage(
    sessionId: String,
    write: (File) -> Unit,
  ): AddPageResult =
    storageLock.withLock {
      val session = requireWritable(sessionId)
      if (pageDao.count(sessionId) >= MAX_PAGES) return@withLock AddPageResult.SessionFull
      if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return@withLock AddPageResult.NoSpace
      withContext(NonCancellable) {
        when (val stored = storeOriginal(session) { target -> stripCapture(session, target, write) }) {
          is Stored.Done -> AddPageResult.Added(insertPage(session, stored.pageId, stored.name))
          is Stored.Failed -> stored.result
        }
      }
    }

  /**
   * Adds picked images as pages in their order. An image that cannot be read is skipped and
   * counted; the rest are still imported. Import stops when the session is full, storage runs low,
   * a page cannot be written, or the session stops being a draft or is deleted, which the result
   * reports.
   *
   * Each image is first copied from its provider without holding the storage lock, so a slow or
   * stalled provider never holds up captures, edits or an export; cancelling the import during
   * that copy drops the image. Storing the copied image as a page then completes like a capture,
   * even when the import is cancelled, and the import stops before the next image.
   */
  suspend fun importPickedImages(
    sessionId: String,
    items: List<PickedImage>,
  ): ImportPickedResult {
    var added = 0
    var rejected = 0
    var tooLarge = 0
    for (item in items) {
      val result = importPicked(sessionId, item)
      when (result) {
        is AddPageResult.Added -> added++
        is AddPageResult.Rejected -> {
          rejected++
          if (result.reason == RejectReason.TOO_LARGE) tooLarge++
        }
        AddPageResult.SessionFull -> return ImportPickedResult(added, rejected, stoppedFull = true, tooLarge = tooLarge)
        AddPageResult.NoSpace -> return ImportPickedResult(added, rejected, stoppedFull = false, tooLarge = tooLarge, stoppedNoSpace = true)
        AddPageResult.WriteFailed ->
          return ImportPickedResult(added, rejected, stoppedFull = false, tooLarge = tooLarge, stoppedWriteFailed = true)
        null -> return ImportPickedResult(added, rejected, stoppedFull = false, tooLarge = tooLarge, stoppedSessionClosed = true)
      }
    }
    if (added + rejected > 0) Log.i(TAG, "Picked images: added $added, rejected $rejected")
    return ImportPickedResult(added, rejected, stoppedFull = false, tooLarge = tooLarge)
  }

  /** Imports one picked image; null when the session is gone or no longer a draft. */
  private suspend fun importPicked(
    sessionId: String,
    item: PickedImage,
  ): AddPageResult? {
    if (sessionDao.get(sessionId)?.state != ScanState.DRAFT.name) return null
    if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return AddPageResult.NoSpace
    var spool: File? = null
    try {
      val unusable =
        try {
          runInterruptible(ioDispatcher) {
            val file = stripper.newSpoolFile().also { spool = it }
            stripper.spool(item.open, file)
          }
        } catch (e: IOException) {
          return storageFailure(e)
        }
      if (unusable != null) return AddPageResult.Rejected(unusable)
      val copy = spool!!
      return storageLock.withLock {
        val session = sessionDao.get(sessionId)?.takeIf { it.state == ScanState.DRAFT.name } ?: return@withLock null
        if (pageDao.count(sessionId) >= MAX_PAGES) return@withLock AddPageResult.SessionFull
        if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return@withLock AddPageResult.NoSpace
        withContext(NonCancellable) {
          when (val stored = storeOriginal(session) { target -> stripper.importSpooled(copy, item.mimeType, target) }) {
            is Stored.Done -> AddPageResult.Added(insertPage(session, stored.pageId, stored.name))
            is Stored.Failed -> stored.result
          }
        }
      }
    } finally {
      spool?.let { file -> withContext(NonCancellable + ioDispatcher) { file.delete() } }
    }
  }

  /**
   * Changes page [pageId] by [edit], which receives the stored row and returns the new one, or
   * null to leave it unchanged. The edit runs under the storage lock on the current row, so
   * changes made meanwhile by other calls are kept. Id, session, position and original belong to
   * [reorder] and [replaceOriginal]; an edit that changes them throws [IllegalArgumentException].
   * A processed or recognition file that the row stops naming is deleted. Returns the stored row,
   * or null when the page does not exist or [edit] returned null.
   *
   * An edit that gives the page a new image (a new `processedVersion`) drops a recognizer's text,
   * which is read again from the new image, but keeps text the reader wrote or reviewed
   * ([ReviewText.holdsUserText]; after a new outline only written words,
   * [ReviewText.holdsWrittenText]): it is turned with the page, laid out anew after a new outline,
   * and fitted to the new image once [setProcessed] records it. When that text cannot be written
   * the edit throws and the page is left as it was.
   *
   * A result computed from an earlier copy of the row (a processed page) goes through
   * [setProcessed] instead, which checks that the copy is still current.
   */
  suspend fun updatePage(
    pageId: String,
    edit: (ScanPageEntity) -> ScanPageEntity?,
  ): ScanPageEntity? = update(pageId, draftOnly = false, edit)

  /**
   * [updatePage] for a change the user makes (outline, rotation, colour mode, adjustments): it
   * applies only while the page's session is a draft and returns null otherwise. While a session is
   * exported its pages keep the settings the PDF is written with.
   */
  suspend fun editPage(
    pageId: String,
    edit: (ScanPageEntity) -> ScanPageEntity?,
  ): ScanPageEntity? = update(pageId, draftOnly = true, edit)

  private suspend fun update(
    pageId: String,
    draftOnly: Boolean,
    edit: (ScanPageEntity) -> ScanPageEntity?,
  ): ScanPageEntity? =
    storageLock.withLock {
      val current = pageDao.get(pageId) ?: return@withLock null
      if (draftOnly && !isDraft(current.sessionId)) return@withLock null
      val edited = edit(current) ?: return@withLock null
      require(
        edited.id == current.id &&
          edited.sessionId == current.sessionId &&
          edited.position == current.position &&
          edited.originalName == current.originalName,
      ) { "Page id, session, position and original cannot be edited" }
      // Recognized words carry boxes on the processed image, so a new image makes them wrong: a
      // recognizer's text goes with the image it was read from and is read again. Text the reader
      // wrote moves to the new image instead (carried), since nothing could give it back.
      withContext(NonCancellable) {
        val updated =
          if (edited.processedVersion != current.processedVersion && edited.recognitionName == current.recognitionName) {
            carried(current, edited, outlineChanged = edited.quadJson != current.quadJson) ?: edited.withoutRecognition()
          } else {
            edited
          }
        commitCarried(current, updated) { commitEdit(current, updated) }
        updated
      }
    }

  /**
   * Records the recognition of the page that [from] describes: [recognitionName] (a file in the
   * session directory, or null) with [status]. It applies only while the stored row still has
   * from's original and processed version, that is while the words describe the current processed
   * image; otherwise it returns false and deletes the file [recognitionName]. A file the row stops
   * naming is deleted. The review state starts over, because a new recognition was not reviewed.
   */
  suspend fun setRecognition(
    from: ScanPageEntity,
    recognitionName: String?,
    status: RecognitionStatus,
  ): Boolean =
    storageLock.withLock {
      withContext(NonCancellable) {
        val current = pageDao.get(from.id)
        if (current == null || current.originalName != from.originalName || current.processedVersion != from.processedVersion) {
          if (recognitionName != null && recognitionName != current?.recognitionName) {
            // A recognition is always written into the session directory, beside the processed page.
            withContext(ioDispatcher) { files.processed(from.sessionId, recognitionName).delete() }
          }
          false
        } else {
          val review = if (recognitionName == current.recognitionName) current.reviewState else ReviewState.NOT_REVIEWED.name
          commitEdit(current, current.copy(recognitionName = recognitionName, recognitionStatus = status.name, reviewState = review))
          true
        }
      }
    }

  /**
   * Records [processedName] as the processed image of the page that [from] describes, when the
   * stored row still has from's original and processed version, that is when no photo was
   * replaced and no setting changed since processing started. Every other field keeps its stored
   * value. Returns false and deletes the file [processedName] when the result is out of date or
   * the page is gone; the processed image it replaces is deleted. Text the reader wrote that an
   * edit carried to this image is stretched to the image's size.
   *
   * Each processing run writes to a name of its own ([ScanFiles.processedName] with the version
   * of [from]), because an out-of-date run still finishes writing its file. A late result that
   * names the file the current row holds is discarded without deleting that file.
   */
  suspend fun setProcessed(
    from: ScanPageEntity,
    processedName: String,
  ): Boolean =
    storageLock.withLock {
      withContext(NonCancellable) {
        val current = pageDao.get(from.id)
        if (current == null || current.originalName != from.originalName || current.processedVersion != from.processedVersion) {
          if (processedName != current?.processedName) {
            withContext(ioDispatcher) { files.processed(from.sessionId, processedName).delete() }
          }
          false
        } else {
          val updated = current.copy(processedName = processedName)
          commitEdit(current, updated)
          fitCarried(updated)
          true
        }
      }
    }

  /**
   * True while the stored page still has no processed image for the settings of [from]. False once
   * another screen stored one, or when the page changed or is gone, so a run waiting in the queue
   * for [from] can be skipped instead of making the same page twice.
   */
  suspend fun needsProcessing(from: ScanPageEntity): Boolean {
    val current = pageDao.get(from.id) ?: return false
    return current.originalName == from.originalName && current.processedVersion == from.processedVersion && current.processedName == null
  }

  /**
   * Orders the session's pages as [orderedIds], which must name every page of the session exactly
   * once; otherwise [IllegalArgumentException] is thrown and no position changes. With
   * [skipDeleted], ids of pages no longer stored are left out first, so an order made just before
   * a delete finished still applies to the pages that remain. Only a draft's pages are reordered:
   * returns false, and changes nothing, while the session is exported or after it is finished.
   */
  suspend fun reorder(
    sessionId: String,
    orderedIds: List<String>,
    skipDeleted: Boolean = false,
  ): Boolean =
    storageLock.withLock {
      if (!isDraft(sessionId)) return@withLock false
      val current = pageDao.pages(sessionId).map { it.id }
      val stored = current.toSet()
      val order = if (skipDeleted) orderedIds.filter { it in stored } else orderedIds
      require(order.size == current.size && order.toSet() == stored) { "Order does not match the session's pages" }
      pageDao.updatePositions(order.mapIndexed { index, id -> id to index })
      sessionDao.touch(sessionId, clock())
      true
    }

  /**
   * Replaces the photo of page [pageId], keeping its id and position. The old original stays
   * untouched until the new one is stored and the row points at it; then the old original and the
   * results made from it (processed page, recognized text) are deleted, and the outline, rotation
   * and recognition are reset because they described the old photo. When the reader wrote at least
   * one word of the page ([ReviewText.holdsWrittenText]), the whole page text stays, recognizer
   * words included, laid out anew over the new photo; a reviewed page that still holds recognizer
   * words becomes [ReviewState.PARTIAL] so the reader checks it again. Reviewed recognizer text
   * without such a word is read again from the new photo. Only pages of a draft can be replaced;
   * another session state throws [IllegalStateException].
   */
  suspend fun replaceOriginal(
    pageId: String,
    write: (File) -> Unit,
  ): AddPageResult =
    storageLock.withLock {
      val page = pageDao.get(pageId) ?: throw IllegalArgumentException("Unknown scan page")
      val session = requireWritable(page.sessionId)
      if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return@withLock AddPageResult.NoSpace
      withContext(NonCancellable) {
        val stored =
          when (val result = storeOriginal(session) { target -> stripCapture(session, target, write) }) {
            is Stored.Done -> result
            is Stored.Failed -> return@withContext result.result
          }
        val retaken =
          page.copy(
            originalName = stored.name,
            quadJson = null,
            quadSource = null,
            rotation = 0,
            processedName = null,
            processedVersion = page.processedVersion + 1,
          )
        // The reader's text of the page stays with it, laid out anew over the new photo.
        val updated =
          try {
            carried(page, retaken, outlineChanged = true) ?: retaken.withoutRecognition()
          } catch (e: IOException) {
            withContext(ioDispatcher) { files.original(session, stored.name).delete() }
            return@withContext storageFailure(e)
          }
        try {
          commitCarried(page, updated) { pageDao.update(updated) }
        } catch (e: Throwable) {
          // The new file goes only when the row did not take it.
          if (pageDao.get(pageId)?.originalName != stored.name) withContext(ioDispatcher) { files.original(session, stored.name).delete() }
          throw e
        }
        sessionDao.touch(session.id, clock())
        withContext(ioDispatcher) { deletePageFiles(session, page) }
        AddPageResult.Added(updated)
      }
    }

  /**
   * Splits page [pageId], a photo of two facing pages, into two pages: the page keeps [first] as
   * its outline and a new page placed right after it takes a copy of the photo with [second]. Both
   * outlines count as set by the user and both pages are processed again; recognized text goes,
   * because it described both pages at once. The new page has the page's turn, colour mode and
   * adjustments. Only pages of a draft split; another session state throws
   * [IllegalStateException]. Returns the new page, or why nothing changed.
   */
  suspend fun splitPage(
    pageId: String,
    first: DocumentQuad,
    second: DocumentQuad,
  ): AddPageResult =
    storageLock.withLock {
      val page = pageDao.get(pageId) ?: throw IllegalArgumentException("Unknown scan page")
      val session = requireWritable(page.sessionId)
      if (pageDao.count(session.id) >= MAX_PAGES) return@withLock AddPageResult.SessionFull
      if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return@withLock AddPageResult.NoSpace
      withContext(NonCancellable) {
        val source = files.original(session, page.originalName)
        val stored =
          when (
            val result =
              storeOriginal(session) { target ->
                source.copyTo(target, overwrite = true)
                StripResult.Written(0, 0)
              }
          ) {
            is Stored.Done -> result
            is Stored.Failed -> return@withContext result.result
          }
        val added =
          page
            .copy(
              id = stored.pageId,
              position = (pageDao.maxPosition(session.id) ?: -1) + 1,
              originalName = stored.name,
              quadJson = QuadJson.encode(second),
              quadSource = QUAD_SOURCE_USER,
              processedName = null,
              processedVersion = 0,
              pendingDeleteAt = null,
            ).withoutRecognition()
        try {
          pageDao.insert(added)
        } catch (e: Throwable) {
          withContext(ioDispatcher) { if (pageDao.get(added.id) == null) files.original(session, stored.name).delete() }
          throw e
        }
        val order = pageDao.pages(session.id).map { it.id }.filter { it != added.id }.toMutableList()
        order.add(order.indexOf(page.id) + 1, added.id)
        pageDao.updatePositions(order.mapIndexed { index, id -> id to index })
        val kept = pageDao.get(page.id) ?: page
        val narrowed =
          kept
            .copy(
              quadJson = QuadJson.encode(first),
              quadSource = QUAD_SOURCE_USER,
              processedName = null,
              processedVersion = kept.processedVersion + 1,
            ).withoutRecognition()
        commitEdit(kept, narrowed)
        AddPageResult.Added(pageDao.get(added.id) ?: added)
      }
    }

  /**
   * Deletes the page's row and then its files, and moves the pages after it one position up, so
   * positions stay 0 until the page count. The delete is final: an editor that offers undo marks
   * the page with [markPendingDelete] and calls this only when the undo window ends. A page still
   * marked when the process ends is deleted by [repairAtStartup]. While the session is exported
   * only a page marked before is deleted (the export left it out); for any other page this returns
   * false and changes nothing. Returns true once the page is gone.
   */
  suspend fun deletePage(pageId: String): Boolean =
    storageLock.withLock {
      val page = pageDao.get(pageId) ?: return@withLock true
      val session = sessionDao.get(page.sessionId)
      // An export leaves out the pages already marked; any other page may be in its PDF.
      if (session?.state == ScanState.EXPORTING.name && page.pendingDeleteAt == null) return@withLock false
      withContext(NonCancellable) {
        pageDao.deleteAndClosePositions(page)
        if (session != null) {
          sessionDao.touch(session.id, clock())
          withContext(ioDispatcher) { deletePageFiles(session, page) }
        }
      }
      true
    }

  /**
   * Marks page [pageId] as deleted pending an undo ([pending] true) or brings it back (false).
   * A marked page is deleted for good by [deletePage], or by [repairAtStartup] when the process
   * ends first. Both the mark and bringing the page back are refused, and false returned, while
   * the session is not a draft: an export writes the pages as they were when it started, so a page
   * marked then is not in the PDF and cannot come back until the export ends.
   */
  suspend fun markPendingDelete(
    pageId: String,
    pending: Boolean,
  ): Boolean {
    var changed = false
    update(pageId, draftOnly = true) { page ->
      val at = if (pending) page.pendingDeleteAt ?: clock() else null
      changed = true
      if (at == page.pendingDeleteAt) null else page.copy(pendingDeleteAt = at)
    }
    return changed
  }

  /**
   * Deletes the pages whose undo window was still open when the process ended; the user saw
   * them deleted. Runs at startup (see [repairAtStartup]). Returns the number of pages deleted.
   */
  suspend fun commitPendingDeletes(): Int {
    val marked = storageLock.withLock { pageDao.pendingDeletes() }
    marked.forEach { deletePage(it.id) }
    return marked.size
  }

  /**
   * Deletes draft [sessionId] with its pages and files. Returns false, and changes nothing, when
   * the session does not exist or is not a draft: a session being exported or finished stays.
   */
  suspend fun deleteDraft(sessionId: String): Boolean =
    storageLock.withLock {
      val session = sessionDao.get(sessionId)?.takeIf { it.state == ScanState.DRAFT.name } ?: return@withLock false
      withContext(NonCancellable) {
        sessionDao.delete(session.id)
        withContext(ioDispatcher) { files.sessionDir(session.id).deleteRecursively() }
      }
      true
    }

  /** Sets the session's [title], the name its export screen offers and its book gets. */
  suspend fun setTitle(
    sessionId: String,
    title: String,
  ) {
    sessionDao.setTitle(sessionId, title, clock())
  }

  /**
   * Sets the session's [state]. The change waits for a photo being stored and for every other
   * page change in progress, so once it returns with [ScanState.EXPORTING] no page is added,
   * replaced, reordered, marked for delete or changed by the user ([editPage]): an export reads the
   * page list only after this returns, and a change that started earlier is either in that list or
   * reports that the session is closed.
   */
  suspend fun setState(
    sessionId: String,
    state: ScanState,
  ) {
    storageLock.withLock { sessionDao.setState(sessionId, state.name, clock()) }
  }

  /**
   * Runs [recoverInterrupted], [commitPendingDeletes] and then [cleanupOrphans] once, at app
   * start, and then releases
   * [awaitStartupRepair]. A storage or database error is logged and still releases the waiters:
   * repair is best effort and must not block scanning.
   */
  suspend fun repairAtStartup() {
    try {
      recoverInterrupted()
      commitPendingDeletes()
      cleanupOrphans()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Scan session repair failed: ${e.javaClass.simpleName}")
    } finally {
      startupRepaired.complete(Unit)
    }
  }

  /**
   * Suspends until [repairAtStartup] has finished. Processing and export call it before they
   * write files, because repair deletes partial files and files that no row names yet.
   */
  suspend fun awaitStartupRepair() = startupRepaired.await()

  /**
   * Repairs what a killed process left behind; runs at startup before any scan work (see
   * [repairAtStartup]). Sessions caught mid-export become drafts again, partial files (`*.part`)
   * in session and kept-originals directories are deleted, and a finish that was interrupted while
   * moving kept originals is completed. The drafts made so are marked and, with every draft
   * still marked from an earlier start, added to [interruptedExports].
   * Returns the number of sessions returned to draft.
   */
  suspend fun recoverInterrupted(): Int =
    storageLock.withLock {
      val exporting = sessionDao.all().filter { it.state == ScanState.EXPORTING.name }.map { it.id }
      val reset = sessionDao.resetExporting(clock())
      val sessions = sessionDao.all()
      val drafts = sessions.filter { it.state == ScanState.DRAFT.name }.map { it.id }
      val finished = sessions.filter { it.state == ScanState.DONE.name && it.keepOriginals && it.bookId != null }
      withContext(NonCancellable + ioDispatcher) {
        if (reset > 0) {
          for (id in exporting) {
            val marker = files.exportCutOffMarker(id)
            try {
              if (marker.parentFile?.isDirectory == true) marker.createNewFile()
            } catch (e: IOException) {
              Log.w(TAG, "Could not mark a cut-off export: ${e.javaClass.simpleName}")
            }
          }
          interrupted.update { it + exporting }
        }
        val marked = drafts.filter { files.exportCutOffMarker(it).exists() }
        if (marked.isNotEmpty()) interrupted.update { it + marked }
        var parts = 0
        val dirs = files.root.listFiles().orEmpty().filter { it.isDirectory } + files.originalsDirs().map { it.second }
        dirs.forEach { dir ->
          dir.listFiles().orEmpty().forEach { file ->
            if (file.isFile && file.name.endsWith(ScanFiles.PART_SUFFIX) && file.delete()) parts++
          }
        }
        for (session in finished) {
          val dir = files.sessionDir(session.id)
          if (!dir.exists()) continue
          moveKeptFiles(session, pageDao.pages(session.id), files.originalsDir(session.bookId!!))
          dir.deleteRecursively()
        }
        if (reset > 0 || parts > 0) Log.i(TAG, "Recovered $reset sessions, removed $parts partial files")
      }
      reset
    }

  /**
   * Deletes session directories without a session row, files in a session's directory that none
   * of its pages refers to, and kept-originals directories of books no session belongs to. A
   * session's own directory is never removed while its row exists, so drafts survive. (A finished
   * session's row goes with its book: the foreign key deletes it.) Partial files are left to
   * [recoverInterrupted]. Runs at startup before scan work (see [repairAtStartup]): a processed
   * page written by running work is not yet referenced by its row. Returns the number of entries
   * removed.
   */
  suspend fun cleanupOrphans(): Int =
    storageLock.withLock {
      val sessions = sessionDao.all()
      val referenced = sessions.associate { session -> session.id to pageDao.pages(session.id).flatMap(::pageFileNames).toSet() }
      val byBook = sessions.filter { it.bookId != null }.associateBy { it.bookId!! }
      withContext(NonCancellable + ioDispatcher) {
        var removed = 0
        for (entry in files.root.listFiles().orEmpty()) {
          val names = referenced[entry.name]
          if (names == null) {
            if (entry.deleteRecursively()) removed++
            continue
          }
          if (!entry.isDirectory) continue
          removed += deleteUnreferenced(entry, names + ScanFiles.EXPORT_CUT_OFF_NAME)
        }
        for ((bookId, dir) in files.originalsDirs()) {
          val session = byBook[bookId]
          if (session == null) {
            if (dir.deleteRecursively()) removed++
          } else {
            removed += deleteUnreferenced(dir, referenced[session.id].orEmpty())
          }
        }
        if (removed > 0) Log.i(TAG, "Removed $removed orphaned scan entries")
        removed
      }
    }

  /**
   * Ends a session after its PDF was added to the library as [bookId]. With [keepOriginals] the
   * originals and recognition results move to [originalsDir] and the session is kept as `DONE`
   * with its book link; without, the session's row, pages and files are deleted. In both cases
   * the session directory with its processed pages is removed.
   *
   * The row changes first: a process killed during the move leaves a `DONE` session whose files
   * [ScanFiles] still finds in either directory and [recoverInterrupted] finishes moving.
   */
  suspend fun finishSession(
    sessionId: String,
    bookId: String,
    keepOriginals: Boolean,
    originalsDir: File = files.originalsDir(bookId),
  ) {
    // The directory is fixed by the book id, because the book's delete removes it; the parameter
    // only confirms the caller's expectation.
    require(originalsDir.absoluteFile == files.originalsDir(bookId).absoluteFile) { "Originals must go to the book's originals directory" }
    storageLock.withLock {
      val session = sessionDao.get(sessionId) ?: throw IllegalArgumentException("Unknown scan session")
      val dir = files.sessionDir(sessionId)
      if (keepOriginals) {
        val done = session.copy(state = ScanState.DONE.name, bookId = bookId, keepOriginals = true, updatedAt = clock())
        sessionDao.update(done)
        withContext(NonCancellable + ioDispatcher) {
          moveKeptFiles(done, pageDao.pages(sessionId), originalsDir)
          dir.deleteRecursively()
        }
      } else {
        sessionDao.delete(sessionId)
        withContext(NonCancellable + ioDispatcher) { dir.deleteRecursively() }
      }
    }
  }

  /**
   * The kept scan of library book [bookId] when some of its pages' recognition failed: the session
   * a rewrite reads those pages again from and how many there are. Null when the book has no kept,
   * finished scan or no page failed. Pages waiting to be deleted are not counted.
   */
  suspend fun failedRecognition(bookId: String): FailedRecognition? {
    val session = sessionDao.byBook(bookId)?.takeIf { it.state == ScanState.DONE.name } ?: return null
    val failed =
      pageDao.pages(session.id).count { it.pendingDeleteAt == null && it.recognitionStatus == RecognitionStatus.FAILED.name }
    return if (failed > 0) FailedRecognition(session.id, failed) else null
  }

  /** Whether storage can take [estimatedBytes] more and still keep the app's free-space margin. */
  fun hasSpaceFor(estimatedBytes: Long): Boolean = usableSpace() >= estimatedBytes + LibraryRepository.MIN_FREE_BYTES

  /** Bytes the session's working directory takes; kept originals of a finished session are not counted. */
  suspend fun sessionBytes(sessionId: String): Long =
    withContext(ioDispatcher) {
      files
        .sessionDir(sessionId)
        .walkTopDown()
        .filter { it.isFile }
        .sumOf { it.length() }
    }

  // ---- internals ---------------------------------------------------------------------------

  private sealed interface Stored {
    data class Done(
      val pageId: String,
      val name: String,
    ) : Stored

    data class Failed(
      val result: AddPageResult,
    ) : Stored
  }

  /** Whether session [sessionId] exists and is a draft; call under [storageLock]. */
  private suspend fun isDraft(sessionId: String): Boolean = sessionDao.get(sessionId)?.state == ScanState.DRAFT.name

  /** The session, when it is a draft; a session being exported or finished takes no new photos. */
  private suspend fun requireWritable(sessionId: String): ScanSessionEntity {
    val session = sessionDao.get(sessionId) ?: throw IllegalArgumentException("Unknown scan session")
    check(session.state == ScanState.DRAFT.name) { "Only a draft session takes new photos" }
    return session
  }

  /** Writes [updated] over [current] and deletes the processed and recognition files it stops naming. */
  private suspend fun commitEdit(
    current: ScanPageEntity,
    updated: ScanPageEntity,
  ) {
    if (updated != current) pageDao.update(updated)
    sessionDao.touch(current.sessionId, clock())
    val session = sessionDao.get(current.sessionId) ?: return
    withContext(ioDispatcher) {
      current.processedName?.takeIf { it != updated.processedName }?.let { files.processed(session.id, it).delete() }
      current.recognitionName?.takeIf { it != updated.recognitionName }?.let { files.recognition(session, it).delete() }
    }
  }

  /**
   * Writes a new original through [produce], which returns the strip result for the target file;
   * an [IOException] from it or from making the session directory is a storage failure
   * ([AddPageResult.NoSpace] when storage is full, else [AddPageResult.WriteFailed]). Nothing is
   * left on disk unless the result is [Stored.Done].
   */
  private suspend fun storeOriginal(
    session: ScanSessionEntity,
    produce: (File) -> StripResult,
  ): Stored =
    withContext(ioDispatcher) {
      val pageId = UUID.randomUUID().toString()
      val name = ScanFiles.ORIGINAL_PREFIX + pageId + ".jpg"
      val target = files.original(session, name)
      val result =
        try {
          ensureDir(files.sessionDir(session.id))
          produce(target)
        } catch (e: IOException) {
          target.delete()
          return@withContext Stored.Failed(storageFailure(e))
        } catch (e: Throwable) {
          target.delete()
          throw if (e is CameraWriteException) e.cause ?: e else e
        }
      when (result) {
        is StripResult.Written -> Stored.Done(pageId, name)
        is StripResult.Rejected -> {
          target.delete()
          Stored.Failed(AddPageResult.Rejected(result.reason))
        }
      }
    }

  /** [AddPageResult.NoSpace] when [error] or the free space says storage is full, else [AddPageResult.WriteFailed]. */
  private fun storageFailure(error: IOException): AddPageResult =
    if (error.isNoSpace() || !hasSpaceFor(0)) AddPageResult.NoSpace else AddPageResult.WriteFailed

  /**
   * Runs the camera [write] into a scratch file, then strips it into [target]. An exception from
   * [write] is wrapped in [CameraWriteException] so that it reaches the caller unchanged instead of
   * being taken for a storage failure of the strip.
   */
  private fun stripCapture(
    session: ScanSessionEntity,
    target: File,
    write: (File) -> Unit,
  ): StripResult {
    val capture = File(files.sessionDir(session.id), CAPTURE_PREFIX + UUID.randomUUID() + ScanFiles.PART_SUFFIX)
    try {
      write(capture)
    } catch (e: Throwable) {
      capture.delete()
      throw CameraWriteException(e)
    }
    return try {
      stripper.importCapturedFile(capture, target)
    } finally {
      capture.delete()
    }
  }

  private suspend fun insertPage(
    session: ScanSessionEntity,
    pageId: String,
    name: String,
  ): ScanPageEntity {
    val page =
      ScanPageEntity(
        id = pageId,
        sessionId = session.id,
        position = (pageDao.maxPosition(session.id) ?: -1) + 1,
        originalName = name,
        quadJson = null,
        quadSource = null,
        rotation = 0,
        colorMode = scanDefaults(session.scanKind).colorMode.name,
        filterJson = DEFAULT_FILTER_JSON,
        processedName = null,
        processedVersion = 0,
        recognitionName = null,
        recognitionStatus = RecognitionStatus.NONE.name,
        reviewState = ReviewState.NOT_REVIEWED.name,
        pdfMode = null,
      )
    try {
      pageDao.insert(page)
    } catch (e: Throwable) {
      // The file goes only when its row did not land.
      withContext(NonCancellable + ioDispatcher) { if (pageDao.get(pageId) == null) files.original(session, name).delete() }
      throw e
    }
    sessionDao.touch(session.id, clock())
    return page
  }

  /**
   * [edited], a new image of [current], with the text of [current] carried over: null when
   * [current] holds no text the reader's work went into, or it cannot be read. A turn or a colour
   * or adjustment change keeps reviewed text too ([ReviewText.holdsUserText]), with its review
   * state. A new outline or photo ([outlineChanged]) keeps the page text only when the reader
   * wrote at least one word of it ([ReviewText.holdsWrittenText]); the whole text is carried,
   * recognizer words included, so no correction is lost. A review vouched for the recognizer's
   * words on the old image only, so a page that still holds recognizer words is at most
   * [ReviewState.PARTIAL] afterwards and the reader checks it again; a page of the reader's words
   * only ([ReviewText.holdsOnlyWrittenText]) keeps its state. The text is written as the
   * recognition of edited's image, turned with the page ([ReviewText.turned]); after a new outline
   * or photo its boxes cannot follow the ink, so it is laid out anew ([ReviewText.laidOut]). The
   * recognition status stays. [fitCarried] stretches the text onto the new image once it exists.
   * A failed write throws, so the edit is refused rather than the text lost. Call under
   * [storageLock].
   */
  private suspend fun carried(
    current: ScanPageEntity,
    edited: ScanPageEntity,
    outlineChanged: Boolean,
  ): ScanPageEntity? {
    val name = current.recognitionName ?: return null
    if (current.recognitionStatus != RecognitionStatus.DONE.name) return null
    val session = sessionDao.get(current.sessionId) ?: return null
    val text = withContext(ioDispatcher) { readRecognition(files.recognition(session, name)) } ?: return null
    // A review approved the recognizer's words against the old image; a new photo or outline may
    // show other ink, so only a page the reader wrote into outlives it, and its review is lowered.
    val kept = if (outlineChanged) ReviewText.holdsWrittenText(text) else ReviewText.holdsUserText(text, current.reviewState)
    if (!kept) return null
    val turned = ReviewText.turned(text, edited.rotation - current.rotation)
    val moved = if (outlineChanged) ReviewText.laidOut(turned, turned.width.toInt(), turned.height.toInt()) else turned
    val target = ScanFiles.recognitionName(edited.id, edited.processedVersion)
    withContext(ioDispatcher) { writeAtomically(files.recognition(session, target), RecognizedPageJson.encode(moved)) }
    val review = if (outlineChanged && !ReviewText.holdsOnlyWrittenText(text)) lowered(current.reviewState) else current.reviewState
    return edited.copy(recognitionName = target, recognitionStatus = current.recognitionStatus, reviewState = review)
  }

  /**
   * [state] capped at [ReviewState.PARTIAL]: the reader's own words stay checked, the recognizer
   * words still need a look against the new image.
   */
  private fun lowered(state: String): String = if (state == ReviewState.REVIEWED.name) ReviewState.PARTIAL.name else state

  /**
   * Runs [commit] for [updated], and deletes the recognition [carried] wrote for it when [commit]
   * fails, so no file is left that no row names.
   */
  private suspend fun commitCarried(
    current: ScanPageEntity,
    updated: ScanPageEntity,
    commit: suspend () -> Unit,
  ) {
    try {
      commit()
    } catch (e: Throwable) {
      val written = updated.recognitionName?.takeIf { it != current.recognitionName }
      if (written != null && pageDao.get(updated.id)?.recognitionName != written) {
        sessionDao.get(updated.sessionId)?.let { session -> withContext(ioDispatcher) { files.recognition(session, written).delete() } }
      }
      throw e
    }
  }

  /**
   * Stretches the current recognition of [row] onto its processed image when their sizes differ:
   * text carried from an earlier image ([carried]) gets the size of the image made for it. A
   * failed write leaves the text as it was; the text is kept either way.
   */
  private suspend fun fitCarried(row: ScanPageEntity) {
    if (!ScanFiles.hasCurrentRecognition(row)) return
    val processed = row.processedName ?: return
    val session = sessionDao.get(row.sessionId) ?: return
    withContext(ioDispatcher) {
      val file = files.recognition(session, row.recognitionName!!)
      val text = readRecognition(file) ?: return@withContext
      val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(files.processed(session.id, processed).path, options)
      val width = options.outWidth
      val height = options.outHeight
      if (width <= 0 || height <= 0 || (text.width == width.toUInt() && text.height == height.toUInt())) return@withContext
      try {
        writeAtomically(file, RecognizedPageJson.encode(ReviewText.scaled(text, width, height)))
      } catch (e: IOException) {
        Log.w(TAG, "Carried text not fitted to the new page: ${e.javaClass.simpleName}")
      }
    }
  }

  /** The recognition in [file], or null when it is missing or unreadable. */
  private fun readRecognition(file: File): RecognizedPage? =
    try {
      if (file.isFile) RecognizedPageJson.decode(file.readText()) else null
    } catch (e: IOException) {
      null
    } catch (e: IllegalArgumentException) {
      null
    }

  /** Writes [text] to [file] through a synced `.part` file, so [file] is whole or absent. */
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
      if (!part.renameTo(file)) throw IOException("cannot move recognition into place")
    } finally {
      if (part.exists()) part.delete()
    }
  }

  private fun ScanPageEntity.withoutRecognition(): ScanPageEntity =
    copy(recognitionName = null, recognitionStatus = RecognitionStatus.NONE.name, reviewState = ReviewState.NOT_REVIEWED.name)

  private fun pageFileNames(page: ScanPageEntity): List<String> = listOfNotNull(page.originalName, page.processedName, page.recognitionName)

  private fun deletePageFiles(
    session: ScanSessionEntity,
    page: ScanPageEntity,
  ) {
    files.original(session, page.originalName).delete()
    page.processedName?.let { files.processed(session.id, it).delete() }
    page.recognitionName?.let { files.recognition(session, it).delete() }
  }

  private fun deleteUnreferenced(
    dir: File,
    names: Set<String>,
  ): Int {
    var removed = 0
    for (file in dir.listFiles().orEmpty()) {
      if (file.name in names || file.name.endsWith(ScanFiles.PART_SUFFIX)) continue
      if (file.deleteRecursively()) removed++
    }
    return removed
  }

  /** Moves the originals and recognition results of [pages] from the session directory to [originalsDir]. */
  private fun moveKeptFiles(
    session: ScanSessionEntity,
    pages: List<ScanPageEntity>,
    originalsDir: File,
  ) {
    ensureDir(originalsDir)
    val dir = files.sessionDir(session.id)
    for (page in pages) {
      for (name in listOfNotNull(page.originalName, page.recognitionName)) {
        val source = File(dir, name)
        if (source.isFile) moveFile(source, File(originalsDir, name))
      }
    }
  }

  /** Renames [source] to [target]; across file systems it copies, syncs and renames, then deletes [source]. */
  private fun moveFile(
    source: File,
    target: File,
  ) {
    if (source.renameTo(target)) return
    val part = File(target.path + ScanFiles.PART_SUFFIX)
    try {
      source.inputStream().use { input ->
        FileOutputStream(part).use { output ->
          input.copyTo(output)
          output.flush()
          output.fd.sync()
        }
      }
      if (!part.renameTo(target)) throw IOException("cannot move kept original into place")
    } finally {
      if (part.exists()) part.delete()
    }
    source.delete()
  }

  /** Carries an exception of the camera's write past the storage-failure handling of [storeOriginal]. */
  private class CameraWriteException(
    cause: Throwable,
  ) : RuntimeException(cause)

  private fun ensureDir(dir: File) {
    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("cannot create scan directory")
  }

  companion object {
    /** Most pages one session may hold. */
    const val MAX_PAGES = 200

    /**
     * Storage one new page may need while it is stored: the camera's or picker's source next to
     * the stripped original (long side 4000 px at JPEG quality 92 stays well under half of this).
     */
    const val CAPTURE_ESTIMATE_BYTES = 16L * 1024 * 1024

    /** Filter settings of a new page; an empty object means every adjustment at its default. */
    const val DEFAULT_FILTER_JSON = "{}"

    private const val CAPTURE_PREFIX = "cap_"
    private const val TAG = "ScanRepository"

    /** [file] or its nearest existing parent; free space of a path that does not exist reads as 0. */
    private fun nearestExisting(file: File): File =
      generateSequence(file.absoluteFile) { it.parentFile }.firstOrNull { it.exists() } ?: file
  }
}

/**
 * Whether this failure, or one of its causes, is the device's storage being full: the file system
 * reporting ENOSPC, or SQLite failing to grow the database.
 */
internal fun Throwable.isNoSpace(): Boolean =
  generateSequence(this) { it.cause }.any { error ->
    error is SQLiteFullException ||
      (error is ErrnoException && error.errno == OsConstants.ENOSPC) ||
      error.message?.let { "ENOSPC" in it || "No space left" in it } == true
  }

/** A library book's kept scan session [sessionId] with [pages] pages whose recognition failed. */
data class FailedRecognition(
  val sessionId: String,
  val pages: Int,
)
