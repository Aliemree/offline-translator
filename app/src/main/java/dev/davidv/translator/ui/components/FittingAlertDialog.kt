package dev.davidv.translator.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * An alert dialog whose title, text and buttons scroll together. A Material alert dialog keeps
 * its title and buttons fixed and gives the text what height is left, so on a phone held sideways
 * at a large font the text shrinks to nothing and buttons fall off the dialog. Here every part
 * keeps its full height and the reader scrolls to it.
 *
 * [buttons] are laid out in a row that wraps, aligned to the end like Material's buttons;
 * [stackedButtons] lays them out one under the other at full width instead.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FittingAlertDialog(
  onDismissRequest: () -> Unit,
  title: String,
  modifier: Modifier = Modifier,
  stackedButtons: Boolean = false,
  text: @Composable ColumnScope.() -> Unit,
  buttons: @Composable () -> Unit,
) {
  BasicAlertDialog(onDismissRequest = onDismissRequest, modifier = modifier) {
    Surface(
      shape = AlertDialogDefaults.shape,
      color = AlertDialogDefaults.containerColor,
      tonalElevation = AlertDialogDefaults.TonalElevation,
    ) {
      Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text(
          title,
          style = MaterialTheme.typography.headlineSmall,
          color = AlertDialogDefaults.titleContentColor,
          modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(16.dp))
        CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.textContentColor) {
          ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { text() }
          }
        }
        Spacer(Modifier.height(24.dp))
        if (stackedButtons) {
          Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
        } else {
          FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            buttons()
          }
        }
      }
    }
  }
}
