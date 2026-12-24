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
import java.io.OutputStream

sealed interface StripResult {
  data class Written(
    val width: Int,
    val height: Int,
  ) : StripResult

  data class Rejected(
    val reason: RejectReason,
  ) : StripResult
}

enum class RejectReason { UNREADABLE, UNSUPPORTED, EMPTY, TOO_LARGE }

/** Sample size (power of two) that decodes a [width]×[height] image to a long side of at least [maxLongSide] but under twice that. */
internal fun sampleSizeFor(
  width: Int,
  height: Int,
  maxLongSide: Int,
): Int {
  val longSide = maxOf(width, height)
  var sample = 1
  while (longSide / (sample * 2) >= maxLongSide) sample *= 2
  return sample
}

/** [width]×[height] scaled down, keeping the aspect ratio, so the long side is at most [maxLongSide]. */
internal fun cappedSize(
  width: Int,
  height: Int,
  maxLongSide: Int,
): Pair<Int, Int> {
  val longSide = maxOf(width, height)
  if (longSide <= maxLongSide) return width to height
  val scale = maxLongSide.toDouble() / longSide
  return maxOf(1, Math.round(width * scale).toInt()) to maxOf(1, Math.round(height * scale).toInt())
}

/**
 * Turns a picked or captured image into a metadata-free, upright JPEG page whose long side is at
 * most [maxLongSide]. Every output carries no EXIF, GPS, XMP, ICC, MPF, IPTC or comment data:
 * - 8-bit gray or YCbCr JPEG with orientation 1 within the size limit: metadata segments are cut
 *   out losslessly ([JpegSegments.stripMetadata]).
 * - Any other JPEG (another orientation, larger than the limit, CMYK, RGB-coded, 12-bit, lossless
 *   or arithmetic-coded): decoded, made upright and re-encoded at quality [JPEG_QUALITY], so
 *   later stages always get a baseline 8-bit YCbCr page.
 * - PNG, WebP and (API 28+) HEIC/HEIF: decoded, made upright, transparency flattened onto white,
 *   encoded as JPEG at quality [JPEG_QUALITY].
 *
 * Large images are subsampled while decoding and scaled to the limit, so a 50 MP photo needs about
 * twice the limit's pixel memory, not the full photo's. Sources over [maxSourceBytes] are
 * rejected as [RejectReason.TOO_LARGE] before they are fully copied.
 *
 * The source is first copied into a [TempFileJanitor] file that is deleted before returning. The
 * page is written to `target.part`, synced to disk and then renamed to `target`, so a crash never
 * leaves a partial page under the final name and an existing `target` is replaced only whole.
 */
class MetadataStripper(
  private val janitor: TempFileJanitor,
  private val maxLongSide: Int = MAX_LONG_SIDE,
  private val maxSourceBytes: Long = MAX_SOURCE_BYTES,
  private val openSpool: (File) -> OutputStream = ::FileOutputStream,
) {
  /**
   * Imports the image that [open] serves; [mimeType] is the provider's claim and only decides
   * between UNREADABLE and UNSUPPORTED when the bytes match no supported format. Equal to
   * [spool] into a [newSpoolFile] followed by [importSpooled]; the copy is deleted before returning.
   *
   * @throws IOException if [target] or the temporary copy of the source cannot be written, for
   *   example when storage is full; a failure to open or read the source is [RejectReason.UNREADABLE].
   */
  fun importImage(
    open: () -> InputStream,
    mimeType: String?,
    target: File,
  ): StripResult {
    val spool = newSpoolFile()
    try {
      spool(open, spool)?.let { return StripResult.Rejected(it) }
      return importSpooled(spool, mimeType, target)
    } finally {
      spool.delete()
    }
  }

  /** A new empty temporary file for [spool]; the caller deletes it when done. */
  fun newSpoolFile(): File = janitor.newFile("import", ".bin")

  /**
   * Copies the source that [open] serves into [spool], so that a slow provider (network storage,
   * USB) is read before any page work starts. Returns null when the copy is complete, or the
   * reason the source cannot become a page: [RejectReason.UNREADABLE] when it cannot be opened or
   * read, [RejectReason.EMPTY], or [RejectReason.TOO_LARGE] (copying stops one byte past the
   * limit). An error while closing the source after a full read is ignored. A thread interrupt
   * stops the copy between reads with [InterruptedException].
   *
   * @throws IOException if [spool] cannot be written, for example when storage is full.
   */
  fun spool(
    open: () -> InputStream,
    spool: File,
  ): RejectReason? {
    val input =
      try {
        open()
      } catch (e: IOException) {
        return RejectReason.UNREADABLE
      } catch (e: SecurityException) {
        return RejectReason.UNREADABLE
      }
    val copied =
      try {
        openSpool(spool).use { copyCapped(input, it) }
      } catch (e: SourceReadException) {
        return RejectReason.UNREADABLE
      } finally {
        closeSource(input)
      }
    return when {
      copied == 0L -> RejectReason.EMPTY
      copied > maxSourceBytes -> RejectReason.TOO_LARGE
      else -> null
    }
  }

  /**
   * Imports a source that [spool] copied completely into [spooled], which stays in place for the
   * caller to delete. [mimeType] is used as in [importImage].
   *
   * @throws IOException if [target] cannot be written.
   */
  fun importSpooled(
    spooled: File,
    mimeType: String?,
    target: File,
  ): StripResult = importFile(spooled, mimeType, target)

  /**
   * Imports a camera capture already written to [capture] (for example by CameraX, which records
   * the device model and leaves rotation to the EXIF tag). [capture] is deleted in every outcome.
   */
  fun importCapturedFile(
    capture: File,
    target: File,
  ): StripResult =
    try {
      val size = capture.length()
      when {
        size == 0L -> StripResult.Rejected(RejectReason.EMPTY)
        size > maxSourceBytes -> StripResult.Rejected(RejectReason.TOO_LARGE)
        else -> importFile(capture, "image/jpeg", target)
      }
    } finally {
      capture.delete()
    }

  /**
   * Copies [input] to [output] and stops one byte past [maxSourceBytes]; returns the bytes copied.
   * A failure to read [input] is thrown as [SourceReadException], so it is told apart from a
   * failure to write [output].
   */
  private fun copyCapped(
    input: InputStream,
    output: OutputStream,
  ): Long {
    val buffer = ByteArray(COPY_BUFFER)
    var total = 0L
    while (total <= maxSourceBytes) {
      if (Thread.interrupted()) throw InterruptedException("copy of the picked image was cancelled")
      val read =
        try {
          input.read(buffer)
        } catch (e: IOException) {
          throw SourceReadException(e)
        } catch (e: SecurityException) {
          throw SourceReadException(e)
        }
      if (read < 0) break
      output.write(buffer, 0, read)
      total += read
    }
    return total
  }

  /** Closes a source that was read; a provider's close error cannot spoil the copy already made. */
  private fun closeSource(input: InputStream) {
    try {
      input.close()
    } catch (_: IOException) {
      // The copy is complete or already rejected; nothing depends on the close.
    }
  }

  private fun importFile(
    source: File,
    mimeType: String?,
    target: File,
  ): StripResult {
    val header = ByteArray(HEADER_BYTES)
    val headerSize = source.inputStream().use { readFully(it, header) }
    return try {
      when (sniff(header, headerSize)) {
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
    } catch (e: OutOfMemoryError) {
      // Reading, stripping or encoding a page must never take the app down; the page is skipped.
      StripResult.Rejected(RejectReason.UNREADABLE)
    }
  }

  private fun importJpeg(
    source: File,
    target: File,
  ): StripResult {
    val bytes = source.readBytes()
    val lossless =
      try {
        JpegSegments.orientation(bytes) == 1 && JpegSegments.isPlainFrame(bytes)
      } catch (e: IllegalArgumentException) {
        // Framing the segment parser rejects may still decode; such a file is re-encoded upright.
        return reencode(source, target, exifOrientation(source))
      }
    if (!lossless) return reencode(source, target, exifOrientation(source, bytes))
    val stripped =
      try {
        JpegSegments.stripMetadata(bytes)
      } catch (e: IllegalArgumentException) {
        return reencode(source, target, 1)
      }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(stripped, 0, stripped.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return StripResult.Rejected(RejectReason.UNREADABLE)
    if (maxOf(bounds.outWidth, bounds.outHeight) > maxLongSide) return reencode(source, target, 1)
    writeAtomically(target) { it.write(stripped) }
    return StripResult.Written(bounds.outWidth, bounds.outHeight)
  }

  private fun reencode(
    source: File,
    target: File,
    orientation: Int,
  ): StripResult {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return StripResult.Rejected(RejectReason.UNREADABLE)
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxLongSide) }
    val decoded = BitmapFactory.decodeFile(source.path, options) ?: return StripResult.Rejected(RejectReason.UNREADABLE)
    return writeUpright(decoded, orientation, target)
  }

  private fun writeUpright(
    decoded: Bitmap,
    orientation: Int,
    target: File,
  ): StripResult {
    val page =
      try {
        flattenOnWhite(upright(decoded, orientation))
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
      ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (width, height) = cappedSize(info.size.width, info.size.height, maxLongSide)
        if (width != info.size.width || height != info.size.height) decoder.setTargetSize(width, height)
      }
    } catch (e: IOException) {
      null
    }

  private fun exifOrientation(
    source: File,
    jpeg: ByteArray? = null,
  ): Int {
    if (jpeg != null) {
      try {
        return JpegSegments.orientation(jpeg)
      } catch (_: IllegalArgumentException) {
        // Falls through to ExifInterface, which tolerates more framing errors.
      }
    }
    return try {
      ExifInterface(source.path)
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        .takeIf { it in 1..8 } ?: 1
    } catch (e: IOException) {
      1
    } catch (e: RuntimeException) {
      1
    }
  }

  /**
   * Returns an upright copy of [bitmap] for EXIF [orientation] (1–8), scaled so its long side is
   * at most [maxLongSide]; [bitmap] is recycled when a copy is made.
   */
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
      else -> Unit
    }
    val longSide = maxOf(bitmap.width, bitmap.height)
    if (longSide > maxLongSide) {
      val scale = maxLongSide.toFloat() / longSide
      matrix.postScale(scale, scale)
    }
    if (matrix.isIdentity) return bitmap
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

  /** The source could not be read; the image is unreadable, unlike a failure to write the copy. */
  private class SourceReadException(
    cause: Exception,
  ) : IOException(cause)

  companion object {
    const val JPEG_QUALITY = 92

    /** Long side of an imported page; above the 3508 px processing size so cropping keeps detail. */
    const val MAX_LONG_SIDE = 4000

    /** Largest source file accepted; bigger files are rejected before they fill the cache. */
    const val MAX_SOURCE_BYTES = 80L * 1024 * 1024
    private const val COPY_BUFFER = 64 * 1024
    private const val HEADER_BYTES = 16
    private val HEIF_BRANDS = listOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1")
    private val DECODABLE_MIME_TYPES = setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif")
  }
}
