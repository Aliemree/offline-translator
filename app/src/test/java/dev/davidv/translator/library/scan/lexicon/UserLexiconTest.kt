package dev.davidv.translator.library.scan.lexicon

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserLexiconTest {
  private val dao = InMemoryUserWords()
  private val lexicon = UserLexicon(dao) { 1L }

  @Test
  fun removeTakesOneWordOutAndLookupsFollowEveryChange() =
    runBlocking {
      lexicon.add("Mehmte", UserLexicon.SOURCE_CORRECTED)
      lexicon.add("Kadıköy", UserLexicon.SOURCE_ADDED)
      // The first lookup loads the words; later changes keep that copy in step with the table.
      assertTrue(lexicon.contains("MEHMTE"))
      lexicon.remove("mehmte")
      assertFalse(lexicon.contains("Mehmte"))
      assertEquals(listOf("kadıköy"), lexicon.all())
      lexicon.add("Mehmet", UserLexicon.SOURCE_CORRECTED)
      assertTrue(lexicon.contains("MEHMET"))
      lexicon.clear()
      assertFalse(lexicon.contains("Kadıköy"))
      assertEquals(emptyList<String>(), lexicon.all())
    }

  @Test
  fun listsShowTheWordAsLastWrittenAndAddSaysWhetherItWasNew() =
    runBlocking {
      assertTrue(lexicon.add("Mehmet", UserLexicon.SOURCE_ADDED))
      assertTrue(lexicon.add("İstanbul,", UserLexicon.SOURCE_CORRECTED))
      assertFalse(lexicon.add("MEHMET", UserLexicon.SOURCE_CORRECTED))
      // The key stays folded; the list shows the user's own spelling, without edge punctuation.
      assertEquals(setOf("mehmet", "istanbul"), lexicon.all().toSet())
      assertEquals(setOf("MEHMET", "İstanbul"), lexicon.written().toSet())
      lexicon.remove("İstanbul")
      assertEquals(listOf("MEHMET"), lexicon.written())
    }

  @Test
  fun forgetTakesBackOneRecord() =
    runBlocking {
      val memory = CorrectionMemory(InMemoryCorrections()) { 1L }
      assertTrue(memory.record("okla", "okula"))
      assertTrue(memory.record("okla", "okula"))
      assertFalse(memory.record("okla", "okla"))
      memory.forget("okla", "okula")
      assertEquals(listOf("okula"), memory.suggestions("okla"))
      memory.forget("okla", "okula")
      assertEquals(emptyList<String>(), memory.suggestions("okla"))
    }
}
