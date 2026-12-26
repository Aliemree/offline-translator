package dev.davidv.translator.library.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.BookUnlocks
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.PdfUnlocker
import dev.davidv.translator.library.pdf.UnlockResult
import dev.davidv.translator.library.pdf.UnlockedPdf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

private class OnePage : PdfDocumentHandle {
  override val pageCount = 1
  override val pageSizes = listOf(PdfPageSize(595f, 842f))

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = Unit
}

/** Adding a password-protected PDF asks for its password, says when it is wrong, and shows the lock on the card. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LibraryPasswordImportTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var db: OkumaHaneDatabase
  private lateinit var copyDir: File
  private lateinit var vm: LibraryViewModel
  private val tried = mutableListOf<String>()

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    context = ApplicationProvider.getApplicationContext()
    db = OkumaHaneDatabase.inMemory(context)
    copyDir = folder.newFolder("copies")
    val unlocker =
      object : PdfUnlocker {
        override fun needsPassword(file: File) = file.readText().contains("/Encrypt")

        override fun unlock(
          file: File,
          password: String,
        ): UnlockResult {
          tried += password
          if (password != "açık susam") return UnlockResult.WrongPassword
          val copy = File(copyDir, "c${tried.size}.pdf").apply { writeText("%PDF plain") }
          return UnlockResult.Unlocked(
            object : UnlockedPdf {
              override val path = copy

              override fun close() = Unit
            },
          )
        }
      }
    val opener =
      PdfOpener { file ->
        if (file.parentFile == copyDir || !file.readText().contains("/Encrypt")) {
          PdfOpenResult.Opened(
            OnePage(),
          )
        } else {
          PdfOpenResult.PasswordProtected
        }
      }
    val unlocks = BookUnlocks(CoroutineScope(Dispatchers.Unconfined), closeDelayMs = 0)
    val repo = LibraryRepository(folder.newFolder("books"), db, opener, unlocker = unlocker, unlocks = unlocks)
    vm = LibraryViewModel(repo, "Untitled", commitScope = CoroutineScope(SupervisorJob() + Dispatchers.Default))
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  private fun lockedUri(): Uri = Uri.fromFile(folder.newFile("gizli.pdf").apply { writeText("%PDF-1.7 /Encrypt 5 0 R") })

  private fun awaitRequest(condition: (ImportPasswordRequest?) -> Boolean): ImportPasswordRequest? =
    runBlocking { withTimeout(TIMEOUT_MS) { vm.passwordRequest.first(condition) } }

  @Test
  fun aProtectedFileAsksForItsPasswordInsteadOfAMessage() =
    runBlocking {
      val uri = lockedUri()
      vm.import(context, uri)

      assertEquals(ImportPasswordRequest(uri), awaitRequest { it != null })
      assertNull("no message is shown", withTimeoutOrNull(200) { vm.events.first() })
      assertTrue(tried.isEmpty())
    }

  @Test
  fun aWrongPasswordAsksAgainAndSaysItWasWrong() =
    runBlocking {
      val uri = lockedUri()
      vm.import(context, uri)
      awaitRequest { it != null }

      vm.submitImportPassword(context, "yanlış")

      assertEquals(ImportPasswordRequest(uri, wrongPassword = true), awaitRequest { it?.wrongPassword == true })
      assertEquals(listOf("yanlış"), tried)
      assertTrue(vm.state.value.items.isEmpty())
    }

  @Test
  fun theRightPasswordAddsTheBookOpensItAndShowsTheLock() =
    runBlocking {
      vm.import(context, lockedUri())
      awaitRequest { it != null }

      vm.submitImportPassword(context, "açık susam")

      val opened = withTimeout(TIMEOUT_MS) { vm.events.first() }
      assertTrue(opened is LibraryEvent.OpenBook)
      assertNull(awaitRequest { it == null })
      val item = withTimeout(TIMEOUT_MS) { vm.state.first { s -> s.items.any { it.locked } } }.items.single()
      assertEquals((opened as LibraryEvent.OpenBook).bookId, item.id)
    }

  @Test
  fun cancelEndsTheRequestWithoutAddingTheBook() =
    runBlocking {
      vm.import(context, lockedUri())
      awaitRequest { it != null }

      vm.cancelImportPassword()

      assertNull(awaitRequest { it == null })
      assertTrue(tried.isEmpty())
      assertTrue(vm.state.value.items.isEmpty())
    }

  @Test
  fun aPlainBookHasNoLock() =
    runBlocking {
      vm.import(context, Uri.fromFile(folder.newFile("açık.pdf").apply { writeText("%PDF-1.4 plain") }))
      withTimeout(TIMEOUT_MS) { vm.events.first() }
      val items = withTimeout(TIMEOUT_MS) { vm.state.first { it.items.isNotEmpty() } }.items
      assertEquals(listOf(false), items.map { it.locked })
    }

  private companion object {
    const val TIMEOUT_MS = 5_000L
  }
}
