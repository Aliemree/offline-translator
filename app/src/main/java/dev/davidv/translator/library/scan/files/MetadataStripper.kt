package dev.davidv.translator.library.scan.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import dev.davidv.translator.storage.TempFileJanitor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

sealed interface StripResult {
  data class Written(
    val width: Int,
    val height: Int,
  ) : StripResult

  data class Rejected(
    val reason: RejectReason,
  ) : StripResult
}

enum class RejectReason { UNREADABLE, UNSUPPORTED, EMPTY }

/**
 * Turns a picked or captured image into a metadata-free, upright JPEG page. Every output carries
 * no EXIF, GPS, XMP, IPTC or comment data:
 * - JPEG with orientation 1: metadata segments are cut out losslessly ([JpegSegments.stripMetadata]).
 * - JPEG with another orientation: decoded, rotated or mirrored into upright pixels, re-encoded at
 *   quality [JPEG_QUALITY].
 * - PNG, WebP and (API 28+) HEIC/HEIF: decoded, made upright, transparency flattened onto white,
 *   encoded as JPEG at quality [JPEG_QUALITY].
 *
 * The source is first copied into a [TempFileJanitor] file that is deleted before returning. The
 * page is written to `target.part`, synced to disk and then renamed to `target`, so a crash never
 * leaves a partial page under the final name and an existing `target` is replaced only whole.
 */
class MetadataStripper(
  private val janitor: TempFileJanitor,
) {
  /**
   * Imports the image that [open] serves; [mimeType] is the provider's claim and only decides
   * between UNREADABLE and UNSUPPORTED when the bytes match no supported format.
   *
   * @throws IOException if [target] cannot be written; a failure to read the source is [RejectReason.UNREADABLE].
   */
  fun importImage(
    open: () -> InputStream,
    mimeType: String?,
    target: File,
  ): StripResult {
    val spool = janitor.newFile("import", ".bin")
    try {
      val copied =
        try {
          open().use { input -> FileOutputStream(spool).use { input.copyTo(it) } }
        } catch (e: IOException) {
          return StripResult.Rejected(RejectReason.UNREADABLE)
        } catch (e: SecurityException) {
          return StripResult.Rejected(RejectReason.UNREADABLE)
        }
      if (copied == 0L) return StripResult.Rejected(RejectReason.EMPTY)
      return importFile(spool, mimeType, target)
    } finally {
      spool.delete()
    }
  }

  /**
   * Imports a camera capture already written to [capture] (for example by CameraX, which records
   * the device model and leaves rotation to the EXIF tag). [capture] is deleted in every outcome.
   */
  fun importCapturedFile(
    capture: File,
    target: File,
  ): StripResult =
    try {
      if (capture.length() == 0L) StripResult.Rejected(RejectReason.EMPTY) else importFile(capture, "image/jpeg", target)
    } finally {
      capture.delete()
    }

  private fun importFile(
    source: File,
    mimeType: String?,
    target: File,
  ): StripResult {
    val header = ByteArray(HEADER_BYTES)
    val headerSize = source.inputStream().use { readFully(it, header) }
    return when (sniff(header, headerSize)) {
      Format.JPEG -> importJpeg(source, target)
      Format.PNG, Format.WEBP -> reencode(source, target, exifOrientation(source))
      Format.HEIF ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          writeUpright(decodeWithImageDecoder(source) ?: return StripResult.Rejected(RejectReason.UNREADABLE), 1, target)
        } else {
          StripResult.Rejected(RejectReason.UNSUPPORTED)
        }
      Format.OTHER_IMAGE -> StripResult.Rejected(RejectReason.UNSUPPORTED)
      Format.UNKNOWN ->
        if (mimeType == null || mimeType.lowercase() in DECODABLE_MIME_TYPES) {
          StripResult.Rejected(RejectReason.UNREADABLE)
        } else {
          StripResult.Rejected(RejectReason.UNSUPPORTED)
        }
    }
  }

  private fun importJpeg(
    source: File,
    target: File,
  ): StripResult {
    val bytes = source.readBytes()
    val orientation =
      try {
        JpegSegments.orientation(bytes)
      } catch (e: IllegalArgumentException) {
        // Framing the segment parser rejects may still decode; such a file is re-encoded upright.
        return reencode(source, target, exifOrientation(source))
      }
    if (orientation != 1) return reencode(source, target, orientation)
    val stripped =
      try {
        JpegSegments.stripMetadata(bytes)
      } catch (e: IllegalArgumentException) {
        return reencode(source, target, 1)
      }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(stripped, 0, stripped.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return StripResult.Rejected(RejectReason.UNREADABLE)
    writeAtomically(target) { it.write(stripped) }
    return StripResult.Written(bounds.outWidth, bounds.outHeight)
  }

  private fun reencode(
    source: File,
    target: File,
    orientation: Int,
  ): StripResult {
    val decoded =
      try {
        BitmapFactory.decodeFile(source.path)
      } catch (e: OutOfMemoryError) {
        null
      } ?: return StripResult.Rejected(RejectReason.UNREADABLE)
    return writeUpright(decoded, orientation, target)
  }

  private fun writeUpright(
    decoded: Bitmap,
    orientation: Int,
    target: File,
  ): StripResult {
    val page =
      try {
        upright(decoded, orientation).let { flattenOnWhite(it) }
      } catch (e: OutOfMemoryError) {
        decoded.recycle()
        return StripResult.Rejected(RejectReason.UNREADABLE)
      }
    try {
      writeAtomically(target) { out ->
        if (!page.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) throw IOException("JPEG encoding failed")
      }
      return StripResult.Written(page.width, page.height)
    } finally {
      page.recycle()
    }
  }

  @RequiresApi(Build.VERSION_CODES.P)
  private fun decodeWithImageDecoder(source: File): Bitmap? =
    try {
      // ImageDecoder applies the HEIF orientation itself, so the result is already upright.
      ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      }
    } catch (e: IOException) {
      null
    } catch (e: OutOfMemoryError) {
      null
    }

  private fun exifOrientation(source: File): Int =
    try {
      ExifInterface(source.path)
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        .takeIf { it in 1..8 } ?: 1
    } catch (e: IOException) {
      1
    } catch (e: RuntimeException) {
      1
    }

  /** Returns an upright copy of [bitmap] for EXIF [orientation] (1–8), recycling [bitmap] when a copy is made. */
  private fun upright(
    bitmap: Bitmap,
    orientation: Int,
  ): Bitmap {
    val matrix = Matrix()
    when (orientation) {
      2 -> matrix.setScale(-1f, 1f)
      3 -> matrix.setRotate(180f)
      4 -> matrix.setScale(1f, -1f)
      5 ->
        matrix.apply {
          setRotate(90f)
          postScale(-1f, 1f)
        }
      6 -> matrix.setRotate(90f)
      7 ->
        matrix.apply {
          setRotate(-90f)
          postScale(-1f, 1f)
        }
      8 -> matrix.setRotate(-90f)
      else -> return bitmap
    }
    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
  }

  /** JPEG has no alpha; transparent areas become white paper instead of black. */
  private fun flattenOnWhite(bitmap: Bitmap): Bitmap {
    if (!bitmap.hasAlpha()) return bitmap
    val opaque = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    Canvas(opaque).apply {
      drawColor(Color.WHITE)
      drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
    }
    bitmap.recycle()
    return opaque
  }

  private fun writeAtomically(
    target: File,
    write: (FileOutputStream) -> Unit,
  ) {
    val parent = target.absoluteFile.parentFile
    if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("cannot create page directory")
    val part = File(target.path + ".part")
    try {
      FileOutputStream(part).use { out ->
        write(out)
        out.flush()
        out.fd.sync()
      }
      if (!part.renameTo(target)) throw IOException("cannot move page into place")
    } finally {
      if (part.exists()) part.delete()
    }
  }

  private enum class Format { JPEG, PNG, WEBP, HEIF, OTHER_IMAGE, UNKNOWN }

  private fun sniff(
    h: ByteArray,
    n: Int,
  ): Format {
    fun at(
      i: Int,
      ascii: String,
    ): Boolean = n >= i + ascii.length && ascii.indices.all { h[i + it] == ascii[it].code.toByte() }

    fun u8(i: Int) = h[i].toInt() and 0xFF
    return when {
      n >= 3 && u8(0) == 0xFF && u8(1) == 0xD8 && u8(2) == 0xFF -> Format.JPEG
      n >= 8 && u8(0) == 0x89 && at(1, "PNG\r\n\u001a\n") -> Format.PNG
      at(0, "RIFF") && at(8, "WEBP") -> Format.WEBP
      at(4, "ftyp") && HEIF_BRANDS.any { at(8, it) } -> Format.HEIF
      at(0, "GIF8") || at(0, "BM") || (at(4, "ftyp") && at(8, "avif")) -> Format.OTHER_IMAGE
      else -> Format.UNKNOWN
    }
  }

  private fun readFully(
    input: InputStream,
    buffer: ByteArray,
  ): Int {
    var total = 0
    while (total < buffer.size) {
      val read = input.read(buffer, total, buffer.size - total)
      if (read < 0) break
      total += read
    }
    return total
  }

  companion object {
    const val JPEG_QUALITY = 92
    private const val HEADER_BYTES = 16
    private val HEIF_BRANDS = listOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1")
    private val DECODABLE_MIME_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif")
  }
}
