package dev.davidv.translator.library.scan.capture

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The preview copy of a page never has a longer side than the limit its callers hold in memory. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadPreviewTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private fun jpeg(
    width: Int,
    height: Int,
  ): File {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.WHITE)
    return tmp.newFile().apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
  }

  @Test
  fun longSideJustBelowTwiceTheLimitIsBroughtWithinIt() {
    val preview = loadPreview(jpeg(399, 299), maxSide = 200)

    assertNotNull(preview)
    assertTrue("long side ${preview!!.bitmap.width}", maxOf(preview.bitmap.width, preview.bitmap.height) <= 200)
    assertEquals(preview.bitmap.width / 399f, preview.scale, 1e-6f)
  }

  @Test
  fun imageWithinTheLimitKeepsItsSize() {
    val preview = loadPreview(jpeg(180, 120), maxSide = 200)!!

    assertEquals(180, preview.bitmap.width)
    assertEquals(120, preview.bitmap.height)
    assertEquals(1f, preview.scale, 1e-6f)
  }

  @Test
  fun largeImageIsReducedToTheLimitWithItsShape() {
    val preview = loadPreview(jpeg(800, 600), maxSide = 200)!!

    assertEquals(200, preview.bitmap.width)
    assertEquals(150, preview.bitmap.height)
  }
}
