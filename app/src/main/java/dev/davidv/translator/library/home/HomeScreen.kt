package dev.davidv.translator.library.home

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.R
import dev.davidv.translator.inFlightProgress
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.ui.BookCollection
import dev.davidv.translator.library.ui.LibraryDialogs
import dev.davidv.translator.library.ui.LibraryEventsEffect
import dev.davidv.translator.library.ui.LibraryItem
import dev.davidv.translator.library.ui.LibrarySearchField
import dev.davidv.translator.library.ui.LibrarySort
import dev.davidv.translator.library.ui.LibrarySortRow
import dev.davidv.translator.library.ui.LibraryUiState
import dev.davidv.translator.library.ui.LibraryViewModel
import dev.davidv.translator.library.ui.ListCard
import dev.davidv.translator.library.ui.NoMatches
import dev.davidv.translator.library.ui.NowPlayingBar
import dev.davidv.translator.library.ui.ScanDraftsRow
import dev.davidv.translator.library.ui.rememberBookPicker
import dev.davidv.translator.ui.screens.formatMegabytes
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Font scale from which the home screen switches to its large-type arrangement. */
internal const val LARGE_TYPE_FONT_SCALE = 1.5f

/** Width from which the home screen and the navigation use the wide arrangement in any orientation. */
private val WIDE_MIN_WIDTH = 840.dp

private const val FULL_PERCENT = 100

/** The key of the list item that holds the library heading and its search field. */
private const val LIBRARY_ITEM_KEY = "library"

/** Height below which a landscape window keeps one scrolling column, so "Continue reading" fits. */
private val TWO_PANE_MIN_HEIGHT = 480.dp

/**
 * One pack the home screen offers: its catalog size, the progress (0..1) while it downloads and
 * whether the last attempt failed. A failure stays until the reader retries.
 */
data class PackDownload(
  val sizeBytes: Long,
  val progress: Float? = null,
  val failed: Boolean = false,
)

/** The pack state of the download manager for a pack of [sizeBytes]. */
fun packDownload(
  sizeBytes: Long,
  status: DownloadStatus?,
): PackDownload = PackDownload(sizeBytes, status.inFlightProgress, status is DownloadStatus.Failed)

/**
 * The offer shown while no translation pair is installed: the English → Turkish pack, and the
 * default Turkish voice while no Turkish voice is installed. Either is null when the catalog does
 * not list it.
 */
data class PackOffer(
  val pair: PackDownload?,
  val voice: PackDownload?,
  val installed: Boolean = false,
)

/**
 * The card's offer. Before a pair is installed it offers [pair] and [voice]. Once the pair the
 * user downloaded from the card is installed ([pairInstalledHere]) it confirms the install and
 * keeps the voice offer until the user closes it; otherwise it only follows a voice download that
 * is running or failed.
 */
fun homePackOffer(
  pairReady: Boolean,
  pair: PackDownload?,
  voice: PackDownload?,
  pairInstalledHere: Boolean,
): PackOffer? =
  when {
    !pairReady -> PackOffer(pair, voice)
    pairInstalledHere -> PackOffer(pair = null, voice = voice, installed = true)
    else -> voice?.takeIf { it.progress != null || it.failed }?.let { PackOffer(pair = null, voice = it) }
  }

/** Which download the size confirmation asks about. */
private enum class PackChoice { PAIR, VOICE }

/**
 * The library-first start screen: the last book to continue, the three ways to add something to
 * read, the unfinished scans and the library itself. Reading needs no language pack, so this
 * screen works on the first launch; while no translation pair is installed a card explains what
 * translation needs and offers the downloads, each behind a size confirmation.
 */
@Composable
fun HomeScreen(
  onOpenBook: (String) -> Unit,
  onScan: (ScanKind) -> Unit,
  onOpenScanDrafts: () -> Unit,
  onSettings: () -> Unit,
  packOffer: PackOffer?,
  onDownloadPair: () -> Unit,
  onCancelPair: () -> Unit,
  onDownloadVoice: () -> Unit,
  onCancelVoice: () -> Unit,
  onChooseLanguage: () -> Unit,
  nowPlaying: NarrationUiState?,
  onPlayPause: () -> Unit,
  packOfferLoaded: Boolean = true,
  onOpenStorage: (() -> Unit)? = null,
  onCloseInstalled: () -> Unit = {},
) {
  val libraryViewModel = viewModel<LibraryViewModel>(factory = LibraryViewModel.factory())
  val homeViewModel = viewModel<HomeViewModel>(factory = HomeViewModel.factory())
  val library by libraryViewModel.state.collectAsStateWithLifecycle()
  val continueState by homeViewModel.state.collectAsStateWithLifecycle()
  val snackbarHost = remember { SnackbarHostState() }
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  // The search field may still hold focus with the keyboard up; it would cover the reader.
  val openBook: (String) -> Unit = { id ->
    focusManager.clearFocus()
    keyboard?.hide()
    onOpenBook(id)
  }
  var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingRename by rememberSaveable { mutableStateOf<String?>(null) }
  var queryText by rememberSaveable { mutableStateOf(library.query) }
  var confirmDownload by rememberSaveable { mutableStateOf<PackChoice?>(null) }
  val pickBook = rememberBookPicker(libraryViewModel)

  LibraryEventsEffect(libraryViewModel, snackbarHost, openBook, onOpenStorage)

  Box(Modifier.fillMaxSize()) {
    HomeContent(
      continueBook = continueState.book,
      // The welcome, the empty library and the pack card wait for both lists and for the pack
      // lookup, so no card or row appears later and moves the buttons under the reader's finger.
      library = library.copy(loaded = library.loaded && continueState.loaded && packOfferLoaded),
      queryText = queryText,
      onQueryChange = {
        queryText = it
        libraryViewModel.setQuery(it)
      },
      packOffer = packOffer,
      nowPlaying = nowPlaying,
      onPlayPause = onPlayPause,
      // A book whose last opening ended the app is not reopened from the card; the tap shows the
      // notice about it again, where the reader closes it or removes the book.
      onContinue = libraryViewModel::requestOpen,
      onOpenBook = openBook,
      onDeleteBook = { pendingDelete = it },
      onRenameBook = { pendingRename = it },
      onSortChange = libraryViewModel::setSort,
      onAddBook = pickBook,
      onScanDocument = { homeScanKind(ScanKind.DOCUMENT, library.scanDrafts)?.let(onScan) ?: onOpenScanDrafts() },
      onHandwriting = { homeScanKind(ScanKind.HANDWRITING, library.scanDrafts)?.let(onScan) ?: onOpenScanDrafts() },
      onOpenScanDrafts = onOpenScanDrafts,
      onSettings = onSettings,
      onDownloadPair = { confirmDownload = PackChoice.PAIR },
      onCancelPair = onCancelPair,
      onRetryPair = onDownloadPair,
      onDownloadVoice = { confirmDownload = PackChoice.VOICE },
      onCancelVoice = onCancelVoice,
      onRetryVoice = onDownloadVoice,
      onChooseLanguage = onChooseLanguage,
      onCloseInstalled = onCloseInstalled,
    )
    SnackbarHost(snackbarHost, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
  }

  LibraryDialogs(
    libraryViewModel,
    library.items,
    pendingDelete,
    onPendingDeleteChange = { pendingDelete = it },
    pendingRename = pendingRename,
    onPendingRenameChange = { pendingRename = it },
  )

  val choice = confirmDownload
  val pending = if (choice == PackChoice.PAIR) packOffer?.pair else packOffer?.voice
  if (choice != null && pending != null) {
    DownloadConfirmDialog(
      title = stringResource(if (choice == PackChoice.PAIR) R.string.home_download_confirm_title else R.string.home_voice_confirm_title),
      spokenTitle =
        stringResource(if (choice == PackChoice.PAIR) R.string.home_download_confirm_title_spoken else R.string.home_voice_confirm_title),
      sizeBytes = pending.sizeBytes,
      onConfirm = {
        confirmDownload = null
        if (choice == PackChoice.PAIR) onDownloadPair() else onDownloadVoice()
      },
      onDismiss = { confirmDownload = null },
    )
  }
}

/**
 * Whether the home screen shows two panes for a content area of this size. [keyboardDp] is the
 * height the open keyboard takes from the area; it is counted back, so opening the keyboard from
 * the search field never switches the layout and takes the field (and its focus) away.
 */
internal fun homeTwoPane(
  widthDp: Float,
  heightDp: Float,
  keyboardDp: Float = 0f,
): Boolean {
  val height = heightDp + keyboardDp.coerceAtLeast(0f)
  return (widthDp >= WIDE_MIN_WIDTH.value || widthDp > height) && height >= TWO_PANE_MIN_HEIGHT.value
}

/** The stateless home screen; [HomeScreen] supplies the library, the card and the actions. */
@Composable
fun HomeContent(
  continueBook: ContinueBook?,
  library: LibraryUiState,
  queryText: String,
  onQueryChange: (String) -> Unit,
  packOffer: PackOffer?,
  nowPlaying: NarrationUiState?,
  onPlayPause: () -> Unit,
  onContinue: (String) -> Unit,
  onOpenBook: (String) -> Unit,
  onDeleteBook: (String) -> Unit,
  onAddBook: () -> Unit,
  onScanDocument: () -> Unit,
  onHandwriting: () -> Unit,
  onOpenScanDrafts: () -> Unit,
  onSettings: () -> Unit,
  onDownloadPair: () -> Unit,
  onCancelPair: () -> Unit,
  onRetryPair: () -> Unit,
  onDownloadVoice: () -> Unit,
  onCancelVoice: () -> Unit,
  onRetryVoice: () -> Unit,
  onChooseLanguage: () -> Unit,
  onCloseInstalled: () -> Unit = {},
  onRenameBook: ((String) -> Unit)? = null,
  onSortChange: (LibrarySort) -> Unit = {},
) {
  val largeType = LocalDensity.current.fontScale >= LARGE_TYPE_FONT_SCALE
  // Until the book list has been read once, nothing that depends on it is shown: no welcome, no
  // empty library and no pack card, whose place depends on whether there are books.
  val loaded = library.loaded
  val offer = packOffer.takeIf { loaded }
  // The pack card goes first only on an empty library; with books, "Continue reading" stays first.
  val packFirst = offer != null && library.isEmpty
  val showDrafts = library.scanDrafts > 0 && queryText.isBlank()
  val actions =
    PackActions(
      onDownloadPair,
      onCancelPair,
      onRetryPair,
      onDownloadVoice,
      onCancelVoice,
      onRetryVoice,
      onChooseLanguage,
      onCloseInstalled,
    )
  val pack: @Composable (Modifier) -> Unit = { modifier ->
    if (offer != null) PackCard(offer, largeType, actions, modifier)
  }
  val lead: @Composable (Modifier) -> Unit = { modifier ->
    when {
      !loaded -> Unit
      continueBook != null -> ContinueCard(continueBook, compact = largeType, onContinue = onContinue, modifier = modifier)
      library.isEmpty -> WelcomeCard(modifier)
    }
  }
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()
  // On a phone the search field sits below the cards; once it takes focus it moves to the top, so
  // the keyboard leaves the field and the first results in view.
  val onSearchFocused: () -> Unit = {
    scope.launch {
      listState.layoutInfo.visibleItemsInfo
        .firstOrNull { it.key == LIBRARY_ITEM_KEY }
        ?.let { listState.animateScrollToItem(it.index) }
    }
  }
  Column(
    Modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.surfaceContainer)
      .statusBarsPadding()
      .navigationBarsPadding()
      // The keyboard shrinks the screen instead of covering the search field and its results.
      .imePadding()
      .testTag("home"),
  ) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      val density = LocalDensity.current
      // The keyboard's height above the navigation bar, which imePadding already leaves out.
      val keyboardPx = WindowInsets.ime.getBottom(density) - WindowInsets.navigationBars.getBottom(density)
      val keyboardDp = with(density) { keyboardPx.coerceAtLeast(0).toDp() }.value
      if (homeTwoPane(maxWidth.value, maxHeight.value, keyboardDp)) {
        Column(Modifier.fillMaxSize()) {
          HomeTopBar(onSettings)
          QuickActions(
            QuickActionsLayout.Strip,
            onAddBook,
            onScanDocument,
            onHandwriting,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            addEnabled = !library.importing,
          )
          Row(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
            Column(
              Modifier
                .weight(0.46f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              if (packFirst) pack(Modifier)
              lead(Modifier)
              if (!packFirst) pack(Modifier)
            }
            VerticalDivider()
            Column(Modifier.weight(0.54f).fillMaxHeight()) {
              LibraryHeader(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
              // Unfinished scans head the library, above its list or its empty card, so a scan
              // left halfway is in view however long the cards beside it are.
              if (showDrafts) ScanDraftsRow(library.scanDrafts, onOpenScanDrafts)
              if (loaded) {
                LibraryBody(library, queryText, onQueryChange, onSortChange)
                when {
                  library.isEmpty -> EmptyLibraryCard(Modifier.padding(16.dp))
                  library.noMatches -> NoMatches(queryText, Modifier.padding(16.dp))
                  else ->
                    BookCollection(
                      items = library.items,
                      onOpen = onOpenBook,
                      onDelete = onDeleteBook,
                      onRename = onRenameBook,
                      sort = library.sort,
                    )
                }
              }
            }
          }
        }
      } else {
        LazyColumn(
          Modifier.fillMaxSize().testTag("home-list"),
          state = listState,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          item(key = "top") { HomeTopBar(onSettings) }
          // A scan left halfway goes before the pack card, which fills a phone screen on its own.
          if (showDrafts && packFirst) item(key = "drafts") { ScanDraftsRow(library.scanDrafts, onOpenScanDrafts) }
          if (packFirst) item(key = "pack") { pack(Modifier.padding(horizontal = 16.dp)) }
          item(key = "lead") { lead(Modifier.padding(horizontal = 16.dp)) }
          item(key = "actions") {
            QuickActions(
              if (largeType) QuickActionsLayout.Rows else QuickActionsLayout.Tiles,
              onAddBook,
              onScanDocument,
              onHandwriting,
              Modifier.fillMaxWidth().padding(horizontal = 16.dp),
              addEnabled = !library.importing,
            )
          }
          if (showDrafts && !packFirst) item(key = "drafts") { ScanDraftsRow(library.scanDrafts, onOpenScanDrafts) }
          if (offer != null && !packFirst) item(key = "pack") { pack(Modifier.padding(horizontal = 16.dp)) }
          item(key = LIBRARY_ITEM_KEY) {
            Column {
              LibraryHeader(Modifier.padding(horizontal = 16.dp))
              if (loaded) LibraryBody(library, queryText, onQueryChange, onSortChange, onSearchFocused)
            }
          }
          if (loaded && library.isEmpty) {
            item(key = "empty") { EmptyLibraryCard(Modifier.padding(horizontal = 16.dp)) }
          } else if (loaded && library.noMatches) {
            item(key = "no-matches") { NoMatches(queryText, Modifier.padding(horizontal = 16.dp)) }
          } else if (loaded) {
            items(library.items, key = { "book-${it.id}" }) { item: LibraryItem ->
              Box(Modifier.padding(horizontal = 16.dp)) {
                ListCard(
                  item,
                  onClick = { onOpenBook(item.id) },
                  onDelete = { onDeleteBook(item.id) },
                  onRename = onRenameBook?.let { rename -> { rename(item.id) } },
                )
              }
            }
          }
          item(key = "end") { Spacer(Modifier.heightIn(min = 8.dp)) }
        }
      }
    }
    NowPlayingBar(nowPlaying, onPlayPause, onOpenBook)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeTopBar(onSettings: () -> Unit) {
  // When the name and the settings button do not fit one line (a phone at a large font), the
  // button wraps to a line of its own, so the name is never cut.
  FlowRow(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp),
    verticalArrangement = Arrangement.Center,
  ) {
    Text(
      stringResource(R.string.app_name),
      style = MaterialTheme.typography.headlineSmall,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f).align(Alignment.CenterVertically).semantics { heading() },
    )
    // The visible word names the button; the icon alone is not known to every reader.
    TextButton(onClick = onSettings, modifier = Modifier.heightIn(min = 48.dp).testTag("home-settings")) {
      Icon(painterResource(R.drawable.settings), contentDescription = null)
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
  }
}

@Composable
private fun LibraryHeader(modifier: Modifier) {
  Text(
    stringResource(R.string.nav_library),
    style = MaterialTheme.typography.titleLarge,
    modifier = modifier.semantics { heading() },
  )
}

/** The search field (only once there are books) and the import progress. */
@Composable
private fun LibraryBody(
  library: LibraryUiState,
  queryText: String,
  onQueryChange: (String) -> Unit,
  onSortChange: (LibrarySort) -> Unit,
  onSearchFocused: () -> Unit = {},
) {
  if (!library.isEmpty) {
    LibrarySearchField(
      queryText = queryText,
      onQueryChange = onQueryChange,
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 8.dp)
          .onFocusChanged { if (it.isFocused) onSearchFocused() },
    )
    LibrarySortRow(library.sort, onSortChange, Modifier.padding(horizontal = 16.dp))
  }
  if (library.importing) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("library-importing")) {
      Text(stringResource(R.string.library_importing), style = MaterialTheme.typography.bodyLarge)
      LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
    }
  }
}

@Composable
private fun WelcomeCard(modifier: Modifier) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    modifier = modifier.fillMaxWidth().testTag("home-welcome"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(stringResource(R.string.home_welcome), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
      Text(
        stringResource(R.string.home_welcome_title),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() },
      )
      Text(stringResource(R.string.home_welcome_body), style = MaterialTheme.typography.bodyLarge)
      // The three first steps, numbered so a first-time reader sees the whole path at once.
      listOf(
        R.string.home_welcome_step_add,
        R.string.home_welcome_step_read,
        R.string.home_welcome_step_listen,
      ).forEachIndexed { index, step ->
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.testTag("home-welcome-step-${index + 1}")) {
          Text(
            stringResource(R.string.home_welcome_step_number, index + 1),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(28.dp),
          )
          Text(stringResource(step), style = MaterialTheme.typography.bodyLarge)
        }
      }
    }
  }
}

@Composable
private fun EmptyLibraryCard(modifier: Modifier) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    modifier = modifier.fillMaxWidth().testTag("library-empty"),
  ) {
    Column(
      Modifier.fillMaxWidth().padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
        painterResource(R.drawable.chrome_reader_mode),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(48.dp),
      )
      Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
      Text(stringResource(R.string.home_empty_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
  }
}

/** The pack card's callbacks: start (after the size confirmation), stop and retry each download. */
private class PackActions(
  val downloadPair: () -> Unit,
  val cancelPair: () -> Unit,
  val retryPair: () -> Unit,
  val downloadVoice: () -> Unit,
  val cancelVoice: () -> Unit,
  val retryVoice: () -> Unit,
  val chooseLanguage: () -> Unit,
  val closeInstalled: () -> Unit,
)

/**
 * Says that translation needs a language pack while reading does not, and offers the English →
 * Turkish pack, the Turkish voice and the full language list. At large type the buttons come
 * before the explanation on screen so they stay on the first screen; a screen reader still reads
 * the explanation first (traversal order). Without a pair offer, the card only follows a Turkish
 * voice download that started before the pair was installed: its own title, no explanation.
 * Texts with an arrow carry a spoken description, so a screen reader does not read the arrow.
 */
@Composable
private fun PackCard(
  offer: PackOffer,
  largeType: Boolean,
  actions: PackActions,
  modifier: Modifier,
) {
  // The pair offer is missing only once a pair is installed (or the catalog lacks Turkish, when
  // there is no voice offer either).
  val voiceOnly = offer.pair == null && offer.voice != null && !offer.installed
  Surface(
    color = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().testTag("home-pack-card"),
  ) {
    Column(
      Modifier.padding(16.dp).semantics { isTraversalGroup = true },
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { traversalIndex = 0f }) {
        Icon(painterResource(if (offer.installed) R.drawable.check else R.drawable.info), contentDescription = null)
        Spacer(Modifier.width(10.dp))
        Text(
          stringResource(
            when {
              offer.installed -> R.string.home_pack_installed_title
              voiceOnly -> R.string.home_voice_title
              else -> R.string.home_pack_title
            },
          ),
          style = MaterialTheme.typography.titleMedium,
          modifier =
            Modifier.testTag(if (offer.installed) "home-pack-installed" else "home-pack-title").semantics {
              heading()
              // The install finishes while the reader looks elsewhere; a screen reader announces it.
              if (offer.installed) liveRegion = LiveRegionMode.Polite
            },
        )
      }
      val bodySpoken = stringResource(R.string.home_pack_body_spoken)
      val body: @Composable () -> Unit = {
        if (offer.installed) {
          Text(
            stringResource(if (offer.voice != null) R.string.home_pack_installed_body_voice else R.string.home_pack_installed_body),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { traversalIndex = 1f },
          )
        } else if (!voiceOnly) {
          Text(
            stringResource(R.string.home_pack_body),
            style = MaterialTheme.typography.bodyLarge,
            modifier =
              Modifier.semantics {
                traversalIndex = 1f
                contentDescription = bodySpoken
              },
          )
        }
      }
      if (!largeType) body()
      Column(Modifier.semantics { traversalIndex = 2f }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        offer.pair?.let { pair ->
          PackDownloadRow(
            download = pair,
            tag = "home-pack-download",
            startLabel = R.string.home_pack_download_pair,
            progressLabel = R.string.home_pack_downloading_percent,
            failedLabel = R.string.home_pack_failed,
            spokenLabels =
              SpokenLabels(
                R.string.home_pack_download_pair_spoken,
                R.string.home_pack_downloading_percent_spoken,
                R.string.home_pack_failed_spoken,
              ),
            onStart = actions.downloadPair,
            onCancel = actions.cancelPair,
            onRetry = actions.retryPair,
          )
        }
        offer.voice?.let { voice ->
          PackDownloadRow(
            download = voice,
            tag = "home-pack-voice",
            startLabel = R.string.home_pack_download_voice,
            progressLabel = R.string.home_voice_downloading_percent,
            failedLabel = R.string.home_voice_failed,
            onStart = actions.downloadVoice,
            onCancel = actions.cancelVoice,
            onRetry = actions.retryVoice,
          )
        }
        if (offer.installed) {
          TextButton(
            onClick = actions.closeInstalled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("home-pack-close"),
          ) {
            Text(stringResource(R.string.home_pack_installed_close), style = MaterialTheme.typography.titleSmall)
          }
        } else if (!voiceOnly) {
          TextButton(
            onClick = actions.chooseLanguage,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("home-pack-other"),
          ) {
            Text(stringResource(R.string.home_pack_other), style = MaterialTheme.typography.titleSmall)
          }
        }
      }
      if (largeType) body()
    }
  }
}

/** What a screen reader says for the start, progress and failure texts of a download row. */
private class SpokenLabels(
  @StringRes val start: Int,
  @StringRes val progress: Int,
  @StringRes val failed: Int,
)

/**
 * One download of the pack card: the start button; while it runs, the percentage, a progress bar
 * and a stop button; after a failure, a message that stays on the card and a retry button.
 * [spokenLabels] replace the visible texts for a screen reader; without them it reads those texts.
 */
@Composable
private fun PackDownloadRow(
  download: PackDownload,
  tag: String,
  @StringRes startLabel: Int,
  @StringRes progressLabel: Int,
  @StringRes failedLabel: Int,
  onStart: () -> Unit,
  onCancel: () -> Unit,
  onRetry: () -> Unit,
  spokenLabels: SpokenLabels? = null,
) {
  val progress = download.progress
  val spoken: (String?) -> Modifier = { text -> if (text == null) Modifier else Modifier.semantics { contentDescription = text } }
  when {
    progress != null -> {
      val percent = (progress * FULL_PERCENT).roundToInt()
      val spokenProgress = spokenLabels?.let { stringResource(it.progress, percent) }
      Column(Modifier.fillMaxWidth().testTag("$tag-progress"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          stringResource(progressLabel, percent),
          style = MaterialTheme.typography.titleSmall,
          modifier = spoken(spokenProgress),
        )
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("$tag-cancel")) {
          Text(stringResource(R.string.home_pack_cancel), style = MaterialTheme.typography.titleSmall)
        }
      }
    }
    download.failed -> {
      val spokenFailed = spokenLabels?.let { stringResource(it.failed) }
      Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          stringResource(failedLabel),
          style = MaterialTheme.typography.bodyLarge,
          color = MaterialTheme.colorScheme.error,
          modifier = Modifier.testTag("$tag-failed").then(spoken(spokenFailed)),
        )
        OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("$tag-retry")) {
          Icon(painterResource(R.drawable.download), contentDescription = null)
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.home_pack_retry), style = MaterialTheme.typography.titleSmall)
        }
      }
    }
    else -> {
      val spokenStart = spokenLabels?.let { stringResource(it.start) }
      OutlinedButton(onClick = onStart, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)) {
        Icon(painterResource(R.drawable.download), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(
          stringResource(startLabel),
          style = MaterialTheme.typography.titleSmall,
          textAlign = TextAlign.Center,
          modifier = spoken(spokenStart),
        )
      }
    }
  }
}

/**
 * Asks before a pack download and shows its catalog size. The connection type is not read: the
 * app holds no network-state permission, so the dialog says that mobile data may cost money and
 * leaves the choice to the reader.
 */
@Composable
private fun DownloadConfirmDialog(
  title: String,
  spokenTitle: String,
  sizeBytes: Long,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title, modifier = Modifier.semantics { contentDescription = spokenTitle }) },
    text = {
      Text(
        stringResource(R.string.home_download_confirm_body, formatMegabytes(sizeBytes)),
        style = MaterialTheme.typography.bodyLarge,
      )
    },
    confirmButton = {
      TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp).testTag("home-download-confirm")) {
        Text(stringResource(R.string.home_download_confirm))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp).testTag("home-download-cancel")) {
        Text(stringResource(R.string.library_cancel))
      }
    },
    modifier = Modifier.testTag("home-download-dialog"),
  )
}

/**
 * The Library | Translate navigation around a top-level screen: a bottom bar on a narrow window,
 * a rail at the start on a landscape or wide one, where a bottom bar would take height the books
 * need. The content does not pad again for the system bar the navigation already covers.
 */
@Composable
fun TopLevelNavigation(
  libraryTabSelected: Boolean,
  onLibrary: () -> Unit,
  onTranslate: () -> Unit,
  content: @Composable () -> Unit,
) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val useRail = maxWidth > maxHeight || maxWidth >= WIDE_MIN_WIDTH
    val libraryIcon: @Composable () -> Unit = { Icon(painterResource(R.drawable.chrome_reader_mode), contentDescription = null) }
    val translateIcon: @Composable () -> Unit = { Icon(painterResource(R.drawable.ic_translate_button), contentDescription = null) }
    // The rail grows with its widest label; at large type the inset keeps "Kitaplık" off the edge.
    val labelInset = if (useRail) Modifier.padding(horizontal = 6.dp) else Modifier
    val libraryLabel: @Composable () -> Unit = { Text(stringResource(R.string.nav_library), maxLines = 1, modifier = labelInset) }
    val translateLabel: @Composable () -> Unit = { Text(stringResource(R.string.nav_translate), maxLines = 1, modifier = labelInset) }
    if (useRail) {
      Row(Modifier.fillMaxSize()) {
        NavigationRail(Modifier.testTag("nav-rail")) {
          Spacer(Modifier.heightIn(min = 8.dp))
          NavigationRailItem(
            selected = libraryTabSelected,
            onClick = onLibrary,
            icon = libraryIcon,
            label = libraryLabel,
            modifier = Modifier.testTag("nav-library"),
          )
          NavigationRailItem(
            selected = !libraryTabSelected,
            onClick = onTranslate,
            icon = translateIcon,
            label = translateLabel,
            modifier = Modifier.testTag("nav-translate"),
          )
        }
        Box(
          Modifier
            .weight(1f)
            .fillMaxHeight()
            .consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Start)),
        ) { content() }
      }
    } else {
      val density = LocalDensity.current
      var barHeight by remember { mutableStateOf(0.dp) }
      Column(Modifier.fillMaxSize()) {
        Box(
          Modifier
            .weight(1f)
            .fillMaxWidth()
            .consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
            // The keyboard covers the bar too: the content pads only for the part of the
            // keyboard above the bar, not for the bar's height a second time.
            .consumeWindowInsets(PaddingValues(bottom = barHeight)),
        ) { content() }
        NavigationBar(
          Modifier
            .testTag("nav-bar")
            .onSizeChanged { barHeight = with(density) { it.height.toDp() } },
        ) {
          NavigationBarItem(
            selected = libraryTabSelected,
            onClick = onLibrary,
            icon = libraryIcon,
            label = libraryLabel,
            modifier = Modifier.testTag("nav-library"),
          )
          NavigationBarItem(
            selected = !libraryTabSelected,
            onClick = onTranslate,
            icon = translateIcon,
            label = translateLabel,
            modifier = Modifier.testTag("nav-translate"),
          )
        }
      }
    }
  }
}
