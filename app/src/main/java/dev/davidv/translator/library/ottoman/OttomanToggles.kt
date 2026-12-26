package dev.davidv.translator.library.ottoman

/**
 * Spelling variants of a recognized Ottoman word for the review screen's suggestions: letters that
 * print alike or that a recognizer confuses in Naskh, swapped one for another. The pairs are
 * Arabic kaf and keheh (ك ک), he and ta marbuta (ه ة), Persian ye and dotless ya (ی ى), and the
 * dot group ب ت ث ن ی, whose letters differ only in their dots.
 */
object OttomanToggles {
  private val ALTERNATIVES: Map<Char, List<Char>> =
    mapOf(
      'ك' to listOf('ک'),
      'ک' to listOf('ك'),
      'ه' to listOf('ة'),
      'ة' to listOf('ه'),
      'ى' to listOf('ی'),
      'ی' to listOf('ى', 'ب', 'ت', 'ث', 'ن'),
      'ب' to listOf('ت', 'ث', 'ن', 'ی'),
      'ت' to listOf('ب', 'ث', 'ن', 'ی'),
      'ث' to listOf('ب', 'ت', 'ن', 'ی'),
      'ن' to listOf('ب', 'ت', 'ث', 'ی'),
    )

  /**
   * Variants of [word], at most [max], without [word] itself and without repeats. The order is
   * stable: words with fewer swapped letters come first; among them, swaps of earlier letters
   * first, each letter's alternatives in the order above.
   */
  fun variants(
    word: String,
    max: Int = 64,
  ): List<String> {
    if (max <= 0) return emptyList()
    val positions = word.indices.filter { word[it] in ALTERNATIVES }
    val out = LinkedHashSet<String>()
    for (count in 1..positions.size) {
      if (!combine(word.toCharArray(), word, positions, count, 0, out, max)) break
    }
    return out.toList()
  }

  // Swaps [left] more letters at positions[from..]; returns false once [out] holds [max] variants.
  private fun combine(
    chars: CharArray,
    word: String,
    positions: List<Int>,
    left: Int,
    from: Int,
    out: MutableSet<String>,
    max: Int,
  ): Boolean {
    if (left == 0) {
      val variant = String(chars)
      if (variant != word) out += variant
      return out.size < max
    }
    for (p in from..positions.size - left) {
      val at = positions[p]
      val original = chars[at]
      for (alternative in ALTERNATIVES.getValue(original)) {
        chars[at] = alternative
        val more = combine(chars, word, positions, left - 1, p + 1, out, max)
        chars[at] = original
        if (!more) return false
      }
    }
    return true
  }
}
