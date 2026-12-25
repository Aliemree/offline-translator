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

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.IntentCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.uppercaseForUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.translator_align.DocumentDetection
import uniffi.translator_align.DocumentQuad

private const val TAG = "DocAlignActivity"
private const val HANDLE_HIT_RADIUS_PX = 80f
private const val HANDLE_DRAW_RADIUS_PX = 18f

class DocAlignActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )

    val inputUri: Uri =
      IntentCompat.getParcelableExtra(intent, EXTRA_INPUT_URI, Uri::class.java)
        ?: run {
          Log.e(TAG, "missing input URI")
          finishWithCancel()
          return
        }
    val outputUri: Uri =
      IntentCompat.getParcelableExtra(intent, EXTRA_OUTPUT_URI, Uri::class.java)
        ?: run {
          Log.e(TAG, "missing output URI")
          finishWithCancel()
          return
        }

    setContent {
      DocAlignScreen(
        inputUri = inputUri,
        onCancel = { finishWithCancel() },
        onSwitchToRect = { finishWithSwitch() },
        onConfirm = { bitmap, quad ->
          lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { warpAndWrite(bitmap, quad, outputUri) }
            if (ok) {
              setResult(Activity.RESULT_OK, Intent().setData(outputUri))
            } else {
              setResult(Activity.RESULT_CANCELED)
            }
            finish()
          }
        },
      )
    }
  }

  private fun warpAndWrite(
    bitmap: Bitmap,
    quad: DocumentQuad,
    outputUri: Uri,
  ): Boolean {
    val catalog = (application as TranslatorApplication).catalogRepository.catalog.value
    return try {
      val warped = catalog.warpDocumentRgba(bitmap, quad, postprocess = false)
      val out = Bitmap.createBitmap(warped.width.toInt(), warped.height.toInt(), Bitmap.Config.ARGB_8888)
      out.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(warped.rgba))
      contentResolver.openOutputStream(outputUri)?.use { stream ->
        out.compress(Bitmap.CompressFormat.JPEG, 92, stream)
      } ?: run {
        Log.e(TAG, "openOutputStream returned null for the crop output")
        return false
      }
      out.recycle()
      true
    } catch (e: Exception) {
      Log.e(TAG, "warp/write failed", e)
      false
    }
  }

  private fun finishWithCancel() {
    setResult(Activity.RESULT_CANCELED)
    finish()
  }

  private fun finishWithSwitch() {
    setResult(RESULT_SWITCH_TO_RECT, Intent())
    finish()
  }

  companion object {
    const val EXTRA_INPUT_URI = "dev.davidv.translator.DocAlign.InputUri"
    const val EXTRA_OUTPUT_URI = "dev.davidv.translator.DocAlign.OutputUri"
    const val RESULT_SWITCH_TO_RECT = Activity.RESULT_FIRST_USER + 1
  }
}

@Composable
private fun DocAlignScreen(
  inputUri: Uri,
  onCancel: () -> Unit,
  onSwitchToRect: () -> Unit,
  onConfirm: (Bitmap, DocumentQuad) -> Unit,
) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val catalog = (context.applicationContext as TranslatorApplication).catalogRepository.catalog.value

  var bitmap by remember(inputUri) { mutableStateOf<Bitmap?>(null) }
  var imageBmp by remember(inputUri) { mutableStateOf<ImageBitmap?>(null) }
  var imageSize by remember(inputUri) { mutableStateOf(IntSize.Zero) }
  var corners by remember(inputUri) { mutableStateOf<List<Offset>>(emptyList()) }
  var detecting by remember(inputUri) { mutableStateOf(true) }
  var redetecting by remember(inputUri) { mutableStateOf(false) }
  var errorMessage by remember(inputUri) { mutableStateOf<String?>(null) }
  var helpVisible by remember { mutableStateOf(false) }

  fun rotate90Clockwise() {
    val src = bitmap ?: return
    val matrix = Matrix().apply { postRotate(90f) }
    val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    val oldH = src.height.toFloat()
    val transformed = corners.map { Offset(oldH - it.y, it.x) }
    val reordered =
      if (transformed.size == 4) {
        listOf(transformed[3], transformed[0], transformed[1], transformed[2])
      } else {
        transformed
      }
    bitmap = rotated
    imageBmp = rotated.asImageBitmap()
    imageSize = IntSize(rotated.width, rotated.height)
    corners = reordered
  }

  val detectFn: suspend (Bitmap) -> DocumentDetection? =
    remember(catalog) {
      { bmp ->
        withContext(Dispatchers.Default) {
          runCatching { catalog.detectDocumentQuad(bmp) }
            .onFailure { Log.e(TAG, "detect failed", it) }
            .getOrNull()
        }
      }
    }

  LaunchedEffect(inputUri) {
    val loaded =
      withContext(Dispatchers.IO) {
        runCatching { decodeOrientedBitmap(context, inputUri) }.getOrNull()
      }
    if (loaded == null) {
      errorMessage = context.getString(R.string.docalign_decode_failed)
      detecting = false
      return@LaunchedEffect
    }
    bitmap = loaded
    imageBmp = loaded.asImageBitmap()
    imageSize = IntSize(loaded.width, loaded.height)

    val detected = detectFn(loaded)
    corners =
      if (detected != null) {
        quadToOffsets(detected.quad)
      } else {
        listOf(
          Offset(0f, 0f),
          Offset(loaded.width.toFloat(), 0f),
          Offset(loaded.width.toFloat(), loaded.height.toFloat()),
          Offset(0f, loaded.height.toFloat()),
        )
      }
    detecting = false
  }

  Box(modifier = Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
    Column(modifier = Modifier.fillMaxSize()) {
      Box(
        modifier =
          Modifier
            .fillMaxWidth()
            .weight(1f)
            .testTag("docalign-editor")
            .padding(horizontal = 24.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center,
      ) {
        val bmp = imageBmp
        val raw = bitmap
        val img = imageSize
        if (errorMessage != null) {
          Text(errorMessage!!, color = Color.White)
        } else if (bmp == null || raw == null || img == IntSize.Zero || corners.isEmpty()) {
          CircularProgressIndicator(color = Color.White)
        } else {
          QuadEditorCanvas(
            image = bmp,
            originalBitmap = raw,
            imageSize = img,
            corners = corners,
            onCornersChange = { corners = it },
            detectQuad = detectFn,
            onDetectingChange = { redetecting = it },
          )
        }
      }

      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .background(Color.Black)
            .height(56.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        BarTextButton(
          label = stringResource(R.string.common_cancel),
          enabled = true,
          onClick = onCancel,
          modifier = Modifier.weight(1f),
        )
        BarTextButton(
          label = stringResource(R.string.common_ok),
          enabled = !detecting && corners.size == 4 && bitmap != null,
          onClick = {
            val bmp = bitmap
            val quad = offsetsToQuad(corners)
            if (bmp != null && quad != null) onConfirm(bmp, quad)
          },
          modifier = Modifier.weight(1f),
        )
      }
    }

    Box(modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
      IconButton(onClick = { helpVisible = true }) {
        Icon(
          painter = painterResource(id = R.drawable.help_outline),
          contentDescription = stringResource(R.string.a11y_help),
          tint = Color.White,
        )
      }
      if (helpVisible) {
        Popup(
          alignment = Alignment.TopStart,
          offset = IntOffset(0, with(LocalDensity.current) { 48.dp.toPx().toInt() }),
          onDismissRequest = { helpVisible = false },
          properties = PopupProperties(focusable = true),
        ) {
          Box(
            modifier =
              Modifier
                .background(Color(0xCC222222))
                .padding(16.dp),
          ) {
            Text(
              text = stringResource(R.string.docalign_help),
              color = Color.White,
              style = MaterialTheme.typography.bodyMedium,
              modifier = Modifier.widthIn(max = 300.dp),
            )
          }
        }
      }
    }

    Row(
      modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = { rotate90Clockwise() }) {
        Icon(
          painter = painterResource(id = R.drawable.rotate_right),
          contentDescription = stringResource(R.string.a11y_rotate_90),
          tint = Color.White,
        )
      }
      IconButton(onClick = onSwitchToRect, modifier = Modifier.testTag("docalign-switch-rect")) {
        Icon(
          painter = painterResource(id = R.drawable.activity_zone),
          contentDescription = stringResource(R.string.a11y_switch_rectangular_crop),
          tint = Color.White,
        )
      }
    }

    if (detecting || redetecting) {
      Box(
        modifier =
          Modifier
            .align(Alignment.TopCenter)
            .padding(top = 24.dp)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
      ) {
        Text(
          text = if (detecting) stringResource(R.string.docalign_detecting) else stringResource(R.string.docalign_redetecting),
          style = MaterialTheme.typography.labelMedium,
        )
      }
    }
  }
}

@Composable
private fun BarTextButton(
  label: String,
  enabled: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val color = if (enabled) Color.White else Color.White.copy(alpha = 0.4f)
  Box(
    modifier =
      modifier
        .fillMaxSize()
        .let { if (enabled) it.clickable(onClick = onClick) else it },
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label.uppercaseForUi(),
      style = MaterialTheme.typography.labelLarge,
      color = color,
    )
  }
}

private fun decodeOrientedBitmap(
  context: android.content.Context,
  uri: Uri,
): Bitmap? {
  val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
  val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
  val orientation =
    try {
      java.io.ByteArrayInputStream(raw).use {
        ExifInterface(it).getAttributeInt(
          ExifInterface.TAG_ORIENTATION,
          ExifInterface.ORIENTATION_NORMAL,
        )
      }
    } catch (_: Exception) {
      ExifInterface.ORIENTATION_NORMAL
    }
  val matrix = Matrix()
  when (orientation) {
    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
    else -> return convertToArgb8888(decoded)
  }
  val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
  if (rotated !== decoded) decoded.recycle()
  return convertToArgb8888(rotated)
}

private fun convertToArgb8888(src: Bitmap): Bitmap {
  if (src.config == Bitmap.Config.ARGB_8888) return src
  val converted = src.copy(Bitmap.Config.ARGB_8888, false)
  src.recycle()
  return converted
}
