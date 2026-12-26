package dev.davidv.translator.library.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.FittingAlertDialog
import kotlin.math.roundToInt

private val MIN_TOUCH_TARGET = 48.dp

/** [density] with its font scale multiplied by [scale], for text that follows the reader's pane text size. */
fun scaledFont(
  density: Density,
  scale: Float,
): Density = Density(density.density, density.fontScale * scale)

/**
 * Chooses the translation pane's text size: smaller and larger buttons, the size in percent and a
 * sample sentence drawn at that size. Each step applies at once through [onChange].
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
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(
          onClick = { onChange(PaneDisplay.smaller(scale)) },
          enabled = scale > PaneDisplay.TEXT_SCALES.first(),
          modifier = Modifier.sizeIn(minWidth = MIN_TOUCH_TARGET, minHeight = MIN_TOUCH_TARGET).testTag("reader-text-smaller"),
        ) { Text(stringResource(R.string.reader_text_smaller)) }
        Text(
          stringResource(R.string.reader_text_size_value, (scale * 100).roundToInt()),
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("reader-text-size-value"),
        )
        OutlinedButton(
          onClick = { onChange(PaneDisplay.larger(scale)) },
          enabled = scale < PaneDisplay.TEXT_SCALES.last(),
          modifier = Modifier.sizeIn(minWidth = MIN_TOUCH_TARGET, minHeight = MIN_TOUCH_TARGET).testTag("reader-text-larger"),
        ) { Text(stringResource(R.string.reader_text_larger)) }
      }
      val density = LocalDensity.current
      androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides scaledFont(density, scale)) {
        Text(stringResource(R.string.reader_text_size_sample), style = MaterialTheme.typography.bodyLarge)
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
 */
@OptIn(ExperimentalMaterial3Api::class)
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
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    modifier = Modifier.testTag("reader-search-sheet"),
  ) {
    Column(Modifier.fillMaxWidth().imePadding().padding(bottom = 16.dp)) {
      Text(
        stringResource(R.string.reader_search),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
      )
      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(stringResource(R.string.reader_search_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submitted = query.trim() }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus).testTag("reader-search-field"),
      )
      // The sheet's content composes after the sheet itself, so the field takes focus from here.
      LaunchedEffect(Unit) { focus.requestFocus() }
      Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
        TextButton(
          onClick = { submitted = query.trim() },
          enabled = query.isNotBlank(),
          modifier = Modifier.sizeIn(minHeight = MIN_TOUCH_TARGET).testTag("reader-search-go"),
        ) { Text(stringResource(R.string.reader_search_go)) }
      }
      SearchStatus(progress, failed, submitted)
      val hits = progress?.hits.orEmpty()
      LazyColumn(Modifier.fillMaxWidth().testTag("reader-search-results")) {
        items(hits, key = { it.page }) { hit ->
          Column(
            Modifier
              .fillMaxWidth()
              .heightIn(min = MIN_TOUCH_TARGET)
              .clickable { onGo(hit.page, submitted) }
              .padding(horizontal = 24.dp, vertical = 10.dp)
              .testTag("reader-search-hit-${hit.page}"),
          ) {
            Text(stringResource(R.string.reader_bookmark_page, hit.page + 1), style = MaterialTheme.typography.titleSmall)
            Text(hit.snippet, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
          }
          HorizontalDivider()
        }
      }
    }
  }
}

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
