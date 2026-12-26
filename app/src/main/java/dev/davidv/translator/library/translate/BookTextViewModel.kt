package dev.davidv.translator.library.translate

import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OtaMeaning
import dev.davidv.translator.library.ottoman.OtaSpanIndex
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.ottoman.OttomanPageOcr
import dev.davidv.translator.library.ottoman.OttomanPane
import dev.davidv.translator.library.ottoman.OttomanPreferences
import dev.davidv.translator.library.ottoman.OttomanSegmentView
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.OcrQualityPack
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TranslationFailedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.bindings.OtaLevel
import uniffi.bindings.QuoteKind

/**
 * Text and translation state of the pane for one book.
 *
 * The pane shows [panePage], which starts on the reader's [initialPage]. It follows the reader
 * through [onReaderPage] and can be moved on its own with [showPanePage]. Pages are prepared only
 * while the pane is on screen ([effectiveViewMode] is not [ViewMode.ORIGINAL]): with the page
 * shown alone no page text, OCR or translation work is queued, while the book's language is still
 * resolved. Each move replaces the plan: the visible page is prepared at
 * [HeavyWorkQueue.PRIORITY_VISIBLE_PAGE], then the next [PREFETCH_PAGES] pages at
 * [HeavyWorkQueue.PRIORITY_PREFETCH], and the jobs of the previous plan are cancelled. [pane]
 * only ever carries a result for the page it shows, so a late result of an earlier page never
 * replaces the current one.
 *
 * Pages are read, segmented and translated by the book's shared [PagePipeline] through [text], so
 * the pane shows the same sentences as every other reader of the book; a book that is not
 * translated never reaches the translator.
 *
 * Every state is changed on the main thread. The language is resolved by the application
 * services, so leaving the screen never throws away a detection in progress. While it runs the
 * pane says so and offers the language choice; "unknown" is shown only when detection ends so.
 *
 * A missing pack is downloaded from the pane through [packs], only after the user confirms the
 * offer ([packDownload]); a pack the catalog cannot plan opens the language manager instead.
 *
 * A page of an Ottoman book is never translated: each sentence in Arabic script carries its
 * original with the recognizer's word marks and its quotation class ([quoteKind]), and the page
 * says how it was read ([OtaPageInfo]).
 */
class BookTextViewModel(
  private val bookId: String,
  private val pageCount: Int,
  private val initialPage: Int = 0,
  private val text: BookTextAccess,
  private val settingsDao: BookSettingsDao,
  private val enqueueOcrQualityPack: () -> Unit,
  private val ocrQualityInstalled: () -> Boolean,
  private val ocrEngineReady: () -> Boolean,
  private val ocrPromptDone: () -> Boolean,
  private val markOcrPromptDone: () -> Unit,
  private val savedStateHandle: SavedStateHandle,
  private val packChanges: Flow<Unit> = emptyFlow(),
  private val packs: PanePacks = PanePacks.None,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val ottomanNoteShown: () -> Boolean = { true },
  private val markOttomanNoteShown: () -> Unit = {},
  private val ottomanOcrMissing: () -> Boolean = { false },
  private val enqueueOttomanOcrPack: () -> Unit = {},
  private val quoteKind: (String) -> QuoteKind = { QuoteKind.NONE },
  private val ottoman: OttomanPane? = null,
  private val ottomanPreferences: OttomanPreferences? = null,
  private val madeByScanner: suspend () -> Boolean = { false },
) : ViewModel() {
  /** Why the language phase stopped without a usable language. */
  private sealed interface LanguageProblem {
    data object Unknown : LanguageProblem

    data object MissingOcr : LanguageProblem

    data object Error : LanguageProblem
  }

  private val _panePage = MutableStateFlow(clampPage(savedStateHandle.get<Int>(KEY_PANE_PAGE) ?: initialPage))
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

  private val _ottomanNote = MutableStateFlow(false)

  private val _languageSuggestion = MutableStateFlow<String?>(null)

  /**
   * While the book's language is unknown, the language the pane page alone reads as (see
   * [BookTextAccess.pageLanguage]), offered to the user; null otherwise. Each page the pane shows
   * is probed once.
   */
  val languageSuggestion: StateFlow<String?> = _languageSuggestion.asStateFlow()
  private var probeJob: Job? = null
  private val probedPages = HashMap<Int, String?>()

  private val _otaLayer = MutableStateFlow(OtaLayer.DEFAULT)

  /** The layer the pane shows for an Ottoman book; stored per book. */
  val otaLayer: StateFlow<OtaLayer> = _otaLayer.asStateFlow()

  private val _otaStacked = MutableStateFlow(false)

  /** True when the pane shows every Ottoman sentence in its three layers one under another. */
  val otaStacked: StateFlow<Boolean> = _otaStacked.asStateFlow()

  private val _otaNotesFolded = MutableStateFlow(true)

  /** True while the notes of an Ottoman page are folded into one row; the choice holds for every book. */
  val otaNotesFolded: StateFlow<Boolean> = _otaNotesFolded.asStateFlow()

  private val _otaFontScale = MutableStateFlow(OttomanPreferences.DEFAULT_FONT_SCALE)

  /** How much larger than body text Arabic-script text is drawn (Settings > Ottoman Turkish). */
  val otaFontScale: StateFlow<Float> = _otaFontScale.asStateFlow()

  /** The sentences and window each kept Ottoman page was prepared from, for saving corrections. */
  private val otaPrepared =
    object : LinkedHashMap<Int, Pair<List<Segment>, List<PageText>>>(CACHE_PAGES, LOAD_FACTOR, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Pair<List<Segment>, List<PageText>>>): Boolean =
        size > CACHE_PAGES
    }

  private val otaMessages = Channel<OtaMessage>(Channel.BUFFERED)

  /** One-off notes of the Latin layer for the screen to announce (a saved reading). */
  val otaEvents: Flow<OtaMessage> = otaMessages.receiveAsFlow()

  /**
   * True from the first time detection names this book Ottoman Turkish until the note is
   * dismissed or the user chooses a language; see [dismissOttomanNote]. A book shows it once.
   */
  val ottomanNote: StateFlow<Boolean> = _ottomanNote.asStateFlow()

  private var selectedId: String? = savedStateHandle.get<String>(KEY_SELECTED)

  // Set when the pane moves to another page with a sentence selected: the selection is kept while
  // that page is prepared and cleared once its sentences are known and do not include it.
  private var selectionOnOtherPage = false
  private var language: BookLanguage? = null
  private var languageProblem: LanguageProblem? = null
  private var languageJob: Job? = null
  private var planJob: Job? = null
  private var ocrPromptHandled = false

  // The book's text layer choice, read once and then kept in step with [setTrust].
  private var trustChoice: Boolean? = null

  // Whether the quality pack is installed, read once per session and again after a pack change.
  private var qualityInstalled: Boolean? = null

  private val languageManagerRequests = Channel<Unit>(Channel.CONFLATED)

  /**
   * Asks the screen to open the language manager; emitted when a missing pack cannot be offered
   * from the pane, such as the OCR pack of a book whose language is not known yet.
   */
  val openLanguageManager: Flow<Unit> = languageManagerRequests.receiveAsFlow()

  private val _packDownload = MutableStateFlow<PackDownload>(PackDownload.Idle)
  val packDownload: StateFlow<PackDownload> = _packDownload.asStateFlow()
  private var packJob: Job? = null

  // The pack kind whose empty offer already prepared the page again; cleared by a page result.
  private var emptyOfferRetried: MissingPackKind? = null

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
    if (ottoman != null) {
      viewModelScope.launch {
        val stored =
          try {
            withContext(ioDispatcher) { settingsDao.get(bookId)?.otaLayer }
          } catch (e: SQLiteException) {
            Log.w(TAG, "Ottoman layer could not be read", e)
            null
          }
        val prefs = ottomanPreferences?.let { p -> withContext(ioDispatcher) { Triple(p.defaultLayer, p.stacked, p.fontScale) } }
        // A book the user has not set a layer for opens in the default layer of the settings.
        _otaLayer.value = if (stored == null && prefs != null) prefs.first else OtaLayer.of(stored)
        if (prefs != null) {
          _otaStacked.value = prefs.second
          _otaFontScale.value = prefs.third
        }
        ottomanPreferences?.let { p -> _otaNotesFolded.value = withContext(ioDispatcher) { p.notesFolded } }
      }
      // A lexicon pack installed or removed changes every reading: kept pages are read again.
      viewModelScope.launch {
        ottoman.changes.collect { rereadOttomanPages() }
      }
    }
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

  /**
   * Shows [mode] at once and stores it for the book; a failed write only loses the memory of it.
   * Hiding the pane stops its page work; showing it again prepares the pane page.
   */
  fun setViewMode(mode: ViewMode) {
    showViewMode(mode)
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
   * Hides the pane until the book is closed, without storing the choice: a page whose writing
   * could not be read does not turn the pane off on the book's later pages or later openings.
   */
  fun hidePaneForSession() = showViewMode(ViewMode.ORIGINAL)

  private fun showViewMode(mode: ViewMode) {
    val wasShown = paneShown()
    _settings.value = (_settings.value ?: BookTextSettings(null, false, mode)).copy(viewMode = mode)
    when {
      !paneShown() -> planJob?.cancel()
      !wasShown -> replan()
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
    // A language the user names is never reported as detected.
    _ottomanNote.value = false
    val ottoman = AppLanguages.isOttoman(code)
    if (ottoman) markOttomanNoteShown()
    resolveLanguage {
      text.setLanguage(code, translate && !ottoman)
      // An Ottoman book is read in its layer pane, so choosing it on a book shown as images alone
      // brings the pane up; a text-only view is kept.
      if (ottoman) showOttomanPane()
    }
  }

  private suspend fun showOttomanPane() {
    try {
      withContext(ioDispatcher) {
        val stored = settingsDao.get(bookId)?.viewMode
        if (stored == null || stored == ViewMode.ORIGINAL.name) {
          settingsDao.insertIfAbsent(BookSettingsEntity(bookId, null, translate = false, viewMode = null))
          settingsDao.setViewMode(bookId, ViewMode.BOTH.name)
        }
      }
    } catch (e: SQLiteException) {
      Log.w(TAG, "View mode was not saved", e)
    }
  }

  /** Reads the book in [languageSuggestion], as if the user had chosen it. */
  fun useSuggestedLanguage() {
    val code = _languageSuggestion.value ?: return
    setSourceLanguage(code, translate = code != TARGET_LANGUAGE_CODE)
  }

  /** Hides the "detected as Ottoman Turkish" note; it was already counted as shown. */
  fun dismissOttomanNote() {
    _ottomanNote.value = false
  }

  /**
   * Shows [layer] for this Ottoman book at once (every kept page carries all layers) and stores
   * it; a failed write only loses the memory of it.
   */
  fun setOtaLayer(layer: OtaLayer) {
    _otaLayer.value = layer
    viewModelScope.launch {
      try {
        withContext(ioDispatcher) {
          settingsDao.insertIfAbsent(BookSettingsEntity(bookId, null, translate = false, viewMode = null))
          settingsDao.setOtaLayer(bookId, layer.name)
        }
      } catch (e: SQLiteException) {
        Log.w(TAG, "Ottoman layer was not saved", e)
      }
    }
  }

  /**
   * Shows every Ottoman sentence in its three layers one under another, or one layer at a time;
   * the choice holds for every book.
   */
  fun setOtaStacked(stacked: Boolean) {
    _otaStacked.value = stacked
    val prefs = ottomanPreferences ?: return
    viewModelScope.launch { withContext(ioDispatcher) { prefs.stacked = stacked } }
  }

  /** Folds the notes of every Ottoman page into one row, or opens them; the choice holds for every book. */
  fun setOtaNotesFolded(folded: Boolean) {
    _otaNotesFolded.value = folded
    val prefs = ottomanPreferences ?: return
    viewModelScope.launch { withContext(ioDispatcher) { prefs.notesFolded = folded } }
  }

  /**
   * What the meaning card shows for word [token] of sentence [segmentId]: the records of the word
   * as written or of the record its reading used, that the word is not in the lexicon (and whether
   * the pack is missing), or [OtaMeaning.Failed] when the lexicon could not be searched.
   */
  suspend fun otaMeaning(
    segmentId: String,
    token: Int,
  ): OtaMeaning {
    val pane = ottoman ?: return OtaMeaning.Failed
    val view = otaView(segmentId) ?: return OtaMeaning.Failed
    val word = view.layers?.tokens?.getOrNull(token) ?: return OtaMeaning.Failed
    return try {
      pane.lookup(word, view.lexiconVersion)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Lexicon lookup failed", e)
      OtaMeaning.Failed
    }
  }

  /**
   * Saves the user's [text] for word [token] of sentence [segmentId] in [layer], only here or
   * [everywhere], and reads the kept pages again so every page that has the word shows it. Without
   * [layer] the text is the word's reading (`LATN`) whichever layer is shown: the present-day layer
   * is made from the reading, so both layers show it. `MODERN` changes only the present-day word.
   */
  fun saveOtaReading(
    segmentId: String,
    token: Int,
    text: String,
    everywhere: Boolean,
    layer: OtaLayer? = null,
  ) {
    val pane = ottoman ?: return
    val (segment, window) = otaSegment(segmentId) ?: return
    val sentence = otaSentence(segmentId) ?: return
    val word = sentence.tokens.getOrNull(token) ?: return
    val saveLayer = if (layer == OtaLayer.MODERN) OtaLayer.MODERN else OtaLayer.LATN
    viewModelScope.launch {
      try {
        pane.saveReading(segment, window, word, saveLayer, text, everywhere)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Reading was not saved", e)
        return@launch
      }
      otaMessages.trySend(OtaMessage.SAVED)
      rereadOttomanPages()
    }
  }

  /** Reads sentence [segmentId] as Ottoman text rather than an Arabic or Persian quotation. */
  fun setOtaNotQuote(segmentId: String) {
    val pane = ottoman ?: return
    val (segment, window) = otaSegment(segmentId) ?: return
    viewModelScope.launch {
      try {
        pane.setQuoteOff(segment, window)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Quotation choice was not saved", e)
        return@launch
      }
      rereadOttomanPages()
    }
  }

  private fun otaSegment(segmentId: String): Pair<Segment, List<PageText>>? =
    otaPrepared.values.firstNotNullOfOrNull { (segments, window) -> segments.firstOrNull { it.id == segmentId }?.let { it to window } }

  private fun otaView(segmentId: String) =
    cache.values.firstNotNullOfOrNull { state ->
      (state as? PaneState.Ready)?.segments?.firstOrNull { it.id == segmentId }?.ota?.takeIf { it.layers != null }
    }

  private fun otaSentence(segmentId: String) = otaView(segmentId)?.layers

  /**
   * Drops the kept pages and reads the pane page again. The page on screen stays until its new
   * reading is ready, so the pane does not jump back to its top after a correction.
   */
  private fun rereadOttomanPages() {
    cache.clear()
    replan(keepShown = true)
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

  /**
   * Keeps this book's text layers even where the Ottoman quality gate rejected them, and prepares
   * the pages again, so the pane page and every page read from its image without the user asking
   * are read from their layer.
   */
  fun useTextLayer() = setTrust(true)

  /** Undoes [useTextLayer]: pages whose layer the quality gate rejected are read from their image again. */
  fun readFromImage() = setTrust(false)

  private fun setTrust(trust: Boolean) {
    val page = _panePage.value
    viewModelScope.launch {
      try {
        text.setTrustTextLayer(trust, page)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // A setting that was not saved or a book that cannot be opened leaves the pages as they are.
        Log.w(TAG, "Text layer choice was not applied", e)
        return@launch
      }
      trustChoice = trust
      cache.clear()
      replan()
    }
  }

  /**
   * Undoes [recognizeAgain] on the pane page: the page is read as the book's choice says, from its
   * text layer when that passes the gate or is trusted. The neighbouring pages are prepared again too.
   */
  fun readFromLayer() {
    val page = _panePage.value
    viewModelScope.launch {
      try {
        text.readFromLayer(page)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Page $page could not be read from its layer", e)
        return@launch
      }
      for (index in page - 1..page + 1) cache.remove(index)
      if (page == _panePage.value) replan()
    }
  }

  /**
   * Reads the pane page again from its image with the Ottoman recognizer, whatever its text layer
   * holds. Without the recognizer its files are fetched first; the request waits for them. The
   * neighbouring pages are prepared again too, since a sentence may run over from this page.
   */
  fun recognizeAgain() {
    val page = _panePage.value
    viewModelScope.launch {
      try {
        if (withContext(ioDispatcher) { ottomanOcrMissing() }) enqueueOttomanOcrPack()
        text.recognizeAgain(page)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // A book file that went missing fails here; the page keeps what it shows.
        Log.w(TAG, "Page $page could not be recognized again", e)
        return@launch
      }
      for (index in page - 1..page + 1) cache.remove(index)
      if (page == _panePage.value) replan()
    }
  }

  fun downloadOcrQualityPack() {
    enqueueOcrQualityPack()
  }

  /**
   * Gets OCR for this book: an Ottoman book fetches the Ottoman recognizer's files (the Arabic
   * recognizer it reads with) when they are missing and is otherwise prepared again, since its
   * pages do not use the catalog engine; without
   * an OCR engine the OCR pack of the book's language is offered ([packDownload]); with one, the
   * quality pack is fetched when the book's language benefits from it. A page that still reports
   * a missing OCR pack gets the OCR pack offered too; otherwise the page is prepared again.
   */
  fun downloadOcrPack() {
    viewModelScope.launch {
      val missing = _pane.value as? PaneState.MissingPack
      val missingOcr = missing?.kind == MissingPackKind.OCR
      // A book the scanner made is Turkish (an Ottoman one names its language), so its OCR pack is
      // known before the book's language is.
      val code = language?.code ?: missing?.sourceLanguage ?: TARGET_LANGUAGE_CODE.takeIf { madeByScanner() }
      when {
        AppLanguages.isOttoman(code) -> offerPacks(MissingPackKind.OCR, code)
        !withContext(ioDispatcher) { ocrEngineReady() } -> offerPacks(MissingPackKind.OCR, code)
        needsQualityPack(language?.code) -> enqueueOcrQualityPack()
        missingOcr -> offerPacks(MissingPackKind.OCR, code)
        else -> retry()
      }
    }
  }

  /**
   * Offers the [kind] pack for a book in [sourceLanguage] (the book's language when null),
   * whatever the pane shows; narration asks for it when a page it reads needs that pack.
   */
  fun downloadPack(
    kind: MissingPackKind,
    sourceLanguage: String?,
  ) {
    viewModelScope.launch { offerPacks(kind, sourceLanguage ?: language?.code) }
  }

  /** Offers the translation pack(s) the shown page is missing; see [packDownload]. */
  fun downloadTranslationPack() {
    val missing = _pane.value as? PaneState.MissingPack ?: return
    viewModelScope.launch { offerPacks(MissingPackKind.TRANSLATION, missing.sourceLanguage ?: language?.code) }
  }

  /** Starts the download the user confirmed. */
  fun confirmPackDownload() {
    val offer = (_packDownload.value as? PackDownload.Confirm)?.offer ?: return
    startPackDownload(offer)
  }

  /** Starts a failed download again. */
  fun retryPackDownload() {
    val offer = (_packDownload.value as? PackDownload.Failed)?.offer ?: return
    startPackDownload(offer)
  }

  /** Closes the confirmation or the failure without downloading. */
  fun dismissPackDownload() {
    if (_packDownload.value !is PackDownload.Running) _packDownload.value = PackDownload.Idle
  }

  /** Stops a running download; the packs it already installed stay. */
  fun cancelPackDownload() {
    val running = _packDownload.value as? PackDownload.Running ?: return
    packJob?.cancel()
    packs.cancel(running.offer)
    _packDownload.value = PackDownload.Idle
  }

  /** Hides the OCR suggestion for good for this book. */
  fun dismissOcrPrompt() {
    _ocrPrompt.value = false
    if (!ocrPromptHandled) {
      ocrPromptHandled = true
      markOcrPromptDone()
    }
  }

  /**
   * Asks before downloading what [kind] still needs for a book in [code]. Without a language or a
   * catalog pack the language manager opens; with everything installed the page is tried again.
   */
  private suspend fun offerPacks(
    kind: MissingPackKind,
    code: String?,
  ) {
    if (_packDownload.value is PackDownload.Running) return
    // The catalog has no translation pack from Ottoman Turkish; the pane says so instead.
    if (kind == MissingPackKind.TRANSLATION && AppLanguages.isOttoman(code)) return
    // Ottoman Turkish is read by the Ottoman recognizer, whose files no catalog OCR offer installs
    // (the catalog's Arabic offer is another recognizer): they are fetched at once when missing,
    // otherwise the page is tried again. An OCR request for an Ottoman book is Ottoman whatever
    // code its caller names, since every page of such a book is read by that recognizer.
    if (kind == MissingPackKind.OCR && (AppLanguages.isOttoman(code) || AppLanguages.isOttoman(language?.code))) {
      if (withContext(ioDispatcher) { ottomanOcrMissing() }) enqueueOttomanOcrPack() else retry()
      return
    }
    val offer = code?.let { withContext(ioDispatcher) { packs.offer(kind, it) } }
    // Nothing to download while the page still misses the pack a second time means the catalog
    // and the engine disagree; only the language manager can sort that out.
    val nothingHelped = offer != null && offer.parts.isEmpty() && emptyOfferRetried == kind
    when {
      offer == null || nothingHelped -> {
        emptyOfferRetried = null
        languageManagerRequests.trySend(Unit)
      }
      offer.parts.isEmpty() -> {
        emptyOfferRetried = kind
        retry()
      }
      else -> _packDownload.value = PackDownload.Confirm(offer)
    }
  }

  /**
   * Downloads the parts of [offer] one after the other, each only once the one before it is
   * installed, and follows them until the last ends or one fails. The percentage is of the whole
   * offer. A finished download leaves the pane to the pack change it causes, which prepares the
   * page again.
   */
  private fun startPackDownload(offer: PackOffer) {
    packJob?.cancel()
    _packDownload.value = PackDownload.Running(offer, 0)
    packJob =
      viewModelScope.launch {
        val total = offer.sizeBytes
        var installed = 0L
        for (part in offer.parts) {
          val single = offer.copy(parts = listOf(part))
          packs.start(single)
          val end =
            packs
              .progress(single)
              .onEach {
                if (it is PackProgress.Running) {
                  val done = installed + (it.fraction * part.sizeBytes).toLong()
                  _packDownload.value = PackDownload.Running(offer, percent(if (total > 0) done.toFloat() / total else 0f))
                }
              }.first { it !is PackProgress.Running }
          if (end == PackProgress.Failed) {
            _packDownload.value = PackDownload.Failed(offer)
            return@launch
          }
          installed += part.sizeBytes
        }
        _packDownload.value = PackDownload.Idle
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
    // The pane says the language is being worked out, with the choice offered, until the
    // resolver answers; an unknown language is shown only once detection has ended.
    languageJob =
      viewModelScope.launch {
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
          }
        if (resolved != null) applyLanguage(resolved) else showCurrent()
      }
  }

  private suspend fun applyLanguage(found: BookLanguage) {
    // No translation pack reads Ottoman Turkish; its pages are read through their layers.
    val resolved = if (AppLanguages.isOttoman(found.code)) found.copy(translate = false) else found
    val stored =
      try {
        settingsDao.get(bookId)?.viewMode?.let { name -> ViewMode.entries.firstOrNull { it.name == name } }
      } catch (e: SQLiteException) {
        Log.w(TAG, "Book settings could not be read", e)
        null
      }
    // An unknown language keeps the pane on screen, where the language is chosen, and an Ottoman
    // book opens on its layers (original, Latin script, present-day Turkish) beside the page.
    val defaultMode =
      if (resolved.code != null && !resolved.translate && !AppLanguages.isOttoman(resolved.code)) ViewMode.ORIGINAL else ViewMode.BOTH
    _settings.value = BookTextSettings(resolved.code, resolved.translate, stored ?: defaultMode)
    language = resolved
    languageProblem = if (resolved.code == null) LanguageProblem.Unknown else null
    // The note lives in the pane, so it counts as shown only while the pane is on screen.
    if (AppLanguages.isOttoman(resolved.code) && paneShown() && !ottomanNoteShown()) {
      _ottomanNote.value = true
      markOttomanNoteShown()
    }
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
    if (state == PaneState.LanguageUnknown && paneShown()) probePaneLanguage(page) else dropLanguageSuggestion()
  }

  /** Asks what page [page] alone reads as, once per page, and offers it while the language is unknown. */
  private fun probePaneLanguage(page: Int) {
    probeJob?.cancel()
    if (page in probedPages) {
      _languageSuggestion.value = probedPages[page]
      return
    }
    _languageSuggestion.value = null
    probeJob =
      viewModelScope.launch {
        val code =
          try {
            text.pageLanguage(page)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "Page $page could not be probed for its language", e)
            null
          }
        probedPages[page] = code
        if (_panePage.value == page && _pane.value == PaneState.LanguageUnknown) _languageSuggestion.value = code
      }
  }

  private fun dropLanguageSuggestion() {
    probeJob?.cancel()
    _languageSuggestion.value = null
  }

  private fun replan(keepShown: Boolean = false) {
    planJob?.cancel()
    val shown = _pane.value
    if (!(keepShown && shown is PaneState.Ready && shown.pageIndex == _panePage.value)) showCurrent()
    if (!paneShown()) return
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
    val prepared =
      try {
        text.pageSegments(page, code, priority) { stage -> if (stage == PageStage.OCR) showStage(page, LoadingStage.OCR) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: MissingPackException) {
        publish(PaneState.MissingPack(page, e.kind, code))
        return false
      } catch (e: Exception) {
        // A page that cannot be read or split into sentences fails on its own; other pages go on.
        Log.w(TAG, "Text of page $page could not be prepared", e)
        publish(PaneState.Failed(page, failureReason(e), emptyList(), retryable = (e as? PageExtractionException)?.retryable == true))
        return true
      }
    prepared.window.forEach { pageText ->
      if (pageText.geometryTrusted) untrustedPages.remove(pageText.pageIndex) else untrustedPages.add(pageText.pageIndex)
      if (pageText.ocrRecommended) suggestOcr()
    }
    val segments = prepared.segments
    if (segments.isEmpty()) {
      finish(page, PaneState.EmptyPage(page))
      return true
    }
    val damaged = prepared.window.any { it.pageIndex == page && it.textDamaged }
    if (AppLanguages.isOttoman(code)) {
      // No translation pack from Ottoman Turkish exists, so the engine is never asked.
      if (translate) {
        publish(PaneState.MissingPack(page, MissingPackKind.TRANSLATION, code))
        return false
      }
      val pageText = prepared.window.first { it.pageIndex == page }
      val plain = withContext(ioDispatcher) { ottomanSegments(segments, prepared.window) }
      val layers = ottomanLayers(segments, plain, prepared.window)
      val ottoman =
        if (layers == null) {
          plain
        } else {
          plain.mapIndexed { i, s ->
            val view = s.ota ?: return@mapIndexed s
            s.copy(ota = view.copy(layers = layers.sentences.getOrNull(i), lexiconVersion = layers.lexiconVersion))
          }
        }
      otaPrepared[page] = segments to prepared.window
      val info = otaPageInfo(pageText, ottoman).withLexicon(page, ottoman)
      finish(page, PaneState.Ready(page, ottoman, translating = false, ocrQualityLow = false, textDamaged = damaged, ota = info))
      return true
    }
    val qualityLow = prepared.origin == PageOrigin.OCR && needsQualityPack(code)
    val sources = segments.map { PaneSegment(it.id, it.text, null, it.paragraphIndex, it.pageSpans) }
    if (!translate) {
      finish(page, PaneState.Ready(page, sources, translating = false, ocrQualityLow = qualityLow, textDamaged = damaged))
      return true
    }
    // Translations already cached are shown at once; only the rest waits for the engine.
    publish(PaneState.Loading(page, LoadingStage.TRANSLATION))
    val translated =
      try {
        text.translatedPageSegments(segments, code, priority) { cached ->
          val partial = sources.zip(cached) { source, translation -> translation?.let { merge(source, it) } ?: source }
          publish(PaneState.Ready(page, partial, translating = true, ocrQualityLow = qualityLow, textDamaged = damaged))
        }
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
    finish(page, PaneState.Ready(page, merge(sources, translated), translating = false, ocrQualityLow = qualityLow, textDamaged = damaged))
    return true
  }

  /** The Latin layer of an Ottoman page, or null without the transliteration engine or when it fails. */
  private suspend fun ottomanLayers(
    segments: List<Segment>,
    shown: List<PaneSegment>,
    window: List<PageText>,
  ) = ottoman?.let { pane ->
    try {
      pane.layers(segments, shown.map { it.ota }, window)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // The original stays readable; only the Latin layer is missing.
      Log.w(TAG, "Latin layer could not be made", e)
      null
    }
  }

  /**
   * [OtaPageInfo] with the lexicon pack's state, the number of guessed words in [shown] and the
   * number of the user's original-text corrections of [pageIndex] that no longer fit its text.
   */
  private suspend fun OtaPageInfo.withLexicon(
    pageIndex: Int,
    shown: List<PaneSegment>,
  ): OtaPageInfo {
    val pane = ottoman ?: return this
    val guesses = shown.sumOf { s -> s.ota?.layers?.tokens?.count { it.level == OtaLevel.GUESS } ?: 0 }
    return copy(
      lexicon = pane.lexiconState(),
      lexiconReleased = pane.lexiconReleased,
      guessWords = guesses,
      unmatchedFixes = pane.unmatchedFixes(pageIndex),
    )
  }

  /**
   * Pane sentences of an Ottoman page; a sentence without Arabic script (a Latin preface) has no
   * Ottoman original, an unreadable line keeps its mark ([OttomanSegmentView.forPane]).
   */
  private fun ottomanSegments(
    segments: List<Segment>,
    window: List<PageText>,
  ): List<PaneSegment> {
    val spans = OtaSpanIndex(window)
    return segments.map { segment ->
      val ota = OttomanSegmentView.forPane(segment, spans, quoteKind(segment.text))
      PaneSegment(segment.id, segment.text, null, segment.paragraphIndex, segment.pageSpans, ota = ota)
    }
  }

  /**
   * What the pane says about [page]. The check count is the number of marks drawn in [shown], so it
   * matches what the reader sees. A layer the gate rejected but kept because the book trusts its
   * layers is told apart from one kept only because no recognizer is installed.
   */
  private suspend fun otaPageInfo(
    page: PageText,
    shown: List<PaneSegment>,
  ): OtaPageInfo {
    val recognized = page.origin == PageOrigin.OCR
    val rejected = page.gate?.passed == false
    val shownRejected = !recognized && rejected
    val layerKept = shownRejected && !page.ocrRecommended && trustsLayer()
    val kraken = page.ocrModel == OttomanPageOcr.OCR_MODEL_PREFIX + OttomanPacks.KRAKEN_ID
    return OtaPageInfo(
      recognized = recognized,
      checkWords = if (recognized) shown.sumOf { it.ota?.originalMarks?.size ?: 0 } else 0,
      gateRejected = recognized && rejected,
      layerKept = layerKept,
      layerUsable = page.gate?.emptyLayer != true,
      layerUntrusted = shownRejected && !layerKept,
      readOnRequest = recognized && page.readOnRequest && !rejected,
      machineRead = (recognized && kraken) || (!recognized && scannerMade()),
      fallbackRecognizer = recognized && !kraken,
    )
  }

  /** Whether the app's scanner made this book, so its text layer is the app's own recognition. */
  private suspend fun scannerMade(): Boolean {
    scannerMade?.let { return it }
    return try {
      withContext(ioDispatcher) { madeByScanner() }.also { scannerMade = it }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Book origin could not be read", e)
      false
    }
  }

  private var scannerMade: Boolean? = null

  private suspend fun trustsLayer(): Boolean {
    trustChoice?.let { return it }
    return try {
      text.trustsTextLayer().also { trustChoice = it }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Text layer choice could not be read", e)
      false
    }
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

  private fun finish(
    page: Int,
    state: PaneState,
  ) {
    cache[page] = state
    emptyOfferRetried = null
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

  /** Whether the pane is on screen, so its pages are worth preparing. */
  private fun paneShown(): Boolean = effectiveViewMode(_settings.value, _pane.value) != ViewMode.ORIGINAL

  private fun clampPage(pageIndex: Int): Int = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

  companion object {
    /** Pages after the visible one that are prepared ahead. */
    const val PREFETCH_PAGES = 2

    /** How long the pane waits for language detection before it offers the choice. */

    private const val CACHE_PAGES = 8
    private const val LOAD_FACTOR = 0.75f
    private const val TAG = "BookTextViewModel"
    internal const val KEY_PANE_PAGE = "panePage"
    internal const val KEY_SELECTED = "selected"
    internal const val KEY_READER_PAGE = "readerPage"
  }
}

/** [fraction] as a whole percentage from 0 to 100. */
internal fun percent(fraction: Float): Int = (fraction * PERCENT).toInt().coerceIn(0, PERCENT)

private const val PERCENT = 100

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
