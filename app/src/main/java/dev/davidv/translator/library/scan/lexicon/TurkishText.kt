package dev.davidv.translator.library.scan.lexicon

import java.util.Locale

/**
 * Turkish word forms for lookups in the user's dictionary, the correction memory and word lists.
 *
 * [fold] gives the key every lookup uses, and it matches the native recognizer's own key, so a word
 * the user added counts as known while a page is read. [toggles] lists the forms a word takes when
 * letters the recognizer often confuses are swapped for their Turkish pair.
 */
object TurkishText {
  val TR: Locale = Locale.forLanguageTag("tr-TR")

  /** Each letter that has a Turkish pair, with that pair; the dotted and dotless i form two pairs. */
  private val PAIRS: Map<Char, Char> =
    listOf(
      'ı' to 'i',
      's' to 'ş',
      'c' to 'ç',
      'g' to 'ğ',
      'o' to 'ö',
      'u' to 'ü',
      'I' to 'İ',
      'S' to 'Ş',
      'C' to 'Ç',
      'G' to 'Ğ',
      'O' to 'Ö',
      'U' to 'Ü',
    ).flatMap { (a, b) -> listOf(a to b, b to a) }.toMap()

  /**
   * The lookup key of [word]: punctuation at both ends removed, then lower case by Turkish rules
   * (`I` → `ı`, `İ` → `i`). The key never holds U+0307 (combining dot above): `I` followed by
   * that dot folds like `İ`, and the dot after any other letter is dropped.
   */
  fun fold(word: String): String {
    val trimmed = word.trim { !it.isLetterOrDigit() }
    val out = StringBuilder(trimmed.length)
    var i = 0
    while (i < trimmed.length) {
      val c = trimmed[i]
      when {
        c == 'I' && trimmed.getOrNull(i + 1) == COMBINING_DOT -> {
          out.append('i')
          i++
        }
        c == 'I' -> out.append('ı')
        c == 'İ' -> out.append('i')
        c == COMBINING_DOT -> Unit
        else -> out.append(c.toString().lowercase(TR))
      }
      i++
    }
    return out.toString()
  }

  private const val COMBINING_DOT = '\u0307'

  /**
   * Forms of [word] with one or more letters swapped for their Turkish pair (ı↔i, s↔ş, c↔ç, g↔ğ,
   * o↔ö, u↔ü and the capitals I↔İ, S↔Ş, C↔Ç, G↔Ğ, O↔Ö, U↔Ü), without [word] itself.
   *
   * Forms with fewer swaps come first, and among equal counts the earlier swapped positions first,
   * so the list is the same on every call and the closest forms survive the cap of [maxVariants].
   */
  fun toggles(
    word: String,
    maxVariants: Int = 256,
  ): List<String> {
    if (maxVariants <= 0) return emptyList()
    val positions = word.indices.filter { word[it] in PAIRS }
    val out = ArrayList<String>()
    for (count in 1..positions.size) {
      val chosen = IntArray(count) { it }
      while (true) {
        val chars = word.toCharArray()
        for (i in chosen) chars[positions[i]] = PAIRS.getValue(word[positions[i]])
        out += String(chars)
        if (out.size >= maxVariants) return out
        if (!nextCombination(chosen, positions.size)) break
      }
    }
    return out
  }

  /** Advances [chosen], a sorted pick of indices below [n], to the next pick in lexicographic order; false after the last. */
  private fun nextCombination(
    chosen: IntArray,
    n: Int,
  ): Boolean {
    val k = chosen.size
    var i = k - 1
    while (i >= 0 && chosen[i] == n - k + i) i--
    if (i < 0) return false
    chosen[i]++
    for (j in i + 1 until k) chosen[j] = chosen[j - 1] + 1
    return true
  }
}
