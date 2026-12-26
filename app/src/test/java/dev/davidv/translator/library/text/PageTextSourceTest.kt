package dev.davidv.translator.library.text

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.PageTextDao
import dev.davidv.translator.library.data.PageTextEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OttomanPageReader
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.scan.testing.FakeCancelToken
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.CancelToken
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.ScanException
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.util.Collections
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PageTextSourceTest {
  private lateinit var db: OkumaHaneDatabase
  private lateinit var dao: PageTextDao
  private val engine = FakeBookEngine()
  private val queue = HeavyWorkQueue()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val renderWidths = mutableListOf<Int>()
  private var models: OcrModelPaths? = null
  private val latinV5 = OcrModelPaths("/det.mnn", "/rec.mnn", "/keys.txt")

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    runBlocking { db.bookDao().insert(BookEntity(BOOK, "Kitap", "$BOOK.pdf", "sha", 1, 5, 0, null, null)) }
    dao = db.pageTextDao()
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
  }

  private fun source(
    sizes: List<PdfPageSize> = List(5) { A4 },
    authoritative: Boolean = false,
    catalogLayer: Boolean = false,
    ottoman: OttomanPageReader? = null,
    bookId: String = BOOK,
    readerLayer: (Int) -> Boolean = { false },
  ) = PageTextSource(
    bookId = bookId,
    bookFile = File("$BOOK.pdf"),
    rendererSizes = sizes,
    engine = engine,
    dao = dao,
    queue = queue,
    render = { page, width ->
      renderWidths += width
      engine.ocrPage = page
      val size = sizes[page]
      Bitmap.createBitmap(width, (width * size.heightPt / size.widthPt).roundToInt(), Bitmap.Config.ARGB_8888)
    },
    ocrModels = { models },
    scope = scope,
    textLayerAuthoritative = authoritative,
    catalogTextLayer = { catalogLayer },
    readerTextLayer = readerLayer,
    ottoman = ottoman,
  )

  /** A line of [text] at ([x], [y]) in points, 6 pt per character and 12 pt high. */
  private fun line(
    text: String,
    x: Float = 72f,
    y: Float = 300f,
  ): RawLine =
    RawLine(
      text = text,
      x0 = x,
      y0 = y,
      x1 = x + text.length * 6f,
      y1 = y + 12f,
      fontSize = 10f,
      baseline = y + 10f,
      charX0 = List(text.length) { x + it * 6f },
      charX1 = List(text.length) { x + (it + 1) * 6f },
    )

  private fun layout(
    index: Int,
    lines: List<RawLine>,
    imageCoverage: Float = 0f,
    widthPt: Float = A4.widthPt,
    heightPt: Float = A4.heightPt,
    imagePxPerPt: Float = 0f,
  ) = RawPageLayout(index, widthPt, heightPt, imageCoverage, imagePxPerPt, listOf(RawBlock(lines)))

  private fun textBook(pages: Int = 5) {
    for (i in 0 until pages) {
      engine.layouts[i] = layout(i, listOf(line("Bu sayfa $i, okunacak kadar uzun bir metin taşıyor.")))
    }
  }

  private fun ocrLines() =
    listOf(
      OcrTextLine("Akhilleus'un öfkesini söyle tanrıça,", 200f, 800f, 1400f, 850f, 0.98f),
      OcrTextLine("Akhalara sayısız acılar getiren öfkeyi.", 200f, 870f, 1450f, 920f, 0.97f),
    )

  private fun scannedBook(pageText: String = "") {
    for (i in 0 until 5) {
      val lines = if (pageText.isEmpty()) emptyList() else listOf(line(pageText))
      engine.layouts[i] = layout(i, lines, imageCoverage = 0.9f, imagePxPerPt = 300f / 72f)
    }
    engine.ocrResult = { ocrLines() }
  }

  private fun pageText(
    source: PageTextSource,
    page: Int,
    language: String? = "tr",
  ): PageText = runBlocking { source.pageText(page, language, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }

  @Test
  fun textPageExtractedAndCached() {
    textBook()
    val source = source()

    val first = pageText(source, 1)
    assertEquals(PageOrigin.TEXT, first.origin)
    assertEquals("Bu sayfa 1, okunacak kadar uzun bir metin taşıyor.", first.lines.single().text)
    assertEquals(listOf(listOf(0, 1, 2, 3)), engine.layoutCalls)

    val second = pageText(source, 1)
    assertEquals(first, second)
    assertEquals(1, engine.layoutCalls.size)
    assertTrue(engine.ocrCalls.isEmpty())
  }

  @Test
  fun cacheSurvivesNewSourceInstance() {
    textBook()
    val first = pageText(source(), 2)
    val second = pageText(source(), 2)
    assertEquals(first, second)
    assertEquals(1, engine.layoutCalls.size)
  }

  @Test
  fun watermarkOnlyScannedPageUsesOcr() {
    scannedBook(pageText = "TASLAK")
    val page = pageText(source(), 0)
    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, engine.ocrCalls.size)
    assertEquals(
      listOf("Akhilleus'un öfkesini söyle tanrıça,", "Akhalara sayısız acılar getiren öfkeyi."),
      page.lines.map { it.text },
    )
    // OCR pixels map to renderer points: 200 px of a 1837 px wide bitmap of a 595 pt page.
    assertEquals(200f * 595f / renderWidths.single(), page.lines.first().rect.left, 0.01f)
  }

  @Test
  fun ocrStageIsReportedToEveryWaiterOnlyForScannedPages() {
    scannedBook()
    textBook(1)
    val source = source()
    val gate = CompletableDeferred<Unit>()
    val stages = Collections.synchronizedList(mutableListOf<Pair<String, PageStage>>())
    runBlocking {
      // Holds the queue so the OCR job of page 1 waits and both callers join it.
      val holding = CompletableDeferred<Unit>()
      val holder =
        launch(Dispatchers.Default) {
          queue.run(HeavyWorkQueue.PRIORITY_NARRATION) {
            holding.complete(Unit)
            gate.await()
          }
        }
      holding.await()
      engine.layouts[1] = layout(1, emptyList(), imageCoverage = 0.9f, imagePxPerPt = 300f / 72f)
      val first = async(Dispatchers.Default) { source.pageText(1, "tr", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { stages += "first" to it } }
      withTimeout(5_000) { while (stages.isEmpty()) delay(5) }
      val second = async(Dispatchers.Default) { source.pageText(1, "tr", HeavyWorkQueue.PRIORITY_PREFETCH) { stages += "second" to it } }
      withTimeout(5_000) { while (stages.size < 2) delay(5) }
      gate.complete(Unit)
      holder.join()
      assertEquals(first.await(), second.await())
    }
    assertEquals(listOf("first" to PageStage.OCR, "second" to PageStage.OCR), stages.toList())

    val textStages = mutableListOf<PageStage>()
    runBlocking { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { textStages += it } }
    assertTrue(textStages.isEmpty())
  }

  @Test
  fun blankPageIsEmptyAndSkipsOcr() {
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 0.1f)
    engine.layouts[1] = layout(1, emptyList())
    val page = pageText(source(List(2) { A4 }), 0)
    assertEquals(PageOrigin.EMPTY, page.origin)
    assertTrue(page.lines.isEmpty())
    assertTrue(engine.ocrCalls.isEmpty())
    assertTrue(renderWidths.isEmpty())
  }

  @Test
  fun shortTextPageWithoutImageKeepsItsText() {
    engine.layouts[0] = layout(0, listOf(line("BİRİNCİ BÖLÜM")))
    engine.layouts[1] = layout(1, emptyList())
    val page = pageText(source(List(2) { A4 }), 0)
    assertEquals(PageOrigin.TEXT, page.origin)
    assertEquals("BİRİNCİ BÖLÜM", page.lines.single().text)
    assertTrue(engine.ocrCalls.isEmpty())
  }

  @Test
  fun pageNumberOnlyPageIsEmptyButKeepsFurniture() {
    engine.layouts[0] = layout(0, listOf(line("12", x = 290f, y = 800f)))
    engine.layouts[1] = layout(1, emptyList())
    val page = pageText(source(List(2) { A4 }), 0)
    assertEquals(PageOrigin.EMPTY, page.origin)
    assertTrue(page.lines.isEmpty())
    assertEquals(listOf("12"), page.furniture.map { it.text })
  }

  @Test
  fun scannedPageWithoutOcrPackThrowsMissing() {
    scannedBook()
    engine.ocrReady = false
    try {
      pageText(source(), 0, language = "tr-TR")
      fail("expected MissingPackException")
    } catch (e: MissingPackException) {
      assertEquals(MissingPackKind.OCR, e.kind)
      assertEquals("tr", e.sourceLanguage)
    }
    assertTrue(renderWidths.isEmpty())
  }

  @Test
  fun turkishScanUsesLatinV5WhenInstalled() {
    scannedBook()
    models = latinV5
    val page = pageText(source(), 0, language = "tr")
    assertEquals(latinV5, engine.ocrCalls.last().second)
    assertEquals("tr", engine.ocrCalls.last().first)
    assertEquals("latin-v5", page.ocrModel)
  }

  @Test
  fun nonTurkishScanUsesDefaultRecognizer() {
    scannedBook()
    models = latinV5
    val page = pageText(source(), 0, language = "en")
    assertNull(engine.ocrCalls.last().second)
    assertEquals("default", page.ocrModel)
  }

  @Test
  fun cachedDefaultOcrRedoneWhenQualityPackArrives() {
    scannedBook()
    val source = source()
    assertEquals("default", pageText(source, 0).ocrModel)
    assertEquals(1, engine.ocrCalls.size)

    models = latinV5
    assertEquals("latin-v5", pageText(source, 0).ocrModel)
    assertEquals(2, engine.ocrCalls.size)

    pageText(source, 0)
    assertEquals(2, engine.ocrCalls.size)
  }

  @Test
  fun everyCacheVersionCarriesTheNormalizerRevision() {
    val revision = PageTextSource.NORMALIZER_REVISION.toString()
    val versions =
      listOf(
        PageTextSource.TEXT_VERSION,
        PageTextSource.TEXT_WITHOUT_OCR_VERSION,
        PageTextSource.EMPTY_VERSION,
        PageTextSource.OCR_DEFAULT_VERSION,
        PageTextSource.OCR_LATIN_V5_VERSION,
      )
    assertTrue(versions.toString(), versions.all { version -> version.split('-').contains(revision) })
    assertEquals(versions.size, versions.toSet().size)
  }

  @Test
  fun pagesCachedByAnEarlierNormalizerAreExtractedAgain() {
    scannedBook()
    // Page 0: the previous revision. Page 1: the first OCR rows, versioned apart from the normalizer.
    val versions = listOf("ocr-${PageTextSource.NORMALIZER_REVISION - 1}-latin-v5+tr", "ocr-1-latin-v5+tr")
    runBlocking {
      versions.forEachIndexed { page, version ->
        val stale = PageText(page, PageOrigin.OCR, emptyList(), emptyList(), ocrModel = "latin-v5")
        dao.upsert(PageTextEntity(BOOK, page, "OCR", Json.encodeToString(PageText.serializer(), stale), version))
      }
    }

    val source = source()
    for (page in versions.indices) {
      assertEquals("Akhilleus'un öfkesini söyle tanrıça,", pageText(source, page).lines.first().text)
    }
    assertEquals(versions.size, engine.ocrCalls.size)
  }

  @Test
  fun scriptTaggedAzerbaijaniUsesLatinV5() {
    scannedBook()
    models = latinV5
    pageText(source(), 0, language = "az-Latn")
    assertEquals(latinV5, engine.ocrCalls.last().second)
  }

  @Test
  fun ocrRenderWidthCapped() {
    val huge = PdfPageSize(2384f, 3370f)
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 1f, widthPt = 2384f, heightPt = 3370f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { emptyList() }
    pageText(source(listOf(huge)), 0)
    val width = renderWidths.single()
    assertTrue("width $width", width <= 1840)
    val (bitmapWidth, bitmapHeight) = engine.ocrBitmapSizes.single()
    assertEquals(width, bitmapWidth)
    assertTrue("long edge ${maxOf(bitmapWidth, bitmapHeight)}", maxOf(bitmapWidth, bitmapHeight) <= 2600)
  }

  @Test
  fun mismatchedRendererSizeScalesRects() {
    engine.layouts[0] = layout(0, listOf(line("Ölçeklenen satırın kutusu sayfaya oturur.", x = 100f, y = 200f)), widthPt = 500f, heightPt = 700f)
    engine.layouts[1] = layout(1, listOf(line("Yan yatmış sayfanın kutuları güvenilmez.")), widthPt = 842f, heightPt = 595f)
    val source = source(List(2) { A4 })

    val scaled = pageText(source, 0)
    assertTrue(scaled.geometryTrusted)
    val rect = scaled.lines.single().rect
    assertEquals(100f * 1.19f, rect.left, 0.01f)
    assertEquals(200f * 842f / 700f, rect.top, 0.01f)
    assertEquals(100f * 1.19f, scaled.lines.single().charX0.first(), 0.01f)

    val rotated = pageText(source, 1)
    assertFalse(rotated.geometryTrusted)
    assertEquals(PageOrigin.TEXT, rotated.origin)
  }

  @Test
  fun extractionErrorSurfaces() {
    textBook()
    val failure = PageExtractionException("page 0 could not be read")
    engine.failLayoutsWith = failure
    try {
      pageText(source(), 0)
      fail("expected PageExtractionException")
    } catch (e: PageExtractionException) {
      // Coroutines may rethrow a copy with the original as cause when stack traces are recovered.
      assertTrue(e === failure || e.cause === failure)
      assertEquals(failure.message, e.message)
    }
  }

  @Test
  fun turkishTextCachedApartFromUnknownLanguage() {
    engine.layouts[0] = layout(0, listOf(line("ĠSTANBUL'da bir akşam, kıyıda uzun uzun yürüdük.")))
    val source = source(listOf(A4))
    assertTrue(pageText(source, 0, language = null).lines.single().text.startsWith("ĠSTANBUL"))
    assertTrue(pageText(source, 0, language = "tr").lines.single().text.startsWith("İSTANBUL"))
    pageText(source, 0, language = "tr")
    // A request without a language reuses the Turkish row instead of extracting again.
    assertTrue(pageText(source, 0, language = null).lines.single().text.startsWith("İSTANBUL"))
    assertEquals(2, engine.layoutCalls.size)
  }

  private suspend fun awaitWaiting(count: Int) =
    withTimeout(AWAIT_MS) {
      while (queue.waitingCount() < count) delay(5)
    }

  /** Occupies the queue until the returned gate completes. */
  private suspend fun CoroutineScope.blockQueue(): CompletableDeferred<Unit> {
    val gate = CompletableDeferred<Unit>()
    val started = CompletableDeferred<Unit>()
    launch(Dispatchers.Default) {
      queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) {
        started.complete(Unit)
        gate.await()
      }
    }
    withTimeout(AWAIT_MS) { started.await() }
    return gate
  }

  @Test
  fun ocrWaitsForHeavyWorkQueue() =
    runBlocking {
      scannedBook()
      val source = source()
      val gate = blockQueue()
      val page = async(Dispatchers.Default) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }
      awaitWaiting(1)
      assertTrue(engine.ocrCalls.isEmpty())
      gate.complete(Unit)
      assertEquals(PageOrigin.OCR, page.await().origin)
      assertEquals(1, engine.ocrCalls.size)
    }

  @Test
  fun visibleRequestBoostsQueuedPrefetch() =
    runBlocking {
      scannedBook()
      val order = Collections.synchronizedList(mutableListOf<String>())
      engine.ocrResult = {
        order += "page OCR"
        ocrLines()
      }
      val source = source()
      val gate = blockQueue()
      launch(Dispatchers.Default) { queue.run(HeavyWorkQueue.PRIORITY_PREFETCH) { order += "other prefetch" } }
      awaitWaiting(1)
      val prefetch = async(Dispatchers.Default) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_PREFETCH) }
      awaitWaiting(2)
      // Undispatched: the request registers (and boosts) before this test continues.
      val visible = async(start = CoroutineStart.UNDISPATCHED) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }

      gate.complete(Unit)
      assertEquals(prefetch.await(), visible.await())
      awaitWaiting(0)
      withTimeout(AWAIT_MS) { while (order.size < 2) delay(5) }
      assertEquals(listOf("page OCR", "other prefetch"), order)
      assertEquals(1, engine.ocrCalls.size)
    }

  @Test
  fun cancelledOwnerHandsExtractionToWaiter() =
    runBlocking {
      scannedBook()
      val source = source()
      val gate = blockQueue()
      val prefetch = launch(Dispatchers.Default) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_PREFETCH) }
      awaitWaiting(1)
      val visible = async(start = CoroutineStart.UNDISPATCHED) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }
      prefetch.cancel()
      gate.complete(Unit)
      assertEquals(PageOrigin.OCR, visible.await().origin)
      assertEquals(1, engine.ocrCalls.size)
    }

  @Test
  fun coverWithShortTitleKeepsTextWithoutOcr() {
    engine.layouts[0] = layout(0, listOf(line("KİTAP ADI")), imageCoverage = 0.95f, imagePxPerPt = 300f / 72f)
    engine.ocrReady = false
    engine.ocrResult = { ocrLines() }
    val source = source(listOf(A4))

    val page = pageText(source, 0)
    assertEquals(PageOrigin.TEXT, page.origin)
    assertEquals("KİTAP ADI", page.lines.single().text)

    engine.ocrReady = true
    assertEquals(PageOrigin.OCR, pageText(source, 0).origin)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun figureCaptionKeptWhenOcrReadsLess() {
    engine.layouts[0] = layout(0, listOf(line("Şekil 3: Troya surları")), imageCoverage = 0.8f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { listOf(OcrTextLine("Tr0ya", 200f, 800f, 400f, 850f, 0.4f)) }
    val source = source(listOf(A4))

    val page = pageText(source, 0)
    assertEquals(PageOrigin.TEXT, page.origin)
    assertEquals("Şekil 3: Troya surları", page.lines.single().text)
    assertEquals(1, engine.ocrCalls.size)

    pageText(source, 0)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun latinV5RowKeptWhenPackRemoved() {
    scannedBook()
    models = latinV5
    val source = source()
    pageText(source, 0)
    models = null
    assertEquals("latin-v5", pageText(source, 0).ocrModel)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun ownerCancelledDuringOcrStillStoresAndServesWaiter() =
    runBlocking {
      scannedBook()
      val ocrStarted = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      engine.ocrResult = {
        ocrStarted.complete(Unit)
        runBlocking { release.await() }
        ocrLines()
      }
      val source = source()
      val owner = launch(Dispatchers.Default) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_PREFETCH) }
      withTimeout(AWAIT_MS) { ocrStarted.await() }
      val waiter = async(start = CoroutineStart.UNDISPATCHED) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }
      owner.cancel()
      release.complete(Unit)

      assertEquals(PageOrigin.OCR, waiter.await().origin)
      assertEquals(1, engine.ocrCalls.size)
      assertEquals(PageOrigin.OCR, pageText(source(), 0).origin)
      assertEquals(1, engine.ocrCalls.size)
    }

  @Test
  fun ocrStartedForLeftCallerStillStored() =
    runBlocking {
      scannedBook()
      val ocrStarted = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      engine.ocrResult = {
        ocrStarted.complete(Unit)
        runBlocking { release.await() }
        ocrLines()
      }
      val source = source()
      val owner = launch(Dispatchers.Default) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_PREFETCH) }
      withTimeout(AWAIT_MS) { ocrStarted.await() }
      owner.cancel()
      release.complete(Unit)
      withTimeout(AWAIT_MS) { while (dao.get(BOOK, 0) == null) delay(5) }

      assertEquals(PageOrigin.OCR, pageText(source, 0).origin)
      assertEquals(1, engine.ocrCalls.size)
    }

  @Test
  fun pageLeftByEveryCallerBeforeOcrNeverRuns() =
    runBlocking {
      scannedBook()
      val source = source()
      val gate = blockQueue()
      val prefetch = launch(Dispatchers.Default) { source.pageText(0, "tr", HeavyWorkQueue.PRIORITY_PREFETCH) }
      awaitWaiting(1)
      prefetch.cancel()
      prefetch.join()
      withTimeout(AWAIT_MS) { while (queue.waitingCount() > 0) delay(5) }
      gate.complete(Unit)
      delay(50)
      assertTrue(engine.ocrCalls.isEmpty())
      assertTrue(renderWidths.isEmpty())
    }

  @Test
  fun watermarkWithoutOcrPackIsFlagged() {
    scannedBook(pageText = "TASLAK")
    engine.ocrReady = false
    val page = pageText(source(), 0)
    assertEquals(PageOrigin.TEXT, page.origin)
    assertEquals("TASLAK", page.lines.single().text)
    assertTrue(page.ocrRecommended)
  }

  @Test
  fun textPageIsNotFlagged() {
    textBook()
    assertFalse(pageText(source(), 0).ocrRecommended)
  }

  @Test
  fun authoritativeLayerKeepsShortText() {
    // A scan page with a 12-letter text layer over a full-page image: the app wrote that layer
    // from its own recognition, so the text is the page's text and OCR is not run again.
    engine.layouts[0] = layout(0, listOf(line("Kısa bir notum.")), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }

    val page = pageText(source(listOf(A4), authoritative = true), 0)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertEquals("Kısa bir notum.", page.lines.single().text)
    assertEquals(12, page.lines.single().text.count(Char::isLetter))
    assertTrue(engine.ocrCalls.isEmpty())
    assertTrue(renderWidths.isEmpty())
    assertFalse(page.ocrRecommended)
  }

  @Test
  fun authoritativeEmptyLayerStillOcrs() {
    // An Image page of a scan book has no text layer: it is read by OCR like any scanned page.
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }

    val page = pageText(source(listOf(A4), authoritative = true), 0)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun authoritativeLayerOfStrayMarksStillOcrs() {
    // Noise on a photo read as single letters is not a page's text: the page image is read.
    engine.layouts[0] = layout(0, listOf(line("l | i")), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }

    val page = pageText(source(listOf(A4), authoritative = true), 0)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun catalogLayerIsReadAgainOnceLatinV5ReadsTheLanguage() {
    // A scan page whose layer the catalog recognizer read with dotless-i errors.
    engine.layouts[0] = layout(0, listOf(line("Kanalin kenarinda su akardi, köyün çocuklari oynardi.")), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }
    val source = source(listOf(A4), authoritative = true, catalogLayer = true)

    // Without the quality pack the layer is the page's text.
    assertEquals(PageOrigin.TEXT, pageText(source, 0).origin)
    assertTrue(engine.ocrCalls.isEmpty())

    // Once it is installed the cached layer text is replaced by a Latin v5 reading.
    models = latinV5
    val again = pageText(source, 0)
    assertEquals(PageOrigin.OCR, again.origin)
    assertEquals(listOf("tr" to latinV5), engine.ocrCalls.toList())
    assertTrue(again.lines.first().text.startsWith("Akhilleus"))

    // That reading is cached.
    pageText(source, 0)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun catalogLayerKeptWhenLatinV5ReadsNoWordIsNotReadAgain() {
    engine.layouts[0] = layout(0, listOf(line("Kanalin kenarinda su akardi, köyün çocuklari oynardi.")), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    // A stray mark read as one letter is not a word.
    engine.ocrResult = { listOf(OcrTextLine("a", 200f, 800f, 220f, 850f, 0.4f)) }
    models = latinV5
    val source = source(listOf(A4), authoritative = true, catalogLayer = true)

    val page = pageText(source, 0)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertTrue(page.lines.first().text.startsWith("Kanalin"))
    assertEquals(1, engine.ocrCalls.size)
    assertEquals(
      PageTextSource.version(PageTextSource.TEXT_OCR_CHECKED_VERSION, "tr"),
      runBlocking { dao.get(BOOK, 0) }!!.extractorVersion,
    )

    // The kept layer is current: the next visit reads the cache, not the page image.
    assertEquals(PageOrigin.TEXT, pageText(source, 0).origin)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun latinV5LayerIsNotReadAgain() {
    engine.layouts[0] = layout(0, listOf(line("Kanalın kenarında su akardı, köyün çocukları oynardı.")), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }
    models = latinV5

    val page = pageText(source(listOf(A4), authoritative = true, catalogLayer = false), 0)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertTrue(engine.ocrCalls.isEmpty())
  }

  @Test
  fun catalogLayerOfALanguageLatinV5DoesNotReadStays() {
    engine.layouts[0] = layout(0, listOf(line("Этот текст прочитан каталогом.")), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }
    models = latinV5

    val page = pageText(source(listOf(A4), authoritative = true, catalogLayer = true), 0, language = "ru")

    assertEquals(PageOrigin.TEXT, page.origin)
    assertTrue(engine.ocrCalls.isEmpty())
  }

  @Test
  fun importedBookUnchanged() {
    // The same short layer in an imported PDF is not trusted: the page image is read by OCR.
    engine.layouts[0] = layout(0, listOf(line("Kısa bir notum.")), imageCoverage = 1f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }

    val page = pageText(source(listOf(A4)), 0)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, engine.ocrCalls.size)
  }

  @Test
  fun rtlScanPageKeepsLogicalRunOrder() {
    // MuPDF reports the app's mixed right-to-left line as its runs from left to right, each run in
    // logical order: "1290 كتاب سنة" for "كتاب سنة 1290". The glyph positions put it back.
    val digits = "1290 "
    val arabic = "كتاب سنة"
    val text = digits + arabic
    val x0 = ArrayList<Float>()
    val x1 = ArrayList<Float>()
    digits.indices.forEach { i ->
      x0 += 72f + i * 6f
      x1 += 78f + i * 6f
    }
    // The Arabic run starts at the right edge of the line and runs to the left.
    val right = 72f + text.length * 6f
    arabic.indices.forEach { i ->
      x0 += right - (i + 1) * 6f
      x1 += right - i * 6f
    }
    val raw = RawLine(text, 72f, 300f, right, 312f, 10f, 310f, x0, x1)
    engine.layouts[0] = layout(0, listOf(raw), imageCoverage = 1f, imagePxPerPt = 300f / 72f)

    val page = pageText(source(listOf(A4), authoritative = true), 0, language = "ar")

    assertEquals(PageOrigin.TEXT, page.origin)
    assertEquals("كتاب سنة 1290", page.lines.single().text)
    assertTrue(engine.ocrCalls.isEmpty())
  }

  /** Reads every page as two Ottoman words; [ready] false asks for the Arabic OCR pack. */
  private class FakeOttomanRecognizer : PageRecognizer {
    @Volatile var ready = true

    /** The next read fails with this error. */
    @Volatile var failNext: Exception? = null

    /** Reads wait for this gate after they are counted. */
    @Volatile var gate: CompletableDeferred<Unit>? = null
    val calls: MutableList<ProcessedPage> = Collections.synchronizedList(mutableListOf())

    override val id: String = "ottoman-print"

    @Volatile override var version: String = "arabic-v5:2178136"

    override fun availability(): Availability = if (ready) Availability.Ready else Availability.NeedsPack("ocr-ppocr-arabic", 7L)

    override suspend fun recognize(
      page: ProcessedPage,
      cancel: CancelToken,
    ): RecognizedPage {
      assertTrue("the page image is on disk while it is read", File(page.path).isFile)
      calls += page
      gate?.await()
      failNext?.let {
        failNext = null
        throw it
      }
      val w = page.width.toFloat()

      fun quad(
        l: Float,
        r: Float,
      ) = DocumentQuad(DocumentPoint(l, 100f), DocumentPoint(r, 100f), DocumentPoint(r, 160f), DocumentPoint(l, 160f))
      val words =
        listOf(
          RecognizedWord("دولت", quad(0.7f * w, 0.9f * w), 0.95f, WordLevel.OK),
          RecognizedWord("عثمانیه", quad(0.3f * w, 0.65f * w), 0.6f, WordLevel.CHECK),
        )
      val line = RecognizedLine(words, TextDirection.RTL, "Arab", 0.6f, quad(0.3f * w, 0.9f * w))
      return RecognizedPage(id, version, page.width.toUInt(), page.height.toUInt(), listOf(line))
    }
  }

  @get:Rule
  val tmp = TemporaryFolder()

  private val ottomanRecognizer = FakeOttomanRecognizer()

  @Volatile private var trustTextLayer = false

  private fun ottomanReader() =
    OttomanPageReader(
      recognizer = ottomanRecognizer,
      trustTextLayer = { trustTextLayer },
      imageDir = tmp.root,
      newCancelToken = { FakeCancelToken() },
    )

  private val ottomanLines =
    listOf(
      "دولت عثمانیه هر نه صورتله اولور ایسه اولسون",
      "هیچ بر وقتده تفریقی قابل اولمیان ممالک",
      "و اقطاع حاضره سی ایله بر کل اولوب",
    )

  private fun ottomanTextPage(
    index: Int,
    texts: List<String> = ottomanLines,
    imageCoverage: Float = 0f,
  ) {
    engine.layouts[index] =
      layout(
        index,
        texts.mapIndexed {
            i,
            text,
          ->
          line(text, y = 200f + i * 14f)
        },
        imageCoverage, imagePxPerPt = 300f / 72f,
      )
  }

  @Test
  fun ottomanGateFailRoutesToOcr() {
    // An earlier OCR's Latin guess over the page image: the gate rejects it.
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.9f)

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, ottomanRecognizer.calls.size)
    assertTrue(engine.ocrCalls.isEmpty())
    assertEquals(false, page.gate!!.passed)
    assertEquals("دولت عثمانیه", page.lines.single().text)
    assertEquals(listOf("OK", "CHECK"), page.wordLevels!!.map { it.level })
    assertEquals("ota:arabic-v5", page.ocrModel)
    assertTrue("the page image is removed after reading", tmp.root.listFiles()!!.isEmpty())
  }

  @Test
  fun trustTextLayerSkipsGate() {
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.9f)
    trustTextLayer = true

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertTrue(ottomanRecognizer.calls.isEmpty())
    assertEquals(false, page.gate!!.passed)
  }

  @Test
  fun ottomanTextLayerPassingGateIsKept() {
    ottomanTextPage(0)

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertTrue(page.gate!!.passed)
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  @Test
  fun ottomanImagePageUsesOttomanRecognizer() {
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 0.95f, imagePxPerPt = 300f / 72f)

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, ottomanRecognizer.calls.size)
    assertTrue(engine.ocrCalls.isEmpty())
    assertNull(page.gate)
    // Boxes are in PDF points of the rendered page.
    val line = page.lines.single()
    assertEquals(0.3f * A4.widthPt, line.rect.left, 1f)
    assertEquals(0.9f * A4.widthPt, line.rect.right, 1f)
  }

  @Test
  fun ottomanImagePageWithoutRecognizerAsksForTheOttomanOcrPack() {
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 0.95f)
    ottomanRecognizer.ready = false

    try {
      pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)
      fail("an image page without the Ottoman recognizer must ask for its pack")
    } catch (e: MissingPackException) {
      assertEquals(MissingPackKind.OCR, e.kind)
      // "ota", not the catalog code "ar": the catalog's Arabic offer installs another recognizer.
      assertEquals(AppLanguages.OTTOMAN, e.sourceLanguage)
    }
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  @Test
  fun gateFailWithoutRecognizerKeepsLayerAndSuggestsOcr() {
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.9f)
    ottomanRecognizer.ready = false
    val source = source(List(1) { A4 }, ottoman = ottomanReader())

    val kept = pageText(source, 0, AppLanguages.OTTOMAN)
    assertEquals(PageOrigin.TEXT, kept.origin)
    assertTrue(kept.ocrRecommended)
    assertEquals(false, kept.gate!!.passed)

    // Once the recognizer is installed the stored layer is not reused.
    ottomanRecognizer.ready = true
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
  }

  @Test
  fun recognizeAgainForcesOcr() {
    ottomanTextPage(0)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    assertEquals(PageOrigin.TEXT, pageText(source, 0, AppLanguages.OTTOMAN).origin)

    runBlocking { source.recognizeAgain(0) }
    val again = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, again.origin)
    assertTrue(again.gate!!.passed)
    assertEquals(1, ottomanRecognizer.calls.size)
    // The new reading is cached: the next visit does not read the page again.
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun recognizeAgainOnATrustedBookKeepsItsReading() {
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.9f)
    trustTextLayer = true
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    assertEquals(PageOrigin.TEXT, pageText(source, 0, AppLanguages.OTTOMAN).origin)

    runBlocking { source.recognizeAgain(0) }
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    // The user's request outlasts the trust choice: later visits keep the stored reading.
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun ottomanPageImageIsDrawnAtTheMeasuredResolution() {
    // A 300 ppi scan is drawn at 150 dpi for the Ottoman recognizer, not at its own resolution.
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 0.95f, imagePxPerPt = 300f / 72f)

    pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(listOf(1240), renderWidths)
    assertEquals(1240, ottomanRecognizer.calls.single().width)
  }

  @Test
  fun latinPrefaceOfOttomanBookKeepsItsLayer() {
    // A typeset Turkish preface in an Ottoman book: the Arabic-script recognizer would read it as
    // nonsense in Arabic letters.
    ottomanTextPage(
      0,
      listOf(
        "Bu kitap Namık Kemal'in İntibâh romanının ilk baskısından",
        "harf harf aktarılmıştır; dipnotlar yayıncıya aittir.",
        "Okuyucu, eski harfli metni karşı sayfada bulacaktır.",
      ),
    )
    val source = source(List(1) { A4 }, ottoman = ottomanReader())

    val page = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertNull(page.gate)
    assertTrue(ottomanRecognizer.calls.isEmpty())
    // The kept page is cached.
    engine.layoutCalls.clear()
    assertEquals(page, pageText(source, 0, AppLanguages.OTTOMAN))
    assertTrue(engine.layoutCalls.isEmpty())
  }

  @Test
  fun failedOcrKeepsTheRecognizeAgainRequest() {
    ottomanTextPage(0)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    assertEquals(PageOrigin.TEXT, pageText(source, 0, AppLanguages.OTTOMAN).origin)

    runBlocking { source.recognizeAgain(0) }
    ottomanRecognizer.failNext = ScanException.Io("model file unreadable")
    try {
      pageText(source, 0, AppLanguages.OTTOMAN)
      fail("the failed OCR must be reported")
    } catch (e: PageExtractionException) {
      assertEquals(FailureReason.OCR_FAILED, e.reason)
    }

    // The request still holds: the next visit reads the image, not the gate-passed layer.
    val again = pageText(source, 0, AppLanguages.OTTOMAN)
    assertEquals(PageOrigin.OCR, again.origin)
    assertEquals(2, ottomanRecognizer.calls.size)
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(2, ottomanRecognizer.calls.size)
  }

  @Test
  fun recognizeAgainDuringAnExtractionReadsThePageAfterIt() {
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 0.95f, imagePxPerPt = 300f / 72f)
    val gate = CompletableDeferred<Unit>()
    ottomanRecognizer.gate = gate
    val source = source(List(1) { A4 }, ottoman = ottomanReader())

    runBlocking {
      val running = async(Dispatchers.Default) { source.pageText(0, AppLanguages.OTTOMAN, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }
      withTimeout(AWAIT_MS) { while (ottomanRecognizer.calls.isEmpty()) delay(5) }
      source.recognizeAgain(0)
      gate.complete(Unit)
      // The running extraction still answers the caller that waited for it.
      assertEquals(PageOrigin.OCR, running.await().origin)
    }
    ottomanRecognizer.gate = null

    // Its result does not answer the later request: the page is read once more, then cached.
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(2, ottomanRecognizer.calls.size)
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(2, ottomanRecognizer.calls.size)
  }

  @Test
  fun recognizeAgainDropsAQueuedReadingOfThePage() {
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 0.95f, imagePxPerPt = 300f / 72f)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())

    runBlocking {
      val held = blockQueue()
      val waiting = async(Dispatchers.Default) { source.pageText(0, AppLanguages.OTTOMAN, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) }
      awaitWaiting(1)
      source.recognizeAgain(0)
      held.complete(Unit)
      // The caller is answered by the reading made for the request; the queued one never runs.
      assertEquals(PageOrigin.OCR, waiting.await().origin)
    }
    assertEquals(1, ottomanRecognizer.calls.size)
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun recognizeAgainWithoutRecognizerKeepsTheLayerUntilOneIsInstalled() {
    ottomanTextPage(0)
    ottomanRecognizer.ready = false
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    pageText(source, 0, AppLanguages.OTTOMAN)

    runBlocking { source.recognizeAgain(0) }
    val kept = pageText(source, 0, AppLanguages.OTTOMAN)
    assertEquals(PageOrigin.TEXT, kept.origin)
    assertTrue(kept.ocrRecommended)
    // The kept layer is cached while the request waits for a recognizer.
    engine.layoutCalls.clear()
    assertEquals(kept, pageText(source, 0, AppLanguages.OTTOMAN))
    assertTrue(engine.layoutCalls.isEmpty())

    // Once a recognizer is installed the request is honoured.
    ottomanRecognizer.ready = true
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun recognizeAgainInAnotherLanguageDoesNotForceLaterOttomanReading() {
    ottomanTextPage(0)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    pageText(source, 0, "ar")

    runBlocking { source.recognizeAgain(0) }
    pageText(source, 0, "ar")
    // The book is set to Ottoman later: the gate-passed layer is kept, nothing is read again.
    assertEquals(PageOrigin.TEXT, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  @Test
  fun recognizeAgainWithoutOttomanReaderOnlyExtractsAgain() {
    ottomanTextPage(0)
    val plain = source(List(1) { A4 })
    pageText(plain, 0, "ar")
    runBlocking { plain.recognizeAgain(0) }
    engine.layoutCalls.clear()

    assertEquals(PageOrigin.TEXT, pageText(plain, 0, "ar").origin)
    assertEquals(1, engine.layoutCalls.size)
  }

  @Test
  fun otherFilesUnderTheSameRecognizerChoiceReadPagesAgain() {
    engine.layouts[0] = layout(0, emptyList(), imageCoverage = 0.95f, imagePxPerPt = 300f / 72f)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    pageText(source, 0, AppLanguages.OTTOMAN)
    pageText(source, 0, AppLanguages.OTTOMAN)
    assertEquals(1, ottomanRecognizer.calls.size)

    // The catalog ships another Arabic v5 file: same choice id, other size.
    ottomanRecognizer.version = "arabic-v5:2200000"
    pageText(source, 0, AppLanguages.OTTOMAN)
    assertEquals(2, ottomanRecognizer.calls.size)
  }

  /** A text layer whose font map puts every letter in the Private Use Area: glyphs, no letters. */
  private val privateUseLines =
    listOf(
      "\uE001\uE002\uE003\uE004 \uE005\uE006\uE007 \uE008\uE009\uE00A\uE00B",
      "\uE00C\uE00D\uE00E \uE00F\uE010\uE011\uE012 \uE013\uE014",
    )

  @Test
  fun layerWithoutLettersButWithUnmappedGlyphsIsReadFromTheImage() {
    ottomanTextPage(0, privateUseLines)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())

    val page = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, ottomanRecognizer.calls.size)
    val gate = page.gate!!
    assertEquals(false, gate.passed)
    assertTrue(gate.emptyLayer)
  }

  @Test
  fun trustedBookStillReadsALayerWithoutLettersFromTheImage() {
    ottomanTextPage(0, privateUseLines)
    trustTextLayer = true
    val source = source(List(1) { A4 }, ottoman = ottomanReader())

    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    // The stored reading stays valid under the trust choice: the page is not read again.
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun layerWithoutLettersAndWithoutRecognizerAsksForTheOttomanOcrPack() {
    ottomanTextPage(0, privateUseLines)
    ottomanRecognizer.ready = false

    try {
      pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)
      fail("a layer without letters cannot be shown without the Ottoman recognizer")
    } catch (e: MissingPackException) {
      assertEquals(MissingPackKind.OCR, e.kind)
      assertEquals(AppLanguages.OTTOMAN, e.sourceLanguage)
    }
  }

  @Test
  fun unmappedBodyUnderALatinRunningHeadIsReadFromTheImage() {
    // A typeset book whose body font lost its map, with a running head set in a working font.
    for (i in 0 until 3) {
      engine.layouts[i] =
        layout(
          i,
          listOf(line("MECELLE-I AHKAM-I ADLIYYE", y = 40f)) + privateUseLines.mapIndexed { n, text -> line(text, y = 200f + n * 14f) },
        )
    }
    val source = source(List(3) { A4 }, ottoman = ottomanReader())

    val page = pageText(source, 1, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertTrue(page.gate!!.emptyLayer)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun shortUnmappedTitleIsReadFromTheImage() {
    ottomanTextPage(0, listOf("\uE001\uE002\uE003 \uE004\uE005"))

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertTrue(page.gate!!.emptyLayer)
  }

  @Test
  fun ornamentFrameOfRepeatedGlyphsStaysAnEmptyPage() {
    // A frame drawn from two ornament glyphs of a font without a map is no text to recognize.
    ottomanTextPage(0, List(4) { "\uE0A0\uE0A1".repeat(10) })
    ottomanRecognizer.ready = false

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.EMPTY, page.origin)
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  @Test
  fun layerTheAppWroteFromAScanIsKeptWithoutTheGate() {
    // The app's own reading of a scan, corrected in review, lies over the page image.
    ottomanTextPage(0, imageCoverage = 0.95f)
    val source = source(List(1) { A4 }, authoritative = true, ottoman = ottomanReader())

    val page = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertNull(page.gate)
    assertTrue(ottomanRecognizer.calls.isEmpty())
    assertEquals(3, page.lines.size)
  }

  /**
   * A body set in an Arabic font without a ToUnicode map: MuPDF writes every glyph as U+FFFD and
   * reports the glyphs' own ids, here eleven different letter forms.
   */
  private fun unmappedBodyLines(): List<RawLine> =
    listOf(
      "\uFFFD\uFFFD\uFFFD\uFFFD \uFFFD\uFFFD\uFFFD\uFFFD\uFFFD \uFFFD\uFFFD",
      "\uFFFD\uFFFD\uFFFD \uFFFD\uFFFD\uFFFD\uFFFD \uFFFD\uFFFD\uFFFD\uFFFD",
    )
      .mapIndexed { n, text -> line(text, y = 200f + n * 14f).copy(unmappedGlyphs = if (n == 0) (3..9).toList() else (8..13).toList()) }

  @Test
  fun bodyOfReplacementCharactersFromAFontWithoutAMapIsReadFromTheImage() {
    engine.layouts[0] = layout(0, unmappedBodyLines())

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertTrue(page.gate!!.emptyLayer)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun bodyOfReplacementCharactersUnderALatinRunningHeadIsReadFromTheImage() {
    for (i in 0 until 3) {
      engine.layouts[i] = layout(i, listOf(line("MECELLE-I AHKAM-I ADLIYYE", y = 40f)) + unmappedBodyLines())
    }

    val page = pageText(source(List(3) { A4 }, ottoman = ottomanReader()), 1, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertTrue(page.gate!!.emptyLayer)
  }

  @Test
  fun frameOfOneUnmappedGlyphStaysAnEmptyPage() {
    // Forty copies of one ornament glyph: U+FFFD of a single source glyph is no lost text.
    engine.layouts[0] = layout(0, List(4) { n -> line("\uFFFD".repeat(10), y = 100f + n * 100f).copy(unmappedGlyphs = listOf(7)) })
    ottomanRecognizer.ready = false

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.EMPTY, page.origin)
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  @Test
  fun asciiLayerOfALegacyArabicFontGoesToTheGate() {
    // Typeset Ottoman in a font keyed on ASCII codes, without a ToUnicode map.
    ottomanTextPage(0, List(5) { "lAn lwlmdgndn sbb wjwdy" })

    val page = pageText(source(List(1) { A4 }, ottoman = ottomanReader()), 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(false, page.gate!!.passed)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun cachedLatinRowThatIsNoLatinTextIsReadAgain() {
    ottomanTextPage(0, listOf("Bu kitap Namık Kemal'in İntibâh romanının ilk baskısından aktarılmıştır."))
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    assertNull(pageText(source, 0, AppLanguages.OTTOMAN).gate)
    // A row an earlier gate kept as Latin text, though its letters are the codes of an Arabic font.
    ottomanTextPage(0, List(5) { "lAn lwlmdgndn sbb wjwdy" })
    runBlocking {
      val row = dao.get(BOOK, 0)!!
      val kept = Json.decodeFromString(PageText.serializer(), row.json)
      val gibberish = kept.copy(lines = List(5) { kept.lines.single().copy(text = "lAn lwlmdgndn sbb wjwdy") })
      dao.upsert(row.copy(json = Json.encodeToString(PageText.serializer(), gibberish)))
    }

    val page = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun latinReadingOfAScanTheAppWroteGoesToTheGateInOttoman() {
    // The Latin recognizer's reading of an Ottoman page the user scanned, before the book was set to Ottoman.
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.95f)
    val source = source(List(1) { A4 }, authoritative = true, ottoman = ottomanReader())

    val page = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals(false, page.gate!!.passed)
    assertEquals(1, ottomanRecognizer.calls.size)
  }

  @Test
  fun latinTextTheReaderWroteOnAScanStaysInOttoman() {
    // A Latin transcription the reader typed in review, written over the page image.
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.95f)
    val source = source(List(1) { A4 }, authoritative = true, ottoman = ottomanReader(), readerLayer = { it == 0 })

    val page = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertNull(page.gate)
    assertTrue(ottomanRecognizer.calls.isEmpty())
    // A cached row of that page is kept when read again.
    val again = source(List(1) { A4 }, authoritative = true, ottoman = ottomanReader(), readerLayer = { it == 0 })
    assertEquals(PageOrigin.TEXT, pageText(again, 0, AppLanguages.OTTOMAN).origin)
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  @Test
  fun cachedLatinReadingOfAScanTheAppWroteIsReadAgainInOttoman() {
    ottomanTextPage(0, imageCoverage = 0.95f)
    val source = source(List(1) { A4 }, authoritative = true, ottoman = ottomanReader())
    assertNull(pageText(source, 0, AppLanguages.OTTOMAN).gate)
    runBlocking {
      val row = dao.get(BOOK, 0)!!
      val kept = Json.decodeFromString(PageText.serializer(), row.json)
      val latin = kept.copy(lines = kept.lines.map { it.copy(text = "Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür.") })
      dao.upsert(row.copy(json = Json.encodeToString(PageText.serializer(), latin)))
    }
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.95f)

    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
  }

  @Test
  fun recognizeAgainOnASoundLayerCanReturnToTheLayer() {
    ottomanTextPage(0)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    assertFalse(pageText(source, 0, AppLanguages.OTTOMAN).readOnRequest)

    runBlocking { source.recognizeAgain(0) }
    val forced = pageText(source, 0, AppLanguages.OTTOMAN)
    assertEquals(PageOrigin.OCR, forced.origin)
    assertTrue(forced.readOnRequest)

    runBlocking { source.readFromLayer(0) }
    val back = pageText(source, 0, AppLanguages.OTTOMAN)
    assertEquals(PageOrigin.TEXT, back.origin)
    assertTrue(back.gate!!.passed)
    assertFalse(back.readOnRequest)
  }

  @Test
  fun readFromLayerReplacesARecognizeAgainReadingWithTheTrustedLayer() {
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.9f)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    runBlocking { source.recognizeAgain(0) }
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)

    trustTextLayer = true
    runBlocking { source.readFromLayer(0) }
    val page = pageText(source, 0, AppLanguages.OTTOMAN)

    assertEquals(PageOrigin.TEXT, page.origin)
    assertEquals(false, page.gate!!.passed)
    assertEquals(2, ottomanRecognizer.calls.size)
  }

  @Test
  fun readFromLayerCancelsAPendingRecognizeAgainRequest() {
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.9f)
    trustTextLayer = true
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    runBlocking {
      source.recognizeAgain(0)
      source.readFromLayer(0)
    }

    assertEquals(PageOrigin.TEXT, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  @Test
  fun trustChoiceChangesCachedOttomanPage() {
    ottomanTextPage(0, listOf("Devlet-i Aliyye hiçbir zaman ayrılmaz bir bütündür ve okunur."), imageCoverage = 0.9f)
    val source = source(List(1) { A4 }, ottoman = ottomanReader())
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)

    trustTextLayer = true
    assertEquals(PageOrigin.TEXT, pageText(source, 0, AppLanguages.OTTOMAN).origin)

    trustTextLayer = false
    assertEquals(PageOrigin.OCR, pageText(source, 0, AppLanguages.OTTOMAN).origin)
    assertEquals(2, ottomanRecognizer.calls.size)
  }

  @Test
  fun nonOttomanBookUnchanged() {
    val other = "book-2"
    runBlocking { db.bookDao().insert(BookEntity(other, "Kitap", "$other.pdf", "sha-2", 1, 5, 0, null, null)) }
    textBook(2)
    engine.layouts[2] = layout(2, emptyList(), imageCoverage = 0.95f, imagePxPerPt = 300f / 72f)
    engine.ocrResult = { ocrLines() }

    fun run(
      bookId: String,
      ottoman: OttomanPageReader?,
    ): List<Any> {
      engine.layoutCalls.clear()
      engine.ocrCalls.clear()
      val source = source(List(3) { A4 }, ottoman = ottoman, bookId = bookId)
      val texts = listOf(pageText(source, 0, "tr"), pageText(source, 2, "de"), pageText(source, 0, "tr"), pageText(source, 1, null))
      return listOf(engine.layoutCalls.toList(), engine.ocrCalls.toList(), texts)
    }

    val without = run(BOOK, null)
    val with = run(other, ottomanReader())

    assertEquals(without, with)
    assertTrue(ottomanRecognizer.calls.isEmpty())
  }

  private companion object {
    const val BOOK = "book-1"
    const val AWAIT_MS = 5_000L
    val A4 = PdfPageSize(595f, 842f)
  }

  @Test
  fun pageWhoseFontLosesLettersIsMarkedDamaged() {
    // A broken font map turns "j" into U+FFFD: "skończonej uroczystości".
    val damaged = "skończone\uFFFDuroczystości, ponieważ zakładniczki nie można było uważa\uFFFD"
    engine.layouts[0] = layout(0, List(6) { line(damaged, y = 100f + it * 14f) })
    engine.layouts[1] = layout(1, listOf(line("Bu sayfa okunacak kadar uzun bir metin taşıyor.\uFFFD")))
    val source = source(List(2) { A4 })
    assertTrue(pageText(source, 0, "pl").textDamaged)
    assertFalse(pageText(source, 1, "pl").textDamaged)
  }
}
