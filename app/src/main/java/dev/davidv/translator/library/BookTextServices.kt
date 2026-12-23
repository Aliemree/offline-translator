package dev.davidv.translator.library

import dev.davidv.translator.library.data.PageTextDao
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.SharedDocuments
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageTextSource
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
  val heavyWork: HeavyWorkQueue = HeavyWorkQueue(),
) {
  val documents = SharedDocuments(library::open)

  private val sourcesLock = Mutex()
  private val sources = HashMap<String, PageTextSource>()

  /**
   * The page text source of [bookId]. OCR renders through a lease on the shared document taken
   * for each page, so the book stays open only while a page is being rendered or read.
   *
   * @throws PageExtractionException when the book is unknown or its PDF cannot be opened.
   */
  suspend fun pageTextSource(bookId: String): PageTextSource =
    sourcesLock.withLock {
      sources[bookId]?.let { return@withLock it }
      val book = library.book(bookId) ?: throw PageExtractionException("book $bookId is not in the library")
      val sizes = withDocument(bookId) { it.pageSizes }
      PageTextSource(
        bookId = bookId,
        bookFile = library.bookFile(book),
        rendererSizes = sizes,
        engine = engine,
        dao = pageTextDao,
        queue = heavyWork,
        render = { page, widthPx -> withDocument(bookId) { it.renderPage(page, widthPx) } },
        ocrModels = ocrModels,
      ).also { sources[bookId] = it }
    }

  private suspend fun <T> withDocument(
    bookId: String,
    block: suspend (PdfDocumentHandle) -> T,
  ): T {
    val opened =
      documents.acquire(bookId) as? PdfOpenResult.Opened
        ?: throw PageExtractionException("book $bookId could not be opened")
    return opened.document.use { block(it) }
  }
}
