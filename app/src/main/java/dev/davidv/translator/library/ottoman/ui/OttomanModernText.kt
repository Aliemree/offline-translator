package dev.davidv.translator.library.ottoman.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.davidv.translator.R
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.WordLevel

/**
 * One word of the present-day layer: its token, its range in the layer text, whether the draft
 * changed it, and whether its reading is a guess ([guess]), as the Latin layer's "?" says.
 */
internal data class ModernWord(
  val token: Int,
  val start: Int,
  val end: Int,
  val replaced: Boolean,
  val guess: Boolean = false,
)

/**
 * The words of [sentence]'s present-day text in text order. A token that shows nothing (the later
 * words of a replaced phrase) or is punctuation is not a word.
 */
internal fun modernWords(sentence: OtaSentence): List<ModernWord> {
  val replaced = sentence.modernReplaced.map { it.toInt() }.toSet()
  val text = sentence.modern
  return sentence.modernRanges
    .sortedBy { it.start }
    .mapNotNull { range ->
      val token = sentence.tokens.getOrNull(range.token.toInt()) ?: return@mapNotNull null
      val start = range.start.toInt()
      val end = range.end.toInt()
      if (start >= end || end > text.length || token.source == OtaSource.PUNCT) return@mapNotNull null
      ModernWord(range.token.toInt(), start, end, range.token.toInt() in replaced, guess = token.level == OtaLevel.GUESS)
    }
}

/**
 * The present-day Turkish draft of one sentence, left to right, under the small label "Draft · word
 * simplification", since the draft only swaps words and never claims a translation. A word the
 * draft changed has a dotted underline. A word whose reading is a guess keeps a raised "?" as in the
 * Latin layer, so a guess never looks settled here; the symbol is drawn, not part of the text. A
 * screen reader reads the text with the Turkish voice and then how many words were simplified and
 * how many readings are guesses. Every word
 * is a link: tapping it runs [onWord] with its token, which opens the meaning card. The word of
 * [highlightToken] is drawn in [highlightStyle].
 */
@Composable
fun OttomanModernText(
  sentence: OtaSentence,
  onWord: (Int) -> Unit,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  highlightToken: Int? = null,
  highlightStyle: SpanStyle? = null,
  textModifier: Modifier = Modifier,
) {
  val label = stringResource(R.string.ota_draft_label)
  val words = remember(sentence) { modernWords(sentence) }
  val replacedCount = words.count { it.replaced }
  // The screen reader reads the text itself, whose Turkish locale span picks the Turkish voice
  // whatever the app's language; how many words the draft changed follows as the state.
  val guessCount = words.count { it.guess }
  val simplified = pluralStringResource(R.plurals.ota_mark_simplified_count, replacedCount, replacedCount)
  val guessed = pluralStringResource(R.plurals.ota_summary_guesses, guessCount, guessCount)
  val spokenState =
    listOfNotNull(simplified.takeIf { replacedCount > 0 }, guessed.takeIf { guessCount > 0 }).joinToString(", ")
  val text = sentence.modern
  val wordAction by rememberUpdatedState(onWord)
  val annotated =
    remember(sentence, highlightToken, highlightStyle) {
      buildAnnotatedString {
        append(text)
        addStyle(SpanStyle(localeList = TURKISH), 0, text.length)
        for (word in words) {
          addLink(LinkAnnotation.Clickable("ota-modern-word-${word.token}") { wordAction(word.token) }, word.start, word.end)
          if (word.token == highlightToken && highlightStyle != null) addStyle(highlightStyle, word.start, word.end)
        }
      }
    }
  val dots = MaterialTheme.colorScheme.primary
  val guessColor = markColor(WordLevel.CHECK) ?: MaterialTheme.colorScheme.tertiary
  val measurer = rememberTextMeasurer()
  val guessMark = remember(measurer) { measurer.measure("?", TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold)) }
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  Column(modifier) {
    Text(
      label,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.testTag("ota-draft-label"),
    )
    Text(
      annotated,
      color = color,
      style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr, localeList = TURKISH),
      onTextLayout = { layout = it },
      modifier =
        textModifier
          .fillMaxWidth()
          .drawBehind {
            val result = layout ?: return@drawBehind
            // Round dots under a changed word, unlike the paired dots of a reading to check.
            val radius = 1.5.dp.toPx()
            val gap = 4.dp.toPx()
            // A raised "?" after the last letter of a guessed word, above the line.
            for (word in words) {
              if (!word.guess) continue
              val box = result.getBoundingBox(word.end - 1)
              drawText(guessMark, color = guessColor, topLeft = Offset(box.right, box.top - guessMark.size.height / 3f))
            }
            for (word in words) {
              if (!word.replaced) continue
              for (line in result.getLineForOffset(word.start)..result.getLineForOffset(word.end - 1)) {
                val start = maxOf(word.start, result.getLineStart(line))
                val end = minOf(word.end, result.getLineEnd(line))
                if (start >= end) continue
                val bounds = result.getPathForRange(start, end).getBounds()
                var x = bounds.left + radius
                val y = bounds.bottom - radius
                while (x <= bounds.right - radius) {
                  drawCircle(dots, radius, Offset(x, y))
                  x += gap
                }
              }
            }
          }.semantics { if (spokenState.isNotEmpty()) stateDescription = spokenState },
    )
  }
}

private val TURKISH = LocaleList("tr")
