package dev.davidv.translator.library.ottoman.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.ottoman.OtaWordMark
import uniffi.bindings.WordLevel

/**
 * How much larger than body text Ottoman text is drawn, since Arabic script reads small; the
 * reader provides the user's choice (Settings > Ottoman Turkish), 1.15 by default.
 */
val LocalOttomanScale = compositionLocalOf { OTTOMAN_SCALE }

private const val OTTOMAN_SCALE = 1.15f

/** Line height of Ottoman text as a multiple of its size, room for dots and vowel marks above and below. */
private const val OTTOMAN_LINE_HEIGHT = 1.6f

/**
 * The badge behind a mark symbol, as fractions of the symbol's line box: the 1.6 line height
 * leaves room above the glyph, and the raised symbol sits in the upper part of the box.
 */
private const val BADGE_TOP = 0.12f
private const val BADGE_HEIGHT = 0.5f

/**
 * The symbol drawn after a marked word: "?" for `CHECK`, "!" for `UNREADABLE`. It is drawn raised,
 * in the surface color on a badge of the mark's color, so it is not read as the text's own
 * punctuation.
 */
internal fun markSymbol(level: WordLevel): String = if (level == WordLevel.UNREADABLE) "!" else "?"

/**
 * [text] with a mark symbol after every marked word. For each mark kept, [kept] holds its index in
 * the marks passed in, [ranges] the word's range in [text] (symbol excluded) and [symbolAt] where
 * its symbol starts.
 */
internal class MarkedText(
  val text: String,
  val ranges: List<IntRange>,
  val symbolAt: List<Int>,
  val kept: List<Int>,
)

/**
 * Inserts [symbol] of each mark right after its word in [original]; [marks] are in text order and
 * do not overlap. A mark outside the text is dropped.
 */
internal fun markedText(
  original: String,
  marks: List<OtaWordMark>,
  symbol: (WordLevel) -> String,
): MarkedText {
  val out = StringBuilder()
  val ranges = ArrayList<IntRange>()
  val symbols = ArrayList<Int>()
  val kept = ArrayList<Int>()
  var at = 0
  marks.forEachIndexed { index, mark ->
    if (mark.start < at || mark.end > original.length || mark.start >= mark.end) return@forEachIndexed
    kept.add(index)
    out.append(original, at, mark.end)
    val end = out.length
    ranges.add(end - (mark.end - mark.start) until end)
    symbols.add(out.length)
    out.append(symbol(mark.level))
    at = mark.end
  }
  out.append(original, at, original.length)
  return MarkedText(out.toString(), ranges, symbols, kept)
}

/**
 * Where [range] of the original text stands in [shown], which carries a mark symbol after each
 * marked word; null when the range is outside the text.
 */
internal fun shownRange(
  shown: MarkedText,
  marks: List<OtaWordMark>,
  range: IntRange,
): IntRange? {
  if (range.first < 0 || range.isEmpty()) return null
  // A symbol stands right after its word: before the range when the word ends at or before the
  // range's start, inside it when the word ends before the range's last character.
  val before = shown.kept.count { marks[it].end <= range.first }
  val inside = shown.kept.count { marks[it].end > range.first && marks[it].end <= range.last }
  val start = range.first + before
  val end = range.last + before + inside
  return if (end < shown.text.length) start..end else null
}

/**
 * One Ottoman sentence in Arabic script, read right to left, at [LocalOttomanScale] times body size with a 1.6
 * line height and an Arabic locale for shaping. A `CHECK` word is underlined in amber and followed
 * by a raised "?" badge; an `UNREADABLE` word is framed by a dashed red border and followed by a
 * raised "!" badge. Screen readers hear each marked word followed by its label ("kontrol et",
 * "okunamadı"). [highlight], a range of [text], is drawn in [highlightStyle].
 */
@Composable
fun OttomanText(
  text: String,
  marks: List<OtaWordMark>,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  highlight: IntRange? = null,
  highlightStyle: SpanStyle? = null,
) {
  val colors = marks.map { markColor(it.level) }
  val badgeText = MaterialTheme.colorScheme.surface
  val checkLabel = stringResource(R.string.ota_mark_check)
  val unreadableLabel = stringResource(R.string.ota_mark_unreadable)
  val shown = remember(text, marks) { markedText(text, marks, ::markSymbol) }
  val spoken =
    remember(text, marks, checkLabel, unreadableLabel) {
      markedText(text, marks) { level -> " (" + (if (level == WordLevel.UNREADABLE) unreadableLabel else checkLabel) + ")" }.text
    }
  val annotated =
    remember(shown, colors, badgeText, highlight, highlightStyle) {
      buildAnnotatedString {
        withStyle(SpanStyle(localeList = LocaleList("ar"))) { append(shown.text) }
        if (highlight != null && highlightStyle != null) {
          shownRange(shown, marks, highlight)?.let { addStyle(highlightStyle, it.first, it.last + 1) }
        }
        shown.symbolAt.forEachIndexed { i, at ->
          // Only a marked word carries a badge symbol.
          if (colors[shown.kept[i]] == null) return@forEachIndexed
          addStyle(
            SpanStyle(color = badgeText, fontWeight = FontWeight.Bold, baselineShift = BaselineShift.Superscript),
            at,
            at + 1,
          )
        }
      }
    }
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  val base = MaterialTheme.typography.bodyLarge
  val size = base.fontSize * LocalOttomanScale.current
  Text(
    annotated,
    color = color,
    style =
      base.copy(
        fontSize = size,
        lineHeight = size * OTTOMAN_LINE_HEIGHT,
        textDirection = TextDirection.Content,
        textAlign = TextAlign.Start,
      ),
    onTextLayout = { layout = it },
    modifier =
      modifier
        .drawBehind {
          val result = layout ?: return@drawBehind
          shown.symbolAt.forEachIndexed { i, at ->
            val markColor = colors[shown.kept[i]] ?: return@forEachIndexed
            val box = result.getBoundingBox(at)
            // At least as wide as high, so a narrow "!" gets a round badge like "?".
            val height = box.height * BADGE_HEIGHT
            val width = maxOf(box.width + 2 * 1.5.dp.toPx(), height)
            drawRoundRect(
              color = markColor,
              topLeft = Offset(box.center.x - width / 2, box.top + box.height * BADGE_TOP),
              size = Size(width, height),
              cornerRadius = CornerRadius(height / 2),
            )
          }
          shown.ranges.forEachIndexed { i, range ->
            val mark = shown.kept[i]
            val markColor = colors[mark] ?: return@forEachIndexed
            val box = result.getPathForRange(range.first, range.last + 1).getBounds()
            if (marks[mark].level == WordLevel.UNREADABLE) {
              val inset = 1.dp.toPx()
              drawRoundRect(
                color = markColor,
                topLeft = Offset(box.left - inset, box.top),
                size = Size(box.width + 2 * inset, box.height),
                cornerRadius = CornerRadius(2.dp.toPx()),
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
              )
            } else {
              val stroke = 2.dp.toPx()
              val y = box.bottom - stroke
              drawLine(markColor, Offset(box.left, y), Offset(box.right, y), strokeWidth = stroke)
            }
          }
        }.semantics { contentDescription = spoken },
  )
}
