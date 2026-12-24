package dev.davidv.translator.storage

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import dev.davidv.translator.TranslatorApplication
import java.io.File

/**
 * Directory under `cacheDir` that holds every file the app hands to another app. The FileProvider
 * (`res/xml/file_paths.xml`) shares this directory only, so nothing else in the cache can leave
 * the app, and the startup sweep removes what an interrupted process left here.
 */
const val SCRATCH_DIR_NAME = "okumahane-tmp"

/** Name prefix of the copies made when a translated image is shared. */
internal const val SHARED_IMAGE_PREFIX = "shared_image_"

/** Name prefix of the photos the live camera takes for "Freeze and translate". */
internal const val CAMERA_CAPTURE_PREFIX = "camera_capture_"

fun scratchDir(context: Context): File = File(context.cacheDir, SCRATCH_DIR_NAME)

/** The app's [TempFileJanitor]; a plain application (unit tests) gets one over the same directory. */
fun scratchFiles(context: Context): TempFileJanitor =
  (context.applicationContext as? TranslatorApplication)?.tempFiles ?: TempFileJanitor(scratchDir(context))

/** Content URI for [file], which must lie under [scratchDir]; throws [IllegalArgumentException] otherwise. */
fun scratchUri(
  context: Context,
  file: File,
): Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

/** True when [uri] was issued by this app's FileProvider, so the file behind it is an app scratch file. */
fun isScratchUri(
  context: Context,
  uri: Uri,
): Boolean = uri.scheme == "content" && uri.authority == "${context.packageName}.fileprovider"

/**
 * True when [uri] is a live-camera photo in [scratchDir]: issued by this app's FileProvider, at the
 * top of the scratch path, named with [CAMERA_CAPTURE_PREFIX]. Other scratch files (share copies,
 * crop outputs, documents being translated) never pass, whoever hands the URI over.
 */
fun isCameraCaptureUri(
  context: Context,
  uri: Uri,
): Boolean {
  if (!isScratchUri(context, uri)) return false
  val segments = uri.pathSegments
  return segments.size == 2 && segments[1].startsWith(CAMERA_CAPTURE_PREFIX) && !segments[1].contains("..")
}

/** A share copy is kept this long so the receiving app can still read it after the translator is left. */
const val SHARED_IMAGE_KEEP_MS: Long = 60L * 60L * 1000L

/**
 * Deletes the camera photos and the share copies older than [SHARED_IMAGE_KEEP_MS] directly under
 * [scratchDir]. Called when the translator screen is left: a camera photo is only needed until its
 * crop finishes, while a share copy must outlive a receiving app that reads it late (a draft mail
 * attachment, a slow upload). Younger share copies go at a later leave or at the startup sweep.
 */
fun deleteTranslatorScratch(
  context: Context,
  nowMs: Long = System.currentTimeMillis(),
): Int =
  scratchDir(context)
    .listFiles()
    .orEmpty()
    .filter { it.isFile }
    .filter {
      it.name.startsWith(CAMERA_CAPTURE_PREFIX) ||
        (it.name.startsWith(SHARED_IMAGE_PREFIX) && nowMs - it.lastModified() >= SHARED_IMAGE_KEEP_MS)
    }.count { it.delete() }
