package dev.davidv.translator.library.ottoman

/**
 * Spelling variants of a recognized Ottoman word for the review screen's suggestions: letters the
 * Ottoman recognizer confuses in Naskh print, swapped one for another.
 *
 * The groups and the order of each letter's alternatives follow the letter confusions measured on
 * the scanner's own output (O4: 30 ground-truth pages of four printed works, synthetic phone
 * photos): the truth letter read most often as a recognized letter comes first. The groups are the
 * jim group ج چ ح خ (چ read as ج is the most frequent confusion), the dot group ب ت ث ن ی with the
 * Arabic ye ي and dotless ye ى that the recognizer also writes, ف ق, ر ز ژ and د ذ.
 *
 * Letters that the lexicon key ([key], the transliteration engine's `pack_key`) treats as one letter
 * are never swapped for each other: ك and ک, the three ye forms, ه and ة. Such a swap would be
 * confirmed by every word list exactly when the recognized word already is, and would only offer
 * a misspelling of a correct word.
 */
object OttomanToggles {
  private const val YE = 'ی'

  /**
   * For each recognized letter, the letters it may stand for, with how often the scanner's output
   * read that letter in its place (O4 counts; 0 where none was seen), most frequent first.
   */
  private val CONFUSED: Map<Char, List<Pair<Char, Int>>> =
    mapOf(
      'ج' to listOf('چ' to 82, 'ح' to 2, 'خ' to 2),
      'ح' to listOf('ج' to 1, 'چ' to 1, 'خ' to 0),
      'خ' to listOf('ح' to 1, 'ج' to 0, 'چ' to 0),
      'چ' to listOf('ج' to 0, 'ح' to 0, 'خ' to 0),
      YE to listOf('ب' to 6, 'ن' to 3, 'ت' to 1, 'ث' to 0),
      'ي' to listOf('ب' to 6, 'ن' to 3, 'ت' to 1, 'ث' to 0),
      'ى' to listOf('ب' to 6, 'ن' to 3, 'ت' to 1, 'ث' to 0),
      'ب' to listOf(YE to 13, 'ن' to 2, 'ت' to 1, 'ث' to 0),
      'ن' to listOf('ت' to 8, 'ث' to 1, YE to 1, 'ب' to 0),
      'ت' to listOf('ن' to 5, 'ث' to 2, 'ب' to 0, YE to 0),
      'ث' to listOf('ت' to 0, 'ب' to 0, 'ن' to 0, YE to 0),
      'ف' to listOf('ق' to 10),
      'ق' to listOf('ف' to 1),
      'ز' to listOf('ر' to 9, 'ژ' to 0),
      'ر' to listOf('ژ' to 2, 'ز' to 1),
      'ژ' to listOf('ر' to 0, 'ز' to 0),
      'ذ' to listOf('د' to 4),
      'د' to listOf('ذ' to 0),
    )

  private val ALTERNATIVES: Map<Char, List<Char>> = CONFUSED.mapValues { (_, pairs) -> pairs.map { it.first } }

  /**
   * Variants of [word], at most [max], without [word] itself, without repeats and without a variant
   * whose [key] equals the word's. The order is stable: one swapped letter first, the swaps seen
   * most often in the scanner's output before the others (in reading order where equally often);
   * then two swapped letters and more, earlier letters first, each letter's alternatives in the
   * measured order above.
   */
  fun variants(
    word: String,
    max: Int = 64,
  ): List<String> {
    if (max <= 0) return emptyList()
    val positions = word.indices.filter { word[it] in ALTERNATIVES }
    val out = LinkedHashSet<String>()
    val own = key(word)
    val singles =
      positions
        .flatMap { at -> CONFUSED.getValue(word[at]).map { (alternative, seen) -> Triple(at, alternative, seen) } }
        .sortedByDescending { it.third }
    for ((at, alternative, _) in singles) {
      val variant = word.substring(0, at) + alternative + word.substring(at + 1)
      if (key(variant) != own) out += variant
      if (out.size >= max) return out.toList()
    }
    for (count in 2..positions.size) {
      if (!combine(word.toCharArray(), own, positions, count, 0, out, max)) break
    }
    return out.toList()
  }

  /**
   * The letters the lexicon compares for [word], as the transliteration engine's `pack_key` folds
   * them: kaf, gaf and sağır kef (ك گ ڭ ݣ) as ک, every ye (ي ى) as ی, ta marbuta and the izafet he
   * (ة ۀ) as ه, hamza on alef and wasla (أ إ ٱ) as ا; harakat, superscript alef, tatweel and the
   * zero-width joiners are dropped. A combining hamza or madda is dropped too, where `pack_key`
   * composes it with its letter; no letter swap of [variants] touches those marks. Two spellings
   * with one key are one word to the lexicon and to the user's Ottoman word list.
   */
  fun key(word: String): String {
    val out = StringBuilder(word.length)
    for (c in word.trim()) {
      when (c) {
        in 'ً'..'ٟ', 'ٰ', 'ـ', '‌', '‍' -> Unit
        'ك', 'گ', 'ڭ', 'ݣ' -> out.append('ک')
        'ي', 'ى' -> out.append(YE)
        'ة', 'ۀ' -> out.append('ه')
        'أ', 'إ', 'ٱ' -> out.append('ا')
        else -> out.append(c)
      }
    }
    return out.toString()
  }

  // Swaps [left] more letters at positions[from..]; returns false once [out] holds [max] variants.
  private fun combine(
    chars: CharArray,
    own: String,
    positions: List<Int>,
    left: Int,
    from: Int,
    out: MutableSet<String>,
    max: Int,
  ): Boolean {
    if (left == 0) {
      val variant = String(chars)
      if (key(variant) != own) out += variant
      return out.size < max
    }
    for (p in from..positions.size - left) {
      val at = positions[p]
      val original = chars[at]
      for (alternative in ALTERNATIVES.getValue(original)) {
        chars[at] = alternative
        val more = combine(chars, own, positions, left - 1, p + 1, out, max)
        chars[at] = original
        if (!more) return false
      }
    }
    return true
  }
}
