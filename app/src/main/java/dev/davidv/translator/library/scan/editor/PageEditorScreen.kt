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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import uniffi.bindings.ColorMode

/**
 * The pages of scan session [sessionId] as a grid, in order, with the selected page's actions:
 * Rotate, Crop, Mode, Adjust, Retake and Delete. A long press and drag moves a page; TalkBack
 * offers "Move to front" and "Move to end" on each page instead. A tap selects a page and a tap on
 * the selected page opens it full screen ([onPreview]). The first page is selected when the editor
 * opens; after a delete no page is selected until the user taps one, so a repeated tap on Delete
 * never deletes a page the user did not choose. Delete hides the page with an "Undo" bar for ten
 * seconds before it is gone; deletes within that time are undone together.
 *
 * "+ Capture" ([onAddCapture]) and "+ Gallery" ([onAddGallery]) add pages through the scanner,
 * [onRecapture] opens the scanner to take a page again in place, and "Make PDF" ([onExport]) is
 * shown only when an export is given. [focusPageId], when given, is selected and scrolled to once
 * listed, then reported through [onFocusShown]. [notice] is a message the scanner brought back (for example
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
  focusPageId: String? = null,
  onFocusShown: () -> Unit = {},
  onClosed: () -> Unit = onBack,
  onExported: () -> Unit = onClosed,
) {
  PageEditorScreen(
    viewModel = viewModel(key = "page-editor-$sessionId", factory = PageEditorViewModel.factory(sessionId)),
    onClosed = onClosed,
    onExported = onExported,
    onAddCapture = onAddCapture,
    onAddGallery = onAddGallery,
    onExport = onExport,
    onRecapture = onRecapture,
    onPreview = onPreview,
    onBack = onBack,
    notice = notice,
    onNoticeShown = onNoticeShown,
    focusPageId = focusPageId,
    onFocusShown = onFocusShown,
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
  focusPageId: String? = null,
  onFocusShown: () -> Unit = {},
  onClosed: () -> Unit = onBack,
  onExported: () -> Unit = onClosed,
) {
  val pages by viewModel.pages.collectAsStateWithLifecycle()
  val lock by viewModel.editLock.collectAsStateWithLifecycle()
  val locked = lock != EditorLock.EDITABLE
  // A session finished into the library (or deleted) has no pages to edit: the editor steps aside.
  val currentClosed by rememberUpdatedState(onClosed)
  val currentExported by rememberUpdatedState(onExported)
  // An export that finished while the editor was open hands over to its result ("PDF ready"),
  // which says what was made; a session deleted elsewhere just closes the editor.
  var sawExport by remember { mutableStateOf(false) }
  LaunchedEffect(lock) {
    if (lock == EditorLock.EXPORTING) sawExport = true
    if (lock == EditorLock.CLOSED) {
      if (sawExport) {
        currentExported()
      } else {
        currentClosed()
      }
    }
  }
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
  // A page named by the screen that opened the editor (a tap on it in the scanner) is selected and
  // scrolled to once it is listed.
  var scrollTo by remember { mutableStateOf<ScrollRequest?>(null) }
  val currentFocusShown by rememberUpdatedState(onFocusShown)
  LaunchedEffect(focusPageId, pages.any { it.id == focusPageId }) {
    val id = focusPageId ?: return@LaunchedEffect
    if (pages.none { it.id == id }) return@LaunchedEffect
    selectedId = id
    firstSelected = true
    scrollTo = ScrollRequest(id)
    currentFocusShown()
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
  // Bars run in the screen's scope: marking a message shown restarts the effects below, which must
  // not close the bar they just opened.
  val barScope = rememberCoroutineScope()
  // Messages not yet shown outlive a rotation: the view model counts them as shown once handed over.
  var heldBars by rememberSaveable { mutableStateOf(ArrayList<String>()) }
  val bars = remember(snackbar, barScope) { EditorBars(snackbar, barScope, heldBars) { heldBars = it } }
  LaunchedEffect(pendingDeletes, locked) {
    // The undo bar stays while the deletes can be undone; when they are undone or committed the
    // messages held back meanwhile are shown. While the pages are exported a delete cannot be
    // undone (the PDF already leaves the page out), so the bar is not offered.
    if (pendingDeletes.isEmpty() || locked) {
      bars.undoClosed()
      return@LaunchedEffect
    }
    if (bars.showUndo(deletedText, undoText) == SnackbarResult.ActionPerformed) viewModel.undoDelete()
  }
  val noSpace = stringResource(R.string.scan_no_space)
  val writeFailed = stringResource(R.string.scan_write_failed)
  val changeRefused = stringResource(R.string.scan_editor_change_refused)
  LaunchedEffect(message) {
    val shown = message ?: return@LaunchedEffect
    val text =
      when (shown) {
        CaptureMessage.NO_SPACE -> noSpace
        CaptureMessage.PAGES_LOCKED -> changeRefused
        else -> writeFailed
      }
    bars.show(text, if (shown == CaptureMessage.PAGES_LOCKED) SnackbarDuration.Long else SnackbarDuration.Short)
    viewModel.messageShown()
  }
  val currentNoticeShown by rememberUpdatedState(onNoticeShown)
  LaunchedEffect(notice) {
    val shown = notice ?: return@LaunchedEffect
    bars.show(shown, SnackbarDuration.Long)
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
        Column {
          EditorTopBar(
            count = pages.size,
            onBack = onBack,
            onExport = onExport?.takeIf { pages.isNotEmpty() },
            addButtons = if (wide) ({ AddButtons(onAddCapture, onAddGallery, enabled = !locked) }) else null,
          )
          if (lock == EditorLock.EXPORTING) ExportingBanner(onShowProgress = onExport)
        }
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
            locked = locked,
            onRotate = { selected?.let { viewModel.rotate(it.id) } },
            onCrop = { cropId = selected?.id },
            onMode = { mode -> selected?.let { viewModel.setMode(it.id, mode) } },
            onAdjust = { adjustId = selected?.id },
            onRecapture = { selected?.let { viewModel.recapture(it.id) } },
            onSplit = { selected?.let { viewModel.split(it.id) } },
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
              // An export that finishes the session deletes its pages just before the editor leaves.
              if (lock == EditorLock.EDITABLE) {
                Text(
                  stringResource(R.string.scan_editor_empty),
                  style = MaterialTheme.typography.bodyLarge,
                  textAlign = TextAlign.Center,
                  modifier = Modifier.testTag("editor-empty"),
                )
              }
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
              scrollTo = scrollTo,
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
              AddButtons(onAddCapture, onAddGallery, enabled = !locked)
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
        page = page,
        pageNumber = page.index + 1,
        params = page.filters,
        onChange = { viewModel.setFilters(page.id, it) },
        onDismiss = { adjustId = null },
      )
    }
  }
}

/**
 * The editor's bars on [host]. At most one message shows or waits at a time per text: a message
 * already showing or waiting is not queued again, so a run of failures on a full disk gives one
 * bar, not one per page. The undo bar of a delete always shows at once: the message on screen is
 * closed and put back first in line, and messages that come while the undo bar is open wait. Once
 * the deletes are undone or committed ([undoClosed]) the waiting messages are shown in order, so a
 * notice the undo bar closed is not lost. Used on the main thread only.
 *
 * The messages showing or waiting are handed to [onHeld] whenever they change, and [held] (an
 * earlier such list) is shown again once the screen is recreated, so a rotation loses none of them.
 */
private class EditorBars(
  private val host: SnackbarHostState,
  private val scope: CoroutineScope,
  held: List<String>,
  private val onHeld: (ArrayList<String>) -> Unit,
) {
  private val waiting = LinkedHashMap<String, SnackbarDuration>()
  private var showing: Pair<String, SnackbarDuration>? = null
  private var job: Job? = null
  private var undoOpen = false

  init {
    held.forEach { entry -> decode(entry)?.let { (text, duration) -> waiting[text] = duration } }
  }

  fun show(
    text: String,
    duration: SnackbarDuration,
  ) {
    if (showing?.first == text || text in waiting) return
    waiting[text] = duration
    next()
    publish()
  }

  /** Shows the undo bar until it is answered or this call is cancelled. */
  suspend fun showUndo(
    text: String,
    action: String,
  ): SnackbarResult {
    undoOpen = true
    showing?.let { (shownText, duration) ->
      val rest = LinkedHashMap(waiting)
      waiting.clear()
      waiting[shownText] = duration
      waiting.putAll(rest)
    }
    showing = null
    job?.cancel()
    job = null
    host.currentSnackbarData?.dismiss()
    return host.showSnackbar(text, actionLabel = action, duration = SnackbarDuration.Indefinite)
  }

  /** No delete waits any more: the messages held back are shown. */
  fun undoClosed() {
    undoOpen = false
    next()
    publish()
  }

  private fun next() {
    if (undoOpen || job != null) return
    val (text, duration) = waiting.entries.firstOrNull()?.toPair() ?: return
    waiting.remove(text)
    val entry = text to duration
    showing = entry
    var launched: Job? = null
    launched =
      scope.launch(start = CoroutineStart.LAZY) {
        try {
          host.showSnackbar(text, withDismissAction = true, duration = duration)
        } finally {
          // A bar closed by the undo bar was already put back in line and is no longer the current one.
          if (job === launched) {
            job = null
            showing = null
            next()
            publish()
          }
        }
      }
    job = launched
    launched.start()
  }

  private fun publish() {
    val all = listOfNotNull(showing) + waiting.entries.map { it.toPair() }
    onHeld(all.mapTo(ArrayList()) { (text, duration) -> (if (duration == SnackbarDuration.Long) "L" else "S") + text })
  }

  private fun decode(entry: String): Pair<String, SnackbarDuration>? {
    val text = entry.drop(1).takeIf { it.isNotEmpty() } ?: return null
    return text to if (entry.startsWith("L")) SnackbarDuration.Long else SnackbarDuration.Short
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

/**
 * Says that a PDF is being made from the pages, which cannot change until it is done, and leads
 * back to its progress ([onShowProgress], the export screen).
 */
@Composable
private fun ExportingBanner(onShowProgress: (() -> Unit)?) {
  Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().testTag("editor-exporting")) {
    Row(
      Modifier
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        stringResource(R.string.scan_editor_exporting),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
      )
      if (onShowProgress != null) {
        TextButton(onClick = onShowProgress, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-show-progress")) {
          Text(stringResource(R.string.scan_editor_show_progress))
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
  enabled: Boolean = true,
) {
  val capture: @Composable (Modifier) -> Unit = { modifier ->
    OutlinedButton(onClick = onAddCapture, enabled = enabled, modifier = modifier.heightIn(min = 48.dp).testTag("editor-add-capture")) {
      Icon(painterResource(R.drawable.photo_camera), contentDescription = null, modifier = Modifier.size(20.dp))
      Text(stringResource(R.string.scan_add_capture), modifier = Modifier.padding(start = 8.dp))
    }
  }
  val gallery: @Composable (Modifier) -> Unit = { modifier ->
    OutlinedButton(onClick = onAddGallery, enabled = enabled, modifier = modifier.heightIn(min = 48.dp).testTag("editor-add-gallery")) {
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
  locked: Boolean,
  onRotate: () -> Unit,
  onCrop: () -> Unit,
  onMode: (ColorMode) -> Unit,
  onAdjust: () -> Unit,
  onRecapture: () -> Unit,
  onSplit: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier,
) {
  val enabled = page != null && !locked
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
  // Without a selected page the actions are disabled, and a line says how to choose one. A page
  // shaped like two facing pages is offered a split above the actions.
  val hint: @Composable () -> Unit = {
    if (page != null && page.spread && !locked) SpreadOffer(onSplit)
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
      // Each tile needs room for its longest word at the current font size; a word is never split.
      val tileWidth = ACTION_TILE_MIN_WIDTH * LocalDensity.current.fontScale
      val perRow = (maxWidth / tileWidth).toInt().coerceIn(1, if (maxWidth >= 480.dp) 6 else 3)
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

/** Says the selected photo looks like two facing pages and offers to split it into two. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpreadOffer(onSplit: () -> Unit) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    shape = RoundedCornerShape(12.dp),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp).testTag("editor-spread-offer"),
  ) {
    FlowRow(
      Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.Center,
    ) {
      Text(
        stringResource(R.string.scan_spread_offer),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.align(Alignment.CenterVertically).padding(vertical = 4.dp),
      )
      Button(onClick = onSplit, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-split")) {
        Text(stringResource(R.string.scan_spread_split))
      }
    }
  }
}

/** The width a labelled action tile needs at font scale 1. */
private val ACTION_TILE_MIN_WIDTH = 80.dp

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
