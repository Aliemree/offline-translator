package dev.davidv.translator.library.reader

import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.audit.SyntheticBooks
import dev.davidv.translator.library.FIRST_PICTURE_WAIT_MS
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LOW_RES_FRACTION
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfDocument
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.RenderKind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * A page of thousands of vector strokes ([SyntheticBooks.heavyVector]) on the real platform
 * renderer: the reader shows something within a second, the main thread stays free while the page
 * is drawn, and adding the book does not wait for its cover.
 *
 * Rendering runs on the document's own thread, outside the Compose test clock, so the tests poll
 * semantics against the wall clock.
 */
@RunWith(AndroidJUnit4::class)
class HeavyPageTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var heavy: File
  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private var document: PdfDocumentHandle? = null

  @Before
  fun setUp() {
    heavy = SyntheticBooks.heavyVector(context)
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
  }

  @After
  fun tearDown() {
    document?.close()
    db.close()
    booksDir.deleteRecursively()
    heavy.delete()
  }

  private fun openHeavy(): PdfDocumentHandle =
    runBlocking {
      val opened = AndroidPdfOpener().open(heavy)
      assertTrue("$opened", opened is PdfOpenResult.Opened)
      (opened as PdfOpenResult.Opened).document.also { document = it }
    }

  private fun showPage(document: PdfDocumentHandle) {
    val widthPx = context.resources.displayMetrics.widthPixels
    composeRule.setContent {
      PdfPageView(
        document = document,
        pageIndex = 0,
        size = document.pageSizes[0],
        pageWidthPx = widthPx,
        cache = PageBitmapCache(64 shl 20),
        highRes = null,
        highResSizePx = null as IntSize?,
        highlights = emptyList(),
        nightMode = false,
      )
    }
  }

  private fun hasNode(matcher: SemanticsMatcher): Boolean =
    composeRule.onAllNodes(
      matcher,
      useUnmergedTree = true,
    ).fetchSemanticsNodes().isNotEmpty()

  private val pageShown = SemanticsMatcher.expectValue(PageShownKey, true)
  private val progress = SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "page-progress-0")
  private val fullPage = SemanticsMatcher.expectValue(PageRenderedKey, true)

  @Test
  fun firstVisibleContentWithin1s() {
    val document = openHeavy()
    val start = SystemClock.elapsedRealtime()
    showPage(document)
    var firstMs = -1L
    var previewMs = -1L
    composeRule.waitUntil(10_000) {
      val shown = hasNode(pageShown) || hasNode(progress)
      if (shown && firstMs < 0) firstMs = SystemClock.elapsedRealtime() - start
      shown
    }
    composeRule.waitUntil(60_000) {
      if (previewMs < 0 && hasNode(pageShown)) previewMs = SystemClock.elapsedRealtime() - start
      hasNode(fullPage)
    }
    val fullMs = SystemClock.elapsedRealtime() - start
    Log.i(TAG, "heavy page: first content $firstMs ms, first picture $previewMs ms, full page $fullMs ms")
    assertTrue("first content after $firstMs ms", firstMs in 0..1_000)
  }

  @Test
  fun noAnrWhileHeavyPageRenders() {
    val document = openHeavy()
    val main = Handler(Looper.getMainLooper())
    val worst = AtomicLong()
    showPage(document)
    // Probes the main thread every 50 ms until the whole page is drawn; each probe records how
    // long it waited to run.
    val deadline = SystemClock.elapsedRealtime() + 60_000
    while (!hasNode(fullPage) && SystemClock.elapsedRealtime() < deadline) {
      val posted = SystemClock.elapsedRealtime()
      val ran = CountDownLatch(1)
      main.post {
        worst.set(maxOf(worst.get(), SystemClock.elapsedRealtime() - posted))
        ran.countDown()
      }
      assertTrue("main thread blocked for 5 s", ran.await(5, TimeUnit.SECONDS))
      Thread.sleep(50)
    }
    Log.i(TAG, "heavy page: worst main-thread wait ${worst.get()} ms")
    assertTrue("page never finished", hasNode(fullPage))
    assertTrue("main thread waited ${worst.get()} ms", worst.get() < 500)
  }

  @Test
  fun progressSitsAtTheTopOfATallPage() {
    val real = openHeavy()
    val slow =
      object : PdfDocumentHandle by real {
        override suspend fun renderPage(
          pageIndex: Int,
          widthPx: Int,
          kind: RenderKind,
          visible: Boolean,
        ): android.graphics.Bitmap {
          // Holds every picture back, as a page far heavier than the synthetic one would.
          withContext(Dispatchers.IO) { Thread.sleep(3_000) }
          return real.renderPage(pageIndex, widthPx, kind, visible)
        }
      }
    showPage(slow)
    composeRule.waitUntil(5_000) { hasNode(progress) }

    val page =
      composeRule.onAllNodes(
        SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "page-0"),
        useUnmergedTree = true,
      ).fetchSemanticsNodes().single()
    val indicator = composeRule.onAllNodes(progress, useUnmergedTree = true).fetchSemanticsNodes().single()
    val topGapPx = indicator.boundsInRoot.top - page.boundsInRoot.top
    val limitPx = 64 * context.resources.displayMetrics.density
    // A landscape phone shows only the top of an A4 page; a centred indicator would be off screen.
    assertTrue("indicator $topGapPx px below the page top", topGapPx in 0f..limitPx)
  }

  @Test
  fun fullPageIsQueuedWhileTheQuickPictureDraws() {
    val real = openHeavy()
    val fullAsked = CountDownLatch(1)
    var quickWaitedForFull = false
    val gated =
      object : PdfDocumentHandle by real {
        override suspend fun renderPage(
          pageIndex: Int,
          widthPx: Int,
          kind: RenderKind,
          visible: Boolean,
        ): android.graphics.Bitmap {
          if (kind == RenderKind.FULL_BASE) fullAsked.countDown()
          // The wait runs off the caller's thread, so the reader stays free to ask for more.
          if (kind == RenderKind.LOW_RES_BASE) quickWaitedForFull = withContext(Dispatchers.IO) { fullAsked.await(5, TimeUnit.SECONDS) }
          return real.renderPage(pageIndex, widthPx, kind, visible)
        }
      }
    showPage(gated)
    composeRule.waitUntil(60_000) { hasNode(fullPage) }

    // Without the full page already waiting, the document's thread would be free between the two
    // stages and could start a page ahead of the reader.
    assertTrue("the full page was asked for only after the quick picture", quickWaitedForFull)
  }

  @Test
  fun neighbourPagesWaitBehindTheVisiblePage() {
    val real = openHeavy()
    val calls = Collections.synchronizedList(mutableListOf<String>())
    // Records how the reader asks for each page; the drawing itself is the real renderer's.
    val recording =
      object : PdfDocumentHandle by real {
        override suspend fun renderPage(
          pageIndex: Int,
          widthPx: Int,
        ) = real.renderPage(pageIndex, widthPx).also { calls += "$pageIndex:unnamed" }

        override suspend fun renderPage(
          pageIndex: Int,
          widthPx: Int,
          kind: RenderKind,
          visible: Boolean,
        ) = real.renderPage(pageIndex, widthPx, kind, visible).also { calls += "$pageIndex:$kind:$visible" }
      }
    composeRule.setContent {
      Box(Modifier.size(400.dp, 300.dp)) {
        ZoomableDocument(
          document = recording,
          pageSizes = recording.pageSizes,
          initialPageIndex = 0,
          initialOffsetFraction = 0f,
          nightMode = false,
          fitMode = FitMode.Width,
          pageRequest = null,
          onPageRequestApplied = {},
          onVisiblePositionChanged = { _, _ -> },
        )
      }
    }
    composeRule.waitUntil(60_000) { hasNode(fullPage) }
    composeRule.waitUntil(60_000) { calls.any { it.startsWith("1:") } || (real as? AndroidPdfDocument)?.queue?.heavy == true }
    Log.i(TAG, "reader renders in finishing order: $calls")

    // Page 0 fills the viewport: its quick picture and full page come first, and page 1 is only
    // ever drawn as a prefetch.
    assertTrue("$calls", calls.take(2) == listOf("0:LOW_RES_BASE:true", "0:FULL_BASE:true"))
    assertTrue("$calls", calls.filter { it.startsWith("1:") }.all { it == "1:PREFETCH:false" })
  }

  @Test
  fun importWithin5s() =
    runBlocking {
      val repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
      val start = SystemClock.elapsedRealtime()
      val result = repo.import({ heavy.inputStream() }, "Harita.pdf", heavy.length(), "Başlıksız")
      val importMs = SystemClock.elapsedRealtime() - start
      repo.awaitCovers()
      val coverMs = SystemClock.elapsedRealtime() - start
      Log.i(TAG, "heavy import $importMs ms, cover settled after $coverMs ms")

      assertTrue("$result", result is ImportResult.Imported)
      assertTrue("import took $importMs ms", importMs <= 5_000)
    }

  /**
   * Starts a whole-page render of the heavy page for [kind] and [visible], lets it reach the
   * document's thread and leaves while it is drawn, as a page scrolling out of view does.
   */
  private suspend fun leaveMidRender(
    document: AndroidPdfDocument,
    widthPx: Int,
    kind: RenderKind,
    visible: Boolean,
  ) = coroutineScope {
    var delivered = false
    val first =
      async(Dispatchers.Default) {
        document.renderPage(0, widthPx, kind, visible)
        delivered = true
      }
    withTimeout(10_000) { while (document.drawnPages == 0) delay(5) }
    first.cancel()
    first.join()
    assertFalse("the heavy page was drawn before the caller left", delivered)
  }

  @Test
  fun pageBackInViewWhileStillDrawingIsDrawnOnce() =
    runBlocking {
      val document = openHeavy() as AndroidPdfDocument
      val widthPx = context.resources.displayMetrics.widthPixels
      leaveMidRender(document, widthPx, RenderKind.FULL_BASE, visible = true)

      // Back in view at once: both stages are queued while the first render still runs, as the
      // reader queues them.
      val quickWidthPx = (widthPx * LOW_RES_FRACTION).roundToInt()
      val quick = async(start = CoroutineStart.UNDISPATCHED) { document.renderPage(0, quickWidthPx, RenderKind.LOW_RES_BASE, true) }
      val full = async(start = CoroutineStart.UNDISPATCHED) { document.renderPage(0, widthPx, RenderKind.FULL_BASE, true) }
      assertEquals(quickWidthPx, quick.await().width)
      assertEquals(widthPx, full.await().width)

      assertEquals("platform renders", 1, document.drawnPages)
    }

  @Test
  fun abandonedTextRecognitionRenderKeepsNoReaderPicture() =
    runBlocking {
      val document = openHeavy() as AndroidPdfDocument
      val widthPx = context.resources.displayMetrics.widthPixels
      // Text recognition draws pages out of view; its abandoned picture is not kept for the reader.
      leaveMidRender(document, widthPx, RenderKind.FULL_BASE, visible = false)
      document.renderPage(0, widthPx, RenderKind.FULL_BASE, visible = true)

      assertEquals("platform renders", 2, document.drawnPages)
    }

  @Test
  fun readerPictureFromALateRenderLetsTextRecognitionStart() =
    runBlocking {
      // The document's clock stands still, so text recognition would wait the whole grace time
      // for the reader's first picture unless that picture ends the wait.
      val executor = Executors.newSingleThreadExecutor()
      val document = openOn(executor) { 0L }
      val quickWidthPx = (context.resources.displayMetrics.widthPixels * LOW_RES_FRACTION).roundToInt()
      // A quick picture drawn ahead and left mid-render is kept for the reader.
      leaveMidRender(document, quickWidthPx, RenderKind.LOW_RES_BASE, visible = false)
      executor.submit {}.get(30, TimeUnit.SECONDS)
      document.renderPage(0, quickWidthPx, RenderKind.LOW_RES_BASE, visible = true)
      assertEquals("the visible picture came from the late render", 1, document.drawnPages)

      val asked = SystemClock.elapsedRealtime()
      val recognition = async(Dispatchers.Default) { document.renderPage(0, quickWidthPx * 2, RenderKind.FULL_BASE, visible = false) }
      withTimeout(10_000) { while (document.drawnPages < 2) delay(5) }
      val waitedMs = SystemClock.elapsedRealtime() - asked
      recognition.cancel()
      assertTrue("text recognition waited $waitedMs ms for a picture already shown", waitedMs < FIRST_PICTURE_WAIT_MS / 2)
    }

  /** Opens the heavy book on [executor] as [AndroidPdfOpener] does, with the document clock [clock]. */
  private fun openOn(
    executor: ExecutorService,
    clock: () -> Long,
  ): AndroidPdfDocument =
    executor
      .submit<AndroidPdfDocument> {
        val descriptor = ParcelFileDescriptor.open(heavy, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(descriptor)
        val sizes =
          List(renderer.pageCount) { index -> renderer.openPage(index).use { PdfPageSize(it.width.toFloat(), it.height.toFloat()) } }
        AndroidPdfDocument(descriptor, renderer, sizes, executor, clock)
      }.get(30, TimeUnit.SECONDS)
      .also { document = it }

  private companion object {
    const val TAG = "HeavyPageTest"
  }
}
