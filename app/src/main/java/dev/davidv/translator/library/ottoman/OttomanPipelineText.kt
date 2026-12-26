package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TextNormalizer
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.PagePipeline
import dev.davidv.translator.library.translate.TranslatedSegment
import dev.davidv.translator.library.translate.TranslationStatus
import uniffi.bindings.QuoteKind

/**
 * An Ottoman book's text as the shared page pipeline gives it to every reader (the pane, and
 * narration): page text with the user's original-text corrections, and in place of translations
 * the sentences in the book's chosen layer. Nothing is translated and nothing reaches the
 * translation cache; the layers live in [layers]' memory only.
 */
class OttomanPipelineText(
  private val layers: OttomanLayers,
  private val fixes: OttomanFixes,
  private val layerOf: suspend (bookId: String) -> OtaLayer,
  private val quoteKind: (String) -> QuoteKind,
) {
  /** [page] with the user's corrections of its original text; see [OttomanFixes.applyOriginal]. */
  suspend fun original(
    bookId: String,
    page: PageText,
  ): PageText = fixes.applyOriginal(bookId, page).page

  /**
   * [segments] in the book's layer: the Latin or present-day text, or the sentence as written for
   * the original layer and for a sentence without Arabic script. [readPage] gives the pages the
   * sentences were cut from. When the engine cannot run, every sentence keeps its own text.
   */
  suspend fun layerTexts(
    bookId: String,
    segments: List<Segment>,
    readPage: suspend (pageIndex: Int) -> PageText,
  ): List<TranslatedSegment> {
    if (segments.isEmpty()) return emptyList()
    val layer = layerOf(bookId)
    val asWritten = segments.map { TranslatedSegment(it.text, TranslationStatus.TRANSLATED) }
    if (layer == OtaLayer.ORIG) return asWritten
    val pages = segments.flatMap { s -> s.pageSpans.map { it.pageIndex } + s.pageIndex }
    val window = (pages.min()..pages.max()).map { readPage(it) }
    val spans = OtaSpanIndex(window)
    val views = segments.map { if (TextNormalizer.isRtl(it.text)) OttomanSegmentView.of(it, spans, quoteKind(it.text)) else null }
    val made = layers.sentences(bookId, segments, views, window) ?: return asWritten
    return layers.translated(segments, made, layer).mapIndexed { i, t -> t ?: asWritten[i] }
  }

  /**
   * [segments] of book [bookId] as narration speaks them in [layer] (see [OttomanSpeech.spoken]),
   * read with the same engine, corrections and memory cache as the pane, whatever layer the pane
   * shows. [window] holds the pages the segments were cut from. Without the lexicon pack each
   * reading is the spelling rules' estimate and is marked [OtaSpoken.Text.guessed]. Null when the
   * engine cannot run.
   */
  suspend fun spoken(
    bookId: String,
    segments: List<Segment>,
    window: List<PageText>,
    layer: OtaLayer,
  ): List<OtaSpoken?>? {
    if (segments.isEmpty()) return emptyList()
    val spans = OtaSpanIndex(window)
    val views = segments.map { if (TextNormalizer.isRtl(it.text)) OttomanSegmentView.of(it, spans, quoteKind(it.text)) else null }
    val made = layers.sentences(bookId, segments, views, window) ?: return null
    return made.sentences.map { sentence ->
      sentence?.let {
        val spoken = OttomanSpeech.spoken(it, layer)
        if (made.lexiconMissing && spoken is OtaSpoken.Text) spoken.copy(guessed = true) else spoken
      }
    }
  }

  /** Narration's view of book [bookId]: [spoken] with the book fixed. */
  fun narration(bookId: String): OttomanNarrationText =
    OttomanNarrationText { segments, window, layer -> spoken(bookId, segments, window, layer) }
}

/**
 * The page pipeline of book [bookId]. For a book in Ottoman Turkish (when [ottoman] is set) its
 * pages carry the user's original-text corrections and its "translations" are the sentences in the
 * book's layer from [OttomanPipelineText.layerTexts], so [cached] and [translate] (the translation
 * cache and engine) are never called; every other book goes through them.
 */
fun bookPagePipeline(
  bookId: String,
  pageCount: Int,
  pageText: suspend (pageIndex: Int, language: String?, priority: Int, onStage: (PageStage) -> Unit) -> PageText,
  cached: suspend (segments: List<Segment>, sourceLanguage: String) -> List<TranslatedSegment?>,
  translate: suspend (segments: List<Segment>, sourceLanguage: String, priority: Int) -> List<TranslatedSegment>,
  ottoman: OttomanPipelineText?,
): PagePipeline {
  if (ottoman == null) return PagePipeline(pageCount, pageText, cached, translate)
  val text: suspend (Int, String?, Int, (PageStage) -> Unit) -> PageText = { index, language, priority, onStage ->
    val page = pageText(index, language, priority, onStage)
    if (AppLanguages.isOttoman(language)) ottoman.original(bookId, page) else page
  }
  return PagePipeline(
    pageCount = pageCount,
    pageText = text,
    cachedTranslations = { segments, language ->
      if (AppLanguages.isOttoman(language)) {
        // The sentences' pages were read just before they were cut, so they come from the page store.
        ottoman.layerTexts(bookId, segments) { text(it, language, HeavyWorkQueue.PRIORITY_PREFETCH, {}) }
      } else {
        cached(segments, language)
      }
    },
    translations = { segments, language, priority ->
      if (AppLanguages.isOttoman(language)) {
        ottoman.layerTexts(bookId, segments) { text(it, language, priority, {}) }
      } else {
        translate(segments, language, priority)
      }
    },
  )
}
