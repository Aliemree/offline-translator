package dev.davidv.translator.library.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.davidv.translator.R
import dev.davidv.translator.errors.ErrorAction
import dev.davidv.translator.errors.openStorageSettings
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.ui.components.FittingAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val GRID_MIN_WIDTH = 600.dp
private val GRID_CELL_MIN_WIDTH = 160.dp
private const val GRID_CELL_MAX_FONT_SCALE = 1.5f
private val MIN_TOUCH_TARGET = 48.dp
private val LIST_COVER_WIDTH = 56.dp
private val LIST_COVER_HEIGHT = 80.dp
private val GRID_COVER_HEIGHT = 200.dp
private const val PDF_MIME = "application/pdf"

/**
 * Lists the library's books as a grid on wide windows and a list on narrow ones, with search,
 * reading progress, PDF import and delete behind a confirmation. While a book is read aloud in the
 * background ([nowPlaying]), a bar at the bottom names it with play/pause ([onPlayPause]) and a way
 * back into the book.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
  viewModel: LibraryViewModel,
  onOpenBook: (String) -> Unit,
  onBack: () -> Unit,
  onScan: (() -> Unit)? = null,
  onOpenScanDrafts: (() -> Unit)? = null,
  nowPlaying: NarrationUiState? = null,
  onPlayPause: () -> Unit = {},
  onOpenStorage: (() -> Unit)? = null,
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val snackbarHost = remember { SnackbarHostState() }
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  // The search field may still hold focus with the keyboard up; leaving it open would cover the
  // reader and spend the first Back on closing it.
  val openBook: (String) -> Unit = { id ->
    focusManager.clearFocus()
    keyboard?.hide()
    onOpenBook(id)
  }
  var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingRename by rememberSaveable { mutableStateOf<String?>(null) }
  var queryText by rememberSaveable { mutableStateOf(state.query) }
  val pickBook = rememberBookPicker(viewModel)

  LibraryEventsEffect(viewModel, snackbarHost, openBook, onOpenStorage)
  val actionsInBody = actionsOverflowTitle(hasScan = onScan != null)

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.library_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
          IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
          }
        },
        actions = { if (!actionsInBody) LibraryActions(state.importing, onAddBook = { pickBook() }, onScan = onScan) },
      )
    },
    snackbarHost = { SnackbarHost(snackbarHost) },
    bottomBar = { NowPlayingBar(nowPlaying, onPlayPause, openBook) },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      if (actionsInBody) {
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
          LibraryActions(state.importing, onAddBook = { pickBook() }, onScan = onScan)
        }
      }
      LibrarySearchField(
        queryText = queryText,
        onQueryChange = {
          queryText = it
          viewModel.setQuery(it)
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
      )
      if (state.loaded && !state.isEmpty) LibrarySortRow(state.sort, viewModel::setSort, Modifier.padding(horizontal = 16.dp))
      if (state.importing) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("library-importing")) {
          Text(stringResource(R.string.library_importing), style = MaterialTheme.typography.bodyMedium)
          LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        }
      }
      // A search looks for books; the row would only take room from the results then.
      if (onOpenScanDrafts != null && state.scanDrafts > 0 && queryText.isBlank()) {
        ScanDraftsRow(state.scanDrafts, onOpenScanDrafts)
      }
      // Before the book list has been read once, neither the empty library nor a list is shown.
      when {
        !state.loaded -> Unit
        state.isEmpty ->
          EmptyLibrary(
            importing = state.importing,
            onAddBook = { pickBook() },
            modifier = Modifier.fillMaxSize(),
          )
        state.noMatches -> NoMatches(queryText, Modifier.padding(16.dp))
        else ->
          BookCollection(
            items = state.items,
            onOpen = openBook,
            onDelete = { pendingDelete = it },
            onRename = { pendingRename = it },
            sort = state.sort,
          )
      }
    }
  }

  LibraryDialogs(
    viewModel,
    state.items,
    pendingDelete,
    onPendingDeleteChange = { pendingDelete = it },
    pendingRename = pendingRename,
    onPendingRenameChange = { pendingRename = it },
  )
}

/** "Sırala: <order>" with a menu of the orders; at least 48 dp high. */
@Composable
internal fun LibrarySortRow(
  sort: LibrarySort,
  onSort: (LibrarySort) -> Unit,
  modifier: Modifier = Modifier,
) {
  var open by remember { mutableStateOf(false) }
  Box(modifier) {
    TextButton(
      onClick = { open = true },
      modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-sort"),
    ) {
      Text(stringResource(R.string.library_sort_label, stringResource(sortLabel(sort))), maxLines = 2)
      Icon(painterResource(R.drawable.expandmore), contentDescription = null)
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      LibrarySort.entries.forEach { order ->
        DropdownMenuItem(
          text = { Text(stringResource(sortLabel(order))) },
          onClick = {
            open = false
            onSort(order)
          },
          leadingIcon = { RadioButton(selected = order == sort, onClick = null) },
          modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET).testTag("library-sort-${order.name.lowercase()}"),
        )
      }
    }
  }
}

private fun sortLabel(sort: LibrarySort): Int =
  when (sort) {
    LibrarySort.RECENT -> R.string.library_sort_recent
    LibrarySort.TITLE -> R.string.library_sort_title
    LibrarySort.ADDED -> R.string.library_sort_added
  }

/**
 * Runs [scroll] when [key] changes after the first composition. The last key is saved with the
 * screen, so a rotation keeps the reader's scroll position.
 */
@Composable
internal fun ScrollToTopOnChange(
  key: LibrarySort?,
  scroll: suspend () -> Unit,
) {
  var shown by rememberSaveable { mutableStateOf(key) }
  LaunchedEffect(key) {
    if (key != shown) {
      shown = key
      scroll()
    }
  }
}

/** Says that the search for [query] found no book, so an empty list is not read as an empty library. */
@Composable
internal fun NoMatches(
  query: String,
  modifier: Modifier = Modifier,
) {
  Text(
    stringResource(R.string.library_no_matches, query.trim()),
    style = MaterialTheme.typography.bodyLarge,
    textAlign = TextAlign.Center,
    modifier = modifier.fillMaxWidth().testTag("library-no-matches"),
  )
}

/**
 * Opens the system file picker for a PDF and imports the chosen file. A cancelled picker returns
 * null and changes nothing. The file is copied into the library, so no persistable URI permission
 * is taken.
 */
@Composable
internal fun rememberBookPicker(viewModel: LibraryViewModel): () -> Unit {
  val context = LocalContext.current
  val picker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) viewModel.import(context, uri)
    }
  return { picker.launch(arrayOf(PDF_MIME)) }
}

/**
 * Opens books the view model asks for and shows its messages in [snackbarHost]. A message's
 * "Open storage" action opens the app's Storage screen ([onOpenStorage]), or the system storage
 * settings where the host has none.
 */
@Composable
internal fun LibraryEventsEffect(
  viewModel: LibraryViewModel,
  snackbarHost: SnackbarHostState,
  onOpenBook: (String) -> Unit,
  onOpenStorage: (() -> Unit)? = null,
) {
  val context = LocalContext.current
  val currentOpenBook by rememberUpdatedState(onOpenBook)
  val currentOpenStorage by rememberUpdatedState(onOpenStorage)
  LaunchedEffect(viewModel) {
    viewModel.events.collect { event ->
      when (event) {
        is LibraryEvent.OpenBook -> currentOpenBook(event.bookId)
        // The book is gone from the list already; it is removed for good when the message closes
        // without undo.
        is LibraryEvent.Deleted ->
          launch {
            val result =
              snackbarHost.showSnackbar(
                message = context.getString(R.string.library_deleted, event.title),
                actionLabel = context.getString(R.string.library_undo),
                withDismissAction = true,
                duration = SnackbarDuration.Long,
              )
            if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete(event.bookId) else viewModel.finishDelete(event.bookId)
          }
        // showSnackbar suspends until dismissed; launching keeps later events, such as opening
        // a book, from waiting for it.
        is LibraryEvent.ShowMessage ->
          if (event.beforeOpen && event.action == null) {
            // The reader opens right after, which would take a snackbar away unseen.
            Toast.makeText(context, event.messageRes, Toast.LENGTH_LONG).show()
          } else {
            launch {
              val action = event.action
              val result =
                snackbarHost.showSnackbar(
                  message = context.getString(event.messageRes),
                  actionLabel = action?.let { context.getString(it.label) },
                  duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short,
                )
              if (result == SnackbarResult.ActionPerformed && action == ErrorAction.OPEN_STORAGE) {
                currentOpenStorage?.invoke() ?: openStorageSettings(context)
              }
            }
          }
      }
    }
  }
}

/**
 * The title search over the library, a real text field with the search action on the keyboard.
 * The list filters as the user types; the search action closes the keyboard, so the matches it
 * covered come into view.
 */
@Composable
internal fun LibrarySearchField(
  queryText: String,
  onQueryChange: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val keyboard = LocalSoftwareKeyboardController.current
  val focusManager = LocalFocusManager.current
  OutlinedTextField(
    value = queryText,
    onValueChange = onQueryChange,
    placeholder = { Text(stringResource(R.string.library_search_hint)) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions =
      KeyboardActions(
        onSearch = {
          onQueryChange(queryText)
          focusManager.clearFocus()
          keyboard?.hide()
        },
      ),
    modifier = modifier.testTag("library-search"),
  )
}

/** "PDF ekle" and, when the scanner is offered, "Tara": icon and word, at least 48 dp high. */
@Composable
private fun LibraryActions(
  importing: Boolean,
  onAddBook: () -> Unit,
  onScan: (() -> Unit)?,
) {
  TextButton(
    onClick = onAddBook,
    enabled = !importing,
    modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-import"),
  ) {
    Icon(painterResource(R.drawable.add_material), contentDescription = null)
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.library_add_book), maxLines = 1)
  }
  if (onScan != null) {
    TextButton(
      onClick = onScan,
      modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-scan"),
    ) {
      Icon(painterResource(R.drawable.photo_camera), contentDescription = null)
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.scan_title), maxLines = 1)
    }
  }
}

/**
 * True when the title and the action words do not fit one top bar line at the current width and
 * font size. The actions then move into a row of their own under the bar, so the title is never
 * cut and the actions keep their words.
 */
@Composable
private fun actionsOverflowTitle(hasScan: Boolean): Boolean {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val widthDp = LocalConfiguration.current.screenWidthDp
  val typography = MaterialTheme.typography
  val title = stringResource(R.string.library_title)
  val labels = listOfNotNull(stringResource(R.string.library_add_book), stringResource(R.string.scan_title).takeIf { hasScan })
  return remember(widthDp, density, title, labels, typography) {
    with(density) {
      val titleDp = measurer.measure(title, typography.titleLarge).size.width.toDp().value
      val actionsDp = labels.sumOf { (measurer.measure(it, typography.labelLarge).size.width.toDp().value + ACTION_CHROME_DP).toDouble() }
      titleDp + actionsDp + BAR_CHROME_DP > widthDp
    }
  }
}

/** Padding, icon and gap of one icon-and-word text button, in dp. */
private const val ACTION_CHROME_DP = 56f

/** Navigation icon, title inset and end inset of the top bar, in dp. */
private const val BAR_CHROME_DP = 80f

/**
 * The delete confirmation for the book [pendingDelete] names, the rename dialog for the book
 * [pendingRename] names, and the notice about a book whose last opening ended the app. A confirmed
 * delete hides the book and offers undo before the book is removed.
 */
@Composable
internal fun LibraryDialogs(
  viewModel: LibraryViewModel,
  items: List<LibraryItem>,
  pendingDelete: String?,
  onPendingDeleteChange: (String?) -> Unit,
  pendingRename: String? = null,
  onPendingRenameChange: (String?) -> Unit = {},
) {
  val renameTarget = items.firstOrNull { it.id == pendingRename }
  if (pendingRename != null && renameTarget == null) onPendingRenameChange(null)
  if (renameTarget != null) {
    RenameDialog(
      current = renameTarget.title,
      onRename = { title ->
        viewModel.rename(renameTarget.id, title)
        onPendingRenameChange(null)
      },
      onDismiss = { onPendingRenameChange(null) },
    )
  }
  val target = items.firstOrNull { it.id == pendingDelete }
  if (pendingDelete != null && target == null) onPendingDeleteChange(null)
  if (target != null) {
    FittingAlertDialog(
      onDismissRequest = { onPendingDeleteChange(null) },
      title = stringResource(R.string.library_delete_title),
      text = { Text(stringResource(R.string.library_delete_message, target.title)) },
      buttons = {
        TextButton(
          onClick = { onPendingDeleteChange(null) },
          modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-delete-cancel"),
        ) { Text(stringResource(R.string.library_cancel)) }
        TextButton(
          onClick = {
            viewModel.deleteWithUndo(target.id)
            onPendingDeleteChange(null)
          },
          modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-delete-confirm"),
        ) { Text(stringResource(R.string.library_delete)) }
      },
    )
  }

  val passwordRequest by viewModel.passwordRequest.collectAsStateWithLifecycle()
  passwordRequest?.let { request ->
    val context = LocalContext.current
    PasswordDialog(
      wrongPassword = request.wrongPassword,
      checking = request.checking,
      onSubmit = { viewModel.submitImportPassword(context, it) },
      onCancel = viewModel::cancelImportPassword,
    )
  }

  val crashLoop by viewModel.crashLoop.collectAsStateWithLifecycle()
  crashLoop?.let { notice ->
    CrashLoopDialog(notice, onClose = viewModel::dismissCrashLoop, onRemove = viewModel::removeCrashLoopBook)
  }
}

/**
 * Asks for a new title, starting from [current] selected whole, so typing replaces it and a tap
 * places the cursor for an edit; "Kaydet" is off while the field is blank.
 */
@Composable
private fun RenameDialog(
  current: String,
  onRename: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var field by rememberSaveable(current, stateSaver = TextFieldValue.Saver) {
    mutableStateOf(TextFieldValue(current, selection = TextRange(0, current.length)))
  }
  val text = field.text
  val focus = remember { FocusRequester() }
  FittingAlertDialog(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.library_rename_title),
    text = {
      // The dialog composes its content in its own window, later than this function; asking for
      // focus from here could run before the field is attached and throw.
      LaunchedEffect(focus) { focus.requestFocus() }
      OutlinedTextField(
        value = field,
        onValueChange = { field = it },
        label = { Text(stringResource(R.string.library_rename_label)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onRename(text) }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("library-rename-field"),
      )
    },
    buttons = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-rename-cancel"),
      ) { Text(stringResource(R.string.library_cancel)) }
      TextButton(
        onClick = { onRename(text) },
        enabled = text.isNotBlank(),
        modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-rename-confirm"),
      ) { Text(stringResource(R.string.library_rename_save)) }
    },
  )
}

/**
 * Tells the reader that [notice]'s book ended the app the last time it was opened. Closing keeps
 * the book; it opens again only when tapped.
 */
@Composable
private fun CrashLoopDialog(
  notice: CrashLoopNotice,
  onClose: () -> Unit,
  onRemove: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(notice.title) },
    text = { Text(stringResource(notice.messageRes)) },
    confirmButton = {
      TextButton(
        onClick = onClose,
        modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("crash-loop-close"),
      ) { Text(stringResource(ErrorAction.CLOSE.label)) }
    },
    dismissButton = {
      TextButton(
        onClick = onRemove,
        modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("crash-loop-remove"),
      ) { Text(stringResource(ErrorAction.REMOVE_FROM_LIBRARY.label)) }
    },
    modifier = Modifier.testTag("crash-loop-dialog"),
  )
}

/** Empty-library message with a labelled add button, disabled while an import runs. */
@Composable
internal fun EmptyLibrary(
  importing: Boolean,
  onAddBook: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        stringResource(R.string.library_empty),
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag("library-empty"),
      )
      Spacer(Modifier.height(16.dp))
      Button(
        onClick = onAddBook,
        enabled = !importing,
        modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("library-import-empty"),
      ) {
        Icon(painterResource(R.drawable.add_material), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.library_add_book))
      }
    }
  }
}

@Composable
internal fun BookCollection(
  items: List<LibraryItem>,
  onOpen: (String) -> Unit,
  onDelete: (String) -> Unit,
  onRename: ((String) -> Unit)? = null,
  sort: LibrarySort? = null,
) {
  val listState = rememberLazyListState()
  val gridState = rememberLazyGridState()
  // A new order starts at its first book; a list keyed by book would otherwise keep the book that
  // was on top in view and move the new first books above the screen.
  ScrollToTopOnChange(sort) {
    listState.scrollToItem(0)
    gridState.scrollToItem(0)
  }
  // Larger text needs wider cells, so the title and the delete button keep room on one row; the
  // growth stops at 1.5x so very large font scales still leave more than one column on tablets.
  val cellMinWidth = GRID_CELL_MIN_WIDTH * LocalDensity.current.fontScale.coerceIn(1f, GRID_CELL_MAX_FONT_SCALE)
  BoxWithConstraints(Modifier.fillMaxSize()) {
    if (maxWidth >= GRID_MIN_WIDTH) {
      LazyVerticalGrid(
        columns = GridCells.Adaptive(cellMinWidth),
        state = gridState,
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
      ) {
        items(items, key = { it.id }) { item ->
          GridCard(item, onClick = { onOpen(item.id) }, onDelete = { onDelete(item.id) }, onRename = onRename?.let { { it(item.id) } })
        }
      }
    } else {
      LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
      ) {
        items(items, key = { it.id }) { item ->
          ListCard(item, onClick = { onOpen(item.id) }, onDelete = { onDelete(item.id) }, onRename = onRename?.let { { it(item.id) } })
        }
      }
    }
  }
}

@Composable
internal fun ListCard(
  item: LibraryItem,
  onClick: () -> Unit,
  onDelete: () -> Unit,
  onRename: (() -> Unit)? = null,
) {
  Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("library-item-${item.id}")) {
    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Cover(item.coverFile, Modifier.size(LIST_COVER_WIDTH, LIST_COVER_HEIGHT))
      Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        BookTexts(item)
      }
      BookActions(item, onDelete, onRename)
    }
  }
}

@Composable
private fun GridCard(
  item: LibraryItem,
  onClick: () -> Unit,
  onDelete: () -> Unit,
  onRename: (() -> Unit)?,
) {
  Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("library-item-${item.id}")) {
    Column(Modifier.padding(8.dp)) {
      Cover(item.coverFile, Modifier.fillMaxWidth().height(GRID_COVER_HEIGHT))
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { BookTexts(item) }
        BookActions(item, onDelete, onRename)
      }
    }
  }
}

/** Opens the unfinished scans; shown above the books while there are any. */
@Composable
internal fun ScanDraftsRow(
  count: Int,
  onOpen: () -> Unit,
) {
  OutlinedCard(
    onClick = onOpen,
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 4.dp)
        .heightIn(min = MIN_TOUCH_TARGET)
        .testTag("library-scan-drafts"),
  ) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(R.drawable.document_scanner), contentDescription = null)
      Spacer(Modifier.width(12.dp))
      Text(
        stringResource(R.string.library_scan_drafts, count),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.weight(1f),
      )
      Icon(painterResource(R.drawable.chevron_right), contentDescription = null)
    }
  }
}

/** The scan or handwriting mark of a book made in the app; imported books have none. */
@Composable
private fun OriginMark(origin: BookOrigin) {
  val (icon, label) =
    when (origin) {
      BookOrigin.SCAN -> R.drawable.document_scanner to R.string.library_origin_scan
      BookOrigin.HANDWRITING -> R.drawable.draw to R.string.library_origin_handwriting
      BookOrigin.IMPORTED -> return
    }
  val text = stringResource(label)
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.padding(top = 2.dp).semantics(mergeDescendants = true) {}.testTag("library-origin-${origin.dbValue}"),
  ) {
    Icon(
      painterResource(icon),
      contentDescription = text,
      tint = MaterialTheme.colorScheme.primary,
      modifier = Modifier.size(16.dp),
    )
    Spacer(Modifier.width(4.dp))
    Text(
      text,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.primary,
      maxLines = 1,
      modifier = Modifier.clearAndSetSemantics {},
    )
  }
}

/** The mark of a book whose file opens only with its password. */
@Composable
private fun LockMark() {
  val text = stringResource(R.string.library_locked_badge)
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.padding(top = 2.dp).semantics(mergeDescendants = true) {}.testTag("library-locked"),
  ) {
    Icon(
      painterResource(R.drawable.lock),
      contentDescription = text,
      tint = MaterialTheme.colorScheme.primary,
      modifier = Modifier.size(16.dp),
    )
    Spacer(Modifier.width(4.dp))
    Text(
      text,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.primary,
      maxLines = 1,
      modifier = Modifier.clearAndSetSemantics {},
    )
  }
}

@Composable
private fun BookTexts(item: LibraryItem) {
  Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
  OriginMark(item.origin)
  if (item.locked) LockMark()
  Text(
    stringResource(R.string.library_pages_progress, item.currentPage + 1, item.pageCount, item.progressPercent),
    style = MaterialTheme.typography.bodySmall,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
  )
}

/**
 * The delete button, or, when the book can be renamed, a "more" button whose menu offers rename and
 * delete. Both are full 48 dp targets and are named for screen readers with the book's title.
 */
@Composable
private fun BookActions(
  item: LibraryItem,
  onDelete: () -> Unit,
  onRename: (() -> Unit)?,
) {
  if (onRename == null) {
    IconButton(
      onClick = onDelete,
      modifier = Modifier.sizeIn(minWidth = MIN_TOUCH_TARGET, minHeight = MIN_TOUCH_TARGET).testTag("library-delete-${item.id}"),
    ) {
      Icon(painterResource(R.drawable.delete), contentDescription = stringResource(R.string.library_delete))
    }
    return
  }
  var open by remember { mutableStateOf(false) }
  Box {
    IconButton(
      onClick = { open = true },
      modifier = Modifier.sizeIn(minWidth = MIN_TOUCH_TARGET, minHeight = MIN_TOUCH_TARGET).testTag("library-more-${item.id}"),
    ) {
      Icon(painterResource(R.drawable.more_vert), contentDescription = stringResource(R.string.library_book_actions, item.title))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      DropdownMenuItem(
        text = { Text(stringResource(R.string.library_rename)) },
        onClick = {
          open = false
          onRename()
        },
        leadingIcon = { Icon(painterResource(R.drawable.edit_text), contentDescription = null) },
        modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET).testTag("library-rename-${item.id}"),
      )
      DropdownMenuItem(
        text = { Text(stringResource(R.string.library_delete)) },
        onClick = {
          open = false
          onDelete()
        },
        leadingIcon = { Icon(painterResource(R.drawable.delete), contentDescription = null) },
        modifier = Modifier.heightIn(min = MIN_TOUCH_TARGET).testTag("library-delete-${item.id}"),
      )
    }
  }
}

/**
 * Shows the cover, or a placeholder icon when there is none or it cannot be decoded.
 *
 * The file's modification time is read and the picture decoded on [Dispatchers.IO], never on the
 * main thread. Every composition with a new [file] object (each library update builds one) checks
 * the time again and decodes only when it changed, so a cover replaced in place reloads. Each
 * visible item holds its own bitmap; items that scroll away drop it, which bounds memory without a
 * shared cache. The bitmap is decoded no wider than twice the available width in pixels.
 */
@Composable
internal fun Cover(
  file: File?,
  modifier: Modifier,
) {
  BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
    val density = LocalDensity.current
    val targetWidthPx = with(density) { (if (maxWidth == Dp.Infinity) LIST_COVER_WIDTH else maxWidth).roundToPx() }
    var bitmap by remember(file?.path, targetWidthPx) { mutableStateOf<Bitmap?>(null) }
    val decodedStamp = remember(file?.path, targetWidthPx) { longArrayOf(NO_COVER_STAMP) }
    // Keyed on the object, not the path: File compares by path, so a new object of the same file
    // would not run the check again.
    LaunchedEffect(IdentityKey(file), targetWidthPx) {
      if (file == null) return@LaunchedEffect
      val stamp = withContext(Dispatchers.IO) { file.lastModified() }
      if (stamp == decodedStamp[0]) return@LaunchedEffect
      bitmap = withContext(Dispatchers.IO) { decodeCover(file, targetWidthPx) }
      decodedStamp[0] = stamp
    }
    val decoded = bitmap
    if (decoded != null) {
      Image(decoded.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    } else {
      Icon(painterResource(R.drawable.chrome_reader_mode), contentDescription = null, modifier = Modifier.size(32.dp))
    }
  }
}

private const val NO_COVER_STAMP = Long.MIN_VALUE

/** A key equal only to itself, so an effect keyed on it runs again for every new object it wraps. */
private class IdentityKey(
  val value: Any?,
) {
  override fun equals(other: Any?): Boolean = other is IdentityKey && other.value === value

  override fun hashCode(): Int = System.identityHashCode(value)
}

/** Decodes [file] with a power-of-two sample size so the result is at most twice [targetWidthPx] wide. */
internal fun decodeCover(
  file: File,
  targetWidthPx: Int,
): Bitmap? {
  if (!file.isFile) return null
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(file.path, bounds)
  if (bounds.outWidth <= 0) return null
  var sample = 1
  while (bounds.outWidth / sample > targetWidthPx * 2) sample *= 2
  return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}
