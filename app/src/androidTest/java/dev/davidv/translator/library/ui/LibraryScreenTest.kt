package dev.davidv.translator.library.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.TestPdfs
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ReadingPositionEntity
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Drives the library screen against a real repository and an in-memory database.
 *
 * The compose-ui-test version bundled with the Compose BOM in use has no
 * `DeviceConfigurationOverride`, so a width is forced with a fixed-size container and a font
 * scale with a replaced [LocalDensity].
 */
@RunWith(AndroidJUnit4::class)
class LibraryScreenTest {
  @get:Rule val composeRule = createComposeRule()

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

  /** Owns the screens' view models, so they are cleared before the database closes. */
  private val viewModels = ViewModelStore()

  @After
  fun tearDown() {
    // A view model keeps reading the database after the test's last check (its book list is read
    // again after every change). Clearing it stops those reads, and an empty transaction waits for
    // one already running, so the in-memory database is not closed under a query, which would end
    // the test process.
    composeRule.runOnIdle { viewModels.clear() }
    runBlocking { db.withTransaction {} }
    db.close()
    booksDir.deleteRecursively()
  }

  private fun newViewModel(): LibraryViewModel {
    val created = LibraryViewModel(repo, "Untitled")
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = created as T
      }
    return ViewModelProvider(viewModels, factory)["library-${UUID.randomUUID()}", LibraryViewModel::class.java]
  }

  private fun insertBook(
    id: String,
    title: String,
    pageCount: Int = 100,
    page: Int? = null,
  ) = runBlocking {
    db.bookDao().insert(BookEntity(id, title, "$id.pdf", "sha-$id", 1, pageCount, 0L, null, null))
    if (page != null) db.readingPositionDao().upsert(ReadingPositionEntity(id, page, 0f, null, 0L))
  }

  private fun show(wrap: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
    val viewModel = newViewModel()
    composeRule.setContent {
      wrap { LibraryScreen(viewModel, onOpenBook = {}, onBack = {}) }
    }
  }

  @Test
  fun emptyStateShown() {
    show()

    composeRule.onNodeWithTag("library-empty").assertIsDisplayed()
    composeRule.onNodeWithText(context.getString(R.string.library_empty)).assertIsDisplayed()
    composeRule
      .onNodeWithTag("library-import-empty")
      .assertIsDisplayed()
      .assertHasClickAction()
      .assertIsEnabled()
      .assertTextContains(context.getString(R.string.library_add_book))
  }

  @Test
  fun emptyStateAddButtonDisabledWhileImporting() {
    var importing by mutableStateOf(false)
    composeRule.setContent { EmptyLibrary(importing = importing, onAddBook = {}) }

    composeRule.onNodeWithTag("library-import-empty").assertIsEnabled()
    composeRule.runOnIdle { importing = true }
    composeRule.onNodeWithTag("library-import-empty").assertIsNotEnabled()
  }

  @Test
  fun topBarAddButtonIsLabelled() {
    show()

    composeRule
      .onNodeWithTag("library-import")
      .assertIsDisplayed()
      .assertIsEnabled()
      .assertTextContains(context.getString(R.string.library_add_book))
  }

  @Test
  fun itemsShowTitleAndProgress() {
    insertBook("a", "Sefiller", pageCount = 100, page = 49)

    show()

    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") }
    composeRule.onNodeWithText("Sefiller").assertIsDisplayed()
    composeRule.onNodeWithText(context.getString(R.string.library_pages_progress, 50, 100, 50)).assertIsDisplayed()
  }

  @Test
  fun searchFilters() {
    insertBook("a", "IŞIK ÇAĞI")
    insertBook("b", "Beyaz Diş")
    show()
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") && exists("library-item-b") }

    composeRule.onNodeWithTag("library-search").performTextInput("ışık")

    composeRule.waitUntil(TIMEOUT_MS) { !exists("library-item-b") }
    composeRule.onNodeWithTag("library-item-a").assertIsDisplayed()
  }

  @Test
  fun deleteRequiresConfirmationAndOffersUndo() {
    insertBook("a", "Sefiller")
    show()
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") }

    composeRule.onNodeWithTag("library-more-a").performClick()
    composeRule.onNodeWithTag("library-delete-a").performClick()
    composeRule.onNodeWithText(context.getString(R.string.library_delete_message, "Sefiller")).assertIsDisplayed()
    composeRule.onNodeWithTag("library-delete-cancel").performClick()
    composeRule.onNodeWithTag("library-item-a").assertIsDisplayed()

    composeRule.onNodeWithTag("library-more-a").performClick()
    composeRule.onNodeWithTag("library-delete-a").performClick()
    composeRule.onNodeWithTag("library-delete-confirm").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { !exists("library-item-a") }
    composeRule.onNodeWithText(context.getString(R.string.library_undo)).performClick()
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") }
    assertTrue(runBlocking { repo.book("a") } != null)

    composeRule.onNodeWithTag("library-more-a").performClick()
    composeRule.onNodeWithTag("library-delete-a").performClick()
    composeRule.onNodeWithTag("library-delete-confirm").performClick()
    composeRule.waitUntil(TIMEOUT_MS) { !exists("library-item-a") }
    // The undo message closes by itself after its long duration; only then is the book removed.
    assertTrue(runBlocking { repo.book("a") } != null)
    composeRule.waitUntil(SNACKBAR_CLOSE_MS) { runBlocking { repo.book("a") } == null }
  }

  @Test
  fun renameChangesTheTitle() {
    insertBook("a", "en_sefiller_hugo")
    show()
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") }

    composeRule.onNodeWithTag("library-more-a").performClick()
    composeRule.onNodeWithTag("library-rename-a").performClick()
    composeRule.onNodeWithTag("library-rename-field").performTextClearance()
    composeRule.onNodeWithTag("library-rename-confirm").assertIsNotEnabled()
    composeRule.onNodeWithTag("library-rename-field").performTextInput("Sefiller")
    composeRule.onNodeWithTag("library-rename-confirm").performClick()

    composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithText("Sefiller").fetchSemanticsNodes().isNotEmpty() }
    assertEquals("Sefiller", runBlocking { repo.book("a")?.title })
  }

  @Test
  fun sortMenuOrdersByTitleAndEmptySearchSaysSo() {
    insertBook("a", "Zübük")
    insertBook("b", "Ankara")
    show()
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") && exists("library-item-b") }

    composeRule.onNodeWithTag("library-sort").assertHeightIsAtLeast(48.dp).performClick()
    composeRule.onNodeWithTag("library-sort-title").performClick()
    composeRule.onNodeWithTag("library-sort").assertTextContains(context.getString(R.string.library_sort_title), substring = true)
    // Reading order: a higher row first, then the left cell of a grid row.
    composeRule.waitUntil(TIMEOUT_MS) {
      val a = composeRule.onNodeWithTag("library-item-a").fetchSemanticsNode().positionInRoot
      val b = composeRule.onNodeWithTag("library-item-b").fetchSemanticsNode().positionInRoot
      b.y < a.y || (b.y == a.y && b.x < a.x)
    }

    composeRule.onNodeWithTag("library-search").performTextInput("savaş")
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-no-matches") }
    composeRule.onNodeWithText(context.getString(R.string.library_no_matches, "savaş")).assertIsDisplayed()
  }

  @Test
  fun tabletWidthUsesGrid() {
    insertBook("a", "Bir")
    insertBook("b", "İki")
    insertBook("c", "Üç")
    show { content -> Box(Modifier.requiredSize(1005.dp, 600.dp)) { content() } }
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") && exists("library-item-b") }

    val tops =
      listOf("a", "b", "c").map {
        composeRule.onNodeWithTag("library-item-$it").fetchSemanticsNode().positionInRoot.y
      }

    assertTrue("Expected two items on one row: $tops", tops.groupingBy { it }.eachCount().values.any { it >= 2 })
  }

  @Test
  fun largeFontScaleKeepsActionsReachable() {
    insertBook("a", "Çok uzun bir kitap adı ki iki satıra sığmayabilir")
    show { content ->
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) { content() }
    }
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") }

    composeRule.onNodeWithTag("library-import").assertIsDisplayed().assertHasClickAction().assertIsEnabled()
    composeRule.onNodeWithTag("library-more-a").assertIsDisplayed().assertHasClickAction()
  }

  @Test
  fun deleteButtonIsAFullTouchTarget() {
    insertBook("a", "Kitap")
    show()
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") }

    composeRule
      .onNodeWithTag("library-more-a")
      .assertWidthIsAtLeast(48.dp)
      .assertHeightIsAtLeast(48.dp)
  }

  @Test
  fun largeFontScaleWidensGridCells() {
    insertBook("a", "Çok uzun bir kitap adı ki iki satıra sığmayabilir")
    var densityPx = 0f
    show { content ->
      val density = LocalDensity.current
      densityPx = density.density
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        Box(Modifier.requiredSize(1005.dp, 600.dp)) { content() }
      }
    }
    composeRule.waitUntil(TIMEOUT_MS) { exists("library-item-a") }

    // At font scale 2 the minimum cell width is 160dp x 1.5; the unscaled 160dp would give 185dp cells here.
    val card = composeRule.onNodeWithTag("library-item-a").fetchSemanticsNode().boundsInRoot
    assertTrue("Grid cell is ${card.width / densityPx} dp wide", card.width >= 240f * densityPx)
    val delete = composeRule.onNodeWithTag("library-more-a").fetchSemanticsNode().boundsInRoot
    assertTrue("Delete button $delete is outside the card $card", delete.left >= card.left && delete.right <= card.right)
  }

  @Test
  fun existingBookOpensWithoutWaitingForSnackbar() {
    val uri = Uri.fromFile(TestPdfs.uniform(context, 1))
    val viewModel = newViewModel()
    val opened = AtomicInteger()
    composeRule.setContent { LibraryScreen(viewModel, onOpenBook = { opened.incrementAndGet() }, onBack = {}) }

    composeRule.runOnIdle { viewModel.import(context, uri) }
    composeRule.waitUntil(TIMEOUT_MS) { opened.get() == 1 }
    composeRule.waitUntil(TIMEOUT_MS) { !viewModel.state.value.importing }
    composeRule.runOnIdle { viewModel.import(context, uri) }

    // Opening must not wait for the message. The reader opens right away and would take a
    // snackbar with it unseen, so the message is a toast shown by the system, not a snackbar here.
    composeRule.waitUntil(SNACKBAR_FREE_TIMEOUT_MS) { opened.get() == 2 }
    composeRule.waitForIdle()
    assertTrue(
      "no snackbar holds the message",
      composeRule.onAllNodesWithText(context.getString(R.string.library_already_added)).fetchSemanticsNodes().isEmpty(),
    )
  }

  private fun exists(tag: String) = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

  private companion object {
    const val TIMEOUT_MS = 10_000L
    const val SNACKBAR_FREE_TIMEOUT_MS = 2_000L

    // A long snackbar stays 10 s; the margin covers a slow emulator.
    const val SNACKBAR_CLOSE_MS = 25_000L
  }
}
