package dev.davidv.translator.library.translate

import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.Segment

/**
 * The text work of one book as the pane needs it. The application implementation
 * ([dev.davidv.translator.library.BookTextServices.access]) hands out the shared per-book page
 * pipeline and language, so a screen never builds its own.
 */
interface BookTextAccess {
  /** See [PagePipeline.pageSegments]. */
  suspend fun pageSegments(
    pageIndex: Int,
    languageCode: String,
    priority: Int,
    onStage: (PageStage) -> Unit = {},
  ): PageSegments

  /** See [PagePipeline.translatedPageSegments]. */
  suspend fun translatedPageSegments(
    segments: List<Segment>,
    languageCode: String,
    priority: Int,
    onCached: (List<TranslatedSegment?>) -> Unit = {},
  ): List<TranslatedSegment>

  /** See [dev.davidv.translator.library.text.PageTextSource.recognizeAgain]. */
  suspend fun recognizeAgain(pageIndex: Int) {}

  /**
   * Keeps the book's text layers even where the Ottoman quality gate rejects them ([trust] true),
   * or reads such pages from their image again ([trust] false). Pages stored under the old choice
   * follow the new one on their next request; page [pageIndex] does so even when it was recognized
   * again at the user's request.
   */
  suspend fun setTrustTextLayer(
    trust: Boolean,
    pageIndex: Int,
  ) {}

  /** See [dev.davidv.translator.library.text.PageTextSource.readFromLayer]. */
  suspend fun readFromLayer(pageIndex: Int) {}

  /** Whether the book keeps its text layers where the Ottoman quality gate rejects them. */
  suspend fun trustsTextLayer(): Boolean = false

  /** See [BookLanguageResolver.probePage]; null when nothing can probe pages. */
  suspend fun pageLanguage(pageIndex: Int): String? = null

  /** See [dev.davidv.translator.library.BookTextServices.bookLanguage]. */
  suspend fun language(): BookLanguage

  /** See [dev.davidv.translator.library.BookTextServices.setBookLanguage]. */
  suspend fun setLanguage(
    code: String,
    translate: Boolean,
  )
}
