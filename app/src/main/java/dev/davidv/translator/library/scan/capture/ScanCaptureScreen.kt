package dev.davidv.translator.library.scan.capture

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.view.KeyEvent
import android.view.OrientationEventListener
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.editor.PageThumbnails
import dev.davidv.translator.library.scan.session.PickedImage
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.ui.components.CameraPermissionGate
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import uniffi.bindings.QuadSource
import uniffi.translator_align.QuadQuality
import java.io.File
import java.io.IOException

/** Most images one gallery pick may return. */
private const val MAX_PICK = 50

/** Camera chrome stays dark in both themes, so the preview is not framed by a bright border. */
private val CameraChrome = Color(0xFF0E0F12)
private val OnCameraChrome = Color.White
private val StatusChip = Color(0xE6303338)

/** Amber of the mark on a page that could not be made; 7:1 and more against [StatusChip]. */
private val WarningTint = Color(0xFFFFC857)

/** The primary action on the camera chrome: the dark scheme's primary pair, legible on near-black. */
private val CameraAction = Color(0xFFD0BCFF)
private val OnCameraAction = Color(0xFF381E72)

/** How long a live outline stays drawn without a newer frame. */
private const val LIVE_QUAD_TTL_MS = 800L

/** How long the hint keeps saying the page is held before it asks for the page again. */
private const val AUTO_STATUS_SETTLE_MS = 1_500L

/** How long the status tells that an automatic photo was stored. */
private const val AUTO_TAKEN_SHOWN_MS = 2_500L

/**
 * What automatic capture tells the user while the camera is open. UNCHANGED: the page taken is
 * still in view after the wait, or a turn was hinted that its content did not confirm.
 */
private enum class AutoStatus { FIND, HOLD, TAKEN, UNCHANGED, UNAVAILABLE }

/**
 * The permission wrapper around the camera preview; tests replace it to show a denied state.
 * [onGallery] opens the photo picker, so a user who keeps the camera off can still add pages.
 */
internal typealias CameraGate = @Composable (modifier: Modifier, onGallery: () -> Unit, content: @Composable () -> Unit) -> Unit

/**
 * The scanner: camera preview, shutter (also the volume keys), gallery import and the pages taken
 * so far, with a quick check of each page's detected outline.
 *
 * A phone in portrait shows the preview over a bottom bar ("Gallery", shutter, pages). A wider
 * window (landscape, or at least 840 dp) puts the shutter and "Gallery" in a rail beside the
 * preview and the pages in a two-column grid on the right.
 *
 * The camera is requested only here and released whenever the screen pauses. Without the camera
 * permission, or when the camera cannot be opened, pages can still come from the gallery, and a
 * camera failure offers the system camera app. Book narration stays paused while the scanner is
 * open and does not start again by itself when it closes.
 *
 * [sessionId] continues a draft; null starts a new scan of [initialKind]. [onOpenEditor], when
 * given, opens the pages of the session in the page editor, at a page when one is named: through
 * the prominent "Next (N pages)" button, the pages button or a tap on a page in the pages panel.
 * Each page shows its processed image once it is made, and its photo with a progress mark until
 * then. The status bar keeps light icons over the dark camera chrome.
 *
 * Opened for one task, the scanner returns by itself ([onBack]) once that task is done and no
 * outline waits for a check: with [autoPick] it opens the gallery at once and returns after the
 * picked images are stored (or at once when nothing is picked); in replace mode (see
 * [ScanCaptureViewModel]) it returns after the new photo of the page is stored. Replace mode
 * offers no gallery, because a pick adds pages instead of replacing one. Such a return goes
 * through [onTaskDone] (by default [onBack]) with what the user must still be told, such as
 * images of the pick that were not added, so the screen returned to can show it.
 */
@Composable
fun ScanCaptureScreen(
  sessionId: String?,
  onOpenEditor: ((sessionId: String, pageId: String?) -> Unit)?,
  onBack: () -> Unit,
  initialKind: ScanKind = ScanKind.DOCUMENT,
  autoPick: Boolean = false,
  onTaskDone: (notice: String?) -> Unit = { onBack() },
  initialLanguage: String = AppLanguages.TURKISH,
) {
  val rationale = stringResource(R.string.scan_camera_permission_rationale)
  ScanCaptureScreen(
    sessionId = sessionId,
    onOpenEditor = onOpenEditor,
    onBack = onBack,
    initialKind = initialKind,
    autoPick = autoPick,
    onTaskDone = onTaskDone,
    initialLanguage = initialLanguage,
    viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
    cameraGate = { modifier, onGallery, content ->
      CameraPermissionGate(rationale = rationale, modifier = modifier, onGallery = onGallery, content = content)
    },
  )
}

@Composable
internal fun ScanCaptureScreen(
  sessionId: String?,
  onOpenEditor: ((sessionId: String, pageId: String?) -> Unit)?,
  onBack: () -> Unit,
  initialKind: ScanKind,
  viewModel: ScanCaptureViewModel,
  cameraGate: CameraGate,
  autoPick: Boolean = false,
  onTaskDone: (notice: String?) -> Unit = { onBack() },
  initialLanguage: String = AppLanguages.TURKISH,
) {
  val context = LocalContext.current
  val app = context.applicationContext as? TranslatorApplication
  val state by viewModel.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val snackbar = remember { SnackbarHostState() }

  LaunchedEffect(viewModel) { viewModel.open(sessionId, initialKind, initialLanguage) }

  // Narration's speech model and the scanner's detector never compete for memory; leaving the
  // scanner lifts the block without starting narration again.
  DisposableEffect(Unit) {
    app?.setNarrationBlocked(true)
    onDispose { app?.setNarrationBlocked(false) }
  }

  LightSystemBarIcons()

  val controller = remember { CameraController(context) }
  DisposableEffect(controller) { onDispose { controller.close() } }
  var cameraFailed by rememberSaveable { mutableStateOf(false) }
  var cameraReady by remember { mutableStateOf(false) }

  val gallery =
    rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK)) { uris ->
      if (uris.isEmpty() && autoPick) onBack()
      if (uris.isNotEmpty()) {
        val resolver = context.contentResolver
        viewModel.onPicked(
          uris.map { uri ->
            PickedImage(
              open = { resolver.openInputStream(uri) ?: throw IOException("Image could not be opened") },
              mimeType = resolver.getType(uri),
            )
          },
        )
      }
    }
  val openGallery: () -> Unit = {
    try {
      gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    } catch (_: ActivityNotFoundException) {
      viewModel.galleryUnavailable()
    }
  }

  var autoPicked by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    if (autoPick && !autoPicked) {
      autoPicked = true
      openGallery()
    }
  }
  val returnWhenDone = autoPick || viewModel.replacing
  var returned by remember { mutableStateOf(false) }
  // Messages that come once the task is done are carried back instead of shown on this screen,
  // which is about to close.
  var notice by rememberSaveable { mutableStateOf<String?>(null) }
  // True while the bar offering to undo "Always accept" is shown; the screen stays until it closes.
  var undoOffered by remember { mutableStateOf(false) }
  LaunchedEffect(state.taskDone, state.detecting, state.pendingQuad, state.busy, state.message, undoOffered) {
    // A message not yet taken up by the message handler below would be lost with this screen.
    val idle = !state.detecting && state.pendingQuad == null && !state.busy && state.message == null && !undoOffered
    if (returnWhenDone && !returned && state.taskDone && idle) {
      returned = true
      onTaskDone(notice)
    }
  }

  // The system camera app writes into a scratch file the app shares through its FileProvider;
  // the photo is then stored like a capture, which also strips its metadata.
  var systemShotPath by rememberSaveable { mutableStateOf<String?>(null) }
  val systemCamera =
    rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
      val shot = systemShotPath?.let(::File) ?: return@rememberLauncherForActivityResult
      systemShotPath = null
      if (saved && shot.length() > 0) {
        viewModel.onCaptured { target ->
          try {
            shot.copyTo(target, overwrite = true)
          } finally {
            shot.delete()
          }
        }
      } else {
        shot.delete()
      }
    }
  val openSystemCamera: () -> Unit = {
    val shot = app?.tempFiles?.let { runCatching { it.newFile("scan_", ".jpg") }.getOrNull() }
    if (shot == null) {
      viewModel.cameraFailed()
    } else {
      systemShotPath = shot.path
      val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shot)
      try {
        systemCamera.launch(uri)
      } catch (e: ActivityNotFoundException) {
        systemShotPath = null
        shot.delete()
        viewModel.cameraFailed()
      } catch (e: SecurityException) {
        systemShotPath = null
        shot.delete()
        viewModel.cameraFailed()
      }
    }
  }

  // A scanner opened for one task takes no further photo once the task is done, also while it
  // stays open for the bar that offers to undo "Always accept".
  val taskFinished = returnWhenDone && state.taskDone
  val canShoot = cameraReady && !cameraFailed && !state.busy && !state.full && state.pendingQuad == null && !taskFinished
  // Every photo spends the page in view, so automatic capture never takes it a second time; a
  // photo that is not stored gives the page back only for a failure that may pass (see
  // StableQuadDetector.captureFailed).
  val autoShot = viewModel.autoShot
  val shootAs: (Boolean) -> Unit = { automatic ->
    if (canShoot) {
      if (automatic) autoShot.reset() else autoShot.userShot()
      viewModel.onCaptured(automatic) { file -> controller.captureTo(file) }
    }
  }
  val shoot: () -> Unit = { shootAs(false) }
  val noPermissionText = stringResource(R.string.scan_shutter_needs_permission)
  // A dimmed shutter tapped without the camera permission says what to do instead of nothing.
  val shutterBlocked: () -> Unit = {
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    if (!granted) scope.launch { snackbar.showSnackbar(noPermissionText, withDismissAction = true) }
  }
  val currentShoot by rememberUpdatedState(shootAs)
  val currentCanShoot by rememberUpdatedState(canShoot)
  val currentAutoCapture by rememberUpdatedState(state.autoCapture)
  // Set from the analysis thread when the engine keeps failing on live frames.
  var liveTrouble by remember { mutableStateOf(false) }
  // Automatic capture needs the analysis next to preview and capture, and a working engine.
  val autoWorks = cameraReady && controller.analysisBound && !liveTrouble
  val currentAutoWorks by rememberUpdatedState(autoWorks)
  val currentPageCount by rememberUpdatedState(state.pageCount)
  var pageSpent by remember { mutableStateOf(false) }
  var pageUnchanged by remember { mutableStateOf(false) }
  var autoStalled by remember { mutableStateOf(false) }
  // Page count when automatic capture took its last photo, until that photo is stored or given up.
  var autoShotFrom by remember { mutableStateOf<Int?>(null) }
  // The page number told once an automatic photo is stored.
  var autoTaken by remember { mutableStateOf<Int?>(null) }
  LaunchedEffect(autoShotFrom, state.busy, state.pageCount) {
    val from = autoShotFrom ?: return@LaunchedEffect
    if (state.busy) return@LaunchedEffect
    autoShotFrom = null
    if (state.pageCount > from) autoTaken = state.pageCount
  }
  // The notice waits for the outline check to close, so it is seen and read after the check.
  LaunchedEffect(autoTaken, state.pendingQuad == null) {
    if (autoTaken == null || state.pendingQuad != null) return@LaunchedEffect
    delay(AUTO_TAKEN_SHOWN_MS)
    autoTaken = null
  }

  // Live outlines come from the analysis thread; the newest one is drawn until a newer one comes
  // or it is older than LIVE_QUAD_TTL_MS. Only page outlines are drawn, never the whole frame.
  val liveFrames = remember { MutableSharedFlow<LiveQuad?>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
  var liveQuad by remember { mutableStateOf<LiveQuad?>(null) }
  val analyzer =
    remember(app) {
      app?.let { a ->
        LiveQuadAnalyzer(
          engine = { rgba, w, h -> a.scanEngine.detectLiveQuad(rgba, w, h) },
          onQuad = { liveFrames.tryEmit(it) },
          onTrouble = { liveTrouble = it },
        )
      }
    }
  LaunchedEffect(liveFrames) {
    liveFrames.collectLatest { frame ->
      val page = frame?.takeIf { it.detection.source != QuadSource.FALLBACK && it.detection.quality != QuadQuality.BAD }
      liveQuad = page
      if (frame != null) {
        // Every outline is tracked, also while no photo can be taken, so a page turned meanwhile is seen.
        val fire =
          autoShot.offer(
            frame.detection,
            armed = currentAutoCapture && currentCanShoot && currentAutoWorks,
            signature = frame.signature,
          )
        pageSpent = autoShot.pageSpent
        pageUnchanged = autoShot.pageUnchanged
        autoStalled = autoShot.stalled
        if (fire) {
          autoShotFrom = currentPageCount
          currentShoot(true)
        }
      }
      if (page != null) {
        delay(LIVE_QUAD_TTL_MS)
        liveQuad = null
      }
    }
  }

  val messageText = messageText(state.message, state.messageCount, state.messageExtra)
  val undoAction = stringResource(R.string.scan_outline_check_undo)
  LaunchedEffect(state.message, state.messageCount, state.messageExtra) {
    val message = state.message ?: return@LaunchedEffect
    // The corner editor itself says that corners must be set by hand.
    if (message == CaptureMessage.EDGES_NOT_FOUND || messageText == null) {
      viewModel.messageShown()
      return@LaunchedEffect
    }
    val undo = message == CaptureMessage.OUTLINE_CHECK_OFF
    if (returnWhenDone && state.taskDone && !undo) {
      notice = listOfNotNull(notice, messageText).distinct().joinToString("\n")
      viewModel.messageShown()
      return@LaunchedEffect
    }
    if (undo) undoOffered = true
    viewModel.messageShown()
    scope.launch {
      try {
        val result =
          snackbar.showSnackbar(
            messageText,
            actionLabel = if (undo) undoAction else null,
            withDismissAction = !undo,
            duration = if (undo) SnackbarDuration.Long else SnackbarDuration.Short,
          )
        if (undo && result == SnackbarResult.ActionPerformed) viewModel.setOutlineCheck(true)
      } finally {
        if (undo) undoOffered = false
      }
    }
  }

  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

  val openPages: ((pageId: String?) -> Unit)? =
    state.sessionId?.takeIf { onOpenEditor != null && state.pageCount > 0 }?.let { id -> { pageId -> onOpenEditor?.invoke(id, pageId) } }
  // A scanner opened for one task returns by itself, so only a free scan offers the next step.
  val next: (() -> Unit)? = openPages?.takeIf { !returnWhenDone }?.let { open -> { open(null) } }

  Surface(color = CameraChrome, contentColor = OnCameraChrome, modifier = Modifier.fillMaxSize()) {
    BoxWithConstraints(
      Modifier
        .fillMaxSize()
        .safeDrawingPadding()
        .focusRequester(focus)
        .focusable()
        .onPreviewKeyEvent { event ->
          val code = event.key.nativeKeyCode
          if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) return@onPreviewKeyEvent false
          // While no photo can be taken the keys keep changing the volume.
          if (!currentCanShoot) return@onPreviewKeyEvent false
          if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) currentShoot(false)
          true
        },
    ) {
      val wide = maxWidth > maxHeight || maxWidth >= 840.dp
      val stacked = maxWidth < 600.dp
      val panelWidth = if (maxWidth >= 900.dp) 320.dp else 260.dp
      val preview: @Composable (Modifier) -> Unit = { modifier ->
        PreviewArea(
          state = state,
          cameraGate = cameraGate,
          cameraFailed = cameraFailed,
          cameraReady = cameraReady,
          showEmptyHint = !wide,
          controller = controller,
          analyzer = analyzer,
          liveQuad = liveQuad,
          pageSpent = pageSpent,
          pageUnchanged = pageUnchanged,
          autoWorks = autoWorks && !autoStalled,
          autoTaken = autoTaken,
          onLiveStopped = { liveFrames.tryEmit(null) },
          onCameraReady = { cameraReady = it },
          onCameraFailed = {
            cameraFailed = true
            cameraReady = false
          },
          onRetry = { cameraFailed = false },
          onSystemCamera = openSystemCamera,
          onGallery = openGallery,
          modifier = modifier,
        )
      }
      Column(Modifier.fillMaxSize()) {
        CaptureTopBar(
          state = state,
          onBack = onBack,
          // A new kind keeps the chosen language, and a new language the chosen kind.
          onKind = { kind -> viewModel.startSession(kind, state.language) },
          onLanguage = { language -> viewModel.startSession(state.kind, language) },
          onOutlineCheck = viewModel::setOutlineCheck,
          onAutoCapture = viewModel::setAutoCapture,
          onIgnoreRuling = viewModel::setIgnoreRuling,
          onDeleteLastPage = viewModel::deleteLastPage,
          stacked = stacked,
        )
        if (wide) {
          Row(Modifier.weight(1f).fillMaxWidth()) {
            preview(Modifier.weight(1f).fillMaxHeight())
            Column(
              Modifier
                .width(132.dp)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 16.dp, horizontal = 8.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
            ) {
              ShutterButton(enabled = canShoot, onClick = shoot, onBlocked = shutterBlocked)
              if (!viewModel.replacing) GalleryButton(onClick = openGallery)
            }
            PagesPanel(
              state = state,
              onOpenPages = openPages,
              onNext = next,
              modifier = Modifier.width(panelWidth).fillMaxHeight(),
            )
          }
        } else {
          preview(Modifier.weight(1f).fillMaxWidth())
          Row(
            Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
              if (!viewModel.replacing) GalleryButton(onClick = openGallery)
            }
            ShutterButton(enabled = canShoot, onClick = shoot, onBlocked = shutterBlocked)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
              PagesButton(state = state, onClick = openPages?.let { open -> { open(null) } })
            }
          }
          next?.let { onNext ->
            NextButton(
              count = state.pageCount,
              onClick = onNext,
              colors = ButtonDefaults.buttonColors(containerColor = CameraAction, contentColor = OnCameraAction),
              modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
          }
        }
      }
      state.pendingQuad?.let { pending ->
        val manual = pending.editing && (pending.source == QuadSource.FALLBACK || pending.quality == QuadQuality.BAD)
        QuadConfirmSheet(
          pending = pending,
          hint = if (manual) stringResource(R.string.scan_edges_manual) else null,
          onAccept = { quad, always -> viewModel.acceptQuad(pending.pageId, quad, always) },
          onCorrect = { viewModel.correctQuad(pending.pageId) },
          waiting = state.pendingCount,
          onFixLater = viewModel::fixLater,
          onDismiss = { viewModel.dismissQuad(pending.pageId) },
        )
      }
      SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
    }
  }
}

@Composable
private fun messageText(
  message: CaptureMessage?,
  count: Int,
  extra: Int,
): String? =
  when (message) {
    null -> null
    CaptureMessage.CAMERA_FAILED -> stringResource(R.string.scan_camera_failed)
    CaptureMessage.PICK_REJECTED -> {
      val unreadable = if (count > 0) stringResource(R.string.scan_pick_rejected, count) else null
      val large = if (extra > 0) pluralStringResource(R.plurals.scan_pick_too_large, extra, extra) else null
      listOfNotNull(unreadable, large).joinToString(". ")
    }
    CaptureMessage.PICK_TOO_LARGE -> pluralStringResource(R.plurals.scan_pick_too_large, count, count)
    CaptureMessage.CAPTURE_INTERRUPTED -> stringResource(R.string.scan_capture_interrupted)
    CaptureMessage.CAPTURE_FAILED -> stringResource(R.string.scan_capture_failed)
    CaptureMessage.GALLERY_UNAVAILABLE -> stringResource(R.string.scan_gallery_unavailable)
    CaptureMessage.OUTLINE_CHECK_OFF -> stringResource(R.string.scan_outline_check_off)
    CaptureMessage.SESSION_FULL -> stringResource(R.string.scan_session_full, count)
    CaptureMessage.NO_SPACE -> stringResource(R.string.scan_no_space)
    CaptureMessage.WRITE_FAILED -> stringResource(R.string.scan_write_failed)
    CaptureMessage.PAGES_LOCKED -> stringResource(R.string.scan_editor_change_refused)
    CaptureMessage.EDGES_NOT_FOUND -> stringResource(R.string.scan_edges_manual)
    CaptureMessage.OFFER_DETECT_PACK -> {
      val context = LocalContext.current
      val bytes =
        remember {
          (context.applicationContext as? TranslatorApplication)
            ?.catalogRepository
            ?.catalog
            ?.value
            ?.supportSizeBytesByKind(ScanCaptureViewModel.DOC_DETECT_KIND) ?: 0L
        }
      stringResource(R.string.scan_offer_detect_pack, android.text.format.Formatter.formatShortFileSize(context, bytes))
    }
  }

@Composable
private fun CaptureTopBar(
  state: CaptureUiState,
  onBack: () -> Unit,
  onKind: (ScanKind) -> Unit,
  onLanguage: (String) -> Unit,
  onOutlineCheck: (Boolean) -> Unit,
  onAutoCapture: (Boolean) -> Unit,
  onIgnoreRuling: (Boolean) -> Unit,
  onDeleteLastPage: () -> Unit,
  stacked: Boolean,
) {
  val kindChoice: @Composable (Modifier) -> Unit = { modifier ->
    if (state.sessionId == null) {
      // The kind cannot change while the first page is being stored into a new session.
      KindToggle(selected = state.kind, onSelect = onKind, enabled = !state.busy, modifier = modifier)
    } else {
      val kind = stringResource(kindLabel(state.kind))
      val ottoman = stringResource(R.string.scan_language_ottoman)
      Text(
        if (AppLanguages.isOttoman(state.language)) "$kind · $ottoman" else kind,
        style = MaterialTheme.typography.labelLarge,
        modifier =
          modifier
            .border(1.dp, OnCameraChrome.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("scan-kind-label"),
      )
    }
  }
  Column(Modifier.fillMaxWidth().padding(end = 12.dp)) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onBack, modifier = Modifier.size(48.dp).testTag("scan-back")) {
        Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back), tint = OnCameraChrome)
      }
      Text(
        state.replacePageNumber?.let { stringResource(R.string.scan_replace_hint, it) } ?: stringResource(R.string.scan_title),
        style = MaterialTheme.typography.titleLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      val toggle = state.sessionId == null
      if (!stacked || !toggle) kindChoice(Modifier)
      CaptureMenu(
        state = state,
        onOutlineCheck = onOutlineCheck,
        onAutoCapture = onAutoCapture,
        onIgnoreRuling = onIgnoreRuling,
        onDeleteLastPage = onDeleteLastPage,
      )
    }
    if (stacked && state.sessionId == null) kindChoice(Modifier.padding(start = 12.dp, bottom = 8.dp))
    if (state.sessionId == null) {
      // The language cannot change once a page is stored: the draft is read in one language.
      LanguageToggle(
        selected = state.language,
        onSelect = onLanguage,
        enabled = !state.busy,
        modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
      )
    }
    if (AppLanguages.isOttoman(state.language)) {
      if (state.kind == ScanKind.HANDWRITING) {
        ScanLanguageNote(
          note = R.string.scan_ota_rika_note,
          details = R.string.scan_ota_rika_details,
          tag = "scan-ota-rika",
          modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
        )
      } else {
        ScanLanguageNote(
          note = R.string.scan_ota_print_note,
          details = R.string.scan_ota_print_details,
          tag = "scan-ota-print",
          modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
        )
      }
    }
  }
}

/** The scan languages offered: Turkish in Latin letters and Ottoman Turkish in Arabic script. */
private val SCAN_LANGUAGES =
  listOf(AppLanguages.TURKISH to R.string.scan_language_turkish, AppLanguages.OTTOMAN to R.string.scan_language_ottoman)

@Composable
private fun LanguageToggle(
  selected: String,
  onSelect: (String) -> Unit,
  enabled: Boolean,
  modifier: Modifier = Modifier,
) {
  val label = stringResource(R.string.scan_language_label)
  SingleChoiceSegmentedButtonRow(modifier.semantics { contentDescription = label }) {
    SCAN_LANGUAGES.forEachIndexed { index, (code, name) ->
      SegmentedButton(
        selected = code == selected,
        onClick = { onSelect(code) },
        enabled = enabled,
        shape = SegmentedButtonDefaults.itemShape(index, SCAN_LANGUAGES.size),
        colors = onCameraSegmentColors(),
        modifier = Modifier.heightIn(min = 48.dp).testTag("scan-language-$code"),
      ) {
        Text(stringResource(name), maxLines = 1)
      }
    }
  }
}

/**
 * What the scanner reads of Ottoman Turkish, as a one-line [note] with its [details] a tap away.
 * Ottoman handwriting has no recognizer on the device, so its pages become image pages of the PDF;
 * a document page is read by the printed-page recognizer, which reads no handwriting either.
 * [tag] names the note (`<tag>-note`) and its details button (`<tag>-details`).
 */
@Composable
private fun ScanLanguageNote(
  @StringRes note: Int,
  @StringRes details: Int,
  tag: String,
  modifier: Modifier = Modifier,
) {
  var shown by rememberSaveable(note) { mutableStateOf(false) }
  Row(modifier.fillMaxWidth().testTag("$tag-note"), verticalAlignment = Alignment.CenterVertically) {
    Text(
      stringResource(note),
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f, fill = false),
    )
    TextButton(onClick = { shown = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-details")) {
      Text(stringResource(R.string.scan_details), color = OnCameraChrome)
    }
  }
  if (shown) {
    AlertDialog(
      onDismissRequest = { shown = false },
      title = { Text(stringResource(note)) },
      text = { Text(stringResource(details)) },
      confirmButton = {
        TextButton(onClick = { shown = false }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_ok))
        }
      },
    )
  }
}

@Composable
private fun onCameraSegmentColors() =
  SegmentedButtonDefaults.colors(
    inactiveContainerColor = Color.Transparent,
    inactiveContentColor = OnCameraChrome,
    inactiveBorderColor = OnCameraChrome.copy(alpha = 0.6f),
    activeBorderColor = OnCameraChrome.copy(alpha = 0.6f),
    disabledInactiveContainerColor = Color.Transparent,
    disabledInactiveContentColor = OnCameraChrome.copy(alpha = 0.5f),
    disabledInactiveBorderColor = OnCameraChrome.copy(alpha = 0.3f),
    disabledActiveBorderColor = OnCameraChrome.copy(alpha = 0.3f),
  )

/**
 * The scanner's menu: whether each photo's edges are shown for a check, whether a photo is taken by
 * itself once the page holds still, for handwriting whether the lines of ruled paper are ignored,
 * and deleting the newest page (after a confirmation) to drop a bad shot without leaving the camera.
 */
@Composable
private fun CaptureMenu(
  state: CaptureUiState,
  onOutlineCheck: (Boolean) -> Unit,
  onAutoCapture: (Boolean) -> Unit,
  onIgnoreRuling: (Boolean) -> Unit,
  onDeleteLastPage: () -> Unit,
) {
  var open by remember { mutableStateOf(false) }
  var confirmDelete by rememberSaveable { mutableStateOf(false) }
  Box {
    IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp).testTag("scan-menu")) {
      Icon(painterResource(R.drawable.more_vert), contentDescription = stringResource(R.string.scan_more_options), tint = OnCameraChrome)
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      DropdownMenuItem(
        text = { Text(stringResource(R.string.scan_outline_check)) },
        leadingIcon = { Checkbox(checked = state.outlineCheck, onCheckedChange = null) },
        onClick = {
          open = false
          onOutlineCheck(!state.outlineCheck)
        },
        modifier =
          Modifier
            .heightIn(min = 48.dp)
            .semantics { toggleableState = ToggleableState(state.outlineCheck) }
            .testTag("scan-menu-outline-check"),
      )
      CheckMenuItem(
        label = R.string.scan_auto_capture,
        checked = state.autoCapture,
        onToggle = {
          open = false
          onAutoCapture(!state.autoCapture)
        },
        tag = "scan-menu-auto-capture",
      )
      if (state.kind == ScanKind.HANDWRITING) {
        CheckMenuItem(
          label = R.string.scan_ignore_ruling,
          checked = state.ignoreRuling,
          onToggle = {
            open = false
            onIgnoreRuling(!state.ignoreRuling)
          },
          tag = "scan-menu-ignore-ruling",
        )
      }
      DropdownMenuItem(
        text = { Text(stringResource(R.string.scan_delete_last_page)) },
        leadingIcon = { Icon(painterResource(R.drawable.delete), contentDescription = null) },
        enabled = state.pageCount > 0 && !state.busy,
        onClick = {
          open = false
          confirmDelete = true
        },
        modifier = Modifier.heightIn(min = 48.dp).testTag("scan-menu-delete-last"),
      )
    }
  }
  if (confirmDelete && state.pageCount > 0) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      text = { Text(stringResource(R.string.scan_delete_last_page_confirm, state.pageCount)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmDelete = false
            onDeleteLastPage()
          },
          modifier = Modifier.heightIn(min = 48.dp).testTag("scan-delete-last-confirm"),
        ) { Text(stringResource(R.string.scan_delete_confirm)) }
      },
      dismissButton = {
        TextButton(onClick = { confirmDelete = false }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }
}

/** A menu entry that turns a setting on or off; its check box shows the current state. */
@Composable
private fun CheckMenuItem(
  label: Int,
  checked: Boolean,
  onToggle: () -> Unit,
  tag: String,
) {
  DropdownMenuItem(
    text = { Text(stringResource(label)) },
    leadingIcon = { Checkbox(checked = checked, onCheckedChange = null) },
    onClick = onToggle,
    modifier =
      Modifier
        .heightIn(min = 48.dp)
        .semantics { toggleableState = ToggleableState(checked) }
        .testTag(tag),
  )
}

private fun kindLabel(kind: ScanKind): Int =
  when (kind) {
    ScanKind.DOCUMENT -> R.string.scan_kind_document
    ScanKind.HANDWRITING -> R.string.scan_kind_handwriting
  }

@Composable
private fun KindToggle(
  selected: ScanKind,
  onSelect: (ScanKind) -> Unit,
  enabled: Boolean,
  modifier: Modifier = Modifier,
) {
  val label = stringResource(R.string.scan_kind_label)
  SingleChoiceSegmentedButtonRow(modifier.semantics { contentDescription = label }) {
    ScanKind.entries.forEachIndexed { index, kind ->
      SegmentedButton(
        selected = kind == selected,
        onClick = { onSelect(kind) },
        enabled = enabled,
        shape = SegmentedButtonDefaults.itemShape(index, ScanKind.entries.size),
        colors = onCameraSegmentColors(),
        modifier = Modifier.heightIn(min = 48.dp).testTag("scan-kind-${kind.name.lowercase()}"),
      ) {
        Text(stringResource(kindLabel(kind)), maxLines = 1)
      }
    }
  }
}

@Composable
private fun PreviewArea(
  state: CaptureUiState,
  cameraGate: CameraGate,
  cameraFailed: Boolean,
  cameraReady: Boolean,
  showEmptyHint: Boolean,
  controller: CameraController,
  analyzer: LiveQuadAnalyzer?,
  liveQuad: LiveQuad?,
  pageSpent: Boolean,
  pageUnchanged: Boolean,
  autoWorks: Boolean,
  autoTaken: Int?,
  onLiveStopped: () -> Unit,
  onCameraReady: (Boolean) -> Unit,
  onCameraFailed: () -> Unit,
  onRetry: () -> Unit,
  onSystemCamera: () -> Unit,
  onGallery: () -> Unit,
  modifier: Modifier,
) {
  // True while the preview is shown, that is the permission is granted and the camera did not fail.
  var previewShown by remember { mutableStateOf(false) }
  Box(modifier.background(Color.Black)) {
    // The gate's explanation and the failure panel use the app's colours, so they sit on its surface.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
      cameraGate(Modifier.fillMaxSize(), onGallery) {
        if (cameraFailed) {
          CameraFailedPanel(onRetry = onRetry, onSystemCamera = onSystemCamera)
        } else {
          DisposableEffect(Unit) {
            previewShown = true
            onDispose { previewShown = false }
          }
          // The live outline runs while the camera is open, also behind the outline check, so a page
          // turned meanwhile is seen; it is drawn only while no photo waits for a check.
          val live = cameraReady && !state.full
          CameraPreview(
            controller = controller,
            analyzer = analyzer?.takeIf { live },
            onLiveStopped = onLiveStopped,
            onReady = onCameraReady,
            onFailed = onCameraFailed,
          )
        }
      }
    }
    val shownQuad = liveQuad?.takeIf { previewShown && cameraReady && state.pendingQuad == null }
    if (shownQuad != null) LiveQuadOverlay(shownQuad, Modifier.fillMaxSize())
    val opening = previewShown && !cameraReady && !cameraFailed
    val autoNow =
      when {
        !state.autoCapture || !cameraReady || state.pendingQuad != null -> null
        !autoWorks -> AutoStatus.UNAVAILABLE
        shownQuad == null -> AutoStatus.FIND
        pageSpent && pageUnchanged -> AutoStatus.UNCHANGED
        pageSpent -> AutoStatus.TAKEN
        else -> AutoStatus.HOLD
      }
    var auto by remember { mutableStateOf(autoNow) }
    LaunchedEffect(autoNow) {
      // An outline that drops out for a moment does not switch the text back and forth.
      if (autoNow == AutoStatus.FIND && auto != null && auto != AutoStatus.FIND) delay(AUTO_STATUS_SETTLE_MS)
      auto = autoNow
    }
    // The changing hints of automatic capture are not read aloud each time; the photo itself is,
    // and so is a page that looks unchanged, which automatic capture does not take.
    var polite = true
    val status =
      when {
        state.busy -> stringResource(R.string.scan_saving)
        state.full -> stringResource(R.string.scan_session_full, ScanRepository.MAX_PAGES)
        state.detecting -> stringResource(R.string.scan_detecting)
        // The shutter stays dimmed until the camera is open; this says why.
        opening -> stringResource(R.string.scan_camera_opening)
        autoTaken != null && state.pendingQuad == null -> stringResource(R.string.scan_auto_captured, autoTaken)
        autoNow == null -> if (state.pageCount == 0 && cameraReady && showEmptyHint) stringResource(R.string.scan_no_pages_yet) else null
        autoNow == AutoStatus.UNAVAILABLE -> stringResource(R.string.scan_auto_capture_unavailable)
        else -> {
          val shown = auto ?: autoNow
          polite = shown == AutoStatus.UNCHANGED
          when (shown) {
            AutoStatus.HOLD -> stringResource(R.string.scan_auto_capture_hold)
            AutoStatus.UNCHANGED -> stringResource(R.string.scan_auto_capture_unchanged)
            AutoStatus.TAKEN -> stringResource(R.string.scan_auto_capture_taken)
            else -> stringResource(R.string.scan_auto_capture_find)
          }
        }
      }
    if (status != null) {
      Row(
        Modifier
          .align(Alignment.TopCenter)
          .padding(12.dp)
          .widthIn(max = 480.dp)
          .background(StatusChip, RoundedCornerShape(16.dp))
          .border(1.dp, OnCameraChrome.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
          .padding(horizontal = 14.dp, vertical = 8.dp)
          .then(if (polite) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
          .testTag("scan-status"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (state.busy || state.detecting || opening) {
          CircularProgressIndicator(Modifier.size(16.dp), color = OnCameraChrome, strokeWidth = 2.dp)
        }
        Text(status, color = OnCameraChrome, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
      }
    }
  }
}

/** Binds the camera while the screen is resumed and shows its preview, fitted whole. */
@Composable
private fun CameraPreview(
  controller: CameraController,
  analyzer: LiveQuadAnalyzer?,
  onLiveStopped: () -> Unit,
  onReady: (Boolean) -> Unit,
  onFailed: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val currentReady by rememberUpdatedState(onReady)
  val currentFailed by rememberUpdatedState(onFailed)
  val currentLiveStopped by rememberUpdatedState(onLiveStopped)
  // Frames are analysed only while this preview is on screen; without an analyzer the last outline goes.
  DisposableEffect(controller, analyzer) {
    controller.setAnalyzer(analyzer)
    if (analyzer == null) currentLiveStopped()
    onDispose {
      controller.setAnalyzer(null)
      currentLiveStopped()
    }
  }
  val previewView =
    remember {
      PreviewView(context).apply {
        scaleType = PreviewView.ScaleType.FIT_CENTER
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
      }
    }
  DisposableEffect(lifecycleOwner, controller) {
    controller.preview.setSurfaceProvider(previewView.surfaceProvider)

    // The photo follows how the device is held, not the screen: a turn by 180 degrees keeps the
    // activity, and with auto-rotate locked the screen never turns at all. Without an orientation
    // sensor the display rotation is used, also after such a turn.
    val orientation =
      object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
          CameraController.surfaceRotation(degrees)?.let(controller::setTargetRotation)
        }
      }
    val displays = context.getSystemService(DisplayManager::class.java)
    val displayListener =
      object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
          previewView.display?.let { controller.setDisplayRotation(it.rotation) }
          if (!orientation.canDetectOrientation()) previewView.display?.let { controller.setTargetRotation(it.rotation) }
        }
      }

    fun follow(enabled: Boolean) {
      if (enabled) {
        if (orientation.canDetectOrientation()) orientation.enable()
        displays?.registerDisplayListener(displayListener, null)
      } else {
        orientation.disable()
        displays?.unregisterDisplayListener(displayListener)
      }
    }

    fun bind() {
      previewView.display?.let {
        controller.setTargetRotation(it.rotation)
        controller.setDisplayRotation(it.rotation)
      }
      follow(true)
      controller.bind(
        lifecycleOwner,
        onReady = { currentReady(it) },
        onFailure = {
          currentReady(false)
          currentFailed()
        },
      )
    }
    val observer =
      LifecycleEventObserver { _, event ->
        when (event) {
          Lifecycle.Event.ON_RESUME -> bind()
          Lifecycle.Event.ON_PAUSE -> {
            follow(false)
            currentReady(false)
            controller.release()
            currentLiveStopped()
          }
          else -> Unit
        }
      }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      follow(false)
      currentReady(false)
      controller.release()
    }
  }
  AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize().background(Color.Black).testTag("scan-preview"))
}

/**
 * The live page outline over the preview: a solid line for a well-supported outline, a dashed one
 * for a weak one. Decorative; the status line says what automatic capture is doing.
 */
@Composable
private fun LiveQuadOverlay(
  live: LiveQuad,
  modifier: Modifier,
) {
  val weak = live.detection.quality == QuadQuality.WEAK
  Canvas(modifier.testTag("scan-live-quad")) {
    val q = live.inView(size.width, size.height)
    val path =
      Path().apply {
        moveTo(q.topLeft.x, q.topLeft.y)
        lineTo(q.topRight.x, q.topRight.y)
        lineTo(q.bottomRight.x, q.bottomRight.y)
        lineTo(q.bottomLeft.x, q.bottomLeft.y)
        close()
      }
    drawPath(path, CameraAction.copy(alpha = 0.18f))
    val width = 3.dp.toPx()
    drawPath(
      path,
      CameraAction,
      style = Stroke(width = width, pathEffect = if (weak) PathEffect.dashPathEffect(floatArrayOf(4 * width, 3 * width)) else null),
    )
  }
}

@Composable
private fun CameraFailedPanel(
  onRetry: () -> Unit,
  onSystemCamera: () -> Unit,
) {
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Column(
      Modifier
        .widthIn(max = 480.dp)
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(24.dp)
        .testTag("scan-camera-failed"),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        stringResource(R.string.scan_camera_failed),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
      )
      Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("scan-retry")) {
        Text(stringResource(R.string.scan_retry), textAlign = TextAlign.Center)
      }
      OutlinedButton(
        onClick = onSystemCamera,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("scan-system-camera"),
      ) {
        Text(stringResource(R.string.scan_system_camera), textAlign = TextAlign.Center)
      }
    }
  }
}

@Composable
private fun ShutterButton(
  enabled: Boolean,
  onClick: () -> Unit,
  onBlocked: () -> Unit = {},
) {
  val label = stringResource(R.string.scan_capture)
  // A dimmed shutter still answers a tap with [onBlocked], which says why no photo is taken.
  Box(
    Modifier
      .size(76.dp)
      .clip(CircleShape)
      .border(4.dp, OnCameraChrome.copy(alpha = if (enabled) 1f else 0.4f), CircleShape)
      .padding(8.dp)
      .clip(CircleShape)
      .background(OnCameraChrome.copy(alpha = if (enabled) 1f else 0.3f))
      .clickable(role = Role.Button, onClickLabel = label, onClick = if (enabled) onClick else onBlocked)
      .semantics {
        contentDescription = label
        if (!enabled) disabled()
      }.testTag("scan-shutter"),
  )
}

@Composable
private fun GalleryButton(onClick: () -> Unit) {
  Column(
    Modifier
      .sizeIn(minWidth = 64.dp, minHeight = 56.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 4.dp)
      .testTag("scan-gallery"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Icon(painterResource(R.drawable.photo_library), contentDescription = null, tint = OnCameraChrome, modifier = Modifier.size(28.dp))
    Text(
      stringResource(R.string.scan_gallery),
      style = MaterialTheme.typography.labelLarge,
      color = OnCameraChrome,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
private fun PagesButton(
  state: CaptureUiState,
  onClick: (() -> Unit)?,
) {
  val label = stringResource(R.string.scan_open_pages, state.pageCount)
  val base =
    Modifier
      .sizeIn(minWidth = 64.dp, minHeight = 64.dp)
      .clip(RoundedCornerShape(12.dp))
  Box(
    (if (onClick != null) base.clickable(role = Role.Button, onClick = onClick) else base)
      .testTag("scan-pages")
      .clearAndSetSemantics { contentDescription = label }
      .padding(4.dp),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(56.dp)
        .clip(RoundedCornerShape(8.dp))
        .border(2.dp, OnCameraChrome.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
        .background(Color.DarkGray),
    ) {
      state.lastThumbnail?.let { PageThumbnail(it, Modifier.fillMaxSize()) }
    }
    Text(
      state.pageCount.toString(),
      color = Color.Black,
      style = MaterialTheme.typography.labelLarge,
      modifier =
        Modifier
          .align(Alignment.TopEnd)
          .background(OnCameraChrome, RoundedCornerShape(50))
          .padding(horizontal = 8.dp, vertical = 2.dp),
    )
  }
}

@Composable
private fun PagesPanel(
  state: CaptureUiState,
  onOpenPages: ((pageId: String?) -> Unit)?,
  onNext: (() -> Unit)?,
  modifier: Modifier,
) {
  Surface(
    modifier.testTag("scan-pages-panel"),
    color = MaterialTheme.colorScheme.surface,
    contentColor = MaterialTheme.colorScheme.onSurface,
  ) {
    Column(Modifier.fillMaxSize()) {
      val title = stringResource(R.string.scan_capture_pages, state.pageCount)
      val header =
        Modifier
          .fillMaxWidth()
          .heightIn(min = 56.dp)
          .semantics(mergeDescendants = true) { heading() }
          .testTag("scan-pages")
      Box(
        (if (onOpenPages != null) header.clickable(role = Role.Button) { onOpenPages(null) } else header)
          .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
      }
      if (state.pages.isEmpty()) {
        Text(
          stringResource(R.string.scan_no_pages_yet),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(16.dp).weight(1f),
        )
      } else {
        val grid = rememberLazyGridState()
        // A new page scrolls into view, so the last photo taken is always visible.
        LaunchedEffect(state.pages.size) { grid.animateScrollToItem(state.pages.lastIndex) }
        val openLabel = stringResource(R.string.scan_open_page)
        val processingLabel = stringResource(R.string.scan_processing)
        val failedLabel = stringResource(R.string.scan_processing_failed)
        LazyVerticalGrid(
          columns = GridCells.Fixed(2),
          state = grid,
          contentPadding = PaddingValues(12.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
          itemsIndexed(state.pages, key = { _, page -> page.id }) { index, page ->
            val label = stringResource(R.string.scan_page_number, index + 1)
            val cell =
              Modifier
                .clip(RoundedCornerShape(8.dp))
                .semantics(mergeDescendants = true) {
                  when {
                    page.processing -> stateDescription = processingLabel
                    page.failed -> stateDescription = failedLabel
                  }
                }
                .testTag("scan-page-$index")
            Column(
              if (onOpenPages != null) cell.clickable(role = Role.Button, onClickLabel = openLabel) { onOpenPages(page.id) } else cell,
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Box(
                Modifier
                  .fillMaxWidth()
                  .aspectRatio(0.75f)
                  .clip(RoundedCornerShape(8.dp))
                  .background(MaterialTheme.colorScheme.surfaceVariant),
              ) {
                PageThumbnail(page.thumbnail, Modifier.fillMaxSize())
                if (page.processing) ProcessingMark(Modifier.align(Alignment.BottomEnd).padding(6.dp))
                if (page.failed) FailedMark(Modifier.align(Alignment.BottomEnd).padding(6.dp))
              }
              Spacer(Modifier.height(4.dp))
              Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(bottom = 4.dp))
            }
          }
        }
      }
      onNext?.let {
        NextButton(
          count = state.pageCount,
          onClick = it,
          colors = ButtonDefaults.buttonColors(),
          modifier = Modifier.fillMaxWidth().padding(12.dp),
        )
      }
    }
  }
}

/** A small round progress mark on a page that is still being made. */
@Composable
private fun ProcessingMark(modifier: Modifier) {
  Box(
    modifier
      .size(28.dp)
      .background(StatusChip, CircleShape)
      .padding(6.dp)
      .testTag("scan-page-processing"),
  ) {
    CircularProgressIndicator(Modifier.fillMaxSize(), color = OnCameraChrome, strokeWidth = 2.dp)
  }
}

/** A small round warning mark on a page that could not be made; the page editor offers "Retry". */
@Composable
private fun FailedMark(modifier: Modifier) {
  Box(
    modifier
      .size(28.dp)
      .background(StatusChip, CircleShape)
      .padding(5.dp)
      .testTag("scan-page-failed"),
  ) {
    Icon(painterResource(R.drawable.warning), contentDescription = null, tint = WarningTint, modifier = Modifier.fillMaxSize())
  }
}

/**
 * The scanner's next step: opens the page editor with the pages taken so far. A filled button at
 * least 56 dp high with the page count, so the way on is never only the small pages header.
 */
@Composable
private fun NextButton(
  count: Int,
  onClick: () -> Unit,
  colors: ButtonColors,
  modifier: Modifier,
) {
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  Button(
    onClick = onClick,
    colors = colors,
    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    modifier = modifier.heightIn(min = 56.dp).testTag("scan-next"),
  ) {
    Text(
      pluralStringResource(R.plurals.scan_next_pages, count, count),
      style = MaterialTheme.typography.titleMedium,
      textAlign = TextAlign.Center,
      modifier = Modifier.weight(1f, fill = false),
    )
    Spacer(Modifier.width(8.dp))
    Icon(
      painterResource(R.drawable.chevron_right),
      contentDescription = null,
      modifier = Modifier.size(24.dp).graphicsLayer { if (rtl) scaleX = -1f },
    )
  }
}

/**
 * Light status and navigation bar icons while the scanner is shown, since its chrome is dark in
 * both themes; the icons the app had before come back when the scanner closes.
 */
@Composable
private fun LightSystemBarIcons() {
  val view = LocalView.current
  DisposableEffect(view) {
    val window = view.context.findActivity()?.window
    val controller = window?.let { WindowCompat.getInsetsController(it, view) }
    val lightStatus = controller?.isAppearanceLightStatusBars
    val lightNavigation = controller?.isAppearanceLightNavigationBars
    controller?.isAppearanceLightStatusBars = false
    controller?.isAppearanceLightNavigationBars = false
    onDispose {
      lightStatus?.let { controller.isAppearanceLightStatusBars = it }
      lightNavigation?.let { controller.isAppearanceLightNavigationBars = it }
    }
  }
}

private tailrec fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

/**
 * A small copy of a page image, decoded off the main thread with smooth downscaling (a black and
 * white page stays legible) and kept in the editor's thumbnail cache. A new file keeps the previous
 * image until it is decoded, so a page does not flash blank when its processed image arrives. A new
 * file that cannot be decoded (low memory) is tried once more; if it still fails the cell goes
 * blank rather than keep showing an image the page no longer has, such as a replaced photo.
 */
@Composable
private fun PageThumbnail(
  file: File,
  modifier: Modifier,
) {
  // The image drawn and the name of its file.
  val shown by produceState(PageThumbnails.cached(file)?.let { file.name to it }, file.path) {
    val loaded =
      PageThumbnails.cached(file)
        ?: PageThumbnails.load(file, THUMBNAIL_SIDE)
        ?: delay(THUMBNAIL_RETRY_MS).let { PageThumbnails.load(file, THUMBNAIL_SIDE) }
    value = loaded?.let { file.name to it }
  }
  shown?.let { (name, bitmap) ->
    Image(
      bitmap.asImageBitmap(),
      contentDescription = null,
      contentScale = ContentScale.Crop,
      modifier = modifier.testTag("scan-thumb:$name"),
    )
  }
}

/** Shorter side, in pixels, a panel thumbnail is decoded to at least. */
private const val THUMBNAIL_SIDE = 256

/** Wait before a thumbnail that could not be decoded is tried once more. */
private const val THUMBNAIL_RETRY_MS = 300L
