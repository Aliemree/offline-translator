package dev.davidv.translator.library

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.MainActivity
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.ui.TranslatorViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Drives MainActivity with "Open with" and "Share" intents against the app's own library.
 *
 * The tests use the real database through [TranslatorApplication.library], which may hold the
 * reader's own books on a real device. Each test records the books present before it runs, counts
 * and deletes only books added after that, and never touches the others. Every generated PDF ends
 * with a unique comment, so its content never matches an existing book. PDFs are written to a
 * cache directory that the app's FileProvider serves, which gives the intents real content URIs.
 */
@RunWith(AndroidJUnit4::class)
class LibraryIntentInstrumentedTest {
  @get:Rule val composeRule = createEmptyComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val repo get() = (context.applicationContext as TranslatorApplication).library

  // Under the scratch directory: the app FileProvider shares nothing else.
  private val shareDir = File(context.cacheDir, "okumahane-tmp/library-intent-test")
  private val scenarios = mutableListOf<ActivityScenario<MainActivity>>()
  private val pdfName = "Deneme-${UUID.randomUUID().toString().take(8)}.pdf"
  private var preexistingIds: Set<String> = emptySet()

  /** UI automation that lists every window on screen, the keyboard's included. */
  private val automation: UiAutomation by lazy {
    InstrumentationRegistry.getInstrumentation().uiAutomation.apply {
      serviceInfo = serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }
  }

  @Before
  fun setUp() {
    preexistingIds = allBookIds()
    shareDir.deleteRecursively()
    shareDir.mkdirs()
  }

  @After
  fun tearDown() {
    closeAll()
    deleteCreatedBooks()
    shareDir.deleteRecursively()
  }

  @Test
  fun viewIntentImportsAndOpensReader() {
    launch(viewIntent(pdfUri(pages = 5)))

    waitForText(pageIndicator(1, 5))
    assertEquals(1, bookCount())
  }

  @Test
  fun viewIntentSamePdfTwiceOpensExistingAtSavedPage() {
    val uri = pdfUri(pages = 5)
    launch(viewIntent(uri))
    waitForText(pageIndicator(1, 5))
    closeAll()
    val id = createdBookIds().single()
    runBlocking { repo.savePosition(id, 3, 0f) }
    assertEquals(3, runBlocking { repo.position(id) }?.pageIndex)

    launch(viewIntent(uri))

    waitForText(pageIndicator(4, 5))
    assertEquals(1, bookCount())
  }

  @Test
  fun viewIntentOpensReaderWithoutLanguages() {
    launch(viewIntent(pdfUri(pages = 5)))

    waitForText(pageIndicator(1, 5))
    assertEquals(1, bookCount())

    // An external book opens above the library, which sits on the home screen; the home screen
    // needs no language pack, with or without packs on the device.
    Espresso.pressBack()
    composeRule.waitUntil(TIMEOUT_MS) { tagCount("library-search") > 0 && tagCount("home") == 0 }
    Espresso.pressBack()
    composeRule.waitUntil(TIMEOUT_MS) { tagCount("home") > 0 }
  }

  @Test
  fun sendPdfShowsChoiceAndReadPathOpensReader() {
    launch(sendIntent(pdfUri(pages = 3)))

    waitForText(context.getString(R.string.share_pdf_title))
    composeRule.onNodeWithText(context.getString(R.string.share_pdf_read)).performClick()

    waitForText(pageIndicator(1, 3))
    assertEquals(1, bookCount())
  }

  @Test
  fun sendPdfTranslatePathUsesExistingDocumentFlow() {
    val scenario = launch(sendIntent(pdfUri(pages = 3)))
    val viewModel = translatorViewModel(scenario)

    waitForText(context.getString(R.string.share_pdf_title))
    composeRule.onNodeWithText(context.getString(R.string.share_pdf_translate)).performClick()

    // The document drawer's pending state is the existing flow's input; its sheet itself needs
    // an installed language pair, so the state is the signal that holds on every device.
    composeRule.waitUntil(TIMEOUT_MS) { viewModel.documents.pendingDocument.value != null }
    assertEquals(pdfName, viewModel.documents.pendingDocument.value?.displayName)
    assertNull(viewModel.pendingSharedPdf.value)
    composeRule.waitUntil(TIMEOUT_MS) { textCount(context.getString(R.string.share_pdf_title)) == 0 }
    assertEquals(0, bookCount())
    scenario.onActivity { viewModel.documents.dismissPending() }
  }

  @Test
  fun sendPdfCancelLeavesNothingBehind() {
    val scenario = launch(sendIntent(pdfUri(pages = 3)))
    val viewModel = translatorViewModel(scenario)

    waitForText(context.getString(R.string.share_pdf_title))
    composeRule.onNodeWithTag("share-pdf-cancel").assertHeightIsAtLeast(48.dp).performClick()

    composeRule.waitUntil(TIMEOUT_MS) { textCount(context.getString(R.string.share_pdf_title)) == 0 }
    assertNull(viewModel.pendingSharedPdf.value)
    assertNull(viewModel.documents.pendingDocument.value)
    assertEquals(0, bookCount())
  }

  @Test
  fun sendEpubSaysTheLibraryCannotOpenItAndOffersTranslation() {
    val epub = File(shareDir, "Roman.epub").apply { writeBytes(byteArrayOf(0x50, 0x4b, 0x03, 0x04)) }
    val scenario = launch(sendIntent(contentUri(epub), "application/epub+zip"))
    val viewModel = translatorViewModel(scenario)

    waitForText(context.getString(R.string.share_document_not_book_title))
    composeRule.onNodeWithText(context.getString(R.string.share_document_not_book_message)).assertIsDisplayed()
    composeRule.onNodeWithTag("share-document-translate").performClick()

    composeRule.waitUntil(TIMEOUT_MS) { viewModel.documents.pendingDocument.value != null }
    assertEquals("Roman.epub", viewModel.documents.pendingDocument.value?.displayName)
    assertNull(viewModel.pendingSharedNonPdfBook.value)
    assertEquals(0, bookCount())
    scenario.onActivity { viewModel.documents.dismissPending() }
  }

  @Test
  fun sendOdtCancelLeavesNothingBehind() {
    val odt = File(shareDir, "Notlar.odt").apply { writeBytes(byteArrayOf(0x50, 0x4b, 0x03, 0x04)) }
    val scenario = launch(sendIntent(contentUri(odt), "application/vnd.oasis.opendocument.text"))
    val viewModel = translatorViewModel(scenario)

    waitForText(context.getString(R.string.share_document_not_book_title))
    composeRule.onNodeWithTag("share-document-cancel").performClick()

    composeRule.waitUntil(TIMEOUT_MS) { textCount(context.getString(R.string.share_document_not_book_title)) == 0 }
    assertNull(viewModel.pendingSharedNonPdfBook.value)
    assertNull(viewModel.documents.pendingDocument.value)
  }

  @Test
  fun viewIntentNonPdfIgnoredByLibrary() {
    val text = File(shareDir, "not-a-book.txt").apply { writeText("Merhaba") }
    val uri = contentUri(text)
    val scenario = launch(viewIntent(uri, "text/plain"))
    val viewModel = translatorViewModel(scenario)

    // The launcher start screen is the home screen; its tag shows the app has composed.
    composeRule.waitUntil(TIMEOUT_MS) { tagCount("home") > 0 }
    SystemClock.sleep(SETTLE_MS)
    composeRule.waitForIdle()

    assertEquals(0, bookCount())
    assertEquals(0, tagCount(PAGE_INDICATOR_TAG))
    assertEquals(0, textCount(context.getString(R.string.share_pdf_title)))
    assertNull(viewModel.pendingSharedPdf.value)
    assertNull(viewModel.documents.pendingDocument.value)
  }

  @Test
  fun backFromReaderReturnsToLibrary() {
    val pdf = pdfFile(pages = 2)
    val imported = runBlocking { repo.importUri(context, contentUri(pdf), "Untitled") }
    val id = (imported as ImportResult.Imported).bookId
    val scenario = launch(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))

    // The launcher opens the home screen, which lists the library with its search field.
    composeRule.waitUntil(TIMEOUT_MS) { tagCount("home") > 0 }
    // Other books may fill the list on a real device; the search shows only this test's book. The
    // title drops the file name's punctuation ("Deneme-1a2b" becomes "Deneme 1a2b"), so the search
    // uses the random part alone.
    // On a short phone screen the search and the found book sit below the home screen's cards, out
    // of the lazily composed list or under the keyboard until the list is scrolled to them.
    composeRule.waitUntil(TIMEOUT_MS) { scrolledTo("library-search") }
    composeRule.onNodeWithTag("library-search").performTextInput(pdfName.removePrefix("Deneme-").removeSuffix(".pdf"))
    composeRule.waitUntil(TIMEOUT_MS) { scrolledTo("library-item-$id") }
    composeRule.onNodeWithTag("library-item-$id").performClick()
    waitForText(pageIndicator(1, 2))

    // Opening a book must close the keyboard; Back while it is still hiding would only dismiss it.
    var keyboardHidden = false
    runCatching {
      composeRule.waitUntil(KEYBOARD_HIDE_TIMEOUT_MS) {
        keyboardHidden = !isKeyboardVisible(scenario)
        keyboardHidden
      }
    }
    assertTrue("The keyboard stayed open after the book opened", keyboardHidden)

    // Back goes to the activity's back dispatcher, where the system key lands once no keyboard
    // window is up. A key event could still reach the input method's own back callback, which
    // outlives the reported hide while its hide animation runs on a slow emulator, and would
    // only finish hiding the keyboard.
    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    // The reader leaves with the navigation transition, so both conditions are awaited together.
    composeRule.waitUntil(TIMEOUT_MS) { tagCount(PAGE_INDICATOR_TAG) == 0 && scrolledTo("library-item-$id") }
  }

  @Test
  fun manifestDeclaresPdfViewFilter() {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(pdfUri(pages = 1), PDF_MIME)

    @Suppress("DEPRECATION")
    val matches = context.packageManager.queryIntentActivities(intent, 0)

    assertTrue(
      "Resolved: ${matches.map { it.activityInfo.name }}",
      matches.any {
        it.activityInfo.packageName == context.packageName && it.activityInfo.name == MainActivity::class.java.name
      },
    )
  }

  /**
   * Whether the keyboard is on screen. The window insets report it hidden as soon as the hide is
   * requested, while the keyboard window still animates out and still takes Back; so the
   * keyboard also counts as visible while an input method window is listed.
   */
  private fun isKeyboardVisible(scenario: ActivityScenario<MainActivity>): Boolean {
    var visible = false
    scenario.onActivity {
      visible = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }
    return visible || automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
  }

  private fun launch(intent: Intent): ActivityScenario<MainActivity> =
    ActivityScenario.launch<MainActivity>(intent).also { scenarios += it }

  /**
   * Closes every activity and waits for the reader's last position write, which runs after the
   * screen is gone and must finish before the test edits or deletes the book.
   */
  private fun closeAll() {
    scenarios.forEach { it.close() }
    scenarios.clear()
    SystemClock.sleep(SETTLE_MS)
  }

  private fun allBookIds(): Set<String> = runBlocking { repo.observeBooks().first().map { it.book.id }.toSet() }

  private fun createdBookIds(): Set<String> = allBookIds() - preexistingIds

  /** Deletes only the books this test added; books that existed before it are kept. */
  private fun deleteCreatedBooks() =
    runBlocking {
      createdBookIds().forEach { repo.delete(it) }
    }

  private fun bookCount(): Int = createdBookIds().size

  private fun translatorViewModel(scenario: ActivityScenario<MainActivity>): TranslatorViewModel {
    var viewModel: TranslatorViewModel? = null
    // MainActivity created this instance in onCreate; the provider returns it from the store.
    scenario.onActivity { viewModel = ViewModelProvider(it)[TranslatorViewModel::class.java] }
    return checkNotNull(viewModel)
  }

  private fun pdfFile(pages: Int): File {
    val generated = TestPdfs.uniform(context, pages)
    val target = File(shareDir, pdfName)
    generated.copyTo(target, overwrite = true)
    generated.delete()
    // Bytes after %%EOF are ignored by PDF readers but change the SHA-256, so the import never
    // reports an existing book as a duplicate of this one.
    target.appendText("\n% ${UUID.randomUUID()}\n")
    return target
  }

  private fun pdfUri(pages: Int): Uri = contentUri(pdfFile(pages))

  private fun contentUri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

  private fun viewIntent(
    uri: Uri,
    type: String = PDF_MIME,
  ): Intent =
    Intent(context, MainActivity::class.java)
      .setAction(Intent.ACTION_VIEW)
      .setDataAndType(uri, type)
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

  private fun sendIntent(
    uri: Uri,
    type: String = PDF_MIME,
  ): Intent =
    Intent(context, MainActivity::class.java)
      .setAction(Intent.ACTION_SEND)
      .setType(type)
      .putExtra(Intent.EXTRA_STREAM, uri)
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

  private fun pageIndicator(
    page: Int,
    count: Int,
  ): String = context.getString(R.string.reader_page_indicator, page, count)

  // fetchSemanticsNodes throws until the activity has a Compose hierarchy; that counts as none.
  private fun textCount(text: String): Int = countOrZero { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size }

  private fun tagCount(tag: String): Int = countOrZero { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size }

  /**
   * Whether [tag] is composed, after scrolling the one-column home list to it when there is one, so
   * it is also fully inside the list's visible part (above the keyboard while the search is typed).
   */
  private fun scrolledTo(tag: String): Boolean {
    if (tagCount("home-list") > 0) {
      runCatching { composeRule.onNodeWithTag("home-list").performScrollToNode(hasTestTag(tag)) }
    }
    return tagCount(tag) > 0
  }

  private fun countOrZero(count: () -> Int): Int =
    try {
      count()
    } catch (_: IllegalStateException) {
      0
    }

  private fun waitForText(text: String) {
    composeRule.waitUntil(TIMEOUT_MS) { textCount(text) > 0 }
  }

  private companion object {
    const val TIMEOUT_MS = 15_000L
    const val KEYBOARD_HIDE_TIMEOUT_MS = 5_000L
    const val SETTLE_MS = 1_000L
    const val PDF_MIME = "application/pdf"
    const val PAGE_INDICATOR_TAG = "reader-page-indicator"
  }
}
