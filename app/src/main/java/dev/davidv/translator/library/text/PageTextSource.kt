package dev.davidv.translator.library.text

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.util.Log
import dev.davidv.translator.library.data.PageTextDao
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** A page whose body has fewer letters than this is not trusted to carry the page's text. */
const val MIN_BODY_LETTERS = 20

/** Share of the page covered by images from which a page without enough text is read by OCR. */
const val SCANNED_IMAGE_COVERAGE = 0.5f

/**
 * Text of the pages of one book: from the PDF text layer when it holds the page's text, by OCR
 * when the page is a scanned image, and empty when it has neither. Results are cached in Room and
 * reused while their extractor version is current.
 *
 * Text-layer boxes are scaled to the renderer's page size ([rendererSizes]) so they land on the
 * drawn page; OCR boxes are measured on a rendered bitmap and already match it. OCR runs through
 * [queue], so it never overlaps other heavy work.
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
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  // One extraction per page at a time; a second caller waits and then reads the cached result,
  // so a page is never read by OCR twice in parallel.
  private val pageLocks = ConcurrentHashMap<Int, Mutex>()

  /**
   * Text of page [pageIndex]. [bookLanguage] may be a full tag ("tr-TR"); only its primary
   * subtag is used. [priority] is the [HeavyWorkQueue] priority of an OCR job for this page.
   *
   * @throws MissingPackException when the page needs OCR and no OCR engine is installed.
   * @throws PageExtractionException when the page cannot be read.
   */
  suspend fun pageText(
    pageIndex: Int,
    bookLanguage: String?,
    priority: Int,
  ): PageText {
    if (pageIndex !in rendererSizes.indices) {
      throw PageExtractionException("page $pageIndex is out of range 0..${rendererSizes.lastIndex}")
    }
    val language = primaryLanguageSubtag(bookLanguage)
    return pageLocks.getOrPut(pageIndex) { Mutex() }.withLock {
      cached(pageIndex, language) ?: extract(pageIndex, language, priority).also { store(it, language) }
    }
  }

  private suspend fun cached(
    pageIndex: Int,
    language: String?,
  ): PageText? {
    val row = dao.get(bookId, pageIndex) ?: return null
    val expected =
      when (row.origin) {
        PageOrigin.TEXT.name -> version(TEXT_VERSION, language)
        PageOrigin.EMPTY.name -> version(EMPTY_VERSION, language)
        PageOrigin.OCR.name -> version(ocrVersion(ocrModelsFor(language)), language)
        else -> return null
      }
    if (row.extractorVersion != expected) return null
    return try {
      json.decodeFromString(PageText.serializer(), row.json).takeIf { it.pageIndex == pageIndex }
    } catch (e: SerializationException) {
      // An unreadable row is extracted again and overwritten.
      Log.w(TAG, "Cached text of page $pageIndex is unreadable", e)
      null
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "Cached text of page $pageIndex is unreadable", e)
      null
    }
  }

  private suspend fun extract(
    pageIndex: Int,
    language: String?,
    priority: Int,
  ): PageText {
    // Two pages on each side let running heads that alternate between left and right pages
    // repeat on three pages.
    val indices = (pageIndex - NEIGHBOR_PAGES..pageIndex + NEIGHBOR_PAGES).filter { it in rendererSizes.indices }
    val layouts = withContext(ioDispatcher) { engine.pageLayouts(bookFile, indices) }
    val page =
      layouts.getOrNull(indices.indexOf(pageIndex))
        ?: throw PageExtractionException("page $pageIndex is missing from the extracted layouts")
    val neighbors = layouts.filter { it !== page }
    val classified = PageFurniture.classify(page, neighbors, PageOrigin.TEXT, language)
    val letters = classified.body.sumOf { line -> line.text.count(Char::isLetter) }
    return when {
      letters >= MIN_BODY_LETTERS -> textPage(pageIndex, page, classified, PageOrigin.TEXT)
      page.imageCoverage >= SCANNED_IMAGE_COVERAGE -> ocrPage(pageIndex, page, neighbors, language, priority)
      // A short text page without a page image, such as a chapter title, keeps its text.
      letters > 0 -> textPage(pageIndex, page, classified, PageOrigin.TEXT)
      // Lines without letters ("* * *", a lone year) stay visible but are not read or translated.
      else -> textPage(pageIndex, page, ClassifiedPage(emptyList(), classified.furniture + classified.body), PageOrigin.EMPTY)
    }
  }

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
    )
  }

  private suspend fun ocrPage(
    pageIndex: Int,
    page: RawPageLayout,
    neighbors: List<RawPageLayout>,
    language: String?,
    priority: Int,
  ): PageText {
    if (!withContext(ioDispatcher) { engine.ocrReady() }) throw MissingPackException(MissingPackKind.OCR, language)
    val models = ocrModelsFor(language)
    val renderer = rendererSizes[pageIndex]
    val size = PageGeometry.ocrRenderSize(renderer, page.imagePxPerPt)
    val (lines, bitmapSize) =
      queue.run(priority) {
        val bitmap = render(pageIndex, size.width)
        try {
          engine.ocrLines(bitmap, language, models) to PixelSize(bitmap.width, bitmap.height)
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
    language: String?,
  ) {
    val base =
      when (page.origin) {
        PageOrigin.TEXT -> TEXT_VERSION
        PageOrigin.EMPTY -> EMPTY_VERSION
        PageOrigin.OCR -> if (page.ocrModel == OCR_MODEL_LATIN_V5) OCR_LATIN_V5_VERSION else OCR_DEFAULT_VERSION
      }
    val row =
      PageTextEntity(
        bookId = bookId,
        pageIndex = page.pageIndex,
        origin = page.origin.name,
        json = json.encodeToString(PageText.serializer(), page),
        extractorVersion = version(base, language),
      )
    try {
      dao.upsert(row)
    } catch (e: SQLiteException) {
      Log.w(TAG, "Text of page ${page.pageIndex} was not cached", e)
    }
  }

  /** The Latin v5 recognizer is used for the languages it was measured on, when installed. */
  private suspend fun ocrModelsFor(language: String?): OcrModelPaths? =
    if (language in OcrQualityPack.LANGUAGES) withContext(ioDispatcher) { ocrModels() } else null

  companion object {
    const val TEXT_VERSION = "text-1"
    const val OCR_LATIN_V5_VERSION = "ocr-1-latin-v5"
    const val OCR_DEFAULT_VERSION = "ocr-1-default"
    const val EMPTY_VERSION = "empty-1"
    const val OCR_MODEL_LATIN_V5 = "latin-v5"
    const val OCR_MODEL_DEFAULT = "default"

    private const val TAG = "PageTextSource"
    private const val NEIGHBOR_PAGES = 2
    private val IDENTITY = PageTransform(1f, 1f)
    private val json = Json { ignoreUnknownKeys = true }

    private fun ocrVersion(models: OcrModelPaths?): String = if (models != null) OCR_LATIN_V5_VERSION else OCR_DEFAULT_VERSION

    /**
     * [TextNormalizer] repairs broken glyphs only for Turkish, so a page cleaned for Turkish is
     * cached apart from the same page cleaned without a language.
     */
    internal fun version(
      base: String,
      language: String?,
    ): String = if (language == TURKISH) "$base+$TURKISH" else base

    private const val TURKISH = "tr"
  }
}

/** "tr-TR", "TR" and "tr_TR" become "tr"; a blank or missing tag becomes null. */
internal fun primaryLanguageSubtag(tag: String?): String? =
  tag
    ?.trim()
    ?.substringBefore('-')
    ?.substringBefore('_')
    ?.lowercase(Locale.ROOT)
    ?.takeIf { it.isNotEmpty() }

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
