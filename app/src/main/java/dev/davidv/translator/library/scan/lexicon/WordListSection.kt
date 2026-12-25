package dev.davidv.translator.library.scan.lexicon

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadManager
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.R
import dev.davidv.translator.ui.screens.formatMegabytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val MIN_TOUCH = 48.dp

/**
 * The "OkumaHane packs" part of the language manager with the Turkish handwriting dictionary row:
 * what the list does, its download size before anything is fetched (in the same rounded megabytes
 * as every other pack), its licence, and one action at a time — Download, Cancel while it runs, Try
 * again after a failure, Delete once it is installed. Download asks first, with the size and the
 * mobile data notice of the other pack downloads; Delete asks first, since getting the list back
 * means downloading it again.
 *
 * A failed secure connection (TLS or certificate) says to check the device date and time, since a
 * retry on the same clock fails the same way; any other failure shows [status]'s own reason.
 *
 * A list file that is there but does not open ([damaged]) is named as damaged and not used. Delete
 * is always offered for it, so the space comes back even when no download can succeed; when
 * [canDownload], Try again sits next to it and asks first like Download, since a fresh download
 * replaces the file. While no download is offered the download size line is not shown.
 */
@Composable
fun WordListSection(
  installed: Boolean,
  sizeBytes: Long,
  status: DownloadStatus?,
  onDownload: () -> Unit,
  onCancel: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
  damaged: Boolean = false,
  canDownload: Boolean = true,
) {
  val running = status is DownloadStatus.Running || status == DownloadStatus.Queued
  val size = formatMegabytes(sizeBytes)
  var confirmDownload by rememberSaveable { mutableStateOf(false) }
  var confirmDelete by rememberSaveable { mutableStateOf(false) }
  Column(modifier = modifier.fillMaxWidth().testTag("wordlist-section")) {
    Text(
      text = stringResource(R.string.okumahane_packs),
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.primary,
      modifier =
        Modifier
          .padding(top = 8.dp, bottom = 6.dp)
          .semantics { heading() },
    )
    Surface(
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      shape = RoundedCornerShape(12.dp),
      modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
    ) {
      Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(text = stringResource(R.string.wordlist_title), style = MaterialTheme.typography.titleMedium)
        Text(
          text = stringResource(R.string.wordlist_body),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val stateLine =
          when {
            installed -> stringResource(R.string.wordlist_installed, size)
            status is DownloadStatus.Running ->
              stringResource(R.string.wordlist_progress, (status.fraction * 100).toInt(), size)
            status == DownloadStatus.Queued -> stringResource(R.string.wordlist_progress, 0, size)
            damaged && !canDownload -> null
            else -> stringResource(R.string.wordlist_size, size)
          }
        if (stateLine != null) {
          Text(text = stateLine, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("wordlist-state"))
        }
        if (!installed && (status is DownloadStatus.Running || status == DownloadStatus.Queued)) {
          val fraction = (status as? DownloadStatus.Running)?.fraction ?: 0f
          LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        }
        if (!installed && damaged && !running) {
          Text(
            text = stringResource(R.string.wordlist_damaged),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("wordlist-damaged"),
          )
        }
        if (!installed && status is DownloadStatus.Failed) {
          Text(
            text = if (status.secureConnection) stringResource(R.string.scan_pack_failed_secure) else status.reason,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("wordlist-error"),
          )
        }
        Text(
          text = stringResource(R.string.wordlist_attribution),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          when {
            installed ->
              OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-delete")) {
                Text(stringResource(R.string.a11y_delete))
              }
            running ->
              OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-cancel")) {
                Text(stringResource(R.string.common_cancel))
              }
            damaged -> {
              OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-delete")) {
                Text(stringResource(R.string.a11y_delete))
              }
              if (canDownload) {
                Button(onClick = { confirmDownload = true }, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-download")) {
                  Text(stringResource(R.string.wordlist_retry))
                }
              }
            }
            status is DownloadStatus.Failed ->
              Button(onClick = onDownload, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-download")) {
                Text(stringResource(R.string.wordlist_retry))
              }
            else ->
              Button(onClick = { confirmDownload = true }, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-download")) {
                Text(stringResource(R.string.a11y_download))
              }
          }
        }
      }
    }
  }
  if (confirmDownload) {
    AlertDialog(
      onDismissRequest = { confirmDownload = false },
      title = { Text(stringResource(R.string.wordlist_download_confirm_title)) },
      text = { Text(stringResource(R.string.home_download_confirm_body, size)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmDownload = false
            onDownload()
          },
          modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-download-confirm"),
        ) { Text(stringResource(R.string.home_download_confirm)) }
      },
      dismissButton = {
        TextButton(onClick = { confirmDownload = false }, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }
  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      title = { Text(stringResource(R.string.wordlist_delete_confirm_title)) },
      text = { Text(stringResource(R.string.wordlist_delete_confirm_body, size)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmDelete = false
            onDelete()
          },
          modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-delete-confirm"),
        ) { Text(stringResource(R.string.a11y_delete)) }
      },
      dismissButton = {
        TextButton(onClick = { confirmDelete = false }, modifier = Modifier.heightIn(min = MIN_TOUCH)) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }
}

/**
 * [WordListSection] bound to the app: download progress and failures from [downloadManager], the
 * list's state from [store]'s [TurkishWordListStore.diskState] (installed only when the file opens
 * as a word list, damaged when it is there but does not), checked again off the main thread
 * whenever a download of the list starts or ends. Until the list's release is published ([released]
 * false) nothing is shown unless a list file is already on the device, so no download that can only
 * fail is offered.
 */
@Composable
fun TurkishWordListPackSection(
  downloadManager: DownloadManager,
  store: TurkishWordListStore,
  modifier: Modifier = Modifier,
  released: Boolean = TurkishWordListPack.RELEASED,
  sizeBytes: Long = TurkishWordListPack.SIZE_BYTES,
) {
  val downloads by downloadManager.state.collectAsState()
  val status = downloads[DownloadId.WordList]
  val disk by store.diskState.collectAsState()
  val scope = rememberCoroutineScope()
  LaunchedEffect(status) { withContext(Dispatchers.IO) { store.refresh() } }
  val known = disk ?: return
  if (!released && known == WordListDisk.ABSENT) return
  WordListSection(
    installed = known == WordListDisk.USABLE,
    damaged = known == WordListDisk.DAMAGED,
    canDownload = released,
    sizeBytes = sizeBytes,
    status = status,
    onDownload = { downloadManager.enqueue(DownloadRequest.WordList) },
    onCancel = { downloadManager.cancel(DownloadId.WordList) },
    onDelete = {
      // A failure of an earlier attempt says nothing about the list just deleted.
      downloadManager.cancel(DownloadId.WordList)
      scope.launch { withContext(Dispatchers.IO) { store.delete() } }
    },
    modifier = modifier,
  )
}
