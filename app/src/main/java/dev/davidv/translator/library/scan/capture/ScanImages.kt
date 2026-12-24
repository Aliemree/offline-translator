package dev.davidv.translator.library.scan.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File

/**
 * Decodes [file] at the largest power-of-two reduction whose shorter side is still at least
 * [minSide] pixels, so a page photo is never decoded in full for a thumbnail. Null when the file
 * is not a readable image or memory runs out.
 */
internal fun decodeSampled(
  file: File,
  minSide: Int,
): Bitmap? =
  try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
      null
    } else {
      var sample = 1
      while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= minSide) sample *= 2
      BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
  } catch (e: OutOfMemoryError) {
    Log.w("ScanImages", "Thumbnail skipped: out of memory")
    null
  }
