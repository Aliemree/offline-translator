package dev.davidv.translator.library.narration.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R

/**
 * Asks what leaving the reader does to the narration being heard: go on in the background
 * ([onContinue]), pause and leave ([onStop]) or stay in the book ([onStay], also on dismiss). The
 * "do not ask again" box is passed with the first two answers; staying never stores anything.
 * The content scrolls, so it fits a phone held sideways at a large font.
 */
@Composable
fun NarrationExitDialog(
  onContinue: (remember: Boolean) -> Unit,
  onStop: (remember: Boolean) -> Unit,
  onStay: () -> Unit,
) {
  var remember by rememberSaveable { mutableStateOf(false) }
  AlertDialog(
    onDismissRequest = onStay,
    modifier = Modifier.testTag("narration-exit-dialog"),
    title = { Text(stringResource(R.string.narration_exit_title)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.narration_exit_body))
        Row(
          modifier =
            Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .toggleable(value = remember, role = Role.Checkbox, onValueChange = { remember = it })
              .testTag("narration-exit-remember"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Checkbox(checked = remember, onCheckedChange = null)
          Spacer(Modifier.width(12.dp))
          Text(stringResource(R.string.narration_exit_remember))
        }
      }
    },
    confirmButton = {
      Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(
          onClick = { onContinue(remember) },
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("narration-exit-continue"),
        ) { Text(stringResource(R.string.narration_exit_continue)) }
        OutlinedButton(
          onClick = { onStop(remember) },
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("narration-exit-stop"),
        ) { Text(stringResource(R.string.narration_exit_stop)) }
        TextButton(
          onClick = onStay,
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("narration-exit-stay"),
        ) { Text(stringResource(R.string.narration_exit_stay)) }
      }
    },
  )
}
