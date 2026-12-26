package dev.davidv.translator.library.scan.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.QuadEditorCanvas
import dev.davidv.translator.ui.components.computeFitCenter
import dev.davidv.translator.ui.components.drawQuadOverlay
import dev.davidv.translator.ui.components.imageToScreen
import dev.davidv.translator.ui.components.offsetsToQuad
import dev.davidv.translator.ui.components.quadToOffsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File

/** Longest side of the copy of the photo the outline is shown on; the original stays on disk. */
internal const val PREVIEW_MAX_SIDE = 1600

/** A downscaled copy of a page photo and the factor from original pixels to its pixels. */
internal class PreviewImage(
  val bitmap: Bitmap,
  val image: ImageBitmap,
  val scale: Float,
)

/**
 * Shows a captured page with its detected outline for a quick check. "Accept" keeps the outline,
 * "Always accept" keeps it and stops asking for good outlines, and "Adjust" switches to the corner
 * editor, after which "Accept" keeps the edited corners. A bad outline arrives already in the
 * editor with [hint] above it. Back keeps the outline shown. When more than one outline is
 * [waiting], "Fix later" leaves all of them as stored ([onFixLater]) for the page editor, so a
 * batch of hard pages does not hold the camera. It covers the scanner, which keeps it clear of the
 * system bars.
 *
 * Corners are edited on a copy of at most [PREVIEW_MAX_SIDE] pixels and mapped back to original
 * pixels, so a 12 MP photo never has to be decoded in full.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuadConfirmSheet(
  pending: PendingQuad,
  hint: String?,
  onAccept: (quad: DocumentQuad, alwaysAccept: Boolean) -> Unit,
  onCorrect: () -> Unit,
  modifier: Modifier = Modifier,
  waiting: Int = 1,
  onFixLater: () -> Unit = {},
  onDismiss: () -> Unit = {},
) {
  var previewFailed by remember(pending.image) { mutableStateOf(false) }
  val preview by produceState<PreviewImage?>(null, pending.image) {
    value = withContext(Dispatchers.IO) { loadPreview(pending.image) }
    previewFailed = value == null
  }
  var corners by remember(pending.pageId) { mutableStateOf<List<Offset>?>(null) }
  var edited by remember(pending.pageId) { mutableStateOf(false) }

  fun accept(always: Boolean) {
    val scale = preview?.scale
    val shown = corners
    val quad =
      if (!edited || scale == null || shown == null) {
        pending.quad
      } else {
        offsetsToQuad(shown.map { Offset(it.x / scale, it.y / scale) }) ?: pending.quad
      }
    onAccept(quad, always)
  }

  // Back keeps corners the user moved; untouched corners are left unchecked, not confirmed, so the
  // page editor still asks for them.
  BackHandler { if (edited) accept(always = false) else onDismiss() }
  Surface(modifier.fillMaxSize().testTag("scan-quad-sheet"), color = MaterialTheme.colorScheme.surface) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
      val wide = maxWidth > maxHeight
      val sideWidth = maxWidth * 0.3f
      val title = hint ?: stringResource(if (pending.editing) R.string.scan_quad_check else R.string.scan_quad_confirm_title)
      val imageArea: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
          val loaded = preview
          if (loaded == null && previewFailed) {
            Text(
              stringResource(R.string.scan_preview_unavailable),
              color = Color.White,
              style = MaterialTheme.typography.bodyLarge,
              textAlign = TextAlign.Center,
              modifier = Modifier.padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("scan-quad-unavailable"),
            )
          } else if (loaded == null) {
            CircularProgressIndicator()
          } else {
            val size = IntSize(loaded.bitmap.width, loaded.bitmap.height)
            val shown = corners ?: quadToOffsets(pending.quad.scaled(loaded.scale))
            if (pending.editing) {
              QuadEditorCanvas(
                image = loaded.image,
                originalBitmap = loaded.bitmap,
                imageSize = size,
                corners = shown,
                onCornersChange = {
                  corners = it
                  edited = true
                },
                detectQuad = { null },
                onDetectingChange = {},
                modifier = Modifier.fillMaxSize().testTag("scan-quad-editor"),
              )
            } else {
              OutlinePreview(loaded.image, size, shown, Modifier.fillMaxSize().testTag("scan-quad-preview"))
            }
          }
        }
      }
      val buttons: @Composable (Modifier) -> Unit = { each ->
        if (!pending.editing) {
          OutlinedButton(
            onClick = { accept(always = true) },
            modifier = each.heightIn(min = 48.dp).testTag("scan-quad-always"),
          ) { Text(stringResource(R.string.scan_quad_always_accept), textAlign = TextAlign.Center) }
          OutlinedButton(
            onClick = onCorrect,
            modifier = each.heightIn(min = 48.dp).testTag("scan-quad-correct"),
          ) { Text(stringResource(R.string.scan_quad_correct), textAlign = TextAlign.Center) }
        }
        if (waiting > 1) {
          TextButton(
            onClick = onFixLater,
            modifier = each.heightIn(min = 48.dp).testTag("scan-quad-fix-later"),
          ) { Text(pluralStringResource(R.plurals.scan_quad_fix_later, waiting, waiting), textAlign = TextAlign.Center) }
        }
        Button(
          onClick = { accept(always = false) },
          modifier = each.heightIn(min = 48.dp).testTag("scan-quad-accept"),
        ) { Text(stringResource(R.string.scan_quad_accept), textAlign = TextAlign.Center) }
      }
      val titleText: @Composable () -> Unit = {
        Text(
          title,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
      }
      if (wide) {
        Row(Modifier.fillMaxSize()) {
          imageArea(Modifier.weight(1f).fillMaxHeight())
          Column(
            Modifier
              .widthIn(min = 200.dp, max = 320.dp)
              .width(sideWidth)
              .fillMaxHeight()
              .verticalScroll(rememberScrollState())
              .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            titleText()
            buttons(Modifier.fillMaxWidth())
          }
        }
      } else {
        Column(Modifier.fillMaxSize()) {
          Box(Modifier.fillMaxWidth().padding(16.dp)) { titleText() }
          imageArea(Modifier.weight(1f).fillMaxWidth())
          FlowRow(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) { buttons(Modifier) }
        }
      }
    }
  }
}

/** The photo fitted into the area with the outline drawn over it. */
@Composable
private fun OutlinePreview(
  image: ImageBitmap,
  size: IntSize,
  corners: List<Offset>,
  modifier: Modifier,
) {
  Canvas(modifier) {
    val display = computeFitCenter(IntSize(this.size.width.toInt(), this.size.height.toInt()), size)
    drawImage(
      image = image,
      dstOffset = IntOffset(display.offset.x.toInt(), display.offset.y.toInt()),
      dstSize = IntSize(display.size.width.toInt().coerceAtLeast(1), display.size.height.toInt().coerceAtLeast(1)),
    )
    drawQuadOverlay(corners.map { it.imageToScreen(display, size) })
  }
}

internal fun DocumentQuad.scaled(factor: Float): DocumentQuad =
  DocumentQuad(
    topLeft = DocumentPoint(topLeft.x * factor, topLeft.y * factor),
    topRight = DocumentPoint(topRight.x * factor, topRight.y * factor),
    bottomRight = DocumentPoint(bottomRight.x * factor, bottomRight.y * factor),
    bottomLeft = DocumentPoint(bottomLeft.x * factor, bottomLeft.y * factor),
  )

/**
 * Decodes [file] with a longest side of at most [maxSide] pixels; null when it cannot be read or
 * memory runs out. The file is decoded at the largest power-of-two reduction that keeps at least
 * [maxSide] pixels and then scaled down to [maxSide], so the copy that is kept holds at most
 * [maxSide] pixels per side while a reduction never halves the detail more than needed.
 */
internal fun loadPreview(
  file: File,
  maxSide: Int = PREVIEW_MAX_SIDE,
): PreviewImage? {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(file.path, bounds)
  if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
  var sample = 1
  while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
  val options = BitmapFactory.Options().apply { inSampleSize = sample }
  val decoded =
    try {
      BitmapFactory.decodeFile(file.path, options)
    } catch (_: OutOfMemoryError) {
      null
    } ?: return null
  val bitmap = fitWithin(decoded, maxSide) ?: return null
  return PreviewImage(bitmap, bitmap.asImageBitmap(), bitmap.width.toFloat() / bounds.outWidth)
}

/** [bitmap] scaled down so its longest side is at most [maxSide]; the larger copy is freed. */
private fun fitWithin(
  bitmap: Bitmap,
  maxSide: Int,
): Bitmap? {
  val long = maxOf(bitmap.width, bitmap.height)
  if (long <= maxSide) return bitmap
  val width = (bitmap.width.toLong() * maxSide / long).toInt().coerceAtLeast(1)
  val height = (bitmap.height.toLong() * maxSide / long).toInt().coerceAtLeast(1)
  return try {
    Bitmap.createScaledBitmap(bitmap, width, height, true)
  } catch (_: OutOfMemoryError) {
    null
  } finally {
    bitmap.recycle()
  }
}
