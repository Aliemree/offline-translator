package dev.davidv.translator.library.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ScanDaoTest {
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun book(id: String) =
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
    )

  private fun session(
    id: String,
    state: String = "DRAFT",
    updatedAt: Long = 0,
    bookId: String? = null,
  ) = ScanSessionEntity(
    id = id,
    title = "Scan $id",
    kind = "DOCUMENT",
    state = state,
    preset = "BALANCED",
    keepOriginals = true,
    createdAt = 0,
    updatedAt = updatedAt,
    bookId = bookId,
  )

  private fun page(
    id: String,
    sessionId: String,
    position: Int,
  ) = ScanPageEntity(
    id = id,
    sessionId = sessionId,
    position = position,
    originalName = "orig_$id.jpg",
    quadJson = null,
    quadSource = null,
    rotation = 0,
    colorMode = "COLOR",
    filterJson = "{}",
    processedName = null,
    processedVersion = 0,
    recognitionName = null,
    recognitionStatus = "NONE",
    reviewState = "NOT_REVIEWED",
    pdfMode = null,
  )

  @Test
  fun draftsExcludeDoneAndSortByUpdated() =
    runTest {
      val dao = db.scanSessionDao()
      dao.insert(session("old", updatedAt = 1))
      dao.insert(session("done", state = "DONE", updatedAt = 9))
      dao.insert(session("exporting", state = "EXPORTING", updatedAt = 5))
      dao.insert(session("new", updatedAt = 7))

      val ids = dao.observeDrafts().first().map { it.id }

      assertEquals(listOf("new", "exporting", "old"), ids)
    }

  @Test
  fun setStateWritesStateAndTime() =
    runTest {
      val dao = db.scanSessionDao()
      dao.insert(session("s"))

      dao.setState("s", "DONE", 42)

      val stored = dao.get("s")!!
      assertEquals("DONE", stored.state)
      assertEquals(42, stored.updatedAt)
    }

  @Test
  fun byBookFindsTheSessionThatProducedTheBook() =
    runTest {
      db.bookDao().insert(book("b1"))
      db.scanSessionDao().insert(session("s", state = "DONE", bookId = "b1"))

      assertEquals("s", db.scanSessionDao().byBook("b1")?.id)
      assertNull(db.scanSessionDao().byBook("other"))
    }

  @Test
  fun pagesOrderedByPosition() =
    runTest {
      db.scanSessionDao().insert(session("s"))
      val dao = db.scanPageDao()
      dao.insert(page("c", "s", 2))
      dao.insert(page("a", "s", 0))
      dao.insert(page("b", "s", 1))

      assertEquals(listOf("a", "b", "c"), dao.pages("s").map { it.id })
      assertEquals(listOf("a", "b", "c"), dao.observe("s").first().map { it.id })
      assertEquals(3, dao.count("s"))
      assertEquals(2, dao.maxPosition("s"))
      assertNull(dao.maxPosition("empty"))
    }

  @Test
  fun updatePositionsIsAtomic() =
    runTest {
      db.scanSessionDao().insert(session("s"))
      val dao = db.scanPageDao()
      dao.insert(page("a", "s", 0))
      dao.insert(page("b", "s", 1))

      dao.updatePositions(listOf("a" to 1, "b" to 0))
      assertEquals(listOf("b", "a"), dao.pages("s").map { it.id })

      try {
        dao.updatePositions(listOf("a" to 0, "missing" to 1))
        fail("A missing page must fail the whole reorder")
      } catch (expected: IllegalArgumentException) {
      }
      assertEquals(listOf("b", "a"), dao.pages("s").map { it.id })
      assertEquals(listOf(0, 1), dao.pages("s").map { it.position })
    }

  @Test
  fun resetExportingTurnsExportingIntoDraft() =
    runTest {
      val dao = db.scanSessionDao()
      dao.insert(session("e1", state = "EXPORTING"))
      dao.insert(session("e2", state = "EXPORTING"))
      dao.insert(session("d", state = "DONE"))

      assertEquals(2, dao.resetExporting(now = 77))

      assertEquals("DRAFT", dao.get("e1")!!.state)
      assertEquals(77, dao.get("e1")!!.updatedAt)
      assertEquals("DRAFT", dao.get("e2")!!.state)
      assertEquals("DONE", dao.get("d")!!.state)
      assertEquals(0, dao.get("d")!!.updatedAt)
    }

  @Test
  fun deletingSessionDeletesItsPages() =
    runTest {
      db.scanSessionDao().insert(session("s"))
      db.scanPageDao().insert(page("a", "s", 0))

      db.scanSessionDao().delete("s")

      assertEquals(0, db.scanPageDao().count("s"))
    }

  @Test
  fun correctionBumpCountsRepeats() =
    runTest {
      val dao = db.correctionDao()
      dao.bump("kltap", "kitap", 10)
      dao.bump("kltap", "kitap", 20)
      dao.bump("kltap", "kılap", 30)

      val rows = dao.forRecognized("kltap")

      assertEquals(listOf("kitap", "kılap"), rows.map { it.corrected })
      assertEquals(2, rows[0].count)
      assertEquals(20, rows[0].lastUsedAt)
      assertEquals(1, rows[1].count)

      dao.clear()
      assertTrue(dao.forRecognized("kltap").isEmpty())
    }

  @Test
  fun userWordUpsertKeepsFirstCreatedAt() =
    runTest {
      val dao = db.userWordDao()
      dao.upsert(UserWordEntity("Okumahane", "ADDED", 5, "OkumaHane"))
      dao.upsert(UserWordEntity("Okumahane", "CORRECTED", 99, "OKUMAHANE"))

      val stored = dao.all().single()
      assertEquals("CORRECTED", stored.source)
      assertEquals(5, stored.createdAt)
      // The written form follows the last write; a write without one keeps it.
      assertEquals("OKUMAHANE", stored.display)
      dao.upsert(UserWordEntity("Okumahane", "ADDED", 100))
      assertEquals("OKUMAHANE", dao.all().single().display)
      assertTrue(dao.contains("Okumahane"))
      assertFalse(dao.contains("yok"))

      dao.clear()
      assertTrue(dao.all().isEmpty())
    }

  @Test
  fun replaceFileBumpsTextRevisionAndKeepsTheRest() =
    runTest {
      db.bookDao().insert(book("b1"))

      assertEquals(1, db.bookDao().replaceFile("b1", "sha-new", 4096, 7))

      val stored = db.bookDao().observeById("b1").first()!!
      assertEquals("sha-new", stored.sha256)
      assertEquals(4096, stored.fileSizeBytes)
      assertEquals(7, stored.pageCount)
      assertEquals(1, stored.textRevision)
      assertEquals("b1.pdf", stored.fileName)
      assertNull(db.bookDao().observeById("missing").first())
    }

  @Test
  fun setOriginStoresOriginAndMeta() =
    runTest {
      db.bookDao().insert(book("b1"))
      assertEquals("imported", db.bookDao().getById("b1")!!.origin)

      db.bookDao().setOrigin("b1", BookOrigin.SCAN.dbValue, "{\"sessionId\":\"s\"}")

      val stored = db.bookDao().getById("b1")!!
      assertEquals(BookOrigin.SCAN, BookOrigin.of(stored.origin))
      assertEquals("{\"sessionId\":\"s\"}", stored.originMeta)
    }

  @Test
  fun unknownOriginFallsBackToImported() {
    assertEquals(BookOrigin.HANDWRITING, BookOrigin.of("handwriting"))
    assertEquals(BookOrigin.IMPORTED, BookOrigin.of("future-origin"))
  }
}
