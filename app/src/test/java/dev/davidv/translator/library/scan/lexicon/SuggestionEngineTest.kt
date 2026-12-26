package dev.davidv.translator.library.scan.lexicon

import dev.davidv.translator.library.ottoman.OttomanToggles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestionEngineTest {
  private var now = 1_000L
  private val words = InMemoryUserWords()
  private val corrections = InMemoryCorrections()
  private val lexicon = UserLexicon(words) { now }
  private val memory = CorrectionMemory(corrections) { now }

  private fun engine(list: Set<String>? = null) = SuggestionEngine(memory, lexicon) { list?.let { set -> WordLookup { it in set } } }

  @Test
  fun orderIsRecognizedThenMemoryThenUserThenWordList() =
    runBlocking {
      memory.record("sis", "sise")
      memory.record("sis", "sisli")
      memory.record("sis", "sisli")
      lexicon.add("şiş", UserLexicon.SOURCE_ADDED)
      val result = engine(setOf("sıs", "şiş")).suggest("sis")
      assertEquals(listOf("sis", "sisli", "sise", "şiş", "sıs"), result.map { it.text })
      assertEquals(
        listOf(
          SuggestionSource.RECOGNIZED,
          SuggestionSource.CORRECTION,
          SuggestionSource.CORRECTION,
          SuggestionSource.USER_WORD,
          SuggestionSource.WORD_LIST,
        ),
        result.map { it.source },
      )
    }

  @Test
  fun neverMoreThanSix() =
    runBlocking {
      for (i in 0 until 10) memory.record("sis", "düzeltme$i")
      val all = TurkishText.toggles("sis").toSet()
      all.forEach { lexicon.add(it, UserLexicon.SOURCE_ADDED) }
      val result = engine(all).suggest("sis")
      assertEquals(6, result.size)
      assertEquals("sis", result.first().text)
    }

  @Test
  fun noDuplicates() =
    runBlocking {
      // The same form arrives from memory, the user's words and the word list; it is listed once, by its first source.
      memory.record("sis", "şiş")
      memory.record("sis", "sis")
      lexicon.add("şiş", UserLexicon.SOURCE_ADDED)
      val result = engine(setOf("şiş")).suggest("sis")
      assertEquals(listOf("sis", "şiş"), result.map { it.text })
      assertEquals(SuggestionSource.CORRECTION, result[1].source)
    }

  @Test
  fun foldedLookupFindsDotlessForms() =
    runBlocking {
      memory.record("annemle", "Annemle")
      lexicon.add("IŞIK", UserLexicon.SOURCE_ADDED)
      assertTrue(lexicon.contains("ışık"))
      assertTrue(lexicon.contains("Işık."))
      val memoryHit = engine().suggest("ANNEMLE")
      assertEquals(listOf("ANNEMLE", "Annemle"), memoryHit.map { it.text })
      // "ISIK" folds to "ısık"; its toggle "IŞIK" folds to the stored "ışık", never to "işık".
      val dotless = engine().suggest("ISIK")
      assertEquals(listOf("ISIK", "IŞIK"), dotless.map { it.text })
      assertEquals(SuggestionSource.USER_WORD, dotless[1].source)
    }

  @Test
  fun emptyInputGivesNothingAndUnknownWordOnlyItself() =
    runBlocking {
      assertEquals(emptyList<Suggestion>(), engine().suggest(""))
      assertEquals(listOf("kalem"), engine().suggest("kalem").map { it.text })
    }

  @Test
  fun clearForgetsWordsAndCorrections() =
    runBlocking {
      memory.record("sis", "sise")
      lexicon.add("şiş", UserLexicon.SOURCE_ADDED)
      lexicon.clear()
      memory.clear()
      assertEquals(listOf("sis"), engine().suggest("sis").map { it.text })
      assertEquals(emptyList<String>(), lexicon.all())
    }

  /** A word list that folds words as the transliteration engine's lexicon key does. */
  private fun ottomanList(vararg words: String): WordLookup {
    val keys = words.mapTo(HashSet()) { OttomanToggles.key(it) }
    return WordLookup { OttomanToggles.key(it) in keys }
  }

  @Test
  fun ottomanTogglesUsedForOttomanSession() =
    runBlocking {
      // ایچون "için" read as ایجون; the list knows ایچون.
      val listed = ottomanList("\u0627\u06CC\u0686\u0648\u0646")
      val ottoman = SuggestionEngine(memory, lexicon, toggles = OttomanToggles::variants) { listed }
      val result = ottoman.suggest("\u0627\u06CC\u062C\u0648\u0646")
      assertEquals(listOf("\u0627\u06CC\u062C\u0648\u0646", "\u0627\u06CC\u0686\u0648\u0646"), result.map { it.text })
      assertEquals(SuggestionSource.WORD_LIST, result[1].source)
      // The Turkish swaps know no Arabic letters: the same list offers nothing through them.
      assertEquals(
        listOf("\u0627\u06CC\u062C\u0648\u0646"),
        SuggestionEngine(memory, lexicon) { listed }.suggest("\u0627\u06CC\u062C\u0648\u0646").map { it.text },
      )
    }

  @Test
  fun correctOttomanWordGetsNoFoldedMisspellings() =
    runBlocking {
      // كه "ki", ایله "ile" and ایتمک "etmek" are in the list as recognized: a kaf, ye or he swap
      // folds to the same key and would be "confirmed" too, so none may be offered.
      val listed = ottomanList("\u06A9\u0647", "\u0627\u06CC\u0644\u0647", "\u0627\u06CC\u062A\u0645\u06A9")
      val ottoman = SuggestionEngine(memory, lexicon, toggles = OttomanToggles::variants) { listed }
      for (word in listOf("\u0643\u0647", "\u0627\u06CC\u0644\u0647", "\u0627\u06CC\u062A\u0645\u06A9")) {
        assertEquals(listOf(word), ottoman.suggest(word).map { it.text })
      }
    }

  @Test
  fun turkishDefaultUnchanged() =
    runBlocking {
      lexicon.add("\u015Fi\u015F", UserLexicon.SOURCE_ADDED)
      val byDefault = engine(setOf("s\u0131s")).suggest("sis")
      val explicit =
        SuggestionEngine(memory, lexicon, toggles = TurkishText::toggles) { WordLookup { it == "s\u0131s" } }.suggest("sis")
      assertEquals(listOf("sis", "\u015Fi\u015F", "s\u0131s"), byDefault.map { it.text })
      assertEquals(byDefault, explicit)
    }
}
