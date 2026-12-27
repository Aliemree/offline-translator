package dev.davidv.translator.library.scan.lexicon

import android.content.Context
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
import dev.davidv.translator.ui.screens.formatMegabytes
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.Dispatchers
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
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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

  // The published release file: its download is offered, and the table pins the digest a fresh
  // download of it matched.
  @Test
  fun releaseSizeAndDigestTableAgree() {
    assertTrue(TurkishWordListPack.RELEASED)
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
    assertEquals("5e81fc913df1d8b4f971dc17ae64eb45d8a941dc56909579fb40c2e29ee94321", row["sha256"]!!.jsonPrimitive.content)
    assertTrue(TurkishWordListPack.INSTALL_PATH.endsWith(TurkishWordListPack.URL.substringAfterLast('/')))
  }

  @Test
  fun storeOpensOnceAndForgetsADeletedList() {
    val baseDir = tmp.newFolder("base")
    val size = payload.size.toLong()
    val opened = mutableListOf<FakeList>()
    val store = TurkishWordListStore({ baseDir }, { _ -> FakeList().also { opened += it } }, size)
    assertNull(store.acquire())
    assertFalse(store.installed())
    assertEquals(WordListDisk.ABSENT, store.diskState.value)
    val file = File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }
    file.writeBytes(payload)
    val first = store.acquire()
    assertSame(first, store.withList { it })
    assertEquals(1, opened.size)
    assertEquals(size, store.usableBytes())
    assertEquals(WordListDisk.USABLE, store.diskState.value)
    // A new download is opened again; the old list stays open while its lease lasts.
    file.setLastModified(file.lastModified() + 5_000)
    store.withList { assertSame(opened[1], it) }
    assertEquals(2, opened.size)
    assertEquals(0, opened[0].closes)
    store.done(first)
    assertEquals(1, opened[0].closes)
    assertTrue(store.delete())
    assertEquals(1, opened[1].closes)
    assertNull(store.acquire())
    assertEquals(0L, store.usableBytes())
    assertEquals(WordListDisk.ABSENT, store.diskState.value)
  }

  @Test
  fun releaseClosesTheListOnceNoLeaseHoldsItAndTheNextLookupOpensItAgain() {
    val baseDir = tmp.newFolder("base")
    val opened = mutableListOf<FakeList>()
    val store = TurkishWordListStore({ baseDir }, { _ -> FakeList().also { opened += it } }, payload.size.toLong())
    File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }.writeBytes(payload)
    // Without a lease the native list is closed at once.
    store.withList { assertSame(opened[0], it) }
    store.release()
    assertEquals(1, opened[0].closes)
    // A lookup in progress keeps its list until it hands it back.
    val held = store.acquire()
    assertSame(opened[1], held)
    store.release()
    assertEquals(0, opened[1].closes)
    assertTrue(held!!.contains("any"))
    store.done(held)
    assertEquals(1, opened[1].closes)
    store.withList { assertSame(opened[2], it) }
    assertEquals(3, opened.size)
  }

  @Test
  fun memoryTrimDoesNotWaitForALookupThatIsReadingTheList() {
    val baseDir = tmp.newFolder("base")
    val reading = CountDownLatch(1)
    val finish = CountDownLatch(1)
    val opened = Collections.synchronizedList(mutableListOf<FakeList>())
    val store =
      TurkishWordListStore({ baseDir }, { _ ->
        reading.countDown()
        finish.await(5, TimeUnit.SECONDS)
        FakeList().also { opened += it }
      }, payload.size.toLong())
    File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }.writeBytes(payload)
    val lookup = Executors.newSingleThreadExecutor()
    try {
      val leased = lookup.submit<WordListInterface?> { store.acquire() }
      assertTrue(reading.await(5, TimeUnit.SECONDS))
      // The trim arrives on the main thread while the 16 MB list is being read for the lookup.
      val trim = Executors.newSingleThreadExecutor().submit { store.release() }
      trim.get(1, TimeUnit.SECONDS)
      finish.countDown()
      val list = leased.get(5, TimeUnit.SECONDS)
      // The lookup still gets a working list.
      assertSame(opened.single(), list)
      assertTrue(list!!.contains("any"))
      store.done(list)
    } finally {
      finish.countDown()
      lookup.shutdownNow()
    }
  }

  @Test
  fun storeReportsADamagedListAndGivesNoList() {
    val baseDir = tmp.newFolder("base")
    val file = File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }
    file.writeBytes(payload)
    var opens = 0
    val store =
      TurkishWordListStore({ baseDir }, { _ ->
        opens++
        throw IllegalArgumentException("not a word list")
      }, payload.size.toLong())
    assertEquals(WordListDisk.DAMAGED, store.refresh())
    assertFalse(store.installed())
    assertNull(store.acquire())
    // A list that does not open never marks a page as read with the list.
    assertEquals(0L, store.usableBytes())
    assertEquals(WordListDisk.DAMAGED, store.diskState.value)
    // The damaged file is read once; later checks use the verdict until the file changes.
    store.withList { assertNull(it) }
    assertEquals(WordListDisk.DAMAGED, store.refresh())
    assertEquals(1, opens)
    file.setLastModified(file.lastModified() + 5_000)
    assertNull(store.acquire())
    assertEquals(2, opens)
  }

  @Test
  fun refreshLeavesNoListOpenAndReadsAFileOnce() {
    val baseDir = tmp.newFolder("base")
    val opened = mutableListOf<FakeList>()
    val store = TurkishWordListStore({ baseDir }, { _ -> FakeList().also { opened += it } }, payload.size.toLong())
    assertEquals(WordListDisk.ABSENT, store.refresh())
    val file = File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }
    file.writeBytes(payload)
    // The start-up check only looks at the file.
    assertEquals(WordListDisk.USABLE, store.refresh(verify = false))
    assertEquals(0, opened.size)
    // A verifying check opens the file and closes it at once; the verdict is kept for this file.
    assertEquals(WordListDisk.USABLE, store.refresh())
    assertEquals(1, opened.size)
    assertEquals(1, opened[0].closes)
    assertEquals(WordListDisk.USABLE, store.refresh())
    assertEquals(1, opened.size)
    // The first lookup opens the list for use and keeps it; refresh then reads nothing.
    store.withList { assertSame(opened[1], it) }
    assertEquals(WordListDisk.USABLE, store.refresh())
    assertEquals(2, opened.size)
    assertEquals(0, opened[1].closes)
  }

  @Test
  fun startUpCheckOpensNoListFile() {
    val baseDir = tmp.newFolder("base")
    var opens = 0
    val store =
      TurkishWordListStore({ baseDir }, { _ ->
        opens++
        FakeList()
      }, payload.size.toLong())
    File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }.writeBytes(payload)
    // Every cold start runs this check; it reads the file's size and date, never the 16 MB list.
    assertEquals(WordListDisk.USABLE, store.checkAtStartUp())
    assertEquals(WordListDisk.USABLE, store.diskState.value)
    assertEquals(0, opens)
  }

  @Test
  fun suggestionLookupsRunOnTheIoPoolAndOpenTheListOnceWithNoLeaseLeft() {
    val baseDir = tmp.newFolder("base")
    val opened = mutableListOf<FakeList>()
    val store = TurkishWordListStore({ baseDir }, { _ -> FakeList().also { opened += it } }, payload.size.toLong())
    val engine =
      SuggestionEngine.withWordList(
        CorrectionMemory(InMemoryCorrections()) { 0L },
        UserLexicon(InMemoryUserWords()) { 0L },
        store,
      )
    // The first lookup reads the list file, which is blocking I/O and does not belong on Default.
    assertSame(Dispatchers.IO, engine.lookupDispatcher)
    // No list installed: only the recognized text, and nothing is opened.
    assertEquals(listOf("cars"), runBlocking { engine.suggest("cars") }.map { it.text })
    assertEquals(0, opened.size)
    File(baseDir, TurkishWordListPack.INSTALL_PATH).apply { parentFile!!.mkdirs() }.writeBytes(payload)
    val listed = runBlocking { engine.suggest("cars") }.filter { it.source == SuggestionSource.WORD_LIST }
    assertTrue(listed.isNotEmpty())
    runBlocking { engine.suggest("sis") }
    assertEquals(1, opened.size)
    // Every lease was handed back, so dropping the list closes it at once.
    store.release()
    assertEquals(1, opened[0].closes)
  }

  @Test
  fun damagedRowOffersDeleteAndAConfirmedFreshDownload() {
    val size = formatMegabytes(TurkishWordListPack.SIZE_BYTES)
    var canDownload by mutableStateOf(true)
    var downloads = 0
    var deletes = 0
    compose.setContent {
      TranslatorTheme {
        WordListSection(
          installed = false,
          damaged = true,
          canDownload = canDownload,
          sizeBytes = TurkishWordListPack.SIZE_BYTES,
          status = null,
          onDownload = { downloads++ },
          onCancel = {},
          onDelete = { deletes++ },
        )
      }
    }
    compose.onNodeWithText(context.getString(R.string.wordlist_damaged)).assertIsDisplayed()
    // Try again asks first, with the size and the mobile data notice.
    compose.onNodeWithText(context.getString(R.string.wordlist_retry)).performClick()
    assertEquals(0, downloads)
    compose.onNodeWithText(context.getString(R.string.home_download_confirm_body, size)).assertIsDisplayed()
    compose.onNodeWithTag("wordlist-download-confirm").performClick()
    assertEquals(1, downloads)
    // Delete is offered next to Try again, so a download that keeps failing is no dead end.
    compose.onNodeWithTag("wordlist-delete").performClick()
    compose.onNodeWithTag("wordlist-delete-confirm").performClick()
    assertEquals(1, deletes)
    // Without a download on offer the row names no download size.
    canDownload = false
    compose.onNodeWithText(context.getString(R.string.wordlist_size, size)).assertDoesNotExist()
    compose.onNodeWithTag("wordlist-download").assertDoesNotExist()
    compose.onNodeWithTag("wordlist-delete").performClick()
    compose.onNodeWithTag("wordlist-delete-confirm").performClick()
    assertEquals(2, deletes)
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
    // The same rounded binary megabytes as the other pack screens: 16 050 330 B is "15 MB".
    val size = formatMegabytes(TurkishWordListPack.SIZE_BYTES)
    assertEquals("15 MB", size)
    compose.onNodeWithText(context.getString(R.string.wordlist_title)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_size, size)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_attribution)).assertIsDisplayed()
    compose.onNodeWithTag("wordlist-download").performClick()
    // Download asks first, with the size and the mobile data notice.
    assertEquals(0, downloads)
    compose.onNodeWithText(context.getString(R.string.home_download_confirm_body, size)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
    assertEquals(0, downloads)
    compose.onNodeWithTag("wordlist-download").performClick()
    compose.onNodeWithTag("wordlist-download-confirm").performClick()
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
    // Delete asks first; Cancel keeps the list.
    assertEquals(0, deletes)
    compose.onNodeWithText(context.getString(R.string.wordlist_delete_confirm_title)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
    assertEquals(0, deletes)
    compose.onNodeWithTag("wordlist-delete").performClick()
    compose.onNodeWithTag("wordlist-delete-confirm").performClick()
    assertEquals(1, deletes)
    state = false to DownloadStatus.Failed("raw reason", secureConnection = true)
    compose.onNodeWithText(context.getString(R.string.scan_pack_failed_secure)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.wordlist_retry)).assertIsDisplayed()
    state = false to DownloadStatus.Running(done = TurkishWordListPack.SIZE_BYTES / 2, total = TurkishWordListPack.SIZE_BYTES)
    compose.onNodeWithTag("wordlist-cancel").assertIsDisplayed()
  }

  private class FakeList :
    WordListInterface,
    AutoCloseable {
    var closes = 0

    override fun close() {
      closes++
    }

    override fun contains(word: String): Boolean = closes == 0

    override fun isEmpty(): Boolean = true

    override fun len(): ULong = 0u

    override fun presentToggles(
      word: String,
      max: UInt,
    ): List<String> = emptyList()
  }
}
