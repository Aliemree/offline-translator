package dev.davidv.translator.library.translate

import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.OcrQualityPack
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segmenter
import dev.davidv.translator.library.text.TranslationFailedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Text and translation state of the pane for one book.
 *
 * The pane shows [panePage]. It follows the reader through [onReaderPage] and can be moved on its
 * own with [showPanePage]. Each move replaces the plan: the visible page is prepared at
 * [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE], then the next [PREFETCH_PAGES] pages at
 * [HeavyWorkQueue.PRIORITY_PREFETCH], and the jobs of the previous plan are cancelled. [pane]
 * only ever carries a result for the page it shows, so a late result of an earlier page never
 * replaces the current one.
 *
 * A page is segmented from the window `max(0, p - 2)..p + 1`, so a sentence gets the same id and
 * text from the windows of both pages it crosses. Pages are read in the order p, p + 1, p - 1,
 * p - 2, so OCR for the visible page is queued first. Only body text is segmented; a book that is
 * not translated never reaches the translator.
 *
 * Every state is changed on the main thread; segmentation runs on [computeDispatcher]. The
 * language is resolved by the application services, so leaving the screen never throws away a
 * detection in progress. When it takes longer than [languageTimeoutMs] the pane offers the
 * language choice and still applies a result that arrives later.
 */
class BookTextViewModel(
  private val bookId: String,
  private val pageCount: Int,
  private val text: BookTextAccess,
  private val settingsDao: BookSettingsDao,
  private val enqueueOcrQualityPack: () -> Unit,
  private val ocrQualityInstalled: () -> Boolean,
  private val ocrEngineReady: () -> Boolean,
  private val ocrPromptDone: () -> Boolean,
  private val markOcrPromptDone: () -> Unit,
  private val savedStateHandle: SavedStateHandle,
  private val packChanges: Flow<Unit> = emptyFlow(),
  private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val languageTimeoutMs: Long = LANGUAGE_TIMEOUT_MS,
) : ViewModel() {
  /** Why the language phase stopped without a usable language. */
  private sealed interface LanguageProblem {
    data object Unknown : LanguageProblem

    data object MissingOcr : LanguageProblem

    data object Error : LanguageProblem
  }

  private val _panePage = MutableStateFlow(clampPage(savedStateHandle.get<Int>(KEY_PANE_PAGE) ?: 0))
  val panePage: StateFlow<Int> = _panePage.asStateFlow()

  private val _pane = MutableStateFlow<PaneState>(PaneState.Loading(_panePage.value, LoadingStage.LANGUAGE))
  val pane: StateFlow<PaneState> = _pane.asStateFlow()

  private val _settings = MutableStateFlow<BookTextSettings?>(null)
  val settings: StateFlow<BookTextSettings?> = _settings.asStateFlow()

  private val _selection = MutableStateFlow<SegmentSelection?>(null)
  val selection: StateFlow<SegmentSelection?> = _selection.asStateFlow()

  private val _ocrPrompt = MutableStateFlow(false)

  /** True once a page was read from a short text layer where OCR would read more; see [dismissOcrPrompt]. */
  val ocrPrompt: StateFlow<Boolean> = _ocrPrompt.asStateFlow()

  private var selectedId: String? = savedStateHandle.get<String>(KEY_SELECTED)

  // Set when the pane moves to another page with a sentence selected: the selection is kept while
  // that page is prepared and cleared once its sentences are known and do not include it.
  private var selectionOnOtherPage = false
  private var language: BookLanguage? = null
  private var languageProblem: LanguageProblem? = null
  private var languageJob: Job? = null
  private var planJob: Job? = null
  private var ocrPromptHandled = false

  // Whether the quality pack is installed, read once per session and again after a pack change.
  private var qualityInstalled: Boolean? = null

  private val ocrInstallRequests = Channel<Unit>(Channel.CONFLATED)

  /**
   * Asks the screen to open the place where the OCR pack is installed (the language manager);
   * emitted by [downloadOcrPack] while no OCR engine is installed.
   */
  val openOcrInstaller: Flow<Unit> = ocrInstallRequests.receiveAsFlow()

  // Pages whose line positions do not match the rendered page; their boxes are never highlighted.
  private val untrustedPages = HashSet<Int>()

  // Finished results of recently prepared pages, so paging back and forth shows them at once.
  private val cache =
    object : LinkedHashMap<Int, PaneState>(CACHE_PAGES, LOAD_FACTOR, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PaneState>): Boolean = size > CACHE_PAGES
    }

  init {
    resolveLanguage()
    viewModelScope.launch { packChanges.collect { onPacksChanged() } }
  }

  /**
   * The reader shows [pageIndex]; the pane moves there and the plan is made again. A repeated
   * report of the same reader page, such as the one a recreated screen sends, leaves the pane on
   * the page the user moved it to.
   */
  fun onReaderPage(pageIndex: Int) {
    if (savedStateHandle.get<Int>(KEY_READER_PAGE) == pageIndex) return
    savedStateHandle[KEY_READER_PAGE] = pageIndex
    movePane(pageIndex)
  }

  /** Moves only the pane, within the book's pages; the reader stays where it is. */
  fun showPanePage(pageIndex: Int) {
    movePane(pageIndex)
  }

  fun select(segmentId: String) {
    selectedId = segmentId
    selectionOnOtherPage = false
    savedStateHandle[KEY_SELECTED] = segmentId
    updateSelection()
  }

  fun clearSelection() {
    selectedId = null
    selectionOnOtherPage = false
    savedStateHandle.remove<String>(KEY_SELECTED)
    updateSelection()
  }

  /** Shows [mode] at once and stores it for the book; a failed write only loses the memory of it. */
  fun setViewMode(mode: ViewMode) {
    _settings.value = (_settings.value ?: BookTextSettings(null, false, mode)).copy(viewMode = mode)
    viewModelScope.launch {
      try {
        // Only the view mode column is written, so a language stored meanwhile is kept; a new
        // row leaves the language unset for detection.
        settingsDao.insertIfAbsent(BookSettingsEntity(bookId, null, translate = false, viewMode = mode.name))
        settingsDao.setViewMode(bookId, mode.name)
      } catch (e: SQLiteException) {
        Log.w(TAG, "View mode was not saved", e)
      }
    }
  }

  /**
   * Stores the user's language choice ("Turkish, do not translate" is `("tr", false)`) and prepares
   * the pane again under it; every page result kept for the old language is dropped.
   */
  fun setSourceLanguage(
    code: String,
    translate: Boolean,
  ) {
    resolveLanguage { text.setLanguage(code, translate) }
  }

  /** Prepares the shown page again, or resolves the language again when that failed. */
  fun retry() {
    if (language?.code == null) {
      resolveLanguage()
    } else {
      cache.remove(_panePage.value)
      replan()
    }
  }

  fun downloadOcrQualityPack() {
    enqueueOcrQualityPack()
  }

  /**
   * Gets OCR for this book: without an OCR engine the screen is asked to open the OCR installer
   * ([openOcrInstaller]); with one, the quality pack is fetched when the book's language benefits
   * from it, and otherwise the page is prepared again.
   */
  fun downloadOcrPack() {
    viewModelScope.launch {
      when {
        !withContext(ioDispatcher) { ocrEngineReady() } -> ocrInstallRequests.trySend(Unit)
        needsQualityPack(language?.code) -> enqueueOcrQualityPack()
        else -> retry()
      }
    }
  }

  /** Hides the OCR suggestion for good for this book. */
  fun dismissOcrPrompt() {
    _ocrPrompt.value = false
    if (!ocrPromptHandled) {
      ocrPromptHandled = true
      markOcrPromptDone()
    }
  }

  private fun movePane(pageIndex: Int) {
    val page = clampPage(pageIndex)
    if (page == _panePage.value) return
    _panePage.value = page
    savedStateHandle[KEY_PANE_PAGE] = page
    if (selectedId != null) selectionOnOtherPage = true
    replan()
  }

  /**
   * Resolves the book's language after [before] (the user's choice, if any) and then prepares the
   * pane. Results of the earlier language are dropped first.
   */
  private fun resolveLanguage(before: suspend () -> Unit = {}) {
    languageJob?.cancel()
    planJob?.cancel()
    language = null
    languageProblem = null
    cache.clear()
    untrustedPages.clear()
    showCurrent()
    languageJob =
      viewModelScope.launch {
        val timeout =
          launch {
            delay(languageTimeoutMs)
            languageProblem = LanguageProblem.Unknown
            showCurrent()
          }
        val resolved =
          try {
            before()
            text.language()
          } catch (e: CancellationException) {
            throw e
          } catch (e: MissingPackException) {
            languageProblem = LanguageProblem.MissingOcr
            null
          } catch (e: Exception) {
            Log.w(TAG, "Book language could not be resolved", e)
            languageProblem = LanguageProblem.Error
            null
          } finally {
            timeout.cancel()
          }
        if (resolved != null) applyLanguage(resolved) else showCurrent()
      }
  }

  private suspend fun applyLanguage(resolved: BookLanguage) {
    val stored =
      try {
        settingsDao.get(bookId)?.viewMode?.let { name -> ViewMode.entries.firstOrNull { it.name == name } }
      } catch (e: SQLiteException) {
        Log.w(TAG, "Book settings could not be read", e)
        null
      }
    // An unknown language keeps the pane on screen, where the language is chosen.
    val defaultMode = if (resolved.code != null && !resolved.translate) ViewMode.ORIGINAL else ViewMode.BOTH
    _settings.value = BookTextSettings(resolved.code, resolved.translate, stored ?: defaultMode)
    language = resolved
    languageProblem = if (resolved.code == null) LanguageProblem.Unknown else null
    replan()
  }

  /** Shows what is known about the pane page now: a problem, a kept result or a loading state. */
  private fun showCurrent() {
    val page = _panePage.value
    val state =
      if (language?.code == null) {
        when (languageProblem) {
          null -> PaneState.Loading(page, LoadingStage.LANGUAGE)
          LanguageProblem.Unknown -> PaneState.LanguageUnknown
          LanguageProblem.MissingOcr -> PaneState.MissingPack(page, MissingPackKind.OCR, null)
          LanguageProblem.Error -> PaneState.Failed(page, FailureReason.INTERNAL, emptyList(), FailedStep.LANGUAGE)
        }
      } else {
        cache[page] ?: PaneState.Loading(page, LoadingStage.PAGE_TEXT)
      }
    _pane.value = state
    updateSelection()
  }

  private fun replan() {
    planJob?.cancel()
    showCurrent()
    val book = language ?: return
    val code = book.code ?: return
    val page = _panePage.value
    planJob =
      viewModelScope.launch {
        if (cache[page] == null && !prepare(page, code, book.translate, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) return@launch
        for (next in page + 1..minOf(page + PREFETCH_PAGES, pageCount - 1)) {
          if (cache[next] == null && !prepare(next, code, book.translate, HeavyWorkQueue.PRIORITY_PREFETCH)) return@launch
        }
      }
  }

  /**
   * Prepares page [page] and keeps a finished result. Returns false when a pack is missing, as
   * every other page would need it too.
   */
  private suspend fun prepare(
    page: Int,
    code: String,
    translate: Boolean,
    priority: Int,
  ): Boolean {
    val window =
      try {
        window(page, code, priority) { stage -> if (stage == PageStage.OCR) showStage(page, LoadingStage.OCR) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: MissingPackException) {
        publish(PaneState.MissingPack(page, e.kind, code))
        return false
      } catch (e: Exception) {
        Log.w(TAG, "Text of page $page could not be read", e)
        publish(PaneState.Failed(page, failureReason(e), emptyList()))
        return true
      }
    window.forEach { pageText ->
      if (pageText.geometryTrusted) untrustedPages.remove(pageText.pageIndex) else untrustedPages.add(pageText.pageIndex)
      if (pageText.ocrRecommended) suggestOcr()
    }
    val visible = window.first { it.pageIndex == page }
    val segments =
      try {
        if (visible.origin == PageOrigin.EMPTY) {
          emptyList()
        } else {
          withContext(computeDispatcher) { Segmenter.paneSegments(window, page, locale(code)) }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // A page the segmenter cannot handle fails on its own; the reader and other pages go on.
        Log.w(TAG, "Page $page could not be split into sentences", e)
        publish(PaneState.Failed(page, FailureReason.INTERNAL, emptyList()))
        return true
      }
    if (segments.isEmpty()) {
      finish(page, PaneState.EmptyPage(page))
      return true
    }
    val qualityLow = visible.origin == PageOrigin.OCR && needsQualityPack(code)
    val sources = segments.map { PaneSegment(it.id, it.text, null, it.paragraphIndex, it.pageSpans) }
    if (!translate) {
      finish(page, PaneState.Ready(page, sources, translating = false, ocrQualityLow = qualityLow))
      return true
    }
    // Translations already cached are shown at once; only the rest waits for the engine.
    publish(PaneState.Loading(page, LoadingStage.TRANSLATION))
    val cached =
      try {
        text.cachedTranslations(segments, code)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Cached translations of page $page could not be read", e)
        List(segments.size) { null }
      }
    if (cached.size != sources.size) return internalFailure(page, sources, "cached translations do not match the page's sentences")
    if (cached.all { it != null }) {
      finish(page, PaneState.Ready(page, merge(sources, cached.map { checkNotNull(it) }), translating = false, ocrQualityLow = qualityLow))
      return true
    }
    val partial =
      sources.zip(cached) { source, translation -> translation?.let { merge(source, it) } ?: source }
    publish(PaneState.Ready(page, partial, translating = true, ocrQualityLow = qualityLow))
    val translated =
      try {
        text.translations(segments, code, priority)
      } catch (e: CancellationException) {
        throw e
      } catch (e: MissingPackException) {
        publish(PaneState.MissingPack(page, e.kind, code))
        return false
      } catch (e: Exception) {
        Log.w(TAG, "Page $page could not be translated", e)
        publish(PaneState.Failed(page, failureReason(e), sources))
        return true
      }
    if (translated.size != sources.size) return internalFailure(page, sources, "translations do not match the page's sentences")
    finish(page, PaneState.Ready(page, merge(sources, translated), translating = false, ocrQualityLow = qualityLow))
    return true
  }

  /** Logs [problem] and shows the page's sentences untranslated with an internal failure. */
  private fun internalFailure(
    page: Int,
    sources: List<PaneSegment>,
    problem: String,
  ): Boolean {
    Log.w(TAG, "Page $page: $problem")
    publish(PaneState.Failed(page, FailureReason.INTERNAL, sources))
    return true
  }

  private fun merge(
    sources: List<PaneSegment>,
    translations: List<TranslatedSegment>,
  ): List<PaneSegment> = sources.zip(translations) { source, translation -> merge(source, translation) }

  /** A failed sentence keeps no translation, so the pane shows its source with a note. */
  private fun merge(
    source: PaneSegment,
    translation: TranslatedSegment,
  ): PaneSegment {
    val failed = translation.status == TranslationStatus.FAILED
    return source.copy(translation = if (failed) null else translation.text, status = translation.status)
  }

  /** Shows a loading [stage] of [page] while the pane still waits for that page's text. */
  private fun showStage(
    page: Int,
    stage: LoadingStage,
  ) {
    // Called on the extraction's thread; the state is changed on the main thread.
    viewModelScope.launch {
      if (_pane.value == PaneState.Loading(page, LoadingStage.PAGE_TEXT)) publish(PaneState.Loading(page, stage))
    }
  }

  /** Whether an OCR page of a book in [code] would read better with the quality pack. */
  private suspend fun needsQualityPack(code: String?): Boolean {
    if (code == null || LanguageCodes.primary(code) !in OcrQualityPack.LANGUAGES) return false
    val installed = qualityInstalled ?: withContext(ioDispatcher) { ocrQualityInstalled() }.also { qualityInstalled = it }
    return !installed
  }

  /**
   * A pack was installed or removed: a pane waiting for a missing pack tries again, the quality
   * pack is looked up again, and pages kept with the quality hint are prepared again so the hint
   * disappears once the pack is there.
   */
  private fun onPacksChanged() {
    qualityInstalled = null
    if (_pane.value is PaneState.MissingPack) retry()
    val stale = cache.filterValues { it is PaneState.Ready && it.ocrQualityLow }.keys
    if (stale.isEmpty()) return
    stale.forEach { cache.remove(it) }
    if (_panePage.value in stale) replan()
  }

  /**
   * Pages `max(0, page - 2)..page + 1` read in the order page, page + 1, page - 1, page - 2. A
   * neighbour that cannot be read counts as an empty page; only the page itself must be readable.
   */
  private suspend fun window(
    page: Int,
    code: String,
    priority: Int,
    onStage: (PageStage) -> Unit,
  ): List<PageText> {
    val first = maxOf(0, page - 2)
    val last = minOf(page + 1, pageCount - 1)
    val texts = HashMap<Int, PageText>()
    for (index in listOf(page, page + 1, page - 1, page - 2)) {
      if (index !in first..last) continue
      texts[index] =
        if (index == page) {
          text.pageText(index, code, priority, onStage)
        } else {
          try {
            text.pageText(index, code, priority)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            PageText(index, PageOrigin.EMPTY, emptyList(), emptyList())
          }
        }
    }
    return (first..last).map { texts.getValue(it) }
  }

  private fun finish(
    page: Int,
    state: PaneState,
  ) {
    cache[page] = state
    publish(state)
  }

  /** Shows [state] only when it belongs to the page the pane shows now. */
  private fun publish(state: PaneState) {
    if (state.pageIndex() != _panePage.value) return
    _pane.value = state
    updateSelection()
  }

  private fun suggestOcr() {
    if (ocrPromptHandled || _ocrPrompt.value) return
    if (ocrPromptDone()) {
      ocrPromptHandled = true
      return
    }
    _ocrPrompt.value = true
  }

  /**
   * Derives the selection from the pane. After a page change, a sentence that also lies on the new
   * page (one that crosses the page break) stays selected; any other selection is cleared once the
   * new page's sentences are known. While the page is still loading, the selection is left as it is.
   */
  private fun updateSelection() {
    val id = selectedId
    val state = _pane.value
    if (selectionOnOtherPage && state is PaneState.Loading) return
    val segment =
      id?.let { wanted ->
        when (state) {
          is PaneState.Ready -> state.segments
          is PaneState.Failed -> state.segments
          else -> emptyList()
        }.firstOrNull { it.id == wanted }
      }
    if (selectionOnOtherPage) {
      selectionOnOtherPage = false
      if (segment == null) {
        selectedId = null
        savedStateHandle.remove<String>(KEY_SELECTED)
      }
    }
    _selection.value =
      segment?.let {
        val rects =
          it.pageSpans
            .filter { span -> span.pageIndex !in untrustedPages && span.rects.isNotEmpty() }
            .associate { span -> span.pageIndex to span.rects }
        SegmentSelection(it.id, rects)
      }
  }

  private fun clampPage(pageIndex: Int): Int = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

  private fun locale(code: String): Locale = Locale.forLanguageTag(LanguageCodes.primary(code))

  companion object {
    /** Pages after the visible one that are prepared ahead. */
    const val PREFETCH_PAGES = 2

    /** How long the pane waits for language detection before it offers the choice. */
    const val LANGUAGE_TIMEOUT_MS = 20_000L

    private const val CACHE_PAGES = 8
    private const val LOAD_FACTOR = 0.75f
    private const val TAG = "BookTextViewModel"
    internal const val KEY_PANE_PAGE = "panePage"
    internal const val KEY_SELECTED = "selected"
    internal const val KEY_READER_PAGE = "readerPage"
  }
}

/** What the reader tells the user about [e]; its message stays in the log. */
internal fun failureReason(e: Exception): FailureReason =
  when (e) {
    is PageExtractionException -> e.reason
    is TranslationFailedException -> FailureReason.TRANSLATION_FAILED
    else -> FailureReason.INTERNAL
  }

/** The page a pane state belongs to; [PaneState.LanguageUnknown] belongs to every page. */
internal fun PaneState.pageIndex(): Int? =
  when (this) {
    is PaneState.Loading -> pageIndex
    is PaneState.Ready -> pageIndex
    is PaneState.MissingPack -> pageIndex
    is PaneState.Failed -> pageIndex
    is PaneState.EmptyPage -> pageIndex
    PaneState.LanguageUnknown -> null
  }
