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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource

/** One word of the present-day layer: its token, its range in the layer text, and whether the draft changed it. */
internal data class ModernWord(
  val token: Int,
  val start: Int,
  val end: Int,
  val replaced: Boolean,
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
      ModernWord(range.token.toInt(), start, end, range.token.toInt() in replaced)
    }
}

/**
 * The present-day Turkish draft of one sentence, left to right, under the small label "Draft · word
 * simplification", since the draft only swaps words and never claims a translation. A word the
 * draft changed has a dotted underline and a screen reader hears "simplified" after it. Every word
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
  val simplified = stringResource(R.string.ota_mark_simplified)
  val words = remember(sentence) { modernWords(sentence) }
  val text = sentence.modern
  val wordAction by rememberUpdatedState(onWord)
  val spoken =
    remember(sentence, simplified) {
      buildString {
        var at = 0
        for (word in words.filter { it.replaced }) {
          append(text, at, word.end)
          append(" ($simplified)")
          at = word.end
        }
        append(text, at, text.length)
      }
    }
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
          }.semantics { contentDescription = spoken },
    )
  }
}

private val TURKISH = LocaleList("tr")
