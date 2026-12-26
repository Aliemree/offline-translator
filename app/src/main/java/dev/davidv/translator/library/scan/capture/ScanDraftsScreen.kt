package dev.davidv.translator.library.scan.capture

import android.graphics.Bitmap
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.scan.session.scanKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One unfinished scan as the list shows it. */
private class DraftSummary(
  val pageCount: Int,
  val firstPage: File?,
)

/**
 * "Unfinished scans": the drafts, most recently changed first, each with its first page, page
 * count and last change, and a way to start a new scan of either kind. A draft is kept until the
 * user exports it or deletes it here, after a confirmation. A delete or a draft that cannot be
 * read because storage is full or broken is reported in a message; the screen stays usable.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanDraftsScreen(
  onResume: (String) -> Unit,
  onNew: (ScanKind) -> Unit,
  onBack: (() -> Unit)? = null,
  repo: ScanRepository = (LocalContext.current.applicationContext as TranslatorApplication).scanRepository,
) {
  val drafts by remember(repo) { repo.observeDrafts() }.collectAsState(initial = emptyList())
  val open = drafts.filter { it.state == ScanState.DRAFT.name }
  val interrupted by repo.interruptedExports.collectAsState()
  val scope = rememberCoroutineScope()
  val snackbar = remember { SnackbarHostState() }
  var failure by remember { mutableStateOf<CaptureMessage?>(null) }
  val failureText =
    failure?.let {
      stringResource(
        if (it == CaptureMessage.NO_SPACE) R.string.scan_no_space else R.string.scan_write_failed,
      )
    }
  LaunchedEffect(failure) {
    val text = failureText ?: return@LaunchedEffect
    snackbar.showSnackbar(text, withDismissAction = true)
    failure = null
  }
  // The id survives a rotation; the dialog closes by itself once the draft is gone.
  var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
  open.firstOrNull { it.id == deletingId }?.let { draft ->
    AlertDialog(
      onDismissRequest = { deletingId = null },
      text = { Text(stringResource(R.string.scan_draft_delete_confirm, draft.title)) },
      confirmButton = {
        TextButton(
          onClick = {
            deletingId = null
            scope.launch { storageAction { repo.deleteDraft(draft.id) }?.let { failure = it } }
          },
          modifier = Modifier.heightIn(min = 48.dp).testTag("scan-draft-delete-confirm"),
        ) { Text(stringResource(R.string.scan_delete_confirm)) }
      },
      dismissButton = {
        TextButton(onClick = { deletingId = null }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }
  Scaffold(
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      TopAppBar(
        title = {
          Text(
            stringResource(R.string.scan_title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
          )
        },
        navigationIcon = {
          if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp).testTag("scan-drafts-back")) {
              Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
            }
          }
        },
      )
    },
  ) { padding ->
    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
      LazyColumn(
        modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item {
          Text(
            stringResource(R.string.scan_new_scan),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
          )
        }
        item {
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
              onClick = { onNew(ScanKind.DOCUMENT) },
              modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("scan-new-document"),
            ) {
              Icon(painterResource(R.drawable.photo_camera), contentDescription = null, modifier = Modifier.size(20.dp))
              Text(stringResource(R.string.scan_kind_document), textAlign = TextAlign.Center, modifier = Modifier.padding(start = 8.dp))
            }
            OutlinedButton(
              onClick = { onNew(ScanKind.HANDWRITING) },
              modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("scan-new-handwriting"),
            ) {
              Icon(painterResource(R.drawable.photo_camera), contentDescription = null, modifier = Modifier.size(20.dp))
              Text(stringResource(R.string.scan_kind_handwriting), textAlign = TextAlign.Center, modifier = Modifier.padding(start = 8.dp))
            }
          }
        }
        if (open.isNotEmpty()) {
          item {
            Text(
              stringResource(R.string.scan_drafts),
              style = MaterialTheme.typography.titleMedium,
              modifier = Modifier.padding(top = 12.dp).semantics { heading() },
            )
          }
        }
        items(open, key = { it.id }) { draft ->
          DraftRow(
            draft,
            repo,
            onResume,
            onDelete = { deletingId = draft.id },
            onFailure = { failure = it },
            interrupted = draft.id in interrupted,
          )
        }
      }
    }
  }
}

@Composable
private fun DraftRow(
  draft: ScanSessionEntity,
  repo: ScanRepository,
  onResume: (String) -> Unit,
  onDelete: () -> Unit,
  onFailure: (CaptureMessage) -> Unit,
  interrupted: Boolean = false,
) {
  val currentFailure by rememberUpdatedState(onFailure)
  val summary by produceState<DraftSummary?>(null, draft.id, draft.updatedAt) {
    // A draft whose pages cannot be read keeps its row without a count, so it can still be deleted.
    storageAction {
      val pages = repo.pages(draft.id)
      value = DraftSummary(pages.size, pages.firstOrNull()?.let { repo.files.original(draft, it.originalName) })
    }?.let { currentFailure(it) }
  }
  val context = LocalContext.current
  val changed =
    remember(
      draft.updatedAt,
    ) { DateUtils.formatDateTime(context, draft.updatedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME) }
  val count = summary?.pageCount ?: 0
  val pagesText =
    if (summary != null && count == 0) {
      stringResource(
        R.string.scan_draft_no_pages,
      )
    } else {
      pluralStringResource(R.plurals.scan_draft_page_count, count, count)
    }
  val kind = stringResource(if (draft.scanKind == ScanKind.HANDWRITING) R.string.scan_kind_handwriting else R.string.scan_kind_document)
  val continueLabel = stringResource(R.string.scan_draft_continue)
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    modifier =
      Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClickLabel = continueLabel) { onResume(draft.id) }
        .semantics(mergeDescendants = true) {}
        .testTag("scan-draft-${draft.id}"),
  ) {
    Row(Modifier.padding(12.dp).heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier
          .size(width = 54.dp, height = 72.dp)
          .clip(RoundedCornerShape(6.dp))
          .background(MaterialTheme.colorScheme.surfaceVariant),
      ) {
        val thumbnail by produceState<Bitmap?>(null, summary?.firstPage?.path) {
          val file = summary?.firstPage ?: return@produceState
          value = withContext(Dispatchers.IO) { decodeSampled(file, SMALL_SIDE) }
        }
        thumbnail?.let {
          Image(
            it.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }
      }
      Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(draft.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
          stringResource(R.string.scan_draft_summary, kind, pagesText),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(changed, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Shown until the draft's export screen tells the user the whole message.
        if (interrupted) {
          Text(
            stringResource(R.string.scan_draft_interrupted),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("scan-draft-interrupted-${draft.id}"),
          )
        }
        // Under the texts rather than beside them, so a narrow phone at a large font scale leaves
        // the title its full width.
        Text(
          continueLabel,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
        )
      }
      IconButton(onClick = onDelete, modifier = Modifier.padding(start = 4.dp).size(48.dp).testTag("scan-draft-delete-${draft.id}")) {
        Icon(
          painterResource(R.drawable.delete),
          contentDescription = stringResource(R.string.scan_draft_delete),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

private const val SMALL_SIDE = 160
