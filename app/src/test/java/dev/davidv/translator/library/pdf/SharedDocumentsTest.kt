package dev.davidv.translator.library.pdf

import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Modifier

class SharedDocumentsTest {
  private class CountingHandle : PdfDocumentHandle {
    var closes = 0
    override val pageCount = 3
    override val pageSizes = List(3) { PdfPageSize(595f, 842f) }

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
  private var gate: CompletableDeferred<Unit>? = null
  private val documents =
    SharedDocuments { bookId ->
      gate?.await()
      if (bookId == "missing") {
        PdfOpenResult.Unreadable
      } else {
        PdfOpenResult.Opened(CountingHandle().also { handles += it })
      }
    }

  private fun acquire(bookId: String = "book"): PdfDocumentHandle =
    runBlocking { (documents.acquire(bookId) as PdfOpenResult.Opened).document }

  @Test
  fun forgetAfterReplaceKeepsADocumentOpenedSince() {
    val old = acquire()
    val replacedAt = System.nanoTime()
    // The reader reopens first: it forgets its own document and opens the new file.
    documents.forget("book", old)
    val reopened = acquire()
    assertEquals(2, handles.size)
    // The replace listener runs afterwards; the document opened after the replace stays shared.
    documents.forget("book", replacedAt)
    val background = acquire()
    assertEquals(2, handles.size)
    background.close()
    reopened.close()
    old.close()
    assertEquals(listOf(1, 1), handles.map { it.closes })
  }

  @Test
  fun forgetDropsOnlyADocumentOpenedBeforeTheReplace() {
    val before = acquire()
    documents.forget("book", System.nanoTime())
    val after = acquire()
    assertEquals(2, handles.size)
    // A stale lease names a document that is no longer shared, so the new one stays.
    documents.forget("book", before)
    acquire().close()
    assertEquals(2, handles.size)
    after.close()
    before.close()
  }

  @Test
  fun secondAcquireSharesOneDocument() {
    val first = acquire()
    val second = acquire()
    assertEquals(1, handles.size)
    assertEquals(3, second.pageCount)
    first.close()
    assertEquals(0, handles[0].closes)
    second.close()
    assertEquals(1, handles[0].closes)
    assertEquals(0, documents.openCount())
  }

  @Test
  fun leaseCloseIsIdempotent() {
    val first = acquire()
    val second = acquire()
    first.close()
    first.close()
    assertEquals(0, handles[0].closes)
    second.close()
    assertEquals(1, handles[0].closes)
  }

  @Test
  fun reopensAfterLastRelease() {
    acquire().close()
    val again = acquire()
    assertEquals(2, handles.size)
    assertEquals(1, documents.openCount())
    again.close()
  }

  @Test
  fun failedOpenIsReturnedAndNotKept() {
    assertSame(PdfOpenResult.Unreadable, runBlocking { documents.acquire("missing") })
    assertEquals(0, documents.openCount())
  }

  @Test
  fun closedLeaseRefusesToRender() {
    val lease = acquire()
    val other = acquire()
    lease.close()
    try {
      runBlocking { lease.renderPage(0, 100) }
      fail("render after close must fail")
    } catch (expected: IllegalStateException) {
      // The lease refuses before the document is reached.
    }
    other.close()
  }

  @Test
  fun concurrentAcquiresOpenOnce() =
    runBlocking {
      gate = CompletableDeferred()
      val a = async { documents.acquire("book") }
      val b = async { documents.acquire("book") }
      yield()
      gate!!.complete(Unit)
      val leases = listOf(a.await(), b.await()).map { (it as PdfOpenResult.Opened).document }
      assertEquals(1, handles.size)
      leases.forEach { it.close() }
      assertEquals(1, handles[0].closes)
      assertTrue(documents.openCount() == 0)
    }

  @Test
  fun booksAreIndependent() {
    val one = acquire("one")
    val two = acquire("two")
    assertEquals(2, handles.size)
    one.close()
    assertEquals(listOf(1, 0), handles.map { it.closes })
    two.close()
  }

  /** Records every call that reaches it; renders end in [Rendered] because unit tests have no bitmaps. */
  private class RecordingHandle : PdfDocumentHandle {
    val calls = mutableListOf<String>()
    override val pageCount: Int get() = 3.also { calls += "pageCount" }
    override val pageSizes: List<PdfPageSize>
      get() = List(3) { PdfPageSize(595f, 842f) }.also { calls += "pageSizes" }

    override suspend fun renderPage(
      pageIndex: Int,
      widthPx: Int,
    ): Bitmap {
      calls += "renderPage($pageIndex,$widthPx)"
      throw Rendered()
    }

    override suspend fun renderPage(
      pageIndex: Int,
      widthPx: Int,
      kind: RenderKind,
      visible: Boolean,
    ): Bitmap {
      calls += "renderPage($pageIndex,$widthPx,$kind,$visible)"
      throw Rendered()
    }

    override suspend fun renderRegion(
      pageIndex: Int,
      region: PageRegion,
      outWidthPx: Int,
      outHeightPx: Int,
    ): Bitmap {
      calls += "renderRegion($pageIndex,$outWidthPx,$outHeightPx)"
      throw Rendered()
    }

    override fun forgetLateRender(
      pageIndex: Int,
      widthPx: Int,
    ) {
      calls += "forgetLateRender($pageIndex,$widthPx)"
    }

    override fun close() {
      calls += "close"
    }
  }

  private class Rendered : RuntimeException()

  private suspend fun expectRendered(render: suspend () -> Unit) {
    try {
      render()
      fail("the call did not reach the shared document")
    } catch (_: Rendered) {
    }
  }

  /**
   * Every member of [PdfDocumentHandle] reaches the shared document through a lease. A member with
   * a default body that the lease does not override would run that default instead, so the list of
   * members checked here must match the interface: a new member fails this test until it is
   * forwarded and added.
   */
  @Test
  fun leaseForwardsEveryDocumentMember() =
    runBlocking {
      val inner = RecordingHandle()
      val lease =
        (SharedDocuments { PdfOpenResult.Opened(inner) }.acquire("book") as PdfOpenResult.Opened)
          .document

      lease.pageCount
      lease.pageSizes
      expectRendered { lease.renderPage(1, 200) }
      expectRendered { lease.renderPage(2, 300, RenderKind.FULL_BASE, true) }
      expectRendered { lease.renderRegion(0, PageRegion(0f, 0f, 1f, 1f), 40, 50) }
      lease.forgetLateRender(2, 300)
      lease.close()

      assertEquals(
        listOf(
          "pageCount",
          "pageSizes",
          "renderPage(1,200)",
          "renderPage(2,300,FULL_BASE,true)",
          "renderRegion(0,40,50)",
          "forgetLateRender(2,300)",
          "close",
        ),
        inner.calls,
      )
      val checked =
        setOf(
          "getPageCount/0",
          "getPageSizes/0",
          "renderPage/3",
          "renderPage/5",
          "renderRegion/5",
          "forgetLateRender/2",
          "close/0",
        )
      // Suspend functions carry one extra Continuation parameter on the JVM; default bodies add
      // static helpers that are not members.
      val members =
        PdfDocumentHandle::class.java.methods
          .filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
          .map { "${it.name}/${it.parameterCount}" }
          .toSet()
      assertEquals(checked, members)
    }

  @Test
  fun closedLeaseDoesNotForgetLateRenders() {
    val inner = RecordingHandle()
    val documents = SharedDocuments { PdfOpenResult.Opened(inner) }
    val keeper = runBlocking { (documents.acquire("book") as PdfOpenResult.Opened).document }
    val closed = runBlocking { (documents.acquire("book") as PdfOpenResult.Opened).document }
    closed.close()
    closed.forgetLateRender(0, 100)
    keeper.forgetLateRender(1, 100)
    assertEquals(listOf("forgetLateRender(1,100)"), inner.calls)
    keeper.close()
  }
}
