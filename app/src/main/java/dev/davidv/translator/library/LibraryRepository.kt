package dev.davidv.translator.library

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import androidx.room.withTransaction
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.BookWithPosition
import dev.davidv.translator.library.data.BookmarkEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ReadingPositionEntity
import dev.davidv.translator.library.pdf.BookUnlocks
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfUnlocker
import dev.davidv.translator.library.pdf.UnlockResult
import dev.davidv.translator.library.pdf.UnlockedPdf
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.recognize.pageFor
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.storage.retryOnDiskFull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Owns the book files under [booksDir] and their database rows.
 *
 * Files are stored as `<id>.pdf` with an optional `<id>_cover.png`. A book row exists only when
 * its PDF is fully written, so a failed or cancelled import leaves neither files nor rows. The
 * cover is drawn after the book is added, in the background, at most [COVER_WIDTH_PX] wide and
 * [COVER_MAX_BYTES] large; one not ready within [coverTimeoutMs] leaves the placeholder for good.
 * [renameFile] moves a rewritten file into place over the old one.
 *
 * A PDF that needs a user password is stored as it came, encrypted. With [unlocker] and [unlocks]
 * it is imported and opened with the password the reader types: [unlocks] holds the decrypted
 * copy of each book opened this way, and every reader of the book's content reads
 * [readableFile]. The password itself is never stored. Nothing read from the decrypted copy
 * outlives the unlock: no cover is drawn from it, and the book's cached page text and
 * translations are deleted when it is relocked and again by [cleanupOrphans] at startup.
 */
class LibraryRepository(
  private val booksDir: File,
  private val db: OkumaHaneDatabase,
  private val opener: PdfOpener,
  private val clock: () -> Long = System::currentTimeMillis,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val documentTitle: (File) -> String? = { null },
  private val importLimitBytes: Long = MAX_IMPORT_BYTES,
  private val importStepTimeoutMs: Long = IMPORT_STEP_TIMEOUT_MS,
  private val renameFile: (from: File, to: File) -> Boolean = { from, to -> from.renameTo(to) },
  private val unlocker: PdfUnlocker? = null,
  private val unlocks: BookUnlocks? = null,
  private val coverTimeoutMs: Long = COVER_TIMEOUT_MS,
) {
  private val bookDao get() = db.bookDao()

  // Runs the native import steps that cannot be interrupted (cover drawing, title reading); an
  // import that stops waiting for one leaves it here to finish and release its resources.
  private val importSteps = CoroutineScope(SupervisorJob() + ioDispatcher)

  // Waits for covers and stores them; each job ends at its time limit even if the render goes on.
  private val coverJobs = SupervisorJob()
  private val coverScope = CoroutineScope(coverJobs + ioDispatcher)

  // The latest cover started per book; a render of an older one is not stored.
  private val coverGenerations = ConcurrentHashMap<String, Long>()

  // Cover renders past their time limit whose native call has not returned yet.
  private val stuckCovers = AtomicInteger()

  /** Serializes whole imports and orphan cleanup so cleanup never sees an import's uncommitted files. */
  private val storageLock = Mutex()

  private val deleteListeners = CopyOnWriteArrayList<suspend (bookId: String) -> Unit>()

  private val replaceListeners = CopyOnWriteArrayList<suspend (bookId: String, replacedAt: Long) -> Unit>()

  /**
   * Calls [listener] after every [delete], whichever screen asked for it, so state kept for the
   * book elsewhere (open documents, page text, translations) is dropped in one place.
   */
  fun addDeleteListener(listener: suspend (bookId: String) -> Unit) {
    deleteListeners += listener
  }

  /**
   * Calls [listener] after every successful [replaceScanFile], once the new file and its row are
   * stored, so state kept for the old file elsewhere (open documents, page text sources) is dropped.
   * `replacedAt` is the [System.nanoTime] taken once the new file is in place: a document whose
   * opening started after it reads the new file, and one that started before it may hold the old
   * file, including an opening that overlapped the move.
   */
  fun addReplaceListener(listener: suspend (bookId: String, replacedAt: Long) -> Unit) {
    replaceListeners += listener
  }

  init {
    // Relocking, or forgetting a deleted book, ends the unlock; the text read from the copy goes with it.
    unlocks?.addChangeListener { bookId -> if (!unlocks.isUnlocked(bookId)) withContext(NonCancellable) { dropCachedText(bookId) } }
  }

  /** Deletes the page text and translations cached for [bookId]. */
  private suspend fun dropCachedText(bookId: String) {
    db.withTransaction {
      db.pageTextDao().deleteForBook(bookId)
      db.segmentTranslationDao().deleteForBook(bookId)
    }
  }

  private val importListeners = CopyOnWriteArrayList<() -> Unit>()

  /**
   * Calls [listener] after every [import] that added a book, scan exports included, so work that
   * follows a new book, such as the cache cleanup, is scheduled in one place.
   */
  fun addImportListener(listener: () -> Unit) {
    importListeners += listener
  }

  /**
   * Imports run one at a time and never overlap [cleanupOrphans].
   *
   * Copies the stream into the library, rejecting non-PDFs, unreadable files and content that is
   * already present. A file that needs a password is [ImportResult.PasswordProtected] without
   * [password] and [ImportResult.WrongPassword] with one that does not open it. With the right
   * password the encrypted file is stored and the book stays unlocked for this process.
   *
   * The copy loop checks for cancellation between buffers, so cancelling the caller stops the
   * import within one buffer read of a blocking stream. Every exit path removes the files that
   * are not referenced by a committed row.
   */
  suspend fun import(
    openStream: () -> InputStream,
    displayName: String?,
    sizeHintBytes: Long?,
    fallbackTitle: String,
    password: String? = null,
  ): ImportResult =
    withContext(ioDispatcher) {
      storageLock.withLock { importLocked(openStream, displayName, sizeHintBytes, fallbackTitle, password) }
    }.also { result -> if (result is ImportResult.Imported) importListeners.forEach { it() } }

  private suspend fun importLocked(
    openStream: () -> InputStream,
    displayName: String?,
    sizeHintBytes: Long?,
    fallbackTitle: String,
    password: String?,
  ): ImportResult {
    // usableSpace is 0 for a path that does not exist yet, so the directory is created first.
    booksDir.mkdirs()
    // A declared size over the limit is refused before a byte is copied, and before the space
    // check: freeing space would not make such a file importable.
    if (sizeHintBytes != null && sizeHintBytes > importLimitBytes) return ImportResult.TooLarge
    if (sizeHintBytes != null && booksDir.usableSpace < sizeHintBytes + MIN_FREE_BYTES) {
      return ImportResult.InsufficientStorage
    }
    val id = UUID.randomUUID().toString()
    val tmp = File(booksDir, "$TMP_PREFIX$id.pdf")
    val pdf = File(booksDir, "$id.pdf")
    val cover = File(booksDir, "$id$COVER_SUFFIX")
    var committed = false
    // The decrypted copy of a password-protected file; it goes to [unlocks] once the book is stored.
    var copy: UnlockedPdf? = null
    // The opened document, kept for the cover drawn once the book is stored.
    var coverDocument: PdfDocumentHandle? = null
    return try {
      val sha =
        when (val copied = copyAndHash(openStream, tmp)) {
          is Copy.NotPdf -> return ImportResult.NotPdf
          is Copy.TooLarge -> return ImportResult.TooLarge
          is Copy.Done -> copied.sha256
        }
      bookDao.findBySha256(sha)?.let { return ImportResult.AlreadyInLibrary(it.id) }

      var pageCount = 0
      var metadataTitle: String? = null
      var readable = tmp
      var opened = opener.open(tmp)
      if (opened is PdfOpenResult.PasswordProtected) {
        if (password == null || unlocker == null || unlocks == null) return ImportResult.PasswordProtected
        when (val unlocked = unlocker.unlock(tmp, password)) {
          is UnlockResult.WrongPassword -> return ImportResult.WrongPassword
          is UnlockResult.Failed -> return ImportResult.Unreadable
          is UnlockResult.Unlocked -> {
            copy = unlocked.pdf
            readable = unlocked.pdf.path
            opened = opener.open(readable)
          }
        }
      }
      when (opened) {
        is PdfOpenResult.PasswordProtected, is PdfOpenResult.Unreadable, is PdfOpenResult.Empty -> return ImportResult.Unreadable
        is PdfOpenResult.Opened -> {
          val document = opened.document
          coverDocument = document
          pageCount = document.pageCount
          // A title that is not ready in time is left out; the book is added without it.
          val titleStep = importSteps.async { documentTitle(readable) }
          metadataTitle = withTimeoutOrNull(importStepTimeoutMs) { titleStep.await() }
        }
      }

      if (!tmp.renameTo(pdf)) throw IOException("Cannot move ${tmp.name} to ${pdf.name}")
      val book =
        BookEntity(
          id = id,
          title = importTitle(metadataTitle, displayName, fallbackTitle),
          fileName = pdf.name,
          sha256 = sha,
          fileSizeBytes = pdf.length(),
          pageCount = pageCount,
          addedAt = clock(),
          lastOpenedAt = null,
          coverFileName = null,
        )
      try {
        // A cancelled caller must not abandon an insert that may already have committed.
        withContext(NonCancellable) {
          bookDao.insert(book)
          committed = true
          // A cover drawn from the decrypted copy would show the locked book's page without the password.
          val locked = copy != null
          copy?.let { unlocks?.adopt(id, it) }
          copy = null
          coverDocument?.let { if (locked) it.close() else startCover(id, it, cover) }
          coverDocument = null
        }
      } catch (e: SQLiteConstraintException) {
        // The same content is already stored; the lock makes this a defensive path only.
        bookDao.findBySha256(sha)?.let { return ImportResult.AlreadyInLibrary(it.id) }
        throw e
      }
      ImportResult.Imported(id, manyPages = pageCount > PAGE_WARN_COUNT)
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      if (isOutOfSpace(e)) ImportResult.InsufficientStorage else ImportResult.Failed(e)
    } catch (e: Exception) {
      ImportResult.Failed(e)
    } finally {
      tmp.delete()
      copy?.close()
      coverDocument?.close()
      if (!committed) {
        pdf.delete()
        cover.delete()
      }
    }
  }

  /**
   * Imports the PDF a scan export wrote at [pdf] and marks the new book as made from a scan
   * ([origin], [originMeta]). Content that is already in the library is reported as
   * [ImportResult.AlreadyInLibrary] and that book keeps its own origin. [title] is used when the
   * PDF carries no title of its own.
   */
  suspend fun importScan(
    pdf: File,
    title: String,
    origin: BookOrigin,
    originMeta: String,
  ): ImportResult {
    val result = import(openStream = { pdf.inputStream() }, displayName = null, sizeHintBytes = pdf.length(), fallbackTitle = title)
    if (result is ImportResult.Imported) {
      withContext(NonCancellable) { bookDao.setOrigin(result.bookId, origin.dbValue, originMeta) }
    }
    return result
  }

  /**
   * The book that [importScan] made from scan session [sessionId], or null. A session normally
   * links its book itself; this finds a book whose import finished just before the process ended.
   */
  suspend fun scanBook(sessionId: String): BookEntity? =
    bookDao.scanBooksMentioning(sessionId).firstOrNull { book ->
      val meta = book.originMeta ?: return@firstOrNull false
      try {
        JSONObject(meta).optString("sessionId") == sessionId
      } catch (e: JSONException) {
        false
      }
    }

  /**
   * Directory of the scan originals kept with book [bookId]. It lies under the books directory,
   * so the backup rules that exclude `books/` keep these photos on the device too, and [delete]
   * removes it with the book.
   */
  fun originalsDir(bookId: String): File = File(booksDir, bookId + ScanFiles.ORIGINALS_SUFFIX)

  /** Reads name and size from the content resolver and imports the document at [uri]. */
  suspend fun importUri(
    context: Context,
    uri: Uri,
    fallbackTitle: String,
    password: String? = null,
  ): ImportResult {
    val resolver = context.contentResolver
    var name: String? = null
    var size: Long? = null
    withContext(ioDispatcher) {
      runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
          if (c.moveToFirst()) {
            val nameIndex = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = c.getColumnIndex(OpenableColumns.SIZE)
            if (nameIndex >= 0 && !c.isNull(nameIndex)) name = c.getString(nameIndex)
            if (sizeIndex >= 0 && !c.isNull(sizeIndex)) size = c.getLong(sizeIndex).takeIf { it >= 0 }
          }
        }
      }
    }
    return import(
      openStream = { resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString()) },
      displayName = name,
      sizeHintBytes = size,
      fallbackTitle = fallbackTitle,
      password = password,
    )
  }

  fun observeBooks(): Flow<List<BookWithPosition>> = bookDao.observeAll()

  suspend fun book(id: String): BookEntity? = bookDao.getById(id)

  /** Gives the book the title [title], trimmed; a blank title leaves the book unchanged. */
  suspend fun rename(
    id: String,
    title: String,
  ) {
    val trimmed = title.trim()
    if (trimmed.isNotEmpty()) bookDao.rename(id, trimmed)
  }

  /**
   * The book's row as it changes, null once the book is deleted. A new `textRevision` means the
   * file was replaced in place and a reader of the old file should reopen it.
   */
  fun observeBook(id: String): Flow<BookEntity?> = bookDao.observeById(id)

  /**
   * Records an in-place replacement of [bookId]'s file ([sha256], [size] bytes, [pageCount]
   * pages) and deletes the book's stored page text in one transaction, so text extracted from the
   * old file is never read against the new `textRevision`. Reading positions and bookmarks are
   * kept. Returns false when the book does not exist; nothing is changed then.
   */
  suspend fun replaceFileClearingText(
    bookId: String,
    sha256: String,
    size: Long,
    pageCount: Int,
  ): Boolean =
    db.withTransaction {
      val replaced = bookDao.replaceFile(bookId, sha256, size, pageCount) == 1
      if (replaced) db.pageTextDao().deleteForBook(bookId)
      replaced
    }

  /**
   * Replaces the file of book [bookId] with [tempFile], a PDF the app wrote again from the book's
   * scan, keeping the book's id, title, file name, reading position and bookmarks.
   *
   * Under the storage lock the free space is checked first: room for [tempFile] and the old file
   * again, as both may be copied, or the replacement fails as out of space before anything is
   * written. Then the new file is hashed, opened for its page count, copied next to the
   * book when it lies elsewhere, and synced, and the old file gets a second name (a hard link, or a
   * copy where links are not possible). One database transaction then records the new hash, size
   * and page count (incrementing `textRevision`), sets [originMeta] when given, moves the reading
   * position and bookmarks to the pages that now show the same scan pages, deletes the book's stored
   * page text and translations, and as its last step renames the new file over the old one. When
   * the transaction fails, the rename included, or its commit fails after the rename, the old file
   * is put back from its second name, so the old file and row stay as they were. Only a process
   * death between the rename and the commit leaves the new file under the old row. The cover is
   * drawn again, then the replace listeners run. [tempFile] is consumed in every case.
   */
  suspend fun replaceScanFile(
    bookId: String,
    tempFile: File,
    originMeta: String? = null,
  ): ReplaceResult {
    var replacedAt = 0L
    val result =
      withContext(ioDispatcher) {
        storageLock.withLock { replaceLocked(bookId, tempFile, originMeta) { replacedAt = it } }
      }
    if (result == ReplaceResult.Replaced) {
      withContext(NonCancellable + ioDispatcher) { replaceListeners.forEach { it(bookId, replacedAt) } }
    }
    return result
  }

  private suspend fun replaceLocked(
    bookId: String,
    tempFile: File,
    originMeta: String?,
    onRenamed: (Long) -> Unit,
  ): ReplaceResult {
    val staged = File(booksDir, "$TMP_PREFIX${bookId}_replace.pdf")
    val previous = File(booksDir, "$TMP_PREFIX${bookId}_previous.pdf")
    return try {
      val book = bookDao.getById(bookId) ?: return ReplaceResult.NotFound
      // The staged copy and the old file's second name may both be full copies (Android refuses
      // hard links in app storage), so their room is checked before a byte is written.
      val needed = tempFile.length() + bookFile(book).length() + MIN_FREE_BYTES
      if (booksDir.usableSpace < needed) throw IOException("ENOSPC: $needed bytes needed to replace the book file")
      val sha =
        when (val copied = copyAndHash({ tempFile.inputStream() }, staged)) {
          is Copy.Done -> copied.sha256
          else -> return ReplaceResult.Unreadable
        }
      val pageCount =
        when (val opened = opener.open(staged)) {
          is PdfOpenResult.Opened -> opened.document.use { it.pageCount }
          else -> return ReplaceResult.Unreadable
        }
      if (pageCount <= 0) return ReplaceResult.Unreadable
      RandomAccessFile(staged, "rw").use { it.fd.sync() }
      val target = bookFile(book)
      previous.delete()
      keepPrevious(target, previous)
      val replaced =
        withContext(NonCancellable) {
          try {
            db.withTransaction {
              if (bookDao.replaceFile(bookId, sha, staged.length(), pageCount) != 1) return@withTransaction false
              if (originMeta != null) bookDao.setOrigin(bookId, book.origin, originMeta)
              movePlaces(bookId, book.originMeta, originMeta, pageCount)
              db.pageTextDao().deleteForBook(bookId)
              db.segmentTranslationDao().deleteForBook(bookId)
              // Last, so a failed rename rolls the row back and the old file stays.
              if (!renameFile(staged, target)) throw IOException("Cannot move the new file into place")
              onRenamed(System.nanoTime())
              true
            }
          } catch (e: Exception) {
            // The row rolled back; a new file already moved into place goes back to the old one.
            if (!staged.exists() && previous.isFile && !previous.renameTo(target)) {
              Log.e(TAG, "Old file of $bookId could not be put back")
            }
            throw e
          }
        }
      if (!replaced) return ReplaceResult.NotFound
      // Every replace draws a new cover, also while the import's cover is still being drawn: the
      // newest render wins, so the library never ends up with the old file's first page. Until the
      // new cover is stored, or if it misses its time limit, the previous one stays.
      val cover = File(booksDir, "$bookId$COVER_SUFFIX")
      val started =
        when (val opened = opener.open(target)) {
          is PdfOpenResult.Opened -> startCover(bookId, opened.document, cover)
          else -> false
        }
      if (!started) {
        // No cover of the new file is coming; the placeholder shows instead of the old file's page.
        bookDao.setCover(bookId, null)
        cover.delete()
      }
      ReplaceResult.Replaced
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Book file of $bookId was not replaced: ${e.javaClass.simpleName}")
      ReplaceResult.Failed(e)
    } finally {
      staged.delete()
      previous.delete()
      tempFile.delete()
    }
  }

  /** Gives [file] the second name [previous]: a hard link, or a copy where links fail. */
  private fun keepPrevious(
    file: File,
    previous: File,
  ) {
    try {
      Os.link(file.path, previous.path)
      if (previous.isFile) return
    } catch (e: ErrnoException) {
      Log.i(TAG, "Hard link refused (${e.errno}); copying the old file")
    } catch (e: RuntimeException) {
      // Unit tests run without the platform's Os implementation.
      Log.i(TAG, "Hard link unavailable; copying the old file")
    }
    file.copyTo(previous, overwrite = true)
  }

  /**
   * Moves the reading position and bookmarks of [bookId] from the pages of its old file
   * ([oldMeta]) to the pages of the new one ([newMeta]) that show the same scan pages: a Text page
   * whose corrected text runs over more or fewer pages shifts every later page. A page neither
   * data describes keeps its number within [pageCount]. The narration sentence is dropped when its
   * page moves, as the page text it named is gone.
   */
  private suspend fun movePlaces(
    bookId: String,
    oldMeta: String?,
    newMeta: String?,
    pageCount: Int,
  ) {
    val old = ScanOriginMeta.decode(oldMeta)
    val new = ScanOriginMeta.decode(newMeta)
    val last = (pageCount - 1).coerceAtLeast(0)
    val place: (Int) -> Int = { page ->
      val moved = if (old != null && new != null) new.pageFor(old, page) else null
      (moved ?: page).coerceIn(0, last)
    }
    val positions = db.readingPositionDao()
    positions.get(bookId)?.let { position ->
      val page = place(position.pageIndex)
      if (page != position.pageIndex) {
        positions.upsert(position.copy(pageIndex = page, segmentId = null, updatedAt = clock()))
      }
    }
    val bookmarks = db.bookmarkDao()
    val marks = bookmarks.list(bookId)
    if (marks.any { place(it.pageIndex) != it.pageIndex }) {
      bookmarks.deleteForBook(bookId)
      marks.forEach { bookmarks.add(it.copy(id = 0, pageIndex = place(it.pageIndex))) }
    }
  }

  fun bookFile(book: BookEntity): File = File(booksDir, book.fileName)

  fun coverFile(book: BookEntity): File? = book.coverFileName?.let { File(booksDir, it) }

  /**
   * The file every reader of the book's content opens: the decrypted copy while a
   * password-protected book is unlocked, else the stored file. Writing, measuring and deleting the
   * book's file use [bookFile].
   */
  fun readableFile(book: BookEntity): File = unlocks?.path(book.id) ?: bookFile(book)

  /** Opens the book's PDF; an unknown book or a missing file is [PdfOpenResult.Unreadable]. */
  suspend fun open(bookId: String): PdfOpenResult {
    val book = bookDao.getById(bookId) ?: return PdfOpenResult.Unreadable
    if (!bookFile(book).isFile) return PdfOpenResult.Unreadable
    return opener.open(readableFile(book))
  }

  /**
   * Opens the password-protected book [bookId] with [password] for this process. The password is
   * used once and not kept. An unknown book, a missing file or a copy that cannot be made is
   * [UnlockResult.Failed].
   */
  suspend fun unlock(
    bookId: String,
    password: String,
  ): UnlockResult {
    val book = bookDao.getById(bookId) ?: return UnlockResult.Failed
    val file = bookFile(book)
    if (unlocker == null || unlocks == null || !file.isFile) return UnlockResult.Failed
    val result = withContext(ioDispatcher) { unlocker.unlock(file, password) }
    if (result is UnlockResult.Unlocked) unlocks.adopt(bookId, result.pdf)
    return result
  }

  /** Ends this process's access to the unlocked book [bookId]; opening it asks for the password again. */
  suspend fun relock(bookId: String) {
    unlocks?.relock(bookId)
  }

  // Whether a file needs a password depends only on its content, so the answer is kept per hash.
  private val lockedBySha = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

  /** The books of [books] whose file opens only with a password. A file that cannot be read counts as not locked. */
  suspend fun lockedBookIds(books: List<BookEntity>): Set<String> {
    val check = unlocker ?: return emptySet()
    return withContext(ioDispatcher) {
      books
        .filter { book ->
          lockedBySha.getOrPut(book.sha256) {
            val file = bookFile(book)
            file.isFile && runCatching { check.needsPassword(file) }.getOrDefault(false)
          }
        }.mapTo(HashSet()) { it.id }
    }
  }

  suspend fun markOpened(bookId: String) = bookDao.markOpened(bookId, clock())

  /**
   * Stores the page position and keeps any sentence position already saved for the book. A write
   * that fails on a full disk is tried again a few times before the error reaches the caller.
   */
  suspend fun savePosition(
    bookId: String,
    pageIndex: Int,
    pageOffsetFraction: Float,
  ) = retryOnDiskFull {
    db.withTransaction {
      val segmentId = db.readingPositionDao().get(bookId)?.segmentId
      db.readingPositionDao().upsert(
        ReadingPositionEntity(bookId, pageIndex, pageOffsetFraction, segmentId, clock()),
      )
    }
  }

  /**
   * Stores [segmentId] on [pageIndex] as the narration position of [bookId] in one transaction.
   * The reader's offset within the page is kept while the page stays the same and reset to the
   * top of the page when narration moves to another page. Nothing is written once the book is no longer in the
   * library, so a deleted book never gets a position back. A database error is logged, not
   * thrown: losing one position must not stop narration.
   */
  suspend fun saveNarrationPosition(
    bookId: String,
    pageIndex: Int,
    segmentId: String,
  ) {
    try {
      db.withTransaction {
        if (bookDao.getById(bookId) != null) {
          val offset = db.readingPositionDao().get(bookId)?.takeIf { it.pageIndex == pageIndex }?.pageOffsetFraction ?: 0f
          db.readingPositionDao().upsert(ReadingPositionEntity(bookId, pageIndex, offset, segmentId, clock()))
        }
      }
    } catch (e: SQLiteException) {
      Log.w(TAG, "Narration position of book $bookId was not saved", e)
    }
  }

  suspend fun position(bookId: String): ReadingPositionEntity? = db.readingPositionDao().get(bookId)

  fun observeBookmarks(bookId: String): Flow<List<BookmarkEntity>> = db.bookmarkDao().observe(bookId)

  /** Adds the bookmark when absent, removes it otherwise. Returns true when it was added. */
  suspend fun toggleBookmark(
    bookId: String,
    pageIndex: Int,
  ): Boolean =
    db.withTransaction {
      val dao = db.bookmarkDao()
      val exists = dao.exists(bookId, pageIndex)
      if (exists) {
        dao.remove(bookId, pageIndex)
      } else {
        dao.add(BookmarkEntity(bookId = bookId, pageIndex = pageIndex, createdAt = clock()))
      }
      !exists
    }

  /**
   * Removes the row first so a failure never leaves a row pointing at deleted files, then tells
   * the delete listeners. Once the row is gone the listeners run even when the caller leaves.
   */
  suspend fun delete(bookId: String) {
    val book = bookDao.getById(bookId) ?: return
    bookDao.deleteById(bookId)
    withContext(NonCancellable + ioDispatcher) {
      unlocks?.forget(bookId)
      bookFile(book).delete()
      // Originals kept from a scan belong to the book and go with it.
      originalsDir(book.id).deleteRecursively()
      deleteListeners.forEach { it(bookId) }
      // By name and under the lock covers are stored with: a cover stored after the row was read
      // above is removed too, and one stored later sees the row gone and is not written.
      storageLock.withLock {
        coverFile(book)?.delete()
        File(booksDir, "$bookId$COVER_SUFFIX").delete()
      }
    }
  }

  /**
   * Deletes interrupted-import leftovers, files that no row references and kept-originals
   * directories ([originalsDir]) of books that no longer exist. A password-protected book that is
   * not unlocked loses its cover and its cached page text and translations: they hold its content
   * in plain form, left by a process that ended while the book was open or by an earlier version.
   * It holds the same lock as [import], so it never removes the files of an import that is in progress.
   */
  suspend fun cleanupOrphans() {
    storageLock.withLock {
      val stored = bookDao.observeAll().first().map { it.book }
      val locked = lockedBookIds(stored.filterNot { unlocks?.isUnlocked(it.id) == true })
      for (bookId in locked) {
        bookDao.setCover(bookId, null)
        withContext(ioDispatcher) { File(booksDir, "$bookId$COVER_SUFFIX").delete() }
        dropCachedText(bookId)
      }
      val books = if (locked.isEmpty()) stored else bookDao.observeAll().first().map { it.book }
      val referenced = books.flatMap { listOfNotNull(it.fileName, it.coverFileName) }.toSet()
      val bookIds = books.mapTo(HashSet()) { it.id }
      withContext(ioDispatcher) {
        booksDir.listFiles()?.forEach { file ->
          val name = file.name
          if (file.isDirectory) {
            if (name.endsWith(ScanFiles.ORIGINALS_SUFFIX) && name.removeSuffix(ScanFiles.ORIGINALS_SUFFIX) !in bookIds) {
              file.deleteRecursively()
            }
            return@forEach
          }
          val orphan =
            name.startsWith(TMP_PREFIX) ||
              ((name.endsWith(".pdf") || name.endsWith(COVER_SUFFIX)) && name !in referenced)
          if (orphan) file.delete()
        }
      }
    }
  }

  private sealed interface Copy {
    data class Done(
      val sha256: String,
    ) : Copy

    data object NotPdf : Copy

    data object TooLarge : Copy
  }

  private suspend fun copyAndHash(
    openStream: () -> InputStream,
    target: File,
  ): Copy {
    val digest = MessageDigest.getInstance("SHA-256")
    DigestInputStream(openStream(), digest).use { input ->
      target.outputStream().use { output ->
        val head = ByteArray(HEAD_BYTES)
        var headLength = 0
        while (headLength < head.size) {
          val n = input.read(head, headLength, head.size - headLength)
          if (n < 0) break
          headLength += n
        }
        if (!String(head, 0, headLength, Charsets.ISO_8859_1).contains(PDF_MAGIC)) return Copy.NotPdf
        output.write(head, 0, headLength)
        var copied = headLength.toLong()
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
          currentCoroutineContext().ensureActive()
          val n = input.read(buffer)
          if (n < 0) break
          copied += n
          // A stream without a declared size stops at the limit; the partial copy is deleted.
          if (copied > importLimitBytes) return Copy.TooLarge
          output.write(buffer, 0, n)
        }
      }
    }
    return Copy.Done(digest.digest().joinToString("") { "%02x".format(it) })
  }

  /** Waits until every cover started so far is stored or given up. */
  internal suspend fun awaitCovers() {
    coverJobs.children.toList().joinAll()
  }

  /** Raises [bookId]'s cover generation by one atomically; ConcurrentHashMap.merge needs API 24. */
  private fun nextCoverGeneration(bookId: String): Long {
    while (true) {
      val current = coverGenerations.putIfAbsent(bookId, 1L) ?: return 1L
      if (coverGenerations.replace(bookId, current, current + 1)) return current + 1
    }
  }

  /**
   * Draws page 0 of [document] in the background, stores it as [target] and names it in the book's
   * row. The render owns [document] and closes it when its native call returns,
   * which may be after [coverTimeoutMs]; a picture that arrives late is dropped. Storing runs under
   * [storageLock], so [cleanupOrphans] never sees a cover written but not yet named in its row.
   *
   * Only the newest cover started for a book is stored, so an older render that returns last never
   * overwrites a newer picture, and nothing is stored for a book that no longer exists. While a
   * render that missed its limit still runs, no new one starts: a page that never returns holds a
   * thread and the file, and each further import would add one. A skipped cover still counts as the
   * newest, so an older render of the book stores nothing either. False when the cover was skipped.
   */
  private fun startCover(
    bookId: String,
    document: PdfDocumentHandle,
    target: File,
  ): Boolean {
    val generation = nextCoverGeneration(bookId)
    if (stuckCovers.get() >= MAX_STUCK_COVERS) {
      document.close()
      Log.w(TAG, "Cover of $bookId skipped: an earlier cover render has not returned")
      return false
    }
    // RUNNING, then STUCK once the limit passes, then DONE when the native call has returned.
    val state = AtomicInteger(COVER_RUNNING)
    val render =
      importSteps.async {
        document.use {
          try {
            it.renderPage(0, COVER_WIDTH_PX)
          } finally {
            if (state.getAndSet(COVER_DONE) == COVER_STUCK) stuckCovers.decrementAndGet()
          }
        }
      }
    coverScope.launch {
      val bitmap =
        try {
          withTimeoutOrNull(coverTimeoutMs) { render.await() }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Throwable) {
          null
        }
      if (bitmap == null) {
        if (state.compareAndSet(COVER_RUNNING, COVER_STUCK)) stuckCovers.incrementAndGet()
        // A picture that arrives after the limit is left to the garbage collector.
        return@launch
      }
      try {
        storageLock.withLock {
          if (coverGenerations[bookId] != generation) return@withLock
          if (bookDao.getById(bookId) == null) return@withLock
          if (!writeCover(bitmap, target)) return@withLock
          if (bookDao.setCover(bookId, target.name) == 0) target.delete()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // A cover that cannot be stored leaves the placeholder; the book itself is unaffected.
        Log.w(TAG, "Cover of $bookId was not stored: ${e.javaClass.simpleName}")
      } finally {
        bitmap.recycle()
      }
    }
    return true
  }

  /**
   * Writes [bitmap] to [target] as PNG of at most [COVER_MAX_BYTES], scaling the picture down until
   * it fits. The file appears whole or not at all. False when even the smallest picture is too large.
   */
  private fun writeCover(
    bitmap: Bitmap,
    target: File,
  ): Boolean {
    var picture = bitmap
    try {
      while (true) {
        val png = ByteArrayOutputStream()
        check(picture.compress(Bitmap.CompressFormat.PNG, 100, png))
        if (png.size() <= COVER_MAX_BYTES) {
          val tmp = File(booksDir, "$TMP_PREFIX${target.name}")
          tmp.writeBytes(png.toByteArray())
          if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("Cannot move the cover into place")
          }
          return true
        }
        val width = (picture.width * COVER_SHRINK).roundToInt()
        if (width < COVER_MIN_WIDTH_PX) return false
        val height = (picture.height.toLong() * width / picture.width).toInt().coerceAtLeast(1)
        val smaller = Bitmap.createScaledBitmap(picture, width, height, true)
        if (picture !== bitmap) picture.recycle()
        picture = smaller
      }
    } finally {
      if (picture !== bitmap) picture.recycle()
    }
  }

  private fun isOutOfSpace(e: IOException): Boolean = e.message?.contains("ENOSPC") == true || booksDir.usableSpace == 0L

  companion object {
    private const val TAG = "LibraryRepository"
    private const val TMP_PREFIX = "tmp_"
    private const val COVER_SUFFIX = "_cover.png"

    // At most this many cover renders may be stuck past their limit before new covers are skipped.
    private const val MAX_STUCK_COVERS = 1
    private const val COVER_RUNNING = 0
    private const val COVER_STUCK = 1
    private const val COVER_DONE = 2
    private const val PDF_MAGIC = "%PDF-"
    private const val HEAD_BYTES = 1024
    private const val BUFFER_BYTES = 64 * 1024

    /** Each try at a cover over [COVER_MAX_BYTES] is this much narrower than the one before. */
    private const val COVER_SHRINK = 0.7f

    /** Narrowest cover worth keeping; below it the placeholder says more. */
    private const val COVER_MIN_WIDTH_PX = 48

    /** Storage left free after any write the app plans, so the system and other apps keep working. */
    internal const val MIN_FREE_BYTES = 50L * 1024 * 1024
  }
}
