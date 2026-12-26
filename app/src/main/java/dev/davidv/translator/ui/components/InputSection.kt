/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator.ui.components

import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import dev.davidv.translator.Language
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.localizedName
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.ui.theme.LayoutDensity

private enum class InputSourcePlacement {
  Hidden,
  Footer,
  HeaderMenu,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InputSection(
  input: String,
  inputTransliteration: String?,
  from: Language,
  onMessage: (TranslatorMessage) -> Unit,
  focusController: StyledTextFieldFocusController,
  showTransliteration: Boolean,
  canInputDict: Boolean,
  inputDictMode: Boolean,
  onToggleInputDict: () -> Unit,
  canSpeakInput: Boolean,
  isInputAudioPlaying: Boolean,
  isInputAudioLoading: Boolean,
  sourceTtsPlaybackSpeed: Float,
  selectedSourceTtsVoiceName: String?,
  availableSourceTtsVoices: List<uniffi.translator_core.InstalledTtsPack>,
  onSourceTtsPlaybackSpeedChange: (Float) -> Unit,
  onSourceTtsVoiceSelected: (String, String) -> Unit,
  onSpeakInput: (String, Language) -> Unit,
  onStopAudio: () -> Unit,
  showSourceRow: Boolean,
  sourceActions: ImageSourceActions,
  onCameraClick: () -> Unit,
  screenTranslateEnabled: Boolean,
  isAutoSource: Boolean,
  detectedSection: (@Composable () -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  // The app-wide text size reaches this style through the theme's font scale.
  val inputTextStyle = MaterialTheme.typography.bodyLarge

  // A long input is shown as the read-only preview unless it is the text the reader last changed
  // by typing in the field or chose to edit. Any other long text (shared, PROCESS_TEXT, the
  // paste button, a paste or clipboard chip in the field, a later replacement) gets the preview,
  // so no editable field lays it out in full on opening or rotation. Only a key of the text is
  // saved, so a long input never enters the saved state.
  var editedKey by rememberSaveable { mutableStateOf<Long?>(null) }
  val inputKey = remember(input) { textKey(input) }
  val showPreview = input.length > LONG_OUTPUT_CHARS && editedKey != inputKey
  val currentInput by rememberUpdatedState(input)

  // Opening the field lays out the whole text once on the main thread. The wait note is drawn
  // first, and the field then takes the input focus so the keyboard opens and a screen reader
  // moves to it.
  var openingEditor by remember { mutableStateOf(false) }
  var focusOnOpen by remember { mutableStateOf(false) }
  LaunchedEffect(openingEditor) {
    if (openingEditor) {
      withFrameNanos {}
      withFrameNanos {}
      editedKey = textKey(currentInput)
      openingEditor = false
      focusOnOpen = true
    }
  }
  LaunchedEffect(focusOnOpen, showPreview) {
    if (focusOnOpen && !showPreview) {
      withFrameNanos {}
      focusController.focus()
      focusController.editText?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
      focusOnOpen = false
    }
  }

  // While the keyboard is open the card is short, so the source actions move into the header
  // menu and the text keeps the room the footer row would take.
  val keyboardOpen = WindowInsets.isImeVisible
  val sourcePlacement =
    when {
      !showSourceRow -> InputSourcePlacement.Hidden
      keyboardOpen -> InputSourcePlacement.HeaderMenu
      AppLayout.density == LayoutDensity.Compact -> InputSourcePlacement.HeaderMenu
      else -> InputSourcePlacement.Footer
    }

  TranslationCard(
    // With automatic detection and no text, the last detected language no longer applies.
    label = if (isAutoSource && input.isBlank()) stringResource(R.string.input_label_auto_detect) else from.localizedName(),
    modifier = modifier,
    tools = {
      if (canSpeakInput) {
        SpeechPlaybackButton(
          isAudioPlaying = isInputAudioPlaying,
          isAudioLoading = isInputAudioLoading,
          speechPlaybackSpeed = sourceTtsPlaybackSpeed,
          selectedVoiceName = selectedSourceTtsVoiceName,
          availableVoices = availableSourceTtsVoices,
          onSpeak = {
            if (isInputAudioPlaying || isInputAudioLoading) {
              onStopAudio()
            } else {
              onSpeakInput(input, from)
            }
          },
          onSpeechPlaybackSpeedChange = onSourceTtsPlaybackSpeedChange,
          onVoiceSelected = onSourceTtsVoiceSelected,
          contentDescription =
            if (isInputAudioPlaying) {
              stringResource(R.string.a11y_stop_audio)
            } else {
              stringResource(R.string.a11y_speak_input)
            },
        )
      }
      if (canInputDict) {
        ToolIconButton(
          iconRes = R.drawable.dictionary_book,
          contentDescription =
            stringResource(
              if (inputDictMode) {
                R.string.a11y_dictionary_mode_on
              } else {
                R.string.a11y_dictionary_mode_off
              },
            ),
          active = inputDictMode,
          onClick = onToggleInputDict,
        )
      }
      if (showPreview) {
        // Always in the card header, so a popup too short to show the preview's own button
        // still offers editing. While the field opens, a disabled wait indicator holds the same
        // slot, so the tools beside it stay where a second tap lands.
        if (openingEditor) {
          OpeningToolIndicator(
            contentDescription = stringResource(R.string.long_input_opening),
            modifier = Modifier.testTag(INPUT_PREVIEW_OPENING_TOOL_TAG),
          )
        } else {
          ToolIconButton(
            iconRes = R.drawable.edit_text,
            contentDescription = stringResource(R.string.long_input_edit),
            onClick = { openingEditor = true },
            modifier = Modifier.testTag(INPUT_PREVIEW_EDIT_TOOL_TAG),
          )
        }
      }
      if (input.isNotEmpty()) {
        ToolIconButton(
          iconRes = R.drawable.cancel,
          contentDescription = stringResource(R.string.a11y_clear_input),
          onClick = { onMessage(TranslatorMessage.ClearInput) },
        )
      } else if (rememberClipboardHasText()) {
        ToolIconButton(
          iconRes = R.drawable.paste,
          contentDescription = stringResource(R.string.a11y_paste),
          onClick = { pasteFromClipboard(context, onMessage) },
        )
      }
      if (sourcePlacement == InputSourcePlacement.HeaderMenu) {
        InputSourceMenu(
          input = input,
          from = from,
          onMessage = onMessage,
          actions = sourceActions,
          onCameraClick = onCameraClick,
          screenTranslateEnabled = screenTranslateEnabled,
          isAutoSource = isAutoSource,
        )
      }
    },
    footer =
      if (sourcePlacement == InputSourcePlacement.Footer) {
        {
          InputSourceRow(
            input = input,
            from = from,
            onMessage = onMessage,
            actions = sourceActions,
            onCameraClick = onCameraClick,
            screenTranslateEnabled = screenTranslateEnabled,
            isAutoSource = isAutoSource,
          )
        }
      } else {
        null
      },
    body = {
      Column(modifier = Modifier.fillMaxSize()) {
        if (showPreview) {
          LongInputPreview(
            text = input,
            textStyle = inputTextStyle,
            wordTapMode = inputDictMode,
            onWordTap = { offset ->
              val word = wordAt(input, offset)
              if (!word.isNullOrBlank()) {
                onMessage(TranslatorMessage.DictionaryLookup(word, from))
              }
            },
            onDictionaryLookup = { word ->
              onMessage(TranslatorMessage.DictionaryLookup(word, from))
            },
            onEdit = { openingEditor = true },
            modifier = Modifier.fillMaxWidth().weight(1f, fill = true),
            opening = openingEditor,
            transliteration = inputTransliteration.takeIf { showTransliteration },
          )
        } else {
          Column(
            modifier =
              Modifier
                .fillMaxWidth()
                .weight(1f, fill = true)
                .verticalScroll(rememberScrollState())
                // A tap on the empty space under the text focuses the field. It is a touch
                // shortcut only: the field itself is what a screen reader reaches and names.
                .pointerInput(inputDictMode) {
                  detectTapGestures { if (!inputDictMode) focusController.focus() }
                },
          ) {
            StyledTextField(
              text = input,
              onValueChange = { newInput ->
                // Typing keeps the field, however long the text grows; a long text put in at
                // once is text from outside and turns into the preview.
                editedKey = if (isLongInsertion(currentInput, newInput)) null else textKey(newInput)
                onMessage(TranslatorMessage.TextInput(newInput))
              },
              onDictionaryLookup = { word ->
                onMessage(TranslatorMessage.DictionaryLookup(word, from))
              },
              wordTapMode = inputDictMode,
              onWordTap = { offset ->
                val word = wordAt(input, offset)
                if (!word.isNullOrBlank()) {
                  onMessage(TranslatorMessage.DictionaryLookup(word, from))
                }
              },
              placeholder = stringResource(R.string.main_input_placeholder),
              modifier = Modifier.fillMaxWidth(),
              textStyle = inputTextStyle,
              focusController = focusController,
            )

            if (showTransliteration && inputTransliteration != null) {
              TransliterationText(
                text = inputTransliteration,
                mainStyle = inputTextStyle,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
              )
            }
          }
        }

        detectedSection?.invoke()
      }
    },
  )
}

/** Test tag of the card header indicator shown in the edit icon's slot while the field opens. */
const val INPUT_PREVIEW_OPENING_TOOL_TAG = "input-preview-opening-tool"

// A header tool's footprint (the same touch size as [ToolIconButton]) holding an indeterminate
// progress ring. It is disabled and has no click action, so a second tap does nothing.
@Composable
private fun OpeningToolIndicator(
  contentDescription: String,
  modifier: Modifier = Modifier,
) {
  val dimens = AppLayout.dimens
  Box(
    modifier =
      modifier
        .clearAndSetSemantics {
          this.contentDescription = contentDescription
          progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
          disabled()
        }.minimumInteractiveComponentSize()
        .size(dimens.toolButtonSize),
    contentAlignment = Alignment.Center,
  ) {
    // The field's first layout holds the main thread, so the ring cannot spin; the track keeps a
    // full ring visible on the frame that is shown.
    CircularProgressIndicator(
      modifier = Modifier.size(dimens.toolIconSize),
      strokeWidth = 2.dp,
      trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f),
    )
  }
}
