package dev.davidv.translator.library.ottoman.ui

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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.WordLevel

/** How a word of the Latin layer is marked: not at all, a reading to check, a guess, or unreadable. */
internal enum class LatinMark { NONE, CHECK, GUESS, UNREADABLE }

/** One word of a Latin layer as drawn: its token, its range in [LatinLayerText.text] and its mark. */
internal data class LatinWord(
  val token: Int,
  val start: Int,
  val end: Int,
  val mark: LatinMark,
  val symbolAt: Int?,
)

/** The Latin layer text with a raised symbol after each guessed or unreadable word. */
internal data class LatinLayerText(
  val text: String,
  val words: List<LatinWord>,
)

internal fun latinMark(
  level: OtaLevel,
  ocrLevel: WordLevel,
): LatinMark =
  when {
    ocrLevel == WordLevel.UNREADABLE -> LatinMark.UNREADABLE
    level == OtaLevel.GUESS -> LatinMark.GUESS
    level == OtaLevel.CHECK -> LatinMark.CHECK
    else -> LatinMark.NONE
  }

/**
 * The Latin text of [sentence] with "?" after a guessed word and "!" after an unreadable one. A
 * word is a token that is not punctuation; its range comes from the sentence's Latin ranges.
 */
internal fun latinLayerText(sentence: OtaSentence): LatinLayerText {
  val latin = sentence.latin
  val out = StringBuilder()
  val words = ArrayList<LatinWord>()
  var at = 0
  for (range in sentence.latinRanges.sortedBy { it.start }) {
    val token = sentence.tokens.getOrNull(range.token.toInt()) ?: continue
    val start = range.start.toInt()
    val end = range.end.toInt()
    if (start < at || end > latin.length || start >= end || token.source == OtaSource.PUNCT) continue
    out.append(latin, at, start)
    val wordStart = out.length
    out.append(latin, start, end)
    val mark = latinMark(token.level, token.ocrLevel)
    val symbol =
      when (mark) {
        LatinMark.GUESS -> "?"
        LatinMark.UNREADABLE -> "!"
        else -> null
      }
    val symbolAt = symbol?.let { out.length.also { _ -> out.append(it) } }
    words.add(LatinWord(token.index.toInt(), wordStart, wordStart + (end - start), mark, symbolAt))
    at = end
  }
  out.append(latin, minOf(at, latin.length), latin.length)
  return LatinLayerText(out.toString(), words)
}

/**
 * One sentence of the Latin layer, left to right. A word to check is underlined with two dots per
 * letter width in amber; a guessed word gets a raised "?" badge and an unreadable word a raised
 * "!" badge in red, so neither is read as the text's punctuation. Every word is a link: tapping
 * it runs [onWord] with its token index, which opens the reading options. A screen reader hears
 * each marked word followed by its label. The word of token [highlightToken] is drawn in
 * [highlightStyle].
 */
@Composable
fun OttomanLatinText(
  sentence: OtaSentence,
  onWord: (Int) -> Unit,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  highlightToken: Int? = null,
  highlightStyle: SpanStyle? = null,
) {
  val checkLabel = stringResource(R.string.ota_mark_check)
  val guessLabel = stringResource(R.string.ota_mark_guess)
  val unreadableLabel = stringResource(R.string.ota_mark_unreadable)
  val checkColor = markColor(WordLevel.CHECK) ?: MaterialTheme.colorScheme.tertiary
  val unreadableColor = markColor(WordLevel.UNREADABLE) ?: MaterialTheme.colorScheme.error
  val badgeText = MaterialTheme.colorScheme.surface
  val shown = remember(sentence) { latinLayerText(sentence) }
  val wordAction by rememberUpdatedState(onWord)
  val spoken =
    remember(shown, checkLabel, guessLabel, unreadableLabel) {
      buildString {
        var at = 0
        for (word in shown.words) {
          val label =
            when (word.mark) {
              LatinMark.CHECK -> checkLabel
              LatinMark.GUESS -> guessLabel
              LatinMark.UNREADABLE -> unreadableLabel
              LatinMark.NONE -> null
            } ?: continue
          append(shown.text, at, word.end)
          append(" ($label)")
          at = word.symbolAt?.let { it + 1 } ?: word.end
        }
        append(shown.text, at, shown.text.length)
      }
    }
  val annotated =
    remember(shown, badgeText, highlightToken, highlightStyle) {
      buildAnnotatedString {
        append(shown.text)
        // The reading is Turkish: TalkBack, line breaking and hyphenation use Turkish whatever the
        // app's language (LocaleSpan in the accessibility text).
        addStyle(SpanStyle(localeList = TURKISH), 0, shown.text.length)
        for (word in shown.words) {
          addLink(LinkAnnotation.Clickable("ota-word-${word.token}") { wordAction(word.token) }, word.start, word.end)
          if (word.token == highlightToken && highlightStyle != null) addStyle(highlightStyle, word.start, word.end)
          word.symbolAt?.let {
            addStyle(SpanStyle(color = badgeText, fontWeight = FontWeight.Bold, baselineShift = BaselineShift.Superscript), it, it + 1)
          }
        }
      }
    }
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  Text(
    annotated,
    color = color,
    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr, localeList = TURKISH),
    onTextLayout = { layout = it },
    modifier =
      modifier
        .drawBehind {
          val result = layout ?: return@drawBehind
          for (word in shown.words) {
            val badge = if (word.mark == LatinMark.UNREADABLE) unreadableColor else checkColor
            word.symbolAt?.let { at ->
              val box = result.getBoundingBox(at)
              val height = box.height * 0.5f
              val width = maxOf(box.width + 3.dp.toPx(), height)
              drawRoundRect(
                badge,
                Offset(box.center.x - width / 2, box.top + box.height * 0.08f),
                Size(width, height),
                CornerRadius(height / 2),
              )
            }
            if (word.mark == LatinMark.CHECK) {
              // Two dots per letter width under the word: "look at this reading".
              val bounds = result.getPathForRange(word.start, word.end).getBounds()
              val radius = 1.5.dp.toPx()
              val gap = 5.dp.toPx()
              var x = bounds.left + radius
              val y = bounds.bottom - radius
              while (x <= bounds.right - radius) {
                drawCircle(checkColor, radius, Offset(x, y))
                x += gap
              }
            }
          }
        }.semantics { contentDescription = spoken },
  )
}

private val TURKISH = LocaleList("tr")
