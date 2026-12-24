package dev.davidv.translator.library.scan.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "PageImages"

/** One full-size page decode at a time, so a scrolled grid never holds many page bitmaps at once. */
private val decodeLock = Mutex()

/**
 * Scales [source] down so that it fits [maxWidth] x [maxHeight], halving with bilinear filtering
 * until the last step is at most a factor of two. Each halving averages every source pixel, so the
 * one-pixel strokes of a black-and-white page stay whole instead of breaking into dots, as they do
 * when a large image is drawn or decoded many times smaller in one step. Returns [source] when it
 * already fits; intermediate bitmaps are recycled, [source] is not.
 */
internal fun scaleSmooth(
  source: Bitmap,
  maxWidth: Int,
  maxHeight: Int,
): Bitmap {
  if (maxWidth <= 0 || maxHeight <= 0) return source
  val factor = minOf(maxWidth.toFloat() / source.width, maxHeight.toFloat() / source.height)
  if (factor >= 1f) return source
  val targetW = (source.width * factor).toInt().coerceAtLeast(1)
  val targetH = (source.height * factor).toInt().coerceAtLeast(1)
  var current = source
  while (current.width / 2 >= targetW && current.height / 2 >= targetH) {
    val half = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
    if (current !== source) current.recycle()
    current = half
  }
  if (current.width == targetW && current.height == targetH) return current
  val last = Bitmap.createScaledBitmap(current, targetW, targetH, true)
  if (current !== source && last !== current) current.recycle()
  return last
}

/**
 * The page image at [file] scaled smoothly so that its shorter side is about [shortSide] pixels.
 * A JPEG is first reduced by the decoder, whose reduction filters; a PNG (a black-and-white page)
 * is decoded whole, because the decoder's reduction of a PNG drops pixels. Null when the file is
 * unreadable or memory runs out.
 */
internal suspend fun decodePageSmooth(
  file: File,
  shortSide: Int,
): Bitmap? =
  decodeLock.withLock {
    try {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(file.path, bounds)
      if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withLock null
      var sample = 1
      if (bounds.outMimeType != "image/png") {
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= shortSide * 2) sample *= 2
      }
      val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@withLock null
      val scale = shortSide.toFloat() / minOf(decoded.width, decoded.height)
      val scaled = scaleSmooth(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt())
      if (scaled !== decoded) decoded.recycle()
      scaled
    } catch (e: OutOfMemoryError) {
      Log.w(TAG, "Page image skipped: out of memory")
      null
    }
  }

/**
 * Grid thumbnails kept in memory by file, so a cell scrolled out of view and back, or redrawn
 * after a change elsewhere, is not decoded again. Keyed by path: a page image is never rewritten
 * under the same name (a new processed version or a new photo gets a new name). At most
 * [MAX_BYTES] of bitmaps are kept.
 */
internal object PageThumbnails {
  private const val MAX_BYTES = 16 * 1024 * 1024

  private val cache =
    object : LruCache<String, Bitmap>(MAX_BYTES) {
      override fun sizeOf(
        key: String,
        value: Bitmap,
      ): Int = value.byteCount
    }

  /** The thumbnail of [file] when it is in memory. */
  fun cached(file: File): Bitmap? = cache.get(file.path)

  /** The thumbnail of [file] with a shorter side of about [shortSide] pixels, decoded once. */
  suspend fun load(
    file: File,
    shortSide: Int,
  ): Bitmap? =
    withContext(Dispatchers.IO) {
      val key = file.path
      cache.get(key) ?: decodePageSmooth(file, shortSide)?.also { cache.put(key, it) }
    }
}
