package dev.davidv.translator.library.scan.lexicon

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One proposed text for a recognized word and where it came from. */
data class Suggestion(
  val text: String,
  val source: SuggestionSource,
)

/** Where a [Suggestion] came from. */
enum class SuggestionSource { RECOGNIZED, CORRECTION, USER_WORD, WORD_LIST }

/** A word list that answers whether it holds a word; it folds the word itself. */
fun interface WordLookup {
  fun contains(word: String): Boolean
}

/**
 * Suggestions for a recognized word on the review screen, in this order: the recognized text
 * itself, the user's earlier corrections of it (most frequent first), its letter swaps ([toggles],
 * by default the Turkish ones of [TurkishText.toggles]) found in the user's dictionary, then those found in the word list
 * ([wordList], null while no list is installed). Each text appears once, under its first source,
 * and at most [MAX_SUGGESTIONS] are returned. The word list is opened and searched on
 * [lookupDispatcher], since its first use reads the list file into memory.
 *
 * Suggestions are only offered: nothing here changes the page, and the review screen applies one
 * only when the user picks it.
 */
class SuggestionEngine(
  private val memory: CorrectionMemory,
  private val lexicon: WordDictionary,
  internal val lookupDispatcher: CoroutineDispatcher = Dispatchers.Default,
  private val toggles: (String) -> List<String> = TurkishText::toggles,
  private val wordList: () -> WordLookup?,
) {
  suspend fun suggest(recognized: String): List<Suggestion> {
    val word = recognized.trim()
    if (word.isEmpty()) return emptyList()
    val out = LinkedHashMap<String, Suggestion>()

    fun offer(
      text: String,
      source: SuggestionSource,
    ): Boolean {
      if (text.isNotEmpty() && text !in out) out[text] = Suggestion(text, source)
      return out.size >= MAX_SUGGESTIONS
    }
    offer(word, SuggestionSource.RECOGNIZED)
    for (corrected in memory.suggestions(word)) if (offer(corrected, SuggestionSource.CORRECTION)) return out.values.toList()
    val variants = toggles(word)
    for (variant in variants) {
      if (lexicon.contains(variant) && offer(variant, SuggestionSource.USER_WORD)) return out.values.toList()
    }
    val listed =
      withContext(lookupDispatcher) {
        val list = wordList() ?: return@withContext emptyList()
        variants.filter { it !in out && list.contains(it) }.take(MAX_SUGGESTIONS)
      }
    for (variant in listed) if (offer(variant, SuggestionSource.WORD_LIST)) return out.values.toList()
    return out.values.toList()
  }

  companion object {
    const val MAX_SUGGESTIONS = 6

    /**
     * The app's engine over the installed Turkish word list. Lookups run on [Dispatchers.IO]: the
     * first one reads the list file, which is blocking I/O and must not hold a Default thread.
     */
    fun withWordList(
      memory: CorrectionMemory,
      lexicon: UserLexicon,
      wordList: TurkishWordListStore,
    ) = SuggestionEngine(memory, lexicon, Dispatchers.IO) { wordList.suggestionLookup() }
  }
}
