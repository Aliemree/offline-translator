package dev.davidv.translator.library.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.FittingAlertDialog
import kotlin.math.roundToInt

private val MIN_TOUCH_TARGET = 48.dp

/** Lines of the text size sample at its largest size. */
private const val SAMPLE_LINES = 3

/** [density] with its font scale multiplied by [scale], for text that follows the reader's pane text size. */
fun scaledFont(
  density: Density,
  scale: Float,
): Density = Density(density.density, density.fontScale * scale)

/**
 * Chooses the translation pane's text size: the size in percent, smaller and larger buttons and a
 * sample sentence drawn at that size below them. Each step applies at once through [onChange].
 */
@Composable
fun PaneTextSizeDialog(
  scale: Float,
  onChange: (Float) -> Unit,
  onDismiss: () -> Unit,
) {
  FittingAlertDialog(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.reader_text_size),
    modifier = Modifier.testTag("reader-text-size-dialog"),
    text = {
      // The size and both buttons sit above the sample, each button half the width, so a large
      // font never squeezes a button label and a size change never moves the buttons.
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          stringResource(R.string.reader_text_size_value, (scale * 100).roundToInt()),
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("reader-text-size-value"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
          OutlinedButton(
            onClick = { onChange(PaneDisplay.smaller(scale)) },
            enabled = scale > PaneDisplay.TEXT_SCALES.first(),
            modifier = Modifier.weight(1f).sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("reader-text-smaller"),
          ) { Text(stringResource(R.string.reader_text_smaller), maxLines = 1, overflow = TextOverflow.Ellipsis) }
          OutlinedButton(
            onClick = { onChange(PaneDisplay.larger(scale)) },
            enabled = scale < PaneDisplay.TEXT_SCALES.last(),
            modifier = Modifier.weight(1f).sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("reader-text-larger"),
          ) { Text(stringResource(R.string.reader_text_larger), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        val density = LocalDensity.current
        // The sample keeps the height of its largest size, so the dialog and its buttons never
        // move while the size changes; a size that needs more lines scrolls inside it.
        val sampleHeight =
          with(scaledFont(density, PaneDisplay.TEXT_SCALES.last())) {
            MaterialTheme.typography.bodyLarge.lineHeight.toDp() * SAMPLE_LINES
          }
        androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides scaledFont(density, scale)) {
          Text(
            stringResource(R.string.reader_text_size_sample),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.height(sampleHeight).verticalScroll(rememberScrollState()),
          )
        }
      }
    },
    buttons = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("reader-text-size-done"),
      ) { Text(stringResource(R.string.reader_text_size_done)) }
    },
  )
}

/**
 * Searches the book's text and lists the pages that hold the words, each with the words in their
 * sentence. A tap on a result calls [onGo] with its page and the searched words and closes the
 * sheet. [search] is null while the book is not ready; the sheet then shows nothing to search.
 *
 * Running a search closes the keyboard, so the results get the sheet's height. On a short window
 * (a tablet or phone held sideways) the sheet drops its drag handle and title, puts the search
 * button beside the field and shows two snippet lines per result, one while the keyboard is up.
 * A 1340x800 tablet held sideways then keeps three results in view above the keyboard; a phone
 * held sideways shows three once the search has closed the keyboard.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReaderSearchSheet(
  search: BookSearch?,
  onGo: (page: Int, query: String) -> Unit,
  onDismiss: () -> Unit,
) {
  var query by rememberSaveable { mutableStateOf("") }
  var submitted by rememberSaveable { mutableStateOf("") }
  var progress by remember { mutableStateOf<SearchProgress?>(null) }
  var failed by remember { mutableStateOf(false) }
  val focus = remember { FocusRequester() }
  LaunchedEffect(search, submitted) {
    progress = null
    failed = false
    if (search == null || submitted.isBlank()) return@LaunchedEffect
    try {
      search.search(submitted).collect { progress = it }
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      // Only the type: an exception message may quote the book's text, and the log can leave the device.
      android.util.Log.w("ReaderSearch", "Search failed: ${e.javaClass.simpleName}")
      failed = true
    }
  }
  val configuration = LocalConfiguration.current
  val compact = configuration.screenHeightDp < COMPACT_SHEET_HEIGHT_DP
  // Without the drag handle a full-height sheet reaches the status bar; a sheet as wide as the
  // screen would run under its icons.
  val belowStatusBar = compact && configuration.screenWidthDp <= BottomSheetDefaults.SheetMaxWidth.value
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    modifier = Modifier.testTag("reader-search-sheet"),
    dragHandle = if (compact) null else ({ BottomSheetDefaults.DragHandle() }),
  ) {
    // The sheet is its own window: the keyboard controller and focus manager are read inside it.
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    val run: () -> Unit = {
      submitted = query.trim()
      focusManager.clearFocus()
      keyboard?.hide()
    }
    val topInset = if (belowStatusBar) Modifier.windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)) else Modifier
    Column(
      Modifier
        .fillMaxWidth()
        .then(topInset)
        .imePadding()
        .padding(top = if (compact) 8.dp else 0.dp, bottom = if (compact) 8.dp else 16.dp),
    ) {
      if (!compact) {
        Text(
          stringResource(R.string.reader_search),
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
      }
      Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
          value = query,
          onValueChange = { query = it },
          label = if (compact) ({ Text(stringResource(R.string.reader_search)) }) else null,
          placeholder = { Text(stringResource(R.string.reader_search_hint)) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) run() }),
          modifier =
            Modifier
              .weight(1f)
              .focusRequester(focus)
              // A hardware keyboard's Enter searches as the on-screen search key does.
              .onPreviewKeyEvent { event ->
                val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                if (enter && event.type == KeyEventType.KeyUp && query.isNotBlank()) run()
                enter
              }.testTag("reader-search-field"),
        )
        if (compact) SearchButton(enabled = query.isNotBlank(), onClick = run)
      }
      // The sheet's content composes after the sheet itself, so the field takes focus from here.
      LaunchedEffect(Unit) { focus.requestFocus() }
      if (!compact) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
          SearchButton(enabled = query.isNotBlank(), onClick = run)
        }
      }
      SearchStatus(progress, failed, submitted)
      val hits = progress?.hits.orEmpty()
      val snippetLines =
        when {
          !compact -> 3
          imeVisible -> 1
          else -> 2
        }
      LazyColumn(Modifier.fillMaxWidth().testTag("reader-search-results")) {
        items(hits, key = { it.page }) { hit ->
          Column(
            Modifier
              .fillMaxWidth()
              .heightIn(min = MIN_TOUCH_TARGET)
              .clickable { onGo(hit.page, submitted) }
              .padding(horizontal = 24.dp, vertical = if (compact) 6.dp else 10.dp)
              .testTag("reader-search-hit-${hit.page}"),
          ) {
            Text(stringResource(R.string.reader_bookmark_page, hit.page + 1), style = MaterialTheme.typography.titleSmall)
            Text(hit.snippet, style = MaterialTheme.typography.bodyMedium, maxLines = snippetLines, overflow = TextOverflow.Ellipsis)
          }
          HorizontalDivider()
        }
      }
    }
  }
}

@Composable
private fun SearchButton(
  enabled: Boolean,
  onClick: () -> Unit,
) {
  TextButton(
    onClick = onClick,
    enabled = enabled,
    modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("reader-search-go"),
  ) { Text(stringResource(R.string.reader_search_go)) }
}

// Below this window height (a phone or tablet held sideways, a small phone) the search sheet uses its
// compact layout; a 1340x800 tablet held sideways is about 600 dp high.
private const val COMPACT_SHEET_HEIGHT_DP = 720

/**
 * What the search is doing: the pages searched so far, the end with or without results, or a failure.
 * Only the end states are a live region; the page count changes after every batch, and a screen
 * reader would otherwise read each change aloud for the whole search.
 */
@Composable
internal fun SearchStatus(
  progress: SearchProgress?,
  failed: Boolean,
  submitted: String,
) {
  val modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }
  when {
    failed -> Text(stringResource(R.string.reader_search_failed), modifier = modifier.testTag("reader-search-failed"))
    progress == null -> Unit
    !progress.done -> {
      LinearProgressIndicator(
        progress = { if (progress.pageCount == 0) 0f else progress.searched.toFloat() / progress.pageCount },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
      )
      Text(
        stringResource(R.string.reader_search_progress, progress.searched, progress.pageCount),
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).testTag("reader-search-progress"),
      )
    }
    progress.hits.isEmpty() ->
      Text(stringResource(R.string.reader_search_none, submitted), modifier = modifier.testTag("reader-search-none"))
    progress.truncated -> {
      val count = progress.hits.size
      Text(pluralStringResource(R.plurals.reader_search_truncated, count, count), modifier = modifier)
    }
    else -> {
      val count = progress.hits.size
      Text(pluralStringResource(R.plurals.reader_search_count, count, count), modifier = modifier.testTag("reader-search-count"))
    }
  }
  if (progress != null && progress.done && progress.skipped > 0) {
    Text(
      pluralStringResource(R.plurals.reader_search_skipped, progress.skipped, progress.skipped),
      modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).testTag("reader-search-skipped"),
    )
  }
}
