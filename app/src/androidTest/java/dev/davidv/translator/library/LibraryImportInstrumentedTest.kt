package dev.davidv.translator.library

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LibraryImportInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: LibraryRepository

  @Before
  fun setUp() {
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
    repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
  }

  @After
  fun tearDown() {
    db.close()
    booksDir.deleteRecursively()
  }

  @Test
  fun imports300PagePdfWithinBudget() =
    runBlocking {
      val pdf = TestPdfs.uniform(context, 300)
      try {
        val started = System.nanoTime()
        val result = repo.import({ pdf.inputStream() }, "Uzun.pdf", pdf.length(), "Başlıksız")
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        Log.i("LibraryImport", "300-page import took $elapsedMs ms")

        assertTrue("Unexpected result: $result", result is ImportResult.Imported)
        repo.awaitCovers()
        val book = repo.book((result as ImportResult.Imported).bookId)!!
        assertEquals(300, book.pageCount)
        assertTrue(repo.coverFile(book)!!.isFile)
        assertTrue("Import took $elapsedMs ms", elapsedMs <= 10_000)
      } finally {
        pdf.delete()
      }
    }

  @Test
  fun realEncryptedPdfRejected() =
    runBlocking {
      val assets = InstrumentationRegistry.getInstrumentation().context.assets

      val result = repo.import({ assets.open("library/encrypted.pdf") }, "encrypted.pdf", null, "Başlıksız")

      assertEquals(ImportResult.PasswordProtected, result)
      assertTrue(booksDir.listFiles().orEmpty().isEmpty())
    }
}
