package dev.davidv.translator.library.translate

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.ottoman.GateResult
import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OtaMeaning
import dev.davidv.translator.library.ottoman.OtaPageLayers
import dev.davidv.translator.library.ottoman.OtaSegmentView
import dev.davidv.translator.library.ottoman.OtaWordMark
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.ottoman.OttomanPageOcr
import dev.davidv.translator.library.ottoman.OttomanPane
import dev.davidv.translator.library.ottoman.OttomanPreferences
import dev.davidv.translator.library.ottoman.OttomanTextGate
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.FakeBookEngine
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.text.TranslationFailedException
import dev.davidv.translator.library.text.WordLevelSpan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.LexEntryView
import uniffi.bindings.Origin
import uniffi.bindings.OtaCandidate
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.OtaToken
import uniffi.bindings.QuoteKind
import uniffi.bindings.TextRange
import uniffi.bindings.WordLevel
import java.util.Collections

/**
 * The view model runs on a virtual main dispatcher, so the language timeout only fires when a
 * test advances time. Page text and translation work runs on real threads (Room, the heavy work
 * queue), so results are awaited with [awaitUntil], which alternates `runCurrent` with a short
 * real sleep and fails after [AWAIT_TIMEOUT_MS].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BookTextViewModelTest {
  private val scheduler = TestCoroutineScheduler()
  private lateinit var db: OkumaHaneDatabase
  private lateinit var engine: FakeBookEngine
  private lateinit var repository: TranslationRepository
  private lateinit var access: FakeAccess
  private val stores = mutableListOf<ViewModelStore>()
  private var qualityInstalled = false
  private var ocrEngineReady = true
  private var qualityEnqueued = 0

  @Volatile private var ottomanOcrMissing = false

  @Volatile private var ottomanOcrEnqueued = 0
  private val packChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  private val promptDone = HashSet<String>()
  private val ottomanNoteShown = HashSet<String>()
  private val packs = FakePacks()

  /** Offers what [offers] lists and reports [progress] for every started offer. */
  private class FakePacks : PanePacks {
    val offers = HashMap<Pair<MissingPackKind, String>, PackOffer>()
    val started: MutableList<PackOffer> = Collections.synchronizedList(mutableListOf())
    val cancelled: MutableList<PackOffer> = Collections.synchronizedList(mutableListOf())
    val progress = MutableStateFlow<PackProgress>(PackProgress.Running(0f))

    override fun offer(
      kind: MissingPackKind,
      sourceLanguage: String,
    ): PackOffer? = offers[kind to sourceLanguage]

    override fun start(offer: PackOffer) {
      progress.value = PackProgress.Running(0f)
      started += offer
    }

    override fun cancel(offer: PackOffer) {
      cancelled += offer
    }

    override fun progress(offer: PackOffer): Flow<PackProgress> = progress
  }

  private inner class FakeAccess : BookTextAccess {
    val pages = HashMap<Int, PageText>()
    val pageCalls: MutableList<Pair<Int, Int>> = Collections.synchronizedList(mutableListOf())
    var pageFailure: (Int) -> Exception? = { null }
    var detected = BookLanguage("en", true)
    var languageGate: CompletableDeferred<Unit>? = null
    var languageFailure: Exception? = null

    val recognizedAgain: MutableList<Int> = Collections.synchronizedList(mutableListOf())

    @Volatile var trusted = false

    /** When set, reading page [ocrPage] reports the OCR stage and waits for this gate. */
    var ocrGate: CompletableDeferred<Unit>? = null
    var ocrPage = -1

    private val pipeline =
      PagePipeline(
        pageCount = PAGES,
        pageText = { page, language, priority, onStage -> readPage(page, language, priority, onStage) },
        cachedTranslations = { segments, language -> repository.cached(BOOK, segments, language) },
        translations = { segments, language, priority -> repository.translations(BOOK, segments, language, priority) },
      )

    override suspend fun pageSegments(
      pageIndex: Int,
      languageCode: String,
      priority: Int,
      onStage: (PageStage) -> Unit,
    ): PageSegments = pipeline.pageSegments(pageIndex, languageCode, priority, onStage)

    override suspend fun translatedPageSegments(
      segments: List<Segment>,
      languageCode: String,
      priority: Int,
      onCached: (List<TranslatedSegment?>) -> Unit,
    ): List<TranslatedSegment> = pipeline.translatedPageSegments(segments, languageCode, priority, onCached)

    private suspend fun readPage(
      pageIndex: Int,
      language: String?,
      priority: Int,
      onStage: (PageStage) -> Unit,
    ): PageText {
      pageCalls += pageIndex to priority
      pageFailure(pageIndex)?.let { throw it }
      if (pageIndex == ocrPage) {
        onStage(PageStage.OCR)
        ocrGate?.await()
      }
      return pages[pageIndex] ?: PageText(pageIndex, PageOrigin.EMPTY, emptyList(), emptyList())
    }

    /** Pages handed to [setTrustTextLayer] to be read under the new choice. */
    val trustPages: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    var recognizeFailure: Exception? = null

    override suspend fun recognizeAgain(pageIndex: Int) {
      recognizeFailure?.let { throw it }
      recognizedAgain += pageIndex
    }

    override suspend fun setTrustTextLayer(
      trust: Boolean,
      pageIndex: Int,
    ) {
      trusted = trust
      trustPages += pageIndex
    }

    override suspend fun trustsTextLayer(): Boolean {
      trustReads.incrementAndGet()
      return trusted
    }

    /** What each page alone reads as for [pageLanguage]; the probed pages in order. */
    val pageLanguages = HashMap<Int, String>()
    val probedPages: MutableList<Int> = Collections.synchronizedList(mutableListOf())

    override suspend fun pageLanguage(pageIndex: Int): String? {
      probedPages += pageIndex
      return pageLanguages[pageIndex]
    }

    /** Pages handed to [readFromLayer]. */
    val layerPages: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    val trustReads = java.util.concurrent.atomic.AtomicInteger()

    override suspend fun readFromLayer(pageIndex: Int) {
      layerPages += pageIndex
    }

    override suspend fun language(): BookLanguage {
      languageGate?.await()
      languageFailure?.let { throw it }
      val row = db.bookSettingsDao().get(BOOK)
      return if (row?.sourceLanguage != null) BookLanguage(row.sourceLanguage, row.translate) else detected
    }

    override suspend fun setLanguage(
      code: String,
      translate: Boolean,
    ) {
      BookLanguageResolver(db.bookSettingsDao(), { _, _ -> error("not sampled") }, { null }, { CATALOG })
        .setChoice(BOOK, code, translate)
    }
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher(scheduler))
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    engine = FakeBookEngine().apply { pairs = setOf("en" to "tr") }
    repository = TranslationRepository(db.segmentTranslationDao(), engine, HeavyWorkQueue(Dispatchers.IO), Dispatchers.IO)
    access = FakeAccess()
    runBlocking { db.bookDao().insert(BookEntity(BOOK, "Kitap", "$BOOK.pdf", "sha", 1, PAGES, 0, null, null)) }
  }

  @After
  fun tearDown() {
    engine.translationGate?.complete(Unit)
    access.languageGate?.complete(Unit)
    access.ocrGate?.complete(Unit)
    stores.forEach { it.clear() }
    // Cancelled work finishing on real threads still resumes on the main dispatcher; it is
    // drained before the dispatcher is reset.
    repeat(DRAIN_ROUNDS) {
      scheduler.runCurrent()
      Thread.sleep(POLL_MS)
    }
    Dispatchers.resetMain()
    db.close()
  }

  private fun viewModel(
    saved: SavedStateHandle = SavedStateHandle(),
    initialPage: Int = 0,
    ottoman: OttomanPane? = null,
    ottomanPreferences: OttomanPreferences? = null,
    madeByScanner: Boolean = false,
  ): BookTextViewModel {
    val store = ViewModelStore().also { stores += it }
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          BookTextViewModel(
            bookId = BOOK,
            pageCount = PAGES,
            initialPage = initialPage,
            text = access,
            settingsDao = db.bookSettingsDao(),
            enqueueOcrQualityPack = { qualityEnqueued++ },
            ocrQualityInstalled = { qualityInstalled },
            ocrEngineReady = { ocrEngineReady },
            ocrPromptDone = { BOOK in promptDone },
            markOcrPromptDone = { promptDone += BOOK },
            savedStateHandle = saved,
            packChanges = packChanges,
            packs = packs,
            ioDispatcher = Dispatchers.IO,
            ottomanNoteShown = { BOOK in ottomanNoteShown },
            markOttomanNoteShown = { ottomanNoteShown += BOOK },
            ottomanOcrMissing = { ottomanOcrMissing },
            enqueueOttomanOcrPack = { ottomanOcrEnqueued++ },
            quoteKind = { text -> if (text.startsWith("الحمد")) QuoteKind.ARABIC else QuoteKind.NONE },
            ottoman = ottoman,
            ottomanPreferences = ottomanPreferences,
            madeByScanner = { madeByScanner },
          ) as T
      }
    return ViewModelProvider(store, factory)[BookTextViewModel::class.java]
  }

  private fun awaitUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
    while (true) {
      scheduler.runCurrent()
      if (condition()) return
      check(System.currentTimeMillis() < deadline) { "condition not met in time" }
      Thread.sleep(POLL_MS)
    }
  }

  private fun BookTextViewModel.awaitReady(page: Int): PaneState.Ready {
    awaitUntil { (pane.value as? PaneState.Ready)?.let { it.pageIndex == page && !it.translating } == true }
    return pane.value as PaneState.Ready
  }

  private fun BookTextViewModel.awaitPane(expected: PaneState) {
    awaitUntil { pane.value == expected }
  }

  /** Stores the pane beside the page for the book, so a Turkish book's pane is on screen too. */
  private fun storePaneShown() {
    runBlocking { db.bookSettingsDao().upsert(BookSettingsEntity(BOOK, null, false, viewMode = ViewMode.BOTH.name)) }
  }

  /** Lets queued main-thread work and real-thread work run for a while. */
  private fun settle() {
    repeat(DRAIN_ROUNDS) {
      scheduler.runCurrent()
      Thread.sleep(POLL_MS)
    }
  }

  /** A line of [text] in row [row], 6 pt per character. */
  private fun line(
    text: String,
    row: Int,
  ): TextLine {
    val top = 72f + row * 20f
    val x0 = text.indices.map { 72f + it * 6f }
    return TextLine(text, PdfRect(72f, top, 72f + text.length * 6f, top + 12f), 10f, top + 10f, 0, x0, x0.map { it + 6f })
  }

  /** A one-paragraph page of [lines]. */
  private fun page(
    index: Int,
    vararg lines: String,
    origin: PageOrigin = PageOrigin.TEXT,
    trusted: Boolean = true,
    ocrRecommended: Boolean = false,
  ) = PageText(
    index,
    origin,
    lines.mapIndexed { row, text -> line(text, row) },
    emptyList(),
    geometryTrusted = trusted,
    ocrRecommended = ocrRecommended,
  )

  /** Pages 0 until [count], each with two sentences of its own. */
  private fun book(count: Int = PAGES) {
    for (i in 0 until count) access.pages[i] = page(i, "Page $i one. Page $i two.")
  }

  @Test
  fun readyWithTranslationsForVisiblePage() {
    book()
    val vm = viewModel()

    val ready = vm.awaitReady(0)
    assertEquals(listOf("p0:s0", "p0:s1"), ready.segments.map { it.id })
    assertEquals(listOf("Page 0 one.", "Page 0 two."), ready.segments.map { it.source })
    assertEquals(listOf("tr:Page 0 one.", "tr:Page 0 two."), ready.segments.map { it.translation })
    assertTrue(ready.segments.all { it.status == TranslationStatus.TRANSLATED })
    assertFalse(ready.ocrQualityLow)
    assertEquals(BookTextSettings("en", true, ViewMode.BOTH), vm.settings.value)
  }

  @Test
  fun visiblePageIsReadFirstAtVisiblePriority() {
    book()
    val vm = viewModel()
    vm.showPanePage(5)
    vm.awaitReady(5)

    val visible = access.pageCalls.filter { it.second == HeavyWorkQueue.PRIORITY_VISIBLE_PAGE }.map { it.first }
    assertEquals(listOf(5, 6, 4, 3), visible.takeLast(4))
  }

  @Test
  fun turkishBookNeverCallsTranslation() {
    book()
    access.detected = BookLanguage("tr", false)
    val vm = viewModel()
    awaitUntil { vm.settings.value != null }
    assertEquals(ViewMode.ORIGINAL, vm.settings.value?.viewMode)

    vm.setViewMode(ViewMode.PANE)
    val ready = vm.awaitReady(0)
    assertTrue(ready.segments.all { it.translation == null && it.status == null })
    // The prefetch of page 2 reads its window up to page 3.
    awaitUntil { access.pageCalls.any { it == 3 to HeavyWorkQueue.PRIORITY_PREFETCH } }
    assertTrue(engine.translateCalls.isEmpty())
  }

  @Test
  fun hiddenPaneQueuesNoPageWorkUntilItIsShown() {
    book()
    access.ocrPage = 0
    runBlocking { db.bookSettingsDao().upsert(BookSettingsEntity(BOOK, null, false, viewMode = ViewMode.ORIGINAL.name)) }
    val vm = viewModel()
    awaitUntil { vm.settings.value != null }
    vm.onReaderPage(3)
    settle()
    assertEquals(BookTextSettings("en", true, ViewMode.ORIGINAL), vm.settings.value)
    assertTrue("hidden pane read ${access.pageCalls}", access.pageCalls.isEmpty())
    assertTrue(engine.translateCalls.isEmpty())

    vm.setViewMode(ViewMode.BOTH)
    vm.awaitReady(3)
    assertEquals(3 to HeavyWorkQueue.PRIORITY_VISIBLE_PAGE, access.pageCalls.first())

    // Hiding it again stops the plan; moving the reader then queues nothing.
    vm.setViewMode(ViewMode.ORIGINAL)
    settle()
    val calls = access.pageCalls.size
    vm.onReaderPage(12)
    settle()
    assertEquals(calls, access.pageCalls.size)
  }

  @Test
  fun paneStartsOnTheReadersInitialPage() {
    book()
    val vm = viewModel(initialPage = 7)
    assertEquals(7, vm.panePage.value)

    vm.awaitReady(7)
    vm.onReaderPage(7)
    assertEquals(7, vm.panePage.value)
    assertTrue(access.pageCalls.none { it == 0 to HeavyWorkQueue.PRIORITY_VISIBLE_PAGE })
  }

  @Test
  fun prefetchesNextTwoPagesAfterVisible() {
    book()
    val vm = viewModel()
    vm.awaitReady(0)

    awaitUntil { engine.translateCalls.size == 3 }
    assertEquals(listOf("Page 0 one.", "Page 0 two."), engine.translateCalls[0])
    assertEquals(listOf("Page 1 one.", "Page 1 two."), engine.translateCalls[1])
    assertEquals(listOf("Page 2 one.", "Page 2 two."), engine.translateCalls[2])
    awaitUntil { runBlocking { db.segmentTranslationDao().find(BOOK, 2, "en>tr", engine.version).size == 2 } }
    assertTrue(access.pageCalls.contains(3 to HeavyWorkQueue.PRIORITY_PREFETCH))

    // A prefetched page is shown without another engine call.
    vm.showPanePage(1)
    assertEquals(listOf("tr:Page 1 one.", "tr:Page 1 two."), vm.awaitReady(1).segments.map { it.translation })
    assertEquals(3, engine.translateCalls.size)
  }

  @Test
  fun rapidPageChangesShowOnlyCurrentPage() {
    book()
    engine.translationGate = CompletableDeferred()
    val vm = viewModel()
    val seen = Collections.synchronizedList(mutableListOf<Pair<PaneState, Int>>())
    val collector = CoroutineScope(Dispatchers.Unconfined)
    collector.launch { vm.pane.collect { seen += it to vm.panePage.value } }
    awaitUntil { engine.translateCalls.size == 1 }

    for (page in 1..19) {
      vm.onReaderPage(page)
      scheduler.runCurrent()
    }
    engine.translationGate?.complete(Unit)

    val ready = vm.awaitReady(19)
    assertEquals(listOf("tr:Page 19 one.", "tr:Page 19 two."), ready.segments.map { it.translation })
    // The prefetched pages 20 and 21 finish later and must not replace page 19.
    awaitUntil { engine.translateCalls.any { "Page 21 one." in it } && engine.translationGate?.isCompleted == true }
    awaitUntil { runBlocking { db.segmentTranslationDao().find(BOOK, 21, "en>tr", engine.version).isNotEmpty() } }
    scheduler.runCurrent()
    assertEquals(ready, vm.pane.value)
    collector.cancel()
    val wrong = seen.filter { (state, page) -> state.pageIndex() != null && state.pageIndex() != page }
    assertTrue("emitted for another page: $wrong", wrong.isEmpty())
    assertEquals(19, vm.panePage.value)
  }

  @Test
  fun missingPairShowsMissingPack() {
    book()
    engine.pairs = emptySet()
    val vm = viewModel()

    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))
    assertTrue(engine.translateCalls.isEmpty())
  }

  @Test
  fun missingOcrShowsMissingPack() {
    book()
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "en") else null }
    val vm = viewModel()

    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "en"))
  }

  @Test
  fun scannedBookWithoutOcrShowsMissingPackWhileLanguageIsUnknown() {
    book()
    access.languageFailure = MissingPackException(MissingPackKind.OCR, null)
    val vm = viewModel()

    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, null))
  }

  /**
   * A book the scanner made is in Turkish, so its "Download pack" offers the Turkish OCR pack at
   * once instead of the whole language list, even before its language is known.
   */
  @Test
  fun scannerBookWithoutOcrIsOfferedTheTurkishOcrPack() {
    book()
    access.languageFailure = MissingPackException(MissingPackKind.OCR, null)
    val turkish = PackOffer(MissingPackKind.OCR, "tr", listOf(PackPart("tr", 8_100_000)))
    packs.offers[MissingPackKind.OCR to "tr"] = turkish
    ocrEngineReady = false
    val vm = viewModel(madeByScanner = true)
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, null))

    vm.downloadOcrPack()
    awaitUntil { vm.packDownload.value == PackDownload.Confirm(turkish) }
    assertNull(runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } })
  }

  /** An imported book of unknown language still opens the language list for its OCR pack. */
  @Test
  fun importedBookOfUnknownLanguageOpensTheLanguageListForOcr() {
    book()
    access.languageFailure = MissingPackException(MissingPackKind.OCR, null)
    packs.offers[MissingPackKind.OCR to "tr"] = PackOffer(MissingPackKind.OCR, "tr", listOf(PackPart("tr", 8_100_000)))
    ocrEngineReady = false
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, null))

    vm.downloadOcrPack()
    awaitUntil { runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } } != null }
  }

  @Test
  fun translationErrorShowsOriginals() {
    book()
    engine.failTranslationWith = TranslationFailedException("engine stopped")
    val vm = viewModel()

    awaitUntil { vm.pane.value is PaneState.Failed }
    val failed = vm.pane.value as PaneState.Failed
    assertEquals(0, failed.pageIndex)
    assertEquals(FailedStep.TRANSLATION, failed.step)
    assertEquals(FailureReason.TRANSLATION_FAILED, failed.reason)
    assertEquals(listOf("Page 0 one.", "Page 0 two."), failed.segments.map { it.source })
    assertTrue(failed.segments.all { it.translation == null })
  }

  @Test
  fun failedSegmentShowsOriginalAndSuspectKeepsTranslation() {
    access.pages[0] = page(0, "Born in 1975. Bad one.")
    // The number is lost on the first try and, as the placeholder "[1]", on the second.
    engine.translate = { if (it == "Bad one.") throw TranslationFailedException("bad") else "tr:${it.replace("1975", "").replace(" [1]", "")}" }
    val vm = viewModel()

    val segments = vm.awaitReady(0).segments
    assertEquals(TranslationStatus.SUSPECT, segments[0].status)
    assertEquals("tr:Born in.", segments[0].translation)
    assertEquals(TranslationStatus.FAILED, segments[1].status)
    assertNull(segments[1].translation)
    assertEquals("Bad one.", segments[1].source)
  }

  @Test
  fun pageTextErrorShowsItsReasonWithoutExceptionText() {
    book()
    access.pageFailure = { if (it == 0) PageExtractionException("PDF is password protected", reason = FailureReason.PASSWORD) else null }
    val vm = viewModel()

    vm.awaitPane(PaneState.Failed(0, FailureReason.PASSWORD, emptyList()))
    assertEquals(FailedStep.PAGE_TEXT, (vm.pane.value as PaneState.Failed).step)
  }

  @Test
  fun ocrThatRanOutOfTimeIsRetryableAndAFailedReadIsNot() {
    book()
    access.pageFailure = {
      when (it) {
        0 -> PageExtractionException("OCR took longer than 1 ms", reason = FailureReason.OCR_FAILED, timedOut = true)
        5 -> PageExtractionException("OCR failed", reason = FailureReason.OCR_FAILED)
        else -> null
      }
    }
    val vm = viewModel()

    vm.awaitPane(PaneState.Failed(0, FailureReason.OCR_FAILED, emptyList(), retryable = true))
    vm.showPanePage(5)
    vm.awaitPane(PaneState.Failed(5, FailureReason.OCR_FAILED, emptyList(), retryable = false))
  }

  @Test
  fun pageTheSegmenterCannotSplitFailsAloneWithAnInternalReason() {
    book()
    // Character edges that do not cover the text make the segmenter throw.
    access.pages[5] = page(5, "Page 5 one.").let { it.copy(lines = it.lines.map { line -> line.copy(charX0 = emptyList()) }) }
    val vm = viewModel()
    vm.awaitReady(0)

    vm.showPanePage(5)
    vm.awaitPane(PaneState.Failed(5, FailureReason.INTERNAL, emptyList()))

    vm.showPanePage(10)
    vm.awaitReady(10)
  }

  @Test
  fun emptyPageState() {
    book()
    access.pages.remove(0)
    val vm = viewModel()

    vm.awaitPane(PaneState.EmptyPage(0))
  }

  @Test
  fun unknownLanguageState() {
    book()
    access.detected = BookLanguage(null, false)
    val vm = viewModel()

    vm.awaitPane(PaneState.LanguageUnknown)
    assertEquals(BookTextSettings(null, false, ViewMode.BOTH), vm.settings.value)
    assertTrue(access.pageCalls.isEmpty())
  }

  @Test
  fun slowDetectionStaysDetectingUntilTheResultArrives() {
    book()
    access.languageGate = CompletableDeferred()
    val vm = viewModel()
    awaitUntil { vm.pane.value == PaneState.Loading(0, LoadingStage.LANGUAGE) }

    scheduler.advanceTimeBy(SLOW_DETECTION_MS)
    scheduler.runCurrent()
    assertEquals(PaneState.Loading(0, LoadingStage.LANGUAGE), vm.pane.value)

    access.languageGate?.complete(Unit)
    vm.awaitReady(0)
  }

  @Test
  fun slowUnknownLanguageIsShownOnlyWhenDetectionEnds() {
    book()
    access.detected = BookLanguage(null, false)
    access.languageGate = CompletableDeferred()
    val vm = viewModel()
    awaitUntil { vm.pane.value == PaneState.Loading(0, LoadingStage.LANGUAGE) }

    scheduler.advanceTimeBy(SLOW_DETECTION_MS)
    scheduler.runCurrent()
    assertEquals(PaneState.Loading(0, LoadingStage.LANGUAGE), vm.pane.value)

    access.languageGate?.complete(Unit)
    vm.awaitPane(PaneState.LanguageUnknown)
  }

  @Test
  fun panePageIndependentUntilReaderMoves() {
    book()
    val vm = viewModel()
    vm.showPanePage(5)
    assertEquals(5, vm.panePage.value)
    vm.awaitReady(5)

    vm.onReaderPage(2)
    assertEquals(2, vm.panePage.value)
    vm.awaitReady(2)

    vm.showPanePage(99)
    assertEquals(PAGES - 1, vm.panePage.value)
    vm.showPanePage(-3)
    assertEquals(0, vm.panePage.value)
  }

  @Test
  fun repeatedReaderPageKeepsThePaneWhereTheUserMovedIt() {
    book()
    val saved = SavedStateHandle()
    val vm = viewModel(saved)
    vm.onReaderPage(3)
    vm.showPanePage(4)

    vm.onReaderPage(3)
    assertEquals(4, vm.panePage.value)

    // A screen recreated over the same state reports the reader page it already reported.
    val recreated = viewModel(saved)
    recreated.onReaderPage(3)
    assertEquals(4, recreated.panePage.value)

    vm.onReaderPage(5)
    assertEquals(5, vm.panePage.value)
  }

  @Test
  fun installedTranslationPackPreparesTheMissingPackPageAgain() {
    book()
    engine.pairs = emptySet()
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))

    engine.pairs = setOf("en" to "tr")
    packChanges.tryEmit(Unit)
    assertEquals(listOf("tr:Page 0 one.", "tr:Page 0 two."), vm.awaitReady(0).segments.map { it.translation })
  }

  @Test
  fun installedOcrPackResolvesTheLanguageAgain() {
    book()
    access.languageFailure = MissingPackException(MissingPackKind.OCR, null)
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, null))

    access.languageFailure = null
    packChanges.tryEmit(Unit)
    vm.awaitReady(0)
  }

  @Test
  fun selectionCarriesRectsOfAllSpans() {
    access.pages[0] = page(0, "Start here. The story goes on")
    access.pages[1] = page(1, "and ends here. Second.")
    access.pages[2] = page(2, "Another one starts")
    access.pages[3] = page(3, "and finishes. End.", trusted = false)
    val vm = viewModel()
    vm.awaitReady(0)

    vm.select("p0:s1")
    val selection = vm.selection.value!!
    assertEquals("p0:s1", selection.segmentId)
    assertEquals(setOf(0, 1), selection.rectsByPage.keys)
    assertTrue(selection.rectsByPage.values.all { it.isNotEmpty() })

    vm.showPanePage(2)
    vm.awaitReady(2)
    vm.select("p2:s0")
    assertEquals(setOf(2), vm.selection.value!!.rectsByPage.keys)

    vm.clearSelection()
    assertNull(vm.selection.value)
  }

  @Test
  fun crossPageSelectionStaysWhenItsOtherPageIsShown() {
    access.pages[2] = page(2, "Second page.")
    access.pages[3] = page(3, "Start here. The story goes on")
    access.pages[4] = page(4, "and ends here. Fourth.")
    access.pages[5] = page(5, "Fifth page.")
    val saved = SavedStateHandle()
    val vm = viewModel(saved)
    vm.showPanePage(4)
    vm.awaitReady(4)
    vm.select("p3:s1")
    val selected = vm.selection.value
    assertEquals(setOf(3, 4), selected?.rectsByPage?.keys)

    // Page 3 is not prepared yet; the sentence stays selected while it is.
    vm.showPanePage(3)
    assertTrue(vm.pane.value is PaneState.Loading)
    assertEquals(selected, vm.selection.value)

    vm.awaitReady(3)
    assertEquals(selected, vm.selection.value)
    assertEquals("p3:s1", saved.get<String>("selected"))
  }

  @Test
  fun selectionIsClearedWhenTheShownPageDoesNotHoldIt() {
    book()
    val saved = SavedStateHandle()
    val vm = viewModel(saved)
    vm.awaitReady(0)
    vm.select("p0:s0")

    vm.showPanePage(3)
    vm.awaitReady(3)
    assertNull(vm.selection.value)
    assertNull(saved.get<String>("selected"))

    // Coming back does not bring an earlier selection back.
    vm.showPanePage(0)
    vm.awaitReady(0)
    assertNull(vm.selection.value)
  }

  @Test
  fun crossPageSegmentHasTheSameKeyFromBothWindows() {
    access.pages[0] = page(0, "Start here. The story goes on")
    access.pages[1] = page(1, "and ends here. Second.")
    access.pages[2] = page(2, "Third page.")
    val vm = viewModel()
    val onZero = vm.awaitReady(0).segments.single { it.id == "p0:s1" }

    vm.showPanePage(1)
    val onOne = vm.awaitReady(1).segments.first()
    // paragraphIndex depends on the window and is not compared.
    assertEquals(onZero.copy(paragraphIndex = 0), onOne.copy(paragraphIndex = 0))
    assertEquals("The story goes on and ends here.", onOne.source)
    assertEquals(1, engine.translateCalls.flatten().count { it == onOne.source })
  }

  @Test
  fun sourceLanguageChoicePersistsAndRecomputes() {
    book()
    val vm = viewModel()
    vm.awaitReady(0)
    vm.setViewMode(ViewMode.BOTH)

    vm.setSourceLanguage("tr", false)
    awaitUntil { (vm.pane.value as? PaneState.Ready)?.segments?.all { it.translation == null } == true }
    val ready = vm.pane.value as PaneState.Ready
    assertFalse(ready.translating)
    val row = runBlocking { db.bookSettingsDao().get(BOOK) }!!
    assertEquals("tr", row.sourceLanguage)
    assertFalse(row.translate)
    assertEquals(BookTextSettings("tr", false, ViewMode.BOTH), vm.settings.value)
  }

  @Test
  fun viewModeIsStoredForTheBook() {
    book()
    val vm = viewModel()
    vm.awaitReady(0)

    vm.setViewMode(ViewMode.PANE)
    assertEquals(ViewMode.PANE, vm.settings.value?.viewMode)
    awaitUntil { runBlocking { db.bookSettingsDao().get(BOOK) }?.viewMode == "PANE" }

    val again = viewModel()
    again.awaitReady(0)
    assertEquals(ViewMode.PANE, again.settings.value?.viewMode)
  }

  @Test
  fun stayingOnPageHidesThePaneForThisOpeningOnly() {
    book()
    val vm = viewModel()
    vm.awaitReady(0)
    vm.setViewMode(ViewMode.PANE)
    awaitUntil { runBlocking { db.bookSettingsDao().get(BOOK) }?.viewMode == "PANE" }

    vm.hidePaneForSession()
    assertEquals(ViewMode.ORIGINAL, vm.settings.value?.viewMode)
    settle()
    assertEquals("PANE", runBlocking { db.bookSettingsDao().get(BOOK) }?.viewMode)

    val again = viewModel()
    again.awaitReady(0)
    assertEquals(ViewMode.PANE, again.settings.value?.viewMode)
  }

  @Test
  fun ocrQualityLowWhenTurkishScanWithoutPack() {
    storePaneShown()
    access.detected = BookLanguage("tr", false)
    access.pages[0] = page(0, "Taranmış bir sayfa.", origin = PageOrigin.OCR)
    access.pages[1] = page(1, "Metin katmanlı sayfa.")
    val vm = viewModel()
    assertTrue(vm.awaitReady(0).ocrQualityLow)
    vm.showPanePage(1)
    assertFalse(vm.awaitReady(1).ocrQualityLow)

    qualityInstalled = true
    val withPack = viewModel()
    assertFalse(withPack.awaitReady(0).ocrQualityLow)
  }

  @Test
  fun ocrSuggestionIsShownOncePerBook() {
    book()
    access.pages[1] = page(1, "Short layer.", ocrRecommended = true)
    val vm = viewModel()
    vm.awaitReady(0)
    assertTrue(vm.ocrPrompt.value)

    vm.dismissOcrPrompt()
    assertFalse(vm.ocrPrompt.value)
    assertEquals(setOf(BOOK), promptDone)

    val again = viewModel()
    again.awaitReady(0)
    assertFalse(again.ocrPrompt.value)
  }

  @Test
  fun detectedOttomanShowsNoteOncePerBook() {
    access.detected = BookLanguage("ota", true)
    val vm = viewModel()
    awaitUntil { vm.settings.value?.sourceLanguage == "ota" }
    assertTrue(vm.ottomanNote.value)
    assertEquals(setOf(BOOK), ottomanNoteShown)

    vm.dismissOttomanNote()
    assertFalse(vm.ottomanNote.value)

    stores.forEach { it.clear() }
    val again = viewModel()
    awaitUntil { again.settings.value?.sourceLanguage == "ota" }
    assertFalse(again.ottomanNote.value)
  }

  @Test
  fun hiddenPaneLeavesTheNoteForLater() {
    access.detected = BookLanguage("ota", true)
    runBlocking { db.bookSettingsDao().upsert(BookSettingsEntity(BOOK, null, false, viewMode = ViewMode.ORIGINAL.name)) }
    val vm = viewModel()
    awaitUntil { vm.settings.value?.sourceLanguage == "ota" }

    assertFalse(vm.ottomanNote.value)
    assertTrue(ottomanNoteShown.isEmpty())
  }

  @Test
  fun unknownLanguageSuggestsWhatThePanePageReadsAs() {
    access.detected = BookLanguage(null, false)
    access.pages[0] = ottomanOcrPage(0)
    access.pages[1] = ottomanOcrPage(1)
    access.pageLanguages[1] = "ota"
    val vm = viewModel()
    awaitUntil { vm.pane.value == PaneState.LanguageUnknown }
    awaitUntil { access.probedPages.contains(0) }
    settle()
    assertNull(vm.languageSuggestion.value)

    // Detection is tried again on the page the reader moves to.
    vm.showPanePage(1)
    awaitUntil { vm.languageSuggestion.value == "ota" }

    vm.useSuggestedLanguage()
    val ready = vm.awaitReady(1)
    assertTrue(ready.ota != null)
    assertEquals("ota", vm.settings.value?.sourceLanguage)
    assertEquals(ViewMode.BOTH, vm.settings.value?.viewMode)
    assertNull(vm.languageSuggestion.value)
  }

  @Test
  fun knownLanguageProbesNoPage() {
    book()
    val vm = viewModel()
    vm.awaitReady(0)
    vm.showPanePage(1)
    vm.awaitReady(1)
    settle()

    assertTrue(access.probedPages.isEmpty())
    assertNull(vm.languageSuggestion.value)
  }

  @Test
  fun chosenOttomanShowsNoNote() {
    access.detected = BookLanguage(null, false)
    val vm = viewModel()
    awaitUntil { vm.pane.value == PaneState.LanguageUnknown }

    vm.setSourceLanguage("ota", true)
    awaitUntil { vm.settings.value?.sourceLanguage == "ota" }

    assertFalse(vm.ottomanNote.value)
  }

  @Test
  fun choosingAnotherLanguageHidesTheNote() {
    access.detected = BookLanguage("ota", true)
    val vm = viewModel()
    awaitUntil { vm.ottomanNote.value }

    vm.setSourceLanguage("fa", true)
    awaitUntil { vm.settings.value?.sourceLanguage == "fa" }

    assertFalse(vm.ottomanNote.value)
  }

  @Test
  fun choosingAnotherLanguageLeavesNoNoteMark() {
    access.detected = BookLanguage(null, false)
    val vm = viewModel()
    awaitUntil { vm.pane.value == PaneState.LanguageUnknown }

    vm.setSourceLanguage("fa", true)
    awaitUntil { vm.settings.value?.sourceLanguage == "fa" }

    assertTrue(ottomanNoteShown.isEmpty())
  }

  /**
   * An Ottoman OCR page: one sentence of two words, the second marked CHECK, an Arabic quotation,
   * and a text layer the gate rejected.
   */
  private fun ottomanOcrPage(index: Int): PageText {
    val first = "بو کتاب گوزلدر."
    val second = "الحمد لله."
    return PageText(
      index,
      PageOrigin.OCR,
      listOf(line(first, 0), line(second, 1)),
      emptyList(),
      wordLevels = listOf(WordLevelSpan(0, 3, 7, "CHECK"), WordLevelSpan(1, 0, 5, "UNREADABLE")),
      gate = GateResult(arabicShare = 0.9f, badShare = 0.1f, lexiconHit = null, passed = false),
    )
  }

  @Test
  fun ottomanPageShowsItsOriginalWithMarksAndIsNotTranslated() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val vm = viewModel()

    val ready = vm.awaitReady(0)

    assertEquals(
      OtaPageInfo(recognized = true, checkWords = 2, gateRejected = true, layerKept = false, fallbackRecognizer = true),
      ready.ota,
    )
    val (sentence, quote) = ready.segments
    assertEquals(listOf(OtaWordMark(3, 7, WordLevel.CHECK)), sentence.ota?.originalMarks)
    assertEquals(QuoteKind.NONE, sentence.ota?.quote)
    assertEquals(QuoteKind.ARABIC, quote.ota?.quote)
    assertEquals(listOf(OtaWordMark(0, 5, WordLevel.UNREADABLE)), quote.ota?.originalMarks)
    assertTrue(ready.segments.all { it.translation == null })
    assertTrue(engine.translateCalls.isEmpty())
  }

  @Test
  fun ottomanBookAskingForTranslationOpensOnItsLayers() {
    access.detected = BookLanguage("ota", true)
    access.pages[0] = ottomanOcrPage(0)
    engine.pairs = setOf("ota" to "tr")
    val vm = viewModel()

    val ready = vm.awaitReady(0)
    settle()

    assertEquals(ViewMode.BOTH, vm.settings.value?.viewMode)
    assertEquals(false, vm.settings.value?.translate)
    assertTrue(ready.ota != null)
    assertTrue(engine.translateCalls.isEmpty())
  }

  @Test
  fun detectedOttomanBookOpensWithItsLayerPaneShown() {
    access.detected = BookLanguage("ota", false)
    access.pages[0] = ottomanOcrPage(0)
    val vm = viewModel()

    val ready = vm.awaitReady(0)

    assertEquals(ViewMode.BOTH, vm.settings.value?.viewMode)
    assertTrue(ready.ota != null)
  }

  @Test
  fun choosingOttomanShowsTheLayerPaneOfABookReadAsImages() {
    access.detected = BookLanguage(null, false)
    access.pages[0] = ottomanOcrPage(0)
    runBlocking { db.bookSettingsDao().upsert(BookSettingsEntity(BOOK, null, false, viewMode = ViewMode.ORIGINAL.name)) }
    val vm = viewModel()
    awaitUntil { vm.settings.value?.viewMode == ViewMode.ORIGINAL }

    vm.setSourceLanguage("ota", false)

    val ready = vm.awaitReady(0)
    assertEquals(ViewMode.BOTH, vm.settings.value?.viewMode)
    assertTrue(ready.ota != null)
    awaitUntil { runBlocking { db.bookSettingsDao().get(BOOK)?.viewMode } == ViewMode.BOTH.name }
  }

  /** A Latin layer that reads each sentence as "latin <n>" with every word a guess; counts its calls. */
  private class FakeOttomanPane : OttomanPane {
    var state = LexiconState.INSTALLED
    var layerCalls = 0
    val saved = ArrayList<Triple<String, String, Boolean>>()
    val savedLayers = ArrayList<OtaLayer>()
    val quotesOff = ArrayList<String>()
    var candidates = emptyList<OtaCandidate>()
    val lookups = ArrayList<OtaToken>()
    val lookupVersions = ArrayList<String?>()
    var meaning: OtaMeaning = OtaMeaning.NotFound(packMissing = false)
    var lookupError: Exception? = null
    val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override suspend fun layers(
      segments: List<Segment>,
      views: List<OtaSegmentView?>,
      window: List<PageText>,
    ): OtaPageLayers {
      layerCalls++
      val sentences =
        views.mapIndexed { i, view ->
          view?.let {
            val token = OtaToken(0u, 0u, 2u, "بو", candidates, 0u, OtaSource.RULE, OtaLevel.GUESS, WordLevel.OK)
            OtaSentence(listOf(token), "latin $i", listOf(TextRange(0u, 0u, 5u)), "modern $i", emptyList(), emptyList(), view.quote)
          }
        }
      return OtaPageLayers(sentences, lexiconMissing = state != LexiconState.INSTALLED, lexiconVersion = "lex-$state")
    }

    override suspend fun saveReading(
      segment: Segment,
      window: List<PageText>,
      token: OtaToken,
      layer: OtaLayer,
      text: String,
      everywhere: Boolean,
    ) {
      saved += Triple(segment.id, text, everywhere)
      savedLayers += layer
    }

    override suspend fun lookup(
      word: OtaToken,
      readWith: String?,
    ): OtaMeaning {
      lookups += word
      lookupVersions += readWith
      lookupError?.let { throw it }
      return meaning
    }

    override suspend fun setQuoteOff(
      segment: Segment,
      window: List<PageText>,
    ) {
      quotesOff += segment.id
    }

    var unmatched = 0

    override fun unmatchedFixes(pageIndex: Int): Int = unmatched

    override suspend fun lexiconState(): LexiconState = state

    override val lexiconReleased: Boolean = false

    override val changes: Flow<Unit> = events
  }

  @Test
  fun ottomanPageCarriesItsLatinLayerAndTheLayerChoiceIsStored() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    val vm = viewModel(ottoman = pane)

    val ready = vm.awaitReady(0)

    assertEquals("latin 0", ready.segments[0].ota?.layers?.latin)
    assertEquals(2, ready.ota?.guessWords)
    assertEquals(OtaLayer.LATN, vm.otaLayer.value)
    assertTrue(engine.translateCalls.isEmpty())

    vm.setOtaLayer(OtaLayer.MODERN)
    awaitUntil { runBlocking { db.bookSettingsDao().get(BOOK)?.otaLayer } == "MODERN" }
    // Switching the layer reads nothing again: every kept page carries all layers.
    assertEquals(1, pane.layerCalls)

    val again = viewModel(saved = SavedStateHandle(), ottoman = FakeOttomanPane())
    awaitUntil { again.otaLayer.value == OtaLayer.MODERN }
  }

  private fun ottomanPrefs(): OttomanPreferences {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val shared = context.getSharedPreferences("vm-ota-prefs", android.content.Context.MODE_PRIVATE)
    shared.edit().clear().commit()
    return OttomanPreferences(shared)
  }

  @Test
  fun bookWithoutAStoredLayerOpensInTheSettingsChoices() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val prefs = ottomanPrefs()
    prefs.defaultLayer = OtaLayer.MODERN
    prefs.stacked = true
    prefs.fontScale = 1.4f
    val vm = viewModel(ottoman = FakeOttomanPane(), ottomanPreferences = prefs)

    awaitUntil { vm.otaLayer.value == OtaLayer.MODERN && vm.otaStacked.value }
    assertEquals(1.4f, vm.otaFontScale.value, 0.0001f)

    // The layer chosen for the book beats the settings' default.
    vm.setOtaLayer(OtaLayer.ORIG)
    awaitUntil { runBlocking { db.bookSettingsDao().get(BOOK)?.otaLayer } == "ORIG" }
    val again = viewModel(saved = SavedStateHandle(), ottoman = FakeOttomanPane(), ottomanPreferences = prefs)
    awaitUntil { again.otaLayer.value == OtaLayer.ORIG }
  }

  @Test
  fun stackedChoiceIsKeptForEveryBook() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val prefs = ottomanPrefs()
    val vm = viewModel(ottoman = FakeOttomanPane(), ottomanPreferences = prefs)
    vm.awaitReady(0)

    vm.setOtaStacked(true)

    assertTrue(vm.otaStacked.value)
    awaitUntil { prefs.stacked }
  }

  @Test
  fun meaningCardAsksForTheTappedWordAndTellsAFailureApart() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    pane.candidates = listOf(OtaCandidate("bunlar", 1f, "bun", listOf("lar"), 7u))
    val entry = LexEntryView(listOf("bun"), emptyList(), Origin.TR, "", listOf("Vikisözlük"), false)
    pane.meaning = OtaMeaning.Found(listOf(entry), readAs = "bun")
    val vm = viewModel(ottoman = pane)
    val id = vm.awaitReady(0).segments[0].id

    val found = runBlocking { vm.otaMeaning(id, 0) }

    assertEquals(OtaMeaning.Found(listOf(entry), readAs = "bun"), found)
    assertEquals(listOf("بو"), pane.lookups.map { it.form })
    assertEquals(7u, pane.lookups.single().latin.single().lexId)
    // The lookup names the lexicon the page was read with, so a record id is never read in another.
    assertEquals(listOf<String?>("lex-INSTALLED"), pane.lookupVersions)
    // A token the sentence does not have asks nothing.
    assertEquals(OtaMeaning.Failed, runBlocking { vm.otaMeaning(id, 5) })
    assertEquals(1, pane.lookups.size)
    // A lookup that throws is a failure, not a word missing from the dictionary.
    pane.lookupError = IllegalStateException("native lookup failed")
    assertEquals(OtaMeaning.Failed, runBlocking { vm.otaMeaning(id, 0) })
  }

  @Test
  fun changedEquivalentIsSavedInTheModernLayerWhateverLayerIsShown() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    val vm = viewModel(ottoman = pane)
    val id = vm.awaitReady(0).segments[0].id
    assertEquals(OtaLayer.LATN, vm.otaLayer.value)

    vm.saveOtaReading(id, 0, "kitap", everywhere = false, layer = OtaLayer.MODERN)
    // A saved word reads the page again; the next word is corrected on the page read anew.
    awaitUntil { pane.savedLayers.size == 1 && pane.layerCalls >= 2 }
    vm.awaitReady(0)
    vm.saveOtaReading(id, 0, "bu", everywhere = false)
    awaitUntil { pane.savedLayers.size == 2 }

    assertEquals(listOf(OtaLayer.MODERN, OtaLayer.LATN), pane.savedLayers)
  }

  @Test
  fun ottomanPageReadByTheFallbackRecognizerSaysSo() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0).copy(ocrModel = OttomanPageOcr.OCR_MODEL_PREFIX + "strip-v1")
    access.pages[1] = ottomanOcrPage(1).copy(ocrModel = OttomanPageOcr.OCR_MODEL_PREFIX + OttomanPacks.KRAKEN_ID)
    val vm = viewModel()

    // The fallback note says the page is a low-quality machine reading, in place of the Kraken note.
    val fallback = vm.awaitReady(0).ota
    assertEquals(true, fallback?.fallbackRecognizer)
    assertEquals(false, fallback?.machineRead)

    vm.showPanePage(1)
    val kraken = vm.awaitReady(1).ota
    assertEquals(false, kraken?.fallbackRecognizer)
    assertEquals(true, kraken?.machineRead)
  }

  @Test
  fun textLayerOfABookTheScannerMadeIsAMachineReading() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = page(0, "بو کتاب گوزلدر.")
    val scanned = viewModel(madeByScanner = true).awaitReady(0).ota
    assertEquals(true, scanned?.machineRead)
    assertEquals(false, scanned?.recognized)

    stores.forEach { it.clear() }
    val imported = viewModel().awaitReady(0).ota
    assertEquals(false, imported?.machineRead)
  }

  @Test
  fun savedReadingKeepsThePageOnScreenWhileItIsReadAgain() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    val vm = viewModel(ottoman = pane)
    val id = vm.awaitReady(0).segments[0].id
    val seen = java.util.concurrent.CopyOnWriteArrayList<PaneState>()
    val watch = CoroutineScope(Dispatchers.Unconfined).launch { vm.pane.collect { seen += it } }

    vm.saveOtaReading(id, 0, "maksad", everywhere = true)
    awaitUntil { pane.layerCalls >= 2 && vm.pane.value is PaneState.Ready }
    settle()
    watch.cancel()

    // The pane never falls back to a loading state, so its list keeps the place the reader was at.
    assertTrue(seen.toString(), seen.none { it is PaneState.Loading })
  }

  @Test
  fun readingFixedWhileThePresentDayLayerIsShownIsSavedAsTheReading() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    val vm = viewModel(ottoman = pane)
    val id = vm.awaitReady(0).segments[0].id
    vm.setOtaLayer(OtaLayer.MODERN)

    // "Fix reading" names no layer: the reading is what the Latin layer shows, and the
    // present-day layer is made from it, so both layers show the fix.
    vm.saveOtaReading(id, 0, "maksad", everywhere = true)
    awaitUntil { pane.savedLayers.size == 1 }

    assertEquals(listOf(OtaLayer.LATN), pane.savedLayers)
  }

  @Test
  fun lexiconRemovedWhileOpenShowsThePackCardState() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    val vm = viewModel(ottoman = pane)
    assertEquals(LexiconState.INSTALLED, vm.awaitReady(0).ota?.lexicon)

    pane.state = LexiconState.MISSING
    pane.events.tryEmit(Unit)

    awaitUntil { (vm.pane.value as? PaneState.Ready)?.ota?.lexicon == LexiconState.MISSING }
    assertTrue(pane.layerCalls >= 2)
  }

  @Test
  fun originalFixesThatNoLongerFitAreCountedOnThePage() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    pane.unmatched = 3
    val vm = viewModel(ottoman = pane)

    assertEquals(3, vm.awaitReady(0).ota?.unmatchedFixes)
  }

  @Test
  fun savedReadingReadsThePageAgain() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val pane = FakeOttomanPane()
    val vm = viewModel(ottoman = pane)
    val ready = vm.awaitReady(0)
    val id = ready.segments[0].id

    vm.saveOtaReading(id, 0, "bu", everywhere = true)
    awaitUntil { pane.saved.isNotEmpty() && pane.layerCalls >= 2 }
    assertEquals(Triple(id, "bu", true), pane.saved.single())

    vm.setOtaNotQuote(ready.segments[1].id)
    awaitUntil { pane.quotesOff.isNotEmpty() }
    assertEquals(listOf(ready.segments[1].id), pane.quotesOff)
  }

  @Test
  fun latinSentenceOfAnOttomanBookHasNoOttomanOriginal() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = page(0, "Mukaddime. Bu kitap yeni harflerle basildi.")
    val vm = viewModel()

    val ready = vm.awaitReady(0)

    assertTrue(ready.segments.all { it.ota == null })
    assertEquals(OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false, layerKept = false), ready.ota)
  }

  @Test
  fun useTextLayerTrustsTheLayerAndReadsThePageAgain() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val vm = viewModel()
    vm.awaitReady(0)
    val reads = access.pageCalls.count { it.first == 0 }

    access.pages[0] = page(0, "بو کتاب گوزلدر.")
    vm.useTextLayer()
    awaitUntil { vm.pane.value.let { it is PaneState.Ready && it.ota?.recognized == false } }

    assertTrue(access.trusted)
    assertTrue(access.pageCalls.count { it.first == 0 } > reads)
  }

  @Test
  fun useTextLayerReadsThePanePageFromItsLayer() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    for (i in 0 until PAGES) access.pages[i] = ottomanOcrPage(i)
    val vm = viewModel(initialPage = 1)
    vm.awaitReady(1)

    vm.useTextLayer()
    awaitUntil { access.trustPages.isNotEmpty() }

    assertEquals(listOf(1), access.trustPages.toList())
  }

  @Test
  fun trustedPageWithARejectedLayerSaysSoAndReadFromImageUndoesTheChoice() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.trusted = true
    access.pages[0] = page(0, "بو کتاب گوزلدر.").copy(gate = ottomanOcrPage(0).gate)
    val vm = viewModel()

    val ready = vm.awaitReady(0)
    assertEquals(OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false, layerKept = true), ready.ota)

    vm.readFromImage()
    awaitUntil { !access.trusted }
    assertEquals(listOf(0), access.trustPages.toList())
  }

  @Test
  fun layerWithoutLettersIsNotOfferedForUse() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0).copy(gate = OttomanTextGate.unmapped(overPageImage = false))
    val vm = viewModel()

    val info = vm.awaitReady(0).ota!!
    assertTrue(info.gateRejected)
    assertFalse(info.layerUsable)
  }

  @Test
  fun rejectedLayerKeptWithoutTrustIsNotCalledTheUsersChoice() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = page(0, "بو کتاب گوزلدر.", ocrRecommended = true).copy(gate = ottomanOcrPage(0).gate)
    val vm = viewModel()

    assertEquals(false, vm.awaitReady(0).ota?.layerKept)
  }

  @Test
  fun pageRecognizedAgainOverASoundLayerOffersTheLayerBack() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    val sound = GateResult(arabicShare = 1f, badShare = 0f, lexiconHit = null, passed = true)
    access.pages[0] = ottomanOcrPage(0).copy(gate = sound, readOnRequest = true)
    val vm = viewModel()

    val info = vm.awaitReady(0).ota!!
    assertTrue(info.readOnRequest)
    assertFalse(info.gateRejected)

    access.pages[0] = page(0, "بو کتاب گوزلدر.").copy(gate = sound)
    vm.readFromLayer()
    awaitUntil { vm.pane.value.let { it is PaneState.Ready && it.ota?.recognized == false } }
    assertEquals(listOf(0), access.layerPages.toList())
  }

  @Test
  fun rejectedLayerShownWithoutTrustSaysItIsUnreliable() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    // The recognizer read no word, so the rejected layer stays on the page.
    access.pages[0] = page(0, "بو کتاب گوزلدر.").copy(gate = ottomanOcrPage(0).gate)
    val vm = viewModel()

    val info = vm.awaitReady(0).ota!!
    assertTrue(info.layerUntrusted)
    assertFalse(info.layerKept)
  }

  @Test
  fun trustChoiceIsReadOncePerChoice() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.trusted = true
    for (i in 0 until PAGES) access.pages[i] = page(i, "بو کتاب گوزلدر.").copy(gate = ottomanOcrPage(i).gate)
    val vm = viewModel()
    vm.awaitReady(0)
    vm.showPanePage(1)
    vm.awaitReady(1)

    assertEquals(1, access.trustReads.get())
  }

  @Test
  fun recognizeAgainThatFailsLeavesThePaneAsItWas() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val vm = viewModel()
    val ready = vm.awaitReady(0)
    access.recognizeFailure = PageExtractionException("the book file is gone")
    // An exception that escapes the view model's scope reaches the main thread's handler and
    // would end the app.
    val escaped = Collections.synchronizedList(mutableListOf<Throwable>())
    val thread = Thread.currentThread()
    val handler = thread.uncaughtExceptionHandler
    thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> escaped += e }
    try {
      vm.recognizeAgain()
      settle()
    } finally {
      thread.uncaughtExceptionHandler = handler
    }

    assertEquals(emptyList<Throwable>(), escaped.toList())
    assertEquals(ready, vm.pane.value)
  }

  @Test
  fun recognizeAgainWithoutTheOttomanRecognizerFetchesIt() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0)
    val vm = viewModel()
    vm.awaitReady(0)
    ottomanOcrMissing = true

    vm.recognizeAgain()
    awaitUntil { ottomanOcrEnqueued > 0 }

    assertEquals(1, ottomanOcrEnqueued)
  }

  @Test
  fun checkCountMatchesTheMarksDrawn() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    // A Latin line has no Ottoman original, so its mark is not drawn and not counted.
    val page = ottomanOcrPage(0)
    access.pages[0] =
      page.copy(
        lines = page.lines + line("Sahife on iki.", 2),
        wordLevels = page.wordLevels!! + WordLevelSpan(2, 0, 6, "CHECK"),
      )
    val vm = viewModel()

    val ready = vm.awaitReady(0)

    assertEquals(ready.segments.sumOf { it.ota?.originalMarks?.size ?: 0 }, ready.ota?.checkWords)
    assertEquals(2, ready.ota?.checkWords)
  }

  @Test
  fun aPageTheKrakenRecognizerReadCarriesTheMachineReadingNote() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    access.pages[0] = ottomanOcrPage(0).copy(ocrModel = "ota:kraken-v1")
    access.pages[1] = ottomanOcrPage(1).copy(ocrModel = "ota:arabic-v5")
    val vm = viewModel()

    assertEquals(true, vm.awaitReady(0).ota?.machineRead)
    vm.showPanePage(1)
    // A page the strip path read flags most of its words itself and carries no such note.
    assertEquals(false, vm.awaitReady(1).ota?.machineRead)
  }

  @Test
  fun recognizeAgainAsksForThePanePageAndReadsItAgain() {
    access.detected = BookLanguage("ota", false)
    storePaneShown()
    for (i in 0 until PAGES) access.pages[i] = ottomanOcrPage(i)
    val vm = viewModel(initialPage = 1)
    vm.awaitReady(1)
    val reads = access.pageCalls.count { it.first == 1 }

    vm.recognizeAgain()
    awaitUntil { access.pageCalls.count { it.first == 1 } > reads && vm.pane.value is PaneState.Ready }

    assertEquals(listOf(1), access.recognizedAgain.toList())
  }

  @Test
  fun ottomanTranslationOffersNoDownload() {
    book()
    access.detected = BookLanguage("ota", true)
    engine.pairs = emptySet()
    val vm = viewModel()
    // The page opens on its layers; a translation download asked for anyway starts nothing.
    vm.awaitReady(0)

    vm.downloadTranslationPack()
    vm.downloadPack(MissingPackKind.TRANSLATION, "ota")
    settle()

    assertEquals(PackDownload.Idle, vm.packDownload.value)
    assertNull(runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } })
    assertTrue(packs.started.isEmpty())
  }

  @Test
  fun otherLanguageShowsNoNote() {
    book()
    val vm = viewModel()
    vm.awaitReady(0)

    assertFalse(vm.ottomanNote.value)
    assertTrue(ottomanNoteShown.isEmpty())
  }

  @Test
  fun panePageAndSelectionRestoredFromSavedState() {
    book()
    val vm = viewModel(SavedStateHandle(mapOf("panePage" to 3, "selected" to "p3:s1")))
    assertEquals(3, vm.panePage.value)

    vm.awaitReady(3)
    assertEquals("p3:s1", vm.selection.value?.segmentId)
    assertEquals(setOf(3), vm.selection.value?.rectsByPage?.keys)
  }

  @Test
  fun missingPairThenInstalledPairRetryShowsReady() {
    book()
    engine.pairs = emptySet()
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))

    engine.pairs = setOf("en" to "tr")
    vm.retry()
    assertEquals(listOf("tr:Page 0 one.", "tr:Page 0 two."), vm.awaitReady(0).segments.map { it.translation })
  }

  @Test
  fun scannedPageShowsOcrStageWhileItIsRead() {
    book()
    access.ocrPage = 0
    access.ocrGate = CompletableDeferred()
    val vm = viewModel()

    vm.awaitPane(PaneState.Loading(0, LoadingStage.OCR))
    access.ocrGate?.complete(Unit)
    vm.awaitReady(0)
  }

  @Test
  fun cachedTranslationsAreShownWithoutTheSourceOnlyState() {
    book()
    viewModel().awaitReady(0)
    awaitUntil { engine.translateCalls.size == 3 }

    val seen = Collections.synchronizedList(mutableListOf<PaneState>())
    val vm = viewModel()
    val collector = CoroutineScope(Dispatchers.Unconfined)
    collector.launch { vm.pane.collect { seen += it } }
    vm.awaitReady(0)
    collector.cancel()
    assertTrue(seen.none { it is PaneState.Ready && it.translating })
    assertTrue(seen.none { it is PaneState.Ready && it.segments.any { segment -> segment.translation == null } })
    assertEquals(3, engine.translateCalls.size)
  }

  @Test
  fun partlyCachedPageShowsCachedTranslationsWhileTheRestIsTranslated() {
    access.pages[0] = page(0, "Old one. New one.")
    runBlocking { repository.translations(BOOK, listOf(Segment("p0:s0", 0, 0, "Old one.", 0, emptyList())), "en", 2) }
    engine.translationGate = CompletableDeferred()
    val vm = viewModel()

    awaitUntil { (vm.pane.value as? PaneState.Ready)?.translating == true }
    assertEquals(listOf("tr:Old one.", null), (vm.pane.value as PaneState.Ready).segments.map { it.translation })
    engine.translationGate?.complete(Unit)
    assertEquals(listOf("tr:Old one.", "tr:New one."), vm.awaitReady(0).segments.map { it.translation })
  }

  @Test
  fun languageErrorShowsLocalizedFailureWithoutExceptionText() {
    book()
    access.languageFailure = IllegalStateException("database is locked")
    val vm = viewModel()

    vm.awaitPane(PaneState.Failed(0, FailureReason.INTERNAL, emptyList(), FailedStep.LANGUAGE))
  }

  @Test
  fun ocrDownloadOpensInstallerWithoutEngineAndFetchesQualityPackWithIt() {
    storePaneShown()
    access.detected = BookLanguage("tr", false)
    access.pages[0] = page(0, "Taranmış bir sayfa.", origin = PageOrigin.OCR)
    ocrEngineReady = false
    val vm = viewModel()
    vm.awaitReady(0)

    vm.downloadOcrPack()
    awaitUntil { runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } } != null }
    assertEquals(0, qualityEnqueued)

    ocrEngineReady = true
    vm.downloadOcrPack()
    awaitUntil { qualityEnqueued == 1 }
  }

  @Test
  fun missingOcrPackOpensTheInstallerEvenWithAnOcrEngine() {
    book()
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "en") else null }
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "en"))

    vm.downloadOcrPack()
    awaitUntil { runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } } != null }
    assertEquals(0, qualityEnqueued)
  }

  @Test
  fun missingOcrPackOfATurkishBookFetchesTheQualityPackWhenTheEngineIsThere() {
    storePaneShown()
    access.detected = BookLanguage("tr", false)
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "tr") else null }
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "tr"))

    vm.downloadOcrPack()
    awaitUntil { qualityEnqueued == 1 }
  }

  /**
   * The page source asks for the Arabic OCR pack while the Ottoman recognizer is installed: the
   * pane keeps the book language and prepares the page again instead of offering the catalog's
   * Arabic OCR pack, which installs another recognizer.
   */
  @Test
  fun ottomanBookWithItsRecognizerIsNotOfferedTheCatalogArabicPack() {
    book()
    access.detected = BookLanguage("ota", true)
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "ar") else null }
    packs.offers[MissingPackKind.OCR to "ar"] = PackOffer(MissingPackKind.OCR, "ar", listOf(PackPart("ar", 12_000_000)))
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "ota"))
    val calls = access.pageCalls.count { it.first == 0 }

    vm.downloadOcrPack()
    awaitUntil { access.pageCalls.count { it.first == 0 } > calls }
    assertEquals(PackDownload.Idle, vm.packDownload.value)
    assertEquals(0, ottomanOcrEnqueued)
    assertNull(runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } })
  }

  /**
   * An Ottoman book without the Ottoman recognizer fetches its files at once, with or without a
   * catalog OCR engine, instead of offering the catalog's Arabic OCR pack, which installs another
   * recognizer.
   */
  @Test
  fun ottomanBookWithoutOttomanRecognizerFetchesItsFiles() {
    book()
    access.detected = BookLanguage("ota", true)
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "ar") else null }
    packs.offers[MissingPackKind.OCR to "ar"] = PackOffer(MissingPackKind.OCR, "ar", listOf(PackPart("ar", 12_000_000)))
    ottomanOcrMissing = true
    ocrEngineReady = false
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "ota"))

    vm.downloadOcrPack()
    awaitUntil { ottomanOcrEnqueued == 1 }
    assertEquals(PackDownload.Idle, vm.packDownload.value)

    ocrEngineReady = true
    vm.downloadOcrPack()
    awaitUntil { ottomanOcrEnqueued == 2 }
    assertEquals(0, qualityEnqueued)
  }

  /** A book in another language never fetches the Ottoman recognizer. */
  @Test
  fun otherBookNeverFetchesTheOttomanRecognizer() {
    book()
    access.detected = BookLanguage("ar", true)
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "ar") else null }
    val arabic = PackOffer(MissingPackKind.OCR, "ar", listOf(PackPart("ar", 12_000_000)))
    packs.offers[MissingPackKind.OCR to "ar"] = arabic
    ottomanOcrMissing = true
    ocrEngineReady = false
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "ar"))

    vm.downloadOcrPack()
    awaitUntil { vm.packDownload.value == PackDownload.Confirm(arabic) }
    assertEquals(0, ottomanOcrEnqueued)
  }

  /**
   * An OCR pack asked for an Ottoman book (by the pane or by narration) is never the catalog's
   * Arabic OCR offer, with or without a catalog OCR engine: the Ottoman recognizer's files are
   * fetched when missing.
   */
  @Test
  fun ottomanOcrPackIsNeverTheCatalogArabicOffer() {
    book()
    access.detected = BookLanguage("ota", true)
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "ota") else null }
    packs.offers[MissingPackKind.OCR to "ar"] = PackOffer(MissingPackKind.OCR, "ar", listOf(PackPart("ar", 12_000_000)))
    ottomanOcrMissing = true
    ocrEngineReady = false
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "ota"))

    vm.downloadPack(MissingPackKind.OCR, "ota")
    awaitUntil { ottomanOcrEnqueued == 1 }
    ocrEngineReady = true
    vm.downloadOcrPack()
    awaitUntil { ottomanOcrEnqueued == 2 }
    assertEquals(PackDownload.Idle, vm.packDownload.value)
  }

  @Test
  fun ottomanBookOcrRequestForArabicFetchesTheOttomanRecognizer() {
    book()
    access.detected = BookLanguage("ota", true)
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "ota") else null }
    packs.offers[MissingPackKind.OCR to "ar"] = PackOffer(MissingPackKind.OCR, "ar", listOf(PackPart("ar", 12_000_000)))
    ottomanOcrMissing = true
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "ota"))

    // A caller that still names the Arabic OCR language gets the Ottoman recognizer for an Ottoman book.
    vm.downloadPack(MissingPackKind.OCR, "ar")
    awaitUntil { ottomanOcrEnqueued == 1 }
    assertEquals(PackDownload.Idle, vm.packDownload.value)
  }

  @Test
  fun packAskedForByNarrationIsOfferedWhatTheViewShows() {
    book()
    val offer = PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("tr", 50_000_000)))
    packs.offers[MissingPackKind.TRANSLATION to "en"] = offer
    val vm = viewModel()
    vm.setViewMode(ViewMode.ORIGINAL)

    vm.downloadPack(MissingPackKind.TRANSLATION, "en")

    awaitUntil { vm.packDownload.value == PackDownload.Confirm(offer) }
    assertEquals(ViewMode.ORIGINAL, vm.settings.value?.viewMode)
  }

  @Test
  fun missingPairAsksBeforeDownloadingTheOnePackItNeeds() {
    book()
    engine.pairs = emptySet()
    val offer = PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("tr", 50_000_000)))
    packs.offers[MissingPackKind.TRANSLATION to "en"] = offer
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))

    vm.downloadTranslationPack()
    awaitUntil { vm.packDownload.value == PackDownload.Confirm(offer) }
    assertTrue(packs.started.isEmpty())

    vm.dismissPackDownload()
    assertEquals(PackDownload.Idle, vm.packDownload.value)
    assertTrue(packs.started.isEmpty())
  }

  @Test
  fun pivotPairOffersBothMissingPacksInOneDownload() {
    book()
    access.detected = BookLanguage("de", true)
    val offer = PackOffer(MissingPackKind.TRANSLATION, "de", listOf(PackPart("de", 45_000_000), PackPart("tr", 50_000_000)))
    packs.offers[MissingPackKind.TRANSLATION to "de"] = offer
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "de"))

    vm.downloadTranslationPack()
    awaitUntil { vm.packDownload.value is PackDownload.Confirm }
    assertEquals(95_000_000L, (vm.packDownload.value as PackDownload.Confirm).offer.sizeBytes)

    vm.confirmPackDownload()
    val first = offer.copy(parts = listOf(PackPart("de", 45_000_000)))
    val second = offer.copy(parts = listOf(PackPart("tr", 50_000_000)))
    awaitUntil { packs.started.toList() == listOf(first) }
    packs.progress.value = PackProgress.Running(0.5f)
    awaitUntil { vm.packDownload.value == PackDownload.Running(offer, 23) }
    settle()
    assertEquals(listOf(first), packs.started.toList())

    packs.progress.value = PackProgress.Finished
    awaitUntil { packs.started.toList() == listOf(first, second) }
    awaitUntil { vm.packDownload.value == PackDownload.Running(offer, 47) }
    packs.progress.value = PackProgress.Finished
    awaitUntil { vm.packDownload.value == PackDownload.Idle }
  }

  @Test
  fun aSecondTapWithNothingToDownloadOpensTheLanguageManager() {
    book()
    engine.pairs = emptySet()
    packs.offers[MissingPackKind.TRANSLATION to "en"] = PackOffer(MissingPackKind.TRANSLATION, "en", emptyList())
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))

    vm.downloadTranslationPack()
    settle()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))
    assertNull(runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } })

    vm.downloadTranslationPack()
    awaitUntil { runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } } != null }
  }

  @Test
  fun anEmptyOcrPlanOnASecondTapOpensTheLanguageManager() {
    book()
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "en") else null }
    packs.offers[MissingPackKind.OCR to "en"] = PackOffer(MissingPackKind.OCR, "en", emptyList())
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "en"))

    vm.downloadOcrPack()
    settle()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "en"))
    assertNull(runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } })

    vm.downloadOcrPack()
    awaitUntil { runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } } != null }
  }

  @Test
  fun installedPacksTryThePageAgainWithoutAsking() {
    book()
    engine.pairs = emptySet()
    packs.offers[MissingPackKind.TRANSLATION to "en"] = PackOffer(MissingPackKind.TRANSLATION, "en", emptyList())
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))

    engine.pairs = setOf("en" to "tr")
    vm.downloadTranslationPack()
    vm.awaitReady(0)
    assertEquals(PackDownload.Idle, vm.packDownload.value)
    assertTrue(packs.started.isEmpty())
  }

  @Test
  fun packWithoutCatalogOfferOpensTheLanguageManager() {
    book()
    engine.pairs = emptySet()
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))

    vm.downloadTranslationPack()
    awaitUntil { runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } } != null }
    assertEquals(PackDownload.Idle, vm.packDownload.value)
  }

  @Test
  fun confirmedDownloadShowsProgressAndThePaneTriesAgainWhenItEnds() {
    book()
    engine.pairs = emptySet()
    val offer = PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("tr", 50_000_000)))
    packs.offers[MissingPackKind.TRANSLATION to "en"] = offer
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))
    vm.downloadTranslationPack()
    awaitUntil { vm.packDownload.value is PackDownload.Confirm }

    vm.confirmPackDownload()
    awaitUntil { vm.packDownload.value == PackDownload.Running(offer, 0) && packs.started.size == 1 }
    packs.progress.value = PackProgress.Running(0.42f)
    awaitUntil { vm.packDownload.value == PackDownload.Running(offer, 42) }

    engine.pairs = setOf("en" to "tr")
    packs.progress.value = PackProgress.Finished
    packChanges.tryEmit(Unit)
    awaitUntil { vm.packDownload.value == PackDownload.Idle }
    assertEquals(listOf("tr:Page 0 one.", "tr:Page 0 two."), vm.awaitReady(0).segments.map { it.translation })
  }

  @Test
  fun failedDownloadOffersRetryAndCancelStopsIt() {
    book()
    engine.pairs = emptySet()
    val offer = PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("tr", 50_000_000)))
    packs.offers[MissingPackKind.TRANSLATION to "en"] = offer
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))
    vm.downloadTranslationPack()
    awaitUntil { vm.packDownload.value is PackDownload.Confirm }
    vm.confirmPackDownload()
    awaitUntil { packs.started.size == 1 }

    packs.progress.value = PackProgress.Failed
    awaitUntil { vm.packDownload.value == PackDownload.Failed(offer) }
    assertTrue(vm.pane.value is PaneState.MissingPack)

    vm.retryPackDownload()
    awaitUntil { vm.packDownload.value == PackDownload.Running(offer, 0) && packs.started.size == 2 }

    vm.cancelPackDownload()
    assertEquals(listOf(offer), packs.cancelled)
    assertEquals(PackDownload.Idle, vm.packDownload.value)
  }

  @Test
  fun missingOcrPackOfAKnownLanguageIsOfferedDirectly() {
    book()
    access.pageFailure = { if (it == 0) MissingPackException(MissingPackKind.OCR, "en") else null }
    val offer = PackOffer(MissingPackKind.OCR, "en", listOf(PackPart("en", 12_000_000)))
    packs.offers[MissingPackKind.OCR to "en"] = offer
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, "en"))

    vm.downloadOcrPack()
    awaitUntil { vm.packDownload.value == PackDownload.Confirm(offer) }
    assertEquals(0, qualityEnqueued)
  }

  @Test
  fun missingOcrPackOfAnUnknownLanguageOpensTheLanguageManager() {
    book()
    access.languageFailure = MissingPackException(MissingPackKind.OCR, null)
    ocrEngineReady = false
    packs.offers[MissingPackKind.OCR to "en"] = PackOffer(MissingPackKind.OCR, "en", listOf(PackPart("en", 1)))
    val vm = viewModel()
    vm.awaitPane(PaneState.MissingPack(0, MissingPackKind.OCR, null))

    vm.downloadOcrPack()
    awaitUntil { runBlocking { withTimeoutOrNull(POLL_MS) { vm.openLanguageManager.first() } } != null }
    assertEquals(PackDownload.Idle, vm.packDownload.value)
  }

  @Test
  fun translationNeedsThePacksOfTheLanguagesThatLackTheirEnglishModel() {
    val none = { _: String -> false }
    val all = { _: String -> true }
    assertEquals(listOf("tr"), missingTranslationLanguages("en", none, none))
    assertEquals(listOf("de", "tr"), missingTranslationLanguages("de", none, none))
    assertEquals(listOf("tr"), missingTranslationLanguages("de", all, none))
    assertEquals(listOf("de"), missingTranslationLanguages("de", none, all))
    assertEquals(emptyList<String>(), missingTranslationLanguages("de", all, all))
  }

  @Test
  fun installedQualityPackClearsTheHint() {
    storePaneShown()
    access.detected = BookLanguage("tr", false)
    access.pages[0] = page(0, "Taranmış bir sayfa.", origin = PageOrigin.OCR)
    val vm = viewModel()
    assertTrue(vm.awaitReady(0).ocrQualityLow)

    qualityInstalled = true
    packChanges.tryEmit(Unit)
    awaitUntil { (vm.pane.value as? PaneState.Ready)?.ocrQualityLow == false }
  }

  @Test
  fun viewModeWriteKeepsALanguageStoredMeanwhile() {
    book()
    val vm = viewModel()
    vm.awaitReady(0)
    runBlocking { db.bookSettingsDao().upsert(BookSettingsEntity(BOOK, "de", true, viewMode = null)) }

    vm.setViewMode(ViewMode.ORIGINAL)
    awaitUntil { runBlocking { db.bookSettingsDao().get(BOOK) }?.viewMode == "ORIGINAL" }
    assertEquals("de", runBlocking { db.bookSettingsDao().get(BOOK) }?.sourceLanguage)
  }

  private companion object {
    const val BOOK = "book-1"
    const val PAGES = 30
    const val SLOW_DETECTION_MS = 60_000L
    const val AWAIT_TIMEOUT_MS = 5_000L
    const val POLL_MS = 5L
    const val DRAIN_ROUNDS = 40
    val CATALOG = setOf("en", "tr", "he")
  }

  @Test
  fun pageWithDamagedTextIsShownWithItsNote() {
    access.pages[0] = page(0, "Born in a town. Bad one.").copy(textDamaged = true)
    val vm = viewModel()
    assertTrue(vm.awaitReady(0).textDamaged)
  }
}
