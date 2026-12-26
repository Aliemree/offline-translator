package dev.davidv.translator.library.scan.editor

import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.capture.PreviewImage
import dev.davidv.translator.library.scan.capture.loadPreview
import dev.davidv.translator.library.scan.export.PageImageShare
import dev.davidv.translator.library.scan.export.shareFile
import dev.davidv.translator.library.scan.session.ScanRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Longest side, in pixels, the page is decoded to for the full-screen view. */
private const val PREVIEW_SIDE = 2400

/** Largest zoom of the full-screen view, and the zoom a double tap toggles to. */
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** Above this zoom the full image is drawn, since the smooth copy has only the view's pixels. */
private const val SMOOTH_ZOOM_LIMIT = 1.2f

/**
 * Page [pageId] of scan session [sessionId] full screen: the processed page, zoomed with two
 * fingers or a double tap and moved with one finger. Holding "Show original" shows the original
 * photo until the finger lifts; with TalkBack a double tap switches between the two. Both images
 * are kept loaded, so the switch is immediate. Without a processed page (still processing, or
 * processing failed) the original is shown with a note.
 */
@Composable
fun PagePreviewScreen(
  sessionId: String,
  pageId: String,
  onBack: () -> Unit,
) {
  val app = LocalContext.current.applicationContext as TranslatorApplication
  PagePreviewScreen(app.scanRepository, sessionId, pageId, onBack)
}

@Composable
internal fun PagePreviewScreen(
  repo: ScanRepository,
  sessionId: String,
  pageId: String,
  onBack: () -> Unit,
) {
  val session by produceState<ScanSessionEntity?>(null, sessionId) {
    value = runCatching { repo.session(sessionId) }.getOrNull()
  }
  val rows by remember(sessionId) { repo.observePages(sessionId).catch { emit(emptyList()) } }
    .collectAsStateWithLifecycle(emptyList<ScanPageEntity>())
  val index = rows.indexOfFirst { it.id == pageId }
  val page = rows.getOrNull(index)
  val current = session
  val processed = page?.processedName?.let { repo.files.processed(sessionId, it) }
  val original = if (page != null && current != null) repo.files.original(current, page.originalName) else null

  var holding by remember { mutableStateOf(false) }
  val showingOriginal = holding || processed == null
  // Both images are loaded once and kept, so holding "Show original" switches at once.
  var viewSize by remember { mutableStateOf(IntSize.Zero) }
  val originalView = rememberPageView(original, viewSize)
  val processedView = rememberPageView(processed, viewSize)
  val shown = if (showingOriginal) originalView else processedView
  val image = shown.image
  val fitted = shown.fitted
  val failed = shown.failed

  var zoom by remember(pageId) { mutableFloatStateOf(1f) }
  var pan by remember(pageId) { mutableStateOf(Offset.Zero) }

  Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
      Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp).testTag("preview-back")) {
          Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back), tint = Color.White)
        }
        Text(
          if (index >= 0) stringResource(R.string.scan_page_number, index + 1) else "",
          style = MaterialTheme.typography.titleLarge,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (page != null && processed == null) {
          // No processed page yet, or its processing failed: either way the original is shown.
          Text(stringResource(R.string.scan_showing_original), style = MaterialTheme.typography.labelLarge)
        }
        if (processed != null && index >= 0) {
          val context = LocalContext.current
          val scope = rememberCoroutineScope()
          IconButton(
            onClick = {
              scope.launch {
                val shared =
                  withContext(Dispatchers.IO) {
                    try {
                      PageImageShare.prepare(processed, File(context.cacheDir, "okumahane-tmp/share"), index + 1)
                    } catch (e: IOException) {
                      Log.w("PagePreview", "Preparing the page to share failed: ${e.javaClass.simpleName}")
                      null
                    } catch (e: SecurityException) {
                      Log.w("PagePreview", "Preparing the page to share was refused: ${e.javaClass.simpleName}")
                      null
                    }
                  }
                val sent = shared != null && shareFile(context, shared, "image/jpeg")
                if (!sent) Toast.makeText(context, R.string.scan_share_unavailable, Toast.LENGTH_SHORT).show()
              }
            },
            modifier = Modifier.size(48.dp).testTag("preview-share"),
          ) {
            Icon(painterResource(R.drawable.share), contentDescription = stringResource(R.string.scan_share_page), tint = Color.White)
          }
        }
      }
      Box(
        Modifier
          .weight(1f)
          .fillMaxWidth()
          // A zoomed page stays inside its area; the bar with Back and Share stays in view.
          .clipToBounds()
          .onSizeChanged { viewSize = it }
          .pointerInput(pageId) {
            detectTransformGestures { _, move, scale, _ ->
              val next = (zoom * scale).coerceIn(1f, MAX_ZOOM)
              // The page never leaves the view: it moves at most by the part enlarged past its edges.
              val limitX = (next - 1f) * size.width / 2f
              val limitY = (next - 1f) * size.height / 2f
              val moved = pan + move
              pan = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
              zoom = next
            }
          }.pointerInput(pageId) {
            detectTapGestures(
              onDoubleTap = {
                zoom = if (zoom > 1f) 1f else DOUBLE_TAP_ZOOM
                pan = Offset.Zero
              },
            )
          },
        contentAlignment = Alignment.Center,
      ) {
        val loaded = image
        when {
          loaded != null ->
            Image(
              fitted?.takeIf { zoom < SMOOTH_ZOOM_LIMIT } ?: loaded.image,
              contentDescription =
                stringResource(if (showingOriginal) R.string.scan_show_original else R.string.scan_preview),
              contentScale = ContentScale.Fit,
              modifier =
                Modifier
                  .fillMaxSize()
                  .graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = pan.x
                    translationY = pan.y
                  }.testTag(if (showingOriginal) "preview-original" else "preview-processed"),
            )
          failed ->
            Text(
              stringResource(R.string.scan_preview_unavailable),
              textAlign = TextAlign.Center,
              modifier = Modifier.padding(24.dp),
            )
          else -> CircularProgressIndicator(color = Color.White)
        }
      }
      if (processed != null) {
        ShowOriginalButton(
          holding = holding,
          onHold = { holding = it },
          modifier = Modifier.align(Alignment.CenterHorizontally).padding(16.dp),
        )
      }
    }
  }
}

/** A page image for the full-screen view: [image] once loaded, [failed] when unreadable. */
private class PageView(
  val image: PreviewImage?,
  val fitted: ImageBitmap?,
  val failed: Boolean,
)

/**
 * The image at [file] loaded for the full-screen view, with a copy scaled smoothly to [viewSize]
 * for the unzoomed view, because drawing the large image several times smaller breaks the thin
 * strokes of a black-and-white page into dots. Kept while [file] stays the same.
 */
@Composable
private fun rememberPageView(
  file: File?,
  viewSize: IntSize,
): PageView {
  var failed by remember(file?.path) { mutableStateOf(false) }
  val image by produceState<PreviewImage?>(null, file?.path) {
    value = null
    value = file?.let { withContext(Dispatchers.IO) { loadPreview(it, PREVIEW_SIDE) } }
    failed = file != null && value == null
  }
  val fitted by produceState<ImageBitmap?>(null, image, viewSize) {
    val loaded = image
    value = null
    if (loaded != null && viewSize != IntSize.Zero) {
      value = withContext(Dispatchers.Default) { scaleSmooth(loaded.bitmap, viewSize.width, viewSize.height).asImageBitmap() }
    }
  }
  return PageView(image, fitted, failed)
}

/**
 * Shows the original while pressed. A press-and-hold cannot be performed through TalkBack, so its
 * click action switches between the original and the processed page instead.
 */
@Composable
private fun ShowOriginalButton(
  holding: Boolean,
  onHold: (Boolean) -> Unit,
  modifier: Modifier,
) {
  val label = stringResource(R.string.scan_show_original)
  val state = stringResource(if (holding) R.string.scan_show_original else R.string.scan_preview)
  val shape = RoundedCornerShape(50)
  Box(
    modifier
      .heightIn(min = 56.dp)
      .widthIn(min = 200.dp)
      .clip(shape)
      .background(if (holding) Color.White else Color.White.copy(alpha = 0.12f))
      .border(1.dp, Color.White.copy(alpha = 0.6f), shape)
      .pointerInput(Unit) {
        detectTapGestures(
          onPress = {
            onHold(true)
            try {
              awaitRelease()
            } finally {
              onHold(false)
            }
          },
        )
      }.semantics(mergeDescendants = true) {
        role = Role.Button
        contentDescription = label
        stateDescription = state
        onClick(label) {
          onHold(!holding)
          true
        }
      }.testTag("preview-show-original"),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      label,
      color = if (holding) Color.Black else Color.White,
      style = MaterialTheme.typography.labelLarge,
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
    )
  }
}
