package dev.davidv.translator.library.narration.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.quantizePlaybackSpeed
import dev.davidv.translator.ui.components.sheetTopInsets
import java.text.NumberFormat

/**
 * The narration voice settings: the source a foreign book is read from, the voice with its
 * licence note, a preview, the speed and, for a book, whether the choice is the book's own.
 *
 * A missing voice is offered next to the control that needs it: the original-language voice under
 * "Read original" ([onDownloadSourceVoice]) and the voice of the language being read above the
 * voice list ([onDownloadVoice]). A download in progress shows its percentage; a failed one offers
 * a retry through the same callback; a language without any pack says so and offers nothing. A
 * book read untranslated or of unknown language links to its language choice through
 * [onChooseLanguage]. The content scrolls, so every control stays reachable at large font sizes
 * and in landscape.
 *
 * Extra voices of the spoken language are listed last: an installed one with its removal (after a
 * confirmation), a published one with its download and size, an unpublished one as waiting for
 * publication. Installing one adds it to the voice list without choosing it.
 *
 * The speed is a slider with a step button on each side: the speech speed control of the
 * translator screen has buttons smaller than a 48 dp touch target, and a slider alone is hard to
 * set to one exact step. The slider shows its value while dragged and reports it through
 * [onSpeed] only when released.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSettingsSheet(
  state: VoiceSheetState,
  onSelect: (VoiceOptionUi) -> Unit,
  onSpeed: (Float) -> Unit,
  onBookOnly: (Boolean) -> Unit,
  onReadMode: (ReadMode) -> Unit,
  onPreview: () -> Unit,
  onDownloadSourceVoice: () -> Unit,
  onDismiss: () -> Unit,
  onChooseLanguage: () -> Unit = {},
  onDownloadVoice: () -> Unit = {},
  onStopPreview: () -> Unit = {},
  onDownloadExtra: (ExtraVoiceOffer) -> Unit = {},
  onRemoveExtra: (ExtraVoiceOffer) -> Unit = {},
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  // The sheet is its own edge-to-edge window and would otherwise grow under the status bar in a
  // short landscape window; the padding keeps it below the status bar and any top cutout, and the
  // content's own insets keep the last control above the navigation bar. Before Android 15 the
  // sheet's window can report no status bar inset although the bar covers it; see sheetTopInsets.
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    modifier = Modifier.windowInsetsPadding(sheetTopInsets()).testTag("voice-sheet"),
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 24.dp)
          .padding(bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(stringResource(R.string.voice_settings_title), style = MaterialTheme.typography.headlineSmall)
      if (state.loading) {
        CircularProgressIndicator(modifier = Modifier.padding(16.dp).testTag("voice-loading"))
      } else {
        SourceSection(state, onReadMode, onDownloadSourceVoice, onChooseLanguage)
        state.spokenVoiceDownload?.let { DownloadLine(it, "voice-download", onDownloadVoice) }
        if (state.voices.isNotEmpty()) {
          VoiceSection(state, onSelect, onSpeed, onBookOnly, onPreview, onStopPreview)
        }
        if (state.extraVoices.isNotEmpty()) {
          ExtraVoicesSection(state.extraVoices, onDownloadExtra, onRemoveExtra)
        }
      }
    }
  }
}

@Composable
private fun SourceSection(
  state: VoiceSheetState,
  onReadMode: (ReadMode) -> Unit,
  onDownloadSourceVoice: () -> Unit,
  onChooseLanguage: () -> Unit,
) {
  if (state.languageUnknown) {
    LinkButton(stringResource(R.string.narration_language_unknown), "voice-choose-language", enabled = true, onChooseLanguage)
  }
  val mode = state.readMode ?: return
  val originalOffer = state.originalVoiceDownload
  Column(Modifier.selectableGroup()) {
    ChoiceRow(
      label = stringResource(if (state.ottoman) R.string.ota_layer_modern else R.string.narration_source_translation),
      selected = mode == ReadMode.TRANSLATION,
      enabled = state.translationAvailable,
      tag = "read-mode-TRANSLATION",
      onClick = { onReadMode(ReadMode.TRANSLATION) },
    )
    // Without a voice of the book's language the original offers that voice, when there is one.
    ChoiceRow(
      label = stringResource(if (state.ottoman) R.string.ota_layer_latin else R.string.narration_source_original),
      selected = mode == ReadMode.ORIGINAL,
      enabled = state.originalAvailable || mode == ReadMode.ORIGINAL || originalOffer?.startable == true,
      tag = "read-mode-ORIGINAL",
      onClick = {
        when {
          state.originalAvailable -> onReadMode(ReadMode.ORIGINAL)
          originalOffer?.startable == true -> onDownloadSourceVoice()
        }
      },
    )
  }
  originalOffer?.let { DownloadLine(it, "voice-download-original", onDownloadSourceVoice) }
  if (!state.translationAvailable) {
    LinkButton(stringResource(R.string.narration_source_translation_off), "voice-translation-off", enabled = true, onChooseLanguage)
  }
}

/** The download state of [offer]: a download link, its progress, a retry, or that no pack exists. */
@Composable
private fun DownloadLine(
  offer: VoiceDownloadOffer,
  tag: String,
  onDownload: () -> Unit,
) {
  val download = offer.download
  when {
    offer.packId == null ->
      Text(
        stringResource(R.string.voice_no_pack, offer.languageName),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("$tag-unavailable"),
      )
    download is VoicePackDownload.Running ->
      Column(Modifier.fillMaxWidth().testTag("$tag-progress"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinkButton(stringResource(R.string.voice_downloading, download.percent), tag, enabled = false, onDownload)
        LinearProgressIndicator(progress = { download.percent / FULL_PERCENT }, modifier = Modifier.fillMaxWidth())
      }
    download is VoicePackDownload.Failed ->
      LinkButton(stringResource(R.string.voice_download_failed), "$tag-retry", enabled = true, onDownload)
    else -> LinkButton(stringResource(R.string.narration_source_no_voice), tag, enabled = true, onDownload)
  }
}

@Composable
private fun VoiceSection(
  state: VoiceSheetState,
  onSelect: (VoiceOptionUi) -> Unit,
  onSpeed: (Float) -> Unit,
  onBookOnly: (Boolean) -> Unit,
  onPreview: () -> Unit,
  onStopPreview: () -> Unit,
) {
  HorizontalDivider()
  Column(Modifier.selectableGroup()) {
    state.voices.forEach { option ->
      ChoiceRow(
        label = voiceLabel(option),
        detail = voiceDetail(option),
        selected = option == state.selected,
        enabled = true,
        tag = "voice-option-${option.voiceName}",
        onClick = { onSelect(option) },
      )
    }
  }
  state.selected?.licenseRes?.let { license ->
    Text(
      stringResource(license),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.testTag("voice-license"),
    )
  }
  PreviewControls(state, onPreview, onStopPreview)
  SpeedControl(state.speed, enabled = state.selected != null, onSpeed = onSpeed)
  if (state.bookId != null) {
    BookOnlyRow(state.bookOnly, onBookOnly)
  }
}

@Composable
private fun ExtraVoicesSection(
  offers: List<ExtraVoiceOffer>,
  onDownload: (ExtraVoiceOffer) -> Unit,
  onRemove: (ExtraVoiceOffer) -> Unit,
) {
  val context = LocalContext.current
  var removing by remember { mutableStateOf<ExtraVoiceOffer?>(null) }
  HorizontalDivider()
  Text(stringResource(R.string.voice_extra_title), style = MaterialTheme.typography.titleMedium)
  offers.forEach { offer ->
    val tag = "voice-extra-${offer.packId}"
    val download = offer.download
    when {
      offer.installed ->
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
          Text(
            stringResource(R.string.voice_extra_installed, offer.displayName),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
          )
          LinkButton(stringResource(R.string.voice_extra_remove), "$tag-remove", enabled = true) { removing = offer }
        }
      !offer.released ->
        Text(
          stringResource(R.string.voice_extra_pending, offer.displayName),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.heightIn(min = 48.dp).padding(vertical = 12.dp).testTag("$tag-pending"),
        )
      download is VoicePackDownload.Running ->
        Column(Modifier.fillMaxWidth().testTag("$tag-progress"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          LinkButton(stringResource(R.string.voice_downloading, download.percent), tag, enabled = false) {}
          LinearProgressIndicator(progress = { download.percent / FULL_PERCENT }, modifier = Modifier.fillMaxWidth())
        }
      download is VoicePackDownload.Failed ->
        LinkButton(stringResource(R.string.voice_download_failed), "$tag-retry", enabled = true) { onDownload(offer) }
      else ->
        LinkButton(
          stringResource(R.string.voice_extra_download, offer.displayName, Formatter.formatShortFileSize(context, offer.sizeBytes)),
          "$tag-download",
          enabled = true,
        ) { onDownload(offer) }
    }
  }
  removing?.let { offer ->
    AlertDialog(
      onDismissRequest = { removing = null },
      title = { Text(stringResource(R.string.voice_extra_remove_title, offer.displayName)) },
      text = { Text(stringResource(R.string.voice_extra_remove_body)) },
      confirmButton = {
        TextButton(onClick = {
          removing = null
          onRemove(offer)
        }, modifier = Modifier.testTag("voice-extra-remove-confirm")) { Text(stringResource(R.string.voice_extra_remove)) }
      },
      dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.voice_extra_cancel)) } },
    )
  }
}

@Composable
private fun ChoiceRow(
  label: String,
  selected: Boolean,
  enabled: Boolean,
  tag: String,
  onClick: () -> Unit,
  detail: String? = null,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .heightIn(min = ROW_HEIGHT)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(selected = selected, onClick = null, enabled = enabled)
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
      val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
      Text(label, style = MaterialTheme.typography.bodyLarge, color = color)
      if (detail != null) {
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
private fun LinkButton(
  text: String,
  tag: String,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
    Text(text)
  }
}

/** Listen, or while a preview runs, Stop with a spinner until its audio starts; and why a preview was not heard. */
@Composable
private fun PreviewControls(
  state: VoiceSheetState,
  onPreview: () -> Unit,
  onStopPreview: () -> Unit,
) {
  if (state.previewing) {
    OutlinedButton(onClick = onStopPreview, modifier = Modifier.heightIn(min = 48.dp).testTag("voice-preview-stop")) {
      if (state.previewPreparing) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp).testTag("voice-preview-preparing"), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
      }
      Text(stringResource(R.string.voice_preview_stop))
    }
  } else {
    OutlinedButton(
      onClick = onPreview,
      enabled = state.selected != null,
      modifier = Modifier.heightIn(min = 48.dp).testTag("voice-preview"),
    ) {
      Text(stringResource(R.string.voice_preview))
    }
  }
  state.previewNote?.let { note ->
    val text =
      when (note) {
        PreviewNote.NARRATION_BUSY -> R.string.voice_preview_busy
        PreviewNote.FAILED -> R.string.voice_preview_failed
      }
    Text(
      stringResource(text),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.error,
      modifier = Modifier.testTag("voice-preview-note"),
    )
  }
}

@Composable
private fun SpeedControl(
  speed: Float,
  enabled: Boolean,
  onSpeed: (Float) -> Unit,
) {
  val format = remember { NumberFormat.getNumberInstance().apply { minimumFractionDigits = 1 } }
  // The value under the finger while dragging; the stored speed replaces it once it changes.
  var dragged by remember(speed) { mutableFloatStateOf(speed) }
  val shown = format.format(dragged)
  val label = stringResource(R.string.voice_speed_label)
  val valueText = stringResource(R.string.voice_speed, shown)
  val stateText = stringResource(R.string.voice_speed_state, shown)
  Text(valueText, style = MaterialTheme.typography.bodyLarge)
  Row(verticalAlignment = Alignment.CenterVertically) {
    StepButton(R.drawable.remove_material, stringResource(R.string.voice_speed_slower), enabled && speed > MIN_SPEED) {
      onSpeed(speed - SPEED_STEP)
    }
    // The slider fixes its own height below 48 dp; the box gives its touch row the full height.
    Box(
      modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("voice-speed-row"),
      contentAlignment = Alignment.Center,
    ) {
      Slider(
        value = dragged,
        onValueChange = { dragged = quantizePlaybackSpeed(it) },
        onValueChangeFinished = { onSpeed(dragged) },
        enabled = enabled,
        valueRange = MIN_SPEED..MAX_SPEED,
        steps = SPEED_STEPS,
        modifier =
          Modifier
            .fillMaxWidth()
            .semantics {
              contentDescription = label
              stateDescription = stateText
            }.testTag("voice-speed"),
      )
    }
    StepButton(R.drawable.add_material, stringResource(R.string.voice_speed_faster), enabled && speed < MAX_SPEED) {
      onSpeed(speed + SPEED_STEP)
    }
  }
}

@Composable
private fun StepButton(
  iconRes: Int,
  description: String,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
    Icon(painter = painterResource(iconRes), contentDescription = description)
  }
}

@Composable
private fun BookOnlyRow(
  bookOnly: Boolean,
  onBookOnly: (Boolean) -> Unit,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .heightIn(min = ROW_HEIGHT)
        .toggleable(value = bookOnly, role = Role.Switch, onValueChange = onBookOnly)
        .testTag("voice-book-only"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(stringResource(R.string.voice_book_only), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    Switch(checked = bookOnly, onCheckedChange = null)
  }
}

/** "Türkçe ses (DFKI)": the language a reader recognizes first, then the catalog speaker name. */
@Composable
private fun voiceLabel(option: VoiceOptionUi): String =
  if (option.languageCode.isBlank()) {
    option.displayName
  } else {
    stringResource(
      R.string.voice_option_label,
      VoiceTraits.languageName(option.languageCode),
      VoiceTraits.speakerName(option.displayName),
    )
  }

/** Gender, when the model card states it, and model quality, joined as "Female voice · Medium quality". */
@Composable
private fun voiceDetail(option: VoiceOptionUi): String? {
  val parts =
    listOfNotNull(
      option.gender?.let { stringResource(genderText(it)) },
      VoiceTraits.quality(option.packId)?.let { stringResource(qualityText(it)) },
    )
  return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun qualityText(quality: VoiceQuality): Int =
  when (quality) {
    VoiceQuality.LOW -> R.string.voice_quality_low
    VoiceQuality.MEDIUM -> R.string.voice_quality_medium
    VoiceQuality.HIGH -> R.string.voice_quality_high
  }

private fun genderText(gender: VoiceGender): Int =
  when (gender) {
    VoiceGender.FEMALE -> R.string.voice_gender_female
    VoiceGender.MALE -> R.string.voice_gender_male
  }

private val ROW_HEIGHT = 56.dp
private const val DISABLED_ALPHA = 0.38f
private const val MIN_SPEED = 0.5f
private const val MAX_SPEED = 2.0f
private const val SPEED_STEP = 0.1f
private const val FULL_PERCENT = 100f

// 0.5 to 2.0 in steps of 0.1 has 14 values between the ends.
private const val SPEED_STEPS = 14
