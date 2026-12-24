package dev.davidv.translator.library.scan.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Writes processed page images for sharing. The page is decoded and encoded again as a baseline
 * JPEG, so the shared file carries no metadata at all: no EXIF, GPS, XMP or IPTC block, whatever
 * the processed file held. Black and white pages, stored as PNG, become gray JPEGs.
 */
object PageImageShare {
  /** JPEG quality of shared page images; text stays sharp at the processed resolution. */
  private const val QUALITY = 90

  /**
   * Encodes [processed] into [target] through `<target>.part`, synced and renamed, so [target] is
   * either complete or absent. Throws [IOException] when the page cannot be read or written.
   */
  fun writeJpeg(
    processed: File,
    target: File,
  ) {
    val bitmap = BitmapFactory.decodeFile(processed.path) ?: throw IOException("page image unreadable")
    val part = File(target.path + ".part")
    try {
      FileOutputStream(part).use { out ->
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) throw IOException("page image not encoded")
        out.flush()
        out.fd.sync()
      }
      if (!part.renameTo(target)) throw IOException("page image not moved into place")
    } finally {
      bitmap.recycle()
      part.delete()
    }
  }

  /** Writes page [pageNumber] of [processed] as the only file in [shareDir] and returns it. */
  fun prepare(
    processed: File,
    shareDir: File,
    pageNumber: Int,
  ): File {
    shareDir.listFiles().orEmpty().forEach { it.delete() }
    if (!shareDir.isDirectory && !shareDir.mkdirs()) throw IOException("cannot create share directory")
    val target = File(shareDir, "page-$pageNumber.jpg")
    writeJpeg(processed, target)
    return target
  }
}
