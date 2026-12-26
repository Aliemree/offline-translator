package dev.davidv.translator.library

import android.database.sqlite.SQLiteException
import android.os.SystemClock
import android.util.Log
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.PageTextDao
import dev.davidv.translator.library.data.SegmentTranslationDao
import dev.davidv.translator.library.ottoman.OttomanDetector
import dev.davidv.translator.library.ottoman.OttomanLexicon
import dev.davidv.translator.library.ottoman.OttomanPageReader
import dev.davidv.translator.library.ottoman.OttomanPipelineText
import dev.davidv.translator.library.ottoman.OttomanPrintedRecognizer
import dev.davidv.translator.library.ottoman.bookPagePipeline
import dev.davidv.translator.library.pdf.BookUnlocks
import dev.davidv.translator.library.pdf.DocumentKeeper
import dev.davidv.translator.library.pdf.DocumentUnavailableException
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.RenderKind
import dev.davidv.translator.library.pdf.SharedDocuments
import dev.davidv.translator.library.reader.SearchBookGoneException
import dev.davidv.translator.library.reader.TocModel
import dev.davidv.translator.library.reader.buildToc
import dev.davidv.translator.library.reader.unavailableToc
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.PrintedRecognizer
import dev.davidv.translator.library.scan.recognize.ScanOriginMeta
import dev.davidv.translator.library.scan.recognize.readerTextOn
import dev.davidv.translator.library.scan.recognize.recognizerVersionOf
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.BookOutlineEntry
import dev.davidv.translator.library.text.ChapterIndex
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.PageTextSource
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.watchedOutline
import dev.davidv.translator.library.text.watchedPageLayouts
import dev.davidv.translator.library.translate.BookLanguage
import dev.davidv.translator.library.translate.BookLanguageResolver
import dev.davidv.translator.library.translate.BookTextAccess
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.PagePipeline
import dev.davidv.translator.library.translate.PageSegments
import dev.davidv.translator.library.translate.TranslatedSegment
import dev.davidv.translator.library.translate.TranslationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import uniffi.bindings.CancelToken
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Application-wide book text services. The reader and background work share one [heavyWork]
 * queue, one open document per book ([documents]) and one [PageTextSource] and
 * [TranslationRepository] per book, so no screen builds its own and two heavy jobs never run
 * together.
 *
 * With [ottomanRecognizer] and [ottomanImageDir], pages of books in Ottoman Turkish go through the
 * text-layer gate and the Ottoman recognizer (see [PageTextSource]); the book's trust choice is
 * read from its settings. With [ottomanLexicon], the gate also checks the share of words the
 * installed lexicon pack knows; without a pack it does not. With [ottomanText] such a book's pipeline gives the sentences in the
 * book's Ottoman layer instead of translations and never touches the translation cache.
 */
class BookTextServices(
  private val library: LibraryRepository,
  private val engine: BookEngine,
  private val pageTextDao: PageTextDao,
  private val bookSettingsDao: BookSettingsDao,
  private val segmentTranslationDao: SegmentTranslationDao,
  private val ocrModels: () -> OcrModelPaths?,
  private val catalogLanguages: () -> Set<String>,
  private val scope: CoroutineScope,
  private val ottomanDetector: OttomanDetector? = null,
  val heavyWork: HeavyWorkQueue = HeavyWorkQueue(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val openGuard: OpenGuard? = null,
  private val ottomanRecognizer: PageRecognizer? = null,
  private val ottomanImageDir: File? = null,
  private val newCancelToken: () -> CancelToken = { CancelToken() },
  private val ottomanText: OttomanPipelineText? = null,
  unlocks: BookUnlocks? = null,
  private val ottomanLexicon: OttomanLexicon? = null,
  private val fixTurkishText: ((String) -> String)? = null,
) {
  val documents = SharedDocuments(library::open)

  // Background renders reuse one lease per book and release it after a short idle time.
  private val keeper = DocumentKeeper(documents, scope)

  // Sources are created in the application scope: a caller that leaves while the book opens
  // never cancels the setup other callers wait for.
  private val sources = SharedResults<String, PageTextSource>(scope)

  // One language resolution per book at a time. Its result, an unknown language included, is
  // kept for the session, so a book the detector cannot decide is not sampled again on every
  // open; a failure (no OCR pack) is not kept.
  private val languages = SharedResults<String, BookLanguage>(scope)

  // Chapter boundaries are read once per book; the outline of a stored file never changes.
  private val chapters = SharedResults<String, ChapterIndex>(scope)

  // One repository per book, so requests for the same page from the reader and from prefetch
  // find each other's queued jobs.
  private val translationLock = Any()
  private val translations = HashMap<String, TranslationRepository>()

  private val languageListeners = CopyOnWriteArrayList<suspend (bookId: String) -> Unit>()

  init {
    // Every delete path (library list, reader) goes through the repository, so a deleted book
    // never keeps its page text source, translations, language or open document here.
    library.addDeleteListener(::evict)
    // A file replaced in place (a scan written again after review) is read afresh: its page text
    // source, language, chapters and kept document belong to the old file.
    library.addReplaceListener { bookId, replacedAt ->
      documents.forget(bookId, replacedAt)
      evict(bookId)
    }
    // A password-protected book is read from its decrypted copy while unlocked: unlocking and
    // relocking change the file every reader opens, so what was read from the other file goes.
    unlocks?.addChangeListener { bookId ->
      documents.forget(bookId, System.nanoTime())
      evict(bookId)
    }
  }

  /** The translation repository of [bookId]; its calls run through [heavyWork]. */
  fun translationRepository(bookId: String): TranslationRepository =
    synchronized(translationLock) {
      translations.getOrPut(bookId) { TranslationRepository(segmentTranslationDao, engine, heavyWork, ioDispatcher) }
    }

  /**
   * The page text source of [bookId]. Books are set up independently: opening one book to read
   * its page sizes never delays another.
   *
   * @throws PageExtractionException when the book is unknown or its PDF cannot be opened.
   */
  suspend fun pageTextSource(bookId: String): PageTextSource = sources.get(bookId) { create(bookId) }

  /**
   * Chapter boundaries of [bookId] from its table of contents, read once per book on the IO
   * dispatcher. A book whose outline cannot be read has no chapters.
   *
   * @throws PageExtractionException when the book is not in the library.
   */
  suspend fun chapterIndex(bookId: String): ChapterIndex = readChapterIndex(bookId) ?: ChapterIndex(emptyList(), 0)

  /**
   * The chapters of [bookId] as [chapterIndex] reads them, or null when the read timed out. Any
   * other engine failure (a damaged outline, an open error) is kept as a book without chapters.
   */
  private suspend fun readChapterIndex(bookId: String): ChapterIndex? =
    try {
      chapters.get(bookId) {
        val book = library.book(bookId) ?: throw PageExtractionException("book $bookId is not in the library")
        val file = library.readableFile(book)
        runInterruptible(ioDispatcher) {
          try {
            ChapterIndex(outlineOf(bookId, file), book.pageCount)
          } catch (e: PageExtractionException) {
            // A read that ran out of time is not kept: the book may have chapters once the engine is free.
            if (e.timedOut) throw e
            Log.w(TAG, "Outline of book $bookId could not be read", e)
            ChapterIndex(emptyList(), book.pageCount)
          }
        }
      }
    } catch (e: PageExtractionException) {
      if (!e.timedOut) throw e
      Log.w(TAG, "Outline of book $bookId timed out", e)
      null
    }

  /**
   * The text lines of the pages [indices] of [bookId], in the same order, as the in-book search
   * reads them: the text the pane last showed for a page (a recognized scan, an Ottoman reading),
   * else the page's own text layer, read without OCR. A scanned page not recognized yet has none.
   *
   * @throws SearchBookGoneException when the book is not in the library.
   * @throws PageExtractionException when a page cannot be read.
   */
  suspend fun pageLines(
    bookId: String,
    indices: List<Int>,
  ): List<List<String>> {
    val book = library.book(bookId) ?: throw SearchBookGoneException("book $bookId is not in the library")
    val stored = indices.associateWith { storedLines(bookId, it) }
    val unread = indices.filter { stored[it] == null }
    val layers =
      if (unread.isEmpty()) {
        emptyMap()
      } else {
        val file = library.readableFile(book)
        val layouts = runInterruptible(ioDispatcher) { engine.watchedPageLayouts(file, unread, openGuard?.nativeCall(bookId)) }
        unread.zip(layouts.map { page -> page.blocks.flatMap { block -> block.lines.map { it.text } } }).toMap()
      }
    return indices.map { stored[it] ?: layers[it].orEmpty() }
  }

  /** The body lines stored for page [pageIndex] of [bookId], or null when none are stored or they are unreadable. */
  private suspend fun storedLines(
    bookId: String,
    pageIndex: Int,
  ): List<String>? {
    val row =
      try {
        pageTextDao.get(bookId, pageIndex)
      } catch (e: SQLiteException) {
        // Only the type: a database message may quote the stored page text, and the log can leave the device.
        Log.w(TAG, "Stored text of page $pageIndex could not be read for the search: ${e.javaClass.simpleName}")
        null
      }
    val page = row?.let { decodeStored(it.json, pageIndex) }
    return page?.lines?.map { it.text }?.takeIf { lines -> lines.any { it.isNotBlank() } }
  }

  private fun decodeStored(
    json: String,
    pageIndex: Int,
  ): PageText? =
    try {
      storedJson.decodeFromString(PageText.serializer(), json)
    } catch (e: SerializationException) {
      // Only the type: a decoding message quotes part of the stored page text, and the log can leave the device.
      Log.w(TAG, "Stored text of page $pageIndex is unreadable for the search: ${e.javaClass.simpleName}")
      null
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "Stored text of page $pageIndex is unreadable for the search: ${e.javaClass.simpleName}")
      null
    }

  /**
   * The table of contents of [bookId] for a book of [pageCount] pages, the page count of the
   * document on screen: its outline, or page ranges when the book has no usable outline or the
   * outline cannot be read now.
   *
   * @throws PageExtractionException when the book is not in the library.
   */
  suspend fun tableOfContents(
    bookId: String,
    pageCount: Int,
  ): TocModel {
    val index = readChapterIndex(bookId) ?: return unavailableToc(pageCount)
    return buildToc(index.entries, pageCount)
  }

  /**
   * The table of contents of [bookId], sized by the page count the library stores for it.
   *
   * @throws PageExtractionException when the book is not in the library.
   */
  suspend fun tableOfContents(bookId: String): TocModel {
    val book = library.book(bookId) ?: throw PageExtractionException("book $bookId is not in the library")
    return tableOfContents(bookId, book.pageCount)
  }

  private fun outlineOf(
    bookId: String,
    file: File,
  ): List<BookOutlineEntry> {
    // The watch spans the native call itself, so a crash after this caller timed out is remembered.
    return engine.watchedOutline(file, openGuard?.nativeCall(bookId))
  }

  /**
   * The source language of [bookId], see [BookLanguageResolver]. Pages are sampled at prefetch
   * priority, so working out a book's language never delays the page on screen; a scanned book is
   * sampled from its stored reading position, the page the reader opens on.
   *
   * @throws dev.davidv.translator.library.text.MissingPackException when the book needs OCR to be
   *   read and no OCR engine is installed.
   * @throws PageExtractionException when the book is not in the library.
   */
  suspend fun bookLanguage(bookId: String): BookLanguage {
    while (true) {
      try {
        val resolved =
          languages.get(bookId) {
            val book = library.book(bookId) ?: throw PageExtractionException("book $bookId is not in the library")
            val started = SystemClock.elapsedRealtime()
            // The reader opens at the stored position, so that page is the one on screen; an
            // unreadable position only costs the order of the samples.
            val visiblePage =
              try {
                library.position(bookId)?.pageIndex ?: 0
              } catch (e: SQLiteException) {
                0
              }
            languageResolver(bookId).resolve(bookId, book.pageCount, visiblePage).also { language ->
              // Time and outcome only, for the start-up measurements; never the book's text or title.
              Log.d(TAG, "Book language ready in ${SystemClock.elapsedRealtime() - started} ms, known=${language.code != null}")
            }
          }
        // With no catalog languages yet (the catalog is still loading) every detection is left
        // out, so an unknown result then says nothing about the book and is not kept.
        if (resolved.code == null && catalogLanguages().isEmpty()) languages.remove(bookId)
        return resolved
      } catch (e: CancellationException) {
        // A choice stored while the book was being resolved drops the running resolution; a
        // caller that is still active asks again and reads the choice.
        currentCoroutineContext().ensureActive()
      }
    }
  }

  /**
   * Calls [listener] after every [setBookLanguage], so work that reads the book in its language
   * (narration) follows the user's choice. A listener that fails is logged; the choice stays
   * stored.
   */
  fun addLanguageListener(listener: suspend (bookId: String) -> Unit) {
    languageListeners += listener
  }

  /**
   * Stores the user's language choice for [bookId]; see [BookLanguageResolver.setChoice], then
   * tells the language listeners. Both run in the application scope, so a caller that leaves
   * meanwhile never loses the choice or its effect.
   */
  suspend fun setBookLanguage(
    bookId: String,
    code: String,
    translate: Boolean,
  ) {
    scope
      .async {
        languageResolver(bookId).setChoice(bookId, code, translate)
        languages.remove(bookId)
        for (listener in languageListeners) {
          try {
            listener(bookId)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "A language listener of book $bookId failed", e)
          }
        }
      }.await()
  }

  /**
   * The body sentences of page [pageIndex] of [bookId], segmented as every reader of the book
   * sees them; see [PagePipeline.pageSegments]. Pages are read at [priority].
   */
  suspend fun pageSegments(
    bookId: String,
    pageIndex: Int,
    languageCode: String,
    priority: Int,
    onStage: (PageStage) -> Unit = {},
  ): PageSegments = pipeline(bookId).pageSegments(pageIndex, languageCode, priority, onStage)

  /**
   * Turkish translations of [segments] of [bookId], cached ones first; see
   * [PagePipeline.translatedPageSegments].
   */
  suspend fun translatedPageSegments(
    bookId: String,
    segments: List<Segment>,
    languageCode: String,
    priority: Int,
    onCached: (List<TranslatedSegment?>) -> Unit = {},
  ): List<TranslatedSegment> = pipeline(bookId).translatedPageSegments(segments, languageCode, priority, onCached)

  /** The text work of [bookId] for one screen, backed by the shared per-book services. */
  fun access(bookId: String): BookTextAccess =
    object : BookTextAccess {
      override suspend fun pageSegments(
        pageIndex: Int,
        languageCode: String,
        priority: Int,
        onStage: (PageStage) -> Unit,
      ): PageSegments = pageSegments(bookId, pageIndex, languageCode, priority, onStage)

      override suspend fun translatedPageSegments(
        segments: List<Segment>,
        languageCode: String,
        priority: Int,
        onCached: (List<TranslatedSegment?>) -> Unit,
      ): List<TranslatedSegment> = translatedPageSegments(bookId, segments, languageCode, priority, onCached)

      override suspend fun recognizeAgain(pageIndex: Int) = pageTextSource(bookId).recognizeAgain(pageIndex)

      override suspend fun setTrustTextLayer(
        trust: Boolean,
        pageIndex: Int,
      ) {
        withContext(ioDispatcher) {
          // A new row leaves the language unset, so detection still fills it in.
          bookSettingsDao.insertIfAbsent(BookSettingsEntity(bookId, null, translate = false, viewMode = null))
          bookSettingsDao.setTrustTextLayer(bookId, trust)
        }
        if (trust) pageTextSource(bookId).readFromLayer(pageIndex)
      }

      override suspend fun readFromLayer(pageIndex: Int) = pageTextSource(bookId).readFromLayer(pageIndex)

      override suspend fun trustsTextLayer(): Boolean = trustsTextLayer(bookId)

      override suspend fun language(): BookLanguage = bookLanguage(bookId)

      override suspend fun pageLanguage(pageIndex: Int): String? = languageResolver(bookId).probePage(pageIndex)

      override suspend fun setLanguage(
        code: String,
        translate: Boolean,
      ) = setBookLanguage(bookId, code, translate)
    }

  /** The page pipeline of [bookId] over its shared page text source and translation repository. */
  private suspend fun pipeline(bookId: String): PagePipeline {
    val source = pageTextSource(bookId)
    val repository = translationRepository(bookId)
    return bookPagePipeline(
      bookId = bookId,
      pageCount = source.pageCount,
      pageText = source::pageText,
      cached = { segments, language -> repository.cached(bookId, segments, language) },
      translate = { segments, language, priority -> repository.translations(bookId, segments, language, priority) },
      ottoman = ottomanText,
    )
  }

  // Arabic-script pages go through the Ottoman rule detector after CLD2, which has no Ottoman model.
  private val detectLanguage: suspend (String) -> String? =
    ottomanDetector?.wrap(engine::detectLanguage) ?: { text -> engine.detectLanguage(text) }

  private fun languageResolver(bookId: String): BookLanguageResolver =
    BookLanguageResolver(
      dao = bookSettingsDao,
      pageText = { page, language -> pageTextSource(bookId).pageText(page, language, HeavyWorkQueue.PRIORITY_PREFETCH) },
      detect = { text -> withContext(ioDispatcher) { detectLanguage(text) } },
      catalog = catalogLanguages,
    )

  /**
   * Forgets [bookId]'s page text source, translation repository, remembered language and chapter
   * boundaries and releases its kept document; runs after [LibraryRepository.delete] and
   * [LibraryRepository.replaceScanFile].
   */
  suspend fun evict(bookId: String) {
    synchronized(translationLock) { translations.remove(bookId) }
    sources.remove(bookId)
    languages.remove(bookId)
    chapters.remove(bookId)
    keeper.evict(bookId)
  }

  private suspend fun create(bookId: String): PageTextSource {
    val book = library.book(bookId) ?: throw PageExtractionException("book $bookId is not in the library")
    val sizes = withDocument(bookId) { it.pageSizes }
    return PageTextSource(
      bookId = bookId,
      bookFile = library.readableFile(book),
      rendererSizes = sizes,
      engine = engine,
      dao = pageTextDao,
      queue = heavyWork,
      // Text recognition draws pages for itself, so the reader's pictures on screen go first.
      render = { page, widthPx -> withDocument(bookId) { it.renderPage(page, widthPx, RenderKind.FULL_BASE, visible = false) } },
      ocrModels = ocrModels,
      scope = scope,
      // A scan book's text layer is the app's own recognition, so it is trusted even on short pages.
      textLayerAuthoritative = BookOrigin.of(book.origin) != BookOrigin.IMPORTED,
      catalogTextLayer = catalogTextLayer(book),
      readerTextLayer = readerTextLayer(book),
      openGuard = openGuard,
      ottoman = ottomanReader(bookId),
      fixTurkishText = fixTurkishText,
    )
  }

  private fun ottomanReader(bookId: String): OttomanPageReader? {
    val recognizer = ottomanRecognizer ?: return null
    val imageDir = ottomanImageDir ?: return null
    return OttomanPageReader(
      recognizer = recognizer,
      trustTextLayer = { trustsTextLayer(bookId) },
      imageDir = imageDir,
      newCancelToken = newCancelToken,
      // Asked on every gate check, so a lexicon pack installed or removed while the app runs counts at once.
      lexiconHitRate = { ottomanLexicon?.installedHitRate() },
      // The printed recognizer answers without reading the catalog index for a pack size.
      ready =
        (recognizer as? OttomanPrintedRecognizer)?.let { printed -> { printed.isReady() } }
          ?: { recognizer.availability() == Availability.Ready },
    )
  }

  /** The book's choice to keep text layers the gate rejects; an unreadable setting counts as no. */
  private suspend fun trustsTextLayer(bookId: String): Boolean =
    try {
      withContext(ioDispatcher) { bookSettingsDao.get(bookId)?.trustTextLayer == true }
    } catch (e: SQLiteException) {
      Log.w(TAG, "Text layer choice of book $bookId could not be read", e)
      false
    }

  /**
   * Which pages of [book] carry a text layer read by the catalog recognizer, from its scan origin
   * data; none for a book the app did not write.
   */
  private fun catalogTextLayer(book: BookEntity): (Int) -> Boolean {
    if (BookOrigin.of(book.origin) == BookOrigin.IMPORTED) return { false }
    val meta = ScanOriginMeta.decode(book.originMeta) ?: return { false }
    return { page -> PrintedRecognizer.readByCatalog(meta.recognizerVersionOf(page)) }
  }

  /**
   * Which pages of [book] carry a text layer the reader wrote most of (a typed page, or one where
   * most words were written or changed in review), from its scan origin data; none for a book the
   * app did not write or wrote before this was recorded.
   */
  private fun readerTextLayer(book: BookEntity): (Int) -> Boolean {
    if (BookOrigin.of(book.origin) == BookOrigin.IMPORTED) return { false }
    val meta = ScanOriginMeta.decode(book.originMeta) ?: return { false }
    return { page -> meta.readerTextOn(page) }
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

  private companion object {
    const val TAG = "BookTextServices"
    val storedJson = Json { ignoreUnknownKeys = true }
  }
}
