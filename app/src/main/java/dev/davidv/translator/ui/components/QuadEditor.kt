/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.translator_align.DocumentDetection
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size as GeometrySize

private const val HANDLE_HIT_RADIUS_PX = 80f
private const val HANDLE_DRAW_RADIUS_PX = 18f
private val CORNER_TARGET_SIZE = 48.dp

@Composable
internal fun QuadEditorCanvas(
  image: ImageBitmap,
  originalBitmap: Bitmap,
  imageSize: IntSize,
  corners: List<Offset>,
  onCornersChange: (List<Offset>) -> Unit,
  detectQuad: suspend (Bitmap) -> DocumentDetection?,
  onDetectingChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  var canvasSize by remember { mutableStateOf(IntSize.Zero) }
  var viewScale by remember(imageSize) { mutableStateOf(1f) }
  var viewOffset by remember(imageSize) { mutableStateOf(Offset.Zero) }

  val currentCorners by rememberUpdatedState(corners)
  val currentOnChange by rememberUpdatedState(onCornersChange)
  val currentDetect by rememberUpdatedState(detectQuad)
  val currentOriginal by rememberUpdatedState(originalBitmap)
  val currentOnDetecting by rememberUpdatedState(onDetectingChange)
  val scope = rememberCoroutineScope()
  val touchSlopPx = with(LocalDensity.current) { 6.dp.toPx() }
  // The corner under the finger, shown enlarged in a loupe while it is dragged.
  var dragged by remember { mutableStateOf(-1) }
  val loupeRadiusPx = with(LocalDensity.current) { LOUPE_RADIUS.toPx() }
  val loupeMarginPx = with(LocalDensity.current) { 12.dp.toPx() }
  val loupeRing = MaterialTheme.colorScheme.primary

  fun displayedRect(canvas: IntSize): DisplayRect {
    val base = computeFitCenter(canvas, imageSize)
    val w = base.size.width * viewScale
    val h = base.size.height * viewScale
    val center = Offset(canvas.width / 2f, canvas.height / 2f)
    val offset =
      Offset(
        center.x - w * 0.5f + viewOffset.x,
        center.y - h * 0.5f + viewOffset.y,
      )
    return DisplayRect(offset, GeometrySize(w, h))
  }

  // Re-run detection on the original-image region currently visible in the canvas. Maps the
  // returned corners back into original-image coordinates. The same trick as the PoC: the
  // model is more confident when the document fills most of its 256x256 input.
  suspend fun redetectVisible() {
    val cs = canvasSize
    if (cs == IntSize.Zero) return
    val display = displayedRect(cs)
    if (display.size.width <= 0f || display.size.height <= 0f) return
    val sX = imageSize.width / display.size.width
    val sY = imageSize.height / display.size.height
    val imgLeft = ((-display.offset.x) * sX).toInt().coerceIn(0, imageSize.width - 1)
    val imgTop = ((-display.offset.y) * sY).toInt().coerceIn(0, imageSize.height - 1)
    val imgRight = ((cs.width - display.offset.x) * sX).toInt().coerceIn(imgLeft + 1, imageSize.width)
    val imgBottom = ((cs.height - display.offset.y) * sY).toInt().coerceIn(imgTop + 1, imageSize.height)
    val w = imgRight - imgLeft
    val h = imgBottom - imgTop
    if (w < 64 || h < 64) return
    currentOnDetecting(true)
    val source = currentOriginal
    val cropped =
      withContext(Dispatchers.IO) {
        runCatching { Bitmap.createBitmap(source, imgLeft, imgTop, w, h) }.getOrNull()
      }
    if (cropped == null) {
      currentOnDetecting(false)
      return
    }
    val detection = runCatching { currentDetect(cropped) }.getOrNull()
    // createBitmap returns `source` unchanged when the crop covers the whole image (zoomed
    // out); recycling it would destroy the bitmap still being drawn on the canvas.
    if (cropped !== source) cropped.recycle()
    currentOnDetecting(false)
    if (detection != null) {
      val inOriginal =
        quadToOffsets(detection.quad).map {
          Offset(it.x + imgLeft, it.y + imgTop)
        }
      currentOnChange(inOriginal)
    }
  }

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .onSizeChanged { canvasSize = it }
        .pointerInput(canvasSize, imageSize) {
          if (canvasSize == IntSize.Zero) return@pointerInput
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val downPos = down.position

            val display = displayedRect(canvasSize)
            val screenHandles = currentCorners.map { it.imageToScreen(display, imageSize) }
            val closestEntry =
              screenHandles.withIndex()
                .map { (i, h) -> i to (h - downPos).getDistance() }
                .minByOrNull { it.second }
            val cornerIdx = closestEntry?.takeIf { it.second <= HANDLE_HIT_RADIUS_PX }?.first ?: -1

            var mode = GestureMode.Pending
            var totalMovement = Offset.Zero
            var lastCentroid = downPos
            var lastSpread = 0f
            var didView = false

            while (true) {
              val event = awaitPointerEvent()
              val pressed = event.changes.filter { it.pressed }
              if (pressed.isEmpty()) break

              if (pressed.size >= 2) {
                val centroid =
                  pressed.fold(Offset.Zero) { acc, c -> acc + c.position } /
                    pressed.size.toFloat()
                val spread =
                  pressed
                    .map { (it.position - centroid).getDistance() }
                    .average().toFloat()
                if (mode == GestureMode.MultiTouch && lastSpread > 0f && spread > 0f) {
                  val scaleFactor = spread / lastSpread
                  val displayBefore = displayedRect(canvasSize)
                  val imgFocus = centroid.screenToImage(displayBefore, imageSize)
                  viewScale = (viewScale * scaleFactor).coerceIn(0.5f, 12f)
                  val displayAfter = displayedRect(canvasSize)
                  val newScreenFocus = imgFocus.imageToScreen(displayAfter, imageSize)
                  viewOffset = viewOffset + (centroid - newScreenFocus) +
                    (centroid - lastCentroid)
                  didView = true
                } else {
                  mode = GestureMode.MultiTouch
                }
                lastCentroid = centroid
                lastSpread = spread
                pressed.forEach { it.consume() }
                continue
              }

              if (mode == GestureMode.MultiTouch) {
                pressed.forEach { it.consume() }
                continue
              }

              val change = pressed[0]
              val drag = change.positionChange()
              totalMovement += drag

              if (cornerIdx >= 0 && mode != GestureMode.Pan) {
                if (drag != Offset.Zero) {
                  val d = displayedRect(canvasSize)
                  val scale = d.size.width / imageSize.width
                  val imgDelta = Offset(drag.x / scale, drag.y / scale)
                  val updated =
                    currentCorners.toMutableList().apply {
                      val cur = this[cornerIdx]
                      this[cornerIdx] =
                        Offset(
                          (cur.x + imgDelta.x).coerceIn(0f, imageSize.width.toFloat()),
                          (cur.y + imgDelta.y).coerceIn(0f, imageSize.height.toFloat()),
                        )
                    }
                  currentOnChange(updated)
                  mode = GestureMode.CornerDrag
                  dragged = cornerIdx
                  change.consume()
                }
              } else if (cornerIdx < 0 && (totalMovement.getDistance() > touchSlopPx || mode == GestureMode.Pan)) {
                viewOffset += drag
                didView = true
                mode = GestureMode.Pan
                change.consume()
              }
            }

            dragged = -1
            if (didView) {
              scope.launch { redetectVisible() }
            }
          }
        },
  ) {
    androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
      val display = displayedRect(IntSize(size.width.toInt(), size.height.toInt()))
      drawImage(
        image = image,
        dstOffset = IntOffset(display.offset.x.toInt(), display.offset.y.toInt()),
        dstSize =
          IntSize(
            display.size.width.toInt().coerceAtLeast(1),
            display.size.height.toInt().coerceAtLeast(1),
          ),
      )
      val screenHandles = corners.map { it.imageToScreen(display, imageSize) }
      drawQuadOverlay(screenHandles)
      corners.getOrNull(dragged)?.let { corner ->
        drawLoupe(image, imageSize, display, corner, screenHandles[dragged], loupeRadiusPx, loupeMarginPx, loupeRing)
      }
    }
    QuadCornerSemantics(
      corners = corners,
      display = if (canvasSize == IntSize.Zero) null else displayedRect(canvasSize),
      imageSize = imageSize,
    )
  }
}

private enum class GestureMode { Pending, CornerDrag, Pan, MultiTouch }

/** Radius of the loupe that enlarges the dragged corner. */
private val LOUPE_RADIUS = 64.dp

/** How much larger than the page on screen the loupe shows the dragged corner. */
private const val LOUPE_ZOOM = 3f

/**
 * Draws the photo around [corner] (image pixels) enlarged [LOUPE_ZOOM] times in a circle with a
 * cross at the corner, in the top corner of the canvas away from the finger at [finger], so a
 * shaky finger can still place the corner exactly on the page edge it covers.
 */
private fun DrawScope.drawLoupe(
  image: ImageBitmap,
  imageSize: IntSize,
  display: DisplayRect,
  corner: Offset,
  finger: Offset,
  radius: Float,
  margin: Float,
  ring: Color,
) {
  val onLeft = finger.x > size.width / 2f
  val center = Offset(if (onLeft) margin + radius else size.width - margin - radius, margin + radius)
  val screenPerImage = display.size.width / imageSize.width
  // Image pixels the loupe's diameter covers.
  val span = (2f * radius / (screenPerImage * LOUPE_ZOOM)).coerceAtLeast(1f)
  val srcLeft = (corner.x - span / 2f).roundToInt()
  val srcTop = (corner.y - span / 2f).roundToInt()
  val circle = Path().apply { addOval(Rect(center, radius)) }
  clipPath(circle) {
    drawRect(Color.Black, topLeft = center - Offset(radius, radius), size = GeometrySize(2f * radius, 2f * radius))
    // The source is clipped to the image, and its place in the loupe moves with it.
    val left = srcLeft.coerceIn(0, imageSize.width - 1)
    val top = srcTop.coerceIn(0, imageSize.height - 1)
    val right = (srcLeft + span.roundToInt()).coerceIn(left + 1, imageSize.width)
    val bottom = (srcTop + span.roundToInt()).coerceIn(top + 1, imageSize.height)
    val zoom = 2f * radius / span
    drawImage(
      image = image,
      srcOffset = IntOffset(left, top),
      srcSize = IntSize(right - left, bottom - top),
      dstOffset =
        IntOffset(
          (center.x - radius + (left - srcLeft) * zoom).roundToInt(),
          (center.y - radius + (top - srcTop) * zoom).roundToInt(),
        ),
      dstSize = IntSize(((right - left) * zoom).roundToInt().coerceAtLeast(1), ((bottom - top) * zoom).roundToInt().coerceAtLeast(1)),
    )
  }
  val arm = radius * 0.3f
  drawLine(ring, center - Offset(arm, 0f), center + Offset(arm, 0f), strokeWidth = 2f)
  drawLine(ring, center - Offset(0f, arm), center + Offset(0f, arm), strokeWidth = 2f)
  drawCircle(ring, radius, center, style = Stroke(width = 4f))
}

private val CORNER_LABELS =
  intArrayOf(
    R.string.a11y_quad_corner_top_left,
    R.string.a11y_quad_corner_top_right,
    R.string.a11y_quad_corner_bottom_right,
    R.string.a11y_quad_corner_bottom_left,
  )

/**
 * Invisible touch targets laid over the drawn corner handles. They carry the accessibility labels
 * and test tags that the canvas draw calls cannot. They consume no pointer input, so dragging is
 * handled by the editor canvas alone.
 */
@Composable
private fun QuadCornerSemantics(
  corners: List<Offset>,
  display: DisplayRect?,
  imageSize: IntSize,
) {
  if (display == null || corners.size != 4) return
  val targetPx = with(LocalDensity.current) { CORNER_TARGET_SIZE.roundToPx() }
  corners.forEachIndexed { index, corner ->
    val center = corner.imageToScreen(display, imageSize)
    val label = stringResource(CORNER_LABELS[index])
    Box(
      modifier =
        Modifier
          .offset { IntOffset(center.x.roundToInt() - targetPx / 2, center.y.roundToInt() - targetPx / 2) }
          .size(CORNER_TARGET_SIZE)
          .semantics { contentDescription = label }
          .testTag("quad-corner-$index"),
    )
  }
}

internal data class DisplayRect(val offset: Offset, val size: GeometrySize)

internal fun computeFitCenter(
  canvas: IntSize,
  image: IntSize,
): DisplayRect {
  if (canvas.width <= 0 || canvas.height <= 0) {
    return DisplayRect(Offset.Zero, GeometrySize.Zero)
  }
  val scale =
    minOf(
      canvas.width.toFloat() / image.width,
      canvas.height.toFloat() / image.height,
    )
  val w = image.width * scale
  val h = image.height * scale
  val ox = (canvas.width - w) * 0.5f
  val oy = (canvas.height - h) * 0.5f
  return DisplayRect(Offset(ox, oy), GeometrySize(w, h))
}

internal fun Offset.imageToScreen(
  display: DisplayRect,
  image: IntSize,
): Offset {
  if (image.width == 0 || image.height == 0) return display.offset
  val scaleX = display.size.width / image.width
  val scaleY = display.size.height / image.height
  return Offset(display.offset.x + x * scaleX, display.offset.y + y * scaleY)
}

internal fun Offset.screenToImage(
  display: DisplayRect,
  image: IntSize,
): Offset {
  if (display.size.width == 0f || display.size.height == 0f) return Offset.Zero
  val scaleX = image.width.toFloat() / display.size.width
  val scaleY = image.height.toFloat() / display.size.height
  return Offset((x - display.offset.x) * scaleX, (y - display.offset.y) * scaleY)
}

internal fun DrawScope.drawQuadOverlay(screenCorners: List<Offset>) {
  if (screenCorners.size != 4) return
  val path =
    Path().apply {
      moveTo(screenCorners[0].x, screenCorners[0].y)
      lineTo(screenCorners[1].x, screenCorners[1].y)
      lineTo(screenCorners[2].x, screenCorners[2].y)
      lineTo(screenCorners[3].x, screenCorners[3].y)
      close()
    }
  drawPath(path, color = Color(0x6633CCFF), style = Stroke(width = 4f))
  screenCorners.forEach { c ->
    drawCircle(color = Color.White, radius = HANDLE_DRAW_RADIUS_PX, center = c)
    drawCircle(color = Color(0xFF1976D2), radius = HANDLE_DRAW_RADIUS_PX * 0.65f, center = c)
  }
}

internal fun quadToOffsets(quad: DocumentQuad): List<Offset> =
  listOf(
    Offset(quad.topLeft.x, quad.topLeft.y),
    Offset(quad.topRight.x, quad.topRight.y),
    Offset(quad.bottomRight.x, quad.bottomRight.y),
    Offset(quad.bottomLeft.x, quad.bottomLeft.y),
  )

internal fun offsetsToQuad(corners: List<Offset>): DocumentQuad? {
  if (corners.size != 4) return null
  return DocumentQuad(
    topLeft = DocumentPoint(corners[0].x, corners[0].y),
    topRight = DocumentPoint(corners[1].x, corners[1].y),
    bottomRight = DocumentPoint(corners[2].x, corners[2].y),
    bottomLeft = DocumentPoint(corners[3].x, corners[3].y),
  )
}
