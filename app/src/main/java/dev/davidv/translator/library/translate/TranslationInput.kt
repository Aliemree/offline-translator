package dev.davidv.translator.library.translate

import dev.davidv.translator.library.text.LanguageCodes

/**
 * The text the translation engine sees for one segment. The segment's own text stays as the
 * reader shows it; only the engine input is cleaned of what the models were not trained on.
 */
internal object TranslationInput {
  /** Hebrew points and cantillation marks; maqaf, paseq, sof pasuq and nun hafukha are punctuation and stay. */
  private val HEBREW_MARKS = 0x0591..0x05C7

  private val spaces = Regex(" {2,}")

  /**
   * Engine input for [text] in [sourceLanguage] (any tag). Hebrew loses its vowel points and
   * cantillation marks: the models are trained on unpointed text, and a point that the PDF
   * stored apart from its letter otherwise reaches the translation as a stray mark.
   */
  fun forEngine(
    text: String,
    sourceLanguage: String,
  ): String {
    if (LanguageCodes.primary(LanguageCodes.canonical(sourceLanguage) ?: return text) != HEBREW) return text
    if (text.none(::isHebrewMark)) return text
    return text.filterNot(::isHebrewMark).replace(spaces, " ").trim()
  }

  /**
   * The text a cached translation of [text] is keyed by: the text itself when the engine sees it
   * unchanged, else the text together with the engine input, so a change to the input rules
   * translates the affected segments again instead of serving an old translation.
   */
  fun cacheText(
    text: String,
    sourceLanguage: String,
  ): String {
    val input = forEngine(text, sourceLanguage)
    return if (input == text) text else "$text$KEY_SEPARATOR$input"
  }

  private fun isHebrewMark(c: Char): Boolean = c.code in HEBREW_MARKS && Character.getType(c) == Character.NON_SPACING_MARK.toInt()

  private const val HEBREW = "he"
  private const val KEY_SEPARATOR = '\u0000'
}
