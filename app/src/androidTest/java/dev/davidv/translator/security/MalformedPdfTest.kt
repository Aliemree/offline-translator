package dev.davidv.translator.security

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.MainActivity
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.pdf.PageRenderFailedException
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.ui.messageFor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Feeds the damaged and hostile PDFs of [MalformedPdfCorpus] through the app's real import,
 * platform renderer and native text reader. Nothing may crash the process; a refused file gets a
 * Turkish message; books already in the library stay as they were.
 *
 * Only books this test adds are deleted afterwards, so a device library is left untouched.
 */
@RunWith(AndroidJUnit4::class)
class MalformedPdfTest {
  @get:Rule val composeRule = createEmptyComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app get() = context.applicationContext as TranslatorApplication
  private val repo get() = app.library
  private val salt = UUID.randomUUID().toString()
  private val shareDir = File(context.cacheDir, "okumahane-tmp/malformed-pdf-test")
  private var preexisting: Set<String> = emptySet()
  private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()
  private val scenarios = mutableListOf<ActivityScenario<MainActivity>>()

  @Before
  fun setUp() {
    preexisting = bookIds()
    shareDir.deleteRecursively()
    shareDir.mkdirs()
  }

  @After
  fun tearDown() {
    scenarios.forEach { it.close() }
    SystemClock.sleep(SETTLE_MS)
    monitors.forEach(instrumentation::removeMonitor)
    runBlocking { (bookIds() - preexisting).forEach { repo.delete(it) } }
    shareDir.deleteRecursively()
  }

  @Test
  fun importOrOpenNeverCrashesAndShowsTurkishError() {
    val turkish = localized(Locale("tr"))
    val english = localized(Locale.ENGLISH)
    MalformedPdfCorpus.all(salt).forEach { entry ->
      val result = import(entry)
      when (result) {
        is ImportResult.Imported -> openRenderAndRead(entry.name, result.bookId)
        is ImportResult.AlreadyInLibrary -> error("${entry.name}: salted bytes matched an existing book")
        is ImportResult.Failed -> error("${entry.name}: import failed with ${result.cause}")
        else -> {
          val message = checkNotNull(messageFor(result)) { "${entry.name}: $result has no message" }
          val tr = turkish.getString(message)
          assertTrue("${entry.name}: blank message", tr.isNotBlank())
          assertNotEquals("${entry.name}: message is not translated", english.getString(message), tr)
        }
      }
    }
    // The damage that cannot be repaired must be refused, not imported.
    listOf(MalformedPdfCorpus.TRUNCATED, MalformedPdfCorpus.ZERO_PAGES).forEach { name ->
      val result = import(MalformedPdfCorpus.build(name, "$salt-again"))
      assertEquals(name, ImportResult.Unreadable, result)
    }
  }

  @Test
  fun libraryIntactAfterBadPdf() {
    val good = MalformedPdfCorpus.build(MalformedPdfCorpus.VALID, salt)
    val goodId = (import(good) as ImportResult.Imported).bookId
    // The cover is drawn after the import returns; the snapshot waits for it so the comparison
    // below sees only what the bad imports could have changed.
    val before = awaitCover(goodId)
    val goodSha = sha256(repo.bookFile(before).readBytes())
    val othersBefore = bookIds()

    MalformedPdfCorpus.all(salt).forEach { import(it) }

    val after = runBlocking { repo.book(goodId) }!!
    assertEquals(before, after)
    assertEquals(goodSha, sha256(repo.bookFile(after).readBytes()))
    assertTrue("books that existed stay", bookIds().containsAll(othersBefore))
    val booksDir = repo.bookFile(after).parentFile!!
    assertTrue("no import leftovers", booksDir.listFiles().orEmpty().none { it.name.startsWith("tmp_") })
    assertTrue(runBlocking { repo.open(goodId) } is PdfOpenResult.Opened)
  }

  @Test
  fun activeContentNeverRuns() {
    val externalStarts = monitorExternalViews()
    val entry = MalformedPdfCorpus.build(MalformedPdfCorpus.ACTIVE, salt)
    val result = import(entry)

    if (result is ImportResult.Imported) openRenderAndRead(entry.name, result.bookId)
    SystemClock.sleep(SETTLE_MS)

    assertEquals("no activity was started", 0, externalStarts.sumOf { it.hits })
    val dataDir = File(context.applicationInfo.dataDir)
    val leaked = dataDir.walkTopDown().filter { it.name == MalformedPdfCorpus.EMBEDDED_NAME }.toList()
    assertTrue("embedded file was written: $leaked", leaked.isEmpty())
  }

  @Test
  fun extremeAspectPageOpensInTheReader() {
    // A 3 x 14400 pt page box laid out in the reader, where an unbounded page height overflows the layout.
    viewInReader(MalformedPdfCorpus.EXTREME_ASPECT)
    composeRule.waitForIdle()
    SystemClock.sleep(SETTLE_MS)
    composeRule.onNodeWithTag("page-0").assertExists()
  }

  @Test
  fun externalLinkNeedsConfirmation() {
    viewInReader(MalformedPdfCorpus.LINKED)
    // Monitors start after the reader is open: the typed monitor would also catch the test's own content:// launch.
    val externalStarts = monitorExternalViews()
    // The link annotation covers the whole page, so any tap on the page lands on it.
    composeRule.onNodeWithTag("page-0").performClick()
    composeRule.waitForIdle()
    SystemClock.sleep(SETTLE_MS)
    composeRule.onNodeWithTag("page-0").performClick()
    SystemClock.sleep(SETTLE_MS)

    assertEquals("a link opened without confirmation", 0, externalStarts.sumOf { it.hits })
  }

  /** Opens corpus entry [name] from another app, as Files does, and waits for its first page in the reader. */
  private fun viewInReader(name: String) {
    val file = File(shareDir, "$name-$salt.pdf").apply { writeBytes(MalformedPdfCorpus.build(name, salt).bytes) }
    val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent =
      Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/pdf")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    scenarios += ActivityScenario.launch<MainActivity>(intent)

    val indicator = context.getString(R.string.reader_page_indicator, 1, 1)
    composeRule.waitUntil(TIMEOUT_MS) { count { composeRule.onAllNodesWithText(indicator).fetchSemanticsNodes().size } > 0 }
    composeRule.waitUntil(TIMEOUT_MS) { count { composeRule.onAllNodesWithTag("page-0").fetchSemanticsNodes().size } > 0 }
  }

  private fun import(entry: MalformedPdfCorpus.Entry): ImportResult =
    runBlocking { repo.import({ ByteArrayInputStream(entry.bytes) }, "${entry.name}.pdf", entry.bytes.size.toLong(), "Başlıksız") }

  /** Opens, renders and reads page 0 the way the reader and the pane do; only typed failures are allowed. */
  private fun openRenderAndRead(
    name: String,
    bookId: String,
  ) = runBlocking {
    val opened = repo.open(bookId)
    if (opened is PdfOpenResult.Opened) {
      opened.document.use { document ->
        try {
          val bitmap = document.renderPage(0, RENDER_WIDTH_PX)
          assertTrue("$name: bitmap within cap", bitmap.width <= 4096 && bitmap.height <= 4096)
          bitmap.recycle()
        } catch (e: PageRenderFailedException) {
          // The page shows "could not be drawn"; the book stays open.
        }
      }
    }
    val file = repo.bookFile(repo.book(bookId)!!)
    try {
      app.bookEngine.pageLayouts(file, listOf(0))
    } catch (e: PageExtractionException) {
      // The pane shows the page as unreadable.
    }
    try {
      app.bookEngine.outline(file)
    } catch (e: PageExtractionException) {
      // A book without a readable outline has no table of contents.
    }
  }

  /**
   * Blocking monitors for any view intent with a web, file or content address, with or without a
   * MIME type: a filter that names no type never matches an intent that carries one.
   */
  private fun monitorExternalViews(): List<Instrumentation.ActivityMonitor> =
    listOf("http", "https", "file", "content", "mailto").flatMap { scheme ->
      listOf(
        IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme(scheme) },
        IntentFilter(Intent.ACTION_VIEW).apply {
          addDataScheme(scheme)
          addDataType("*/*")
        },
      ).map { filter -> instrumentation.addMonitor(filter, null, true).also { monitors += it } }
    }

  private fun localized(locale: Locale): Context =
    context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })

  private fun bookIds(): Set<String> = runBlocking { repo.observeBooks().first().map { it.book.id }.toSet() }

  /** The book row once its cover file is recorded; fails the test if no cover comes in [TIMEOUT_MS]. */
  private fun awaitCover(bookId: String): BookEntity {
    val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
    while (true) {
      val book = runBlocking { repo.book(bookId) }!!
      if (book.coverFileName != null) return book
      check(SystemClock.uptimeMillis() < deadline) { "no cover for the valid book in $TIMEOUT_MS ms" }
      SystemClock.sleep(POLL_MS)
    }
  }

  private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun count(block: () -> Int): Int =
    try {
      block()
    } catch (e: IllegalStateException) {
      0
    }

  private companion object {
    const val TIMEOUT_MS = 20_000L
    const val SETTLE_MS = 1_000L
    const val POLL_MS = 100L
    const val RENDER_WIDTH_PX = 1080
  }
}
