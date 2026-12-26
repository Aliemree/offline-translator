package dev.davidv.translator.library.scan.review

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.scan.lexicon.Suggestion
import dev.davidv.translator.library.scan.lexicon.SuggestionSource

/**
 * What can be done with the selected word: its suggestions, a field to write it correctly,
 * "Correct" and "Add to dictionary". Once the field holds another word, "Correct" becomes "Save
 * what I wrote" and "Add to dictionary" replaces the word by the written one and adds that, so a
 * typed correction is never dropped and a misread word never enters the dictionary.
 * A suggestion changes the word only when the user taps it; each chip says where it came from, for
 * TalkBack too. Every target is at least 48 dp high, and the rows wrap at large font sizes. With
 * [closeKeyboardInline] "Close keyboard" sits next to the field, for a window whose keyboard leaves
 * room for the field's row only.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun SuggestionStrip(
  word: String,
  suggestions: List<Suggestion>,
  inDictionary: Boolean,
  onPick: (Suggestion) -> Unit,
  onCorrect: () -> Unit,
  onAddToDictionary: () -> Unit,
  onReplace: (String) -> Unit,
  onAddWordToDictionary: (String) -> Unit,
  modifier: Modifier = Modifier,
  closeKeyboardInline: Boolean = false,
  rtl: Boolean = false,
) {
  // Kept across a rotation or a recreated activity, so a correction being typed is never lost.
  var typed by rememberSaveable(word, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(word, TextRange(word.length))) }
  // Every action on the word closes the keyboard first: while it is open the review header shows
  // only its status line, so "Next mark" and "Update PDF" would stay hidden after the change. A
  // tapped chip or button does not take focus in touch mode, so the field would keep it otherwise.
  val keyboard = LocalSoftwareKeyboardController.current
  val focus = LocalFocusManager.current
  val closeKeyboard = {
    keyboard?.hide()
    focus.clearFocus()
  }
  val replace = { text: String ->
    closeKeyboard()
    onReplace(text)
  }
  // The word sent is the one the "Apply" check compared: spaces around it are never stored.
  val written = typed.text.trim()
  val applicable = written.isNotEmpty() && written != word
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    modifier = modifier.fillMaxWidth().testTag("review-suggestions"),
  ) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
        word,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() }.testTag("review-selected-word"),
      )
      val others = suggestions.filter { it.text != word }
      if (others.isNotEmpty()) {
        Text(stringResource(R.string.review_suggestions), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (suggestion in others) {
            val source = stringResource(sourceLabel(suggestion.source))
            SuggestionChip(
              onClick = {
                closeKeyboard()
                onPick(suggestion)
              },
              label = { Text(suggestion.text, style = MaterialTheme.typography.bodyLarge) },
              modifier =
                Modifier
                  .heightIn(min = 48.dp)
                  .semantics { contentDescription = "${suggestion.text}, $source" }
                  .testTag("review-suggestion-${suggestion.text}"),
            )
          }
        }
      }
      // The word written by hand: replaces only this word and keeps its box on the page. While the
      // keyboard is up, the field and its Apply button are brought into view together, also on a
      // window that leaves the review little height above the keyboard.
      val requester = remember { BringIntoViewRequester() }
      var focused by remember { mutableStateOf(false) }
      val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
      val imeShown = WindowInsets.isImeVisible
      LaunchedEffect(focused, imeBottom, imeShown) {
        if (focused && (imeShown || imeBottom > 0)) requester.bringIntoView()
      }
      FlowRow(
        Modifier.bringIntoViewRequester(requester),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        OutlinedTextField(
          value = typed,
          onValueChange = { typed = it },
          label = { Text(stringResource(R.string.review_word_field)) },
          // Ottoman words are typed right to left in Arabic script.
          textStyle = if (rtl) LocalTextStyle.current.copy(textDirection = TextDirection.Rtl) else LocalTextStyle.current,
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
          // Done with an unchanged word only closes the keyboard, as "Apply" is not offered for it.
          keyboardActions = KeyboardActions(onDone = { if (applicable) replace(written) else closeKeyboard() }),
          modifier =
            Modifier
              .widthIn(min = 160.dp, max = 320.dp)
              .onFocusChanged { focused = it.isFocused }
              .testTag("review-word-field"),
        )
        OutlinedButton(
          onClick = { replace(written) },
          enabled = applicable,
          modifier = Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp).testTag("review-word-apply"),
        ) {
          Text(stringResource(R.string.review_edit_apply))
        }
        if (closeKeyboardInline) {
          TextButton(
            onClick = closeKeyboard,
            modifier = Modifier.align(Alignment.CenterVertically).heightIn(min = 48.dp).testTag("review-close-keyboard"),
          ) {
            Text(stringResource(R.string.review_close_keyboard))
          }
        }
      }
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        // A word written in the field is what the reader holds to be right, so the button stores it
        // instead of dropping it and says so; with the field unchanged it confirms the recognized word.
        Button(
          onClick = {
            if (applicable) {
              replace(written)
            } else {
              closeKeyboard()
              onCorrect()
            }
          },
          modifier = Modifier.heightIn(min = 48.dp).testTag("review-correct"),
        ) {
          Icon(painterResource(R.drawable.check), contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(stringResource(if (applicable) R.string.review_save_written else R.string.review_correct))
        }
        val addWritten = stringResource(R.string.review_add_written_to_dictionary, written)
        OutlinedButton(
          onClick = {
            closeKeyboard()
            if (applicable) onAddWordToDictionary(written) else onAddToDictionary()
          },
          enabled = applicable || !inDictionary,
          modifier =
            Modifier
              .heightIn(min = 48.dp)
              .then(if (applicable) Modifier.semantics { contentDescription = addWritten } else Modifier)
              .testTag("review-add-to-dictionary"),
        ) {
          Icon(painterResource(R.drawable.dictionary), contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(
            stringResource(if (inDictionary && !applicable) R.string.review_in_dictionary else R.string.review_add_to_dictionary),
          )
        }
      }
    }
  }
}

private fun sourceLabel(source: SuggestionSource): Int =
  when (source) {
    SuggestionSource.RECOGNIZED -> R.string.review_source_recognized
    SuggestionSource.CORRECTION -> R.string.review_source_correction
    SuggestionSource.USER_WORD -> R.string.review_source_user_word
    SuggestionSource.WORD_LIST -> R.string.review_source_word_list
  }
