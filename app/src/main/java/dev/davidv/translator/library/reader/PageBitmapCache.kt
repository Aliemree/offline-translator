package dev.davidv.translator.library.reader

import android.graphics.Bitmap
import android.util.LruCache

data class PageBitmapKey(
  val pageIndex: Int,
  val widthPx: Int,
)

/**
 * Byte-bounded least-recently-used cache of rendered pages. Thread-safe because [LruCache]
 * synchronizes every operation.
 *
 * Evicted bitmaps are never recycled: Compose may still be drawing them, and the garbage
 * collector reclaims them once unreferenced.
 */
class PageBitmapCache(
  maxBytes: Int,
) {
  private val cache =
    object : LruCache<PageBitmapKey, Bitmap>(maxBytes) {
      override fun sizeOf(
        key: PageBitmapKey,
        value: Bitmap,
      ): Int = value.allocationByteCount
    }

  fun get(key: PageBitmapKey): Bitmap? = cache.get(key)

  fun put(
    key: PageBitmapKey,
    bitmap: Bitmap,
  ) {
    cache.put(key, bitmap)
  }

  fun clear() {
    cache.evictAll()
  }
}
