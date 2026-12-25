package dev.davidv.translator.library.ottoman.ui

import android.util.Log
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.davidv.translator.PackDigests
import dev.davidv.translator.PackDownloader
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.ui.screens.formatMegabytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Ottoman dictionary row of the language manager's "OkumaHane packs": what the pack does, its
 * size before anything is fetched, and one action at a time — Download (asks first, only once the
 * pack is published), Cancel while it runs, Delete (asks first) when it is on the device. A pack
 * not yet published says "waiting for publication" and offers no download. A damaged or
 * unsupported pack is named; Delete is offered for it.
 */
@Composable
fun OttomanLexiconSection(
  state: LexiconState,
  released: Boolean,
  sizeBytes: Long,
  progress: Float?,
  error: String?,
  onDownload: () -> Unit,
  onCancel: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val size = formatMegabytes(sizeBytes)
  var confirmDownload by rememberSaveable { mutableStateOf(false) }
  var confirmDelete by rememberSaveable { mutableStateOf(false) }
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shape = RoundedCornerShape(12.dp),
    modifier = modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("ota-lexicon-section"),
  ) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(stringResource(R.string.ota_lexicon_title), style = MaterialTheme.typography.titleMedium)
      Text(
        stringResource(R.string.ota_lexicon_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      val line =
        when (state) {
          LexiconState.INSTALLED -> stringResource(R.string.ota_lexicon_installed)
          LexiconState.UNSUPPORTED -> stringResource(R.string.ota_pack_unsupported)
          LexiconState.CORRUPT -> stringResource(R.string.ota_pack_corrupt)
          LexiconState.MISSING -> stringResource(R.string.ota_lexicon_size, size)
        }
      Text(
        line,
        style = MaterialTheme.typography.bodyMedium,
        color = if (state == LexiconState.CORRUPT || state == LexiconState.UNSUPPORTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.testTag("ota-lexicon-state"),
      )
      if (!released && state == LexiconState.MISSING) {
        Text(
          stringResource(R.string.ota_pack_pending),
          style = MaterialTheme.typography.labelLarge,
          modifier = Modifier.testTag("ota-lexicon-pending"),
        )
        Text(
          stringResource(R.string.ota_lexicon_pending_body),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
      if (error != null) {
        Text(
          error,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.error,
          modifier = Modifier.testTag("ota-lexicon-error"),
        )
      }
      Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        when {
          progress != null ->
            OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-lexicon-cancel")) {
              Text(stringResource(R.string.common_cancel))
            }
          state != LexiconState.MISSING -> {
            OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-lexicon-delete")) {
              Text(stringResource(R.string.ota_lexicon_delete))
            }
            if (state == LexiconState.CORRUPT && released) {
              Button(onClick = { confirmDownload = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-lexicon-download")) {
                Text(stringResource(R.string.ota_lexicon_download))
              }
            }
          }
          released ->
            Button(onClick = { confirmDownload = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-lexicon-download")) {
              Text(stringResource(R.string.ota_lexicon_download))
            }
        }
      }
    }
  }
  if (confirmDownload) {
    AlertDialog(
      onDismissRequest = { confirmDownload = false },
      title = { Text(stringResource(R.string.ota_lexicon_title)) },
      text = { Text(stringResource(R.string.home_download_confirm_body, size)) },
      confirmButton = {
        TextButton(onClick = {
          confirmDownload = false
          onDownload()
        }, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-lexicon-download-confirm")) {
          Text(stringResource(R.string.home_download_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = {
          confirmDownload = false
        }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_cancel)) }
      },
    )
  }
  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      title = { Text(stringResource(R.string.ota_lexicon_delete_title)) },
      text = { Text(stringResource(R.string.ota_lexicon_delete_message)) },
      confirmButton = {
        TextButton(onClick = {
          confirmDelete = false
          onDelete()
        }, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-lexicon-delete-confirm")) {
          Text(stringResource(R.string.ota_lexicon_delete))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { confirmDelete = false },
          modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.common_cancel)) }
      },
    )
  }
}

/**
 * [OttomanLexiconSection] bound to the app: the pack's state read off the main thread, a download
 * through the pack downloader (checked against the app's digest table) and a delete; both tell
 * open readers through [TranslatorApplication.ottomanLexiconChanges].
 */
@Composable
fun OttomanLexiconPackSection(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val app = context.applicationContext as TranslatorApplication
  val scope = rememberCoroutineScope()
  var state by remember { mutableStateOf<LexiconState?>(null) }
  var progress by remember { mutableStateOf<Float?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var job by remember { mutableStateOf<Job?>(null) }
  var version by remember { mutableStateOf(0) }
  LaunchedEffect(version) { state = withContext(Dispatchers.IO) { OttomanPacks.lexiconState(app.filesDir) } }
  val known = state ?: return
  val downloader = remember { PackDownloader { PackDigests.load(context.assets) } }
  OttomanLexiconSection(
    state = known,
    released = OttomanPacks.lexiconReleased(),
    sizeBytes = OttomanPacks.LEX_SIZE_BYTES,
    progress = progress,
    error = error,
    onDownload = {
      error = null
      progress = 0f
      job =
        scope.launch {
          var done = 0L
          try {
            OttomanPacks.downloadLexicon(downloader::downloadFile, app.filesDir, { delta ->
              done += delta
              progress = (done.toFloat() / OttomanPacks.LEX_SIZE_BYTES).coerceIn(0f, 1f)
            })
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w("OttomanLexicon", "Lexicon download failed", e)
            error = e.message ?: e.javaClass.simpleName
          } finally {
            progress = null
            app.ottomanLexiconChanges.changed()
            version++
          }
        }
    },
    onCancel = { job?.cancel() },
    onDelete = {
      scope.launch {
        withContext(Dispatchers.IO) { OttomanPacks.deleteLexicon(app.filesDir) }
        app.ottomanLexiconChanges.changed()
        version++
      }
    },
    modifier = modifier,
  )
}
