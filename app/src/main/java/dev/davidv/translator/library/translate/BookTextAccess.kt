package dev.davidv.translator.library.translate

import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment

/**
 * The text work of one book as the pane needs it. The application implementation
 * ([dev.davidv.translator.library.BookTextServices.access]) hands out the shared per-book page text source, translation
 * repository and language, so a screen never builds its own.
 */
interface BookTextAccess {
  /** See [dev.davidv.translator.library.text.PageTextSource.pageText]. */
  suspend fun pageText(
    pageIndex: Int,
    language: String?,
    priority: Int,
    onStage: (PageStage) -> Unit = {},
  ): PageText

  /** See [TranslationRepository.cached]. */
  suspend fun cachedTranslations(
    segments: List<Segment>,
    sourceLanguage: String,
  ): List<TranslatedSegment?>

  /** See [TranslationRepository.translations]. */
  suspend fun translations(
    segments: List<Segment>,
    sourceLanguage: String,
    priority: Int,
  ): List<TranslatedSegment>

  /** See [dev.davidv.translator.library.BookTextServices.bookLanguage]. */
  suspend fun language(): BookLanguage

  /** See [dev.davidv.translator.library.BookTextServices.setBookLanguage]. */
  suspend fun setLanguage(
    code: String,
    translate: Boolean,
  )
}
