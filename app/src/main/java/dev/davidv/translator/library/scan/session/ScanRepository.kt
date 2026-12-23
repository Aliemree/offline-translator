package dev.davidv.translator.library.scan.session

import android.util.Log
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.files.RejectReason
import dev.davidv.translator.library.scan.files.StripResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.bindings.QualityPreset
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
 * no row refers to. Every file change runs under one lock, so cleanup never sees a page whose
 * image is written but whose row is not yet inserted.
 */
class ScanRepository(
  private val db: OkumaHaneDatabase,
  scanRoot: File,
  booksDir: File,
  private val stripper: MetadataStripper,
  private val clock: () -> Long = System::currentTimeMillis,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val usableSpace: () -> Long = { scanRoot.usableSpace },
) {
  val files = ScanFiles(scanRoot, booksDir)

  private val sessionDao get() = db.scanSessionDao()
  private val pageDao get() = db.scanPageDao()
  private val storageLock = Mutex()

  suspend fun createSession(
    kind: ScanKind,
    title: String,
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
      )
    sessionDao.insert(session)
    withContext(ioDispatcher) { ensureDir(files.sessionDir(session.id)) }
    return session
  }

  suspend fun session(sessionId: String): ScanSessionEntity? = sessionDao.get(sessionId)

  /** Sessions not yet finished, most recently changed first. */
  fun observeDrafts(): Flow<List<ScanSessionEntity>> = sessionDao.observeDrafts()

  fun observePages(sessionId: String): Flow<List<ScanPageEntity>> = pageDao.observe(sessionId)

  suspend fun pages(sessionId: String): List<ScanPageEntity> = pageDao.pages(sessionId)

  /**
   * Adds a camera capture as the last page. [write] receives a scratch file in the session
   * directory and must leave the complete image in it (CameraX writes there directly). The image
   * is then made upright and stripped of camera metadata into the page's original. When [write]
   * throws, the exception reaches the caller and nothing is kept.
   */
  suspend fun addCapturedPage(
    sessionId: String,
    write: (File) -> Unit,
  ): AddPageResult =
    storageLock.withLock {
      val session = requireWritable(sessionId)
      if (pageDao.count(sessionId) >= MAX_PAGES) return@withLock AddPageResult.SessionFull
      if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return@withLock AddPageResult.NoSpace
      when (val stored = storeOriginal(session) { target -> stripCapture(session, target, write) }) {
        is Stored.Done -> AddPageResult.Added(insertPage(session, stored.pageId, stored.name))
        is Stored.Failed -> stored.result
      }
    }

  /**
   * Adds picked images as pages in their order. An image that cannot be read is skipped and
   * counted; the rest are still imported. Import stops when the session is full or storage runs
   * low, which the result reports.
   */
  suspend fun importPickedImages(
    sessionId: String,
    items: List<PickedImage>,
  ): ImportPickedResult {
    var added = 0
    var rejected = 0
    var tooLarge = 0
    for (item in items) {
      val result =
        storageLock.withLock {
          val session = requireWritable(sessionId)
          if (pageDao.count(sessionId) >= MAX_PAGES) return@withLock AddPageResult.SessionFull
          if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return@withLock AddPageResult.NoSpace
          val stored =
            storeOriginal(session) { target ->
              try {
                stripper.importImage(item.open, item.mimeType, target)
              } catch (e: IOException) {
                // The source was read; writing the page failed. Low storage stops the import.
                if (!hasSpaceFor(0)) null else StripResult.Rejected(RejectReason.UNREADABLE)
              }
            }
          when (stored) {
            is Stored.Done -> AddPageResult.Added(insertPage(session, stored.pageId, stored.name))
            is Stored.Failed -> stored.result
          }
        }
      when (result) {
        is AddPageResult.Added -> added++
        is AddPageResult.Rejected -> {
          rejected++
          if (result.reason == RejectReason.TOO_LARGE) tooLarge++
        }
        AddPageResult.SessionFull -> return ImportPickedResult(added, rejected, stoppedFull = true, tooLarge = tooLarge)
        AddPageResult.NoSpace -> return ImportPickedResult(added, rejected, stoppedFull = false, tooLarge = tooLarge, stoppedNoSpace = true)
      }
    }
    if (added + rejected > 0) Log.i(TAG, "Picked images: added $added, rejected $rejected")
    return ImportPickedResult(added, rejected, stoppedFull = false, tooLarge = tooLarge)
  }

  suspend fun updatePage(page: ScanPageEntity) {
    pageDao.update(page)
    sessionDao.touch(page.sessionId, clock())
  }

  /**
   * Orders the session's pages as [orderedIds], which must name every page of the session exactly
   * once; otherwise [IllegalArgumentException] is thrown and no position changes.
   */
  suspend fun reorder(
    sessionId: String,
    orderedIds: List<String>,
  ) {
    storageLock.withLock {
      val current = pageDao.pages(sessionId).map { it.id }
      require(orderedIds.size == current.size && orderedIds.toSet() == current.toSet()) { "Order does not match the session's pages" }
      pageDao.updatePositions(orderedIds.mapIndexed { index, id -> id to index })
      sessionDao.touch(sessionId, clock())
    }
  }

  /**
   * Replaces the photo of page [pageId], keeping its id and position. The old original stays
   * untouched until the new one is stored and the row points at it; then the old original and the
   * results made from it (processed page, recognized text) are deleted, and the outline, rotation
   * and recognition are reset because they described the old photo.
   */
  suspend fun replaceOriginal(
    pageId: String,
    write: (File) -> Unit,
  ): AddPageResult =
    storageLock.withLock {
      val page = pageDao.get(pageId) ?: throw IllegalArgumentException("Unknown scan page")
      val session = requireWritable(page.sessionId)
      if (!hasSpaceFor(CAPTURE_ESTIMATE_BYTES)) return@withLock AddPageResult.NoSpace
      val stored =
        when (val result = storeOriginal(session) { target -> stripCapture(session, target, write) }) {
          is Stored.Done -> result
          is Stored.Failed -> return@withLock result.result
        }
      val updated =
        page.copy(
          originalName = stored.name,
          quadJson = null,
          quadSource = null,
          rotation = 0,
          processedName = null,
          processedVersion = page.processedVersion + 1,
          recognitionName = null,
          recognitionStatus = RecognitionStatus.NONE.name,
          reviewState = ReviewState.NOT_REVIEWED.name,
        )
      try {
        pageDao.update(updated)
      } catch (e: Throwable) {
        withContext(NonCancellable + ioDispatcher) { files.original(session, stored.name).delete() }
        throw e
      }
      sessionDao.touch(session.id, clock())
      withContext(NonCancellable + ioDispatcher) { deletePageFiles(session, page) }
      AddPageResult.Added(updated)
    }

  /** Deletes the page's row and then its files. An undo window, if any, is kept by the caller. */
  suspend fun deletePage(pageId: String) {
    storageLock.withLock {
      val page = pageDao.get(pageId) ?: return
      val session = sessionDao.get(page.sessionId)
      pageDao.delete(pageId)
      if (session != null) {
        sessionDao.touch(session.id, clock())
        withContext(NonCancellable + ioDispatcher) { deletePageFiles(session, page) }
      }
    }
  }

  suspend fun setState(
    sessionId: String,
    state: ScanState,
  ) {
    sessionDao.setState(sessionId, state.name, clock())
  }

  /**
   * Repairs what a killed process left behind; call once at startup before any scan work runs.
   * Sessions caught mid-export become drafts again, partial files (`*.part`) are deleted, and a
   * finish that was interrupted while moving kept originals is completed. Returns the number of
   * sessions returned to draft.
   */
  suspend fun recoverInterrupted(): Int =
    storageLock.withLock {
      val reset = sessionDao.resetExporting(clock())
      val finished = sessionDao.all().filter { it.state == ScanState.DONE.name && it.keepOriginals && it.bookId != null }
      withContext(NonCancellable + ioDispatcher) {
        var parts = 0
        files.root.listFiles().orEmpty().filter { it.isDirectory }.forEach { dir ->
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
   * session's own directory is never removed while its row exists, so drafts survive. Partial
   * files are left to [recoverInterrupted]. Call at startup, before scan work runs: a processed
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
          removed += deleteUnreferenced(entry, names)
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

  /** Whether storage can take [estimatedBytes] more and still keep the app's free-space margin. */
  fun hasSpaceFor(estimatedBytes: Long): Boolean = usableSpace() >= estimatedBytes + LibraryRepository.MIN_FREE_BYTES

  /** Bytes the session's working directory takes; kept originals of a finished session are not counted. */
  fun sessionBytes(sessionId: String): Long =
    files
      .sessionDir(sessionId)
      .walkTopDown()
      .filter { it.isFile }
      .sumOf { it.length() }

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

  private suspend fun requireWritable(sessionId: String): ScanSessionEntity {
    val session = sessionDao.get(sessionId) ?: throw IllegalArgumentException("Unknown scan session")
    check(session.state != ScanState.EXPORTING.name) { "Session is being exported" }
    return session
  }

  /**
   * Writes a new original through [produce], which returns the strip result for the target file
   * or null when storage ran out. Nothing is left on disk unless the result is [Stored.Done].
   */
  private suspend fun storeOriginal(
    session: ScanSessionEntity,
    produce: (File) -> StripResult?,
  ): Stored =
    withContext(ioDispatcher) {
      ensureDir(files.sessionDir(session.id))
      val pageId = UUID.randomUUID().toString()
      val name = ScanFiles.ORIGINAL_PREFIX + pageId + ".jpg"
      val target = files.original(session, name)
      val result =
        try {
          produce(target)
        } catch (e: Throwable) {
          target.delete()
          throw e
        }
      when (result) {
        is StripResult.Written -> Stored.Done(pageId, name)
        is StripResult.Rejected -> {
          target.delete()
          Stored.Failed(AddPageResult.Rejected(result.reason))
        }
        null -> {
          target.delete()
          Stored.Failed(AddPageResult.NoSpace)
        }
      }
    }

  /** Runs the camera [write] into a scratch file, then strips it into [target]; null when storage ran out. */
  private fun stripCapture(
    session: ScanSessionEntity,
    target: File,
    write: (File) -> Unit,
  ): StripResult? {
    val capture = File(files.sessionDir(session.id), CAPTURE_PREFIX + UUID.randomUUID() + ScanFiles.PART_SUFFIX)
    try {
      write(capture)
    } catch (e: Throwable) {
      capture.delete()
      throw e
    }
    return try {
      stripper.importCapturedFile(capture, target)
    } catch (e: IOException) {
      if (!hasSpaceFor(0)) null else throw e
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
      withContext(NonCancellable + ioDispatcher) { files.original(session, name).delete() }
      throw e
    }
    sessionDao.touch(session.id, clock())
    return page
  }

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
  }
}
