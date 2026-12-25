package dev.davidv.translator.library.scan

import android.content.Context
import android.text.format.Formatter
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
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.PackDigests
import dev.davidv.translator.PackDownloader
import dev.davidv.translator.R
import dev.davidv.translator.library.scan.lexicon.TurkishWordListPack
import dev.davidv.translator.library.scan.lexicon.TurkishWordListStore
import dev.davidv.translator.library.scan.lexicon.WordListSection
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

  @After
  fun cleanUp() {
    root.deleteRecursively()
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

    val shownSize = Formatter.formatShortFileSize(context, TurkishWordListPack.SIZE_BYTES)
    compose.onNodeWithText(context.getString(R.string.wordlist_size, shownSize)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_attribution)).assertIsDisplayed()
    assertNull(store.get())

    compose.onNodeWithTag("wordlist-download").performClick()
    compose.waitUntil(10_000) { compose.onAllNodesWithTag("wordlist-delete").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText(context.getString(R.string.wordlist_installed, shownSize)).assertIsDisplayed()

    val list = store.get()!!
    assertEquals(6uL, list.len())
    assertTrue(list.contains("ÇARŞIYA"))
    assertTrue(list.contains("İstanbul'a".substringBefore('\'')))
    assertFalse(list.contains("ıstanbul"))
    assertEquals(listOf("çarşıya"), list.presentToggles("carsiya", 4u))

    compose.onNodeWithTag("wordlist-delete").performClick()
    compose.onNodeWithTag("wordlist-download").assertIsDisplayed()
    assertNull(store.get())
    assertFalse(File(baseDir, TurkishWordListPack.INSTALL_PATH).exists())
  }
}
