package dev.davidv.translator.library.scan.lexicon

/**
 * Puts back the dot of Turkish `i` and `ı` that text recognition read wrongly (`sabahin` for
 * `sabahın`), with a Turkish word list as the judge. A word changes only when the list does not
 * hold it and holds exactly one form with the fewest `i`/`ı` swaps (and `I`/`İ` for capitals), so a
 * real word is never changed and a word with two possible readings is left as read. Each swap
 * keeps the word's length, so the position of every letter on the page stays valid.
 *
 * Left alone: words of one letter, words in capitals only (abbreviations), words with an
 * apostrophe (a name and its suffix) and words with more than [MAX_POSITIONS] letters to swap.
 */
object TurkishDottedI {
  /** Most `i`/`ı` letters of one word that are tried; longer words are left as read. */
  const val MAX_POSITIONS = 8

  private val WORD = Regex("""\p{L}+(?:['’]\p{L}+)*""")

  private val PAIR = mapOf('i' to 'ı', 'ı' to 'i', 'I' to 'İ', 'İ' to 'I')

  /** [text] with every word fixed by [fixWord]; everything between the words stays as it is. */
  fun fixText(
    text: String,
    known: (String) -> Boolean,
  ): String = WORD.replace(text) { match -> fixWord(match.value, known) }

  /** [word] with its `i`/`ı` letters set as the one listed form, or [word] when there is none. */
  fun fixWord(
    word: String,
    known: (String) -> Boolean,
  ): String {
    if (word.length < 2 || word.any { it == '\'' || it == '’' }) return word
    if (word.none { it.isLowerCase() }) return word
    val positions = word.indices.filter { word[it] in PAIR }
    if (positions.isEmpty() || positions.size > MAX_POSITIONS || known(word)) return word
    for (count in 1..positions.size) {
      val found = ArrayList<String>(2)
      forEachPick(positions.size, count) { picked ->
        val chars = word.toCharArray()
        for (i in picked) chars[positions[i]] = PAIR.getValue(word[positions[i]])
        val form = String(chars)
        if (known(form)) found += form
        found.size < 2
      }
      // Two readings with as few swaps are a guess the reader must make; the word stays as read.
      if (found.size == 1) return found[0]
      if (found.size > 1) return word
    }
    return word
  }

  /** Calls [visit] with each sorted pick of [count] indices below [n] until it returns false. */
  private fun forEachPick(
    n: Int,
    count: Int,
    visit: (IntArray) -> Boolean,
  ) {
    val chosen = IntArray(count) { it }
    while (true) {
      if (!visit(chosen)) return
      var i = count - 1
      while (i >= 0 && chosen[i] == n - count + i) i--
      if (i < 0) return
      chosen[i]++
      for (j in i + 1 until count) chosen[j] = chosen[j - 1] + 1
    }
  }
}
