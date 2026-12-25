package dev.davidv.translator.library.scan.lexicon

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
}
