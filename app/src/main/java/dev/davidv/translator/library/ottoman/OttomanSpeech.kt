package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.QuoteKind
import uniffi.bindings.WordLevel

/** One sentence of an Ottoman book as narration speaks it. */
sealed interface OtaSpoken {
  /**
   * The sentence in the chosen layer, without Arabic script and without unreadable-word
   * placeholders. [droppedQuote] is true when Arabic-script text was left out of it, such as a
   * quotation inside the sentence, so the listener is told that part was not read. [guessed] is
   * true when the reading was made by spelling rules alone, without the lexicon pack.
   */
  data class Text(
    val text: String,
    val droppedQuote: Boolean = false,
    val guessed: Boolean = false,
  ) : OtaSpoken

  /** An Arabic or Persian quotation copied as written: no voice reads it, so it is passed over in silence. */
  data object Quote : OtaSpoken
}

/**
 * The Ottoman sentences of a book in one layer, as narration speaks them. [sentences] returns one
 * entry per segment of [segments] (null for a sentence without an Ottoman original, which is read
 * as written), or null when the transliteration engine cannot run. [window] holds the pages the
 * segments were cut from. [layer] is never [OtaLayer.ORIG].
 */
fun interface OttomanNarrationText {
  suspend fun sentences(
    segments: List<Segment>,
    window: List<PageText>,
    layer: OtaLayer,
  ): List<OtaSpoken?>?
}

object OttomanSpeech {
  // Arabic, Arabic Supplement, Arabic Extended-A and the presentation forms: letters no Turkish
  // voice reads, so they never reach the synthesizer. The zero-width joiners (U+200C, U+200D) of
  // Ottoman print go with them; they are not whitespace, so space tidying would keep them.
  private val arabicScript = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF\\uFB50-\\uFDFF\\uFE70-\\uFEFF\\u200C\\u200D]+")

  // Stands in for removed Arabic script until the empty pairs around it are dropped.
  private const val REMOVED = '\u0000'
  private val spaces = Regex("""\s{2,}""")
  private val spaceBeforePunctuation = Regex("""\s+(?=[,.;:!?…)\]»])""")

  // Quotation marks and brackets left with nothing between them once their Arabic script is gone.
  // Each pair must have held removed script, so a closing and an opening straight quote of two
  // separate quotations are never taken for one empty pair.
  private val emptyPair =
    Regex(
      listOf("«" to "»", "“" to "”", "\"" to "\"", "(" to ")", "[" to "]").joinToString("|") { (open, close) ->
        Regex.escape(open) + "[\\s\u0000]*\u0000[\\s\u0000]*" + Regex.escape(close)
      },
    )

  /**
   * [sentence] as narration speaks it in [layer]. A sentence the engine copied as an Arabic or
   * Persian quotation is [OtaSpoken.Quote]. Otherwise the layer text is spoken without the
   * placeholder of each unreadable word (it has no reading to say) and without any Arabic-script
   * letters left in it, such as a word copied as written; the text is then marked
   * [OtaSpoken.Text.droppedQuote].
   */
  fun spoken(
    sentence: OtaSentence,
    layer: OtaLayer,
  ): OtaSpoken {
    require(layer != OtaLayer.ORIG) { "the original layer is never spoken" }
    val words = sentence.tokens.filter { it.source != OtaSource.PUNCT && it.source != OtaSource.NUMBER }
    if (sentence.quote != QuoteKind.NONE && words.isNotEmpty() && words.all { it.source == OtaSource.QUOTE }) {
      return OtaSpoken.Quote
    }
    val text = if (layer == OtaLayer.LATN) sentence.latin else sentence.modern
    val ranges = if (layer == OtaLayer.LATN) sentence.latinRanges else sentence.modernRanges
    val cut =
      ranges
        .filter { range ->
          val token = sentence.tokens.getOrNull(range.token.toInt())
          token != null && token.ocrLevel == WordLevel.UNREADABLE && token.latin.isEmpty() && range.end > range.start
        }.sortedBy { it.start }
    val kept =
      buildString(text.length) {
        var at = 0
        for (range in cut) {
          val start = range.start.toInt().coerceIn(at, text.length)
          append(text, at, start)
          at = range.end.toInt().coerceIn(start, text.length)
        }
        append(text, at, text.length)
      }
    return OtaSpoken.Text(withoutArabicScript(kept), droppedQuote = hasArabicLetter(kept))
  }

  /** True when [text] holds an Arabic-script letter, which narration leaves out and reports. */
  fun hasArabicLetter(text: String) = arabicScript.findAll(text).any { match -> match.value.any(Char::isLetter) }

  /**
   * [text] with every Arabic-script letter removed, the quotation marks and brackets left empty
   * by it dropped, and the spaces left behind tidied.
   */
  fun withoutArabicScript(text: String): String {
    val marked = arabicScript.replace(text, " $REMOVED ")
    val removed = emptyPair.replace(marked, " ").replace(REMOVED, ' ')
    return spaceBeforePunctuation.replace(spaces.replace(removed, " "), "").trim()
  }
}
