package dev.davidv.translator.library.scan

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.AppSettings
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.DownloadManager
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.PackDigests
import dev.davidv.translator.PackDownloader
import dev.davidv.translator.R
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.adblock.AdblockManager
import dev.davidv.translator.library.scan.lexicon.TurkishWordListPack
import dev.davidv.translator.library.scan.lexicon.TurkishWordListPackSection
import dev.davidv.translator.library.scan.lexicon.TurkishWordListStore
import dev.davidv.translator.library.scan.lexicon.WordListSection
import dev.davidv.translator.ui.screens.formatMegabytes
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.WordList
import java.io.File
import java.security.MessageDigest

/**
 * The word list row of the language manager against a real download and the native word list:
 * the size shows before anything is fetched, the digest-checked file opens as a word list that
 * folds Turkish case, and Delete removes it again. The source is a local file, so no network is used.
 */
@RunWith(AndroidJUnit4::class)
class WordListPackTest {
  @get:Rule
  val compose = createComposeRule()

  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private val root = File(context.cacheDir, "wordlist-pack-test")

  private var installedList: File? = null

  @After
  fun cleanUp() {
    root.deleteRecursively()
    installedList?.delete()
  }

  @Test
  fun sectionShowsSizeDownloadsAndDeletes() {
    root.mkdirs()
    val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("library/tr_words_tiny.fst").use { it.readBytes() }
    val source = File(root, "release.fst").apply { writeBytes(bytes) }
    val url = source.toURI().toString()
    val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val size = bytes.size.toLong()
    val downloader = PackDownloader(PackDigests.parse("""{"version":1,"files":[{"url":"$url","sizeBytes":$size,"sha256":"$sha"}]}"""))
    val baseDir = File(root, "base")
    val store = TurkishWordListStore({ baseDir }, { path -> WordList.open(path) }, size)

    var installed by mutableStateOf(store.installed())
    var status by mutableStateOf<DownloadStatus?>(null)
    compose.setContent {
      val scope = rememberCoroutineScope()
      TranslatorTheme {
        WordListSection(
          installed = installed,
          sizeBytes = TurkishWordListPack.SIZE_BYTES,
          status = status,
          onDownload = {
            status = DownloadStatus.Queued
            scope.launch {
              TurkishWordListPack.download(downloader, baseDir, {}, url, size)
              status = null
              installed = store.installed()
            }
          },
          onCancel = {},
          onDelete = {
            store.delete()
            installed = store.installed()
          },
        )
      }
    }

    val shownSize = formatMegabytes(TurkishWordListPack.SIZE_BYTES)
    compose.onNodeWithText(context.getString(R.string.wordlist_size, shownSize)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_attribution)).assertIsDisplayed()
    assertEquals(0L, store.usableBytes())

    compose.onNodeWithTag("wordlist-download").performClick()
    compose.onNodeWithTag("wordlist-download-confirm").performClick()
    compose.waitUntil(10_000) { compose.onAllNodesWithTag("wordlist-delete").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText(context.getString(R.string.wordlist_installed, shownSize)).assertIsDisplayed()

    store.withList { list ->
      assertEquals(6uL, list!!.len())
      assertTrue(list.contains("ÇARŞIYA"))
      assertTrue(list.contains("İSTANBUL,"))
      assertFalse(list.contains("ıstanbul"))
      assertEquals(listOf("çarşıya"), list.presentToggles("carsiya", 4u))
    }

    compose.onNodeWithTag("wordlist-delete").performClick()
    compose.onNodeWithTag("wordlist-delete-confirm").performClick()
    compose.onNodeWithTag("wordlist-download").assertIsDisplayed()
    assertEquals(0L, store.usableBytes())
    assertFalse(File(baseDir, TurkishWordListPack.INSTALL_PATH).exists())
  }

  /**
   * The language manager's own row: [TurkishWordListPackSection] with a real [DownloadManager] whose
   * word list source is a local copy. A failed attempt shows Try again; the retry goes through
   * enqueue, progress and install, the row turns to Delete, and Delete leaves no earlier failure.
   */
  @Test
  fun appRowInstallsThroughTheDownloadManagerAndDeletes() {
    root.mkdirs()
    val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("library/tr_words_tiny.fst").use { it.readBytes() }
    val source = File(root, "release.fst")
    val url = source.toURI().toString()
    val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val size = bytes.size.toLong()
    val digests = PackDigests.parse("""{"version":1,"files":[{"url":"$url","sizeBytes":$size,"sha256":"$sha"}]}""")
    val settings = SettingsManager(context)
    val paths = FilePathManager(context, MutableStateFlow(AppSettings()))
    val catalog = CatalogRepository.open(context, paths)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val manager = DownloadManager(context, scope, catalog, paths, settings, AdblockManager(paths), url, size) { digests }
    val baseDir = File(catalog.catalog.value.baseDir)
    installedList = File(baseDir, TurkishWordListPack.INSTALL_PATH)
    // A list the device already holds belongs to the user; the test does not touch it.
    assumeFalse(installedList!!.exists())
    val store = TurkishWordListStore({ baseDir }, { path -> WordList.open(path) }, size)

    compose.setContent {
      TranslatorTheme {
        TurkishWordListPackSection(downloadManager = manager, store = store, released = true, sizeBytes = size)
      }
    }
    try {
      // The source is missing: the download fails and offers a retry.
      compose.waitUntil(10_000) { compose.onAllNodesWithTag("wordlist-download").fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithTag("wordlist-download").performClick()
      compose.onNodeWithTag("wordlist-download-confirm").performClick()
      compose.waitUntil(10_000) { compose.onAllNodesWithTag("wordlist-error").fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithText(context.getString(R.string.wordlist_retry)).assertIsDisplayed()

      source.writeBytes(bytes)
      compose.onNodeWithTag("wordlist-download").performClick()
      compose.waitUntil(10_000) { compose.onAllNodesWithTag("wordlist-delete").fetchSemanticsNodes().isNotEmpty() }
      assertTrue(store.withList { it!!.contains("ÇARŞIYA") })

      compose.onNodeWithTag("wordlist-delete").performClick()
      compose.onNodeWithTag("wordlist-delete-confirm").performClick()
      compose.waitUntil(10_000) { compose.onAllNodesWithTag("wordlist-download").fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithText(context.getString(R.string.a11y_download)).assertIsDisplayed()
      assertTrue(compose.onAllNodesWithTag("wordlist-error").fetchSemanticsNodes().isEmpty())
      assertFalse(installedList!!.exists())
      assertEquals(0L, store.usableBytes())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun appRowIsHiddenUntilTheReleaseIsPublished() {
    val paths = FilePathManager(context, MutableStateFlow(AppSettings()))
    val catalog = CatalogRepository.open(context, paths)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val manager = DownloadManager(context, scope, catalog, paths, SettingsManager(context), AdblockManager(paths))
    val emptyDir = File(root, "none")
    val store = TurkishWordListStore({ emptyDir }, { path -> WordList.open(path) })
    compose.setContent {
      TranslatorTheme {
        TurkishWordListPackSection(downloadManager = manager, store = store, released = false)
      }
    }
    compose.waitForIdle()
    assertTrue(compose.onAllNodesWithTag("wordlist-section").fetchSemanticsNodes().isEmpty())
    scope.cancel()
  }
}
