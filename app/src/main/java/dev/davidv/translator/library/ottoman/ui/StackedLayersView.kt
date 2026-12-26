package dev.davidv.translator.library.ottoman.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import dev.davidv.translator.library.reader.NarrationActiveKey
import dev.davidv.translator.library.reader.OwnScrolls
import dev.davidv.translator.library.reader.PENDING_NARRATION_ALPHA
import dev.davidv.translator.library.translate.PaneSegment
import kotlinx.coroutines.flow.distinctUntilChanged
import uniffi.bindings.OtaSentence

/** The text of the highlighted word in one row of the stacked view, for tests; empty when none. */
val OtaHighlightedText = SemanticsPropertyKey<String>("OtaHighlightedText")

private var SemanticsPropertyReceiver.otaHighlightedText by OtaHighlightedText

private var SemanticsPropertyReceiver.narrationActive by NarrationActiveKey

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
 *
 * [narratedId] is the sentence narration reads: it is filled in the tertiary container color, or,
 * while [narrationPreparing], in a fainter tone, and carries [NarrationActiveKey], as in the
 * sentence list. [followId] is brought into view whenever it changes, so the reader sees the
 * sentence being read; pass it only while the reader follows narration. [onUserScroll] runs when
 * the user scrolls the sentences, which is how following stops.
 */
@Composable
fun StackedLayersView(
  segments: List<PaneSegment>,
  onWordTap: (segmentId: String, token: Int) -> Unit,
  modifier: Modifier = Modifier,
  header: (@Composable () -> Unit)? = null,
  narratedId: String? = null,
  narrationPreparing: Boolean = false,
  followId: String? = null,
  onUserScroll: () -> Unit = {},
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
  val listState = rememberLazyListState()
  val ownScrolls = remember { OwnScrolls() }
  val headerItems = if (header != null) 1 else 0
  LaunchedEffect(followId, segments) {
    val index = segments.indexOfFirst { it.id == followId }
    if (index >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == index + headerItems }) {
      ownScrolls.run { listState.animateScrollToItem(index + headerItems) }
    }
  }
  val userScroll by rememberUpdatedState(onUserScroll)
  LaunchedEffect(listState) {
    snapshotFlow { listState.isScrollInProgress && ownScrolls.idle }
      .distinctUntilChanged()
      .collect { if (it) userScroll() }
  }
  LazyColumn(modifier.fillMaxWidth().testTag("ota-stacked"), state = listState) {
    if (header != null) item(key = "ota-stacked-header") { header() }
    items(segments, key = { it.id }) { segment ->
      val token = if (segment.id == selectedId) selectedToken else -1
      val narration =
        when {
          segment.id != narratedId -> null
          narrationPreparing -> StackedNarration.PREPARING
          else -> StackedNarration.HEARD
        }
      StackedSentence(segment, token.takeIf { it >= 0 }, highlight, narration) { tap(segment.id, it) }
    }
  }
}

/** How narration marks a sentence of the stacked view. */
private enum class StackedNarration { PREPARING, HEARD }

@Composable
private fun StackedSentence(
  segment: PaneSegment,
  token: Int?,
  highlight: SpanStyle,
  narration: StackedNarration?,
  onWord: (Int) -> Unit,
) {
  val ota = segment.ota
  val colors = MaterialTheme.colorScheme
  val background =
    when (narration) {
      StackedNarration.HEARD -> colors.tertiaryContainer
      StackedNarration.PREPARING -> colors.tertiaryContainer.copy(alpha = PENDING_NARRATION_ALPHA)
      null -> Color.Transparent
    }
  Column(
    Modifier
      .fillMaxWidth()
      .padding(horizontal = 8.dp)
      .background(background, RoundedCornerShape(8.dp))
      .padding(horizontal = 8.dp, vertical = 8.dp)
      .semantics { if (narration != null) narrationActive = narration == StackedNarration.HEARD }
      .testTag("ota-stacked-${segment.id}"),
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
