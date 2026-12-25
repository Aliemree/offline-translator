package dev.davidv.translator.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R

/**
 * Asks before "Get help" copies the app's logs. The issue page is public, so the dialog says
 * that pasted logs can be read by anyone; the reader can copy them and open the page
 * ([onCopyAndOpen]), open the page without them ([onOpenOnly]) or stay ([onDismiss]).
 */
@Composable
fun GetHelpDialog(
  onCopyAndOpen: () -> Unit,
  onOpenOnly: () -> Unit,
  onDismiss: () -> Unit,
) {
  FittingAlertDialog(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.settings_help_title),
    modifier = Modifier.testTag("get-help-dialog"),
    stackedButtons = true,
    text = { Text(stringResource(R.string.settings_help_logs_public)) },
    buttons = {
      Button(
        onClick = onCopyAndOpen,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("get-help-copy"),
      ) { Text(stringResource(R.string.settings_help_copy_and_open)) }
      OutlinedButton(
        onClick = onOpenOnly,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("get-help-open-only"),
      ) { Text(stringResource(R.string.settings_help_open_only)) }
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("get-help-cancel"),
      ) { Text(stringResource(R.string.settings_help_cancel)) }
    },
  )
}
