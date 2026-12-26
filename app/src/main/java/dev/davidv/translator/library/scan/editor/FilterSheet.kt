package dev.davidv.translator.library.scan.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import dev.davidv.translator.R
import dev.davidv.translator.library.scan.session.FilterJson
import uniffi.bindings.FilterParams
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The adjustments of [page], shown as page [pageNumber]: brightness, contrast and sharpness
 * sliders and switches for shadow removal, noise reduction and fine deskew, beside a preview of
 * the page as it is processed now. A slider applies its value when the finger lifts and a switch
 * at once, so the page is processed again once per change, not per drag step, and the preview
 * shows the result while the sheet stays open. "Reset" returns to [FilterJson.DEFAULT]. Reset and
 * OK stay in view below the controls, which scroll on their own at large font sizes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(
  page: EditorPage,
  pageNumber: Int,
  params: FilterParams,
  onChange: (FilterParams) -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  // The sliders follow the finger; the stored value changes only when it lifts. Only this sheet
  // changes the page's adjustments, so the draft starts from [params] once per page and is not
  // reset by stored values arriving later, which would move a slider back under the finger.
  var draft by remember(page.id) { mutableStateOf(params) }
  // Configuration.locales needs API 24; ConfigurationCompat reads the locale on API 23 too.
  val configuration = LocalConfiguration.current
  val locale = ConfigurationCompat.getLocales(configuration)[0] ?: Locale.getDefault()
  val percent = remember(locale) { NumberFormat.getPercentInstance(locale) }
  // Wide screens put the preview beside the controls; narrow ones above them.
  val sideBySide = configuration.screenWidthDp >= 600 && configuration.screenWidthDp > configuration.screenHeightDp
  val previewHeight = (configuration.screenHeightDp * if (sideBySide) 0.62f else 0.28f).dp
  val controls: @Composable (Modifier) -> Unit = { modifier ->
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      LabeledSlider(
        label = stringResource(R.string.scan_brightness),
        value = draft.brightness,
        range = -1f..1f,
        shown = { "${(it * 100).roundToInt()}" },
        onValue = { draft = draft.copy(brightness = it) },
        onDone = { onChange(draft) },
        tag = "editor-filter-brightness",
      )
      LabeledSlider(
        label = stringResource(R.string.scan_contrast),
        value = draft.contrast,
        range = 0.5f..2f,
        shown = { percent.format(it.toDouble()) },
        onValue = { draft = draft.copy(contrast = it) },
        onDone = { onChange(draft) },
        tag = "editor-filter-contrast",
      )
      LabeledSlider(
        label = stringResource(R.string.scan_sharpness),
        value = draft.sharpness,
        range = 0f..2f,
        shown = { percent.format(it.toDouble()) },
        onValue = { draft = draft.copy(sharpness = it) },
        onDone = { onChange(draft) },
        tag = "editor-filter-sharpness",
      )
      LabeledSwitch(stringResource(R.string.scan_shadow_removal), draft.shadowRemoval, "editor-filter-shadow") {
        draft = draft.copy(shadowRemoval = it)
        onChange(draft)
      }
      LabeledSwitch(stringResource(R.string.scan_denoise), draft.denoise, "editor-filter-denoise") {
        draft = draft.copy(denoise = it)
        onChange(draft)
      }
      LabeledSwitch(stringResource(R.string.scan_deskew), draft.deskew, "editor-filter-deskew") {
        draft = draft.copy(deskew = it)
        onChange(draft)
      }
    }
  }
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, modifier = Modifier.testTag("editor-filter-sheet")) {
    Column(
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 24.dp)
        .padding(bottom = 16.dp)
        .navigationBarsPadding(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(stringResource(R.string.scan_adjust_title, pageNumber), style = MaterialTheme.typography.titleLarge)
      if (sideBySide) {
        Row(Modifier.fillMaxWidth().weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
          AdjustPreview(page, Modifier.weight(0.45f).height(previewHeight))
          controls(Modifier.weight(0.55f).height(previewHeight))
        }
      } else {
        AdjustPreview(page, Modifier.fillMaxWidth().height(previewHeight))
        controls(Modifier.fillMaxWidth().weight(1f, fill = false))
      }
      Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        OutlinedButton(
          onClick = {
            draft = FilterJson.DEFAULT
            onChange(FilterJson.DEFAULT)
          },
          enabled = draft != FilterJson.DEFAULT,
          modifier = Modifier.heightIn(min = 48.dp).testTag("editor-filter-reset"),
        ) { Text(stringResource(R.string.scan_filters_reset)) }
        Button(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-filter-done")) {
          Text(stringResource(R.string.common_ok))
        }
      }
    }
  }
}

/**
 * The page as processed with its current adjustments. While a change is processed the previous
 * image stays under a progress mark, so the preview never goes blank between two versions.
 */
@Composable
private fun AdjustPreview(
  page: EditorPage,
  modifier: Modifier,
) {
  val file = page.thumbnail
  val shown by produceState<Bitmap?>(null, file?.path) {
    val target = file ?: return@produceState
    decodePageSmooth(target, PREVIEW_SHORT_SIDE)?.let { value = it }
  }
  val description = stringResource(R.string.scan_adjust_preview)
  Box(
    modifier
      .clip(RoundedCornerShape(12.dp))
      .background(MaterialTheme.colorScheme.surfaceVariant)
      .semantics { contentDescription = description }
      .testTag("editor-filter-preview"),
    contentAlignment = Alignment.Center,
  ) {
    shown?.let {
      Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(4.dp))
    }
    if (page.processing) CircularProgressIndicator(Modifier.size(36.dp))
  }
}

/** Short side, in pixels, of the adjustment preview: sharp enough to judge contrast and sharpness. */
private const val PREVIEW_SHORT_SIDE = 900

@Composable
private fun LabeledSlider(
  label: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  shown: (Float) -> String,
  onValue: (Float) -> Unit,
  onDone: () -> Unit,
  tag: String,
) {
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
      Text(shown(value), style = MaterialTheme.typography.bodyMedium)
    }
    Slider(
      value = value,
      onValueChange = onValue,
      onValueChangeFinished = onDone,
      valueRange = range,
      modifier =
        Modifier
          .fillMaxWidth()
          .heightIn(min = 48.dp)
          .semantics {
            contentDescription = label
            stateDescription = shown(value)
          }.testTag(tag),
    )
  }
}

@Composable
private fun LabeledSwitch(
  label: String,
  checked: Boolean,
  tag: String,
  onChange: (Boolean) -> Unit,
) {
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
      .testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 12.dp))
    Switch(checked = checked, onCheckedChange = null)
  }
}
