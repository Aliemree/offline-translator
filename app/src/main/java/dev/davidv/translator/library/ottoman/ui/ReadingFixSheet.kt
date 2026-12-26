package dev.davidv.translator.library.ottoman.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R

/**
 * The reading the user chose for a word: [text], and whether it applies [everywhere] (every book)
 * or only at this place.
 */
data class ReadingFix(
  val text: String,
  val everywhere: Boolean,
)

/**
 * Correcting the Latin reading of one word: the word as written ([original], right to left), the
 * engine's [options] as chips that fill the field, a free text field, "Only here" or "Everywhere",
 * and Cancel / Save. Save is enabled once the field holds text. [title] names the sheet and the
 * field: "Correct the reading" for the Latin layer, "Change the equivalent" for the present-day one. In a quotation, [onNotQuote] adds
 * "Not a quotation", which reads the sentence as Ottoman Turkish.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReadingFixSheet(
  original: String,
  current: String,
  options: List<String>,
  onSave: (ReadingFix) -> Unit,
  onDismiss: () -> Unit,
  onNotQuote: (() -> Unit)? = null,
  @StringRes title: Int = R.string.ota_fix_reading,
) {
  val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var text by rememberSaveable(original) { mutableStateOf(current) }
  var everywhere by rememberSaveable(original) { mutableStateOf(false) }
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, modifier = Modifier.testTag("ota-fix-sheet")) {
    Column(
      Modifier
        .fillMaxWidth()
        // The keyboard shortens the scrolling area, so Save scrolls into view above it.
        .imePadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp)
        .padding(bottom = 16.dp)
        .navigationBarsPadding(),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        stringResource(title),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() }.testTag("ota-fix-title"),
      )
      Text(
        original,
        style =
          MaterialTheme.typography.headlineSmall.copy(
            textDirection = TextDirection.Rtl,
            localeList = LocaleList("ar"),
          ),
        modifier = Modifier.fillMaxWidth().testTag("ota-fix-original"),
      )
      if (options.isNotEmpty()) {
        Text(stringResource(R.string.ota_fix_options), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          options.forEachIndexed { i, option ->
            FilterChip(
              selected = text == option,
              onClick = { text = option },
              label = { Text(option) },
              modifier = Modifier.heightIn(min = 48.dp).testTag("ota-fix-option-$i"),
            )
          }
        }
      }
      OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        singleLine = true,
        label = { Text(stringResource(title)) },
        // The reading is Turkish: TalkBack uses Turkish whatever the app's language.
        textStyle = LocalTextStyle.current.copy(localeList = LocaleList("tr")),
        // On a landscape tablet the keyboard covers Save; its Done key saves the reading instead.
        keyboardOptions =
          KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onSave(ReadingFix(text.trim(), everywhere)) }),
        modifier = Modifier.fillMaxWidth().testTag("ota-fix-field"),
      )
      Column(Modifier.selectableGroup()) {
        Scope(stringResource(R.string.ota_fix_here), !everywhere, "ota-fix-here") { everywhere = false }
        Scope(stringResource(R.string.ota_fix_everywhere), everywhere, "ota-fix-everywhere") { everywhere = true }
      }
      if (onNotQuote != null) {
        OutlinedButton(onClick = onNotQuote, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-not-quote")) {
          Text(stringResource(R.string.ota_not_quote))
        }
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-fix-cancel")) {
          Text(stringResource(R.string.ota_fix_cancel))
        }
        Button(
          onClick = { onSave(ReadingFix(text.trim(), everywhere)) },
          enabled = text.isNotBlank(),
          modifier = Modifier.heightIn(min = 48.dp).testTag("ota-fix-save"),
        ) {
          Text(stringResource(R.string.common_save))
        }
      }
    }
  }
}

@Composable
private fun Scope(
  label: String,
  selected: Boolean,
  tag: String,
  onClick: () -> Unit,
) {
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
      .testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(selected = selected, onClick = null)
    Text(label, modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
  }
}
