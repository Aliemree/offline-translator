package dev.davidv.translator.library.ottoman

import java.text.Normalizer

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
 * Letters that the lexicon key ([key], equal to the transliteration engine's `pack_key`) treats as one
 * letter are never swapped for each other: ك and ک, the three ye forms, ه and ة. Such a swap would be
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
   * The letters the lexicon compares for [word]: the transliteration engine's `pack_key`, step for
   * step, checked against the shared vector `ota/pack_keys.tsv` that the Rust key is tested on.
   * Arabic presentation forms become their letters; a combining madda or hamza (U+0653–U+0655)
   * joins the letter before it (ا+ٓ → آ, ی+ٔ → ئ, ه+ٔ → ۀ), harakat, superscript alef, tatweel and
   * the zero-width joiners being transparent to that; harakat, superscript alef, tatweel and the
   * joiners are then dropped; kaf, gaf and sağır kef (ك گ ڭ ݣ) become ک, every ye (ي ى) ی, ta
   * marbuta and the izafet he (ة ۀ) ه, hamza on alef and wasla (أ إ ٱ) ا; extended Arabic-Indic
   * digits become Arabic-Indic digits; a word-final ء is dropped after an ا that follows at least
   * two letters, or after a ی that follows at least one. Two spellings with one key are one word to the lexicon, to
   * the user's readings and to the user's Ottoman word list.
   */
  fun key(word: String): String {
    val formed = StringBuilder(word.length)
    for (c in foldPresentationForms(word.trim())) {
      when (c) {
        in '\u0653'..'\u0655' -> {
          val last = formed.lastIndex
          if (last >= 0) composeHamza(formed[last], c)?.let { formed.setCharAt(last, it) }
        }
        in '\u064B'..'\u065F', '\u0670', '\u0640', '\u200C', '\u200D' -> Unit
        '\u0643' -> formed.append('\u06A9')
        '\u064A', '\u0649' -> formed.append(YE)
        in '\u06F0'..'\u06F9' -> formed.append(c - 0x06F0 + 0x0660)
        else -> formed.append(c)
      }
    }
    val out = StringBuilder(formed.length)
    for (c in formed) {
      out.append(
        when (c) {
          '\u06C0', '\u0629' -> '\u0647'
          '\u0623', '\u0625', '\u0671' -> '\u0627'
          '\u06AD', '\u0763', '\u06AF' -> '\u06A9'
          else -> c
        },
      )
    }
    dropFinalHamza(out)
    return out.toString()
  }

  // The precomposed letter for [base] followed by the combining [mark], as `key_form` composes it.
  private fun composeHamza(
    base: Char,
    mark: Char,
  ): Char? =
    when {
      base == '\u0627' && mark == '\u0653' -> '\u0622'
      base == '\u0627' && mark == '\u0654' -> '\u0623'
      base == '\u0627' && mark == '\u0655' -> '\u0625'
      base == '\u0648' && mark == '\u0654' -> '\u0624'
      base == YE && mark == '\u0654' -> '\u0626'
      (base == '\u0647' || base == '\u06D5') && mark == '\u0654' -> '\u06C0'
      base == '\u06C1' && mark == '\u0654' -> '\u06C2'
      base == '\u06D2' && mark == '\u0654' -> '\u06D3'
      else -> null
    }

  // Arabic presentation forms (U+FB50–U+FDFF, U+FE70–U+FEFF) as their letters: the compatibility
  // decomposition without the spaces around it, as `fold_presentation_forms` reads UnicodeData.
  // U+FBDD is the one form whose letter (U+0677) has a decomposition of its own.
  private fun foldPresentationForms(text: String): String {
    if (text.none { it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }) return text
    val out = StringBuilder(text.length)
    for (c in text) {
      when {
        c == '\uFBDD' -> out.append('\u0677')
        c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF' -> {
          val letters = Normalizer.normalize(c.toString(), Normalizer.Form.NFKC)
          out.append(if (letters == c.toString()) letters else letters.trim(' '))
        }
        else -> out.append(c)
      }
    }
    return out.toString()
  }

  // Removes each word-final ء after ا with at least two letters before that ا, or after ی with at
  // least one letter before that ی, as `drop_final_hamza` does.
  private fun dropFinalHamza(letters: StringBuilder) {
    var i = 0
    while (i < letters.length) {
      val wordEnd = i + 1 >= letters.length || letters[i + 1].isWhitespace()
      if (letters[i] == '\u0621' && wordEnd) {
        var start = i
        while (start > 0 && !letters[start - 1].isWhitespace()) start--
        val before = i - start
        val fold =
          when (if (i > 0) letters[i - 1] else null) {
            '\u0627' -> before >= 3
            YE -> before >= 2
            else -> false
          }
        if (fold) {
          letters.deleteCharAt(i)
          continue
        }
      }
      i++
    }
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
