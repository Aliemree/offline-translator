package dev.davidv.translator.library.narration

import dev.davidv.translator.library.narration.text.TurkishSpeechNormalizer
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OtaSpoken
import dev.davidv.translator.library.ottoman.OttomanNarrationText
import dev.davidv.translator.library.ottoman.OttomanSpeech
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TranslationFailedException
import dev.davidv.translator.library.translate.BookTextAccess
import dev.davidv.translator.library.translate.TranslationStatus

/**
 * Narration pages built from the shared page pipeline of [text], so a spoken sentence has the
 * same id, text and translation as the one the pane shows.
 *
 * A sentence that crosses a page break is spoken once, on the page it starts on. In translation
 * mode only those sentences are translated; a sentence the engine could not translate, or whose
 * translation has no letter or digit although its source has one, is skipped with
 * [SkipReason.TRANSLATION] instead of being spoken in the source language, and a suspect
 * translation is spoken. A source sentence without a letter or digit (a scene break such as
 * `* * *`) is not spoken and not reported.
 *
 * A book in Ottoman Turkish ([NarrationSource.otaLayer] set) is read from that layer through
 * [ottoman], never through the translation engine: a quotation is skipped with [SkipReason.QUOTE]
 * (a quotation inside a spoken sentence is left out of it and reported the same way),
 * a sentence left with nothing to say (every word unreadable) with [SkipReason.TRANSLATION], and
 * circumflexes are folded for the voice only ([TurkishSpeechNormalizer.foldCircumflex]). The
 * sentence keeps the id and boxes of its source sentence, so the page and the pane highlight the
 * Arabic-script original. A sentence without an Ottoman reading (mostly Latin text) is read as
 * written without its Arabic-script words, which are reported as [SkipReason.QUOTE]. Without
 * [ottoman], or when its engine cannot run, the page fails with [OttomanReadingFailedException]
 * rather than reading Arabic script. Without the lexicon pack the engine's rule-based readings are
 * spoken and each item is marked [NarrationItem.guessedReading], so the bar says they are estimates.
 */
class NarrationScript(
  private val text: BookTextAccess,
  override val pageCount: Int,
  private val source: NarrationSource,
  private val normalize: (String) -> String = TurkishSpeechNormalizer::normalize,
  private val ottoman: OttomanNarrationText? = null,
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
    source.otaLayer?.let { layer -> return ottomanPage(pageIndex, own, page.window, layer, trustedPages, page.segments) }
    val items = ArrayList<NarrationItem>(own.size)
    val skipped = ArrayList<SkippedSegment>()
    // A null text marks a sentence the engine could not translate.
    val texts: List<String?> =
      if (source.translate) {
        val translations = text.translatedPageSegments(own, source.bookLanguage, priority)
        if (translations.size != own.size) {
          throw TranslationFailedException("got ${translations.size} translations for ${own.size} segments")
        }
        translations.map { if (it.status == TranslationStatus.FAILED) null else it.text }
      } else {
        own.map { it.text }
      }
    own.forEachIndexed { i, segment ->
      val written = texts[i]
      val spoken = written?.let { if (source.normalize) normalize(it) else it }
      if (spoken != null && isSpeakable(spoken)) {
        items += item(segment, spoken, trustedPages, endsParagraph = endsParagraph(segment, page.segments))
      } else if (written == null || (source.translate && isSpeakable(segment.text))) {
        skipped += SkippedSegment(segment.id, segment.pageIndex, SkipReason.TRANSLATION)
      }
    }
    return PageScript.Items(pageIndex, items, skipped)
  }

  private suspend fun ottomanPage(
    pageIndex: Int,
    own: List<Segment>,
    window: List<PageText>,
    layer: OtaLayer,
    trustedPages: Set<Int>,
    all: List<Segment>,
  ): PageScript {
    val reader = ottoman ?: throw OttomanReadingFailedException("no Ottoman reader")
    val spoken = reader.sentences(own, window, layer) ?: throw OttomanReadingFailedException("Ottoman engine cannot run")
    if (spoken.size != own.size) throw OttomanReadingFailedException("got ${spoken.size} Ottoman sentences for ${own.size} segments")
    val items = ArrayList<NarrationItem>(own.size)
    val skipped = ArrayList<SkippedSegment>()
    own.forEachIndexed { i, segment ->
      val sentence = spoken[i]
      if (sentence == OtaSpoken.Quote) {
        skipped += SkippedSegment(segment.id, segment.pageIndex, SkipReason.QUOTE)
        return@forEachIndexed
      }
      val written = (sentence as? OtaSpoken.Text)?.text ?: OttomanSpeech.withoutArabicScript(segment.text)
      // Arabic script left out of a spoken sentence is a quotation part the listener does not hear.
      val droppedQuote =
        when (sentence) {
          is OtaSpoken.Text -> sentence.droppedQuote
          else -> OttomanSpeech.hasArabicLetter(segment.text)
        }
      val said = normalize(TurkishSpeechNormalizer.foldCircumflex(written))
      if (isSpeakable(said)) {
        items +=
          item(
            segment,
            said,
            trustedPages,
            guessed = (sentence as? OtaSpoken.Text)?.guessed == true,
            endsParagraph = endsParagraph(segment, all),
          )
        if (droppedQuote) skipped += SkippedSegment(segment.id, segment.pageIndex, SkipReason.QUOTE)
      } else if (isSpeakable(segment.text)) {
        skipped += SkippedSegment(segment.id, segment.pageIndex, if (droppedQuote) SkipReason.QUOTE else SkipReason.TRANSLATION)
      }
    }
    return PageScript.Items(pageIndex, items, skipped)
  }

  private fun isSpeakable(text: String) = text.any { it.isLetterOrDigit() }

  /**
   * Whether [segment] is the last sentence of its paragraph: the sentence after it in reading
   * order ([segments], the page window) starts another paragraph. The last sentence of the window
   * does not count, since the paragraph may go on past it.
   */
  private fun endsParagraph(
    segment: Segment,
    segments: List<Segment>,
  ): Boolean {
    val i = segments.indexOfFirst { it.id == segment.id }
    val next = segments.getOrNull(i + 1) ?: return false
    return i >= 0 && next.paragraphIndex != segment.paragraphIndex
  }

  private fun item(
    segment: Segment,
    spoken: String,
    trustedPages: Set<Int>,
    guessed: Boolean = false,
    endsParagraph: Boolean = false,
  ) = NarrationItem(
    segmentId = segment.id,
    pageIndex = segment.pageIndex,
    index = segment.index,
    spokenText = spoken,
    language = source.voiceLanguage,
    spans = segment.pageSpans.filter { it.pageIndex in trustedPages },
    guessedReading = guessed,
    endsParagraph = endsParagraph,
  )
}

/** The Ottoman reading of a page could not be made: no transliteration engine ran for it. */
class OttomanReadingFailedException(
  message: String,
) : Exception(message)
