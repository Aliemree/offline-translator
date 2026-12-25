package dev.davidv.translator.library.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.library.translate.ViewMode
import kotlin.math.roundToInt

/** Share of the width the page takes beside the pane. */
private const val ROW_ORIGINAL_SHARE = 0.5f

/** Share of the height the page takes above the pane. */
private const val COLUMN_ORIGINAL_SHARE = 0.55f

private val DIVIDER_WIDTH = 1.dp

/**
 * The reader's panels: the [original] page and the text [pane], as [mode] chooses.
 *
 * With both panels, a window at least [SIDE_BY_SIDE_MIN_WIDTH_DP] wide or wider than tall shows
 * them side by side (page at the start, half the width each); any other window stacks them, the
 * page on top with 55 % of the height. A single panel fills the whole area.
 *
 * The page is always the first child and is never removed, only given a zero size while hidden,
 * so its zoom and scroll position survive switching modes and rotating between the two
 * arrangements. A zero-size page composes no page content, so it renders nothing.
 *
 * Each panel is a traversal group, so a screen reader reads the whole page panel before the text
 * panel instead of going across both panels line by line.
 */
@Composable
fun ReaderLayout(
  mode: ViewMode,
  original: @Composable (Modifier) -> Unit,
  pane: @Composable (Modifier) -> Unit,
  modifier: Modifier = Modifier,
) {
  BoxWithConstraints(modifier.fillMaxSize()) {
    val row = splitsSideBySide(maxWidth.value, maxHeight.value)
    val showOriginal = mode != ViewMode.PANE
    val showPane = mode != ViewMode.ORIGINAL
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    Layout(
      content = {
        Box((if (showOriginal) Modifier.testTag("reader-original") else Modifier).semantics { isTraversalGroup = true }) {
          original(Modifier.fillMaxSize())
        }
        if (showPane) {
          Box(
            Modifier.testTag("reader-pane").semantics { isTraversalGroup = true }.drawBehind {
              if (!showOriginal) return@drawBehind
              val stroke = DIVIDER_WIDTH.toPx()
              if (row) {
                val x = if (layoutDirection == LayoutDirection.Ltr) stroke / 2f else size.width - stroke / 2f
                drawLine(dividerColor, Offset(x, 0f), Offset(x, size.height), stroke)
              } else {
                drawLine(dividerColor, Offset(0f, stroke / 2f), Offset(size.width, stroke / 2f), stroke)
              }
            },
          ) {
            pane(Modifier.fillMaxSize())
          }
        }
      },
      modifier = Modifier.fillMaxSize().testTag(if (row) "reader-layout-row" else "reader-layout-column"),
    ) { measurables, constraints ->
      val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
      val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
      val both = showOriginal && showPane
      val originalWidth =
        when {
          !showOriginal -> 0
          both && row -> (width * ROW_ORIGINAL_SHARE).roundToInt()
          else -> width
        }
      val originalHeight =
        when {
          !showOriginal -> 0
          both && !row -> (height * COLUMN_ORIGINAL_SHARE).roundToInt()
          else -> height
        }
      val paneWidth = if (both && row) width - originalWidth else width
      val paneHeight = if (both && !row) height - originalHeight else height
      val originalPlaceable = measurables[0].measure(Constraints.fixed(originalWidth, originalHeight))
      val panePlaceable = measurables.getOrNull(1)?.measure(Constraints.fixed(paneWidth, paneHeight))
      layout(width, height) {
        originalPlaceable.placeRelative(0, 0)
        when {
          panePlaceable == null -> Unit
          both && row -> panePlaceable.placeRelative(originalWidth, 0)
          both -> panePlaceable.placeRelative(0, originalHeight)
          else -> panePlaceable.placeRelative(0, 0)
        }
      }
    }
  }
}
