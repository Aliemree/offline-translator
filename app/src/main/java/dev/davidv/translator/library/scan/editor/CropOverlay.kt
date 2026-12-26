package dev.davidv.translator.library.scan.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.scan.capture.PreviewImage
import dev.davidv.translator.library.scan.capture.loadPreview
import dev.davidv.translator.library.scan.capture.scaled
import dev.davidv.translator.ui.components.QuadEditorCanvas
import dev.davidv.translator.ui.components.offsetsToQuad
import dev.davidv.translator.ui.components.quadToOffsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.translator_align.DocumentQuad

/** Share of an image's sides a missing outline starts inside the edges when cropping. */
private const val CROP_INSET = 0.05f

/**
 * Full-screen corner editor for [page]'s outline on a copy of its original of at most 1600 pixels;
 * "Save" keeps the corners shown, moved or not, mapped back to original pixels, so saving an
 * outline unchanged confirms it. Without a stored outline the corners start just inside the image
 * edges.
 */
@Composable
internal fun CropOverlay(
  page: EditorPage,
  onSave: (DocumentQuad) -> Unit,
  onCancel: () -> Unit,
) {
  BackHandler(onBack = onCancel)
  var failed by remember(page.id) { mutableStateOf(false) }
  val preview by produceState<PreviewImage?>(null, page.original?.path) {
    value = page.original?.let { withContext(Dispatchers.IO) { loadPreview(it) } }
    failed = value == null
  }
  // Corners the user moved survive a rotation or a recreated activity; they are preview pixels of
  // the same original, which loads to the same size again.
  var corners by rememberSaveable(page.id, page.original?.path, saver = CornersSaver) { mutableStateOf<List<Offset>?>(null) }
  val loaded = preview
  // The corners first shown: the stored outline, else just inside the image edges.
  val start =
    loaded?.let {
      page.quad?.scaled(it.scale)?.let(::quadToOffsets) ?: insetCorners(IntSize(it.bitmap.width, it.bitmap.height))
    }
  val save: () -> Unit = {
    val shown = corners ?: start
    if (loaded == null || shown == null) {
      onCancel()
    } else {
      offsetsToQuad(shown.map { Offset(it.x / loaded.scale, it.y / loaded.scale) })?.let(onSave) ?: onCancel()
    }
  }
  val canvas: @Composable (Modifier) -> Unit = { modifier ->
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
      when {
        loaded != null && start != null -> {
          val size = IntSize(loaded.bitmap.width, loaded.bitmap.height)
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
  }
  val titleBlock: @Composable (Modifier) -> Unit = { modifier ->
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(
        stringResource(R.string.scan_crop_title, page.index + 1),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
      )
      Text(
        stringResource(R.string.scan_crop_zoom_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
  val cancelButton: @Composable (Modifier) -> Unit = { modifier ->
    OutlinedButton(onClick = onCancel, modifier = modifier.heightIn(min = 48.dp).widthIn(min = 96.dp).testTag("editor-crop-cancel")) {
      Text(stringResource(R.string.common_cancel))
    }
  }
  val saveButton: @Composable (Modifier) -> Unit = { modifier ->
    Button(onClick = save, modifier = modifier.heightIn(min = 48.dp).widthIn(min = 96.dp).testTag("editor-crop-save")) {
      Text(stringResource(R.string.common_save))
    }
  }
  Surface(Modifier.fillMaxSize().testTag("editor-crop-overlay"), color = MaterialTheme.colorScheme.surface) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
      // Held sideways, the page gets the whole height and the words and buttons move beside it.
      if (maxWidth > maxHeight) {
        Row(Modifier.fillMaxSize()) {
          canvas(Modifier.weight(1f).fillMaxHeight())
          Column(
            Modifier.widthIn(min = 200.dp, max = 300.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            titleBlock(Modifier.fillMaxWidth())
            saveButton(Modifier.fillMaxWidth())
            cancelButton(Modifier.fillMaxWidth())
          }
        }
      } else {
        Column(Modifier.fillMaxSize()) {
          titleBlock(Modifier.padding(16.dp))
          canvas(Modifier.weight(1f).fillMaxWidth())
          Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
          ) {
            cancelButton(Modifier)
            saveButton(Modifier)
          }
        }
      }
    }
  }
}

/** Saves moved corners as x, y pairs; corners not moved yet are not saved. */
private val CornersSaver: Saver<MutableState<List<Offset>?>, FloatArray> =
  Saver(
    save = { state -> state.value?.flatMap { listOf(it.x, it.y) }?.toFloatArray() },
    restore = { saved -> mutableStateOf(saved.toList().chunked(2).map { (x, y) -> Offset(x, y) }) },
  )

private fun insetCorners(size: IntSize): List<Offset> =
  listOf(
    Offset(size.width * CROP_INSET, size.height * CROP_INSET),
    Offset(size.width * (1 - CROP_INSET), size.height * CROP_INSET),
    Offset(size.width * (1 - CROP_INSET), size.height * (1 - CROP_INSET)),
    Offset(size.width * CROP_INSET, size.height * (1 - CROP_INSET)),
  )
