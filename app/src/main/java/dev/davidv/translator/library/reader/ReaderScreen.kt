package dev.davidv.translator.library.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.davidv.translator.Language
import dev.davidv.translator.R
import dev.davidv.translator.errors.ErrorAction
import dev.davidv.translator.errors.ErrorView
import dev.davidv.translator.errors.UserError
import dev.davidv.translator.library.narration.ui.NarrationExitDialog
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.scan.review.FailedPagesBanner
import dev.davidv.translator.library.scan.review.UnverifiedNote
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.PackDownload
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.library.translate.SegmentSelection
import dev.davidv.translator.library.translate.ViewMode
import dev.davidv.translator.library.translate.effectiveViewMode
import dev.davidv.translator.library.translate.factory
import dev.davidv.translator.library.ui.PasswordDialog
import dev.davidv.translator.ui.theme.DarkColorScheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_PAGE_DIGITS = 6

/** Below this window height the go-to-page field and its buttons share one row. */
private const val GO_TO_PAGE_SHORT_WINDOW_DP = 480

/** Widest the one-row go-to-page dialog grows. */
private val GO_TO_PAGE_ROW_MAX_WIDTH = 560.dp
private val NIGHT_BACKGROUND = Color(0xFF101010)

/** Largest share of the screen height the narration bar takes; the rest is the book's. */
private const val NARRATION_BAR_MAX_SHARE = 0.35f

/** How long a narration page turn waits for the page panel to apply it before focusing the sentence. */
private const val PAGE_TURN_WAIT_MS = 1_000L

/**
 * Below this width the top bar keeps only the main actions and moves the rest into a menu. Seven
 * actions take about 340 dp; at this width the book title keeps room beside them.
 */
private val COMPACT_TOP_BAR_WIDTH = 700.dp

/** Font scale from which a narrow reader bar puts the book title on a row of its own. */
private const val LARGE_FONT_SCALE = 1.3f

/**
 * Reader for one book: the zoomable document beside or above the text pane ([ReaderLayout]), page
 * indicator, view selector with the book language choice, go-to-page dialog, contents ([TocSheet],
 * with the chapter being read under the title), bookmarks and night mode. The position is flushed
 * when the screen stops, so leaving the app never loses it, and [onStopReading] runs then too
 * (not for a configuration change such as rotation), so the app can give back memory held for the
 * book. Below [COMPACT_TOP_BAR_WIDTH] the contents, bookmark list, fit mode and night mode move
 * into an overflow menu, so the top bar fits a phone.
 *
 * [textViewModel] supplies the pane's view model once the book is open, starting on the page the
 * reader opens on; a null result shows the page alone, without the pane or the view selector. The pane follows the reader's page and its
 * page arrows turn the book, so both panels always show one page; a tap on a sentence highlights
 * it on the page and scrolls the page to it. Night mode darkens only the page. The pane downloads a missing translation or
 * OCR pack itself after the user confirms; [onOpenLanguageManager] opens the place where every
 * pack is installed, for packs the pane cannot offer; [languages] are the catalog languages offered as the
 * book's language.
 *
 * With [narration], a narration bar sits under the panels. The sentence being heard is marked on
 * the page (on every page it covers, in front of the selection) and in the pane; a sentence
 * narration is still preparing is marked only in the pane, in a pending style. The reader follows
 * narration ([FollowController]): it turns to the page where the narrated sentence starts when
 * automatic page turning is on, and scrolls both panels to it. A drag, zoom or page change of the
 * user's own stops following until the bar's chip resumes it. Only narration of this book is
 * shown; another book's narration leaves this reader alone. Following survives rotation.
 *
 * Leaving through system Back or the top bar's back arrow while this book is heard goes through
 * [ReaderNarrationController.requestExit]: depending on the stored choice the reader asks first,
 * lets narration go on, or pauses it, and calls [onBack] once it may close. Leaving the app with
 * Home or recents does not pass here; narration goes on in the background.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
  viewModel: ReaderViewModel,
  onBack: () -> Unit,
  onRemoveFromLibrary: () -> Unit,
  onOpenLanguageManager: () -> Unit,
  languages: List<Language> = emptyList(),
  onStopReading: () -> Unit = {},
  narration: ReaderNarrationPorts? = null,
  onReview: ((sessionId: String, scanPage: Int) -> Unit)? = null,
  pageLines: (suspend (bookId: String, indices: List<Int>) -> List<List<String>>)? = null,
  textViewModel: @Composable (bookId: String, pageCount: Int, initialPage: Int, revision: Int) -> BookTextViewModel? =
    { bookId, pageCount, initialPage, revision ->
      // Qualified because the viewModel parameter hides the function of the same name. A file
      // replaced in place (new revision) gets a text model of its own.
      androidx.lifecycle.viewmodel.compose.viewModel<BookTextViewModel>(
        key = "text-$bookId-$revision",
        factory = BookTextViewModel.factory(bookId, pageCount, initialPage),
      )
    },
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val currentPage by viewModel.currentPage.collectAsStateWithLifecycle()
  var showGoTo by rememberSaveable { mutableStateOf(false) }
  var showBookmarks by rememberSaveable { mutableStateOf(false) }
  var showLanguages by rememberSaveable { mutableStateOf(false) }
  var showToc by rememberSaveable { mutableStateOf(false) }
  var showSearch by rememberSaveable { mutableStateOf(false) }
  var showTextSize by rememberSaveable { mutableStateOf(false) }
  // The words and page of the search result the reader went to; the pane marks the sentence that
  // holds them on that page until the reader leaves it, picks a sentence or starts narration.
  var searchQuery by rememberSaveable { mutableStateOf<String?>(null) }
  var searchPage by rememberSaveable { mutableIntStateOf(0) }
  val readerPrefs = rememberReaderPreferences()
  var paneTextScale by rememberSaveable { mutableFloatStateOf(readerPrefs.paneTextScale) }
  var rowShare by rememberSaveable { mutableFloatStateOf(readerPrefs.rowShare) }
  var columnShare by rememberSaveable { mutableFloatStateOf(readerPrefs.columnShare) }
  val toc by viewModel.toc.collectAsStateWithLifecycle()
  val stopReading by rememberUpdatedState(onStopReading)
  val activity = LocalContext.current.findActivity()
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
    viewModel.flushPosition()
    if (activity?.isChangingConfigurations != true) stopReading()
  }
  val ready = state as? ReaderUiState.Ready
  val text = ready?.let { textViewModel(it.bookId, it.pageSizes.size, it.initialPageIndex, it.revision) }
  val settings = text?.settings?.collectAsStateWithLifecycle()?.value
  val paneState = text?.pane?.collectAsStateWithLifecycle()?.value
  val mode = if (text == null || paneState == null) ViewMode.ORIGINAL else effectiveViewMode(settings, paneState)
  val pageRequest by viewModel.pageRequest.collectAsStateWithLifecycle()
  val narrationState = narration?.state?.collectAsStateWithLifecycle()?.value
  val narrated = if (ready != null && narrationState != null) narratedSentence(narrationState, ready.bookId) else null
  var autoPageTurn by remember(narration) { mutableStateOf(narration?.autoPageTurn ?: true) }
  // Created once the book is known: a book whose narration is paused elsewhere opens where it
  // opens and is not moved until the user plays or asks to follow.
  val follow =
    rememberSaveable(ready?.bookId, saver = followSaver(autoPageTurn)) {
      FollowController(autoPageTurn, following = ready == null || initialFollowing(narration?.state?.value, ready.bookId))
    }
  SideEffect { follow.setAutoPageTurn(autoPageTurn) }
  val following by follow.following.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  val narratedId = narrated?.item?.segmentId
  LaunchedEffect(narratedId) { if (narratedId != null) searchQuery = null }
  LaunchedEffect(text, searchQuery, searchPage) {
    if (text == null || searchQuery == null) return@LaunchedEffect
    // The pane reaches the result page after the jump; once it has, leaving that page ends the mark.
    var arrived = false
    text.panePage.collect { page ->
      if (page == searchPage) {
        arrived = true
      } else if (arrived) {
        searchQuery = null
      }
    }
  }
  // Runs for every newly narrated sentence, when following resumes and when page turning is
  // switched on. A page turn is applied before the box is focused, so the focus scroll is not
  // undone by the page request scrolling to the page top.
  LaunchedEffect(narratedId, following, autoPageTurn, mode, ready != null) {
    val item = narrated?.item ?: return@LaunchedEffect
    val decision = follow.decide(item.pageIndex, viewModel.currentPage.value)
    decision.turnToPage?.let { page ->
      viewModel.requestPage(page)
      withTimeoutOrNull(PAGE_TURN_WAIT_MS) { viewModel.pageRequest.first { it == null } }
    }
    if (decision.scrollToActive && mode != ViewMode.PANE) {
      focusTarget(narrationBoxes(NarratedSentence(item, preparing = false)), viewModel.currentPage.value)
        ?.let(viewModel::requestFocus)
    }
  }
  val narrationController = if (ready != null && narration != null) rememberReaderNarrationController(ready.bookId, narration) else null
  val back by rememberUpdatedState(onBack)
  if (narrationController != null) {
    LaunchedEffect(narrationController) { narrationController.exits.collect { back() } }
    val exitPrompt by narrationController.exitPrompt.collectAsStateWithLifecycle()
    BackHandler(enabled = ready != null && narrationState != null && narratingHere(narrationState, ready.bookId)) {
      narrationController.requestExit()
    }
    if (exitPrompt) {
      val exitRemember by narrationController.exitRemember.collectAsStateWithLifecycle()
      NarrationExitDialog(
        remember = exitRemember,
        onRememberChange = narrationController::setExitRemember,
        onContinue = narrationController::leaveAndContinue,
        onStop = narrationController::leaveAndStop,
        onStay = narrationController::stayInBook,
      )
    }
  }
  val leave = { if (narrationController != null) narrationController.requestExit() else onBack() }
  val chip = narrated?.let { follow.decide(it.item.pageIndex, currentPage).chip }
  val narrationHighlights = remember(narrated) { narrationBoxes(narrated) }
  val userInteraction = follow::onUserInteraction
  if (text != null) {
    val openLanguageManager by rememberUpdatedState(onOpenLanguageManager)
    LaunchedEffect(text, viewModel) { viewModel.currentPage.collect { text.onReaderPage(it) } }
    LaunchedEffect(text) { text.openLanguageManager.collect { openLanguageManager() } }
  }

  // Night mode darkens the whole reader, its bars, panes and dialogs, not only the page image.
  MaterialTheme(colorScheme = if (ready?.nightMode == true) DarkColorScheme else MaterialTheme.colorScheme) {
    BoxWithConstraints {
      val compact = maxWidth < COMPACT_TOP_BAR_WIDTH
      val barMaxHeight = maxHeight * NARRATION_BAR_MAX_SHARE
      Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
          if (ready != null && narrationController != null && narrationState != null) {
            Column {
              // The text pane shows a pack download itself; with the page alone it is shown here,
              // so the panels the user chose stay as they are.
              if (text != null && mode == ViewMode.ORIGINAL) PackDownloadPanel(text, languages, onOpenLanguageManager)
              ReaderNarrationControls(
                controller = narrationController,
                state = narrationState,
                bookId = ready.bookId,
                follow = follow,
                chip = chip,
                autoPageTurn = autoPageTurn,
                onAutoPageTurn = { value ->
                  autoPageTurn = value
                  narration?.autoPageTurn = value
                  follow.setAutoPageTurn(value)
                },
                readerPage = currentPage,
                pageCount = ready.pageSizes.size,
                selection = text?.selection?.collectAsStateWithLifecycle()?.value,
                text = text,
                snackbar = snackbar,
                maxHeight = barMaxHeight,
                onChip = {
                  when (chip) {
                    FollowChip.FOLLOW -> follow.resume()
                    FollowChip.GO_TO_NARRATED_PAGE -> narrated?.let { viewModel.requestPage(it.item.pageIndex) }
                    null -> Unit
                  }
                },
                onChooseLanguage = { if (text != null) showLanguages = true },
                onOpenLanguageManager = onOpenLanguageManager,
                onTurnPage = viewModel::requestPage,
              )
            }
          }
        },
        topBar = {
          val chapter = ready?.let { chapterAt(toc, currentPage) }
          // A narrow bar at a large font leaves the title no room beside the actions, so the title
          // gets a full-width row of its own under them.
          val titleBelow = compact && LocalDensity.current.fontScale >= LARGE_FONT_SCALE
          Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
            TopAppBar(
              title = {
                if (ready != null && !titleBelow) ReaderTitle(ready.title, chapter, compact)
              },
              expandedHeight = if (titleBelow) TopAppBarDefaults.TopAppBarExpandedHeight else readerBarHeight(chapter != null, compact),
              navigationIcon = {
                IconButton(onClick = leave) {
                  Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
                }
              },
              actions = {
                if (ready != null) {
                  PageIndicator(
                    page = currentPage + 1,
                    pageCount = ready.pageSizes.size,
                    onClick = { showGoTo = true },
                  )
                  if (text != null) {
                    ViewModeMenu(
                      mode = mode,
                      translate = settings?.translate ?: true,
                      onSelect = text::setViewMode,
                      onChooseLanguage = { showLanguages = true },
                      // Only an Ottoman book is read by a recognizer the user can ask to read a page again.
                      onRecognizeAgain = if (AppLanguages.isOttoman(settings?.sourceLanguage)) text::recognizeAgain else null,
                    )
                  }
                  ReaderActions(
                    ready = ready,
                    compact = compact,
                    bookmarked = currentPage in ready.bookmarks,
                    onToggleBookmark = { viewModel.toggleBookmark(currentPage) },
                    onShowBookmarks = { showBookmarks = true },
                    onShowToc = {
                      viewModel.onTocOpened()
                      showToc = true
                    },
                    onToggleNight = viewModel::toggleNightMode,
                    onToggleFit = viewModel::toggleFitMode,
                    onSearch = if (pageLines != null) ({ showSearch = true }) else null,
                    onTextSize = if (text != null) ({ showTextSize = true }) else null,
                  )
                }
              },
            )
            if (ready != null && titleBelow) {
              Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                ReaderTitle(ready.title, chapter, compact = true)
              }
            }
          }
        },
      ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
          when (val s = state) {
            is ReaderUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is ReaderUiState.Error -> ReaderErrorView(s.reason, leave, onRemoveFromLibrary, Modifier.align(Alignment.Center))
            is ReaderUiState.NeedsPassword ->
              PasswordDialog(
                wrongPassword = s.wrongPassword,
                checking = s.checking,
                onSubmit = viewModel::submitPassword,
                onCancel = leave,
              )
            is ReaderUiState.Ready ->
              key(s.revision) {
                val document = viewModel.document
                if (document != null) {
                  val selection = text?.selection?.collectAsStateWithLifecycle()?.value
                  // Handwriting nobody checked is marked on its page and in the pane, with the way to
                  // review it while the scan session is kept.
                  val scan = s.scan
                  val shownPanePage = text?.panePage?.collectAsStateWithLifecycle()?.value
                  val review =
                    { page: Int ->
                      val session = scan?.reviewSessionId
                      if (scan != null && session != null && onReview != null) {
                        { onReview(session, scan.scanPage(page)) }
                      } else {
                        null
                      }
                    }
                  ReaderLayout(
                    mode = mode,
                    rowShare = rowShare,
                    columnShare = columnShare,
                    onShareChange = { row, share -> if (row) rowShare = share else columnShare = share },
                    onShareCommit = {
                      readerPrefs.rowShare = rowShare
                      readerPrefs.columnShare = columnShare
                    },
                    original = { originalModifier ->
                      Column(originalModifier) {
                        // Beside or above the pane on the same page, the pane's note says it once.
                        val paneSaysIt = mode == ViewMode.BOTH && shownPanePage == currentPage
                        s.failedPages?.let { failed ->
                          FailedPagesBanner(
                            pages = failed.pages,
                            running = failed.running,
                            onRecognizeAgain = viewModel::recognizeFailedPagesAgain,
                          )
                        }
                        if (scan != null && scan.unverified(currentPage) && !paneSaysIt) UnverifiedNote(onReview = review(currentPage))
                        ZoomableDocument(
                          document = document,
                          pageSizes = s.pageSizes,
                          initialPageIndex = s.initialPageIndex,
                          initialOffsetFraction = s.initialOffsetFraction,
                          nightMode = s.nightMode,
                          fitMode = s.fitMode,
                          pageRequest = pageRequest,
                          onPageRequestApplied = viewModel::onPageRequestApplied,
                          onVisiblePositionChanged = viewModel::onVisiblePositionChanged,
                          modifier =
                            Modifier
                              .weight(1f)
                              .fillMaxWidth()
                              .background(if (s.nightMode) NIGHT_BACKGROUND else MaterialTheme.colorScheme.surfaceVariant),
                          highlights = selection?.rectsByPage.orEmpty(),
                          narrationHighlights = narrationHighlights,
                          focusRequests = viewModel.focusRequests,
                          onUserScroll = userInteraction,
                          onPageRendered = viewModel::onPageRendered,
                          onPageTap = { page, x, y ->
                            // A sentence tapped on the page is chosen as if tapped in the pane beside it.
                            val pane = text?.pane?.value as? PaneState.Ready
                            val id = pane?.takeIf { mode == ViewMode.BOTH }?.let { sentenceAtPagePoint(it.segments, page, x, y) }
                            if (id != null) {
                              userInteraction()
                              searchQuery = null
                              text.select(id)
                            }
                          },
                          onPageSwipe = { step -> viewModel.requestPage((currentPage + step).coerceIn(0, s.pageSizes.size - 1)) },
                        )
                      }
                    },
                    pane = { paneModifier ->
                      if (text != null) {
                        val panePage by text.panePage.collectAsStateWithLifecycle()
                        Column(paneModifier) {
                          if (scan != null && scan.unverified(panePage)) UnverifiedNote(onReview = review(panePage))
                          ReaderPane(
                            text = text,
                            readerPage = currentPage,
                            pageCount = s.pageSizes.size,
                            selection = selection,
                            languages = languages,
                            onSelect = { id ->
                              // A chosen sentence stays in view; following would move it away.
                              userInteraction()
                              searchQuery = null
                              text.select(id)
                              // The page is scrolled only while it is on screen beside the pane.
                              val boxes = text.selection.value?.rectsByPage.orEmpty()
                              if (mode == ViewMode.BOTH) focusTarget(boxes, text.panePage.value)?.let(viewModel::requestFocus)
                            },
                            onSync = {
                              userInteraction()
                              viewModel.requestPage(text.panePage.value)
                            },
                            onTurnPage = { page ->
                              userInteraction()
                              viewModel.requestPage(page)
                            },
                            onOpenLanguageManager = onOpenLanguageManager,
                            onChooseLanguage = { showLanguages = true },
                            // Beside the page ("İkisi") a translation stands over its source; alone, the
                            // pane reads like a book.
                            pairs = mode == ViewMode.BOTH,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            narrated = narrated,
                            follow = following,
                            onUserInteraction = userInteraction,
                            textScale = paneTextScale,
                            searchMark = searchQuery?.let { SearchMark(it, searchPage) },
                          )
                        }
                      }
                    },
                  )
                }
              }
          }
        }
      }
    }
  }

  if (ready != null && showGoTo) {
    GoToPageDialog(
      pageCount = ready.pageSizes.size,
      onGo = { page ->
        userInteraction()
        viewModel.requestPage(page - 1)
        showGoTo = false
      },
      onDismiss = { showGoTo = false },
    )
  }
  if (text != null && showLanguages) {
    BookLanguageDialog(
      languages = languages,
      onChoose = { code, translate ->
        text.setSourceLanguage(code, translate)
        showLanguages = false
      },
      onDismiss = { showLanguages = false },
      currentLanguage = settings?.sourceLanguage,
      currentTranslate = settings?.translate ?: true,
    )
  }
  if (ready != null && showToc) {
    // A jump from the contents is the user's own page change: following narration stops and the
    // narration bar offers to follow again, as for a bookmark or the go-to-page dialog.
    TocSheet(
      model = toc,
      pageCount = ready.pageSizes.size,
      currentPage = currentPage,
      onGo = { page ->
        userInteraction()
        viewModel.requestPage(page)
        showToc = false
      },
      onDismiss = { showToc = false },
    )
  }
  if (ready != null && showSearch && pageLines != null) {
    val search =
      remember(ready.bookId, ready.pageSizes.size) { BookSearch(ready.pageSizes.size) { pages -> pageLines(ready.bookId, pages) } }
    ReaderSearchSheet(
      search = search,
      onGo = { page, query ->
        userInteraction()
        searchQuery = query
        searchPage = page
        viewModel.requestPage(page)
        showSearch = false
      },
      onDismiss = { showSearch = false },
    )
  }
  if (showTextSize) {
    PaneTextSizeDialog(
      scale = paneTextScale,
      onChange = { scale ->
        paneTextScale = scale
        readerPrefs.paneTextScale = scale
      },
      onDismiss = { showTextSize = false },
    )
  }
  if (ready != null && showBookmarks) {
    ModalBottomSheet(
      onDismissRequest = { showBookmarks = false },
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
      BookmarkList(
        bookmarks = ready.bookmarks,
        onSelect = { page ->
          userInteraction()
          viewModel.requestPage(page)
          showBookmarks = false
        },
      )
    }
  }
}

/**
 * The text pane of [text], following the reader page [readerPage]. Its page arrows and its
 * go-to-page dialog turn the book itself through [onTurnPage], so the page, the pane and the
 * page indicator always show the same page.
 */
@Composable
private fun ReaderPane(
  text: BookTextViewModel,
  readerPage: Int,
  pageCount: Int,
  selection: SegmentSelection?,
  languages: List<Language>,
  onSelect: (String) -> Unit,
  onSync: () -> Unit,
  onTurnPage: (Int) -> Unit,
  onOpenLanguageManager: () -> Unit,
  onChooseLanguage: () -> Unit,
  pairs: Boolean,
  modifier: Modifier = Modifier,
  narrated: NarratedSentence? = null,
  follow: Boolean = false,
  onUserInteraction: () -> Unit = {},
  textScale: Float = PaneDisplay.DEFAULT_TEXT_SCALE,
  searchMark: SearchMark? = null,
) {
  val pane by text.pane.collectAsStateWithLifecycle()
  val panePage by text.panePage.collectAsStateWithLifecycle()
  val ocrPrompt by text.ocrPrompt.collectAsStateWithLifecycle()
  val ottomanNote by text.ottomanNote.collectAsStateWithLifecycle()
  val packDownload by text.packDownload.collectAsStateWithLifecycle()
  val otaLayer by text.otaLayer.collectAsStateWithLifecycle()
  val otaStacked by text.otaStacked.collectAsStateWithLifecycle()
  val otaNotesFolded by text.otaNotesFolded.collectAsStateWithLifecycle()
  val languageSuggestion by text.languageSuggestion.collectAsStateWithLifecycle()
  val otaFontScale by text.otaFontScale.collectAsStateWithLifecycle()
  val context = LocalContext.current
  LaunchedEffect(text) {
    text.otaEvents.collect { Toast.makeText(context, R.string.ota_fix_saved, Toast.LENGTH_SHORT).show() }
  }
  val ottomanName = stringResource(R.string.language_ottoman)
  val languageName = remember(languages, ottomanName) { catalogLanguageName(languages, ottomanName) }
  var showGoTo by rememberSaveable { mutableStateOf(false) }
  if (showGoTo) {
    GoToPageDialog(
      pageCount = pageCount,
      onGo = { page ->
        onTurnPage(page - 1)
        showGoTo = false
      },
      onDismiss = { showGoTo = false },
    )
  }
  // A search result marks the first sentence of its page that holds the searched words.
  val found = remember(pane, searchMark) { BookSearch.foundSegmentId(pane, searchMark) }
  CompositionLocalProvider(LocalDensity provides scaledFont(LocalDensity.current, textScale)) {
    TranslationPane(
      highlightedSegmentId = found,
      state = pane,
      panePage = panePage,
      readerPage = readerPage,
      pageCount = pageCount,
      selectedId = selection?.segmentId,
      onSelect = onSelect,
      onShowPage = onTurnPage,
      onPageLabelClick = { showGoTo = true },
      onSync = onSync,
      onRetry = text::retry,
      onDownloadPack = text::downloadTranslationPack,
      onDownloadOcrPack = text::downloadOcrPack,
      onDownloadQualityPack = text::downloadOcrQualityPack,
      onChooseLanguage = onChooseLanguage,
      modifier = modifier,
      showOcrPrompt = ocrPrompt,
      onDismissOcrPrompt = text::dismissOcrPrompt,
      showOttomanNote = ottomanNote,
      onDismissOttomanNote = text::dismissOttomanNote,
      languageName = languageName,
      packDownload = packDownload,
      pairs = pairs,
      narratedId = narrated?.item?.segmentId,
      narrationPreparing = narrated?.preparing ?: false,
      follow = follow,
      onUserScroll = onUserInteraction,
      packActions = rememberPackActions(text, onOpenLanguageManager),
      onReadWithoutTranslation = { text.setSourceLanguage(AppLanguages.OTTOMAN, translate = false) },
      onStayOnPage = text::hidePaneForSession,
      onUseTextLayer = text::useTextLayer,
      onReadFromImage = text::readFromImage,
      onReadFromLayer = text::readFromLayer,
      // Only a page of an Ottoman book has layers to choose from.
      otaLayer = otaLayer.takeIf { (pane as? PaneState.Ready)?.ota != null },
      otaActions =
        remember(text, onOpenLanguageManager) {
          OttomanReadingActions(
            onSelectLayer = text::setOtaLayer,
            onSaveReading = { id, token, reading, everywhere -> text.saveOtaReading(id, token, reading, everywhere) },
            onNotQuote = text::setOtaNotQuote,
            onOpenPacks = onOpenLanguageManager,
            onSaveModern = { id, token, word, everywhere -> text.saveOtaReading(id, token, word, everywhere, OtaLayer.MODERN) },
            onStacked = text::setOtaStacked,
            onNotesFolded = text::setOtaNotesFolded,
            lookup = text::otaMeaning,
          )
        },
      otaStacked = otaStacked,
      otaFontScale = otaFontScale,
      otaNotesFolded = otaNotesFolded,
      suggestedLanguage = languageSuggestion,
      onUseSuggestedLanguage = text::useSuggestedLanguage,
    )
  }
}

@Composable
private fun rememberPackActions(
  text: BookTextViewModel,
  onOpenLanguageManager: () -> Unit,
): PackDownloadActions =
  remember(text, onOpenLanguageManager) {
    PackDownloadActions(
      onConfirm = text::confirmPackDownload,
      onDismiss = text::dismissPackDownload,
      onCancel = text::cancelPackDownload,
      onRetry = text::retryPackDownload,
      onOpenLanguageManager = {
        text.dismissPackDownload()
        onOpenLanguageManager()
      },
    )
  }

/**
 * The pack download of [text] while the pane is hidden: its confirmation, then its progress or
 * failure above the narration bar. The pane shows the same itself when it is on screen.
 */
@Composable
private fun PackDownloadPanel(
  text: BookTextViewModel,
  languages: List<Language>,
  onOpenLanguageManager: () -> Unit,
) {
  val download by text.packDownload.collectAsStateWithLifecycle()
  val actions = rememberPackActions(text, onOpenLanguageManager)
  val languageName = remember(languages) { catalogLanguageName(languages) }
  when (val current = download) {
    is PackDownload.Confirm -> PackDownloadDialog(current.offer, languageName, actions)
    is PackDownload.Running, is PackDownload.Failed ->
      Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().testTag("reader-pack-download")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { PackDownloadStatus(current, actions) }
      }
    else -> Unit
  }
}

/** Keeps whether the reader follows narration across recreation; page turning is read again from its setting. */
private fun followSaver(autoPageTurn: Boolean): Saver<FollowController, Boolean> =
  Saver(save = { it.following.value }, restore = { FollowController(autoPageTurn, following = it) })

private tailrec fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

/**
 * Chooses the panels ([ViewMode]) and opens the book language choice. The text-only mode is named
 * "Text" for a book that is not translated and "Translation" otherwise. With [onRecognizeAgain]
 * the menu also offers to read the pane page again from its image.
 */
@Composable
private fun ViewModeMenu(
  mode: ViewMode,
  translate: Boolean,
  onSelect: (ViewMode) -> Unit,
  onChooseLanguage: () -> Unit,
  onRecognizeAgain: (() -> Unit)? = null,
) {
  var open by remember { mutableStateOf(false) }
  val current = stringResource(viewModeLabel(mode, translate))
  Box {
    IconButton(
      onClick = { open = true },
      modifier = Modifier.testTag("reader-view-mode").semantics { stateDescription = current },
    ) {
      Icon(painterResource(R.drawable.compare), contentDescription = stringResource(R.string.reader_view_mode))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      for (option in ViewMode.entries) {
        DropdownMenuItem(
          text = { Text(stringResource(viewModeLabel(option, translate))) },
          onClick = {
            open = false
            onSelect(option)
          },
          leadingIcon = {
            // An empty slot keeps the labels aligned whichever mode is chosen.
            if (option == mode) Icon(painterResource(R.drawable.check), contentDescription = null)
          },
          modifier = Modifier.testTag("view-mode-${option.name}").semantics { selected = option == mode },
        )
      }
      HorizontalDivider()
      DropdownMenuItem(
        text = { Text(stringResource(R.string.reader_source_language)) },
        onClick = {
          open = false
          onChooseLanguage()
        },
        modifier = Modifier.testTag("reader-source-language"),
      )
      if (onRecognizeAgain != null) {
        DropdownMenuItem(
          text = { Text(stringResource(R.string.ota_recognize_again)) },
          onClick = {
            open = false
            onRecognizeAgain()
          },
          modifier = Modifier.testTag("reader-recognize-again"),
        )
      }
    }
  }
}

private fun viewModeLabel(
  mode: ViewMode,
  translate: Boolean,
): Int =
  when (mode) {
    ViewMode.ORIGINAL -> R.string.reader_view_original
    ViewMode.PANE -> if (translate) R.string.reader_view_translation else R.string.reader_view_text
    ViewMode.BOTH -> R.string.reader_view_both
  }

/**
 * The book title and, under it, the title of the chapter being read when the book has an outline.
 * A right-to-left chapter title, such as an Ottoman one, is laid out from the right.
 */
@Composable
private fun ReaderTitle(
  title: String,
  chapter: TocItem?,
  compact: Boolean,
) {
  Column {
    Text(
      title,
      style = if (compact) MaterialTheme.typography.titleMedium else LocalTextStyle.current,
      maxLines = titleLines(chapter != null, compact),
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.testTag("reader-title"),
    )
    if (chapter != null) {
      Text(
        chapter.title,
        style =
          MaterialTheme.typography.bodySmall.copy(
            textDirection = if (chapter.rtl) TextDirection.Rtl else TextDirection.Content,
          ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("reader-chapter"),
      )
    }
  }
}

/**
 * Lines the book title takes in the top bar. On a narrow bar the title is set smaller and may
 * wrap to a second line when no chapter line is shown, so a large font still shows more than its
 * first word.
 */
private fun titleLines(
  withChapter: Boolean,
  compact: Boolean,
): Int = if (compact && !withChapter) 2 else 1

/**
 * The top bar height: the standard 64 dp, or more when the title lines and the chapter line need
 * it at a large font, so no line is ever cut off at the bar's bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun readerBarHeight(
  withChapter: Boolean,
  compact: Boolean,
): Dp {
  val titleStyle = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
  val lines =
    with(LocalDensity.current) {
      titleStyle.lineHeight.toDp() * titleLines(withChapter, compact) +
        if (withChapter) MaterialTheme.typography.bodySmall.lineHeight.toDp() else 0.dp
    }
  return maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, lines + READER_BAR_PADDING)
}

/** Space above and below the two title lines in a grown top bar. */
private val READER_BAR_PADDING = 12.dp

/** The outline entry holding [page], or null for a book without an outline or a blank title. */
private fun chapterAt(
  toc: TocModel?,
  page: Int,
): TocItem? {
  val outline = toc as? TocModel.Outline ?: return null
  return currentTocIndex(outline, page)?.let { outline.items[it] }?.takeIf { it.title.isNotBlank() }
}

/**
 * Contents, fit mode, bookmark, bookmark list and night mode. When [compact], only the bookmark
 * toggle stays in the bar; the others are items of an overflow menu with the same test tags, the
 * contents first.
 */
@Composable
private fun ReaderActions(
  ready: ReaderUiState.Ready,
  compact: Boolean,
  bookmarked: Boolean,
  onToggleBookmark: () -> Unit,
  onShowBookmarks: () -> Unit,
  onShowToc: () -> Unit,
  onToggleNight: () -> Unit,
  onToggleFit: () -> Unit,
  onSearch: (() -> Unit)? = null,
  onTextSize: (() -> Unit)? = null,
) {
  // The fit control names the mode it switches to, so its label always describes what a tap does.
  val toPage = ready.fitMode == FitMode.Width
  val fitIcon = if (toPage) R.drawable.fit_page else R.drawable.fit_width
  val fitLabel = stringResource(if (toPage) R.string.reader_fit_page else R.string.reader_fit_width)
  if (!compact) {
    if (onSearch != null) {
      IconButton(onClick = onSearch, modifier = Modifier.testTag("reader-search")) {
        Icon(painterResource(R.drawable.search), contentDescription = stringResource(R.string.reader_search))
      }
    }
    if (onTextSize != null) {
      IconButton(onClick = onTextSize, modifier = Modifier.testTag("reader-text-size")) {
        Icon(painterResource(R.drawable.text_size), contentDescription = stringResource(R.string.reader_text_size))
      }
    }
    IconButton(onClick = onShowToc, modifier = Modifier.testTag("reader-toc-button")) {
      Icon(painterResource(R.drawable.toc), contentDescription = stringResource(R.string.reader_toc))
    }
    IconButton(onClick = onToggleFit, modifier = Modifier.testTag("reader-fit")) {
      Icon(painterResource(fitIcon), contentDescription = fitLabel)
    }
  }
  IconToggleButton(
    checked = bookmarked,
    onCheckedChange = { onToggleBookmark() },
    modifier = Modifier.testTag("reader-bookmark"),
  ) {
    Icon(
      painterResource(if (bookmarked) R.drawable.star_filled else R.drawable.star),
      contentDescription = stringResource(if (bookmarked) R.string.reader_remove_bookmark else R.string.reader_add_bookmark),
    )
  }
  if (!compact) {
    IconButton(onClick = onShowBookmarks, modifier = Modifier.testTag("reader-bookmarks")) {
      Icon(painterResource(R.drawable.list), contentDescription = stringResource(R.string.reader_bookmarks))
    }
    // The button is filled while night mode is on and says on or off to screen readers.
    val nightState = stringResource(if (ready.nightMode) R.string.reader_night_on else R.string.reader_night_off)
    IconToggleButton(
      checked = ready.nightMode,
      onCheckedChange = { onToggleNight() },
      colors =
        IconButtonDefaults.iconToggleButtonColors(
          checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
          checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
      modifier = Modifier.testTag("reader-night").semantics { stateDescription = nightState },
    ) {
      Icon(painterResource(R.drawable.dark_mode), contentDescription = stringResource(R.string.reader_night_mode))
    }
    return
  }
  var open by remember { mutableStateOf(false) }
  Box {
    IconButton(onClick = { open = true }, modifier = Modifier.testTag("reader-overflow")) {
      Icon(painterResource(R.drawable.more_vert), contentDescription = stringResource(R.string.reader_more_actions))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      if (onSearch != null) {
        DropdownMenuItem(
          text = { Text(stringResource(R.string.reader_search)) },
          onClick = {
            open = false
            onSearch()
          },
          leadingIcon = { Icon(painterResource(R.drawable.search), contentDescription = null) },
          modifier = Modifier.testTag("reader-search"),
        )
      }
      if (onTextSize != null) {
        DropdownMenuItem(
          text = { Text(stringResource(R.string.reader_text_size)) },
          onClick = {
            open = false
            onTextSize()
          },
          leadingIcon = { Icon(painterResource(R.drawable.text_size), contentDescription = null) },
          modifier = Modifier.testTag("reader-text-size"),
        )
      }
      DropdownMenuItem(
        text = { Text(stringResource(R.string.reader_toc)) },
        onClick = {
          open = false
          onShowToc()
        },
        leadingIcon = { Icon(painterResource(R.drawable.toc), contentDescription = null) },
        modifier = Modifier.testTag("reader-toc-button"),
      )
      DropdownMenuItem(
        text = { Text(stringResource(R.string.reader_bookmarks)) },
        onClick = {
          open = false
          onShowBookmarks()
        },
        leadingIcon = { Icon(painterResource(R.drawable.list), contentDescription = null) },
        modifier = Modifier.testTag("reader-bookmarks"),
      )
      DropdownMenuItem(
        text = { Text(fitLabel) },
        onClick = {
          open = false
          onToggleFit()
        },
        leadingIcon = { Icon(painterResource(fitIcon), contentDescription = null) },
        modifier = Modifier.testTag("reader-fit"),
      )
      DropdownMenuItem(
        text = {
          val state = stringResource(if (ready.nightMode) R.string.reader_night_on else R.string.reader_night_off)
          Text(stringResource(R.string.reader_night_mode_state, state))
        },
        onClick = {
          open = false
          onToggleNight()
        },
        leadingIcon = { Icon(painterResource(R.drawable.dark_mode), contentDescription = null) },
        trailingIcon = {
          if (ready.nightMode) Icon(painterResource(R.drawable.check), contentDescription = null)
        },
        modifier =
          Modifier.testTag("reader-night").semantics {
            toggleableState = ToggleableState(ready.nightMode)
          },
      )
    }
  }
}

/**
 * One-based "page / count" label in the top bar, where it never covers page text; tapping it
 * opens the go-to-page dialog.
 */
@Composable
private fun PageIndicator(
  page: Int,
  pageCount: Int,
  onClick: () -> Unit,
) {
  val goToPage = stringResource(R.string.reader_go_to_page)
  // TextButton offers no click label; this outer action replaces its unlabeled one, so screen
  // readers announce the page text together with "go to page".
  TextButton(
    onClick = onClick,
    modifier =
      Modifier.testTag("reader-page-indicator").semantics {
        onClick(label = goToPage) {
          onClick()
          true
        }
      },
  ) {
    Text(stringResource(R.string.reader_page_indicator, page, pageCount), maxLines = 1)
  }
}

/**
 * Accepts digits only; the Go button and the keyboard's Go or Done action jump only to a page
 * inside the document. The dialog window is resized above the keyboard instead of panned, so
 * its buttons stay on screen while the keyboard is open. A short window (a phone held sideways)
 * has no room above the keyboard for a title, the field and a button row, so there the field and
 * the buttons share one row; the title stays the dialog's name for screen readers.
 */
@Composable
internal fun GoToPageDialog(
  pageCount: Int,
  onGo: (Int) -> Unit,
  onDismiss: () -> Unit,
) {
  var text by rememberSaveable { mutableStateOf("") }
  val focus = remember { FocusRequester() }
  val page = text.toIntOrNull()?.takeIf { it in 1..pageCount }
  val title = stringResource(R.string.reader_go_to_page)
  val field: @Composable (Modifier) -> Unit = { modifier ->
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    LaunchedEffect(window) { window?.let(::resizeAboveKeyboard) }
    // Focus on open brings up the number keyboard without an extra tap.
    LaunchedEffect(focus) { focus.requestFocus() }
    OutlinedTextField(
      value = text,
      onValueChange = { value -> text = value.filter(Char::isDigit).take(MAX_PAGE_DIGITS) },
      label = { Text(stringResource(R.string.reader_go_to_page_hint, pageCount)) },
      // A number outside the book says why Go stays off.
      isError = text.isNotEmpty() && page == null,
      supportingText =
        if (text.isNotEmpty() && page == null) {
          { Text(stringResource(R.string.reader_go_to_page_out_of_range, pageCount)) }
        } else {
          null
        },
      singleLine = true,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
      keyboardActions = KeyboardActions(onGo = { page?.let(onGo) }, onDone = { page?.let(onGo) }),
      modifier = modifier.focusRequester(focus).testTag("reader-goto"),
    )
  }
  val confirm: @Composable () -> Unit = {
    TextButton(
      onClick = { page?.let(onGo) },
      enabled = page != null,
      modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("reader-goto-confirm"),
    ) {
      Text(stringResource(R.string.reader_go))
    }
  }
  val dismiss: @Composable () -> Unit = {
    TextButton(onClick = onDismiss, modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("reader-goto-cancel")) {
      Text(stringResource(R.string.common_cancel))
    }
  }
  if (LocalConfiguration.current.screenHeightDp < GO_TO_PAGE_SHORT_WINDOW_DP) {
    // Wider than a platform dialog, so the field keeps room for its label beside the buttons.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
      Surface(
        shape = AlertDialogDefaults.shape,
        color = AlertDialogDefaults.containerColor,
        tonalElevation = AlertDialogDefaults.TonalElevation,
        modifier =
          Modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = GO_TO_PAGE_ROW_MAX_WIDTH)
            .fillMaxWidth()
            .semantics { paneTitle = title },
      ) {
        Row(
          Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          field(Modifier.weight(1f))
          dismiss()
          confirm()
        }
      }
    }
  } else {
    AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text(title) },
      text = { field(Modifier.fillMaxWidth()) },
      confirmButton = confirm,
      dismissButton = dismiss,
    )
  }
}

/**
 * Lets the soft keyboard shrink [window] instead of panning it. The flag is deprecated from API 30
 * in favour of insets but is still honoured by windows that fit system windows, as dialogs do.
 */
@Suppress("DEPRECATION")
private fun resizeAboveKeyboard(window: Window) {
  window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}

@Composable
private fun BookmarkList(
  bookmarks: Set<Int>,
  onSelect: (Int) -> Unit,
) {
  Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("reader-bookmarks-list")) {
    Text(
      stringResource(R.string.reader_bookmarks),
      style = MaterialTheme.typography.titleMedium,
      modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
    )
    if (bookmarks.isEmpty()) {
      Text(
        stringResource(R.string.reader_no_bookmarks),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
      )
    } else {
      LazyColumn {
        items(bookmarks.sorted()) { page ->
          ListItem(
            headlineContent = { Text(stringResource(R.string.reader_bookmark_page, page + 1)) },
            modifier = Modifier.clickable { onSelect(page) },
          )
        }
      }
    }
  }
}

/** The reader's stored display choices; read once per screen. */
@Composable
private fun rememberReaderPreferences(): ReaderPreferences {
  val context = LocalContext.current
  return remember(context) { ReaderPreferences(context) }
}

/**
 * Explains with the error catalog why the book cannot be shown; it can be closed or removed. Removal
 * deletes the book with its reading position and bookmarks, so it asks first, as the library does.
 */
@Composable
private fun ReaderErrorView(
  reason: ReaderError,
  onClose: () -> Unit,
  onRemoveFromLibrary: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val error =
    when (reason) {
      ReaderError.FileMissingOrUnreadable -> UserError.BOOK_FILE_MISSING
    }
  var confirmRemove by rememberSaveable { mutableStateOf(false) }
  ErrorView(
    error = error,
    formatArgs = emptyList(),
    onAction = { action ->
      when (action) {
        ErrorAction.REMOVE_FROM_LIBRARY -> confirmRemove = true
        else -> onClose()
      }
    },
    modifier = modifier.testTag("reader-error"),
  )
  if (confirmRemove) {
    AlertDialog(
      onDismissRequest = { confirmRemove = false },
      title = { Text(stringResource(R.string.library_delete_title)) },
      text = { Text(stringResource(R.string.reader_remove_confirm_message)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmRemove = false
            onRemoveFromLibrary()
          },
          modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("reader-remove-confirm"),
        ) { Text(stringResource(ErrorAction.REMOVE_FROM_LIBRARY.label)) }
      },
      dismissButton = {
        TextButton(
          onClick = { confirmRemove = false },
          modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("reader-remove-cancel"),
        ) { Text(stringResource(R.string.common_cancel)) }
      },
      modifier = Modifier.testTag("reader-remove-dialog"),
    )
  }
}
