package dev.davidv.translator.library.reader

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Pins the page cache share of the 4 GB device memory budget: the cache never takes more than
 * 64 MiB whatever the memory class, and a halving for the camera gives back exactly the budget
 * the cache had before. Robolectric only supplies [android.util.LruCache]; no bitmap is drawn.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MemoryBudgetTest {
  private val mib = 1024 * 1024
  private var pendingRestores = 0

  @After
  fun restoreGlobalScale() {
    // The halving scale is process-wide; leave it as found for the other tests in this JVM.
    repeat(pendingRestores) { PageBitmapCache.restore() }
  }

  private fun halve() {
    PageBitmapCache.halve()
    pendingRestores++
  }

  private fun restore() {
    PageBitmapCache.restore()
    pendingRestores--
  }

  @Test
  fun pageCacheCappedAt64MbOn4GbDevice() {
    // 4 GB phones and tablets report a memory class of 192 to 512 MB.
    for (memoryClass in listOf(192, 256, 384, 512)) {
      val budget = pageCacheBudgetBytes(memoryClass)
      assertTrue("memoryClass $memoryClass gives $budget bytes", budget <= 64 * mib)
      assertTrue("memoryClass $memoryClass gives $budget bytes", budget >= 16 * mib)
    }
    assertEquals(64 * mib, pageCacheBudgetBytes(512))
  }

  @Test
  fun halvedBudgetRestoredExactly() {
    val budget = pageCacheBudgetBytes(256)
    val cache = PageBitmapCache(budget)

    halve()
    assertEquals(budget / 2, cache.budgetBytes())
    restore()
    assertEquals(budget, cache.budgetBytes())
  }

  @Test
  fun nestedHalvingsNeedAsManyRestores() {
    val budget = pageCacheBudgetBytes(512)
    val cache = PageBitmapCache(budget)

    halve()
    halve()
    assertEquals(budget / 2, cache.budgetBytes())
    restore()
    assertEquals(budget / 2, cache.budgetBytes())
    restore()
    assertEquals(budget, cache.budgetBytes())
  }

  @Test
  fun cacheCreatedWhileHalvedStartsHalvedAndRestoresToFull() {
    val budget = pageCacheBudgetBytes(192)
    halve()
    val cache = PageBitmapCache(budget)
    assertEquals(budget / 2, cache.budgetBytes())
    restore()
    assertEquals(budget, cache.budgetBytes())
  }

  @Test
  fun extraRestoreDoesNotRaiseBudgetAboveFull() {
    val budget = pageCacheBudgetBytes(256)
    val cache = PageBitmapCache(budget)
    PageBitmapCache.restore()
    assertEquals(budget, cache.budgetBytes())
  }
}
