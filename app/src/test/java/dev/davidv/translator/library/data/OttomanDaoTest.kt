package dev.davidv.translator.library.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OttomanDaoTest {
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After
  fun tearDown() {
    db.close()
  }

  private suspend fun addBook(id: String) {
    db.bookDao().insert(
      BookEntity(
        id = id,
        title = "Title $id",
        fileName = "$id.pdf",
        sha256 = "sha-$id",
        fileSizeBytes = 1024,
        pageCount = 3,
        addedAt = 1,
        lastOpenedAt = null,
        coverFileName = null,
      ),
    )
  }

  private fun fix(
    bookId: String,
    pageIndex: Int,
    charStart: Int,
    updatedAt: Long = 1,
  ) = OtaFixEntity(
    bookId = bookId,
    pageIndex = pageIndex,
    charStart = charStart,
    layer = "LATN",
    source = "کتاب",
    corrected = "kitap",
    updatedAt = updatedAt,
  )

  @Test
  fun userLexiconPutCountsRepeats() =
    runTest {
      val lexicon = db.otaUserLexiconDao()
      lexicon.put("کتاب", "kitab", null, 10)
      lexicon.put("کتاب", "kitap", "kitap", 20)
      lexicon.put("قلم", "kalem", null, 15)

      val rows = lexicon.all().associateBy { it.form }
      assertEquals(2, rows.size)
      val book = rows.getValue("کتاب")
      assertEquals(2, book.count)
      assertEquals("kitap", book.latin)
      assertEquals("kitap", book.modern)
      assertEquals(20, book.updatedAt)
      assertEquals(1, rows.getValue("قلم").count)
      assertNull(rows.getValue("قلم").modern)
    }

  @Test
  fun userLexiconPutKeepsReadingNotGiven() =
    runTest {
      val lexicon = db.otaUserLexiconDao()
      lexicon.put("کتاب", "kitâb", null, 10)
      lexicon.put("کتاب", null, "kitap", 20)

      val book = lexicon.all().single()
      assertEquals("kitâb", book.latin)
      assertEquals("kitap", book.modern)
      assertEquals(2, book.count)
    }

  @Test
  fun fixesForPageOrdered() =
    runTest {
      addBook("b1")
      addBook("b2")
      val fixes = db.otaFixDao()
      val late = fixes.insert(fix("b1", 3, charStart = 40))
      fixes.insert(fix("b1", 3, charStart = 5))
      fixes.insert(fix("b1", 3, charStart = 17))
      fixes.insert(fix("b1", 4, charStart = 0))
      fixes.insert(fix("b2", 3, charStart = 1))

      assertEquals(listOf(5, 17, 40), fixes.forPage("b1", 3).map { it.charStart })
      assertEquals(4, fixes.forBook("b1").size)

      fixes.delete(late)

      assertEquals(listOf(5, 17), fixes.forPage("b1", 3).map { it.charStart })
      assertEquals(listOf(1), fixes.forPage("b2", 3).map { it.charStart })
    }

  @Test
  fun clearRemovesAll() =
    runTest {
      addBook("b1")
      db.otaFixDao().insert(fix("b1", 0, charStart = 2))
      db.otaUserLexiconDao().put("کتاب", "kitap", null, 1)

      db.otaFixDao().clear()
      db.otaUserLexiconDao().clear()

      assertTrue(db.otaFixDao().forBook("b1").isEmpty())
      assertTrue(db.otaUserLexiconDao().all().isEmpty())
      assertEquals(0L, db.otaUserLexiconDao().observeVersion().first())
    }

  @Test
  fun versionFlowChangesOnPut() =
    runTest {
      val lexicon = db.otaUserLexiconDao()
      assertEquals(0L, lexicon.observeVersion().first())

      lexicon.put("کتاب", "kitap", null, 7)
      assertEquals(7L, lexicon.observeVersion().first())

      lexicon.put("قلم", "kalem", null, 9)
      assertEquals(9L, lexicon.observeVersion().first())
    }

  @Test
  fun versionRisesOnSameOrEarlierTime() =
    runTest {
      val lexicon = db.otaUserLexiconDao()
      lexicon.put("کتاب", "kitap", null, 9)

      lexicon.put("کتاب", "kitab", null, 9)
      assertEquals(10L, lexicon.observeVersion().first())

      lexicon.put("قلم", "kalem", null, 3)
      assertEquals(11L, lexicon.observeVersion().first())
      assertEquals("kitab", lexicon.all().single { it.form == "کتاب" }.latin)
      assertEquals(2, lexicon.all().single { it.form == "کتاب" }.count)
    }

  @Test
  fun settingsSetOttomanLayerAndTextTrust() =
    runTest {
      addBook("b1")
      val settings = db.bookSettingsDao()
      settings.upsert(BookSettingsEntity("b1", "ota", false, null))
      assertNull(settings.get("b1")?.otaLayer)
      assertEquals(false, settings.get("b1")?.trustTextLayer)

      assertEquals(1, settings.setOtaLayer("b1", "LATN"))
      assertEquals(1, settings.setTrustTextLayer("b1", true))

      val row = settings.get("b1")!!
      assertEquals("LATN", row.otaLayer)
      assertTrue(row.trustTextLayer)
      assertEquals(0, settings.setOtaLayer("missing", "ORIG"))
    }
}
