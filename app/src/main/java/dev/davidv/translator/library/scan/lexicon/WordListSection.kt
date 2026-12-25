package dev.davidv.translator.library.scan.lexicon

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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

private val MIN_TOUCH = 48.dp

/**
 * The "OkumaHane packs" part of the language manager with the Turkish handwriting dictionary row:
 * what the list does, its download size before anything is fetched, its licence, and one action at
 * a time — Download, Cancel while it runs, Try again after a failure, Delete once it is installed.
 *
 * A failed secure connection (TLS or certificate) says to check the device date and time, since a
 * retry on the same clock fails the same way; any other failure shows [status]'s own reason.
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
) {
  val context = LocalContext.current
  val size = Formatter.formatShortFileSize(context, sizeBytes)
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
            else -> stringResource(R.string.wordlist_size, size)
          }
        Text(text = stateLine, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("wordlist-state"))
        if (!installed && (status is DownloadStatus.Running || status == DownloadStatus.Queued)) {
          val fraction = (status as? DownloadStatus.Running)?.fraction ?: 0f
          LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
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
          horizontalArrangement = Arrangement.End,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          when {
            installed ->
              OutlinedButton(onClick = onDelete, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-delete")) {
                Text(stringResource(R.string.a11y_delete))
              }
            status is DownloadStatus.Running || status == DownloadStatus.Queued ->
              OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-cancel")) {
                Text(stringResource(R.string.common_cancel))
              }
            status is DownloadStatus.Failed ->
              Button(onClick = onDownload, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-download")) {
                Text(stringResource(R.string.wordlist_retry))
              }
            else ->
              Button(onClick = onDownload, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("wordlist-download")) {
                Text(stringResource(R.string.a11y_download))
              }
          }
        }
      }
    }
  }
}

/**
 * [WordListSection] bound to the app: download progress and failures from [downloadManager], the
 * installed state from [store], read again whenever a download of the list starts or ends.
 */
@Composable
fun TurkishWordListPackSection(
  downloadManager: DownloadManager,
  store: TurkishWordListStore,
  modifier: Modifier = Modifier,
) {
  val downloads by downloadManager.state.collectAsState()
  val status = downloads[DownloadId.WordList]
  var deletions by remember { mutableIntStateOf(0) }
  val installed = remember(status, deletions) { store.installed() }
  WordListSection(
    installed = installed,
    sizeBytes = TurkishWordListPack.SIZE_BYTES,
    status = status,
    onDownload = { downloadManager.enqueue(DownloadRequest.WordList) },
    onCancel = { downloadManager.cancel(DownloadId.WordList) },
    onDelete = {
      // A failure of an earlier attempt says nothing about the list just deleted.
      downloadManager.cancel(DownloadId.WordList)
      store.delete()
      deletions++
    },
    modifier = modifier,
  )
}
