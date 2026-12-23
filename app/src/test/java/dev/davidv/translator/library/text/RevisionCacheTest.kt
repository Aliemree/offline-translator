package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RevisionCacheTest {
  private var revision = 0L
  private var computed = 0
  private val cache = RevisionCache<String, String?> { revision }

  private fun value(key: String): String? =
    cache.get(key) {
      computed++
      "$key@$revision"
    }

  @Test
  fun valueIsComputedOncePerKeyWhileTheRevisionStays() {
    assertEquals("en>tr@0", value("en>tr"))
    assertEquals("en>tr@0", value("en>tr"))
    assertEquals("de>tr@0", value("de>tr"))
    assertEquals(2, computed)
  }

  @Test
  fun newRevisionComputesEveryKeyAgain() {
    value("en>tr")
    value("de>tr")
    revision++

    assertEquals("en>tr@1", value("en>tr"))
    assertEquals("de>tr@1", value("de>tr"))
    assertEquals(4, computed)
  }

  @Test
  fun nullIsKept() {
    val nulls = RevisionCache<Unit, String?> { revision }
    var calls = 0
    repeat(3) { assertNull(nulls.get(Unit) { calls++.let { null } }) }
    assertEquals(1, calls)
  }

  @Test
  fun valueComputedWhileTheRevisionChangesIsComputedAgain() {
    val first =
      cache.get("en>tr") {
        computed++
        revision++
        "stale"
      }
    assertEquals("stale", first)
    assertEquals("en>tr@1", value("en>tr"))
    assertEquals(2, computed)
  }
}
