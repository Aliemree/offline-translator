package dev.davidv.translator.library.narration

import dev.davidv.translator.library.narration.text.TurkishSpeechNormalizer
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.translate.BookTextAccess
import dev.davidv.translator.library.translate.TranslationStatus

/**
 * Narration pages built from the shared page pipeline of [text], so a spoken sentence has the
 * same id, text and translation as the one the pane shows.
 *
 * A sentence that crosses a page break is spoken once, on the page it starts on. In translation
 * mode only those sentences are translated; a sentence the engine could not translate is
 * skipped with [SkipReason.TRANSLATION] instead of being spoken in the source language, and a
 * suspect translation is spoken. A sentence without a letter or digit (a scene break such as
 * `* * *`) is not spoken and not reported.
 */
class NarrationScript(
  private val text: BookTextAccess,
  override val pageCount: Int,
  private val source: NarrationSource,
  private val normalize: (String) -> String = TurkishSpeechNormalizer::normalize,
) : NarrationPages {
  override suspend fun page(
    pageIndex: Int,
    priority: Int,
  ): PageScript {
    val page = text.pageSegments(pageIndex, source.bookLanguage, priority)
    if (page.segments.isEmpty()) return PageScript.NoText(pageIndex)
    val own = page.segments.filter { it.pageIndex == pageIndex }
    if (own.isEmpty()) return PageScript.Items(pageIndex, emptyList(), emptyList())

    val trustedPages = page.window.filter { it.geometryTrusted }.mapTo(HashSet()) { it.pageIndex }
    val items = ArrayList<NarrationItem>(own.size)
    val skipped = ArrayList<SkippedSegment>()
    val texts: List<String?> =
      if (source.translate) {
        val translations = text.translatedPageSegments(own, source.bookLanguage, priority)
        check(translations.size == own.size) { "got ${translations.size} translations for ${own.size} segments" }
        translations.mapIndexed { i, translation ->
          if (translation.status == TranslationStatus.FAILED) {
            skipped += SkippedSegment(own[i].id, own[i].pageIndex, SkipReason.TRANSLATION)
            null
          } else {
            translation.text
          }
        }
      } else {
        own.map { it.text }
      }
    own.forEachIndexed { i, segment ->
      val written = texts[i] ?: return@forEachIndexed
      val spoken = if (source.normalize) normalize(written) else written
      if (spoken.any { it.isLetterOrDigit() }) {
        items += item(segment, spoken, trustedPages)
      }
    }
    return PageScript.Items(pageIndex, items, skipped)
  }

  private fun item(
    segment: Segment,
    spoken: String,
    trustedPages: Set<Int>,
  ) = NarrationItem(
    segmentId = segment.id,
    pageIndex = segment.pageIndex,
    index = segment.index,
    spokenText = spoken,
    language = source.voiceLanguage,
    spans = segment.pageSpans.filter { it.pageIndex in trustedPages },
  )
}
