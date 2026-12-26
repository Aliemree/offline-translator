package dev.davidv.translator.library.reader

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.BookUnlocks
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.PdfUnlocker
import dev.davidv.translator.library.pdf.SharedDocuments
import dev.davidv.translator.library.pdf.UnlockResult
import dev.davidv.translator.library.pdf.UnlockedPdf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

private class Pages : PdfDocumentHandle {
  override val pageCount = 3
  override val pageSizes = List(pageCount) { PdfPageSize(595f, 842f) }

  override suspend fun renderPage(
    pageIndex: Int,
    widthPx: Int,
  ): Bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)

  override suspend fun renderRegion(
    pageIndex: Int,
    region: PageRegion,
    outWidthPx: Int,
    outHeightPx: Int,
  ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

  override fun close() = Unit
}

/** The reader of a password-protected book asks for the password, opens with the right one and asks again next time. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReaderPasswordTest {
  @get:Rule val folder = TemporaryFolder()

  private val scheduler = TestCoroutineScheduler()
  private val dispatcher = StandardTestDispatcher(scheduler)
  private val persistScope = CoroutineScope(SupervisorJob() + dispatcher)
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: LibraryRepository
  private lateinit var unlocks: BookUnlocks
  private lateinit var documents: SharedDocuments
  private lateinit var copyDir: File
  private val passwordsTried = mutableListOf<String>()
  private val bookId = "locked"

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    val context = ApplicationProvider.getApplicationContext<Context>()
    val booksDir = folder.newFolder("books")
    copyDir = folder.newFolder("copies")
    db = OkumaHaneDatabase.inMemory(context)
    unlocks = BookUnlocks(CoroutineScope(Dispatchers.Unconfined), closeDelayMs = 0)
    val opener = PdfOpener { file -> if (file.parentFile == copyDir) PdfOpenResult.Opened(Pages()) else PdfOpenResult.PasswordProtected }
    val unlocker =
      object : PdfUnlocker {
        override fun needsPassword(file: File) = true

        override fun unlock(
          file: File,
          password: String,
        ): UnlockResult {
          passwordsTried += password
          if (password != "doğru") return UnlockResult.WrongPassword
          val copy = File(copyDir, "copy.pdf").apply { writeText("%PDF") }
          return UnlockResult.Unlocked(
            object : UnlockedPdf {
              override val path = copy

              override fun close() = Unit
            },
          )
        }
      }
    repo = LibraryRepository(booksDir, db, opener, unlocker = unlocker, unlocks = unlocks)
    documents = SharedDocuments(repo::open)
    File(booksDir, "$bookId.pdf").writeText("%PDF-1.7 encrypted")
    runBlocking { db.bookDao().insert(BookEntity(bookId, "Gizli", "$bookId.pdf", "sha", 18, 3, 0L, null, null)) }
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  private fun newViewModel() =
    ReaderViewModel(
      bookId,
      repo,
      documents,
      ReaderPreferences(ApplicationProvider.getApplicationContext()),
      SavedStateHandle(),
      persistScope,
    )

  private fun settle(
    vm: ReaderViewModel,
    until: (ReaderUiState) -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + 5_000
    while (!until(vm.state.value)) {
      scheduler.runCurrent()
      check(System.currentTimeMillis() < deadline) { "state stayed ${vm.state.value}" }
      Thread.sleep(5)
    }
  }

  @Test
  fun lockedBookAsksForThePassword() {
    val vm = newViewModel()
    settle(vm) { it !is ReaderUiState.Loading }
    assertEquals(ReaderUiState.NeedsPassword(), vm.state.value)
    assertNull(vm.document)
  }

  @Test
  fun wrongPasswordIsSaidAndTheBookStaysClosed() {
    val vm = newViewModel()
    settle(vm) { it is ReaderUiState.NeedsPassword }

    vm.submitPassword("yanlış")
    settle(vm) { it == ReaderUiState.NeedsPassword(wrongPassword = true) }

    assertNull(vm.document)
    assertNull(unlocks.path(bookId))
  }

  @Test
  fun rightPasswordOpensTheBook() {
    val vm = newViewModel()
    settle(vm) { it is ReaderUiState.NeedsPassword }

    vm.submitPassword("doğru")
    settle(vm) { it is ReaderUiState.Ready }

    assertEquals(3, (vm.state.value as ReaderUiState.Ready).pageSizes.size)
    assertEquals(listOf("doğru"), passwordsTried)
  }

  @Test
  fun blankPasswordIsNotTried() {
    val vm = newViewModel()
    settle(vm) { it is ReaderUiState.NeedsPassword }

    vm.submitPassword("")
    scheduler.runCurrent()

    assertTrue(passwordsTried.isEmpty())
    assertEquals(ReaderUiState.NeedsPassword(), vm.state.value)
  }

  @Test
  fun closingTheReaderLocksTheBookAgain() {
    val store = ViewModelStore()
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = newViewModel() as T
      }
    val vm = ViewModelProvider(store, factory)[ReaderViewModel::class.java]
    settle(vm) { it is ReaderUiState.NeedsPassword }
    vm.submitPassword("doğru")
    settle(vm) { it is ReaderUiState.Ready }

    store.clear()
    scheduler.runCurrent()

    assertNull(unlocks.path(bookId))
    val again = newViewModel()
    settle(again) { it !is ReaderUiState.Loading }
    assertEquals(ReaderUiState.NeedsPassword(), again.state.value)
  }
}
