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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import java.text.NumberFormat

/** Test tag of the button that turns a long input preview into the editable field. */
const val INPUT_PREVIEW_EDIT_TAG = "input-preview-edit"

/** Test tag of the card header icon that turns a long input preview into the editable field. */
const val INPUT_PREVIEW_EDIT_TOOL_TAG = "input-preview-edit-tool"

/**
 * A long input shown read-only in pieces, as a long translation is. An editable field lays out its
 * whole text on the main thread whenever it is created, which for tens of thousands of characters
 * freezes the screen on opening and on every rotation; the pieces in a lazy list lay out only what
 * is on screen. Text can still be selected, copied and looked up in the dictionary piece by piece,
 * and [onEdit] switches to the editable field when the reader asks for it. While [opening] is
 * true the edit button gives way to a wait note, shown before the field's first full layout holds
 * the screen, and the list scrolls back to the note. [transliteration] is shown after the text, as the editable field shows it.
 */
@Composable
internal fun LongInputPreview(
  text: String,
  textStyle: TextStyle,
  wordTapMode: Boolean,
  onWordTap: ((Int) -> Unit)?,
  onDictionaryLookup: (String) -> Unit,
  onEdit: () -> Unit,
  modifier: Modifier = Modifier,
  opening: Boolean = false,
  transliteration: String? = null,
) {
  val context = LocalContext.current
  val chunks = remember(text) { outputChunks(text) }
  val pieceSelection = remember(text) { PieceSelection() }
  val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
  val highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f).toArgb()
  val length = remember(text) { NumberFormat.getIntegerInstance().format(text.length) }
  // A stable lookup keeps each piece's selection callback across recompositions of the caller,
  // which passes a new lambda each time.
  val currentLookup by rememberUpdatedState(onDictionaryLookup)
  val lookup: (String) -> Unit = remember { { word -> currentLookup(word) } }

  // The note and the edit button are the list's first item, so they scroll with the text. A popup
  // can leave the input card only a line or two of height (landscape, large font); the card
  // header then still carries an edit icon.
  // Opening from further down the text brings the wait note into view.
  val listState = rememberLazyListState()
  LaunchedEffect(opening) {
    if (opening) listState.scrollToItem(0)
  }
  LazyColumn(state = listState, modifier = modifier.testTag(INPUT_PREVIEW_TAG)) {
    item {
      Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text(
          text = stringResource(R.string.long_input_note, length),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (opening) {
          Row(
            modifier =
              Modifier
                .padding(top = 4.dp)
                .heightIn(min = 48.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            // A visible track, since the ring cannot spin while the field's first layout runs.
            CircularProgressIndicator(
              modifier = Modifier.size(24.dp),
              strokeWidth = 3.dp,
              trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f),
            )
            Text(
              text = stringResource(R.string.long_input_opening),
              style = MaterialTheme.typography.bodyLarge,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        } else {
          FilledTonalButton(
            onClick = onEdit,
            modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp).testTag(INPUT_PREVIEW_EDIT_TAG),
          ) {
            Text(stringResource(R.string.long_input_edit))
          }
        }
      }
    }
    items(chunks.size) { index ->
      val chunk = chunks[index]
      val offset = chunk.first
      val piece = remember(text, chunk) { text.substring(chunk) }
      val callback =
        remember(lookup, pieceSelection) {
          DictionaryActionModeCallback(context, lookup, onSelectionStart = pieceSelection::onSelectionStart)
        }
      OutputTextView(
        text = piece,
        fontSize = textStyle.fontSize.value,
        textColor = textColor,
        highlightColor = highlightColor,
        underlineRanges = emptyList(),
        highlightRange = null,
        tapMode = if (wordTapMode) OutputTapMode.Dictionary else OutputTapMode.None,
        onWordTap = onWordTap?.let { tap -> { at: Int -> tap(at + offset) } },
        actionModeCallback = callback,
        description = null,
        viewTag = INPUT_PREVIEW_TEXTVIEW_TAG,
      )
    }
    if (transliteration != null) {
      item {
        TransliterationText(
          text = transliteration,
          mainStyle = textStyle,
          modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp),
        )
      }
    }
  }
}
