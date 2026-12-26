package dev.davidv.translator.library.scan.lexicon

/**
 * A dictionary of words the user taught on the review screen. Each implementation folds words by
 * its own script's rules, so spellings that fold alike are one entry.
 */
interface WordDictionary {
  /**
   * Adds [word]; [source] is [UserLexicon.SOURCE_ADDED] or [UserLexicon.SOURCE_CORRECTED]. Returns
   * true when the word was not in the dictionary before.
   */
  suspend fun add(
    word: String,
    source: String,
  ): Boolean

  suspend fun contains(word: String): Boolean

  /** Removes [word], which [add] reported as new; a word the dictionary also holds for another reason stays. */
  suspend fun remove(word: String)
}
