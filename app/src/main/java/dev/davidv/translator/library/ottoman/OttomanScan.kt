package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.scan.lexicon.CorrectionMemory
import dev.davidv.translator.library.scan.lexicon.SuggestionEngine
import dev.davidv.translator.library.scan.lexicon.WordDictionary
import dev.davidv.translator.library.scan.lexicon.WordLookup
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.session.ScanKind
import kotlinx.coroutines.Dispatchers

/** How the scanner reads a session whose language is Ottoman Turkish ([AppLanguages.OTTOMAN]). */
object OttomanScan {
  /**
   * The recognizer of Ottoman pages of [kind]: printed documents are read by [printed]. No
   * recognizer reads Ottoman handwriting (Rika) on the device, so its pages become image pages;
   * the reader can type a page's text on the review screen (`ReviewViewModel.typePage`), and the
   * book gets that text with "Update PDF".
   */
  fun recognizer(
    kind: ScanKind,
    printed: PageRecognizer,
  ): PageRecognizer? =
    when (kind) {
      ScanKind.DOCUMENT -> printed
      ScanKind.HANDWRITING -> null
    }

  /**
   * Review suggestions for Ottoman words: the user's corrections, the [OttomanToggles] variants in
   * the user's Ottoman words ([words], [OttomanUserWords] in the app), and those the
   * transliteration engine ([engine]) reads from its lexicon pack or the user's readings. Without
   * the lexicon pack the engine knows only a few common words and confirms few variants.
   */
  fun suggestions(
    memory: CorrectionMemory,
    words: WordDictionary,
    engine: () -> OtaSentences?,
  ): SuggestionEngine =
    SuggestionEngine(memory, words, Dispatchers.IO, toggles = OttomanToggles::variants) {
      engine()?.let { current -> WordLookup { current.hitRate(listOf(it)) > 0f } }
    }
}
