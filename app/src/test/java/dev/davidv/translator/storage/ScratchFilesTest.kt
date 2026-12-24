package dev.davidv.translator.storage

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.ui.components.IncomingImage
import dev.davidv.translator.ui.components.deletableCropSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Which scratch files the translator deletes: a camera photo once its crop ends, but never a file
 * named by a share intent, whatever URI it carries; on leaving the screen, camera photos at once and
 * share copies only after the receiving app has had an hour to read them.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ScratchFilesTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val authority = "${context.packageName}.fileprovider"

  @Before
  fun emptyScratch() {
    scratchDir(context).deleteRecursively()
    scratchDir(context).mkdirs()
  }

  private fun scratchUri(path: String): Uri = Uri.parse("content://$authority/scratch/$path")

  @Test
  fun cameraCaptureFromTheCameraIsDeletedAfterItsCrop() {
    val photo = scratchUri("camera_capture_123.jpg")

    assertEquals(photo, deletableCropSource(context, IncomingImage(photo, cameraCapture = true)))
  }

  @Test
  fun shareIntentNeverMakesTheAppDeleteItsOwnFiles() {
    val ownFiles =
      listOf(
        scratchUri("camera_capture_123.jpg"),
        scratchUri("shared_image_1.jpg"),
        scratchUri("input_document_1.pdf"),
        scratchUri("translated_documents/book.pdf"),
      )
    for (uri in ownFiles) {
      assertNull("share intent with $uri", deletableCropSource(context, IncomingImage(uri, cameraCapture = false)))
    }
  }

  @Test
  fun cameraMessageDeletesOnlyACameraPhoto() {
    val notPhotos =
      listOf(
        scratchUri("shared_image_1.jpg"),
        scratchUri("translated_documents/camera_capture_1.jpg"),
        Uri.parse("content://other.app.provider/scratch/camera_capture_1.jpg"),
        Uri.parse("file:///data/camera_capture_1.jpg"),
      )
    for (uri in notPhotos) {
      assertNull("camera message with $uri", deletableCropSource(context, IncomingImage(uri, cameraCapture = true)))
    }
  }

  @Test
  fun leavingDeletesCameraPhotosAndOnlyOldShareCopies() {
    val now = 10L * 60 * 60 * 1000
    val dir = scratchDir(context)
    val photo = File(dir, "camera_capture_1.jpg").apply { writeText("x") }
    val youngShare = File(dir, "shared_image_young.jpg").apply { writeText("x") }
    val oldShare = File(dir, "shared_image_old.jpg").apply { writeText("x") }
    val document = File(dir, "input_document_1.pdf").apply { writeText("x") }
    youngShare.setLastModified(now - SHARED_IMAGE_KEEP_MS + 60_000)
    oldShare.setLastModified(now - SHARED_IMAGE_KEEP_MS)

    assertEquals(2, deleteTranslatorScratch(context, nowMs = now))

    assertFalse(photo.exists())
    assertFalse(oldShare.exists())
    assertTrue("a share copy younger than an hour stays for a late reader", youngShare.exists())
    assertTrue("other scratch files are not the translator's to delete", document.exists())
  }
}
