package dev.davidv.translator.library.scan.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality

class StableQuadDetectorTest {
  private var now = 0L
  private val detector = StableQuadDetector(clock = { now })

  /** A page of about 300 × 400 px (diagonal 500 px) shifted by [dx] px. */
  private fun page(
    dx: Float = 0f,
    source: QuadSource = QuadSource.CLASSIC,
    quality: QuadQuality = QuadQuality.GOOD,
  ) = QuadDetection(
    DocumentQuad(
      DocumentPoint(100f + dx, 40f),
      DocumentPoint(400f + dx, 40f),
      DocumentPoint(400f + dx, 440f),
      DocumentPoint(100f + dx, 440f),
    ),
    source,
    quality,
  )

  /** Offers [quad] every 200 ms (5 frames per second) from now until [until] ms, both included; returns the trigger times. */
  private fun feed(
    until: Long,
    quad: (Long) -> QuadDetection,
  ): List<Long> {
    val fired = ArrayList<Long>()
    while (now <= until) {
      if (detector.offer(quad(now))) fired += now
      now += 200
    }
    now -= 200
    return fired
  }

  @Test
  fun stableForOneSecondTriggersOnce() {
    // Sub-pixel jitter, well inside 1.5 % of the 500 px diagonal (7.5 px), is the same page.
    val fired = feed(5_000) { t -> page(dx = if ((t / 200) % 2 == 0L) 0f else 2f) }
    assertEquals(listOf(1_000L), fired)
  }

  @Test
  fun movementResetsWindow() {
    // Held still for 800 ms, then moved by 15 px (3 % of the diagonal) and held still again.
    val fired = feed(3_000) { t -> page(dx = if (t < 800) 0f else 15f) }
    assertEquals(listOf(1_800L), fired)
  }

  @Test
  fun fallbackNeverTriggers() {
    val fired = feed(5_000) { page(source = QuadSource.FALLBACK, quality = QuadQuality.BAD) }
    assertTrue(fired.isEmpty())
  }

  @Test
  fun noSecondTriggerWithinCooldown() {
    // The first page triggers at 1 s; the next page is in place at 1.2 s and held still, but the
    // 2 s wait after the first photo holds its trigger back until 3 s.
    val fired = feed(5_000) { t -> page(dx = if (t < 1_200) 0f else 120f) }
    assertEquals(listOf(1_000L, 3_000L), fired)
  }

  @Test
  fun samePageNeverTriggersTwice() {
    assertTrue(feed(1_000) { page() }.isNotEmpty())
    detector.reset()
    now += 200
    assertTrue(feed(10_000) { page() }.isEmpty())
  }

  @Test
  fun resetAfterManualPhotoSpendsThePage() {
    feed(600) { page() }
    // The user took the photo by hand: the page in view is not taken again.
    detector.reset()
    now += 200
    assertTrue(feed(6_000) { page() }.isEmpty())
  }

  @Test
  fun pageTakenAwayAndBackTriggersAgain() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    now += 200
    feed(1_600) { page(source = QuadSource.FALLBACK, quality = QuadQuality.BAD) }
    now += 200
    // A page put in view again after the frame was empty is a new page; it is held still from 1.8 s
    // and taken once the 2 s wait after the first photo is over.
    assertEquals(listOf(3_000L), feed(4_400) { page() })
  }

  @Test
  fun gapInFramesRestartsWindow() {
    feed(600) { page() }
    // No frames for 3 s (the scanner was paused): the window starts over with the next frame.
    now = 3_600
    assertFalse(detector.offer(page()))
    assertEquals(listOf(4_600L), feed(5_000) { page() })
  }
}
