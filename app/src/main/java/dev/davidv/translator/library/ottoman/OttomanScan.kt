package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.scan.lexicon.CorrectionMemory
import dev.davidv.translator.library.scan.lexicon.SuggestionEngine
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.scan.lexicon.WordLookup
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.session.ScanKind
import kotlinx.coroutines.Dispatchers

/** How the scanner reads a session whose language is Ottoman Turkish ([AppLanguages.OTTOMAN]). */
object OttomanScan {
  /**
   * The recognizer of Ottoman pages of [kind]: printed documents are read by [printed]. No
   * recognizer reads Ottoman handwriting (Rika) on the device, so its pages become image pages and
   * their text is typed by hand on the review screen.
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
   * Review suggestions for Ottoman words: the user's corrections and words, and the
   * [OttomanToggles] variants the transliteration engine ([engine]) can read. Without the lexicon
   * pack the engine reads by rules only and confirms few variants.
   */
  fun suggestions(
    memory: CorrectionMemory,
    lexicon: UserLexicon,
    engine: () -> OtaSentences?,
  ): SuggestionEngine =
    SuggestionEngine(memory, lexicon, Dispatchers.IO, toggles = OttomanToggles::variants) {
      engine()?.let { current -> WordLookup { current.hitRate(listOf(it)) > 0f } }
    }
}
