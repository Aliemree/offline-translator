package dev.davidv.translator.library.scan.lexicon

import android.content.Context
import android.text.format.Formatter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.PackDigestMismatchException
import dev.davidv.translator.PackDigests
import dev.davidv.translator.PackDownloader
import dev.davidv.translator.R
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.WordListInterface
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TurkishWordListPackTest {
  @get:Rule
  val tmp = TemporaryFolder()

  @get:Rule
  val compose = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val payload = ByteArray(200_000) { (it * 7 % 253).toByte() }

  private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun source(bytes: ByteArray): String = tmp.newFile().apply { writeBytes(bytes) }.toURI().toString()

  private fun table(
    url: String,
    size: Long,
    sha: String,
  ) = PackDigests.parse("""{"version":1,"files":[{"url":"$url","sizeBytes":$size,"sha256":"$sha"}]}""")

  @Test
  fun downloadVerifiesDigestThenInstalls() {
    val url = source(payload)
    val size = payload.size.toLong()
    val baseDir = tmp.newFolder("base")
    var progress = 0L
    runBlocking {
      TurkishWordListPack.download(PackDownloader(table(url, size, sha256(payload))), baseDir, { progress += it }, url, size)
    }
    val installed = TurkishWordListPack.installed(baseDir, size)
    assertEquals(File(baseDir, TurkishWordListPack.INSTALL_PATH), installed)
    assertArrayEquals(payload, installed!!.readBytes())
    assertEquals(size, progress)
  }

  @Test
  fun downloadWithAnotherDigestInstallsNothing() {
    val url = source(payload)
    val size = payload.size.toLong()
    val baseDir = tmp.newFolder("base")
    try {
      runBlocking { TurkishWordListPack.download(PackDownloader(table(url, size, "0".repeat(64))), baseDir, {}, url, size) }
      fail("a digest mismatch must fail the download")
    } catch (expected: PackDigestMismatchException) {
    }
    assertNull(TurkishWordListPack.installed(baseDir, size))
    assertEquals(emptyList<String>(), File(baseDir, TurkishWordListPack.INSTALL_PATH).parentFile!!.list()!!.toList())
  }

  @Test
  fun deleteRemovesFile() {
    val baseDir = tmp.newFolder("base")
    val file = File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }
    file.writeBytes(payload)
    assertTrue(TurkishWordListPack.delete(baseDir))
    assertFalse(file.exists())
    assertTrue(TurkishWordListPack.delete(baseDir))
  }

  @Test
  fun releaseSizeAndDigestTableAgree() {
    val text =
      listOf("src/main/assets/pack_digests.json", "app/src/main/assets/pack_digests.json")
        .map(::File)
        .first(File::isFile)
        .readText()
    val row =
      Json
        .parseToJsonElement(text)
        .jsonObject["files"]!!
        .jsonArray
        .map { it.jsonObject }
        .single { it["url"]!!.jsonPrimitive.content == TurkishWordListPack.URL }
    assertEquals(TurkishWordListPack.SIZE_BYTES, row["sizeBytes"]!!.jsonPrimitive.long)
    assertEquals(64, row["sha256"]!!.jsonPrimitive.content.length)
    assertTrue(TurkishWordListPack.INSTALL_PATH.endsWith(TurkishWordListPack.URL.substringAfterLast('/')))
  }

  @Test
  fun storeOpensOnceAndForgetsADeletedList() {
    val baseDir = tmp.newFolder("base")
    val size = payload.size.toLong()
    var opens = 0
    val store =
      TurkishWordListStore({ baseDir }, { _ ->
        opens++
        FakeList()
      }, size)
    assertNull(store.get())
    assertFalse(store.installed())
    val file = File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }
    file.writeBytes(payload)
    val first = store.get()
    assertSame(first, store.get())
    assertEquals(1, opens)
    assertEquals(size, store.installedBytes())
    file.setLastModified(file.lastModified() + 5_000)
    store.get()
    assertEquals(2, opens)
    assertTrue(store.delete())
    assertNull(store.get())
    assertEquals(0L, store.installedBytes())
  }

  @Test
  fun storeGivesNullForAListThatDoesNotOpen() {
    val baseDir = tmp.newFolder("base")
    File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }.writeBytes(payload)
    val store = TurkishWordListStore({ baseDir }, { _ -> throw IllegalArgumentException("not a word list") }, payload.size.toLong())
    assertNull(store.get())
  }

  @Test
  fun sizeShownBeforeDownload() {
    var downloads = 0
    compose.setContent {
      TranslatorTheme {
        WordListSection(
          installed = false,
          sizeBytes = TurkishWordListPack.SIZE_BYTES,
          status = null,
          onDownload = { downloads++ },
          onCancel = {},
          onDelete = {},
        )
      }
    }
    val size = Formatter.formatShortFileSize(context, TurkishWordListPack.SIZE_BYTES)
    compose.onNodeWithText(context.getString(R.string.wordlist_title)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_size, size)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_attribution)).assertIsDisplayed()
    compose.onNodeWithTag("wordlist-download").performClick()
    assertEquals(1, downloads)
  }

  @Test
  fun installedRowOffersDeleteAndSecureFailureNamesTheClock() {
    var state by mutableStateOf<Pair<Boolean, DownloadStatus?>>(true to null)
    var deletes = 0
    compose.setContent {
      TranslatorTheme {
        WordListSection(
          installed = state.first,
          sizeBytes = TurkishWordListPack.SIZE_BYTES,
          status = state.second,
          onDownload = {},
          onCancel = {},
          onDelete = { deletes++ },
        )
      }
    }
    compose.onNodeWithTag("wordlist-delete").performClick()
    assertEquals(1, deletes)
    state = false to DownloadStatus.Failed("raw reason", secureConnection = true)
    compose.onNodeWithText(context.getString(R.string.scan_pack_failed_secure)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_retry)).assertIsDisplayed()
    state = false to DownloadStatus.Running(done = TurkishWordListPack.SIZE_BYTES / 2, total = TurkishWordListPack.SIZE_BYTES)
    compose.onNodeWithTag("wordlist-cancel").assertIsDisplayed()
  }

  private class FakeList : WordListInterface {
    override fun contains(word: String): Boolean = false

    override fun isEmpty(): Boolean = true

    override fun len(): ULong = 0u

    override fun presentToggles(
      word: String,
      max: UInt,
    ): List<String> = emptyList()
  }
}
