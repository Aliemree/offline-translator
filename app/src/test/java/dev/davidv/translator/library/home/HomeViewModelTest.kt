package dev.davidv.translator.library.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ReadingPositionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The continue card over a real in-memory Room database. Room delivers on its own threads, so
 * assertions wait on the state flow with a timeout instead of assuming an emission has happened.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class HomeViewModelTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var booksDir: File

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    val context: Context = ApplicationProvider.getApplicationContext()
    db = OkumaHaneDatabase.inMemory(context)
    booksDir = folder.newFolder("books")
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  private fun newViewModel() = HomeViewModel(db.bookDao(), files = { File(booksDir, it.fileName) })

  private fun insertBook(
    id: String,
    openedAt: Long?,
    page: Int? = null,
    pageCount: Int = 200,
    withFile: Boolean = true,
  ) = runBlocking {
    if (withFile) File(booksDir, "$id.pdf").writeText("%PDF-1.4 $id")
    db.bookDao().insert(BookEntity(id, "Kitap $id", "$id.pdf", "sha-$id", 1, pageCount, 0L, openedAt, null))
    if (page != null) db.readingPositionDao().upsert(ReadingPositionEntity(id, page, 0f, null, 0L))
  }

  private fun HomeViewModel.await(condition: (ContinueBook?) -> Boolean): ContinueBook? =
    runBlocking { withTimeout(TIMEOUT_MS) { state.first { it.loaded && condition(it.book) }.book } }

  @Test
  fun continueShowsMostRecentlyOpened() {
    insertBook("old", openedAt = 1_000L, page = 3)
    insertBook("new", openedAt = 5_000L, page = 117, pageCount = 280)
    insertBook("never", openedAt = null)

    val card = newViewModel().await { it?.bookId == "new" }!!

    assertEquals("Kitap new", card.title)
    assertEquals(118, card.pageLabel)
    assertEquals(280, card.pageCount)
    assertEquals(42, card.progressPercent)
  }

  @Test
  fun continueCardSkipsDeletedOrMissingBook() {
    insertBook("older", openedAt = 1_000L, page = 9)
    insertBook("gone", openedAt = 9_000L, page = 1, withFile = false)
    insertBook("deleted", openedAt = 7_000L)

    val vm = newViewModel()
    // The newest book has no file on disk, so the card moves on to the next opened one.
    assertEquals("deleted", vm.await { it?.bookId == "deleted" }?.bookId)

    runBlocking { db.bookDao().deleteById("deleted") }
    assertEquals("older", vm.await { it?.bookId == "older" }?.bookId)

    runBlocking { db.bookDao().deleteById("older") }
    assertNull(vm.await { it == null })
  }

  @Test
  fun noOpenedBookHidesContinue() {
    insertBook("fresh", openedAt = null)

    val vm = newViewModel()
    // Wait for Room's first emission: the card stays empty only once the book list has been read.
    val loaded = runBlocking { withTimeout(TIMEOUT_MS) { vm.state.first { it.loaded } } }

    assertNull(loaded.book)
  }

  @Test
  fun aBookWaitingForRemovalIsSkippedAndComesBackOnUndo() {
    insertBook("old", openedAt = 1_000L)
    insertBook("new", openedAt = 5_000L)
    val hidden = MutableStateFlow(setOf("new"))
    val viewModel = HomeViewModel(db.bookDao(), files = { File(booksDir, it.fileName) }, hidden = hidden)

    assertEquals("old", viewModel.await { it?.bookId == "old" }?.bookId)
    hidden.value = emptySet()
    assertEquals("new", viewModel.await { it?.bookId == "new" }?.bookId)
  }

  @Test
  fun firstStateIsNotLoaded() {
    insertBook("opened", openedAt = 1L)

    // The flow has not read the database yet: the card must not say "no book".
    assertEquals(false, newViewModel().state.value.loaded)
  }

  private companion object {
    const val TIMEOUT_MS = 5_000L
  }
}
