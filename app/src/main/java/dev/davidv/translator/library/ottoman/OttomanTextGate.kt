package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText
import kotlinx.serialization.Serializable

/**
 * Quality of one page's text layer in an Ottoman book. [arabicShare] is the share of letters in the
 * Arabic blocks among all letters; [badShare] the share of private use glyphs and U+FFFD among all
 * visible characters; [lexiconHit] the share of words the Ottoman lexicon knows, or null without a
 * lexicon pack. [passed] is false when the layer is not to be trusted and the page should be read
 * from its image instead.
 */
@Serializable
data class GateResult(
  val arabicShare: Float,
  val badShare: Float,
  val lexiconHit: Float?,
  val passed: Boolean,
)

/** Decides whether the text layer of a page of an Ottoman book can be trusted. */
object OttomanTextGate {
  /** Fewest letters in the Arabic blocks, as a share of all letters. */
  const val MIN_ARABIC_SHARE = 0.70f

  /** Most private use glyphs and U+FFFD, as a share of all visible characters. */
  const val MAX_BAD_SHARE = 0.02f

  /** Fewest words the lexicon knows, as a share of all words, when a lexicon is installed. */
  const val MIN_LEXICON_HIT = 0.40f

  private const val REPLACEMENT_CHARACTER = 0xFFFD

  /**
   * Measures the body and furniture lines of [page]. [lexiconHitRate] gets the page's words, with
   * punctuation trimmed from both ends, and returns the share it knows; null when no lexicon pack is
   * installed, so the lexicon then decides nothing. A page without letters never passes.
   */
  fun check(
    page: PageText,
    lexiconHitRate: ((List<String>) -> Float)?,
  ): GateResult {
    var letters = 0
    var arabic = 0
    var visible = 0
    var bad = 0
    val texts = (page.lines + page.furniture).map { it.text }
    for (text in texts) {
      var i = 0
      while (i < text.length) {
        val codePoint = text.codePointAt(i)
        i += Character.charCount(codePoint)
        if (Character.isWhitespace(codePoint)) continue
        visible++
        if (codePoint == REPLACEMENT_CHARACTER || Character.getType(codePoint) == Character.PRIVATE_USE.toInt()) bad++
        if (Character.isLetter(codePoint)) {
          letters++
          if (isArabicBlock(codePoint)) arabic++
        }
      }
    }
    val arabicShare = if (letters == 0) 0f else arabic.toFloat() / letters
    val badShare = if (visible == 0) 0f else bad.toFloat() / visible
    val lexiconHit = lexiconHitRate?.invoke(wordsOf(texts))
    val passed =
      letters > 0 &&
        arabicShare >= MIN_ARABIC_SHARE &&
        badShare <= MAX_BAD_SHARE &&
        (lexiconHit == null || lexiconHit >= MIN_LEXICON_HIT)
    return GateResult(arabicShare, badShare, lexiconHit, passed)
  }

  /** Whitespace-separated words without leading or trailing punctuation; empty ones are dropped. */
  private fun wordsOf(texts: List<String>): List<String> =
    texts.flatMap { text -> text.split(' ', '\t', '\n') }
      .map { word -> word.trim { !Character.isLetterOrDigit(it) && Character.getType(it) != Character.NON_SPACING_MARK.toInt() } }
      .filter { it.isNotEmpty() }

  /** Arabic, Arabic Supplement, Arabic Extended-A/B and both presentation form blocks. */
  private fun isArabicBlock(codePoint: Int): Boolean =
    codePoint in 0x0600..0x06FF ||
      codePoint in 0x0750..0x077F ||
      codePoint in 0x0870..0x08FF ||
      codePoint in 0xFB50..0xFDFF ||
      codePoint in 0xFE70..0xFEFF
}
