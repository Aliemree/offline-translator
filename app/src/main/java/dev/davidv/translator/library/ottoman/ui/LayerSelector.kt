package dev.davidv.translator.library.ottoman.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.ottoman.OtaLayer

/** The label of [layer] as the selector shows it. */
@Composable
fun otaLayerLabel(layer: OtaLayer): String =
  stringResource(
    when (layer) {
      OtaLayer.ORIG -> R.string.ota_layer_original
      OtaLayer.LATN -> R.string.ota_layer_latin
      OtaLayer.MODERN -> R.string.ota_layer_modern
    },
  )

/**
 * The three layers of an Ottoman book as one segmented control: original, Latin letters,
 * present-day Turkish. Each button is at least 48 dp high; a screen reader hears "Layer: Latin
 * script, 2 of 3" and whether it is selected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LayerSelector(
  selected: OtaLayer,
  onSelect: (OtaLayer) -> Unit,
  modifier: Modifier = Modifier,
) {
  val layers = OtaLayer.entries
  SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth().testTag("ota-layer-selector")) {
    layers.forEachIndexed { index, layer ->
      val label = otaLayerLabel(layer)
      val spoken = stringResource(R.string.ota_layer_a11y, label, index + 1)
      SegmentedButton(
        selected = layer == selected,
        onClick = { onSelect(layer) },
        shape = SegmentedButtonDefaults.itemShape(index, layers.size),
        icon = {},
        modifier =
          Modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = spoken }
            .testTag("ota-layer-${layer.name}"),
      ) {
        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}
