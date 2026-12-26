package dev.davidv.translator.library.pdf

import android.graphics.Bitmap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One open document per book, shared by the reader and background text work, so a book is never
 * held by two platform renderers at once.
 *
 * [acquire] returns a lease that behaves like the document. Closing the lease is the release: the
 * document itself closes when its last lease closes, and the next [acquire] opens it again.
 */
class SharedDocuments(
  private val open: suspend (bookId: String) -> PdfOpenResult,
) {
  private class Entry(
    val document: PdfDocumentHandle,
    val openedAt: Long,
  ) {
    var leases = 0
  }

  private val lock = Any()
  private val entries = HashMap<String, Entry>()

  // Serializes opening per book, so two callers asking for the same closed book open it once
  // while other books open independently.
  private val opening = HashMap<String, Mutex>()

  /** The book's document as a new lease, or the reason it could not be opened. */
  suspend fun acquire(bookId: String): PdfOpenResult {
    leaseExisting(bookId)?.let { return PdfOpenResult.Opened(it) }
    val bookLock = synchronized(lock) { opening.getOrPut(bookId) { Mutex() } }
    return bookLock.withLock {
      leaseExisting(bookId)?.let { return@withLock PdfOpenResult.Opened(it) }
      val openedAt = System.nanoTime()
      when (val result = open(bookId)) {
        is PdfOpenResult.Opened -> {
          val entry = Entry(result.document, openedAt).apply { leases = 1 }
          synchronized(lock) { entries[bookId] = entry }
          PdfOpenResult.Opened(Lease(bookId, entry))
        }
        else -> result
      }
    }
  }

  /**
   * Makes the next [acquire] of [bookId] open the book's file again, for a file that was in place
   * at [replacedAt] ([System.nanoTime], taken after the move). A document whose opening started
   * before that time is forgotten, an opening that overlapped the move included; one started later
   * reads the new file and stays shared. Leases already taken keep the document they have; it
   * closes when the last of them is released.
   */
  fun forget(
    bookId: String,
    replacedAt: Long,
  ) {
    synchronized(lock) {
      val entry = entries[bookId] ?: return
      if (entry.openedAt < replacedAt) entries.remove(bookId)
    }
  }

  /**
   * Makes the next [acquire] of [bookId] open the book's file again when [lease] still holds the
   * shared document; a document opened since, after the file was replaced, stays shared.
   */
  fun forget(
    bookId: String,
    lease: PdfDocumentHandle,
  ) {
    synchronized(lock) {
      val entry = entries[bookId] ?: return
      if ((lease as? Lease)?.holds(entry) == true) entries.remove(bookId)
    }
  }

  /** Number of books with an open document. */
  fun openCount(): Int = synchronized(lock) { entries.size }

  /** Ids of the books with an open document: read in the reader, narrated or read by text work. */
  fun openBookIds(): Set<String> = synchronized(lock) { entries.keys.toSet() }

  private fun leaseExisting(bookId: String): Lease? =
    synchronized(lock) {
      val entry = entries[bookId] ?: return null
      entry.leases++
      Lease(bookId, entry)
    }

  private fun release(
    bookId: String,
    entry: Entry,
  ) {
    val last =
      synchronized(lock) {
        entry.leases--
        val done = entry.leases == 0
        if (done && entries[bookId] === entry) entries.remove(bookId)
        done
      }
    if (last) entry.document.close()
  }

  /**
   * A share of an open document; [close] releases this share exactly once. It overrides every
   * member of [PdfDocumentHandle], those with a default body included, so no call stops at the
   * lease.
   */
  private inner class Lease(
    private val bookId: String,
    private val entry: Entry,
  ) : PdfDocumentHandle {
    private val closed = AtomicBoolean(false)

    fun holds(shared: Entry): Boolean = entry === shared

    override val pageCount: Int get() = entry.document.pageCount

    override val pageSizes: List<PdfPageSize> get() = entry.document.pageSizes

    override suspend fun renderPage(
      pageIndex: Int,
      widthPx: Int,
    ): Bitmap {
      check(!closed.get()) { "Document is closed" }
      return entry.document.renderPage(pageIndex, widthPx)
    }

    override suspend fun renderPage(
      pageIndex: Int,
      widthPx: Int,
      kind: RenderKind,
      visible: Boolean,
    ): Bitmap {
      check(!closed.get()) { "Document is closed" }
      return entry.document.renderPage(pageIndex, widthPx, kind, visible)
    }

    override suspend fun renderRegion(
      pageIndex: Int,
      region: PageRegion,
      outWidthPx: Int,
      outHeightPx: Int,
    ): Bitmap {
      check(!closed.get()) { "Document is closed" }
      return entry.document.renderRegion(pageIndex, region, outWidthPx, outHeightPx)
    }

    // A closed lease no longer speaks for the document, so its late renders are left to the
    // leases still open.
    override fun forgetLateRender(
      pageIndex: Int,
      widthPx: Int,
    ) {
      if (!closed.get()) entry.document.forgetLateRender(pageIndex, widthPx)
    }

    override fun close() {
      if (closed.compareAndSet(false, true)) release(bookId, entry)
    }
  }
}
