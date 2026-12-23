package dev.davidv.translator.library.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult

/** One sentence of a flowing pane paragraph: its id, its text and where it lies in [node]. */
internal data class FlowSentence(
  val id: String,
  val text: String,
  val node: SemanticsNode,
  val range: IntRange,
)

/** Every sentence of the flowing paragraphs on screen, from top to bottom. */
internal fun SemanticsNodeInteractionsProvider.flowSentences(): List<FlowSentence> =
  onAllNodes(SemanticsMatcher.keyIsDefined(PaneSentenceRanges), useUnmergedTree = true)
    .fetchSemanticsNodes()
    .sortedBy { it.boundsInRoot.top }
    .flatMap { node ->
      val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
      node.config[PaneSentenceRanges].map { (id, range) -> FlowSentence(id, text.substring(range), node, range) }
    }

/** The flowing sentence [id]; fails when it is not on screen. */
internal fun SemanticsNodeInteractionsProvider.flowSentence(id: String): FlowSentence =
  flowSentences().firstOrNull { it.id == id } ?: throw AssertionError("no flowing sentence $id in ${flowSentences().map { it.id }}")

/** The text layout of the paragraph that holds [sentence]. */
internal fun FlowSentence.layout(): TextLayoutResult {
  val results = mutableListOf<TextLayoutResult>()
  node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
  return results.single()
}

/** Centre of the first character of [sentence], relative to its paragraph node. */
private fun FlowSentence.firstCharacterCentre(): Offset = layout().getBoundingBox(range.first).center

private fun SemanticsNodeInteractionsProvider.paragraphOf(sentence: FlowSentence): SemanticsNodeInteraction =
  onNode(SemanticsMatcher("paragraph of ${sentence.id}") { it.id == sentence.node.id }, useUnmergedTree = true)

/** Taps the flowing sentence [id] on its first character. */
internal fun SemanticsNodeInteractionsProvider.clickFlowSentence(id: String) {
  val sentence = flowSentence(id)
  val position = sentence.firstCharacterCentre()
  paragraphOf(sentence).performTouchInput { click(position) }
}

/** Long-presses the flowing sentence [id] on its first character. */
internal fun SemanticsNodeInteractionsProvider.longClickFlowSentence(id: String) {
  val sentence = flowSentence(id)
  val position = sentence.firstCharacterCentre()
  paragraphOf(sentence).performTouchInput { longClick(position) }
}
