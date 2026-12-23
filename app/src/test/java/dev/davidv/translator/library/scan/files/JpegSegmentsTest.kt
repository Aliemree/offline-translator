package dev.davidv.translator.library.scan.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class JpegSegmentsTest {
  @Test
  fun stripRemovesApp1ToApp15AndComment() {
    val out = JpegSegments.stripMetadata(jpeg())

    for (needle in listOf("Exif", "GPS", "Make", "Photoshop", "secret comment")) {
      assertFalse("$needle left in output", out.contains(needle.toByteArray(Charsets.US_ASCII)))
    }
    assertFalse("GPS latitude left in output", out.contains(GPS_LATITUDE))
    assertTrue(out.contains("JFIF".toByteArray(Charsets.US_ASCII)))
  }

  @Test
  fun stripKeepsScanDataByteForByte() {
    val input = jpeg()
    val out = JpegSegments.stripMetadata(input)

    assertEquals(0xFF, out[0].toInt() and 0xFF)
    assertEquals(0xD8, out[1].toInt() and 0xFF)
    assertArrayEquals(segment(0xE0, JFIF), out.copyOfRange(2, 2 + segment(0xE0, JFIF).size))
    assertArrayEquals(tablesScanAndEnd(), out.copyOfRange(out.size - tablesScanAndEnd().size, out.size))
    assertEquals(2 + segment(0xE0, JFIF).size + tablesScanAndEnd().size, out.size)
  }

  @Test
  fun trailerAfterEndOfImageIsDropped() {
    val trailer = "Exif GPS Make trailer".toByteArray(Charsets.US_ASCII)
    val out = JpegSegments.stripMetadata(jpeg() + trailer)

    assertFalse(out.contains(trailer))
    assertEquals(0xD9, out[out.size - 1].toInt() and 0xFF)
  }

  @Test
  fun xmpIccAndMpfSegmentsRemoved() {
    val xmp =
      segment(
        0xE1,
        "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta><exif:GPSLatitude>41,24N</exif:GPSLatitude></x:xmpmeta>".toByteArray(
          Charsets.US_ASCII,
        ),
      )
    val icc =
      segment(
        0xE2,
        "ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, 1) + "Vendor Display Profile".toByteArray(Charsets.US_ASCII),
      )
    val mpf = segment(0xE2, "MPF\u0000".toByteArray(Charsets.US_ASCII) + "MM".toByteArray(Charsets.US_ASCII) + ByteArray(12))
    val input = SOI + segment(0xE0, JFIF) + xmp + icc + mpf + tablesScanAndEnd()

    val out = JpegSegments.stripMetadata(input)

    for (needle in listOf("xmpmeta", "GPSLatitude", "ICC_PROFILE", "Vendor", "MPF")) {
      assertFalse("$needle left in output", out.contains(needle.toByteArray(Charsets.US_ASCII)))
    }
    assertArrayEquals(SOI + segment(0xE0, JFIF) + tablesScanAndEnd(), out)
  }

  @Test
  fun onlyFirstJfifKeptAndItsThumbnailDropped() {
    val thumbnail = ByteArray(2 * 1 * 3) { 0x77 }
    val jfifWithThumb =
      JFIF.copyOf().also {
        it[12] = 2
        it[13] = 1
      } + thumbnail
    val jfxx = segment(0xE0, "JFXX\u0000".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x13, 2, 1) + thumbnail)
    val secondJfif = segment(0xE0, JFIF)
    val input = SOI + segment(0xE0, jfifWithThumb) + jfxx + secondJfif + tablesScanAndEnd()

    val out = JpegSegments.stripMetadata(input)

    assertArrayEquals(SOI + segment(0xE0, JFIF) + tablesScanAndEnd(), out)
  }

  @Test
  fun adobeSegmentRemoved() {
    val adobe = segment(0xEE, "Adobe".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 100, 0, 0, 0, 0, 1))
    val out = JpegSegments.stripMetadata(SOI + adobe + tablesScanAndEnd())

    assertArrayEquals(SOI + tablesScanAndEnd(), out)
  }

  @Test
  fun plainFramesAreEightBitHuffmanGrayOrYcc() {
    assertTrue(JpegSegments.isPlainFrame(jpeg()))
    assertTrue(JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(sof = 0xC2)))
    assertTrue(JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(sof = 0xC1)))
    assertTrue(JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(components = 3)))
    val adobeYcc = segment(0xEE, "Adobe".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 100, 0, 0, 0, 0, 1))
    assertTrue(JpegSegments.isPlainFrame(SOI + adobeYcc + tablesScanAndEnd(components = 3)))
  }

  @Test
  fun cmykArithmeticTwelveBitAndRgbFramesAreNotPlain() {
    assertFalse("CMYK", JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(components = 4)))
    assertFalse("arithmetic", JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(sof = 0xC9)))
    assertFalse("lossless", JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(sof = 0xC3)))
    assertFalse("12-bit", JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(sof = 0xC1, precision = 12)))
    val adobeRgb = segment(0xEE, "Adobe".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 100, 0, 0, 0, 0, 0))
    assertFalse("Adobe RGB", JpegSegments.isPlainFrame(SOI + adobeRgb + tablesScanAndEnd(components = 3)))
    assertFalse("RGB ids", JpegSegments.isPlainFrame(SOI + tablesScanAndEnd(components = 3, ids = byteArrayOf(82, 71, 66))))
    assertFalse("no frame", JpegSegments.isPlainFrame(SOI + segment(0xE0, JFIF) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())))
  }

  @Test
  fun orientationReadFromExif() {
    assertEquals(6, JpegSegments.orientation(jpeg()))
  }

  @Test
  fun orientationReadFromLittleEndianExif() {
    assertEquals(3, JpegSegments.orientation(jpeg(orientation = 3, bigEndian = false)))
  }

  @Test
  fun orientationIsOneWithoutExif() {
    val bare = SOI + segment(0xE0, JFIF) + tablesScanAndEnd()

    assertEquals(1, JpegSegments.orientation(bare))
    assertEquals(1, JpegSegments.orientation(JpegSegments.stripMetadata(jpeg())))
  }

  @Test
  fun notJpegRejected() {
    val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
    for (bytes in listOf(png, ByteArray(0), byteArrayOf(0xFF.toByte()))) {
      assertThrowsIllegalArgument { JpegSegments.stripMetadata(bytes) }
      assertThrowsIllegalArgument { JpegSegments.orientation(bytes) }
    }
  }

  @Test
  fun truncatedSegmentRejected() {
    val input = jpeg()
    val cut = input.copyOfRange(0, 2 + segment(0xE0, JFIF).size + 10)

    assertThrowsIllegalArgument { JpegSegments.stripMetadata(cut) }
  }

  private fun assertThrowsIllegalArgument(block: () -> Unit) {
    try {
      block()
    } catch (_: IllegalArgumentException) {
      return
    }
    throw AssertionError("expected IllegalArgumentException")
  }

  private fun ByteArray.contains(needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > size) return false
    for (i in 0..size - needle.size) {
      var match = true
      for (j in needle.indices) {
        if (this[i + j] != needle[j]) {
          match = false
          break
        }
      }
      if (match) return true
    }
    return false
  }

  companion object {
    private val SOI = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val JFIF = byteArrayOf('J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0, 1, 1, 0, 0, 1, 0, 1, 0, 0)

    // 41/1, 24/1, 3000/100 written as big-endian rationals.
    private val GPS_LATITUDE = rationals(true, 41L to 1L, 24L to 1L, 3000L to 100L)

    private fun segment(
      marker: Int,
      payload: ByteArray,
    ): ByteArray {
      val length = payload.size + 2
      return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    private fun rationals(
      bigEndian: Boolean,
      vararg values: Pair<Long, Long>,
    ): ByteArray {
      val out = ByteArrayOutputStream()
      for ((n, d) in values) {
        out.write(u32(n, bigEndian))
        out.write(u32(d, bigEndian))
      }
      return out.toByteArray()
    }

    private fun u16(
      v: Int,
      bigEndian: Boolean,
    ): ByteArray =
      if (bigEndian) {
        byteArrayOf((v shr 8).toByte(), v.toByte())
      } else {
        byteArrayOf(v.toByte(), (v shr 8).toByte())
      }

    private fun u32(
      v: Long,
      bigEndian: Boolean,
    ): ByteArray {
      val b = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
      return if (bigEndian) b else b.reversedArray()
    }

    /** TIFF block: IFD0 with Make, Model, Orientation and a GPS IFD holding a latitude. */
    private fun tiff(
      orientation: Int,
      bigEndian: Boolean,
    ): ByteArray {
      val make = "Make Co\u0000".toByteArray(Charsets.US_ASCII)
      val model = "Model GPS\u0000".toByteArray(Charsets.US_ASCII)
      val ifd0Entries = 4
      val ifd0Offset = 8
      val ifd0Size = 2 + ifd0Entries * 12 + 4
      val makeOffset = ifd0Offset + ifd0Size
      val modelOffset = makeOffset + make.size
      val gpsOffset = modelOffset + model.size
      val gpsEntries = 2
      val gpsSize = 2 + gpsEntries * 12 + 4
      val latOffset = gpsOffset + gpsSize

      val out = ByteArrayOutputStream()
      out.write(if (bigEndian) "MM".toByteArray() else "II".toByteArray())
      out.write(u16(42, bigEndian))
      out.write(u32(ifd0Offset.toLong(), bigEndian))

      fun entry(
        tag: Int,
        type: Int,
        count: Long,
        value: ByteArray,
      ) {
        out.write(u16(tag, bigEndian))
        out.write(u16(type, bigEndian))
        out.write(u32(count, bigEndian))
        out.write(value)
      }
      out.write(u16(ifd0Entries, bigEndian))
      entry(0x010F, 2, make.size.toLong(), u32(makeOffset.toLong(), bigEndian))
      entry(0x0110, 2, model.size.toLong(), u32(modelOffset.toLong(), bigEndian))
      entry(0x0112, 3, 1, u16(orientation, bigEndian) + byteArrayOf(0, 0))
      entry(0x8825, 4, 1, u32(gpsOffset.toLong(), bigEndian))
      out.write(u32(0, bigEndian))
      out.write(make)
      out.write(model)
      out.write(u16(gpsEntries, bigEndian))
      entry(0x0001, 2, 2, byteArrayOf('N'.code.toByte(), 0, 0, 0))
      entry(0x0002, 5, 3, u32(latOffset.toLong(), bigEndian))
      out.write(u32(0, bigEndian))
      out.write(rationals(bigEndian, 41L to 1L, 24L to 1L, 3000L to 100L))
      return out.toByteArray()
    }

    /** DQT, SOF0, DHT, SOS, entropy-coded bytes (with a stuffed 0xFF and a restart marker) and EOI. */
    private fun tablesScanAndEnd(
      sof: Int = 0xC0,
      precision: Int = 8,
      components: Int = 1,
      ids: ByteArray = ByteArray(components) { (it + 1).toByte() },
    ): ByteArray {
      val dqt = segment(0xDB, byteArrayOf(0) + ByteArray(64) { 1 })
      val componentSpecs =
        ByteArray(components * 3).also {
          for (c in 0 until components) {
            it[c * 3] = ids[c]
            it[c * 3 + 1] = 0x11
          }
        }
      val frame = segment(sof, byteArrayOf(precision.toByte(), 0, 8, 0, 8, components.toByte()) + componentSpecs)
      val dhtDc = segment(0xC4, byteArrayOf(0x00, 1) + ByteArray(15) + byteArrayOf(0))
      val dhtAc = segment(0xC4, byteArrayOf(0x10, 1) + ByteArray(15) + byteArrayOf(0))
      val sos = segment(0xDA, byteArrayOf(1, 1, 0, 0, 63, 0))
      val entropy = byteArrayOf(0x12, 0xFF.toByte(), 0x00, 0x34, 0xFF.toByte(), 0xD0.toByte(), 0x56)
      val eoi = byteArrayOf(0xFF.toByte(), 0xD9.toByte())
      return dqt + frame + dhtDc + dhtAc + sos + entropy + eoi
    }

    fun jpeg(
      orientation: Int = 6,
      bigEndian: Boolean = true,
    ): ByteArray {
      val exif = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff(orientation, bigEndian)
      val photoshop = "Photoshop 3.0\u0000".toByteArray(Charsets.US_ASCII) + "8BIM".toByteArray(Charsets.US_ASCII) + ByteArray(8)
      return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
        segment(0xE0, JFIF) +
        segment(0xE1, exif) +
        segment(0xED, photoshop) +
        segment(0xFE, "secret comment".toByteArray(Charsets.US_ASCII)) +
        tablesScanAndEnd()
    }
  }
}
