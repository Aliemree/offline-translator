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
}
