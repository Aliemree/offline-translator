package dev.davidv.translator.library.scan.editor

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.davidv.translator.R
import kotlinx.coroutines.delay
import uniffi.bindings.ColorMode
import java.io.File

/** Space around the grid's cells. */
private val GRID_PADDING = 12.dp

/** Shorter side, in pixels, a grid thumbnail is decoded to at least. */
private const val THUMBNAIL_MIN_SIDE = 256

/** Wait before a failed thumbnail decode is tried again, so memory freed meanwhile can be used. */
private const val THUMBNAIL_RETRY_MS = 300L

/**
 * A request to scroll the page grid to page [pageId]. Requests compare by identity, so naming the
 * same page again scrolls to it again.
 */
internal class ScrollRequest(
  val pageId: String,
)

/**
 * The thumbnails. Dragging after a long press moves a page among the others while the finger
 * moves (the grid scrolls near its edges), and the new place is stored when the finger lifts.
 */
@Composable
internal fun PageGrid(
  pages: List<EditorPage>,
  selectedId: String?,
  minCell: Dp,
  onSelect: (EditorPage) -> Unit,
  onMove: (String, Int) -> Unit,
  onMoveToFront: (String) -> Unit,
  onMoveToEnd: (String) -> Unit,
  onRetry: (String) -> Unit,
  modifier: Modifier,
  scrollTo: ScrollRequest? = null,
) {
  val gridState = rememberLazyGridState()
  // Each request scrolls once, also when it names the page an earlier request named.
  LaunchedEffect(scrollTo) {
    val request = scrollTo ?: return@LaunchedEffect
    val index = pages.indexOfFirst { it.id == request.pageId }
    if (index >= 0) gridState.scrollToItem(index)
  }
  var dragOrder by remember { mutableStateOf<List<String>?>(null) }
  var draggingId by remember { mutableStateOf<String?>(null) }
  var pointer by remember { mutableStateOf(Offset.Zero) }
  var grab by remember { mutableStateOf(Offset.Zero) }
  // Item offsets are measured from inside the content padding, pointer positions from the grid's edge.
  val paddingPx = with(LocalDensity.current) { GRID_PADDING.toPx() }
  val shown =
    dragOrder?.let { order ->
      val byId = pages.associateBy { it.id }
      order.mapNotNull { byId[it] } + pages.filter { it.id !in order }
    } ?: pages
  val currentShown by rememberUpdatedState(shown)
  val currentOnMove by rememberUpdatedState(onMove)

  /**
   * The cell whose place in the layout holds [position], other than [except] (the lifted cell,
   * drawn under the finger). Layout places are used rather than where cells are drawn, so cells
   * still sliding to a new place are hit where they will settle.
   */
  fun itemAt(
    position: Offset,
    except: String? = null,
  ): LazyGridItemInfo? {
    val inContent = position - Offset(paddingPx, paddingPx)
    return gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
      item.key != except &&
        inContent.x >= item.offset.x &&
        inContent.x < item.offset.x + item.size.width &&
        inContent.y >= item.offset.y &&
        inContent.y < item.offset.y + item.size.height
    }
  }

  fun followPointer() {
    val dragged = draggingId ?: return
    val target = itemAt(pointer, except = dragged) ?: return
    val targetId = target.key as? String ?: return
    if (targetId == dragged) return
    val order = (dragOrder ?: currentShown.map { it.id }).toMutableList()
    val to = order.indexOf(targetId)
    if (to < 0 || !order.remove(dragged)) return
    order.add(to, dragged)
    dragOrder = order
  }

  fun endDrag() {
    val dragged = draggingId
    val order = dragOrder
    draggingId = null
    dragOrder = null
    if (dragged != null && order != null) {
      val index = order.indexOf(dragged)
      if (index >= 0) currentOnMove(dragged, index)
    }
  }

  val edgePx = with(LocalDensity.current) { 64.dp.toPx() }
  LaunchedEffect(draggingId) {
    while (draggingId != null) {
      val height = gridState.layoutInfo.viewportSize.height
      val step =
        when {
          pointer.y < edgePx -> -(edgePx - pointer.y) / 3f
          pointer.y > height - edgePx -> (pointer.y - (height - edgePx)) / 3f
          else -> 0f
        }
      if (step != 0f) {
        gridState.scrollBy(step)
        followPointer()
      }
      delay(16)
    }
  }

  val haptics = LocalHapticFeedback.current
  val moveFront = stringResource(R.string.scan_move_front)
  val moveEnd = stringResource(R.string.scan_move_end)
  LazyVerticalGrid(
    columns = GridCells.Adaptive(minCell),
    state = gridState,
    contentPadding = PaddingValues(GRID_PADDING),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    modifier =
      modifier
        .testTag("editor-grid")
        .pointerInput(Unit) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val item = itemAt(press.position) ?: return@awaitEachGesture
            draggingId = item.key as? String ?: return@awaitEachGesture
            dragOrder = currentShown.map { it.id }
            pointer = press.position
            grab = press.position - Offset(paddingPx, paddingPx) - Offset(item.offset.x.toFloat(), item.offset.y.toFloat())
            press.consume()
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            try {
              // Moves are taken in the initial pass, before the grid's own scrolling sees them,
              // so a long-pressed page follows the finger instead of the grid scrolling.
              while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                  change.consume()
                  break
                }
                pointer += change.positionChange()
                change.consume()
                followPointer()
              }
            } finally {
              endDrag()
            }
          }
        },
  ) {
    itemsIndexed(shown, key = { _, page -> page.id }) { index, page ->
      val dragging = page.id == draggingId
      val itemInfo = if (dragging) gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == page.id } else null
      val lift =
        if (itemInfo != null) {
          pointer - Offset(paddingPx, paddingPx) - grab - Offset(itemInfo.offset.x.toFloat(), itemInfo.offset.y.toFloat())
        } else {
          Offset.Zero
        }
      PageCell(
        page = page,
        number = index + 1,
        selected = page.id == selectedId,
        dragging = dragging,
        onClick = { onSelect(page) },
        onRetry = { onRetry(page.id) },
        actions =
          listOf(
            CustomAccessibilityAction(moveFront) {
              onMoveToFront(page.id)
              true
            },
            CustomAccessibilityAction(moveEnd) {
              onMoveToEnd(page.id)
              true
            },
          ),
        modifier =
          Modifier
            .then(if (dragging) Modifier.zIndex(1f) else Modifier.animateItem())
            .graphicsLayer {
              translationX = lift.x
              translationY = lift.y
              val scale = if (dragging) 1.06f else 1f
              scaleX = scale
              scaleY = scale
              shadowElevation = if (dragging) 12.dp.toPx() else 0f
            }.testTag("editor-page-$index"),
      )
    }
  }
}

@Composable
private fun PageCell(
  page: EditorPage,
  number: Int,
  selected: Boolean,
  dragging: Boolean,
  onClick: () -> Unit,
  onRetry: () -> Unit,
  actions: List<CustomAccessibilityAction>,
  modifier: Modifier,
) {
  val label =
    if (selected) stringResource(R.string.scan_page_selected, number) else stringResource(R.string.scan_page_number, number)
  val status =
    when {
      page.failed -> stringResource(R.string.scan_processing_failed)
      page.findingOutline -> stringResource(R.string.scan_detecting)
      page.processing -> stringResource(R.string.scan_processing)
      page.needsCheck -> stringResource(R.string.scan_check_corners)
      page.spread -> stringResource(R.string.scan_spread_hint)
      else -> stringResource(modeLabel(page.mode))
    }
  val previewLabel = stringResource(R.string.scan_preview)
  val shape = RoundedCornerShape(10.dp)
  // The whole cell is one target; its number, mode and status are read from the description.
  Column(
    modifier
      .clip(shape)
      .clickable(onClickLabel = if (selected) previewLabel else null, role = Role.Button, onClick = onClick)
      .semantics(mergeDescendants = true) {
        contentDescription = label
        stateDescription = status
        this.selected = selected
        customActions = actions
      },
  ) {
    Box(
      Modifier
        .fillMaxWidth()
        .aspectRatio(0.72f)
        .clip(shape)
        .background(MaterialTheme.colorScheme.surfaceVariant)
        .border(
          width = if (selected || dragging) 3.dp else 1.dp,
          color = if (selected || dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
          shape = shape,
        ),
    ) {
      Thumbnail(page.thumbnail, Modifier.fillMaxSize().padding(4.dp))
      if (page.processing) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(Modifier.size(32.dp), color = Color.White, strokeWidth = 3.dp)
        }
      }
      if (selected) {
        Box(
          Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
            .size(28.dp)
            .background(MaterialTheme.colorScheme.primary, CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            painterResource(R.drawable.check_plain),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(18.dp),
          )
        }
      }
      if (page.failed) {
        StatusBanner(
          text = stringResource(R.string.scan_processing_failed),
          container = MaterialTheme.colorScheme.errorContainer,
          content = MaterialTheme.colorScheme.onErrorContainer,
          modifier = Modifier.align(Alignment.BottomCenter),
          trailing = {
            IconButton(onClick = onRetry, modifier = Modifier.size(48.dp).testTag("editor-retry")) {
              Icon(painterResource(R.drawable.refresh), contentDescription = stringResource(R.string.scan_retry))
            }
          },
        )
      } else if (page.needsCheck) {
        StatusBanner(
          text = stringResource(R.string.scan_check_corners),
          container = MaterialTheme.colorScheme.tertiaryContainer,
          content = MaterialTheme.colorScheme.onTertiaryContainer,
          modifier = Modifier.align(Alignment.BottomCenter),
        )
      } else if (page.spread && !page.processing) {
        StatusBanner(
          text = stringResource(R.string.scan_spread_hint),
          container = MaterialTheme.colorScheme.secondaryContainer,
          content = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.align(Alignment.BottomCenter).testTag("editor-spread-${page.id}"),
        )
      }
    }
    Row(
      Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp, end = 4.dp, bottom = 2.dp).clearAndSetSemantics {},
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        "$number",
        style = MaterialTheme.typography.labelLarge,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
      )
      // The page number always shows in full; only the mode label is shortened when space runs out.
      Text(
        stringResource(modeLabel(page.mode)),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.End,
        modifier = Modifier.weight(1f).padding(start = 8.dp),
      )
    }
  }
}

@Composable
private fun StatusBanner(
  text: String,
  container: Color,
  content: Color,
  modifier: Modifier,
  trailing: (@Composable () -> Unit)? = null,
) {
  Row(
    modifier.fillMaxWidth().background(container).padding(start = 8.dp).heightIn(min = 36.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(painterResource(R.drawable.warning), contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
    // The cell's state description already says this, so the banner text is not read twice.
    Text(
      text,
      color = content,
      style = MaterialTheme.typography.labelSmall,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 4.dp).clearAndSetSemantics {},
    )
    trailing?.invoke()
  }
}

/** The image at [file] decoded small enough for a grid cell; blank while it loads or when unreadable. */
@Composable
private fun Thumbnail(
  file: File?,
  modifier: Modifier,
) {
  // The image drawn and the name of its file. A new file (the processed page made again) is
  // loaded while the previous image stays, so the cell never goes blank in between. A new file
  // that cannot be decoded (low memory) is tried once more; if it still fails the cell goes blank
  // rather than keep showing the page as it was before the change.
  val shown by produceState(file?.let { f -> PageThumbnails.cached(f)?.let { f.name to it } }, file?.path) {
    val target = file ?: return@produceState
    val loaded =
      PageThumbnails.cached(target)
        ?: PageThumbnails.load(target, THUMBNAIL_MIN_SIDE)
        ?: delay(THUMBNAIL_RETRY_MS).let { PageThumbnails.load(target, THUMBNAIL_MIN_SIDE) }
    value = loaded?.let { target.name to it }
  }
  shown?.let { (name, bitmap) ->
    Image(
      bitmap.asImageBitmap(),
      contentDescription = null,
      contentScale = ContentScale.Fit,
      modifier = modifier.testTag("editor-thumb:$name"),
    )
  }
}

internal fun modeLabel(mode: ColorMode): Int =
  when (mode) {
    ColorMode.COLOR -> R.string.scan_mode_color
    ColorMode.GRAY -> R.string.scan_mode_gray
    ColorMode.BLACK_WHITE -> R.string.scan_mode_bw
  }
