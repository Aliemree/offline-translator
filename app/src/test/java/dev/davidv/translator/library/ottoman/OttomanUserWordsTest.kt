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
}
