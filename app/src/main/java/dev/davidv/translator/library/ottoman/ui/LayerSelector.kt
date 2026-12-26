package dev.davidv.translator.library.ottoman.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
 * script, 2 of 3" and whether it is selected. With [vertical] (a narrow pane with large text,
 * where the names would break inside a word) the layers are a list of radio rows instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LayerSelector(
  selected: OtaLayer,
  onSelect: (OtaLayer) -> Unit,
  modifier: Modifier = Modifier,
  vertical: Boolean = false,
) {
  val layers = OtaLayer.entries
  if (vertical) {
    Column(modifier.fillMaxWidth().selectableGroup().testTag("ota-layer-selector")) {
      layers.forEachIndexed { index, layer ->
        val spoken = stringResource(R.string.ota_layer_a11y, otaLayerLabel(layer), index + 1)
        Row(
          Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = layer == selected, onClick = { onSelect(layer) }, role = Role.RadioButton)
            .semantics { contentDescription = spoken }
            .testTag("ota-layer-${layer.name}"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          RadioButton(selected = layer == selected, onClick = null)
          Text(otaLayerLabel(layer), modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
        }
      }
    }
    return
  }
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
