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

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import com.yalantis.ucrop.UCrop
import dev.davidv.translator.DocumentTooLargeException
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.copyDocumentUriToCache
import dev.davidv.translator.displayNameForUri
import dev.davidv.translator.isImageUri
import dev.davidv.translator.library.scan.DetectorPolicy
import dev.davidv.translator.sizeBytesForUri
import dev.davidv.translator.storage.isCameraCaptureUri
import dev.davidv.translator.storage.scratchFiles
import dev.davidv.translator.storage.scratchUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val filePickerMimeTypes =
  arrayOf(
    "image/*",
    "application/pdf",
    "text/plain",
    "application/vnd.oasis.opendocument.text",
    "application/epub+zip",
    "application/x-subrip",
    "text/x-subrip",
  )

/**
 * An image waiting for the crop. [cameraCapture] is set only by the live camera's own capture
 * path: the photo is then the app's scratch file and is deleted when its crop ends. An image that
 * arrives through a share intent is never deleted, even when its URI names an app scratch file.
 */
data class IncomingImage(
  val uri: Uri,
  val cameraCapture: Boolean,
)

/**
 * The image to delete once its crop ends, or null to keep it. Only a photo from the live camera's
 * own capture qualifies. Images from share intents belong to their sender, and a share intent that
 * names one of this app's own scratch files (a share copy, a document being translated) must not
 * be able to make the app delete it.
 */
internal fun deletableCropSource(
  context: Context,
  incoming: IncomingImage,
): Uri? = incoming.uri.takeIf { incoming.cameraCapture && isCameraCaptureUri(context, it) }

internal data class PendingImageImport(
  val sourceUri: Uri?,
  val cropOutputUri: Uri,
)

/** The crop in progress: what to delete when it ends and the image a mode switch reopens. */
internal class CropState(
  val pending: MutableState<PendingImageImport?>,
  val activeSource: MutableState<Uri?>,
)

// Saved as [sourceUri, cropOutputUri]; Uri is Parcelable, so the list can be saved as it is.
private val pendingImportSaver =
  Saver<PendingImageImport?, List<Uri?>>(
    save = { pending -> pending?.let { listOf(it.sourceUri, it.cropOutputUri) } },
    restore = { saved -> saved[1]?.let { PendingImageImport(sourceUri = saved[0], cropOutputUri = it) } },
  )

/**
 * Saved across recreation: leaving the portrait camera rotates the screen back while the crop
 * screen is open, and the crop result must still find the camera photo to delete.
 */
@Composable
internal fun rememberCropState(): CropState =
  CropState(
    pending = rememberSaveable(stateSaver = pendingImportSaver) { mutableStateOf(null) },
    activeSource = rememberSaveable { mutableStateOf(null) },
  )

private fun createTemporaryImageUri(
  context: Context,
  prefix: String,
): Uri {
  val file = scratchFiles(context).newFile(prefix, ".jpg")
  return scratchUri(context, file)
}

private fun deleteTemporaryImageUri(
  context: Context,
  uri: Uri,
): Boolean =
  try {
    when (uri.scheme) {
      "content" -> context.contentResolver.delete(uri, null, null) > 0
      "file" -> uri.path?.let(::File)?.delete() == true
      else -> false
    }
  } catch (e: Exception) {
    Log.w("ImageCapture", "Failed to delete a temporary image", e)
    false
  }

private fun isRemoteUri(uri: Uri): Boolean = uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)

private fun shouldStartInDocAlign(
  context: Context,
  uri: Uri,
): Boolean {
  val mime = context.contentResolver.getType(uri)?.lowercase() ?: return false
  val isPhotoMime = mime == "image/jpeg" || mime == "image/jpg" || mime == "image/heic" || mime == "image/heif"
  if (!isPhotoMime) return false
  val catalog = (context.applicationContext as dev.davidv.translator.TranslatorApplication).catalogRepository.catalog.value
  // The document aligner runs only with weights whose licence is verified (DetectorPolicy).
  return DetectorPolicy.PRODUCTION.useModel(catalog.supportInstalledByKind(DetectorPolicy.DOC_DETECT_KIND))
}

// The image/document entry points a caller can trigger (from the input source
// row). Camera is navigation and stays with the caller; these are the ones that
// need the crop + import plumbing that lives here.
class ImageSourceActions(
  val pickPhotos: () -> Unit,
  val pickDocs: () -> Unit,
  val startScreen: () -> Unit,
)

@Composable
fun rememberImageSourceActions(
  onMessage: (TranslatorMessage) -> Unit,
  from: dev.davidv.translator.Language,
  to: dev.davidv.translator.Language,
  pendingSharedImage: Flow<IncomingImage>? = null,
): ImageSourceActions {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val cropState = rememberCropState()
  val pendingImport = cropState.pending

  val colorScheme = MaterialTheme.colorScheme
  val toolbarColor = colorScheme.surface.toArgb()
  val toolbarWidgetColor = colorScheme.onSurface.toArgb()
  val activeWidgetColor = colorScheme.primary.toArgb()
  val rootBackgroundColor = colorScheme.background.toArgb()

  val activeSourceUri = cropState.activeSource
  val cropLauncherState = remember { mutableStateOf<((Intent) -> Unit)?>(null) }

  fun buildRectIntent(
    sourceUri: Uri,
    destUri: Uri,
  ): Intent {
    val options =
      UCrop.Options().apply {
        setCompressionFormat(Bitmap.CompressFormat.JPEG)
        setCompressionQuality(95)
        setFreeStyleCropEnabled(true)
        setHideBottomControls(false)
        setToolbarColor(toolbarColor)
        setToolbarWidgetColor(toolbarWidgetColor)
        setActiveControlsWidgetColor(activeWidgetColor)
        setRootViewBackgroundColor(rootBackgroundColor)
      }
    return UCrop
      .of(sourceUri, destUri)
      .withOptions(options)
      .getIntent(context)
      .setClass(context, AppCropActivity::class.java)
  }

  fun buildDocAlignIntent(
    sourceUri: Uri,
    destUri: Uri,
  ): Intent =
    Intent(context, DocAlignActivity::class.java).apply {
      putExtra(DocAlignActivity.EXTRA_INPUT_URI, sourceUri)
      putExtra(DocAlignActivity.EXTRA_OUTPUT_URI, destUri)
    }

  val cropImage =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val activeImport = pendingImport.value
      val resultIntent = result.data
      val sourceUri = activeSourceUri.value
      val ucropOutput = resultIntent?.let { UCrop.getOutput(it) }
      val ucropError = resultIntent?.let { UCrop.getError(it) }
      val docAlignOutput = resultIntent?.data
      val launch = cropLauncherState.value
      when {
        result.resultCode == android.app.Activity.RESULT_OK && ucropOutput != null -> {
          activeSourceUri.value = null
          activeImport?.sourceUri?.let { deleteTemporaryImageUri(context, it) }
          pendingImport.value = null
          Log.d("ImageCrop", "Image cropped (rect)")
          onMessage(TranslatorMessage.SetImageUri(ucropOutput, deleteAfterLoad = true))
        }
        result.resultCode == android.app.Activity.RESULT_OK && docAlignOutput != null -> {
          activeSourceUri.value = null
          activeImport?.sourceUri?.let { deleteTemporaryImageUri(context, it) }
          pendingImport.value = null
          Log.d("ImageCrop", "Image cropped (doc-align)")
          onMessage(TranslatorMessage.SetImageUri(docAlignOutput, deleteAfterLoad = true))
        }
        result.resultCode == AppCropActivity.RESULT_SWITCH_TO_DOC_ALIGN &&
          activeImport != null && sourceUri != null && launch != null -> {
          Log.d("ImageCrop", "Switching to doc-align mode")
          launch(buildDocAlignIntent(sourceUri, activeImport.cropOutputUri))
        }
        result.resultCode == DocAlignActivity.RESULT_SWITCH_TO_RECT &&
          activeImport != null && sourceUri != null && launch != null -> {
          Log.d("ImageCrop", "Switching to rectangular crop")
          launch(buildRectIntent(sourceUri, activeImport.cropOutputUri))
        }
        else -> {
          activeSourceUri.value = null
          activeImport?.sourceUri?.let { deleteTemporaryImageUri(context, it) }
          activeImport?.cropOutputUri?.let { deleteTemporaryImageUri(context, it) }
          pendingImport.value = null
          Log.d("ImageCrop", "Crop cancelled or failed: ${ucropError?.message}")
        }
      }
    }
  cropLauncherState.value = { intent -> cropImage.launch(intent) }

  fun launchCrop(
    sourceUri: Uri,
    destUri: Uri,
  ) {
    if (isRemoteUri(sourceUri)) {
      deleteTemporaryImageUri(context, destUri)
      pendingImport.value = null
      Log.w("ImageCrop", "Remote image crop is unsupported")
      Toast.makeText(context, context.getString(R.string.image_no_crop_remote), Toast.LENGTH_SHORT).show()
      return
    }

    activeSourceUri.value = sourceUri
    val intent =
      if (shouldStartInDocAlign(context, sourceUri)) {
        buildDocAlignIntent(sourceUri, destUri)
      } else {
        buildRectIntent(sourceUri, destUri)
      }
    cropImage.launch(intent)
  }

  if (pendingSharedImage != null) {
    LaunchedEffect(pendingSharedImage) {
      pendingSharedImage.collect { incoming ->
        val uri = incoming.uri
        // Making the scratch file and resolving the source's path touch the disk, so they run off
        // the main thread; the crop screen is started back on it.
        val (cropOutputUri, ownScratch) =
          withContext(Dispatchers.IO) {
            createTemporaryImageUri(context, "cropped_image") to deletableCropSource(context, incoming)
          }
        pendingImport.value = PendingImageImport(sourceUri = ownScratch, cropOutputUri = cropOutputUri)
        Log.d("SharedImage", "Launching crop for a shared image")
        launchCrop(uri, cropOutputUri)
      }
    }
  }

  val pickMedia =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
      if (uri != null) {
        val cropOutputUri = createTemporaryImageUri(context, "cropped_image")
        pendingImport.value = PendingImageImport(sourceUri = null, cropOutputUri = cropOutputUri)
        Log.d("PhotoPicker", "Image selected")
        launchCrop(uri, cropOutputUri)
      } else {
        Log.d("PhotoPicker", "No media selected")
      }
    }

  val pickFromGallery =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode == android.app.Activity.RESULT_OK) {
        val imageUri = result.data?.data
        if (imageUri != null) {
          val cropOutputUri = createTemporaryImageUri(context, "cropped_image")
          pendingImport.value = PendingImageImport(sourceUri = null, cropOutputUri = cropOutputUri)
          Log.d("Gallery", "Image selected")
          launchCrop(imageUri, cropOutputUri)
        } else {
          Log.d("Gallery", "No image selected")
        }
      }
    }

  val pickFromFiles =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
      if (uri != null) {
        Log.d("FilePicker", "File selected")
        if (isImageUri(context, uri)) {
          val cropOutputUri = createTemporaryImageUri(context, "cropped_image")
          pendingImport.value = PendingImageImport(sourceUri = null, cropOutputUri = cropOutputUri)
          launchCrop(uri, cropOutputUri)
        } else {
          scope.launch {
            try {
              val documentFile = withContext(Dispatchers.IO) { copyDocumentUriToCache(context, uri) }
              Log.d("FilePicker", "Copied document to cache: ${documentFile.length()} bytes")
              onMessage(
                TranslatorMessage.SetDocumentPath(
                  path = documentFile.absolutePath,
                  displayName = displayNameForUri(context, uri) ?: documentFile.name,
                  sizeBytes = sizeBytesForUri(context, uri) ?: documentFile.length(),
                  deleteAfterLoad = true,
                ),
              )
            } catch (e: Exception) {
              Log.e("FilePicker", "Failed to import document: ${e.javaClass.simpleName}")
              val message = if (e is DocumentTooLargeException) R.string.document_too_large else R.string.image_open_failed
              Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
            }
          }
        }
      } else {
        Log.d("FilePicker", "No file selected")
      }
    }

  return ImageSourceActions(
    pickPhotos = {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
      } else {
        val galleryIntent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        pickFromGallery.launch(galleryIntent)
      }
    },
    pickDocs = {
      pickFromFiles.launch(filePickerMimeTypes)
    },
    startScreen = {
      context.startActivity(
        dev.davidv.translator.screenTranslate.ScreenCaptureRequestActivity.intent(
          context,
          sourceCode = from.code,
          targetCode = to.code,
          isAutoSource = false,
        ),
      )
    },
  )
}
