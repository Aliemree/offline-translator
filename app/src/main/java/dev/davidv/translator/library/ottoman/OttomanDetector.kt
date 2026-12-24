package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.TextNormalizer
import uniffi.bindings.OtaLabel

/**
 * Adds Ottoman Turkish to a general language detector (CLD2). CLD2 has no Ottoman model and reads
 * Ottoman text as Persian, Arabic or Urdu, so the rule detector [detectOttoman] decides every text
 * that CLD2 names one of those languages or that is written in Arabic script.
 *
 * - A text the rules cannot decide gives null: CLD2 would name an Ottoman page Persian or Arabic,
 *   so such a page abstains and a book of mostly undecided pages is left to the user's choice.
 * - When CLD2 names another Arabic-script language (Pashto, Kurdish, Sindhi, Uyghur), only an
 *   Ottoman result replaces it; the rules know no other language of that script.
 * - Any other text never reaches the rule detector.
 */
class OttomanDetector(
  private val detectOttoman: (String) -> OtaLabel,
) {
  fun wrap(cld: suspend (String) -> String?): suspend (String) -> String? =
    { text ->
      val general = cld(text)
      val primary = LanguageCodes.canonical(general)?.let(LanguageCodes::primary)
      when {
        primary in OTHER_SCRIPT_LANGUAGES ->
          if (isArabicScript(text) && detectOttoman(text) == OtaLabel.OTTOMAN) AppLanguages.OTTOMAN else general
        primary in RULE_LANGUAGES || isArabicScript(text) ->
          when (detectOttoman(text)) {
            OtaLabel.OTTOMAN -> AppLanguages.OTTOMAN
            OtaLabel.PERSIAN -> PERSIAN
            OtaLabel.ARABIC -> ARABIC
            OtaLabel.URDU -> URDU
            OtaLabel.UNDECIDED -> null
            OtaLabel.NOT_ARABIC_SCRIPT -> general
          }
        else -> general
      }
    }

  private companion object {
    const val PERSIAN = "fa"
    const val ARABIC = "ar"
    const val URDU = "ur"

    // The Arabic-script languages the rule detector names.
    val RULE_LANGUAGES = setOf(PERSIAN, ARABIC, URDU)

    // Other languages written in Arabic script (Pashto, Kurdish, Sindhi, Uyghur, Kashmiri, Western
    // Punjabi, Balochi, South Azerbaijani): the rules may only turn them into Ottoman.
    val OTHER_SCRIPT_LANGUAGES = setOf("ps", "ku", "ckb", "sd", "ug", "ks", "pnb", "bal", "azb")

    /**
     * True when [text] reads right to left and at least half of its right-to-left letters are in
     * Arabic script, so Hebrew text never reaches the rule detector.
     */
    fun isArabicScript(text: String): Boolean {
      if (!TextNormalizer.isRtl(text)) return false
      var arabic = 0
      var rightToLeft = 0
      var i = 0
      while (i < text.length) {
        val codePoint = text.codePointAt(i)
        if (Character.isLetter(codePoint)) {
          when (Character.getDirectionality(codePoint)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> {
              rightToLeft++
              if (isArabicBlock(codePoint)) arabic++
            }
          }
        }
        i += Character.charCount(codePoint)
      }
      return arabic > 0 && arabic * 2 >= rightToLeft
    }

    // Unicode blocks of the Arabic script, presentation forms included. Ranges are used because
    // Character.UnicodeScript needs API 24.
    fun isArabicBlock(codePoint: Int): Boolean =
      codePoint in 0x0600..0x06FF ||
        codePoint in 0x0750..0x077F ||
        codePoint in 0x08A0..0x08FF ||
        codePoint in 0xFB50..0xFDFF ||
        codePoint in 0xFE70..0xFEFF
  }
}
