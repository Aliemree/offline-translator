package dev.davidv.translator.library.text

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.util.Log
import dev.davidv.translator.library.OpenGuard
import dev.davidv.translator.library.data.PageTextDao
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.reader.PdfRect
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File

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
  private val openGuard: OpenGuard? = null,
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
    val listeners = ArrayList<(PageStage) -> Unit>()
    lateinit var job: Deferred<PageText>
  }

  // One extraction per page at a time. A later caller for the same page awaits the running one
  // and boosts its queued OCR job to its own priority, so the visible page is never served at the
  // priority of the prefetch that started first.
  private val lock = Any()
  private val inFlight = HashMap<Int, Extraction>()

  /** Number of pages of the book, as the renderer counts them. */
  val pageCount: Int get() = rendererSizes.size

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
      return cached(pageIndex, language)
        ?: extract(pageIndex, language, extraction).let { (page, base) ->
          store(page, version(base, language))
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
  ): PageText? {
    val row = dao.get(bookId, pageIndex) ?: return null
    val base = row.extractorVersion.substringBefore(VARIANT_SEPARATOR)
    val variantFits = language == null || row.extractorVersion == version(base, language)
    val current =
      when (base) {
        TEXT_VERSION -> !readsAgain(pageIndex, language)
        EMPTY_VERSION, OCR_LATIN_V5_VERSION, TEXT_OCR_CHECKED_VERSION -> true
        TEXT_WITHOUT_OCR_VERSION -> !withContext(ioDispatcher) { engine.ocrReady() }
        OCR_DEFAULT_VERSION -> ocrModelsFor(language) == null
        else -> false
      }
    if (!variantFits || !current) return null
    return decode(row.json, pageIndex)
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
        val bitmap = render(pageIndex, size.width)
        try {
          engine.watchedOcrLines(bitmap, AppLanguages.ocrLanguage(language), models, nativeCall()) to PixelSize(bitmap.width, bitmap.height)
        } finally {
          bitmap.recycle()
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
    return PageText(
      pageIndex = pageIndex,
      origin = PageOrigin.OCR,
      lines = classified.body,
      furniture = classified.furniture,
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
    const val NORMALIZER_REVISION = 11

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
