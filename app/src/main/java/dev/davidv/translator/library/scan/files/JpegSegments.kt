package dev.davidv.translator.library.scan.files

import java.io.ByteArrayOutputStream

/**
 * Lossless JPEG marker-segment surgery. Only segment framing is parsed; quantisation, frame,
 * Huffman and scan bytes are copied untouched, so the decoded pixels do not change.
 */
object JpegSegments {
  private const val SOI = 0xD8
  private const val EOI = 0xD9
  private const val SOS = 0xDA
  private const val TEM = 0x01
  private const val APP0 = 0xE0
  private const val APP1 = 0xE1
  private const val APP14 = 0xEE
  private const val APP15 = 0xEF
  private const val COM = 0xFE
  private const val TAG_ORIENTATION = 0x0112
  private val EXIF_HEADER = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0)
  private val ADOBE_HEADER = byteArrayOf(0x41, 0x64, 0x6F, 0x62, 0x65)

  /**
   * Returns [jpeg] without its APP1–APP15 and COM segments (EXIF, GPS, XMP, ICC, IPTC, maker
   * notes, comments) and without any bytes after the end-of-image marker, where phones append
   * extra images and vendor trailers that carry their own metadata. APP0 (JFIF), the tables, the
   * frame header and the scan data are kept byte for byte. The one APP14 segment kept is Adobe's
   * fixed 12-byte colour-transform flag: it holds no personal data, and without it CMYK and
   * RGB-coded JPEGs decode with wrong colours.
   *
   * @throws IllegalArgumentException if [jpeg] is not a structurally valid JPEG.
   */
  fun stripMetadata(jpeg: ByteArray): ByteArray {
    requireSoi(jpeg)
    val out = ByteArrayOutputStream(jpeg.size)
    out.write(jpeg, 0, 2)
    var pos = 2
    while (true) {
      val (marker, markerStart) = nextMarker(jpeg, pos)
      if (marker == EOI) {
        out.write(jpeg, markerStart, 2)
        return out.toByteArray()
      }
      if (marker == TEM || marker in 0xD0..0xD7) {
        out.write(jpeg, markerStart, 2)
        pos = markerStart + 2
        continue
      }
      val end = segmentEnd(jpeg, markerStart)
      if (!isMetadata(jpeg, marker, markerStart, end)) out.write(jpeg, markerStart, end - markerStart)
      pos = end
      if (marker == SOS) {
        val scanEnd = entropyEnd(jpeg, pos)
        out.write(jpeg, pos, scanEnd - pos)
        pos = scanEnd
        // A scan that runs to the end of the data is a truncated file; its pixels are kept as they are.
        if (pos >= jpeg.size) return out.toByteArray()
      }
    }
  }

  /**
   * EXIF orientation (1–8) from the first APP1 Exif segment of [jpeg]; 1 when the tag is absent
   * or holds a value outside that range.
   *
   * @throws IllegalArgumentException if [jpeg] is not a structurally valid JPEG.
   */
  fun orientation(jpeg: ByteArray): Int {
    requireSoi(jpeg)
    var pos = 2
    while (true) {
      val (marker, markerStart) = nextMarker(jpeg, pos)
      if (marker == EOI || marker == SOS) return 1
      if (marker == TEM || marker in 0xD0..0xD7) {
        pos = markerStart + 2
        continue
      }
      val end = segmentEnd(jpeg, markerStart)
      if (marker == APP1 && startsWith(jpeg, markerStart + 4, end, EXIF_HEADER)) {
        return tiffOrientation(jpeg, markerStart + 4 + EXIF_HEADER.size, end)
      }
      pos = end
    }
  }

  private fun requireSoi(jpeg: ByteArray) {
    require(jpeg.size >= 4 && u8(jpeg, 0) == 0xFF && u8(jpeg, 1) == SOI) { "not a JPEG" }
  }

  private fun u8(
    b: ByteArray,
    i: Int,
  ): Int = b[i].toInt() and 0xFF

  /** Position and code of the next marker at or after [from]; fill bytes (repeated 0xFF) are skipped. */
  private fun nextMarker(
    jpeg: ByteArray,
    from: Int,
  ): Pair<Int, Int> {
    require(from + 1 < jpeg.size && u8(jpeg, from) == 0xFF) { "missing JPEG marker" }
    var i = from
    while (i + 1 < jpeg.size && u8(jpeg, i + 1) == 0xFF) i++
    require(i + 1 < jpeg.size) { "missing JPEG marker" }
    val marker = u8(jpeg, i + 1)
    require(marker != 0) { "invalid JPEG marker" }
    return marker to i
  }

  private fun segmentEnd(
    jpeg: ByteArray,
    markerStart: Int,
  ): Int {
    require(markerStart + 4 <= jpeg.size) { "truncated JPEG segment" }
    val length = (u8(jpeg, markerStart + 2) shl 8) or u8(jpeg, markerStart + 3)
    require(length >= 2) { "invalid JPEG segment length" }
    val end = markerStart + 2 + length
    require(end <= jpeg.size) { "truncated JPEG segment" }
    return end
  }

  /** End of the entropy-coded data starting at [from]: the next 0xFF that is neither stuffing nor a restart marker. */
  private fun entropyEnd(
    jpeg: ByteArray,
    from: Int,
  ): Int {
    var i = from
    while (i + 1 < jpeg.size) {
      if (u8(jpeg, i) == 0xFF) {
        val next = u8(jpeg, i + 1)
        if (next != 0 && next != 0xFF && next !in 0xD0..0xD7) return i
      }
      i++
    }
    return jpeg.size
  }

  private fun isMetadata(
    jpeg: ByteArray,
    marker: Int,
    start: Int,
    end: Int,
  ): Boolean =
    when (marker) {
      COM -> true
      APP14 -> !(end - start == 16 && startsWith(jpeg, start + 4, end, ADOBE_HEADER))
      in APP1..APP15 -> true
      APP0 -> false
      else -> false
    }

  private fun startsWith(
    b: ByteArray,
    from: Int,
    end: Int,
    prefix: ByteArray,
  ): Boolean {
    if (end - from < prefix.size) return false
    for (k in prefix.indices) if (b[from + k] != prefix[k]) return false
    return true
  }

  private fun tiffOrientation(
    b: ByteArray,
    tiff: Int,
    end: Int,
  ): Int {
    if (end - tiff < 8) return 1
    val bigEndian =
      when {
        u8(b, tiff) == 0x4D && u8(b, tiff + 1) == 0x4D -> true
        u8(b, tiff) == 0x49 && u8(b, tiff + 1) == 0x49 -> false
        else -> return 1
      }

    fun u16(at: Int): Int? {
      if (at < tiff || at + 2 > end) return null
      return if (bigEndian) (u8(b, at) shl 8) or u8(b, at + 1) else (u8(b, at + 1) shl 8) or u8(b, at)
    }

    fun u32(at: Int): Long? {
      val hi = u16(if (bigEndian) at else at + 2) ?: return null
      val lo = u16(if (bigEndian) at + 2 else at) ?: return null
      return (hi.toLong() shl 16) or lo.toLong()
    }
    if (u16(tiff + 2) != 42) return 1
    val ifdOffset = u32(tiff + 4) ?: return 1
    if (ifdOffset > end - tiff) return 1
    val ifd = tiff + ifdOffset.toInt()
    val count = u16(ifd) ?: return 1
    for (k in 0 until count) {
      val entry = ifd + 2 + k * 12
      val tag = u16(entry) ?: return 1
      if (tag != TAG_ORIENTATION) continue
      val value = if (u16(entry + 2) == 3) u16(entry + 8) else null
      return value?.takeIf { it in 1..8 } ?: 1
    }
    return 1
  }
}
