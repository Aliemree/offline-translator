package dev.davidv.translator

import java.text.Normalizer
import java.util.Locale

private val COMBINING_MARKS = Regex("\\p{Mn}+")

/**
 * Upper-cases a label with the casing rules of the UI language, so a Turkish UI shows
 * "İNGİLİZCE" for "İngilizce" instead of the root-locale "INGILIZCE".
 */
fun String.uppercaseForUi(locale: Locale = Locale.getDefault()): String = uppercase(locale)

/**
 * Search key of [text]: lower case with the dotted and dotless i forms (İ, I, ı, i) merged
 * and diacritics removed, so "ingiliz" finds "İngilizce", "turk" finds "Türkçe" and "INGILIZCE"
 * finds "İngilizce" whatever the device language is. In Arabic script the Arabic and Persian
 * forms of kaf and yeh are merged (an Ottoman layer and a Persian or Arabic keyboard mix them),
 * vowel marks are removed and the zero-width non-joiner and the kashida are dropped. Every
 * character folds to at most one character before the vowel marks are removed.
 */
fun searchFold(text: String): String {
  val dotless =
    buildString(text.length) {
      for (c in text) {
        when (c) {
          'İ', 'I', 'ı' -> append('i')
          '\u0643' -> append('\u06A9')
          '\u064A', '\u0649' -> append('\u06CC')
          '\u200C', '\u0640' -> Unit
          else -> append(c)
        }
      }
    }
  val decomposed = Normalizer.normalize(dotless.lowercase(Locale.ROOT), Normalizer.Form.NFD)
  return COMBINING_MARKS.replace(decomposed, "")
}

/** Whether [query] appears in any of [fields], compared with [searchFold]. A blank query matches. */
fun matchesSearch(
  query: String,
  vararg fields: String,
): Boolean {
  val needle = searchFold(query.trim())
  if (needle.isEmpty()) return true
  return fields.any { searchFold(it).contains(needle) }
}
