package dev.davidv.translator

import dev.davidv.translator.library.text.UnicodeScripts

/**
 * Rewrites the academic romanization of Arabic-script text (ICU's Arabic-Latin, close to ISO 233:
 * "ạlṭqs", "sẖkrạ") in the Turkish alphabet, as Turkish readers know Arabic words: ş for ش, ğ for
 * غ, h for ح and خ, c for ج, v for و, e for ة, and the article as "el-" ("el-tks", "şkra"). The
 * romanization keeps what the script writes: unvowelled text gives consonants only, and no
 * rewriting can add the short vowels the page does not show.
 */
object TurkishArabicLetters {
  /** Romanized letters and their Turkish spelling; longer sequences first, so "sẖ" wins over "s". */
  private val letters =
    linkedMapOf(
      "ạ̉" to "a",
      "ạ̹" to "i",
      "ậ" to "â",
      "ạ" to "a",
      "tẖ" to "s",
      "kẖ" to "h",
      "dẖ" to "z",
      "sẖ" to "ş",
      "gẖ" to "ğ",
      "cẖ" to "ç",
      "zẖ" to "j",
      "w̉" to "'",
      "y̱" to "a",
      "y̰" to "y",
      "ḥ" to "h",
      "ṣ" to "s",
      "ḍ" to "z",
      "ṭ" to "t",
      "ẓ" to "z",
      "ḵ" to "k",
      "ỷ" to "'",
      "ẗ" to "e",
      "ʿ" to "'",
      "ʾ" to "'",
      "q" to "k",
      "w" to "v",
      "j" to "c",
    )

  private val letter = Regex(letters.keys.joinToString("|") { Regex.escape(it) })

  /** The article "al" at a word start, before at least two more letters. */
  private val article = Regex("(?<!\\p{L})al(?=\\p{L}{2})")

  /** [romanized], the Arabic-Latin romanization of Arabic-script text, in Turkish letters. */
  fun fromRomanization(romanized: String): String {
    if (!letter.containsMatchIn(romanized)) return romanized
    val turkish = letter.replace(romanized) { letters.getValue(it.value) }
    return article.replace(turkish, "el-")
  }

  /** True when [text] has a letter of the Arabic script (Arabic, Persian, Urdu, Ottoman). */
  fun isArabicScript(text: String): Boolean =
    text.any { Character.isLetter(it) && UnicodeScripts.of(it.code) == UnicodeScripts.Script.ARABIC }
}
