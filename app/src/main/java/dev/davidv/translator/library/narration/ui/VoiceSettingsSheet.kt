package dev.davidv.translator.library.narration.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.ReadMode
import java.text.NumberFormat

/**
 * The narration voice settings: the source a foreign book is read from, the voice with its
 * licence note, a preview, the speed and, for a book, whether the choice is the book's own.
 *
 * A reading that needs a missing voice stays tappable and asks for its download through
 * [onDownloadSourceVoice]; a book read untranslated or of unknown language links to its language
 * choice through [onChooseLanguage]. The content scrolls, so every control stays reachable at
 * large font sizes and in landscape.
 *
 * The speed is a slider with a step button on each side: the speech speed control of the
 * translator screen has buttons smaller than a 48 dp touch target, and a slider alone is hard to
 * set to one exact step.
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
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, modifier = Modifier.testTag("voice-sheet")) {
    VoiceSettingsContent(state, onSelect, onSpeed, onBookOnly, onReadMode, onPreview, onDownloadSourceVoice, onChooseLanguage)
  }
}

@Composable
internal fun VoiceSettingsContent(
  state: VoiceSheetState,
  onSelect: (VoiceOptionUi) -> Unit,
  onSpeed: (Float) -> Unit,
  onBookOnly: (Boolean) -> Unit,
  onReadMode: (ReadMode) -> Unit,
  onPreview: () -> Unit,
  onDownloadSourceVoice: () -> Unit,
  onChooseLanguage: () -> Unit,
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
    if (state.languageUnknown) {
      LinkButton(R.string.narration_language_unknown, "voice-choose-language", onChooseLanguage)
    }
    state.readMode?.let { mode ->
      Column(Modifier.selectableGroup()) {
        ChoiceRow(
          label = stringResource(R.string.narration_source_translation),
          selected = mode == ReadMode.TRANSLATION,
          enabled = state.translationAvailable,
          tag = "read-mode-TRANSLATION",
          onClick = { onReadMode(ReadMode.TRANSLATION) },
        )
        // Without a voice of the book's language the original stays tappable and offers the voice.
        ChoiceRow(
          label = stringResource(R.string.narration_source_original),
          selected = mode == ReadMode.ORIGINAL,
          enabled = true,
          tag = "read-mode-ORIGINAL",
          onClick = { if (state.originalAvailable) onReadMode(ReadMode.ORIGINAL) else onDownloadSourceVoice() },
        )
      }
      if (!state.translationAvailable) {
        LinkButton(R.string.narration_source_translation_off, "voice-translation-off", onChooseLanguage)
      }
    }
    if (state.missingVoice != null) {
      LinkButton(R.string.narration_source_no_voice, "voice-download", onDownloadSourceVoice)
    }
    if (state.voices.isNotEmpty()) {
      HorizontalDivider()
      Column(Modifier.selectableGroup()) {
        state.voices.forEach { option ->
          ChoiceRow(
            label = option.displayName,
            detail = option.gender?.let { stringResource(genderText(it)) },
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
      PreviewButton(state, onPreview)
      SpeedControl(state.speed, enabled = state.selected != null, onSpeed = onSpeed)
      if (state.bookId != null) {
        BookOnlyRow(state.bookOnly, onBookOnly)
      }
    }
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
  textRes: Int,
  tag: String,
  onClick: () -> Unit,
) {
  TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
    Text(stringResource(textRes))
  }
}

@Composable
private fun PreviewButton(
  state: VoiceSheetState,
  onPreview: () -> Unit,
) {
  OutlinedButton(
    onClick = onPreview,
    enabled = state.selected != null,
    modifier = Modifier.heightIn(min = 48.dp).testTag("voice-preview"),
  ) {
    if (state.previewing) {
      CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
      Spacer(Modifier.width(8.dp))
    }
    Text(stringResource(R.string.voice_preview))
  }
}

@Composable
private fun SpeedControl(
  speed: Float,
  enabled: Boolean,
  onSpeed: (Float) -> Unit,
) {
  val format = remember { NumberFormat.getNumberInstance().apply { minimumFractionDigits = 1 } }
  Text(stringResource(R.string.voice_speed, format.format(speed)), style = MaterialTheme.typography.bodyLarge)
  val slower = stringResource(R.string.voice_speed_slower)
  val faster = stringResource(R.string.voice_speed_faster)
  Row(verticalAlignment = Alignment.CenterVertically) {
    IconButton(
      onClick = { onSpeed(speed - SPEED_STEP) },
      enabled = enabled && speed > MIN_SPEED,
      modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = slower },
    ) {
      Text(MINUS_SIGN, style = MaterialTheme.typography.titleLarge)
    }
    Slider(
      value = speed,
      onValueChange = onSpeed,
      enabled = enabled,
      valueRange = MIN_SPEED..MAX_SPEED,
      steps = SPEED_STEPS,
      modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("voice-speed"),
    )
    IconButton(
      onClick = { onSpeed(speed + SPEED_STEP) },
      enabled = enabled && speed < MAX_SPEED,
      modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = faster },
    ) {
      Text(PLUS_SIGN, style = MaterialTheme.typography.titleLarge)
    }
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

// 0.5 to 2.0 in steps of 0.1 has 14 values between the ends.
private const val SPEED_STEPS = 14
private const val MINUS_SIGN = "−"
private const val PLUS_SIGN = "+"
