package dev.davidv.translator.library.home

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.ui.BookCollection
import dev.davidv.translator.library.ui.LibraryDialogs
import dev.davidv.translator.library.ui.LibraryEventsEffect
import dev.davidv.translator.library.ui.LibraryItem
import dev.davidv.translator.library.ui.LibrarySearchField
import dev.davidv.translator.library.ui.LibraryUiState
import dev.davidv.translator.library.ui.LibraryViewModel
import dev.davidv.translator.library.ui.ListCard
import dev.davidv.translator.library.ui.NowPlayingBar
import dev.davidv.translator.library.ui.ScanDraftsRow
import dev.davidv.translator.library.ui.rememberBookPicker

/** Font scale from which the home screen switches to its large-type arrangement. */
const val LARGE_TYPE_FONT_SCALE = 1.5f

/** Width from which the home screen and the navigation use the wide arrangement in any orientation. */
private val WIDE_MIN_WIDTH = 840.dp

/** Height below which a landscape window keeps one scrolling column, so "Continue reading" fits. */
private val TWO_PANE_MIN_HEIGHT = 480.dp

/**
 * The pair offer shown while no translation pair is installed. [sizeBytes] is the catalog size of
 * the English → Turkish pack, or null when the catalog does not list Turkish.
 */
data class PackOffer(
  val sizeBytes: Long?,
  val downloading: Boolean,
)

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
  onDownloadVoice: () -> Unit,
  onChooseLanguage: () -> Unit,
  nowPlaying: NarrationUiState?,
  onPlayPause: () -> Unit,
) {
  val libraryViewModel = viewModel<LibraryViewModel>(factory = LibraryViewModel.factory())
  val homeViewModel = viewModel<HomeViewModel>(factory = HomeViewModel.factory())
  val library by libraryViewModel.state.collectAsStateWithLifecycle()
  val continueBook by homeViewModel.continueBook.collectAsStateWithLifecycle()
  val app = LocalContext.current.applicationContext as? TranslatorApplication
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
  var queryText by rememberSaveable { mutableStateOf(library.query) }
  var confirmDownload by rememberSaveable { mutableStateOf(false) }
  val pickBook = rememberBookPicker(libraryViewModel)

  LibraryEventsEffect(libraryViewModel, snackbarHost, openBook)

  Box(Modifier.fillMaxSize()) {
    HomeContent(
      continueBook = continueBook,
      library = library,
      queryText = queryText,
      onQueryChange = {
        queryText = it
        libraryViewModel.setQuery(it)
      },
      packOffer = packOffer,
      nowPlaying = nowPlaying,
      onPlayPause = onPlayPause,
      // A book whose last opening ended the app is not reopened from the card; the library's
      // notice about it is on screen until the reader closes it or removes the book.
      onContinue = { id -> if (app?.openGuard?.mayAutoOpen(id) != false) openBook(id) },
      onOpenBook = openBook,
      onDeleteBook = { pendingDelete = it },
      onAddBook = pickBook,
      onScanDocument = { onScan(ScanKind.DOCUMENT) },
      onHandwriting = { onScan(ScanKind.HANDWRITING) },
      onOpenScanDrafts = onOpenScanDrafts,
      onSettings = onSettings,
      onDownloadPair = { confirmDownload = true },
      onDownloadVoice = onDownloadVoice,
      onChooseLanguage = onChooseLanguage,
    )
    SnackbarHost(snackbarHost, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
  }

  LibraryDialogs(libraryViewModel, library.items, pendingDelete, onPendingDeleteChange = { pendingDelete = it })

  if (confirmDownload && packOffer?.sizeBytes != null) {
    DownloadConfirmDialog(
      sizeBytes = packOffer.sizeBytes,
      onConfirm = {
        confirmDownload = false
        onDownloadPair()
      },
      onDismiss = { confirmDownload = false },
    )
  }
}

/** Whether the home screen shows two panes for a content area of this size. */
internal fun homeTwoPane(
  widthDp: Float,
  heightDp: Float,
): Boolean = (widthDp >= WIDE_MIN_WIDTH.value || widthDp > heightDp) && heightDp >= TWO_PANE_MIN_HEIGHT.value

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
  onDownloadVoice: () -> Unit,
  onChooseLanguage: () -> Unit,
) {
  val largeType = LocalDensity.current.fontScale >= LARGE_TYPE_FONT_SCALE
  // The pack card goes first only on an empty library; with books, "Continue reading" stays first.
  val packFirst = packOffer != null && library.isEmpty
  val showDrafts = library.scanDrafts > 0 && queryText.isBlank()
  val pack: @Composable (Modifier) -> Unit = { modifier ->
    if (packOffer != null) PackCard(packOffer, largeType, onDownloadPair, onDownloadVoice, onChooseLanguage, modifier)
  }
  val lead: @Composable (Modifier) -> Unit = { modifier ->
    when {
      continueBook != null -> ContinueCard(continueBook, compact = largeType, onContinue = onContinue, modifier = modifier)
      library.isEmpty -> WelcomeCard(modifier)
    }
  }
  Column(
    Modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.surfaceContainer)
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("home"),
  ) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      if (homeTwoPane(maxWidth.value, maxHeight.value)) {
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
              if (showDrafts) ScanDraftsRow(library.scanDrafts, onOpenScanDrafts)
              if (!packFirst) pack(Modifier)
            }
            VerticalDivider()
            Column(Modifier.weight(0.54f).fillMaxHeight()) {
              LibraryHeader(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
              LibraryBody(library, queryText, onQueryChange)
              if (library.isEmpty) {
                EmptyLibraryCard(Modifier.padding(16.dp))
              } else {
                BookCollection(items = library.items, onOpen = onOpenBook, onDelete = onDeleteBook)
              }
            }
          }
        }
      } else {
        LazyColumn(
          Modifier.fillMaxSize().testTag("home-list"),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          item(key = "top") { HomeTopBar(onSettings) }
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
          if (showDrafts) item(key = "drafts") { ScanDraftsRow(library.scanDrafts, onOpenScanDrafts) }
          if (packOffer != null && !packFirst) item(key = "pack") { pack(Modifier.padding(horizontal = 16.dp)) }
          item(key = "library") {
            Column {
              LibraryHeader(Modifier.padding(horizontal = 16.dp))
              LibraryBody(library, queryText, onQueryChange)
            }
          }
          if (library.isEmpty) {
            item(key = "empty") { EmptyLibraryCard(Modifier.padding(horizontal = 16.dp)) }
          } else {
            items(library.items, key = { "book-${it.id}" }) { item: LibraryItem ->
              Box(Modifier.padding(horizontal = 16.dp)) {
                ListCard(item, onClick = { onOpenBook(item.id) }, onDelete = { onDeleteBook(item.id) })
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

@Composable
private fun HomeTopBar(onSettings: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      stringResource(R.string.app_name),
      style = MaterialTheme.typography.headlineSmall,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f).semantics { heading() },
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
) {
  if (!library.isEmpty) {
    LibrarySearchField(
      queryText = queryText,
      onQueryChange = onQueryChange,
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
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

/**
 * Says that translation needs a language pack while reading does not, and offers the English →
 * Turkish pack, the Turkish voice and the full language list. At large type the buttons come
 * before the explanation on screen so they stay on the first screen; a screen reader still reads
 * the explanation first (traversal order).
 */
@Composable
private fun PackCard(
  offer: PackOffer,
  largeType: Boolean,
  onDownloadPair: () -> Unit,
  onDownloadVoice: () -> Unit,
  onChooseLanguage: () -> Unit,
  modifier: Modifier,
) {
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
        Icon(painterResource(R.drawable.info), contentDescription = null)
        Spacer(Modifier.width(10.dp))
        Text(
          stringResource(R.string.home_pack_title),
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.semantics { heading() },
        )
      }
      val body: @Composable () -> Unit = {
        Text(
          stringResource(R.string.home_pack_body),
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.semantics { traversalIndex = 1f },
        )
      }
      if (!largeType) body()
      Column(Modifier.semantics { traversalIndex = 2f }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (offer.sizeBytes != null) {
          OutlinedButton(
            onClick = onDownloadPair,
            enabled = !offer.downloading,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("home-pack-download"),
          ) {
            Icon(painterResource(R.drawable.download), contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
              stringResource(if (offer.downloading) R.string.home_pack_downloading else R.string.home_pack_download_pair),
              style = MaterialTheme.typography.titleSmall,
              textAlign = TextAlign.Center,
            )
          }
          if (offer.downloading) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        OutlinedButton(
          onClick = onDownloadVoice,
          modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("home-pack-voice"),
        ) {
          Icon(painterResource(R.drawable.download), contentDescription = null)
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.home_pack_download_voice), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        }
        TextButton(
          onClick = onChooseLanguage,
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("home-pack-other"),
        ) {
          Text(stringResource(R.string.home_pack_other), style = MaterialTheme.typography.titleSmall)
        }
      }
      if (largeType) body()
    }
  }
}

/**
 * Asks before the English → Turkish download and shows its catalog size. The connection type is
 * not read: the app holds no network-state permission, so the dialog says that mobile data may
 * cost money and leaves the choice to the reader.
 */
@Composable
private fun DownloadConfirmDialog(
  sizeBytes: Long,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.home_download_confirm_title)) },
    text = {
      Text(
        stringResource(R.string.home_download_confirm_body, Formatter.formatShortFileSize(context, sizeBytes)),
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
    val libraryLabel: @Composable () -> Unit = { Text(stringResource(R.string.nav_library), maxLines = 1) }
    val translateLabel: @Composable () -> Unit = { Text(stringResource(R.string.nav_translate), maxLines = 1) }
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
      Column(Modifier.fillMaxSize()) {
        Box(
          Modifier
            .weight(1f)
            .fillMaxWidth()
            .consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
        ) { content() }
        NavigationBar(Modifier.testTag("nav-bar")) {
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
