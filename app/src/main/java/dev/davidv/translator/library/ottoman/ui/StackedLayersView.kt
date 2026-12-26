package dev.davidv.translator.library.ottoman.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.translate.PaneSegment
import uniffi.bindings.OtaSentence

/** The text of the highlighted word in one row of the stacked view, for tests; empty when none. */
val OtaHighlightedText = SemanticsPropertyKey<String>("OtaHighlightedText")

private var SemanticsPropertyReceiver.otaHighlightedText by OtaHighlightedText

/** The word of [token] in [sentence]'s Latin (or, with [modern], present-day) text; empty when it shows nothing. */
internal fun layerWord(
  sentence: OtaSentence,
  token: Int,
  modern: Boolean,
): String {
  val text = if (modern) sentence.modern else sentence.latin
  val range = (if (modern) sentence.modernRanges else sentence.latinRanges).firstOrNull { it.token.toInt() == token } ?: return ""
  val start = range.start.toInt().coerceIn(0, text.length)
  return text.substring(start, range.end.toInt().coerceIn(start, text.length))
}

/**
 * Every sentence of an Ottoman page as three rows, for learning and comparing: the original in
 * Arabic script (right to left), the Latin-letter reading and the present-day draft, each under
 * its small layer name. Tapping a word of the Latin or present-day row highlights the same word
 * (the same token) in all three rows, in a filled and underlined style so color is not the only
 * sign, and runs [onWordTap], which opens the meaning card. A sentence that has no Ottoman original
 * shows its text alone. [header], when given, scrolls with the sentences.
 */
@Composable
fun StackedLayersView(
  segments: List<PaneSegment>,
  onWordTap: (segmentId: String, token: Int) -> Unit,
  modifier: Modifier = Modifier,
  header: (@Composable () -> Unit)? = null,
) {
  var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
  var selectedToken by rememberSaveable { mutableStateOf(-1) }
  val colors = MaterialTheme.colorScheme
  val highlight =
    SpanStyle(
      background = colors.secondaryContainer,
      color = colors.onSecondaryContainer,
      fontWeight = FontWeight.Bold,
      textDecoration = TextDecoration.Underline,
    )
  val tap = { id: String, token: Int ->
    selectedId = id
    selectedToken = token
    onWordTap(id, token)
  }
  LazyColumn(modifier.fillMaxWidth().testTag("ota-stacked")) {
    if (header != null) item(key = "ota-stacked-header") { header() }
    items(segments, key = { it.id }) { segment ->
      val token = if (segment.id == selectedId) selectedToken else -1
      StackedSentence(segment, token.takeIf { it >= 0 }, highlight) { tap(segment.id, it) }
    }
  }
}

@Composable
private fun StackedSentence(
  segment: PaneSegment,
  token: Int?,
  highlight: SpanStyle,
  onWord: (Int) -> Unit,
) {
  val ota = segment.ota
  Column(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("ota-stacked-${segment.id}"),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    if (ota == null) {
      Text(segment.source, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
    } else {
      val layers = ota.layers
      val chosen = token?.let { layers?.tokens?.getOrNull(it) }
      val originalRange =
        chosen?.let {
          val start = it.srcStart.toInt()
          val end = it.srcEnd.toInt()
          if (start in 0 until end && end <= ota.original.length) start until end else null
        }
      RowLabel(stringResource(R.string.ota_layer_original))
      OttomanText(
        ota.original,
        ota.originalMarks,
        highlight = originalRange,
        highlightStyle = highlight,
        modifier =
          Modifier
            .fillMaxWidth()
            .semantics { otaHighlightedText = originalRange?.let { ota.original.substring(it.first, it.last + 1) } ?: "" }
            .testTag("ota-stacked-original-${segment.id}"),
      )
      if (layers != null) {
        RowLabel(stringResource(R.string.ota_layer_latin))
        OttomanLatinText(
          layers,
          onWord = onWord,
          highlightToken = token,
          highlightStyle = highlight,
          modifier =
            Modifier
              .fillMaxWidth()
              .semantics { otaHighlightedText = token?.let { layerWord(layers, it, modern = false) } ?: "" }
              .testTag("ota-stacked-latin-${segment.id}"),
        )
        RowLabel(stringResource(R.string.ota_layer_modern))
        OttomanModernText(
          layers,
          onWord = onWord,
          highlightToken = token,
          highlightStyle = highlight,
          modifier = Modifier.fillMaxWidth(),
          textModifier =
            Modifier
              .semantics { otaHighlightedText = token?.let { layerWord(layers, it, modern = true) } ?: "" }
              .testTag("ota-stacked-modern-${segment.id}"),
        )
      }
    }
    HorizontalDivider(Modifier.padding(top = 8.dp))
  }
}

@Composable
private fun RowLabel(text: String) {
  Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
