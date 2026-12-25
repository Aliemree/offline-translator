package dev.davidv.translator.library

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.text.HangingEngine
import dev.davidv.translator.library.text.TimeLimitedBookEngine
import dev.davidv.translator.library.text.watchedOutline
import dev.davidv.translator.library.text.watchedPageLayouts
import dev.davidv.translator.library.ui.LibraryViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A new [OpenGuard] over the same preferences stands for the next process: a flag written by
 * [OpenGuard.markOpening] and never cleared is what a crash while opening leaves behind.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OpenGuardTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var prefs: SharedPreferences
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    context = ApplicationProvider.getApplicationContext()
    prefs = context.getSharedPreferences("open-guard-test", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
    db = OkumaHaneDatabase.inMemory(context)
  }

  @After
  fun tearDown() {
    db.close()
    Dispatchers.resetMain()
  }

  @Test
  fun flagClearedOnFirstRender() {
    val guard = OpenGuard(prefs)
    guard.markOpening("book-1")
    guard.markRendered("book-1")

    val next = OpenGuard(prefs)
    assertNull(next.crashedLastTime())
    assertTrue(next.mayAutoOpen("book-1"))
  }

  @Test
  fun flagLeftAfterLeavingWithoutRenderIsCleared() {
    val guard = OpenGuard(prefs)
    guard.markOpening("book-1")
    guard.markClosed("book-1")

    assertNull(OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun renderOfAnotherBookKeepsTheFlag() {
    val guard = OpenGuard(prefs)
    guard.markOpening("book-2")
    guard.markRendered("book-1")

    assertEquals("book-2", OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun flagLeftOverBlocksAutoOpenAndShowsMessage() {
    OpenGuard(prefs).markOpening("book-1")
    runBlocking { db.bookDao().insert(BookEntity("book-1", "Bozuk Kitap", "book-1.pdf", "sha-1", 1, 3, 0L, null, null)) }

    val guard = OpenGuard(prefs)
    assertEquals("book-1", guard.crashedLastTime())
    assertFalse(guard.mayAutoOpen("book-1"))
    assertTrue(guard.mayAutoOpen("book-2"))

    val repo = LibraryRepository(folder.newFolder("books"), db, PdfOpener { PdfOpenResult.Unreadable })
    val viewModel = LibraryViewModel(repo, "Untitled", openGuard = guard)
    val notice = runBlocking { withTimeout(5_000) { viewModel.crashLoop.first { it != null } } }!!
    assertEquals("book-1", notice.bookId)
    assertEquals("Bozuk Kitap", notice.title)
    assertEquals(R.string.crash_loop_book, notice.messageRes)

    viewModel.dismissCrashLoop()
    assertNull(viewModel.crashLoop.value)
    assertNull(guard.crashedLastTime())
    assertTrue(guard.mayAutoOpen("book-1"))
  }

  @Test
  fun removeFromLibraryDeletesTheCrashingBook() {
    OpenGuard(prefs).markOpening("book-1")
    runBlocking { db.bookDao().insert(BookEntity("book-1", "Bozuk Kitap", "book-1.pdf", "sha-1", 1, 3, 0L, null, null)) }
    val guard = OpenGuard(prefs)
    val repo = LibraryRepository(folder.newFolder("books"), db, PdfOpener { PdfOpenResult.Unreadable })
    val viewModel = LibraryViewModel(repo, "Untitled", openGuard = guard)
    runBlocking { withTimeout(5_000) { viewModel.crashLoop.first { it != null } } }

    viewModel.removeCrashLoopBook()

    runBlocking { withTimeout(5_000) { repo.observeBooks().first { it.isEmpty() } } }
    assertNull(viewModel.crashLoop.value)
    assertNull(OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun leftOverFlagOfDeletedBookShowsNothing() {
    OpenGuard(prefs).markOpening("gone")
    val repo = LibraryRepository(folder.newFolder("books"), db, PdfOpener { PdfOpenResult.Unreadable })
    val viewModel = LibraryViewModel(repo, "Untitled", openGuard = OpenGuard(prefs))

    runBlocking { kotlinx.coroutines.delay(200) }
    assertNull(viewModel.crashLoop.value)
  }

  @Test
  fun aCrashDuringTextExtractionAfterTheFirstDrawnPageIsReported() {
    val guard = OpenGuard(prefs)
    guard.markOpening("book-1")
    guard.markRendered("book-1")

    // The process ends inside the native call: the next process starts from what is stored now.
    var next: OpenGuard? = null
    guard.duringNativeWork("book-1") { next = OpenGuard(prefs) }

    assertEquals("book-1", next!!.crashedLastTime())
    assertFalse(next!!.mayAutoOpen("book-1"))
    assertNull(OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun aFailedNativeCallStillClearsItsFlag() {
    val guard = OpenGuard(prefs)
    runCatching { guard.duringNativeWork<Unit>("book-1") { throw IllegalStateException("unreadable page") } }

    assertNull(OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun theFlagStaysWhileAnotherCallOfTheBookRuns() {
    val guard = OpenGuard(prefs)
    var midway: String? = null
    guard.duringNativeWork("book-1") {
      guard.duringNativeWork("book-1") { }
      midway = OpenGuard(prefs).crashedLastTime()
    }

    assertEquals("book-1", midway)
    assertNull(OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun aCompletedNativeCallOfTheCrashedBookClearsTheNotice() {
    // What a native crash inside text extraction of book-1 leaves behind.
    prefs.edit().putStringSet("native_work_books", setOf("book-1")).commit()
    val guard = OpenGuard(prefs)
    assertEquals("book-1", guard.crashedLastTime())
    guard.markRendered("book-1")
    assertEquals("a drawn page does not prove the text reads", "book-1", guard.crashedLastTime())

    guard.duringNativeWork("book-1") { }

    assertNull(guard.crashedLastTime())
    assertNull(OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun dismissRemovesALeftOverNativeWorkFlag() {
    prefs.edit().putStringSet("native_work_books", setOf("book-1")).commit()
    val guard = OpenGuard(prefs)
    guard.dismiss()

    assertNull(guard.crashedLastTime())
    assertNull(OpenGuard(prefs).crashedLastTime())
  }

  @Test
  fun aCrashAfterTheCallerTimedOutIsStillReported() {
    val release = CountDownLatch(1)
    val engine = TimeLimitedBookEngine(HangingEngine(release), extractTimeoutMs = 50, ocrTimeoutMs = 50)
    val guard = OpenGuard(prefs)
    try {
      runCatching { engine.watchedPageLayouts(File("a.pdf"), listOf(0), guard.nativeCall("book-1")) }
      // The caller has given up; the process dies while MuPDF still runs on the worker.
      assertEquals("book-1", OpenGuard(prefs, LastExit.CRASH).crashedLastTime())
    } finally {
      release.countDown()
    }
  }

  @Test
  fun aCrashAfterTheReaderLeftIsStillReported() {
    val release = CountDownLatch(1)
    val engine = TimeLimitedBookEngine(HangingEngine(release), extractTimeoutMs = 20_000, ocrTimeoutMs = 20_000)
    val guard = OpenGuard(prefs)
    val caller = Thread { runCatching { engine.watchedOutline(File("a.pdf"), guard.nativeCall("book-1")) } }
    try {
      caller.start()
      awaitStored("book-1")
      caller.interrupt()
      caller.join(2_000)
      assertFalse(caller.isAlive)
      assertEquals("book-1", OpenGuard(prefs, LastExit.CRASH).crashedLastTime())
    } finally {
      release.countDown()
    }
  }

  @Test
  fun theFlagGoesOnceTheOverdueNativeCallReturns() {
    val release = CountDownLatch(1)
    val engine = TimeLimitedBookEngine(HangingEngine(release), extractTimeoutMs = 50, ocrTimeoutMs = 50)
    val guard = OpenGuard(prefs)
    runCatching { engine.watchedPageLayouts(File("a.pdf"), listOf(0), guard.nativeCall("book-1")) }
    release.countDown()
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (OpenGuard(prefs, LastExit.CRASH).crashedLastTime() != null && System.nanoTime() < deadline) Thread.sleep(10)
    assertNull(OpenGuard(prefs, LastExit.CRASH).crashedLastTime())
  }

  @Test
  fun aKillThatIsNotACrashIsNotReported() {
    // Native work and an opening were in flight when the system ended the process
    // (low memory in the background, force-stop, app update).
    prefs.edit().putStringSet("native_work_books", setOf("book-1")).putString("opening_book", "book-2").commit()

    assertNull(OpenGuard(prefs, LastExit.NOT_A_CRASH).crashedLastTime())
    assertNull("the stale flags are gone", OpenGuard(prefs, LastExit.CRASH).crashedLastTime())
  }

  @Test
  fun aNativeCrashInsideTextWorkIsReported() {
    prefs.edit().putStringSet("native_work_books", setOf("book-1")).commit()

    assertEquals("book-1", OpenGuard(prefs, LastExit.CRASH).crashedLastTime())
  }

  @Test
  fun anUnknownExitIsReportedAsACrash() {
    prefs.edit().putStringSet("native_work_books", setOf("book-1")).commit()

    assertEquals("book-1", OpenGuard(prefs, LastExit.UNKNOWN).crashedLastTime())
  }

  private fun awaitStored(bookId: String) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (prefs.getStringSet("native_work_books", null)?.contains(bookId) != true) {
      assertTrue("native call never started", System.nanoTime() < deadline)
      Thread.sleep(10)
    }
  }
}
