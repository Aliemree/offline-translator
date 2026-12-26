package dev.davidv.translator.library.ottoman

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OttomanUserWordsTest {
  private lateinit var db: OkumaHaneDatabase
  private lateinit var words: OttomanUserWords
  private var now = 1_000L

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    words = OttomanUserWords(db.otaUserLexiconDao()) { now }
  }

  @After
  fun tearDown() {
    db.close()
  }

  @Test
  fun wordsGoToTheOttomanLexiconNeverTheTurkishDictionary() =
    runBlocking {
      // عثمانلی "Osmanlı", written with Arabic ye.
      assertTrue(words.add("عثمانلي", UserLexicon.SOURCE_ADDED))
      val stored = db.otaUserLexiconDao().all()
      assertEquals(listOf("عثمانلی"), stored.map { it.form })
      assertEquals(null, stored[0].latin)
      assertEquals(emptyList<Any>(), db.userWordDao().all())
      // Spellings with one lexicon key are one word.
      assertTrue(words.contains("عثمانلی"))
      assertTrue(words.contains("عثمانلى"))
      assertFalse(words.add("عثمانلی", UserLexicon.SOURCE_CORRECTED))
      assertFalse(words.contains("عثمان"))
      assertFalse(words.add("  ", UserLexicon.SOURCE_ADDED))
    }

  @Test
  fun removeKeepsAWordTheReaderGaveAReading() =
    runBlocking {
      val ki = "که"
      words.add(ki, UserLexicon.SOURCE_ADDED)
      db.otaUserLexiconDao().put(ki, "ki", null, now)
      words.remove("كه")
      assertTrue(words.contains(ki))
      assertEquals("ki", db.otaUserLexiconDao().all().single().latin)
      val bu = "بو"
      words.add(bu, UserLexicon.SOURCE_ADDED)
      words.remove(bu)
      assertFalse(words.contains(bu))
    }

  @Test
  fun wordAddedOnReviewKeepsTheReadingSavedInTheReader() =
    runBlocking {
      val dao = db.otaUserLexiconDao()
      // The reader stores the reading "everywhere" under the lexicon key of the token's form.
      dao.put(OttomanToggles.key("أمر"), "emr", null, now)
      dao.put(OttomanToggles.key("حکومة"), "hükûmet", null, now)
      // The same words taught on the review screen, spelled with the folded letters.
      assertFalse(words.add("أمر", UserLexicon.SOURCE_ADDED))
      assertFalse(words.add("حکومة", UserLexicon.SOURCE_ADDED))
      assertFalse(words.add("حكومه", UserLexicon.SOURCE_CORRECTED))
      val stored = dao.all()
      assertEquals(2, stored.size)
      assertEquals(setOf("emr", "hükûmet"), stored.map { it.latin }.toSet())
      // The review does not delete a word that carries the reader's reading.
      words.remove("امر")
      assertTrue(words.contains("أمر"))
      val fixes = OttomanFixes(db.otaFixDao(), dao) { now++ }
      assertEquals(setOf("emr", "hükûmet"), fixes.userEntries().map { it.latin }.toSet())
    }

  @Test
  fun wordWithoutReadingGivesTheEngineNothing() =
    runBlocking {
      words.add("بو", UserLexicon.SOURCE_ADDED)
      val fixes = OttomanFixes(db.otaFixDao(), db.otaUserLexiconDao()) { now++ }
      assertEquals(emptyList<Any>(), fixes.userEntries())
      assertTrue(words.contains("بو"))
    }
}
