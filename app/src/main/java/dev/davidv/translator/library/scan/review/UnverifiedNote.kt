package dev.davidv.translator.library.scan.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R

/**
 * The note shown over a page whose text was read automatically from handwriting and that nobody
 * checked: on the reader's page and in its text pane. [onReview] opens the scan's review on that
 * page; without it (the scan session is gone) the note has no button. The note says it in words,
 * not by colour alone, and its button is at least 48 dp high.
 */
@Composable
fun UnverifiedNote(
  onReview: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    modifier =
      modifier
        .fillMaxWidth()
        .semantics { liveRegion = LiveRegionMode.Polite }
        .testTag("unverified-note"),
  ) {
    Row(
      modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(painterResource(R.drawable.info), contentDescription = null, modifier = Modifier.size(20.dp))
      Text(
        stringResource(R.string.scan_unverified_note),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.weight(1f),
      )
      if (onReview != null) {
        TextButton(onClick = onReview, modifier = Modifier.heightIn(min = 48.dp).testTag("unverified-review")) {
          Text(stringResource(R.string.scan_review_action), style = MaterialTheme.typography.labelLarge)
        }
      }
    }
  }
}
