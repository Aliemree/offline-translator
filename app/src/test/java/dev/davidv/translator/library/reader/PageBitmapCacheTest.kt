package dev.davidv.translator.library.reader

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageBitmapCacheTest {
  private val mib = 1024 * 1024

  /** 1024 x 1024 ARGB_8888 occupies exactly 4 MiB. */
  private fun fourMegabyteBitmap(): Bitmap = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)

  @Test
  fun evictsLeastRecentlyUsedOverBudget() {
    val cache = PageBitmapCache(10 * mib)
    cache.put(PageBitmapKey(0, 1024), fourMegabyteBitmap())
    cache.put(PageBitmapKey(1, 1024), fourMegabyteBitmap())
    cache.put(PageBitmapKey(2, 1024), fourMegabyteBitmap())

    assertNull(cache.get(PageBitmapKey(0, 1024)))
    assertNotNull(cache.get(PageBitmapKey(1, 1024)))
    assertNotNull(cache.get(PageBitmapKey(2, 1024)))
  }

  @Test
  fun getRefreshesRecency() {
    val cache = PageBitmapCache(10 * mib)
    cache.put(PageBitmapKey(0, 1024), fourMegabyteBitmap())
    cache.put(PageBitmapKey(1, 1024), fourMegabyteBitmap())
    assertNotNull(cache.get(PageBitmapKey(0, 1024)))
    cache.put(PageBitmapKey(2, 1024), fourMegabyteBitmap())

    assertNotNull(cache.get(PageBitmapKey(0, 1024)))
    assertNull(cache.get(PageBitmapKey(1, 1024)))
    assertNotNull(cache.get(PageBitmapKey(2, 1024)))
  }

  @Test
  fun clearDropsEverything() {
    val cache = PageBitmapCache(10 * mib)
    cache.put(PageBitmapKey(0, 1024), fourMegabyteBitmap())
    cache.clear()
    assertNull(cache.get(PageBitmapKey(0, 1024)))
  }
}
