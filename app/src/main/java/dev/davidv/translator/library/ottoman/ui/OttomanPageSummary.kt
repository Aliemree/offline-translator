package dev.davidv.translator.library.ottoman.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.davidv.translator.R

/**
 * One line under the pane header of a page read by the Ottoman recognizer: how many words wait for
 * a check, and, once the Latin layer guesses readings, how many readings are guesses ([guesses];
 * that part is left out while it is 0). A page with no marked word says only that it was read
 * automatically and may contain errors.
 */
@Composable
fun OttomanPageSummary(
  checks: Int,
  guesses: Int,
  modifier: Modifier = Modifier,
) {
  val parts =
    buildList {
      add(if (checks > 0) pluralStringResource(R.plurals.ota_summary_checks, checks, checks) else stringResource(R.string.ota_auto_note))
      if (guesses > 0) add(pluralStringResource(R.plurals.ota_summary_guesses, guesses, guesses))
    }
  Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}
