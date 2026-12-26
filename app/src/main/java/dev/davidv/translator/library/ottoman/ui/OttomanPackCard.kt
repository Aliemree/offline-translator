package dev.davidv.translator.library.ottoman.ui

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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.ui.screens.formatMegabytes

/**
 * What the Latin layer says about the Ottoman lexicon pack when it is not usable. A missing pack
 * that is published is offered for download with its size in the text, before anything is
 * fetched; a running download shows its progress and can be cancelled. A pack not yet published
 * ([released] false) is labelled "waiting for publication" and offers no download, and the card
 * says that the reading uses spelling rules only and is of low quality. A pack in a format this
 * app cannot read asks for an app update; a damaged one offers a fresh download.
 */
@Composable
fun OttomanPackCard(
  state: LexiconState,
  released: Boolean,
  sizeBytes: Long,
  progress: Float?,
  onDownload: () -> Unit,
  onCancel: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (state == LexiconState.INSTALLED) return
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    shape = RoundedCornerShape(12.dp),
    modifier = modifier.fillMaxWidth().testTag("ota-pack-card"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      val messageId = packCardMessage(state, released)
      val message =
        if (messageId == R.string.ota_need_lexicon) {
          stringResource(messageId, formatMegabytes(sizeBytes))
        } else {
          stringResource(messageId)
        }
      Text(
        message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.testTag("ota-pack-card-text").semantics { liveRegion = LiveRegionMode.Polite },
      )
      if (messageId == R.string.ota_pack_corrupt) {
        // A damaged pack is not used: the reading falls back to the spelling rules meanwhile.
        Text(
          stringResource(R.string.ota_lexicon_missing_note),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
      }
      if (!released) {
        Text(
          stringResource(R.string.ota_pack_pending),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.testTag("ota-pack-pending"),
        )
      } else if (state != LexiconState.UNSUPPORTED) {
        if (progress != null) {
          LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-pack-cancel")) {
              Text(stringResource(R.string.common_cancel))
            }
          }
        } else {
          Button(onClick = onDownload, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-pack-download")) {
            Text(stringResource(R.string.ota_lexicon_download))
          }
        }
      }
    }
  }
}

/**
 * The card's message. A damaged pack is named only while a fresh copy can be downloaded; before the
 * pack is published the card says what the reading lacks, as for a missing pack.
 */
internal fun packCardMessage(
  state: LexiconState,
  released: Boolean,
): Int =
  when {
    state == LexiconState.UNSUPPORTED -> R.string.ota_pack_unsupported
    !released -> R.string.ota_lexicon_missing_note
    state == LexiconState.CORRUPT -> R.string.ota_pack_corrupt
    else -> R.string.ota_need_lexicon
  }
