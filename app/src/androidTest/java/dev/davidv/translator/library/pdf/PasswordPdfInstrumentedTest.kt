package dev.davidv.translator.library.pdf

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.OkumaHaneDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * A PDF with a user password (`library/password.pdf`, the AES-256 copy of `library/geometry.pdf`
 * under `okuma123`) goes through MuPDF and the platform renderer on the device: the wrong password
 * is refused, the right one stores the encrypted file, draws its pages and reads the same text as
 * the unprotected original, and a relock asks again.
 */
@RunWith(AndroidJUnit4::class)
class PasswordPdfInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val assets = InstrumentationRegistry.getInstrumentation().context.assets
  private lateinit var booksDir: File
  private lateinit var scratch: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var unlocks: BookUnlocks
  private lateinit var repo: LibraryRepository

  @Before
  fun setUp() {
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    scratch = File(context.cacheDir, "unlock-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
    unlocks = BookUnlocks(CoroutineScope(Dispatchers.IO), closeDelayMs = 0)
    repo = LibraryRepository(booksDir, db, AndroidPdfOpener(), unlocker = NativePdfUnlocker(scratch), unlocks = unlocks)
  }

  @After
  fun tearDown() {
    db.close()
    booksDir.deleteRecursively()
    scratch.deleteRecursively()
  }

  private suspend fun import(
    asset: String,
    password: String? = null,
  ) = repo.import({ assets.open(asset) }, asset.substringAfter('/'), null, "Başlıksız", password)

  private fun lines(file: File): List<String> =
    uniffi.bindings
      .pageLayouts(file.absolutePath, listOf(0u))
      .single()
      .blocks
      .flatMap { block -> block.lines.map { it.text } }

  @Test
  fun withoutAPasswordTheFileAsksForOne() =
    runBlocking {
      assertEquals(ImportResult.PasswordProtected, import("library/password.pdf"))
      assertTrue(booksDir.listFiles().orEmpty().isEmpty())
    }

  @Test
  fun aWrongPasswordIsRefusedAndKeepsNothing() =
    runBlocking {
      assertEquals(ImportResult.WrongPassword, import("library/password.pdf", "yanlış"))
      assertTrue(booksDir.listFiles().orEmpty().isEmpty())
      assertTrue(scratch.listFiles().orEmpty().isEmpty())
    }

  @Test
  fun theRightPasswordOpensDrawsAndReadsTheBook() =
    runBlocking {
      val id = (import("library/password.pdf", "okuma123") as ImportResult.Imported).bookId
      val book = repo.book(id)!!
      assertEquals(2, book.pageCount)
      // The library keeps the file as it came; only the in-memory copy is decrypted.
      assertTrue(NativePdfUnlocker(scratch).needsPassword(repo.bookFile(book)))
      assertTrue(repo.readableFile(book).path.startsWith("/proc/self/fd/"))
      assertTrue("no decrypted file is left on disk", scratch.listFiles().orEmpty().isEmpty())

      val opened = repo.open(id) as PdfOpenResult.Opened
      val bitmap = opened.document.use { it.renderPage(0, 300) }
      val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
      assertTrue("the page shows ink", pixels.any { it != Color.WHITE })

      val original = File(context.cacheDir, "geometry-${UUID.randomUUID()}.pdf")
      assets.open("library/geometry.pdf").use { input -> original.outputStream().use { input.copyTo(it) } }
      try {
        val expected = lines(original)
        assertFalse(expected.isEmpty())
        assertEquals(expected, lines(repo.readableFile(book)))
      } finally {
        original.delete()
      }
    }

  @Test
  fun afterARelockTheBookAsksAgainAndOpensWithItsPassword() =
    runBlocking {
      val id = (import("library/password.pdf", "okuma123") as ImportResult.Imported).bookId

      repo.relock(id)

      assertEquals(PdfOpenResult.PasswordProtected, repo.open(id))
      assertEquals(UnlockResult.WrongPassword, repo.unlock(id, "Okuma123"))
      assertTrue(repo.unlock(id, "okuma123") is UnlockResult.Unlocked)
      (repo.open(id) as PdfOpenResult.Opened).document.close()
    }

  @Test
  fun anOwnerPasswordOnlyFileOpensWithoutAPrompt() =
    runBlocking {
      val result = import("library/owner-locked.pdf")
      assertTrue("$result", result is ImportResult.Imported)
      assertFalse(NativePdfUnlocker(scratch).needsPassword(repo.bookFile(repo.book((result as ImportResult.Imported).bookId)!!)))
    }
}
