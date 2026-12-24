package dev.davidv.translator.library.scan.export

import android.graphics.Bitmap
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExportHelpersTest {
  @get:Rule
  val tmp = TemporaryFolder()

  @Test
  fun shareFileNameKeepsTurkishTitleAndDropsPathCharacters() {
    assertEquals("Tarama 23 Ara 2026 14.05.pdf", ExportViewModel.shareFileName("Tarama 23 Ara 2026 14.05"))
    assertEquals("a b c.pdf", ExportViewModel.shareFileName("a/b\\c"))
    assertEquals("Çiğdem Şiir.pdf", ExportViewModel.shareFileName("  Çiğdem Şiir  "))
    assertEquals("scan.pdf", ExportViewModel.shareFileName("../"))
    assertEquals(84, ExportViewModel.shareFileName("x".repeat(200)).length)
  }

  @Test
  fun sharedPageImageCarriesNoMetadata() {
    val processed = File(tmp.root, "proc_1_v1.jpg")
    val bitmap = Bitmap.createBitmap(64, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
    processed.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    ExifInterface(processed.path).apply {
      setAttribute(ExifInterface.TAG_MAKE, "Make Co")
      setAttribute(ExifInterface.TAG_MODEL, "Model X")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE, "41/1,24/1,3000/100")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
      saveAttributes()
    }
    val shareDir = File(tmp.root, "share").apply { mkdirs() }
    // A PDF shared a moment ago may still be read by the app it went to.
    val earlier = File(ShareDirs.fresh(shareDir), "Tarama.pdf").apply { writeText("%PDF") }

    val shared = PageImageShare.prepare(processed, shareDir, 3)

    assertEquals("page-3.jpg", shared.name)
    assertEquals(listOf("page-3.jpg"), shared.parentFile!!.list()!!.toList())
    assertTrue(earlier.isFile)
    val exif = ExifInterface(shared.path)
    assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
    assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
    assertNull(exif.latLong)
    val markers = headerMarkers(shared.readBytes())
    assertFalse("APP1 (EXIF/XMP) segment present", 0xE1 in markers)
    assertFalse("APP13 (IPTC) segment present", 0xED in markers)
    assertTrue(shared.length() > 0)
  }

  /** Markers of the segments before the image data of [jpeg]. */
  private fun headerMarkers(jpeg: ByteArray): List<Int> {
    val markers = ArrayList<Int>()
    var at = 2
    while (at + 4 <= jpeg.size && jpeg[at].toInt() and 0xFF == 0xFF) {
      val marker = jpeg[at + 1].toInt() and 0xFF
      markers += marker
      if (marker == 0xDA) break
      val length = ((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF)
      at += 2 + length
    }
    return markers
  }

  @Test
  fun eachShareGetsItsOwnDirectoryAndOldOnesAreRemoved() {
    val root = File(tmp.root, "share")
    val now = 10 * ShareDirs.MAX_AGE_MS
    val old = ShareDirs.fresh(root, now).also { File(it, "old.pdf").writeText("x") }
    old.setLastModified(now - ShareDirs.MAX_AGE_MS - 1)
    val recent = ShareDirs.fresh(root, now).also { File(it, "recent.pdf").writeText("y") }
    recent.setLastModified(now - 1_000)

    val next = ShareDirs.fresh(root, now)

    assertFalse("a share older than the limit is removed", old.exists())
    assertTrue("a recent share stays readable for its receiver", File(recent, "recent.pdf").isFile)
    assertTrue(next.isDirectory)
    assertTrue(next.list()!!.isEmpty())
  }
}
