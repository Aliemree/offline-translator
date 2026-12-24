package dev.davidv.translator.storage

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.AppSettings
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.copyDocumentUriToCache
import dev.davidv.translator.ui.screens.newCameraCaptureFile
import dev.davidv.translator.ui.screens.saveImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The app's FileProvider shares only `cacheDir/okumahane-tmp`: every file the app hands to another
 * app (camera captures, shared translated images, translated documents) is created there, and a
 * file anywhere else in the cache or in the external cache cannot be turned into a content URI.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FileProviderPathsTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val scratch = File(context.cacheDir, "okumahane-tmp").canonicalFile

  // FileProvider caches its roots per authority for the life of the class loader, while each
  // Robolectric test gets a fresh data directory; drop the cache so roots match this test's dirs.
  @Before
  fun clearFileProviderRoots() {
    FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
  }

  private fun assertUnderScratch(file: File) {
    assertTrue("$file is not under $scratch", file.canonicalPath.startsWith(scratch.path + File.separator))
  }

  private fun assertShareable(file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    assertEquals("content", uri.scheme)
    assertEquals("${context.packageName}.fileprovider", uri.authority)
  }

  @Test
  fun documentOpenUriResolvesUnderScratchDir() {
    val dir = FilePathManager(context, MutableStateFlow(AppSettings())).getTranslatedDocumentsDir()
    val output = File(dir, "book.translated.pdf").apply { writeText("%PDF-1.4") }

    assertUnderScratch(output)
    assertShareable(output)
  }

  @Test
  fun sharedImageUriResolvesUnderScratchDir() {
    val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

    val uri = runBlocking { saveImage(bitmap, context) }

    assertNotNull("a shared image gets a content URI", uri)
    val name = uri!!.lastPathSegment!!
    val file = scratch.walkTopDown().single { it.isFile && it.name == name }
    assertUnderScratch(file)
  }

  @Test
  fun cameraCaptureUriResolvesUnderScratchDir() {
    val capture = newCameraCaptureFile(context)

    assertUnderScratch(capture)
    assertShareable(capture)
  }

  @Test
  fun importedDocumentCopyLandsUnderScratchDir() {
    val source = File(context.filesDir, "note.txt").apply { writeText("Işık") }

    val copy = copyDocumentUriToCache(context, android.net.Uri.fromFile(source))

    assertUnderScratch(copy)
    assertEquals("Işık", copy.readText())
  }

  @Test
  fun fileOutsideScratchDirIsRejected() {
    val cacheRoot = File(context.cacheDir, "outside.jpg").apply { writeText("x") }
    val oldImages = File(context.cacheDir, "images/shared_image.jpg").apply { parentFile!!.mkdirs() }.apply { writeText("x") }
    val external = context.externalCacheDir?.let { File(it, "outside.jpg").apply { writeText("x") } }

    for (file in listOfNotNull(cacheRoot, oldImages, external)) {
      try {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        fail("$file must not be shareable")
      } catch (_: IllegalArgumentException) {
        // Outside every configured root.
      }
    }
  }
}
