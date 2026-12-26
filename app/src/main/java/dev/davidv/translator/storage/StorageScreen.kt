package dev.davidv.translator.storage

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.davidv.translator.R
import dev.davidv.translator.errors.openStorageSettings
import dev.davidv.translator.ui.components.AppCard
import dev.davidv.translator.ui.components.FittingAlertDialog
import dev.davidv.translator.ui.theme.LocalAppSurfaces

/** Navigation route of the Storage screen. */
const val STORAGE_ROUTE = "storage"

const val STORAGE_SCREEN_TAG = "storage-screen"
const val STORAGE_CLEAR_ALL_TAG = "storage-clear-all"
const val STORAGE_CONFIRM_TAG = "storage-confirm"
const val STORAGE_MANAGE_PACKS_TAG = "storage-manage-packs"
const val STORAGE_RETRY_TAG = "storage-retry"

/** Content never grows wider than this, so lines stay readable on a tablet held sideways. */
private val MAX_CONTENT_WIDTH = 720.dp

/**
 * Settings > Storage: what the library's books, their cached text and translations, the language
 * packs and unfinished scans take, and the free space. Translation caches can be cleared per book
 * or all at once, each after a question; packs are removed in the language manager
 * ([onManagePacks]). Reading positions, bookmarks and scans are never touched here.
 */
@Composable
fun StorageScreen(
  viewModel: StorageViewModel,
  onBack: () -> Unit,
  onManagePacks: () -> Unit,
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  StorageContent(
    state = state,
    onBack = onBack,
    onManagePacks = onManagePacks,
    onRequestClear = viewModel::requestClear,
    onConfirmClear = viewModel::confirmClear,
    onDismissClear = viewModel::dismissClear,
    onRetry = viewModel::refresh,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageContent(
  state: StorageUiState,
  onBack: () -> Unit,
  onManagePacks: () -> Unit,
  onRequestClear: (ClearTarget) -> Unit,
  onConfirmClear: () -> Unit,
  onDismissClear: () -> Unit,
  onRetry: () -> Unit = {},
) {
  Scaffold(
    containerColor = LocalAppSurfaces.current.screen,
    modifier = Modifier.testTag(STORAGE_SCREEN_TAG),
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.storage_title), maxLines = 2) },
        navigationIcon = {
          IconButton(onClick = onBack) {
            Icon(painter = painterResource(id = R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
          }
        },
      )
    },
  ) { padding ->
    Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
      val snapshot = state.snapshot
      if (snapshot == null && state.loadFailed) {
        Column(
          modifier = Modifier.padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text(
            stringResource(R.string.storage_load_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
          )
          Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp).testTag(STORAGE_RETRY_TAG)) {
            Text(stringResource(R.string.error_action_retry))
          }
        }
      } else if (snapshot == null) {
        Column(
          modifier = Modifier.padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          CircularProgressIndicator()
          Text(stringResource(R.string.storage_loading), style = MaterialTheme.typography.bodyLarge)
        }
      } else {
        StorageList(snapshot, state, onManagePacks, onRequestClear)
      }
    }
  }

  when (val target = state.confirming) {
    null -> Unit
    else -> ConfirmClearDialog(target, onConfirmClear, onDismissClear)
  }
}

@Composable
private fun StorageList(
  snapshot: StorageSnapshot,
  state: StorageUiState,
  onManagePacks: () -> Unit,
  onRequestClear: (ClearTarget) -> Unit,
) {
  val context = LocalContext.current
  val size = { bytes: Long -> Formatter.formatShortFileSize(context, bytes) }
  LazyColumn(
    modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item(key = "device") {
      AppCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = stringResource(R.string.storage_free, size(snapshot.freeBytes)),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
          )
          Text(stringResource(R.string.storage_packs, size(snapshot.packBytes)), style = MaterialTheme.typography.bodyLarge)
          Text(
            pluralStringResource(R.plurals.storage_drafts, snapshot.draftCount, snapshot.draftCount, size(snapshot.draftBytes)),
            style = MaterialTheme.typography.bodyLarge,
          )
          Text(stringResource(R.string.storage_database, size(snapshot.databaseBytes)), style = MaterialTheme.typography.bodyLarge)
          OutlinedButton(
            onClick = onManagePacks,
            modifier = Modifier.heightIn(min = 48.dp).testTag(STORAGE_MANAGE_PACKS_TAG),
          ) { Text(stringResource(R.string.storage_manage_packs)) }
          TextButton(onClick = { openStorageSettings(context) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.storage_system_settings))
          }
        }
      }
    }
    item(key = "books-heading") {
      Text(
        text = stringResource(R.string.storage_books),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
      )
    }
    if (snapshot.books.isEmpty()) {
      item(key = "no-books") { Text(stringResource(R.string.storage_no_books), style = MaterialTheme.typography.bodyLarge) }
    }
    items(snapshot.books, key = { it.bookId }) { book ->
      Column(
        modifier = Modifier.fillMaxWidth().testTag("storage-book:${book.bookId}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 3)
        Text(
          stringResource(R.string.storage_book_sizes, size(book.fileBytes), size(book.textBytes), size(book.translationBytes)),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
          onClick = { onRequestClear(ClearTarget.Book(book.bookId, book.title)) },
          enabled = book.translationBytes > 0 && !state.clearing,
          modifier = Modifier.heightIn(min = 48.dp).testTag("storage-clear-book:${book.bookId}"),
        ) { Text(stringResource(R.string.storage_clear_book_translations)) }
        HorizontalDivider()
      }
    }
    item(key = "clear-all") {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.failed) {
          Text(
            stringResource(R.string.storage_clear_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
          )
        }
        Button(
          onClick = { onRequestClear(ClearTarget.All) },
          enabled = snapshot.books.any { it.translationBytes > 0 } && !state.clearing,
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(STORAGE_CLEAR_ALL_TAG),
        ) { Text(stringResource(R.string.storage_clear_all_translations)) }
      }
    }
  }
}

@Composable
private fun ConfirmClearDialog(
  target: ClearTarget,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  val title =
    when (target) {
      is ClearTarget.Book -> stringResource(R.string.storage_confirm_book_title)
      ClearTarget.All -> stringResource(R.string.storage_confirm_all_title)
    }
  FittingAlertDialog(
    onDismissRequest = onDismiss,
    title = title,
    modifier = Modifier.testTag(STORAGE_CONFIRM_TAG),
    text = {
      Text(
        when (target) {
          is ClearTarget.Book -> stringResource(R.string.storage_confirm_book_text, target.title)
          ClearTarget.All -> stringResource(R.string.storage_confirm_all_text)
        },
      )
    },
    buttons = {
      TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_cancel)) }
      TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp).testTag("storage-confirm-delete")) {
        Text(stringResource(R.string.storage_confirm_delete))
      }
    },
  )
}
