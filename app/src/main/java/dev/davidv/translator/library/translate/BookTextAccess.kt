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
   * Keeps the book's text layers even where the Ottoman quality gate rejects them; pages read
   * from their image under the old choice are read again from the layer on their next request.
   */
  suspend fun trustTextLayer() {}

  /** See [dev.davidv.translator.library.BookTextServices.bookLanguage]. */
  suspend fun language(): BookLanguage

  /** See [dev.davidv.translator.library.BookTextServices.setBookLanguage]. */
  suspend fun setLanguage(
    code: String,
    translate: Boolean,
  )
}
