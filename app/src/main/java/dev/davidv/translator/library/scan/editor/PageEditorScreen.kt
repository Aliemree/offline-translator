package dev.davidv.translator.library.scan.editor

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.R
import dev.davidv.translator.library.scan.capture.CaptureMessage
import kotlinx.coroutines.launch
import uniffi.bindings.ColorMode

/**
 * The pages of scan session [sessionId] as a grid, in order, with the selected page's actions:
 * Rotate, Crop, Mode, Adjust, Retake and Delete. A long press and drag moves a page; TalkBack
 * offers "Move to front" and "Move to end" on each page instead. A tap selects a page and a tap on
 * the selected page opens it full screen ([onPreview]). The first page is selected when the editor
 * opens; after a delete no page is selected until the user taps one, so a repeated tap on Delete
 * never deletes a page the user did not choose. Delete hides the page with an "Undo" bar for five
 * seconds before it is gone; deletes within that time are undone together.
 *
 * "+ Capture" ([onAddCapture]) and "+ Gallery" ([onAddGallery]) add pages through the scanner,
 * [onRecapture] opens the scanner to take a page again in place, and "Make PDF" ([onExport]) is
 * shown only when an export is given. [notice] is a message the scanner brought back (for example
 * images of a pick that were not added); it is shown once, then [onNoticeShown] is called.
 *
 * A phone in portrait shows the grid over the action bar; a wider window (landscape, or at least
 * 840 dp) puts the actions in a panel beside the grid. Messages and the undo bar are kept clear of
 * the actions in both layouts.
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
  notice: String? = null,
  onNoticeShown: () -> Unit = {},
) {
  PageEditorScreen(
    viewModel = viewModel(key = "page-editor-$sessionId", factory = PageEditorViewModel.factory(sessionId)),
    onAddCapture = onAddCapture,
    onAddGallery = onAddGallery,
    onExport = onExport,
    onRecapture = onRecapture,
    onPreview = onPreview,
    onBack = onBack,
    notice = notice,
    onNoticeShown = onNoticeShown,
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
  notice: String? = null,
  onNoticeShown: () -> Unit = {},
) {
  val pages by viewModel.pages.collectAsStateWithLifecycle()
  val pendingDeletes by viewModel.pendingDeletes.collectAsStateWithLifecycle()
  val message by viewModel.message.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }

  var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
  var firstSelected by rememberSaveable { mutableStateOf(false) }
  var cropId by rememberSaveable { mutableStateOf<String?>(null) }
  var adjustId by rememberSaveable { mutableStateOf<String?>(null) }
  LaunchedEffect(pages.isNotEmpty()) {
    if (!firstSelected && pages.isNotEmpty()) {
      selectedId = pages.first().id
      firstSelected = true
    }
  }
  val selected = pages.firstOrNull { it.id == selectedId }

  val currentRecapture by rememberUpdatedState(onRecapture)
  LaunchedEffect(viewModel) { viewModel.recaptureRequests.collect { currentRecapture(it) } }

  val deletedCount = pendingDeletes.size
  val deletedText =
    if (deletedCount > 1) {
      pluralStringResource(R.plurals.scan_pages_deleted, deletedCount, deletedCount)
    } else {
      stringResource(R.string.scan_page_deleted)
    }
  val undoText = stringResource(R.string.scan_undo)
  LaunchedEffect(pendingDeletes) {
    // The bar stays while the deletes can be undone; it closes when they are committed. A message
    // already showing is closed, so the bar is never queued behind it.
    if (pendingDeletes.isEmpty()) return@LaunchedEffect
    snackbar.currentSnackbarData?.dismiss()
    val result = snackbar.showSnackbar(deletedText, actionLabel = undoText, duration = SnackbarDuration.Indefinite)
    if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete()
  }
  val noSpace = stringResource(R.string.scan_no_space)
  val writeFailed = stringResource(R.string.scan_write_failed)
  // Shown in the screen's scope: marking a message shown restarts these effects, which must not
  // close the bar they just opened.
  val messageScope = rememberCoroutineScope()
  LaunchedEffect(message) {
    val shown = message ?: return@LaunchedEffect
    messageScope.launch { snackbar.showSnackbar(if (shown == CaptureMessage.NO_SPACE) noSpace else writeFailed, withDismissAction = true) }
    viewModel.messageShown()
  }
  val currentNoticeShown by rememberUpdatedState(onNoticeShown)
  LaunchedEffect(notice) {
    val shown = notice ?: return@LaunchedEffect
    messageScope.launch { snackbar.showSnackbar(shown, withDismissAction = true, duration = SnackbarDuration.Long) }
    currentNoticeShown()
  }

  val overlayOpen = pages.any { it.id == cropId }
  var actionBarHeight by remember { mutableStateOf(0) }
  // Both in root coordinates: the editor's bounds and the side panel's, to keep the bar off the panel.
  var editorBounds by remember { mutableStateOf(Rect.Zero) }
  var panelBounds by remember { mutableStateOf(Rect.Zero) }
  val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
  BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { editorBounds = it.boundsInRoot() }) {
    // Beside the grid the actions need the height, so the add buttons move into the top bar.
    val wide = maxWidth > maxHeight || maxWidth >= 840.dp
    Scaffold(
      // The full-screen crop editor covers the editor; TalkBack must not reach what is behind it.
      modifier = if (overlayOpen) Modifier.clearAndSetSemantics {} else Modifier,
      topBar = {
        EditorTopBar(
          count = pages.size,
          onBack = onBack,
          onExport = onExport?.takeIf { pages.isNotEmpty() },
          addButtons = if (wide) ({ AddButtons(onAddCapture, onAddGallery) }) else null,
        )
      },
      // The bar sits above the phone's action bar and clear of the side panel, so a repeated tap on
      // Delete can never land on Undo.
      snackbarHost = {
        val panelReach =
          when {
            panelBounds.isEmpty -> 0f
            ltr -> editorBounds.right - panelBounds.left
            else -> panelBounds.right - editorBounds.left
          }
        val clear =
          with(LocalDensity.current) {
            if (wide) PaddingValues(end = panelReach.coerceAtLeast(0f).toDp()) else PaddingValues(bottom = actionBarHeight.toDp())
          }
        SnackbarHost(snackbar, Modifier.padding(clear)) { data -> Snackbar(data, Modifier.testTag("editor-snackbar")) }
      },
    ) { padding ->
      BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val panelSize = if (maxWidth >= 900.dp) 300.dp else 248.dp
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
            onDelete = {
              selected?.let { page ->
                viewModel.delete(page.id)
                selectedId = null
              }
            },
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
            Surface(
              tonalElevation = 2.dp,
              modifier =
                Modifier
                  .width(panelSize)
                  .fillMaxHeight()
                  .onGloballyPositioned { panelBounds = it.boundsInRoot() }
                  .testTag("editor-panel"),
            ) {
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
            Surface(
              tonalElevation = 3.dp,
              modifier = Modifier.fillMaxWidth().onSizeChanged { actionBarHeight = it.height }.testTag("editor-action-bar"),
            ) {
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
        pageId = page.id,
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
  val title = page?.let { stringResource(R.string.scan_editor_actions, it.index + 1) } ?: stringResource(R.string.scan_select_page)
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
  // Without a selected page the actions are disabled, and a line says how to choose one.
  val hint: @Composable () -> Unit = {
    if (page == null) {
      Text(
        stringResource(R.string.scan_select_page),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier =
          Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("editor-select-hint")
            .clearAndSetSemantics {},
      )
    }
  }
  if (vertical) {
    Column(modifier.semantics { contentDescription = title }) {
      hint()
      items.forEach { it(Modifier.fillMaxWidth()) }
    }
  } else {
    BoxWithConstraints(modifier) {
      val perRow = if (maxWidth >= 480.dp) 6 else 3
      Column(Modifier.fillMaxWidth()) {
        hint()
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
