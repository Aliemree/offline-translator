package dev.davidv.translator.library.translate

import android.util.Log
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.Segmenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The body sentences of page [pageIndex]. [window] holds the pages they were segmented from,
 * `max(0, pageIndex - 2)..pageIndex + 1`, for callers that look at their geometry or OCR hints.
 * [segments] is empty for a page without body text.
 */
data class PageSegments(
  val pageIndex: Int,
  val origin: PageOrigin,
  val segments: List<Segment>,
  val window: List<PageText>,
)

/**
 * The page pipeline every reader of a book's text shares (the pane, and narration later), so a
 * sentence has the same id, text and translation wherever it is shown or spoken.
 *
 * A page is segmented from the window `max(0, p - 2)..p + 1`, so a sentence gets the same id and
 * text from the windows of both pages it crosses. Pages are read in the order p, p + 1, p - 1,
 * p - 2, so OCR for the requested page is queued first; a neighbour that cannot be read counts as
 * an empty page and only page p itself must be readable. Only body text is segmented, on
 * [computeDispatcher]. Translations come from the cache first and only the rest is translated.
 */
class PagePipeline(
  private val pageCount: Int,
  private val pageText: suspend (pageIndex: Int, language: String?, priority: Int, onStage: (PageStage) -> Unit) -> PageText,
  private val cachedTranslations: suspend (segments: List<Segment>, sourceLanguage: String) -> List<TranslatedSegment?>,
  private val translations: suspend (segments: List<Segment>, sourceLanguage: String, priority: Int) -> List<TranslatedSegment>,
  private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
  /**
   * The body sentences of page [pageIndex] of a book in [languageCode]; pages are read at
   * [priority]. [onStage] hears the extraction stages of page [pageIndex] only.
   *
   * @throws dev.davidv.translator.library.text.MissingPackException when the page needs a pack
   *   that is not installed.
   * @throws dev.davidv.translator.library.text.PageExtractionException when the page cannot be read.
   */
  suspend fun pageSegments(
    pageIndex: Int,
    languageCode: String,
    priority: Int,
    onStage: (PageStage) -> Unit = {},
  ): PageSegments {
    require(pageIndex in 0 until pageCount) { "page $pageIndex is out of range 0 until $pageCount" }
    val window = window(pageIndex, languageCode, priority, onStage)
    val page = window.first { it.pageIndex == pageIndex }
    val segments =
      if (page.origin == PageOrigin.EMPTY) {
        emptyList()
      } else {
        // An Ottoman page keeps each character's source, so the pane can map the recognizer's
        // word marks onto its sentences.
        val sources = AppLanguages.isOttoman(languageCode)
        withContext(computeDispatcher) { Segmenter.paneSegments(window, pageIndex, locale(languageCode), keepSources = sources) }
      }
    return PageSegments(pageIndex, page.origin, segments, window)
  }

  /**
   * Turkish translations of [segments] (from [pageSegments]) in the same order. Cached
   * translations are read first; when some are missing, [onCached] receives what the cache had
   * (null for a missing one) before the rest is translated at [priority]. An unreadable cache
   * counts as empty.
   *
   * @throws dev.davidv.translator.library.text.MissingPackException when the pair is not installed.
   * @throws dev.davidv.translator.library.text.TranslationFailedException when no segment could be
   *   translated.
   * @throws IllegalStateException when a result does not match [segments].
   */
  suspend fun translatedPageSegments(
    segments: List<Segment>,
    languageCode: String,
    priority: Int,
    onCached: (List<TranslatedSegment?>) -> Unit = {},
  ): List<TranslatedSegment> {
    val cached =
      try {
        cachedTranslations(segments, languageCode)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Cached translations could not be read", e)
        List(segments.size) { null }
      }
    check(cached.size == segments.size) { "cached translations do not match the page's sentences" }
    if (cached.all { it != null }) return cached.map { checkNotNull(it) }
    onCached(cached)
    val translated = translations(segments, languageCode, priority)
    check(translated.size == segments.size) { "translations do not match the page's sentences" }
    return translated
  }

  /**
   * Pages `max(0, page - 2)..page + 1` read in the order page, page + 1, page - 1, page - 2. A
   * neighbour that cannot be read counts as an empty page; only the page itself must be readable.
   */
  private suspend fun window(
    page: Int,
    code: String,
    priority: Int,
    onStage: (PageStage) -> Unit,
  ): List<PageText> {
    val first = maxOf(0, page - 2)
    val last = minOf(page + 1, pageCount - 1)
    val texts = HashMap<Int, PageText>()
    for (index in listOf(page, page + 1, page - 1, page - 2)) {
      if (index !in first..last) continue
      texts[index] =
        if (index == page) {
          pageText(index, code, priority, onStage)
        } else {
          try {
            pageText(index, code, priority) {}
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            PageText(index, PageOrigin.EMPTY, emptyList(), emptyList())
          }
        }
    }
    return (first..last).map { texts.getValue(it) }
  }

  private fun locale(code: String): Locale = Locale.forLanguageTag(LanguageCodes.primary(code))

  private companion object {
    const val TAG = "PagePipeline"
  }
}
