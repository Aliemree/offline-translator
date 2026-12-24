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
 * Deletes the shared-image copies and camera photos directly under [scratchDir]. Called when the
 * translator screen is left: the receiving app has had its chance to read a shared copy by then,
 * and a camera photo is only needed until its crop finishes.
 */
fun deleteTranslatorScratch(context: Context): Int =
  scratchDir(context)
    .listFiles()
    .orEmpty()
    .filter { it.isFile && (it.name.startsWith(SHARED_IMAGE_PREFIX) || it.name.startsWith(CAMERA_CAPTURE_PREFIX)) }
    .count { it.delete() }
