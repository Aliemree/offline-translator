package dev.davidv.translator.errors

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Shows [error]'s one message and a button for each of its actions; the first action is the
 * filled one. The message is a polite live region, so TalkBack reads it when the view appears.
 * Every button is at least 48 dp high and the buttons wrap to a new line when the width or the
 * font scale leaves no room beside each other.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ErrorView(
  error: UserError,
  formatArgs: List<Any>,
  onAction: (ErrorAction) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.widthIn(max = MAX_WIDTH).padding(24.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Text(
      text = stringResource(error.message, *formatArgs.toTypedArray()),
      style = MaterialTheme.typography.bodyLarge,
      textAlign = TextAlign.Center,
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("error-message"),
    )
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      error.actions.forEachIndexed { index, action ->
        val buttonModifier = Modifier.sizeIn(minHeight = MIN_TOUCH, minWidth = MIN_TOUCH).testTag("error-action-${action.name}")
        if (index == 0) {
          Button(onClick = { onAction(action) }, modifier = buttonModifier) { Text(stringResource(action.label)) }
        } else {
          OutlinedButton(onClick = { onAction(action) }, modifier = buttonModifier) { Text(stringResource(action.label)) }
        }
      }
    }
  }
}

private val MIN_TOUCH = 48.dp
private val MAX_WIDTH = 600.dp

/**
 * Opens the system's storage settings for [ErrorAction.OPEN_STORAGE]; a device without that page
 * gets the general settings page instead. A locked-down device with neither page opens nothing,
 * and the message that offered the action stays the reader's guide. Returns whether a page opened.
 */
fun openStorageSettings(context: Context): Boolean =
  listOf(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, Settings.ACTION_SETTINGS).any { action ->
    try {
      context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    } catch (_: ActivityNotFoundException) {
      false
    }
  }
