package dev.davidv.translator.library.scan.editor

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.R
import dev.davidv.translator.library.scan.capture.CaptureMessage
import dev.davidv.translator.library.scan.capture.PreviewImage
import dev.davidv.translator.library.scan.capture.loadPreview
import dev.davidv.translator.library.scan.capture.scaled
import dev.davidv.translator.ui.components.QuadEditorCanvas
import dev.davidv.translator.ui.components.offsetsToQuad
import dev.davidv.translator.ui.components.quadToOffsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uniffi.bindings.ColorMode
import java.io.File

/** Shorter side, in pixels, a grid thumbnail is decoded to at least. */
private const val THUMBNAIL_MIN_SIDE = 256

/** Share of an image's sides a missing outline starts inside the edges when cropping. */
private const val CROP_INSET = 0.05f

/**
 * The pages of scan session [sessionId] as a grid, in order, with the selected page's actions:
 * Rotate, Crop, Mode, Adjust, Retake and Delete. A long press and drag moves a page; TalkBack
 * offers "Move to front" and "Move to end" on each page instead. A tap selects a page and a tap on
 * the selected page opens it full screen ([onPreview]). Delete hides the page with an "Undo" bar
 * for five seconds before it is gone.
 *
 * "+ Capture" ([onAddCapture]) and "+ Gallery" ([onAddGallery]) add pages through the scanner,
 * [onRecapture] opens the scanner to take a page again in place, and "Make PDF" ([onExport]) is
 * shown only when an export is given.
 *
 * A phone in portrait shows the grid over the action bar; a wider window (landscape, or at least
 * 840 dp) puts the actions in a panel beside the grid.
 */
@Composable
fun PageEditorScreen(
  sessionId: String,
  onAddCapture: () -> Unit,
  onAddGallery: () -> Unit,
  onExport: (() -> Unit)?,
  onRecapture: (pageId: String) -> Unit = {},
  onPreview: (pageId: String) -> Unit = {},
  onBack: () -> Unit = {},
) {
  PageEditorScreen(
    viewModel = viewModel(key = "page-editor-$sessionId", factory = PageEditorViewModel.factory(sessionId)),
    onAddCapture = onAddCapture,
    onAddGallery = onAddGallery,
    onExport = onExport,
    onRecapture = onRecapture,
    onPreview = onPreview,
    onBack = onBack,
  )
}

@Composable
internal fun PageEditorScreen(
  viewModel: PageEditorViewModel,
  onAddCapture: () -> Unit,
  onAddGallery: () -> Unit,
  onExport: (() -> Unit)?,
  onRecapture: (pageId: String) -> Unit,
  onPreview: (pageId: String) -> Unit,
  onBack: () -> Unit,
) {
  val pages by viewModel.pages.collectAsStateWithLifecycle()
  val pendingDelete by viewModel.pendingDelete.collectAsStateWithLifecycle()
  val message by viewModel.message.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }

  var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
  var cropId by rememberSaveable { mutableStateOf<String?>(null) }
  var adjustId by rememberSaveable { mutableStateOf<String?>(null) }
  val selected = pages.firstOrNull { it.id == selectedId } ?: pages.firstOrNull()

  val currentRecapture by rememberUpdatedState(onRecapture)
  LaunchedEffect(viewModel) { viewModel.recaptureRequests.collect { currentRecapture(it) } }

  val deletedText = stringResource(R.string.scan_page_deleted)
  val undoText = stringResource(R.string.scan_undo)
  LaunchedEffect(pendingDelete) {
    // The bar stays while the delete can be undone; it closes when the delete is committed.
    if (pendingDelete == null) return@LaunchedEffect
    val result = snackbar.showSnackbar(deletedText, actionLabel = undoText, duration = SnackbarDuration.Indefinite)
    if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete()
  }
  val noSpace = stringResource(R.string.scan_no_space)
  val writeFailed = stringResource(R.string.scan_write_failed)
  LaunchedEffect(message) {
    val shown = message ?: return@LaunchedEffect
    viewModel.messageShown()
    snackbar.showSnackbar(if (shown == CaptureMessage.NO_SPACE) noSpace else writeFailed, withDismissAction = true)
  }

  BoxWithConstraints(Modifier.fillMaxSize()) {
    // Beside the grid the actions need the height, so the add buttons move into the top bar.
    val wide = maxWidth > maxHeight || maxWidth >= 840.dp
    Scaffold(
      topBar = {
        EditorTopBar(
          count = pages.size,
          onBack = onBack,
          onExport = onExport?.takeIf { pages.isNotEmpty() },
          addButtons = if (wide) ({ AddButtons(onAddCapture, onAddGallery) }) else null,
        )
      },
      snackbarHost = { SnackbarHost(snackbar, Modifier.testTag("editor-snackbar")) },
    ) { padding ->
      BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val panelWidth = if (maxWidth >= 900.dp) 300.dp else 248.dp
        val minCell = if (maxWidth >= 600.dp) 150.dp else 112.dp
        val actions: @Composable (Modifier, Boolean) -> Unit = { modifier, vertical ->
          PageActions(
            page = selected,
            vertical = vertical,
            onRotate = { selected?.let { viewModel.rotate(it.id) } },
            onCrop = { cropId = selected?.id },
            onMode = { mode -> selected?.let { viewModel.setMode(it.id, mode) } },
            onAdjust = { adjustId = selected?.id },
            onRecapture = { selected?.let { viewModel.recapture(it.id) } },
            onDelete = { selected?.let { viewModel.delete(it.id) } },
            modifier = modifier,
          )
        }
        val grid: @Composable (Modifier) -> Unit = { modifier ->
          if (pages.isEmpty()) {
            Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
              Text(
                stringResource(R.string.scan_editor_empty),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("editor-empty"),
              )
            }
          } else {
            PageGrid(
              pages = pages,
              selectedId = selected?.id,
              minCell = minCell,
              onSelect = { page -> if (page.id == selected?.id) onPreview(page.id) else selectedId = page.id },
              onMove = viewModel::move,
              onMoveToFront = viewModel::moveToFront,
              onMoveToEnd = viewModel::moveToEnd,
              onRetry = viewModel::retry,
              modifier = modifier,
            )
          }
        }
        if (wide) {
          Row(Modifier.fillMaxSize()) {
            grid(Modifier.weight(1f).fillMaxHeight())
            Surface(tonalElevation = 2.dp, modifier = Modifier.width(panelWidth).fillMaxHeight()) {
              BoxWithConstraints(Modifier.fillMaxSize()) {
                // A phone in landscape has no room for six rows; the actions then wrap in rows of three.
                val tall = maxHeight >= 320.dp
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 8.dp)) {
                  actions(Modifier.fillMaxWidth(), tall)
                }
              }
            }
          }
        } else {
          Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
              AddButtons(onAddCapture, onAddGallery)
            }
            grid(Modifier.weight(1f).fillMaxWidth())
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
              actions(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), false)
            }
          }
        }
      }
    }

    pages.firstOrNull { it.id == cropId }?.let { page ->
      CropOverlay(
        page = page,
        onSave = { quad ->
          viewModel.setQuad(page.id, quad)
          cropId = null
        },
        onCancel = { cropId = null },
      )
    }
    pages.firstOrNull { it.id == adjustId }?.let { page ->
      FilterSheet(
        pageNumber = page.index + 1,
        params = page.filters,
        onChange = { viewModel.setFilters(page.id, it) },
        onDismiss = { adjustId = null },
      )
    }
  }
}

@Composable
private fun EditorTopBar(
  count: Int,
  onBack: () -> Unit,
  onExport: (() -> Unit)?,
  addButtons: (@Composable () -> Unit)?,
) {
  Surface(tonalElevation = 1.dp) {
    Row(
      Modifier
        .fillMaxWidth()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .heightIn(min = 64.dp)
        .padding(end = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onBack, modifier = Modifier.size(48.dp).testTag("editor-back")) {
        Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
      }
      Text(
        stringResource(R.string.scan_pages_title, count),
        style = MaterialTheme.typography.titleLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).semantics { heading() }.testTag("editor-title"),
      )
      addButtons?.let {
        it()
        Spacer(Modifier.width(8.dp))
      }
      if (onExport != null) {
        Button(onClick = onExport, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-make-pdf")) {
          Text(stringResource(R.string.scan_make_pdf), maxLines = 1)
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddButtons(
  onAddCapture: () -> Unit,
  onAddGallery: () -> Unit,
) {
  val capture: @Composable (Modifier) -> Unit = { modifier ->
    OutlinedButton(onClick = onAddCapture, modifier = modifier.heightIn(min = 48.dp).testTag("editor-add-capture")) {
      Icon(painterResource(R.drawable.photo_camera), contentDescription = null, modifier = Modifier.size(20.dp))
      Text(stringResource(R.string.scan_add_capture), modifier = Modifier.padding(start = 8.dp))
    }
  }
  val gallery: @Composable (Modifier) -> Unit = { modifier ->
    OutlinedButton(onClick = onAddGallery, modifier = modifier.heightIn(min = 48.dp).testTag("editor-add-gallery")) {
      Icon(painterResource(R.drawable.photo_library), contentDescription = null, modifier = Modifier.size(20.dp))
      Text(stringResource(R.string.scan_add_gallery), modifier = Modifier.padding(start = 8.dp))
    }
  }
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    capture(Modifier)
    gallery(Modifier)
  }
}

/**
 * The thumbnails. Dragging after a long press moves a page among the others while the finger
 * moves (the grid scrolls near its edges), and the new place is stored when the finger lifts.
 */
@Composable
private fun PageGrid(
  pages: List<EditorPage>,
  selectedId: String?,
  minCell: androidx.compose.ui.unit.Dp,
  onSelect: (EditorPage) -> Unit,
  onMove: (String, Int) -> Unit,
  onMoveToFront: (String) -> Unit,
  onMoveToEnd: (String) -> Unit,
  onRetry: (String) -> Unit,
  modifier: Modifier,
) {
  val gridState = rememberLazyGridState()
  var dragOrder by remember { mutableStateOf<List<String>?>(null) }
  var draggingId by remember { mutableStateOf<String?>(null) }
  var pointer by remember { mutableStateOf(Offset.Zero) }
  var grab by remember { mutableStateOf(Offset.Zero) }
  val shown =
    dragOrder?.let { order ->
      val byId = pages.associateBy { it.id }
      order.mapNotNull { byId[it] } + pages.filter { it.id !in order }
    } ?: pages
  val currentShown by rememberUpdatedState(shown)
  val currentOnMove by rememberUpdatedState(onMove)

  fun itemAt(position: Offset): LazyGridItemInfo? =
    gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
      position.x >= item.offset.x &&
        position.x < item.offset.x + item.size.width &&
        position.y >= item.offset.y &&
        position.y < item.offset.y + item.size.height
    }

  fun followPointer() {
    val dragged = draggingId ?: return
    val target = itemAt(pointer) ?: return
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
    contentPadding = PaddingValues(12.dp),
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
            grab = press.position - Offset(item.offset.x.toFloat(), item.offset.y.toFloat())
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
          pointer - grab - Offset(itemInfo.offset.x.toFloat(), itemInfo.offset.y.toFloat())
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
      page.processing -> stringResource(R.string.scan_processing)
      page.needsCheck -> stringResource(R.string.scan_check_corners)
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
  val bitmap by produceState<Bitmap?>(null, file?.path) {
    value = file?.let { withContext(Dispatchers.IO) { decodePageSmooth(it, THUMBNAIL_MIN_SIDE) } }
  }
  bitmap?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier) }
}

internal fun modeLabel(mode: ColorMode): Int =
  when (mode) {
    ColorMode.COLOR -> R.string.scan_mode_color
    ColorMode.GRAY -> R.string.scan_mode_gray
    ColorMode.BLACK_WHITE -> R.string.scan_mode_bw
  }

/**
 * The selected page's actions: a wrapping bar of labelled buttons under the grid, or a column of
 * full-width buttons in the side panel ([vertical]). They act on [page] and are disabled without one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PageActions(
  page: EditorPage?,
  vertical: Boolean,
  onRotate: () -> Unit,
  onCrop: () -> Unit,
  onMode: (ColorMode) -> Unit,
  onAdjust: () -> Unit,
  onRecapture: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier,
) {
  val enabled = page != null
  var modeMenu by remember { mutableStateOf(false) }
  val title = page?.let { stringResource(R.string.scan_editor_actions, it.index + 1) }.orEmpty()
  val items: List<@Composable (Modifier) -> Unit> =
    listOf(
      { m -> ActionButton(R.drawable.rotate_right, R.string.scan_rotate, enabled, vertical, onRotate, m.testTag("editor-rotate")) },
      { m -> ActionButton(R.drawable.crop, R.string.scan_crop, enabled, vertical, onCrop, m.testTag("editor-crop")) },
      { m ->
        Box(m) {
          ActionButton(R.drawable.contrast, R.string.scan_mode, enabled, vertical, {
            modeMenu = true
          }, Modifier.fillMaxWidth().testTag("editor-mode"))
          DropdownMenu(expanded = modeMenu && page != null, onDismissRequest = { modeMenu = false }) {
            Text(
              page?.let { stringResource(R.string.scan_mode_title, it.index + 1) }.orEmpty(),
              style = MaterialTheme.typography.labelLarge,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ColorMode.entries.forEach { mode ->
              val chosen = page?.mode == mode
              DropdownMenuItem(
                text = { Text(stringResource(modeLabel(mode))) },
                leadingIcon = {
                  if (chosen) Icon(painterResource(R.drawable.check_plain), contentDescription = null) else Box(Modifier.size(24.dp))
                },
                onClick = {
                  modeMenu = false
                  onMode(mode)
                },
                modifier =
                  Modifier
                    .heightIn(min = 48.dp)
                    .semantics { selected = chosen }
                    .testTag("editor-mode-${mode.name}"),
              )
            }
          }
        }
      },
      { m -> ActionButton(R.drawable.tune, R.string.scan_adjust, enabled, vertical, onAdjust, m.testTag("editor-adjust")) },
      {
          m ->
        ActionButton(R.drawable.photo_camera, R.string.scan_recapture, enabled, vertical, onRecapture, m.testTag("editor-recapture"))
      },
      { m -> ActionButton(R.drawable.delete, R.string.scan_delete, enabled, vertical, onDelete, m.testTag("editor-delete")) },
    )
  if (vertical) {
    Column(modifier.semantics { contentDescription = title }) {
      items.forEach { it(Modifier.fillMaxWidth()) }
    }
  } else {
    BoxWithConstraints(modifier) {
      val perRow = if (maxWidth >= 480.dp) 6 else 3
      FlowRow(
        Modifier.fillMaxWidth().semantics { contentDescription = title },
        maxItemsInEachRow = perRow,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        items.forEach { it(Modifier.weight(1f)) }
      }
    }
  }
}

@Composable
private fun ActionButton(
  icon: Int,
  label: Int,
  enabled: Boolean,
  vertical: Boolean,
  onClick: () -> Unit,
  modifier: Modifier,
) {
  val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
  val clickable =
    modifier
      .heightIn(min = if (vertical) 48.dp else 64.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
  if (vertical) {
    Row(clickable.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(icon), contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
      Text(stringResource(label), color = color, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
    }
  } else {
    Column(
      clickable.padding(vertical = 6.dp, horizontal = 2.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      Icon(painterResource(icon), contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
      Text(
        stringResource(label),
        color = color,
        style = MaterialTheme.typography.labelMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 2.dp),
      )
    }
  }
}

/**
 * Full-screen corner editor for [page]'s outline on a copy of its original of at most 1600 pixels;
 * "Save" keeps the corners mapped back to original pixels. Without a stored outline the corners
 * start just inside the image edges.
 */
@Composable
private fun CropOverlay(
  page: EditorPage,
  onSave: (uniffi.translator_align.DocumentQuad) -> Unit,
  onCancel: () -> Unit,
) {
  BackHandler(onBack = onCancel)
  var failed by remember(page.id) { mutableStateOf(false) }
  val preview by produceState<PreviewImage?>(null, page.original?.path) {
    value = page.original?.let { withContext(Dispatchers.IO) { loadPreview(it) } }
    failed = value == null
  }
  var corners by remember(page.id) { mutableStateOf<List<Offset>?>(null) }
  Surface(Modifier.fillMaxSize().testTag("editor-crop-overlay"), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
      Text(
        stringResource(R.string.scan_crop_title, page.index + 1),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(16.dp).semantics { heading() },
      )
      Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
        val loaded = preview
        when {
          loaded != null -> {
            val size = IntSize(loaded.bitmap.width, loaded.bitmap.height)
            val start =
              page.quad?.scaled(loaded.scale)?.let(::quadToOffsets)
                ?: listOf(
                  Offset(size.width * CROP_INSET, size.height * CROP_INSET),
                  Offset(size.width * (1 - CROP_INSET), size.height * CROP_INSET),
                  Offset(size.width * (1 - CROP_INSET), size.height * (1 - CROP_INSET)),
                  Offset(size.width * CROP_INSET, size.height * (1 - CROP_INSET)),
                )
            QuadEditorCanvas(
              image = loaded.image,
              originalBitmap = loaded.bitmap,
              imageSize = size,
              corners = corners ?: start,
              onCornersChange = { corners = it },
              detectQuad = { null },
              onDetectingChange = {},
              modifier = Modifier.fillMaxSize().testTag("editor-crop-canvas"),
            )
          }
          failed ->
            Text(
              stringResource(R.string.scan_preview_unavailable),
              color = Color.White,
              textAlign = TextAlign.Center,
              modifier = Modifier.padding(24.dp),
            )
          else -> CircularProgressIndicator()
        }
      }
      Row(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
      ) {
        OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 96.dp).testTag("editor-crop-cancel")) {
          Text(stringResource(R.string.common_cancel))
        }
        Button(
          onClick = {
            val loaded = preview
            val edited = corners
            if (loaded == null || edited == null) {
              onCancel()
            } else {
              offsetsToQuad(edited.map { Offset(it.x / loaded.scale, it.y / loaded.scale) })?.let(onSave) ?: onCancel()
            }
          },
          modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 96.dp).testTag("editor-crop-save"),
        ) { Text(stringResource(R.string.common_save)) }
      }
    }
  }
}
