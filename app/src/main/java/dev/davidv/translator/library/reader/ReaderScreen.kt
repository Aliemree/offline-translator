package dev.davidv.translator.library.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.davidv.translator.R

private const val MAX_PAGE_DIGITS = 6
private val NIGHT_BACKGROUND = Color(0xFF101010)

/**
 * Reader for one book: the zoomable document, page indicator, go-to-page dialog, bookmarks and
 * night mode. The position is flushed when the screen stops, so leaving the app never loses it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
  viewModel: ReaderViewModel,
  onBack: () -> Unit,
  onRemoveFromLibrary: () -> Unit,
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val currentPage by viewModel.currentPage.collectAsStateWithLifecycle()
  var showGoTo by rememberSaveable { mutableStateOf(false) }
  var showBookmarks by rememberSaveable { mutableStateOf(false) }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.flushPosition() }
  val ready = state as? ReaderUiState.Ready

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          if (ready != null) Text(ready.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        navigationIcon = {
          IconButton(onClick = onBack) {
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
            ReaderActions(
              ready = ready,
              bookmarked = currentPage in ready.bookmarks,
              onToggleBookmark = { viewModel.toggleBookmark(currentPage) },
              onShowBookmarks = { showBookmarks = true },
              onToggleNight = viewModel::toggleNightMode,
              onToggleFit = viewModel::toggleFitMode,
            )
          }
        },
      )
    },
  ) { padding ->
    Box(Modifier.fillMaxSize().padding(padding)) {
      when (val s = state) {
        is ReaderUiState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
        is ReaderUiState.Error -> ReaderErrorView(s.reason, onRemoveFromLibrary, Modifier.align(Alignment.Center))
        is ReaderUiState.Ready -> {
          val document = viewModel.document
          if (document != null) {
            ZoomableDocument(
              document = document,
              pageSizes = s.pageSizes,
              initialPageIndex = s.initialPageIndex,
              initialOffsetFraction = s.initialOffsetFraction,
              nightMode = s.nightMode,
              fitMode = s.fitMode,
              pageRequests = viewModel.pageRequests,
              onVisiblePositionChanged = viewModel::onVisiblePositionChanged,
              modifier = Modifier.background(if (s.nightMode) NIGHT_BACKGROUND else MaterialTheme.colorScheme.surfaceVariant),
            )
          }
        }
      }
    }
  }

  if (ready != null && showGoTo) {
    GoToPageDialog(
      pageCount = ready.pageSizes.size,
      onGo = { page ->
        viewModel.requestPage(page - 1)
        showGoTo = false
      },
      onDismiss = { showGoTo = false },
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
          viewModel.requestPage(page)
          showBookmarks = false
        },
      )
    }
  }
}

@Composable
private fun ReaderActions(
  ready: ReaderUiState.Ready,
  bookmarked: Boolean,
  onToggleBookmark: () -> Unit,
  onShowBookmarks: () -> Unit,
  onToggleNight: () -> Unit,
  onToggleFit: () -> Unit,
) {
  // The button names the mode it switches to, so its label always describes what a tap does.
  val toPage = ready.fitMode == FitMode.Width
  IconButton(onClick = onToggleFit, modifier = Modifier.testTag("reader-fit")) {
    Icon(
      painterResource(if (toPage) R.drawable.fit_page else R.drawable.fit_width),
      contentDescription = stringResource(if (toPage) R.string.reader_fit_page else R.string.reader_fit_width),
    )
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
  IconButton(onClick = onShowBookmarks, modifier = Modifier.testTag("reader-bookmarks")) {
    Icon(painterResource(R.drawable.list), contentDescription = stringResource(R.string.reader_bookmarks))
  }
  IconToggleButton(
    checked = ready.nightMode,
    onCheckedChange = { onToggleNight() },
    modifier = Modifier.testTag("reader-night"),
  ) {
    Icon(painterResource(R.drawable.dark_mode), contentDescription = stringResource(R.string.reader_night_mode))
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

/** Accepts digits only; the Go button is enabled only for a page inside the document. */
@Composable
private fun GoToPageDialog(
  pageCount: Int,
  onGo: (Int) -> Unit,
  onDismiss: () -> Unit,
) {
  var text by rememberSaveable { mutableStateOf("") }
  val page = text.toIntOrNull()?.takeIf { it in 1..pageCount }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.reader_go_to_page)) },
    text = {
      OutlinedTextField(
        value = text,
        onValueChange = { value -> text = value.filter(Char::isDigit).take(MAX_PAGE_DIGITS) },
        label = { Text(stringResource(R.string.reader_go_to_page_hint, pageCount)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { page?.let(onGo) }),
        modifier = Modifier.fillMaxWidth().testTag("reader-goto"),
      )
    },
    confirmButton = {
      TextButton(
        onClick = { page?.let(onGo) },
        enabled = page != null,
        modifier = Modifier.testTag("reader-goto-confirm"),
      ) {
        Text(stringResource(R.string.reader_go))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
    },
  )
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

/** Explains why the book cannot be shown and offers to remove it from the library. */
@Composable
private fun ReaderErrorView(
  reason: ReaderError,
  onRemoveFromLibrary: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val message =
    when (reason) {
      ReaderError.PasswordProtected -> R.string.reader_error_password
      ReaderError.FileMissingOrUnreadable -> R.string.reader_error_unreadable
    }
  Column(
    modifier = modifier.padding(24.dp).testTag("reader-error"),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(stringResource(message), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    Spacer(Modifier.height(16.dp))
    Button(onClick = onRemoveFromLibrary) { Text(stringResource(R.string.reader_remove_from_library)) }
  }
}
