package dev.davidv.translator.library.narration.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.FittingAlertDialog

/**
 * Asks before a voice pack download: the language and the download size, the pack's licence note
 * when it has one, and that the download needs the internet. Nothing is downloaded on dismiss.
 */
@Composable
fun MissingVoiceDialog(
  languageName: String,
  sizeBytes: Long,
  licenseRes: Int?,
  onDownload: () -> Unit,
  onDismiss: () -> Unit,
) {
  val size = Formatter.formatShortFileSize(LocalContext.current, sizeBytes)
  FittingAlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("missing-voice-dialog"),
    title = stringResource(R.string.missing_voice_title),
    text = {
      Text(stringResource(R.string.missing_voice_body, languageName, size), modifier = Modifier.testTag("missing-voice-body"))
      licenseRes?.let { Text(stringResource(it)) }
      Text(stringResource(R.string.pane_pack_confirm_network))
    },
    buttons = {
      TextButton(onClick = onDismiss, modifier = Modifier.testTag("missing-voice-dismiss").sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
        Text(stringResource(R.string.common_cancel))
      }
      TextButton(onClick = onDownload, modifier = Modifier.testTag("missing-voice-download").sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
        Text(stringResource(R.string.missing_voice_download))
      }
    },
  )
}
