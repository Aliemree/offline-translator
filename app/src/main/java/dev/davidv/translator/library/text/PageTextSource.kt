package dev.davidv.translator.library.text

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import dev.davidv.translator.library.OCR_TIMEOUT_MS
import dev.davidv.translator.library.OpenGuard
import dev.davidv.translator.library.data.PageTextDao
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OttomanPageOcr
import dev.davidv.translator.library.ottoman.OttomanPageReader
import dev.davidv.translator.library.ottoman.OttomanTextGate
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import uniffi.bindings.RecognizedPage
import uniffi.bindings.ScanException
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A long step of a page extraction that callers may show while they wait. */
enum class PageStage { OCR, }

/** A page whose body has fewer letters than this is not trusted to carry the page's text. */
const val MIN_BODY_LETTERS = 20

/** Share of the page covered by images from which a page without enough text is read by OCR. */
const val SCANNED_IMAGE_COVERAGE = 0.5f

/**
 * Text of the pages of one book: from the PDF text layer when it holds the page's text, by OCR
 * when the page is a scanned image, and empty when it has neither. Results are cached in Room and
 * reused while their extractor version is current.
 *
 * With [textLayerAuthoritative] (a book the app wrote from a scan) the text layer is the app's own
 * recognition: any word of two or more letters in it makes it the page's text, however short, and
 * the page is not read by OCR again. A page without such a word (an Image page of such a book, or
 * a stray mark read as one letter) is still read by OCR. A page whose layer [catalogTextLayer]
 * says the catalog recognizer read is read by OCR again once the Latin v5 recognizer reads the
 * page's language, and that OCR replaces the layer, cached text included.
 *
 * Text-layer boxes are scaled to the renderer's page size ([rendererSizes]) so they land on the
 * drawn page; OCR boxes are measured on a rendered bitmap and already match it. OCR runs through
 * [queue], so it never overlaps other heavy work. Extractions run in [scope] (an application-wide
 * supervisor scope), so finished work is stored even when the caller that asked for it is gone.
 *
 * With [ottoman], pages of an Ottoman book ("ota") take their own path: a text layer is kept when
 * it passes [OttomanTextGate] or the book trusts its text layer, and is otherwise read from the
 * page image by the Ottoman recognizer, as is every image page. Both carry the gate result; OCR
 * pages carry word levels. A typeset Latin page of such a book keeps its layer. Such pages are
 * cached under the recognizer version (`:ota:<choice>:<size>`), so installing another recognizer
 * reads them again. Ottoman OCR draws the page at [PageGeometry.OTTOMAN_OCR_DPI].
 *
 * [fixTurkishText], when given, corrects each OCR line of a Turkish page ([TurkishDottedI]); a
 * text layer is never changed.
 */
class PageTextSource(
  private val bookId: String,
  private val bookFile: File,
  private val rendererSizes: List<PdfPageSize>,
  private val engine: BookEngine,
  private val dao: PageTextDao,
  private val queue: HeavyWorkQueue,
  private val render: suspend (pageIndex: Int, widthPx: Int) -> Bitmap,
  private val ocrModels: () -> OcrModelPaths?,
  private val scope: CoroutineScope,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val textLayerAuthoritative: Boolean = false,
  private val catalogTextLayer: (pageIndex: Int) -> Boolean = { false },
  private val readerTextLayer: (pageIndex: Int) -> Boolean = { false },
  private val openGuard: OpenGuard? = null,
  private val ottoman: OttomanPageReader? = null,
  private val fixTurkishText: ((String) -> String)? = null,
) {
  /**
   * One shared extraction of a page. It runs in [scope], not in a caller, so a caller that leaves
   * never throws away finished OCR: once the OCR block has [started] the extraction always ends
   * and stores its result. Only when every caller has left before that point is it [abandoned].
   */
  private class Extraction(
    val language: String?,
    val priority: WorkPriority,
  ) {
    var callers = 0
    var started = false
    var abandoned = false
    var stage: PageStage? = null

    /** The recognize-again request this extraction honours by reading the page image, if any. */
    var forcedRequest: Long? = null
    val listeners = ArrayList<(PageStage) -> Unit>()
    lateinit var job: Deferred<PageText>
  }

  // One extraction per page at a time. A later caller for the same page awaits the running one
  // and boosts its queued OCR job to its own priority, so the visible page is never served at the
  // priority of the prefetch that started first.
  private val lock = Any()
  private val inFlight = HashMap<Int, Extraction>()

  // Pages the user asked to recognize again, each with the id of its latest request. An entry
  // stays until an Ottoman extraction that honoured that request has run OCR and stored the
  // result, so a failed or abandoned OCR keeps the request.
  private val forcedOcr = HashMap<Int, Long>()
  private var forcedRequests = 0L

  /** Number of pages of the book, as the renderer counts them. */
  val pageCount: Int get() = rendererSizes.size

  /**
   * Drops the stored text of [pageIndex] and makes the next extraction of the page in an Ottoman
   * book read its image with the Ottoman recognizer, whatever its text layer holds. The request
   * holds until that OCR result is stored: an OCR that fails or times out leaves it for the next
   * extraction; an extraction whose OCR is already running when it was made neither answers later
   * callers nor stores its result, and one whose OCR has not started yet is dropped. Without an Ottoman reader, or once the page is extracted in another
   * language, the page is only extracted again.
   */
  suspend fun recognizeAgain(pageIndex: Int) {
    if (pageIndex !in rendererSizes.indices) return
    val dropped =
      synchronized(lock) {
        if (ottoman != null) forcedOcr[pageIndex] = ++forcedRequests
        // An extraction whose OCR is running keeps its own callers, but later callers start a new
        // one. One whose OCR has not started is dropped: its callers start again and join the new
        // one, so the page is not read twice.
        inFlight.remove(pageIndex)?.takeIf { !it.started }?.also { it.abandoned = true }
      }
    dropped?.job?.cancel()
    dropStored(pageIndex)
  }

  /**
   * Drops the stored text of [pageIndex] and any recognize-again request for it, so the next
   * extraction follows the book's trust choice: a book that trusts its text layer reads the page
   * from that layer even where the page was recognized again at the user's request.
   */
  suspend fun readFromLayer(pageIndex: Int) {
    if (pageIndex !in rendererSizes.indices) return
    val dropped =
      synchronized(lock) {
        forcedOcr.remove(pageIndex)
        inFlight.remove(pageIndex)?.takeIf { !it.started }?.also { it.abandoned = true }
      }
    dropped?.job?.cancel()
    dropStored(pageIndex)
  }

  private suspend fun dropStored(pageIndex: Int) {
    try {
      withContext(ioDispatcher) { dao.delete(bookId, pageIndex) }
    } catch (e: SQLiteException) {
      Log.w(TAG, "Stored text of page $pageIndex was not dropped", e)
    }
  }

  /**
   * Text of page [pageIndex]. [bookLanguage] may be any tag ("tr-TR", "zh-Hant"); it is used in
   * catalog form, see [pageLanguage]. [priority] is the [HeavyWorkQueue] priority of an OCR job for this page.
   *
   * @throws MissingPackException when the page needs OCR, has no text layer to fall back on and
   *   no OCR engine is installed.
   * @throws PageExtractionException when the page cannot be read.
   *
   * [onStage] hears the stages of the extraction this caller waits for, also one shared with
   * other callers: [PageStage.OCR] once the page is known to need OCR (queued or running). It is
   * called on the extraction's thread and must be fast; a stage reached before this caller joined
   * is reported at once.
   */
  suspend fun pageText(
    pageIndex: Int,
    bookLanguage: String?,
    priority: Int,
    onStage: (PageStage) -> Unit = {},
  ): PageText {
    if (pageIndex !in rendererSizes.indices) {
      throw PageExtractionException("page $pageIndex is out of range 0..${rendererSizes.lastIndex}")
    }
    val language = pageLanguage(bookLanguage)
    while (true) {
      val (extraction, reusable) = join(pageIndex, language, priority)
      if (reusable) listen(extraction, onStage)
      try {
        val text = extraction.job.await()
        if (reusable) return text
      } catch (e: CancellationException) {
        // The extraction was abandoned by callers that left; a caller still here starts again.
        currentCoroutineContext().ensureActive()
      } catch (e: Exception) {
        if (reusable) throw e
      } finally {
        if (reusable) synchronized(lock) { extraction.listeners.remove(onStage) }
        leave(pageIndex, extraction)
      }
    }
  }

  private fun listen(
    extraction: Extraction,
    onStage: (PageStage) -> Unit,
  ) {
    val reached =
      synchronized(lock) {
        extraction.listeners.add(onStage)
        extraction.stage
      }
    reached?.let(onStage)
  }

  private fun reportStage(
    extraction: Extraction,
    stage: PageStage,
  ) {
    val listeners =
      synchronized(lock) {
        extraction.stage = stage
        extraction.listeners.toList()
      }
    listeners.forEach { it(stage) }
  }

  /**
   * Joins the page's running extraction or starts one. A result for another language variant is
   * not reused (a request without a language accepts any): such a caller only waits for it to end,
   * does not boost it, and then extracts again under the cache rules.
   */
  private fun join(
    pageIndex: Int,
    language: String?,
    priority: Int,
  ): Pair<Extraction, Boolean> {
    val created: Extraction
    synchronized(lock) {
      val running = inFlight[pageIndex]
      if (running != null) {
        val reusable = running.language == language || language == null
        if (reusable) running.priority.boost(priority)
        running.callers++
        return running to reusable
      }
      created = Extraction(language, WorkPriority(priority))
      created.callers = 1
      created.job = scope.async(start = CoroutineStart.LAZY) { runExtraction(pageIndex, created) }
      inFlight[pageIndex] = created
    }
    created.job.start()
    return created to true
  }

  private fun leave(
    pageIndex: Int,
    extraction: Extraction,
  ) {
    val abandon =
      synchronized(lock) {
        extraction.callers--
        val abandon = extraction.callers == 0 && !extraction.started && extraction.job.isActive
        if (abandon) {
          extraction.abandoned = true
          if (inFlight[pageIndex] === extraction) inFlight.remove(pageIndex)
        }
        abandon
      }
    if (abandon) extraction.job.cancel()
  }

  private suspend fun runExtraction(
    pageIndex: Int,
    extraction: Extraction,
  ): PageText {
    try {
      val language = extraction.language
      val variant = ottomanVariant(language)
      return cached(pageIndex, language, variant)
        ?: extract(pageIndex, language, extraction).let { (page, base) ->
          val request = extraction.forcedRequest
          // A recognize-again request made after this extraction read its flag is not answered
          // by this result, so the result is not stored over the request.
          val current = synchronized(lock) { forcedOcr[pageIndex].let { it == null || it == request } }
          if (current) store(page, version(base, language) + variant)
          if (request != null && base in OTTOMAN_OCR_RAN) synchronized(lock) { if (forcedOcr[pageIndex] == request) forcedOcr.remove(pageIndex) }
          page
        }
    } finally {
      // Removed before the result is published, so a caller that sees the result and asks again
      // reads the cache instead of joining a finished extraction.
      synchronized(lock) { if (inFlight[pageIndex] === extraction) inFlight.remove(pageIndex) }
    }
  }

  /** Marks the OCR block as started, unless every caller has already left. */
  private fun markStarted(extraction: Extraction) {
    synchronized(lock) {
      if (extraction.abandoned) throw CancellationException("every caller of the page left")
      extraction.started = true
    }
  }

  /**
   * A cached row is used when its extractor is current and its language variant fits: a request
   * without a language accepts any variant, so the row is upgraded only once the language is
   * known. A Latin v5 OCR row stays valid when the quality pack is removed later; a default OCR
   * row is redone once the pack is installed; a text row kept because OCR was missing is redone
   * once OCR is installed.
   */
  private suspend fun cached(
    pageIndex: Int,
    language: String?,
    variant: String,
  ): PageText? {
    val row = dao.get(bookId, pageIndex) ?: return null
    val base = row.extractorVersion.substringBefore(VARIANT_SEPARATOR).substringBefore(OTTOMAN_VARIANT)
    val variantFits = language == null || row.extractorVersion == version(base, language) + variant
    if (!variantFits) return null
    if (isOttomanMode(language)) {
      // A pending recognize-again request skips the cache, except for the layer kept because no
      // recognizer is installed: its row is tied to that state, so installing one reads the page.
      if (synchronized(lock) { pageIndex in forcedOcr } && base != TEXT_WITHOUT_OCR_VERSION) return null
      if (base !in OTTOMAN_VERSIONS) return null
      val page = decode(row.json, pageIndex) ?: return null
      return page.takeIf { followsTrustChoice(it, base) }
    }
    val current =
      when (base) {
        TEXT_VERSION -> !readsAgain(pageIndex, language)
        EMPTY_VERSION, OCR_LATIN_V5_VERSION, TEXT_OCR_CHECKED_VERSION, OCR_OTTOMAN_VERSION -> true
        TEXT_WITHOUT_OCR_VERSION -> !withContext(ioDispatcher) { engine.ocrReady() }
        OCR_DEFAULT_VERSION -> ocrModelsFor(language) == null
        else -> false
      }
    if (!current) return null
    return decode(row.json, pageIndex)
  }

  /**
   * False when a stored Ottoman page no longer matches the book's trust choice: a layer the gate
   * rejected was replaced by OCR but is trusted now, or was kept by trust but no longer is. A
   * reading the user asked for ([OCR_OTTOMAN_FORCED_VERSION]) and a reading of a layer without
   * letters ([dev.davidv.translator.library.ottoman.GateResult.emptyLayer]) always match. A layer
   * stored without a gate result must still be one [extractOttoman] keeps unchecked ([keptUnchecked]).
   */
  private suspend fun followsTrustChoice(
    page: PageText,
    base: String,
  ): Boolean {
    val gate = page.gate ?: return base != TEXT_VERSION || keptUnchecked(page)
    if (gate.passed || gate.emptyLayer) return true
    val trusted = ottoman?.trustTextLayer?.invoke() ?: false
    return when (base) {
      OCR_OTTOMAN_VERSION -> !trusted
      TEXT_VERSION -> trusted
      else -> true
    }
  }

  /**
   * True when [text] is the app's own reading of a scan kept on the Ottoman path without the gate:
   * a reading in Arabic script, or a layer holding words the reader wrote ([readerTextLayer]), in
   * whatever script, since no recognizer can give those back.
   */
  private fun keepsAppReading(text: PageText): Boolean =
    textLayerAuthoritative && (readerTextLayer(text.pageIndex) || OttomanTextGate.isArabicScriptLayer(text))

  /**
   * True when a stored layer without a gate result is still one [extractOttoman] keeps unchecked.
   * The pages of a book written from a scan lie over their images, so only the app's own reading
   * ([keepsAppReading]) is kept there; elsewhere only Latin-script text is.
   */
  private fun keptUnchecked(page: PageText): Boolean =
    if (textLayerAuthoritative) keepsAppReading(page) else OttomanTextGate.isLatinLayer(page, overPageImage = false)

  private fun isOttomanMode(language: String?): Boolean = ottoman != null && AppLanguages.isOttoman(language)

  /**
   * The cache variant of Ottoman pages: the full version of the recognizer that reads them now
   * (`<choice>:<recognizer size>`), or `none`; empty for any other page. A recognizer installed
   * under the same choice with other files reads the pages again.
   */
  private suspend fun ottomanVariant(language: String?): String {
    val reader = ottoman
    if (reader == null || !AppLanguages.isOttoman(language)) return ""
    val id =
      withContext(ioDispatcher) {
        if (reader.ready()) reader.recognizer.version else NO_RECOGNIZER
      }
    return OTTOMAN_VARIANT + id
  }

  private fun decode(
    rowJson: String,
    pageIndex: Int,
  ): PageText? =
    try {
      json.decodeFromString(PageText.serializer(), rowJson).takeIf { it.pageIndex == pageIndex }
    } catch (e: SerializationException) {
      // An unreadable row is extracted again and overwritten.
      Log.w(TAG, "Cached text of page $pageIndex is unreadable", e)
      null
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "Cached text of page $pageIndex is unreadable", e)
      null
    }

  /** The page text and the base extractor version it is cached under. */
  private suspend fun extract(
    pageIndex: Int,
    language: String?,
    extraction: Extraction,
  ): Pair<PageText, String> {
    val reader = ottoman
    if (reader != null && AppLanguages.isOttoman(language)) return extractOttoman(pageIndex, language, extraction, reader)
    // A recognize-again request is for Ottoman reading; extracting the page in another language answers it.
    if (language != null) synchronized(lock) { forcedOcr.remove(pageIndex) }
    // Two pages on each side let running heads that alternate between left and right pages
    // repeat on three pages.
    val indices = (pageIndex - NEIGHBOR_PAGES..pageIndex + NEIGHBOR_PAGES).filter { it in rendererSizes.indices }
    // Interruptible, so an extraction every caller left stops waiting for the native call.
    val layouts = runInterruptible(ioDispatcher) { engine.watchedPageLayouts(bookFile, indices, nativeCall()) }
    val page =
      layouts.getOrNull(indices.indexOf(pageIndex))
        ?: throw PageExtractionException("page $pageIndex is missing from the extracted layouts")
    val neighbors = layouts.filter { it !== page }
    val classified = PageFurniture.classify(page, neighbors, PageOrigin.TEXT, language)
    val letters = classified.body.letterCount()
    val text by lazy { textPage(pageIndex, page, classified, PageOrigin.TEXT) }
    if (page.imageCoverage >= SCANNED_IMAGE_COVERAGE && readsAgain(pageIndex, language) && withContext(ioDispatcher) { engine.ocrReady() }) {
      val ocr = ocrPage(pageIndex, page, neighbors, language, extraction)
      if (ocr.lines.hasWord()) return ocr to ocrVersion(ocr)
      // Latin v5 read no word: the catalog layer is kept under a version that is not read again.
      // A result of the default model is not final, so its page is tried again on the next visit.
      if (letters > 0) return text to if (ocr.ocrModel == OCR_MODEL_LATIN_V5) TEXT_OCR_CHECKED_VERSION else TEXT_VERSION
      return ocr to ocrVersion(ocr)
    }
    if (letters >= MIN_BODY_LETTERS || (textLayerAuthoritative && classified.body.hasWord())) return text to TEXT_VERSION
    if (page.imageCoverage >= SCANNED_IMAGE_COVERAGE) {
      if (!withContext(ioDispatcher) { engine.ocrReady() }) {
        // A short text layer on an image (a cover title, a watermark on a scan) is kept rather
        // than lost and flagged, so the reader can suggest the OCR pack; it is read by OCR once
        // OCR is installed.
        if (letters > 0) return text.copy(ocrRecommended = true) to TEXT_WITHOUT_OCR_VERSION
        throw MissingPackException(MissingPackKind.OCR, AppLanguages.ocrLanguage(language))
      }
      val ocr = ocrPage(pageIndex, page, neighbors, language, extraction)
      // OCR that reads less than the text layer (a figure with a typeset caption) loses text.
      if (letters > 0 && ocr.lines.letterCount() < letters) return text to TEXT_VERSION
      return ocr to ocrVersion(ocr)
    }
    // A short text page without a page image, such as a chapter title, keeps its text.
    if (letters > 0) return text to TEXT_VERSION
    // Lines without letters ("* * *", a lone year) stay visible but are not read or translated.
    val empty = ClassifiedPage(emptyList(), classified.furniture + classified.body)
    return textPage(pageIndex, page, empty, PageOrigin.EMPTY) to EMPTY_VERSION
  }

  /**
   * A page of an Ottoman book. A typeset Latin layer ([OttomanTextGate.isLatinLayer]: a modern
   * preface, a transcription) is kept as the page's text without a gate result. Any other text
   * layer with letters is checked by [OttomanTextGate]; it is kept when it passes or the book
   * trusts its text layer. A book the app wrote from a scan keeps a layer with a word in Arabic
   * script unchecked: it is the app's own Ottoman reading; so is a layer with words the reader
   * wrote, a typed Latin transcription among them. A Latin recognizer's reading is checked.
   * The user's recognize-again request overrides all of these; its OCR reading is marked
   * [PageText.readOnRequest] so the reader can offer the layer back. Otherwise the page image is
   * read by the Ottoman recognizer; without a recognizer the layer is kept and
   * OCR is suggested. A page without letters in its body that is mostly image, whose body holds
   * only glyphs its font maps to no letter ([OttomanTextGate.isUnmappedLayer]; stored with a failed
   * gate result even when the book trusts its layers), or that the user asked to recognize again
   * needs the recognizer, else the Ottoman OCR pack ("ota") is reported missing. A body without
   * letters and without such glyphs (an ornament frame) is an empty page.
   */
  private suspend fun extractOttoman(
    pageIndex: Int,
    language: String?,
    extraction: Extraction,
    reader: OttomanPageReader,
  ): Pair<PageText, String> {
    val indices = (pageIndex - NEIGHBOR_PAGES..pageIndex + NEIGHBOR_PAGES).filter { it in rendererSizes.indices }
    val layouts = runInterruptible(ioDispatcher) { engine.watchedPageLayouts(bookFile, indices, nativeCall()) }
    val page =
      layouts.getOrNull(indices.indexOf(pageIndex))
        ?: throw PageExtractionException("page $pageIndex is missing from the extracted layouts")
    val neighbors = layouts.filter { it !== page }
    val classified = PageFurniture.classify(page, neighbors, PageOrigin.TEXT, language)
    val overImage = page.imageCoverage >= SCANNED_IMAGE_COVERAGE
    val forced = synchronized(lock) { forcedOcr[pageIndex] }?.also { extraction.forcedRequest = it } != null
    val ready = withContext(ioDispatcher) { reader.ready() }
    if (classified.body.letterCount() > 0) {
      val text = textPage(pageIndex, page, classified, PageOrigin.TEXT)
      // The app's own reading of a scan, as corrected in review, lies over the page image by design.
      // Only a reading in Arabic script is Ottoman text; a Latin recognizer's reading goes to the gate.
      if (!forced && keepsAppReading(text) && classified.body.hasWord()) return text to TEXT_VERSION
      if (!forced && OttomanTextGate.isLatinLayer(text, overImage)) return text to TEXT_VERSION
      val gate = withContext(ioDispatcher) { OttomanTextGate.check(text, overImage, reader.lexiconHitRate()) }
      if ((gate.passed || reader.trustTextLayer()) && !forced) return text.copy(gate = gate) to TEXT_VERSION
      if (!ready) return text.copy(gate = gate, ocrRecommended = true) to TEXT_WITHOUT_OCR_VERSION
      val ocr = ottomanOcrPage(pageIndex, page, extraction, reader)
      // A recognizer that reads no word loses nothing it could replace: the layer stays.
      if (!ocr.lines.hasWord()) return text.copy(gate = gate) to TEXT_OCR_CHECKED_VERSION
      return ocr.copy(gate = gate, readOnRequest = forced) to if (forced) OCR_OTTOMAN_FORCED_VERSION else OCR_OTTOMAN_VERSION
    }
    // A layer whose font map moved every letter out of Unicode has glyphs but no letters; neither
    // the gate nor trust can make it readable, so only the page image is left. The body has no
    // letter here, so lines with letters are furniture (a running head in a working font) and do
    // not show that the body's font map works.
    val rawLines = page.blocks.flatMap { block -> block.lines }.filter { line -> line.text.none(Char::isLetter) }
    val unmapped = OttomanTextGate.isUnmappedLayer(rawLines.map { it.text }, rawLines.flatMap { it.unmappedGlyphs })
    if (overImage || forced || unmapped) {
      // The Ottoman recognizer is asked for as "ota": the catalog's Arabic OCR offer installs another recognizer.
      if (!ready) throw MissingPackException(MissingPackKind.OCR, AppLanguages.OTTOMAN)
      val ocr = ottomanOcrPage(pageIndex, page, extraction, reader)
      return if (unmapped) ocr.copy(gate = OttomanTextGate.unmapped(overImage)) to OCR_OTTOMAN_VERSION else ocr to OCR_OTTOMAN_VERSION
    }
    val empty = ClassifiedPage(emptyList(), classified.furniture + classified.body)
    return textPage(pageIndex, page, empty, PageOrigin.EMPTY) to EMPTY_VERSION
  }

  /**
   * Reads page [pageIndex] from its rendered image with the Ottoman recognizer, on [queue]. The
   * image is written to a private file for the native reader and removed afterwards. The call is
   * stopped through its cancel token after its time limit (twice the book OCR limit, scaled by
   * page size), and then reported as timed out.
   */
  private suspend fun ottomanOcrPage(
    pageIndex: Int,
    page: RawPageLayout,
    extraction: Extraction,
    reader: OttomanPageReader,
  ): PageText {
    reportStage(extraction, PageStage.OCR)
    val renderer = rendererSizes[pageIndex]
    val size = PageGeometry.ottomanOcrRenderSize(renderer)
    val recognized =
      queue.run(extraction.priority) {
        markStarted(extraction)
        val image = withContext(ioDispatcher) { File.createTempFile(OTTOMAN_IMAGE_PREFIX, ".jpg", reader.imageDir.apply { mkdirs() }) }
        try {
          val bitmap = render(pageIndex, size.width)
          val pixels =
            try {
              withContext(
                ioDispatcher,
              ) { image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, OTTOMAN_JPEG_QUALITY, it) } }
              PixelSize(bitmap.width, bitmap.height)
            } finally {
              bitmap.recycle()
            }
          val processed = ProcessedPage("$bookId:$pageIndex", image.path, pixels.width, pixels.height, pageIndex)
          recognizeOttoman(reader, processed, ocrTimeoutFor(OTTOMAN_OCR_TIMEOUT_MS, pixels.width, pixels.height))
        } finally {
          withContext(ioDispatcher) { image.delete() }
        }
      }
    val width = recognized.width.toFloat()
    val height = recognized.height.toFloat()
    if (width <= 0f || height <= 0f) {
      throw PageExtractionException(
        "Ottoman OCR of page $pageIndex has no size",
        reason = FailureReason.OCR_FAILED,
      )
    }
    return OttomanPageOcr.toPageText(recognized, pageIndex, PageTransform(renderer.widthPt / width, renderer.heightPt / height))
  }

  private suspend fun recognizeOttoman(
    reader: OttomanPageReader,
    page: ProcessedPage,
    timeoutMs: Long,
  ): RecognizedPage {
    val cancel = reader.newCancelToken()
    val timedOut = AtomicBoolean(false)
    val watchdog =
      scope.launch {
        delay(timeoutMs)
        timedOut.set(true)
        cancel.cancel()
      }
    val watch = nativeCall()
    try {
      return withContext(ioDispatcher) {
        watch?.started()
        var completed = false
        try {
          reader.recognizer.recognize(page, cancel).also { completed = true }
        } finally {
          watch?.ended(completed)
        }
      }
    } catch (e: ScanException) {
      if (e is ScanException.Cancelled && timedOut.get()) {
        throw PageExtractionException("Ottoman OCR took longer than $timeoutMs ms", e, FailureReason.OCR_FAILED, timedOut = true)
      }
      throw PageExtractionException("Ottoman OCR failed", e, FailureReason.OCR_FAILED)
    } finally {
      watchdog.cancel()
    }
  }

  /**
   * The [openGuard] watch for one native text call of this book, so a crash inside it is
   * remembered for as long as the native call runs, also after this caller stopped waiting.
   */
  private fun nativeCall(): NativeCallWatch? = openGuard?.nativeCall(bookId)

  /** The cache version of an OCR result, by the model that read it. */
  private fun ocrVersion(ocr: PageText): String = if (ocr.ocrModel == OCR_MODEL_LATIN_V5) OCR_LATIN_V5_VERSION else OCR_DEFAULT_VERSION

  private fun textPage(
    pageIndex: Int,
    page: RawPageLayout,
    classified: ClassifiedPage,
    origin: PageOrigin,
  ): PageText {
    val renderer = rendererSizes[pageIndex]
    val transform = PageGeometry.reconcile(page.widthPt, page.heightPt, renderer)
    if (transform == null) {
      Log.w(TAG, "Page $pageIndex: text layer ${page.widthPt}x${page.heightPt} pt does not match renderer $renderer; boxes untrusted")
    } else if (transform.scaleX != 1f || transform.scaleY != 1f) {
      Log.i(TAG, "Page $pageIndex: text layer ${page.widthPt}x${page.heightPt} pt scaled to renderer $renderer")
    }
    val scale = transform ?: IDENTITY
    return PageText(
      pageIndex = pageIndex,
      origin = origin,
      lines = classified.body.map { it.scaled(scale) },
      furniture = classified.furniture.map { it.scaled(scale) },
      geometryTrusted = transform != null,
      textDamaged = TextNormalizer.hasDamagedGlyphs(page.blocks.flatMap { block -> block.lines.map { it.text } }),
    )
  }

  private suspend fun ocrPage(
    pageIndex: Int,
    page: RawPageLayout,
    neighbors: List<RawPageLayout>,
    language: String?,
    extraction: Extraction,
  ): PageText {
    reportStage(extraction, PageStage.OCR)
    val models = ocrModelsFor(language)
    val renderer = rendererSizes[pageIndex]
    val size = PageGeometry.ocrRenderSize(renderer, page.imagePxPerPt)
    val (lines, bitmapSize) =
      queue.run(extraction.priority) {
        markStarted(extraction)
        val started = SystemClock.elapsedRealtime()
        val bitmap = render(pageIndex, size.width)
        try {
          engine.watchedOcrLines(bitmap, AppLanguages.ocrLanguage(language), models, nativeCall()) to PixelSize(bitmap.width, bitmap.height)
        } finally {
          bitmap.recycle()
          // Page number and time only, for the start-up measurements; never the recognized text.
          Log.d(TAG, "Page $pageIndex: OCR in ${SystemClock.elapsedRealtime() - started} ms")
        }
      }
    val rtl = TextNormalizer.isRtl(lines.joinToString(" ") { it.text })
    val layout =
      OcrLayout.toRawLayout(
        pageIndex = pageIndex,
        lines = lines,
        imageWidthPx = bitmapSize.width,
        imageHeightPx = bitmapSize.height,
        pageWidthPt = renderer.widthPt,
        pageHeightPt = renderer.heightPt,
        rtl = rtl,
      )
    val classified = PageFurniture.classify(layout, neighbors, PageOrigin.OCR, language)
    // A Turkish page gets the dots of i and ı the recognizer misread put back from the word list;
    // each fix keeps the line's length, so its letter positions stay valid.
    val fix = fixTurkishText?.takeIf { language == AppLanguages.TURKISH }
    val fixLines: (List<TextLine>) -> List<TextLine> = { lines -> if (fix == null) lines else lines.map { it.copy(text = fix(it.text)) } }
    return PageText(
      pageIndex = pageIndex,
      origin = PageOrigin.OCR,
      lines = fixLines(classified.body),
      furniture = fixLines(classified.furniture),
      geometryTrusted = true,
      ocrModel = if (models != null) OCR_MODEL_LATIN_V5 else OCR_MODEL_DEFAULT,
    )
  }

  /** A failed write only costs a later re-extraction, so it is logged and the text is returned. */
  private suspend fun store(
    page: PageText,
    extractorVersion: String,
  ) {
    val row =
      PageTextEntity(
        bookId = bookId,
        pageIndex = page.pageIndex,
        origin = page.origin.name,
        json = json.encodeToString(PageText.serializer(), page),
        extractorVersion = extractorVersion,
      )
    try {
      dao.upsert(row)
    } catch (e: SQLiteException) {
      Log.w(TAG, "Text of page ${page.pageIndex} was not cached", e)
    }
  }

  /**
   * True when the text layer of [pageIndex] was read by the catalog recognizer and the Latin v5
   * recognizer now reads [language]: the page is then read by OCR again.
   */
  private suspend fun readsAgain(
    pageIndex: Int,
    language: String?,
  ): Boolean = catalogTextLayer(pageIndex) && ocrModelsFor(language) != null

  /**
   * The Latin v5 recognizer is used for the languages it was measured on, when installed; a
   * regional tag counts as its language, as in the pane's quality hint.
   */
  private suspend fun ocrModelsFor(language: String?): OcrModelPaths? =
    if (language != null && LanguageCodes.primary(language) in OcrQualityPack.LANGUAGES) withContext(ioDispatcher) { ocrModels() } else null

  companion object {
    /**
     * Revision of the line cleanup and classification ([TextNormalizer], [PageFurniture]) that
     * every cached page went through, and of the native OCR line post-processing (the reading order
     * of Arabic-Indic and Persian digit runs). Each cache version below is derived from it, so a
     * change to how lines are cleaned or read re-extracts text-layer and OCR pages alike.
     */
    const val NORMALIZER_REVISION = 12

    const val TEXT_VERSION = "text-$NORMALIZER_REVISION"
    const val OCR_LATIN_V5_VERSION = "ocr-$NORMALIZER_REVISION-latin-v5"
    const val OCR_DEFAULT_VERSION = "ocr-$NORMALIZER_REVISION-default"
    const val EMPTY_VERSION = "empty-$NORMALIZER_REVISION"

    /** A short text layer on a page image, kept because no OCR engine was installed. */
    const val TEXT_WITHOUT_OCR_VERSION = "text-$NORMALIZER_REVISION-no-ocr"

    /** A catalog text layer kept because the Latin v5 OCR of its page read no word. */
    const val TEXT_OCR_CHECKED_VERSION = "text-$NORMALIZER_REVISION-ocr-checked"
    const val OCR_MODEL_LATIN_V5 = "latin-v5"
    const val OCR_MODEL_DEFAULT = "default"

    /** A page of an Ottoman book read by the Ottoman recognizer. */
    const val OCR_OTTOMAN_VERSION = "ocr-$NORMALIZER_REVISION-ota"

    /**
     * A page of an Ottoman book whose text layer the user asked to replace by the recognizer's
     * reading. It is kept whatever the book's trust choice, until the user asks again.
     */
    const val OCR_OTTOMAN_FORCED_VERSION = "ocr-$NORMALIZER_REVISION-ota-forced"

    /** Base versions an Ottoman page may be stored under. */
    private val OTTOMAN_VERSIONS =
      setOf(
        TEXT_VERSION,
        OCR_OTTOMAN_VERSION,
        OCR_OTTOMAN_FORCED_VERSION,
        TEXT_WITHOUT_OCR_VERSION,
        TEXT_OCR_CHECKED_VERSION,
        EMPTY_VERSION,
      )

    /** Base versions of an Ottoman page whose image the recognizer read. */
    private val OTTOMAN_OCR_RAN = setOf(OCR_OTTOMAN_VERSION, OCR_OTTOMAN_FORCED_VERSION, TEXT_OCR_CHECKED_VERSION)

    /** Separates an Ottoman page's base version from the id of the recognizer choice it was read under. */
    private const val OTTOMAN_VARIANT = ":ota:"
    private const val NO_RECOGNIZER = "none"
    private const val OTTOMAN_IMAGE_PREFIX = "ota-page"
    private const val OTTOMAN_JPEG_QUALITY = 95

    /** The strip recognizer reads each line on its own, so it gets twice the book OCR limit. */
    private const val OTTOMAN_OCR_TIMEOUT_MS = 2 * OCR_TIMEOUT_MS

    private const val TAG = "PageTextSource"
    private const val NEIGHBOR_PAGES = 2
    private val IDENTITY = PageTransform(1f, 1f)
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * [TextNormalizer] repairs broken glyphs only for Turkish, so a page cleaned for Turkish is
     * cached apart from the same page cleaned without a language.
     */
    internal fun version(
      base: String,
      language: String?,
    ): String = if (language == TURKISH) "$base$VARIANT_SEPARATOR$TURKISH" else base

    private const val TURKISH = "tr"
    private const val VARIANT_SEPARATOR = '+'
  }
}

private fun List<TextLine>.letterCount(): Int = sumOf { line -> line.text.count(Char::isLetter) }

/** True when a line holds a word of at least two letters, not only stray marks or single letters. */
private fun List<TextLine>.hasWord(): Boolean = any { line -> line.text.split(WORD_GAP).any { word -> word.count(Char::isLetter) >= 2 } }

private val WORD_GAP = Regex("""\s+""")

/**
 * [tag] in catalog form ("zh-Hant" gives "zh_hant"); any Turkish tag ("tr-TR") becomes "tr", the
 * code the Turkish text repairs and the Turkish cache variant are keyed on. Blank becomes null.
 */
internal fun pageLanguage(tag: String?): String? =
  LanguageCodes.canonical(tag)?.let { code -> if (LanguageCodes.primary(code) == "tr") "tr" else code }

private fun TextLine.scaled(transform: PageTransform): TextLine {
  if (transform.scaleX == 1f && transform.scaleY == 1f) return this
  val sx = transform.scaleX
  val sy = transform.scaleY
  return copy(
    rect = PdfRect(rect.left * sx, rect.top * sy, rect.right * sx, rect.bottom * sy),
    fontSize = fontSize * sy,
    baseline = baseline * sy,
    charX0 = charX0.map { it * sx },
    charX1 = charX1.map { it * sx },
  )
}
