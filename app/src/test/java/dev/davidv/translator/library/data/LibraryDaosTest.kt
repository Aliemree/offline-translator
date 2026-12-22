package dev.davidv.translator.library.data

import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LibraryDaosTest {
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun book(
    id: String,
    sha: String = "sha-$id",
    addedAt: Long = 0,
    lastOpenedAt: Long? = null,
  ) = BookEntity(
    id = id,
    title = "Title $id",
    fileName = "$id.pdf",
    sha256 = sha,
    fileSizeBytes = 1024,
    pageCount = 10,
    addedAt = addedAt,
    lastOpenedAt = lastOpenedAt,
    coverFileName = null,
  )

  @Test
  fun insertAndObserveOrdersByLastOpenedThenAdded() =
    runTest {
      db.bookDao().insert(book("A", addedAt = 1, lastOpenedAt = null))
      db.bookDao().insert(book("B", addedAt = 2, lastOpenedAt = 10))
      db.bookDao().insert(book("C", addedAt = 3, lastOpenedAt = null))

      val ids = db.bookDao().observeAll().first().map { it.book.id }

      assertEquals(listOf("B", "C", "A"), ids)
    }

  @Test
  fun duplicateSha256Rejected() =
    runTest {
      db.bookDao().insert(book("A", sha = "same"))

      assertThrows(SQLiteConstraintException::class.java) {
        runBlocking { db.bookDao().insert(book("B", sha = "same")) }
      }
    }

  @Test
  fun deletingBookCascadesPositionAndBookmarks() =
    runTest {
      db.bookDao().insert(book("A"))
      db.readingPositionDao().upsert(ReadingPositionEntity("A", 2, 0.5f, null, 100))
      db.bookmarkDao().add(BookmarkEntity(bookId = "A", pageIndex = 3, createdAt = 100))

      db.bookDao().deleteById("A")

      assertNull(db.readingPositionDao().get("A"))
      assertEquals(emptyList<BookmarkEntity>(), db.bookmarkDao().observe("A").first())
    }

  @Test
  fun upsertPositionReplacesAndKeepsSegmentId() =
    runTest {
      db.bookDao().insert(book("A"))
      db.readingPositionDao().upsert(ReadingPositionEntity("A", 3, 0.1f, "p3:s7", 100))
      db.readingPositionDao().upsert(ReadingPositionEntity("A", 4, 0.2f, "p4:s1", 200))

      val position = db.readingPositionDao().get("A")

      assertEquals(4, position?.pageIndex)
      assertEquals("p4:s1", position?.segmentId)
    }

  @Test
  fun bookmarkAddIsIdempotent() =
    runTest {
      db.bookDao().insert(book("A"))
      db.bookmarkDao().add(BookmarkEntity(bookId = "A", pageIndex = 5, createdAt = 1))
      db.bookmarkDao().add(BookmarkEntity(bookId = "A", pageIndex = 5, createdAt = 2))

      val bookmarks = db.bookmarkDao().observe("A").first()

      assertEquals(1, bookmarks.size)
    }
}
