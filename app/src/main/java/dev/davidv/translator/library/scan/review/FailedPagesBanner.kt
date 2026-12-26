package dev.davidv.translator.library.scan.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R

/**
 * The note shown over a book made from a scan when the text of [pages] of its pages could not be
 * recognized: its button reads them again ([onRecognizeAgain]). While [running] the note says the
 * text is being recognized and has no button. The text is a polite live region, so TalkBack tells
 * the change between the two. The button is at least 48 dp high.
 */
@Composable
fun FailedPagesBanner(
  pages: Int,
  running: Boolean,
  onRecognizeAgain: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = MaterialTheme.colorScheme.errorContainer,
    contentColor = MaterialTheme.colorScheme.onErrorContainer,
    modifier =
      modifier
        .fillMaxWidth()
        .testTag("failed-pages-note"),
  ) {
    Row(
      modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp).heightIn(min = 48.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (running) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
      } else {
        Icon(painterResource(R.drawable.info), contentDescription = null, modifier = Modifier.size(20.dp))
      }
      val message =
        if (running) {
          stringResource(R.string.scan_failed_pages_running)
        } else {
          pluralStringResource(R.plurals.scan_failed_pages_note, pages, pages)
        }
      Text(
        message,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
      )
      if (!running) {
        TextButton(onClick = onRecognizeAgain, modifier = Modifier.heightIn(min = 48.dp).testTag("failed-pages-recognize")) {
          Text(stringResource(R.string.scan_recognize_again), style = MaterialTheme.typography.labelLarge)
        }
      }
    }
  }
}
