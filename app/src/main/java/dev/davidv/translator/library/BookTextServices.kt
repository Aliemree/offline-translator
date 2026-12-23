package dev.davidv.translator.library

import dev.davidv.translator.library.data.PageTextDao
import dev.davidv.translator.library.pdf.DocumentKeeper
import dev.davidv.translator.library.pdf.DocumentUnavailableException
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.SharedDocuments
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageTextSource
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope

/**
 * Application-wide book text services. The reader and background work share one [heavyWork]
 * queue, one open document per book ([documents]) and one [PageTextSource] per book, so no
 * screen builds its own and two heavy jobs never run together.
 */
class BookTextServices(
  private val library: LibraryRepository,
  private val engine: BookEngine,
  private val pageTextDao: PageTextDao,
  private val ocrModels: () -> OcrModelPaths?,
  scope: CoroutineScope,
  val heavyWork: HeavyWorkQueue = HeavyWorkQueue(),
) {
  val documents = SharedDocuments(library::open)

  // Background renders reuse one lease per book and release it after a short idle time.
  private val keeper = DocumentKeeper(documents, scope)

  private val lock = Any()
  private val sources = HashMap<String, CompletableDeferred<PageTextSource>>()

  /**
   * The page text source of [bookId]. Books are set up independently: opening one book to read
   * its page sizes never delays another.
   *
   * @throws PageExtractionException when the book is unknown or its PDF cannot be opened.
   */
  suspend fun pageTextSource(bookId: String): PageTextSource {
    val (source, owner) =
      synchronized(lock) {
        sources[bookId]?.let { it to false }
          ?: CompletableDeferred<PageTextSource>().also { sources[bookId] = it }.let { it to true }
      }
    if (!owner) return source.await()
    try {
      return create(bookId).also { source.complete(it) }
    } catch (e: Throwable) {
      // A failed or cancelled setup is not kept; the next call tries again.
      synchronized(lock) { if (sources[bookId] === source) sources.remove(bookId) }
      source.completeExceptionally(e)
      throw e
    }
  }

  /** Forgets [bookId]'s page text source and releases its kept document; call when it is deleted. */
  suspend fun evict(bookId: String) {
    synchronized(lock) { sources.remove(bookId) }?.cancel()
    keeper.evict(bookId)
  }

  private suspend fun create(bookId: String): PageTextSource {
    val book = library.book(bookId) ?: throw PageExtractionException("book $bookId is not in the library")
    val sizes = withDocument(bookId) { it.pageSizes }
    return PageTextSource(
      bookId = bookId,
      bookFile = library.bookFile(book),
      rendererSizes = sizes,
      engine = engine,
      dao = pageTextDao,
      queue = heavyWork,
      render = { page, widthPx -> withDocument(bookId) { it.renderPage(page, widthPx) } },
      ocrModels = ocrModels,
    )
  }

  private suspend fun <T> withDocument(
    bookId: String,
    block: suspend (PdfDocumentHandle) -> T,
  ): T =
    try {
      keeper.use(bookId, block)
    } catch (e: DocumentUnavailableException) {
      throw PageExtractionException(e.message ?: "book $bookId could not be opened", e)
    }
}
