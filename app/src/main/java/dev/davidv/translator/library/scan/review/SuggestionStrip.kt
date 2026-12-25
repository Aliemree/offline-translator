package dev.davidv.translator.library.scan.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.scan.lexicon.Suggestion
import dev.davidv.translator.library.scan.lexicon.SuggestionSource

/**
 * What can be done with the selected word: its suggestions, "Correct" and "Add to dictionary".
 * A suggestion changes the word only when the user taps it; each chip says where it came from, for
 * TalkBack too. Every target is at least 48 dp high, and the rows wrap at large font sizes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SuggestionStrip(
  word: String,
  suggestions: List<Suggestion>,
  inDictionary: Boolean,
  onPick: (Suggestion) -> Unit,
  onCorrect: () -> Unit,
  onAddToDictionary: () -> Unit,
  modifier: Modifier = Modifier,
) {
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
              onClick = { onPick(suggestion) },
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
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Button(onClick = onCorrect, modifier = Modifier.heightIn(min = 48.dp).testTag("review-correct")) {
          Icon(painterResource(R.drawable.check), contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(stringResource(R.string.review_correct))
        }
        OutlinedButton(
          onClick = onAddToDictionary,
          enabled = !inDictionary,
          modifier = Modifier.heightIn(min = 48.dp).testTag("review-add-to-dictionary"),
        ) {
          Icon(painterResource(R.drawable.dictionary), contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(stringResource(if (inDictionary) R.string.review_in_dictionary else R.string.review_add_to_dictionary))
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
