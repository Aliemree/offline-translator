package dev.davidv.translator.library.reader

import android.graphics.Bitmap
import android.util.LruCache
import java.util.Collections
import java.util.WeakHashMap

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
 *
 * Every cache in the process follows one budget scale: while [halve] is in effect each cache holds
 * at most half of [maxBytes], and [restore] gives back exactly [maxBytes].
 */
class PageBitmapCache(
  private val maxBytes: Int,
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

  /** The byte budget this cache holds to now. */
  fun budgetBytes(): Int = cache.maxSize()

  init {
    synchronized(live) {
      live.add(this)
      if (halvings > 0) cache.resize(scaled(maxBytes))
    }
  }

  companion object {
    // Weak so a cache dropped with its screen is not kept alive by the scale.
    private val live: MutableSet<PageBitmapCache> = Collections.newSetFromMap(WeakHashMap())

    // Guarded by [live]. Calls nest: the full budget returns after as many restores as halvings.
    private var halvings = 0

    private fun scaled(bytes: Int): Int = if (halvings > 0) bytes / 2 else bytes

    /** Halves the budget of every page cache, evicting least recently used pages to fit. */
    fun halve() {
      synchronized(live) {
        halvings++
        if (halvings == 1) live.forEach { it.cache.resize(scaled(it.maxBytes)) }
      }
    }

    /** Undoes one [halve]; after the last one every cache has its full budget again. */
    fun restore() {
      synchronized(live) {
        if (halvings == 0) return
        halvings--
        if (halvings == 0) live.forEach { it.cache.resize(it.maxBytes) }
      }
    }
  }
}
