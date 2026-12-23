package dev.davidv.translator.library.pdf

import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentKeeperTest {
  private class CountingHandle : PdfDocumentHandle {
    var closes = 0
    override val pageCount = 1
    override val pageSizes = listOf(PdfPageSize(595f, 842f))

    override suspend fun renderPage(
      pageIndex: Int,
      widthPx: Int,
    ): Bitmap = throw UnsupportedOperationException("not rendered in this test")

    override suspend fun renderRegion(
      pageIndex: Int,
      region: PageRegion,
      outWidthPx: Int,
      outHeightPx: Int,
    ): Bitmap = throw UnsupportedOperationException("not rendered in this test")

    override fun close() {
      closes++
    }
  }

  private val handles = mutableListOf<CountingHandle>()
  private val slowOpen = CompletableDeferred<Unit>()
  private val documents =
    SharedDocuments { bookId ->
      if (bookId == "slow") slowOpen.await()
      if (bookId == "missing") PdfOpenResult.Unreadable else PdfOpenResult.Opened(CountingHandle().also { handles += it })
    }

  @Test
  fun consecutiveUsesShareOneOpen() =
    runTest {
      val keeper = DocumentKeeper(documents, backgroundScope, idleMillis = 1_000)
      repeat(3) { keeper.use("book") { it.pageCount } }
      assertEquals(1, handles.size)
      assertEquals(1, documents.openCount())
    }

  @Test
  fun closedAfterIdleDelay() =
    runTest {
      val keeper = DocumentKeeper(documents, backgroundScope, idleMillis = 1_000)
      keeper.use("book") { it.pageCount }
      advanceTimeBy(999)
      runCurrent()
      assertEquals(0, handles.single().closes)
      advanceTimeBy(2)
      runCurrent()
      assertEquals(1, handles.single().closes)
      assertEquals(0, documents.openCount())

      keeper.use("book") { it.pageCount }
      assertEquals(2, handles.size)
    }

  @Test
  fun newUseCancelsPendingClose() =
    runTest {
      val keeper = DocumentKeeper(documents, backgroundScope, idleMillis = 1_000)
      keeper.use("book") { it.pageCount }
      advanceTimeBy(900)
      keeper.use("book") { it.pageCount }
      advanceTimeBy(900)
      runCurrent()
      assertEquals(0, handles.single().closes)
      advanceTimeBy(200)
      runCurrent()
      assertEquals(1, handles.single().closes)
    }

  @Test
  fun notClosedWhileInUse() =
    runTest {
      val keeper = DocumentKeeper(documents, backgroundScope, idleMillis = 1_000)
      val gate = CompletableDeferred<Unit>()
      launch { keeper.use("book") { gate.await() } }
      runCurrent()
      keeper.use("book") { it.pageCount }
      advanceTimeBy(5_000)
      runCurrent()
      assertEquals(0, handles.single().closes)
      gate.complete(Unit)
      advanceTimeBy(1_001)
      runCurrent()
      assertEquals(1, handles.single().closes)
    }

  @Test
  fun evictReleasesAtOnce() =
    runTest {
      val keeper = DocumentKeeper(documents, backgroundScope, idleMillis = 1_000)
      keeper.use("book") { it.pageCount }
      keeper.evict("book")
      assertEquals(1, handles.single().closes)
      assertEquals(0, documents.openCount())
    }

  @Test
  fun unopenableBookThrows() =
    runTest {
      val keeper = DocumentKeeper(documents, backgroundScope, idleMillis = 1_000)
      try {
        keeper.use("missing") { it.pageCount }
        fail("expected DocumentUnavailableException")
      } catch (expected: DocumentUnavailableException) {
        // The book has no document to keep.
      }
      keeper.use("book") { it.pageCount }
    }

  @Test
  fun slowOpenOfOneBookDoesNotDelayAnother() =
    runTest {
      val keeper = DocumentKeeper(documents, backgroundScope, idleMillis = 1_000)
      val slow = launch { keeper.use("slow") { it.pageCount } }
      runCurrent()
      var fastDone = false
      launch {
        keeper.use("fast") { it.pageCount }
        fastDone = true
      }
      runCurrent()
      assertTrue(fastDone)
      slowOpen.complete(Unit)
      slow.join()
      assertEquals(2, documents.openCount())
    }
}
