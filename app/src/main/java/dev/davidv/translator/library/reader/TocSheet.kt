package dev.davidv.translator.library.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.sheetTopInsets

/** Indent per outline level, so sections sit under their chapter. */
private val DEPTH_INDENT = 16.dp

/** Rows shown above the current one when the sheet opens, so it does not sit at the very top. */
private const val ROWS_ABOVE_CURRENT = 2

/** Test tag of the contents sheet itself. */
internal const val TOC_SHEET_TAG = "reader-toc-sheet"

/**
 * The reader's table of contents as a bottom sheet. An [TocModel.Outline] lists the book's own
 * entries, indented by level; [TocModel.PageRanges] lists page ranges under a note that says
 * whether the book has no contents or they cannot be read now, with a button that opens the
 * go-to-page dialog for a document of [pageCount] pages. A null [model] is still being read: the
 * sheet opens at once and shows a progress row until it arrives. The row holding [currentPage]
 * is marked (bold, tinted and announced as selected) and scrolled into view when the sheet opens
 * and when a model arrives. Every row is at least 48 dp high. [onGo] receives the 0-based page of
 * the chosen row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TocSheet(
  model: TocModel?,
  pageCount: Int,
  currentPage: Int,
  onGo: (Int) -> Unit,
  onDismiss: () -> Unit,
) {
  var showGoTo by rememberSaveable { mutableStateOf(false) }
  val current = remember(model, currentPage) { model?.let { currentTocIndex(it, currentPage) } }
  // The note above page ranges is the list's first row, so the rows that follow shift by one.
  val leading = if (model is TocModel.PageRanges) 1 else 0
  // A new list state per model: the first visible row is worked out for the rows now shown. It is
  // saved, so the scroll position stays across rotation.
  val listState =
    rememberSaveable(model, saver = LazyListState.Saver) {
      LazyListState(firstVisibleItemIndex = ((current ?: 0) + leading - ROWS_ABOVE_CURRENT).coerceAtLeast(0))
    }
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    // A long list opens the sheet to the window's full height; the padding keeps its handle and
    // title below the status bar.
    modifier = Modifier.windowInsetsPadding(sheetTopInsets()).testTag(TOC_SHEET_TAG),
  ) {
    Column(Modifier.fillMaxWidth()) {
      Text(
        stringResource(R.string.reader_toc),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
      )
      LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().testTag("reader-toc")) {
        when (model) {
          null -> item(key = "loading") { LoadingRow() }
          is TocModel.Outline ->
            itemsIndexed(model.items, key = { index, _ -> index }) { index, item ->
              val title = item.title.takeIf { it.isNotBlank() }
              TocRow(
                index = index,
                title = title ?: stringResource(R.string.toc_page, item.pageIndex + 1),
                page = if (title != null) item.pageIndex + 1 else null,
                depth = item.depth,
                rtl = item.rtl,
                selected = index == current,
                onClick = { onGo(item.pageIndex) },
              )
            }
          is TocModel.PageRanges -> {
            item(key = "note") {
              NoOutlineNote(unavailable = model.outlineUnavailable, onGoToPage = { showGoTo = true })
            }
            itemsIndexed(model.ranges, key = { index, _ -> index }) { index, range ->
              TocRow(
                index = index,
                title = stringResource(R.string.toc_range, range.first + 1, range.last + 1),
                page = null,
                depth = 0,
                rtl = false,
                selected = index == current,
                onClick = { onGo(range.first) },
              )
            }
          }
        }
      }
    }
  }
  if (showGoTo) {
    GoToPageDialog(
      pageCount = pageCount.coerceAtLeast(1),
      onGo = { page ->
        showGoTo = false
        onGo(page - 1)
      },
      onDismiss = { showGoTo = false },
    )
  }
}

@Composable
private fun LoadingRow() {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 8.dp).testTag("toc-loading"),
  ) {
    CircularProgressIndicator(modifier = Modifier.size(24.dp))
    Text(stringResource(R.string.toc_loading), style = MaterialTheme.typography.bodyMedium)
  }
}

@Composable
private fun NoOutlineNote(
  unavailable: Boolean,
  onGoToPage: () -> Unit,
) {
  Column(
    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      stringResource(if (unavailable) R.string.toc_unavailable else R.string.toc_no_outline),
      style = MaterialTheme.typography.bodyMedium,
    )
    OutlinedButton(onClick = onGoToPage, modifier = Modifier.heightIn(min = 48.dp).testTag("toc-go-to-page")) {
      Text(stringResource(R.string.reader_go_to_page))
    }
  }
}

/**
 * One contents row. A right-to-left [title] lays out the whole row from the right: the title and
 * its indent start at the right edge and the page number stands at the left. The 1-based [page],
 * when given, is read out as "Page N".
 */
@Composable
private fun TocRow(
  index: Int,
  title: String,
  page: Int?,
  depth: Int,
  rtl: Boolean,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val pageLabel = page?.let { stringResource(R.string.toc_page, it) }
  val base = if (depth == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
  val style = base.copy(textDirection = if (rtl) TextDirection.Rtl else TextDirection.Content)
  val direction = if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current
  CompositionLocalProvider(LocalLayoutDirection provides direction) {
    TocRowContent(index, title, page, pageLabel, depth, style, selected, onClick)
  }
}

@Composable
private fun TocRowContent(
  index: Int,
  title: String,
  page: Int?,
  pageLabel: String?,
  depth: Int,
  style: TextStyle,
  selected: Boolean,
  onClick: () -> Unit,
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier =
      Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .selectable(selected = selected, onClick = onClick)
        .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
        .padding(start = 24.dp + DEPTH_INDENT * depth, end = 24.dp, top = 8.dp, bottom = 8.dp)
        .testTag("toc-item-$index"),
  ) {
    Text(
      title,
      style = style,
      fontWeight = if (selected) FontWeight.Bold else null,
      color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f).testTag("toc-item-title"),
    )
    if (page != null && pageLabel != null) {
      Text(
        page.toString(),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp).semantics { contentDescription = pageLabel },
      )
    }
  }
}
