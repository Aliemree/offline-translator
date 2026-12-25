package dev.davidv.translator.library.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.translate.ViewMode
import kotlin.math.roundToInt

private val DIVIDER_WIDTH = 1.dp

/** Thickness of the divider's touch area across the split line. */
private val HANDLE_TOUCH = 48.dp

/**
 * Space kept between the panels for the handle. The rest of its touch area lies over the edge of
 * the page, never over the pane, so the pane's own controls stay reachable.
 */
private val HANDLE_STRIP = 16.dp

/** Length and thickness of the grip drawn on the split line. */
private val GRIP_LENGTH = 40.dp
private val GRIP_THICKNESS = 6.dp

private const val ID_ORIGINAL = "original"
private const val ID_PANE = "pane"
private const val ID_HANDLE = "handle"

/**
 * The reader's panels: the [original] page and the text [pane], as [mode] chooses.
 *
 * With both panels, a window at least [SIDE_BY_SIDE_MIN_WIDTH_DP] wide or wider than tall shows
 * them side by side, the page at the start with [rowShare] of the width; any other window stacks
 * them, the page on top with [columnShare] of the height. A single panel fills the whole area.
 *
 * When [onShareChange] is given, a handle on the split line moves it: dragged, or adjusted by a
 * screen reader as a slider. Each change is reported with the new share for the arrangement shown
 * (row: true for side by side), clamped to [PaneDisplay.MIN_SHARE]..[PaneDisplay.MAX_SHARE];
 * [onShareCommit] runs when a drag ends, so the caller stores the share once.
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
  rowShare: Float = PaneDisplay.DEFAULT_ROW_SHARE,
  columnShare: Float = PaneDisplay.DEFAULT_COLUMN_SHARE,
  onShareChange: ((row: Boolean, share: Float) -> Unit)? = null,
  onShareCommit: () -> Unit = {},
) {
  BoxWithConstraints(modifier.fillMaxSize()) {
    val row = splitsSideBySide(maxWidth.value, maxHeight.value)
    val showOriginal = mode != ViewMode.PANE
    val showPane = mode != ViewMode.ORIGINAL
    val both = showOriginal && showPane
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    val share =
      PaneDisplay.clampShare(
        if (row) rowShare else columnShare,
        if (row) PaneDisplay.DEFAULT_ROW_SHARE else PaneDisplay.DEFAULT_COLUMN_SHARE,
      )
    val total = if (row) constraints.maxWidth.toFloat() else constraints.maxHeight.toFloat()
    Layout(
      content = {
        Box(
          (if (showOriginal) Modifier.testTag("reader-original") else Modifier)
            .layoutId(ID_ORIGINAL)
            .semantics { isTraversalGroup = true },
        ) {
          original(Modifier.fillMaxSize())
        }
        if (showPane) {
          Box(
            Modifier.layoutId(ID_PANE).testTag("reader-pane").semantics { isTraversalGroup = true }.drawBehind {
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
        if (both && onShareChange != null && total > 0f) {
          SplitHandle(row, share, total, onShareChange, onShareCommit, Modifier.layoutId(ID_HANDLE))
        }
      },
      modifier = Modifier.fillMaxSize().testTag(if (row) "reader-layout-row" else "reader-layout-column"),
    ) { measurables, constraints ->
      val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
      val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
      val handle = measurables.firstOrNull { it.layoutId == ID_HANDLE }
      val strip = if (handle != null) HANDLE_STRIP.roundToPx() else 0
      val originalWidth =
        when {
          !showOriginal -> 0
          both && row -> ((width - strip) * share).roundToInt()
          else -> width
        }
      val originalHeight =
        when {
          !showOriginal -> 0
          both && !row -> ((height - strip) * share).roundToInt()
          else -> height
        }
      val paneWidth = if (both && row) width - originalWidth - strip else width
      val paneHeight = if (both && !row) height - originalHeight - strip else height
      val originalPlaceable = measurables.first { it.layoutId == ID_ORIGINAL }.measure(Constraints.fixed(originalWidth, originalHeight))
      val panePlaceable = measurables.firstOrNull { it.layoutId == ID_PANE }?.measure(Constraints.fixed(paneWidth, paneHeight))
      val touch = HANDLE_TOUCH.roundToPx()
      val handlePlaceable = handle?.measure(if (row) Constraints.fixed(touch, height) else Constraints.fixed(width, touch))
      layout(width, height) {
        originalPlaceable.placeRelative(0, 0)
        when {
          panePlaceable == null -> Unit
          both && row -> panePlaceable.placeRelative(originalWidth + strip, 0)
          both -> panePlaceable.placeRelative(0, originalHeight + strip)
          else -> panePlaceable.placeRelative(0, 0)
        }
        // The handle ends where the pane starts: the strip plus the edge of the page.
        handlePlaceable?.let {
          if (row) it.placeRelative(originalWidth + strip - touch, 0) else it.placeRelative(0, originalHeight + strip - touch)
        }
      }
    }
  }
}

/**
 * The handle on the split line: a grip in a 48 dp band across the line. A drag moves the line; a
 * screen reader sees a slider named "Bölme çizgisi" whose value is the page's share.
 */
@Composable
private fun SplitHandle(
  row: Boolean,
  share: Float,
  totalPx: Float,
  onShareChange: (row: Boolean, share: Float) -> Unit,
  onShareCommit: () -> Unit,
  modifier: Modifier,
) {
  val currentShare by rememberUpdatedState(share)
  val currentChange by rememberUpdatedState(onShareChange)
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val label = stringResource(R.string.reader_split_handle)
  // The panels share the size left after the strip between them.
  val span = totalPx - with(LocalDensity.current) { HANDLE_STRIP.toPx() }
  val drag = remember { SplitDrag() }
  val state =
    rememberDraggableState { delta ->
      // In a right-to-left layout the page sits on the right, so a drag to the left widens it.
      val towardPane = if (row && rtl) -delta else delta
      currentChange(row, drag.move(towardPane, span))
    }
  Box(
    modifier
      .testTag("reader-split-handle")
      .draggable(
        state,
        if (row) Orientation.Horizontal else Orientation.Vertical,
        onDragStarted = { drag.start(currentShare) },
        onDragStopped = { onShareCommit() },
      )
      .semantics {
        contentDescription = label
        progressBarRangeInfo = ProgressBarRangeInfo(share, PaneDisplay.MIN_SHARE..PaneDisplay.MAX_SHARE, steps = 9)
        setProgress { target ->
          currentChange(row, PaneDisplay.clampShare(target, currentShare))
          onShareCommit()
          true
        }
      },
    // The grip sits in the strip between the panels, at the end of the touch area.
    contentAlignment = if (row) Alignment.CenterEnd else Alignment.BottomCenter,
  ) {
    Box(
      Modifier
        .padding(
          if (row) {
            PaddingValues(
              end = (HANDLE_STRIP - GRIP_THICKNESS) / 2,
            )
          } else {
            PaddingValues(bottom = (HANDLE_STRIP - GRIP_THICKNESS) / 2)
          },
        )
        .size(if (row) GRIP_THICKNESS else GRIP_LENGTH, if (row) GRIP_LENGTH else GRIP_THICKNESS)
        .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(GRIP_THICKNESS / 2)),
    )
  }
}

/**
 * The share a drag of the split line gives. It adds every movement to the share it holds since
 * [start], not to the share last drawn, so several movements within one frame all count and the
 * line stays under the finger.
 */
internal class SplitDrag {
  private var share = PaneDisplay.DEFAULT_ROW_SHARE

  /** Starts a drag from the share on screen. */
  fun start(current: Float) {
    share = current
  }

  /** Moves the line [deltaPx] toward the pane over panels [spanPx] long and returns the new share. */
  fun move(
    deltaPx: Float,
    spanPx: Float,
  ): Float {
    if (spanPx > 0f) share = (share + deltaPx / spanPx).coerceIn(PaneDisplay.MIN_SHARE, PaneDisplay.MAX_SHARE)
    return share
  }
}
