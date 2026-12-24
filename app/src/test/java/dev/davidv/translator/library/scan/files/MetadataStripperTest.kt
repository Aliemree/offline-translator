package dev.davidv.translator.library.scan.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.storage.TempFileJanitor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MetadataStripperTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var tempRoot: File
  private lateinit var outDir: File
  private lateinit var stripper: MetadataStripper

  @Before
  fun setUp() {
    tempRoot = File(tmp.root, "okumahane-tmp")
    outDir = File(tmp.root, "session")
    stripper = MetadataStripper(TempFileJanitor(tempRoot))
  }

  /** Left half red, right half blue, so a rotation shows where the left edge went. */
  private fun twoTone(
    width: Int,
    height: Int,
    config: Bitmap.Config = Bitmap.Config.ARGB_8888,
  ): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, config)
    for (y in 0 until height) {
      for (x in 0 until width) bitmap.setPixel(x, y, if (x < width / 2) Color.RED else Color.BLUE)
    }
    return bitmap
  }

  private fun encode(
    bitmap: Bitmap,
    format: Bitmap.CompressFormat,
    name: String,
  ): File {
    val bytes = ByteArrayOutputStream().also { bitmap.compress(format, 95, it) }.toByteArray()
    return File(tmp.root, name).apply { writeBytes(bytes) }
  }

  private fun tagged(
    file: File,
    orientation: Int,
  ): File {
    val exif = ExifInterface(file.path)
    exif.setAttribute(ExifInterface.TAG_MAKE, "Make Co")
    exif.setAttribute(ExifInterface.TAG_MODEL, "Model X")
    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, "41/1,24/1,3000/100")
    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
    exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
    exif.saveAttributes()
    return file
  }

  private fun import(
    source: File,
    mimeType: String?,
    target: File = File(outDir, "page.jpg"),
  ): StripResult = stripper.importImage({ source.inputStream() }, mimeType, target)

  private fun assertNoMetadata(file: File) {
    val exif = ExifInterface(file.path)
    assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
    assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
    assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
    // ExifInterface reports a missing orientation tag as "0" (undefined).
    val orientation = exif.getAttribute(ExifInterface.TAG_ORIENTATION)
    assertTrue("orientation tag $orientation", orientation == null || orientation == "0" || orientation == "1")
    val bytes = file.readBytes()
    val header = scanData(bytes).let { bytes.copyOfRange(0, bytes.size - it.size) }
    assertFalse("Exif segment left in output", header.indexOf("Exif".toByteArray(Charsets.US_ASCII)) >= 0)
  }

  private fun ByteArray.indexOf(needle: ByteArray): Int {
    outer@ for (i in 0..size - needle.size) {
      for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
      return i
    }
    return -1
  }

  private fun assertRedTopBlueBottom(bitmap: Bitmap) {
    val top = bitmap.getPixel(bitmap.width / 2, bitmap.height / 4)
    val bottom = bitmap.getPixel(bitmap.width / 2, bitmap.height * 3 / 4)
    assertTrue("top ${Integer.toHexString(top)}", Color.red(top) > 200 && Color.blue(top) < 60)
    assertTrue("bottom ${Integer.toHexString(bottom)}", Color.blue(bottom) > 200 && Color.red(bottom) < 60)
  }

  private fun scanData(bytes: ByteArray): ByteArray {
    for (i in 0 until bytes.size - 1) {
      if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xDA.toByte()) return bytes.copyOfRange(i, bytes.size)
    }
    throw AssertionError("no SOS marker")
  }

  private fun leftovers(): List<String> =
    (outDir.listFiles().orEmpty().toList() + tempRoot.listFiles().orEmpty().toList())
      .map { it.name }
      .filter { it != "page.jpg" }

  @Test
  fun orientation1IsLosslessAndMetadataFree() {
    val source = tagged(encode(twoTone(100, 60), Bitmap.CompressFormat.JPEG, "in.jpg"), ExifInterface.ORIENTATION_NORMAL)
    val target = File(outDir, "page.jpg")

    val result = import(source, "image/jpeg", target)

    assertEquals(StripResult.Written(100, 60), result)
    assertNoMetadata(target)
    assertArrayEquals(scanData(source.readBytes()), scanData(target.readBytes()))
  }

  @Test
  fun orientation6IsRotatedAndReencoded() {
    val source = tagged(encode(twoTone(100, 60), Bitmap.CompressFormat.JPEG, "in.jpg"), ExifInterface.ORIENTATION_ROTATE_90)
    val target = File(outDir, "page.jpg")

    val result = import(source, "image/jpeg", target)

    assertEquals(StripResult.Written(60, 100), result)
    assertNoMetadata(target)
    val decoded = BitmapFactory.decodeFile(target.path)
    assertEquals(60, decoded.width)
    assertEquals(100, decoded.height)
    assertRedTopBlueBottom(decoded)
  }

  @Test
  fun pngOrientation6IsRotated() {
    val source = tagged(encode(twoTone(100, 60), Bitmap.CompressFormat.PNG, "in.png"), ExifInterface.ORIENTATION_ROTATE_90)
    val target = File(outDir, "page.jpg")

    val result = import(source, "image/png", target)

    assertEquals(StripResult.Written(60, 100), result)
    assertNoMetadata(target)
    val decoded = BitmapFactory.decodeFile(target.path)
    assertRedTopBlueBottom(decoded)
  }

  @Test
  fun everyOrientationEndsUpright() {
    // Upright page: red top-left quadrant, blue elsewhere. Each stored image is that page laid out
    // as a camera would store it for the EXIF orientation, computed pixel by pixel.
    val width = 80
    val height = 40

    fun upright(
      x: Int,
      y: Int,
    ) = if (x < width / 2 && y < height / 2) Color.RED else Color.BLUE
    for (orientation in 1..8) {
      val swap = orientation >= 5
      val sw = if (swap) height else width
      val sh = if (swap) width else height
      val stored = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
      for (sy in 0 until sh) {
        for (sx in 0 until sw) {
          val (ux, uy) =
            when (orientation) {
              2 -> sw - 1 - sx to sy
              3 -> sw - 1 - sx to sh - 1 - sy
              4 -> sx to sh - 1 - sy
              5 -> sy to sx
              6 -> sh - 1 - sy to sx
              7 -> sh - 1 - sy to sw - 1 - sx
              8 -> sy to sw - 1 - sx
              else -> sx to sy
            }
          stored.setPixel(sx, sy, upright(ux, uy))
        }
      }
      val source = tagged(encode(stored, Bitmap.CompressFormat.JPEG, "o$orientation.jpg"), orientation)
      val target = File(outDir, "o$orientation.jpg")

      assertEquals("orientation $orientation", StripResult.Written(width, height), import(source, "image/jpeg", target))
      val page = BitmapFactory.decodeFile(target.path)
      for ((x, y) in listOf(
        width / 4 to height / 4,
        width * 3 / 4 to height / 4,
        width / 4 to height * 3 / 4,
        width * 3 / 4 to height * 3 / 4,
      )) {
        val pixel = page.getPixel(x, y)
        val red = upright(x, y) == Color.RED
        assertTrue(
          "orientation $orientation at $x,$y: ${Integer.toHexString(pixel)}",
          if (red) Color.red(pixel) > 200 && Color.blue(pixel) < 60 else Color.blue(pixel) > 200 && Color.red(pixel) < 60,
        )
      }
    }
  }

  @Test
  fun largeImagesAreScaledToTheLongSideLimit() {
    val small = MetadataStripper(TempFileJanitor(tempRoot), maxLongSide = 100)
    val rotated = tagged(encode(twoTone(400, 240), Bitmap.CompressFormat.JPEG, "big6.jpg"), ExifInterface.ORIENTATION_ROTATE_90)
    val upright = tagged(encode(twoTone(400, 240), Bitmap.CompressFormat.JPEG, "big1.jpg"), ExifInterface.ORIENTATION_NORMAL)

    val a = File(outDir, "a.jpg")
    assertEquals(StripResult.Written(60, 100), small.importImage({ rotated.inputStream() }, "image/jpeg", a))
    assertNoMetadata(a)
    assertRedTopBlueBottom(BitmapFactory.decodeFile(a.path))

    val b = File(outDir, "b.jpg")
    assertEquals(StripResult.Written(100, 60), small.importImage({ upright.inputStream() }, "image/jpeg", b))
    assertNoMetadata(b)
    val decoded = BitmapFactory.decodeFile(b.path)
    assertEquals(100, decoded.width)
    assertEquals(60, decoded.height)
  }

  @Test
  fun fiftyMegapixelOrientation6PhotoImports() {
    val bitmap = Bitmap.createBitmap(8160, 6120, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).apply {
      drawColor(Color.BLUE)
      drawRect(0f, 0f, 4080f, 6120f, Paint().apply { color = Color.RED })
    }
    val source = tagged(encode(bitmap, Bitmap.CompressFormat.JPEG, "50mp.jpg"), ExifInterface.ORIENTATION_ROTATE_90)
    bitmap.recycle()
    val target = File(outDir, "page.jpg")

    val result = import(source, "image/jpeg", target)

    assertEquals(StripResult.Written(3000, 4000), result)
    assertNoMetadata(target)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(target.path, bounds)
    assertEquals(3000, bounds.outWidth)
    assertEquals(4000, bounds.outHeight)
  }

  @Test
  fun scanBudgetArithmetic() {
    assertEquals(2, sampleSizeFor(8160, 6120, 4000))
    assertEquals(4000 to 3000, cappedSize(4080, 3060, 4000))
    assertEquals(1, sampleSizeFor(4000, 3000, 4000))
    assertEquals(4000 to 3000, cappedSize(4000, 3000, 4000))
    assertEquals(4, sampleSizeFor(16000, 1000, 4000))
    assertEquals(4000 to 250, cappedSize(16000, 1000, 4000))
  }

  @Test
  fun sourceOverTheByteLimitRejectedAsTooLarge() {
    val capped = MetadataStripper(TempFileJanitor(tempRoot), maxSourceBytes = 1_000)
    var served = 0L
    val endless =
      object : InputStream() {
        override fun read(): Int {
          served++
          return 0x55
        }
      }

    val result = capped.importImage({ endless }, "image/jpeg", File(outDir, "page.jpg"))

    assertEquals(StripResult.Rejected(RejectReason.TOO_LARGE), result)
    assertTrue("read $served bytes", served < 1_000_000)
    assertEquals(emptyList<String>(), leftovers())
  }

  @Test
  fun nonPlainJpegIsReencodedNotCopied() {
    // Adobe APP14 with transform 0 marks the components as RGB, which stripping would lose.
    val plain = encode(twoTone(100, 60), Bitmap.CompressFormat.JPEG, "plain.jpg").readBytes()
    val adobe = byteArrayOf(0xFF.toByte(), 0xEE.toByte(), 0, 14) + "Adobe".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 100, 0, 0, 0, 0, 0)
    val source = File(tmp.root, "adobe.jpg").apply { writeBytes(plain.copyOfRange(0, 2) + adobe + plain.copyOfRange(2, plain.size)) }
    val target = File(outDir, "page.jpg")

    assertEquals(StripResult.Written(100, 60), import(source, "image/jpeg", target))
    val out = target.readBytes()
    assertFalse(out.indexOf("Adobe".toByteArray(Charsets.US_ASCII)) >= 0)
    assertFalse(scanData(source.readBytes()).contentEquals(scanData(out)))
  }

  @Test
  fun pngWithAlphaBecomesJpeg() {
    val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
    for (y in 0 until 20) {
      for (x in 0 until 40) bitmap.setPixel(x, y, if (x < 20) Color.TRANSPARENT else Color.BLACK)
    }
    val source = encode(bitmap, Bitmap.CompressFormat.PNG, "in.png")
    val target = File(outDir, "page.jpg")

    val result = import(source, null, target)

    assertEquals(StripResult.Written(40, 20), result)
    val bytes = target.readBytes()
    assertEquals(0xFF, bytes[0].toInt() and 0xFF)
    assertEquals(0xD8, bytes[1].toInt() and 0xFF)
    val decoded = BitmapFactory.decodeFile(target.path)
    val clear = decoded.getPixel(5, 10)
    val ink = decoded.getPixel(35, 10)
    assertTrue(
      "transparent area ${Integer.toHexString(clear)}",
      Color.red(clear) > 240 && Color.green(clear) > 240 && Color.blue(clear) > 240,
    )
    assertTrue("opaque area ${Integer.toHexString(ink)}", Color.red(ink) < 30 && Color.green(ink) < 30 && Color.blue(ink) < 30)
  }

  @Test
  fun capturedFileIsUprightMetadataFreeAndRemoved() {
    val capture = tagged(encode(twoTone(100, 60), Bitmap.CompressFormat.JPEG, "capture.jpg"), ExifInterface.ORIENTATION_ROTATE_90)
    val target = File(outDir, "page.jpg")

    val result = stripper.importCapturedFile(capture, target)

    assertEquals(StripResult.Written(60, 100), result)
    assertNoMetadata(target)
    assertFalse(capture.exists())
  }

  @Test
  fun emptyStreamRejectedAsEmpty() {
    val result = stripper.importImage({ ByteArrayInputStream(ByteArray(0)) }, "image/jpeg", File(outDir, "page.jpg"))

    assertEquals(StripResult.Rejected(RejectReason.EMPTY), result)
    assertFalse(File(outDir, "page.jpg").exists())
  }

  @Test
  fun garbageRejectedAsUnreadable() {
    val garbage = ByteArray(4096) { (it * 7 + 3).toByte() }
    for (mime in listOf("image/jpeg", null)) {
      val result = stripper.importImage({ ByteArrayInputStream(garbage) }, mime, File(outDir, "page.jpg"))
      assertEquals(StripResult.Rejected(RejectReason.UNREADABLE), result)
    }
    val brokenJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x7F, 0x00, 1, 2, 3)
    val result = stripper.importImage({ ByteArrayInputStream(brokenJpeg) }, "image/jpeg", File(outDir, "page.jpg"))
    assertEquals(StripResult.Rejected(RejectReason.UNREADABLE), result)
    assertFalse(File(outDir, "page.jpg").exists())
  }

  @Test
  fun unopenableSourceRejectedAsUnreadable() {
    val result = stripper.importImage({ throw IOException("gone") }, "image/jpeg", File(outDir, "page.jpg"))

    assertEquals(StripResult.Rejected(RejectReason.UNREADABLE), result)
  }

  @Test
  fun sourceThatFailsMidReadIsUnreadable() {
    val failing =
      object : InputStream() {
        private var left = 100

        override fun read(): Int = if (left-- > 0) 0xFF else throw IOException("provider went away")
      }
    val result = stripper.importImage({ failing }, "image/jpeg", File(outDir, "page.jpg"))

    assertEquals(StripResult.Rejected(RejectReason.UNREADABLE), result)
  }

  @Test
  fun sourceThatFailsToCloseAfterAFullReadIsStillImported() {
    val bytes = encode(twoTone(40, 30), Bitmap.CompressFormat.JPEG, "close.jpg").readBytes()
    val closeFails =
      object : ByteArrayInputStream(bytes) {
        override fun close(): Unit = throw IOException("provider close failed")
      }

    val result = stripper.importImage({ closeFails }, "image/jpeg", File(outDir, "page.jpg"))

    assertEquals(StripResult.Written(40, 30), result)
  }

  @Test
  fun failureToWriteTheTemporaryCopyIsAStorageError() {
    val full =
      MetadataStripper(TempFileJanitor(tempRoot), openSpool = { file ->
        object : FileOutputStream(file) {
          override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
          ): Unit = throw IOException("write failed: ENOSPC (No space left on device)")
        }
      })
    val source = encode(twoTone(40, 30), Bitmap.CompressFormat.JPEG, "spool.jpg")

    try {
      full.importImage({ source.inputStream() }, "image/jpeg", File(outDir, "page.jpg"))
      fail("a storage error must not be reported as an unreadable image")
    } catch (e: IOException) {
      assertTrue(e.message!!.contains("ENOSPC"))
    }
    assertFalse(File(outDir, "page.jpg").exists())
    assertTrue(tempRoot.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun otherImageFormatRejectedAsUnsupported() {
    val gif = "GIF89a".toByteArray(Charsets.US_ASCII) + ByteArray(64)
    val result = stripper.importImage({ ByteArrayInputStream(gif) }, "image/gif", File(outDir, "page.jpg"))

    assertEquals(StripResult.Rejected(RejectReason.UNSUPPORTED), result)
  }

  @Test
  fun partFileNeverLeftBehind() {
    val jpeg = tagged(encode(twoTone(100, 60), Bitmap.CompressFormat.JPEG, "in.jpg"), ExifInterface.ORIENTATION_NORMAL)
    val rotated = tagged(encode(twoTone(100, 60), Bitmap.CompressFormat.JPEG, "in6.jpg"), ExifInterface.ORIENTATION_ROTATE_90)
    val png = encode(twoTone(30, 30), Bitmap.CompressFormat.PNG, "in.png")

    assertTrue(import(jpeg, "image/jpeg") is StripResult.Written)
    assertEquals(emptyList<String>(), leftovers())
    assertTrue(import(rotated, "image/jpeg") is StripResult.Written)
    assertEquals(emptyList<String>(), leftovers())
    assertTrue(import(png, "image/png") is StripResult.Written)
    assertEquals(emptyList<String>(), leftovers())
    stripper.importImage({ ByteArrayInputStream(ByteArray(100) { 1 }) }, null, File(outDir, "page.jpg"))
    assertEquals(emptyList<String>(), leftovers())
    stripper.importImage(
      { FailingStream(jpeg.readBytes().copyOfRange(0, 200)) },
      "image/jpeg",
      File(outDir, "page.jpg"),
    )
    assertEquals(emptyList<String>(), leftovers())
  }

  /** Serves [prefix] and then fails, like a provider whose file disappears mid-read. */
  private class FailingStream(
    prefix: ByteArray,
  ) : InputStream() {
    private val inner = ByteArrayInputStream(prefix)

    override fun read(): Int = inner.read().takeIf { it >= 0 } ?: throw IOException("provider failed")
  }
}
