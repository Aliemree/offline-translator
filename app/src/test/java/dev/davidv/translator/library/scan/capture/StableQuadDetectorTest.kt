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
    armed: (Long) -> Boolean = { true },
    quad: (Long) -> QuadDetection,
  ): List<Long> {
    val fired = ArrayList<Long>()
    while (now <= until) {
      if (detector.offer(quad(now), armed(now))) fired += now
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
    feed(1_800) { page(source = QuadSource.FALLBACK, quality = QuadQuality.BAD) }
    now += 200
    // A page put in view again after the frame was empty for at least 0.5 s is a new page; it is
    // held still from 2 s and taken once the 2 s wait after the first photo is over.
    assertEquals(listOf(3_000L), feed(4_400) { page() })
  }

  @Test
  fun oneBadFrameDoesNotMakeTheSamePageNew() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    now += 200
    // One blurred or covered frame at 1.2 s, then the same page again.
    assertFalse(detector.offer(page(source = QuadSource.FALLBACK, quality = QuadQuality.BAD)))
    now += 200
    assertTrue(feed(10_000) { page() }.isEmpty())
    assertTrue(detector.pageSpent)
  }

  @Test
  fun pageTurnedWhileDisarmedIsSeen() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    detector.reset()
    now += 200
    // The photo is saved and checked until 4 s; meanwhile the hand turns the page (no page in view
    // from 2 s to 2.6 s) and the next page lies where the last one was.
    val disarmedUntil = 4_000L
    val fired =
      feed(8_000, armed = { it > disarmedUntil }) { t ->
        if (t in 2_000..2_600) page(source = QuadSource.FALLBACK, quality = QuadQuality.BAD) else page()
      }
    // Armed again at 4.2 s: the wait starts over and the new page is taken 1 s later, once.
    assertEquals(listOf(5_200L), fired)
  }

  @Test
  fun nothingTriggersWhileDisarmed() {
    assertTrue(feed(5_000, armed = { false }) { page() }.isEmpty())
    assertFalse(detector.pageSpent)
  }

  @Test
  fun samePageAfterGapStaysSpent() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    // No frames for 3 s (the scanner was rebuilt after a rotation): the page in view is the one taken.
    now = 4_000
    assertTrue(feed(9_000) { page() }.isEmpty())
    assertTrue(detector.pageSpent)
  }

  @Test
  fun newPageInSamePlaceAfterGapTriggersOnceTheHandWasSeen() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    now = 4_000
    // After the gap the hand covers the page for 0.8 s and the next page lies where the last one was.
    val fired = feed(7_000) { t -> if (t < 4_800) page(source = QuadSource.FALLBACK, quality = QuadQuality.BAD) else page() }
    assertEquals(listOf(5_800L), fired)
  }

  @Test
  fun photoFailingWithAPassingErrorLeavesThePageToBeTakenAgain() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    now += 200
    detector.captureFailed(automatic = true, mayPass = true)
    assertFalse(detector.pageSpent)
    // Held still from 1.2 s; the 2 s wait after the photo ends at 3 s.
    assertEquals(listOf(3_000L), feed(4_000) { page() })
  }

  @Test
  fun gapInFramesRestartsWindow() {
    feed(600) { page() }
    // No frames for 3 s (the scanner was paused): the window starts over with the next frame.
    now = 3_600
    assertFalse(detector.offer(page()))
    assertEquals(listOf(4_600L), feed(5_000) { page() })
  }

  @Test
  fun lastingFailureIsTriedOnceUntilThePageChanges() {
    val first = feed(1_000) { page() }
    assertEquals(listOf(1_000L), first)
    detector.captureFailed(automatic = true, mayPass = false)
    now += 200
    assertEquals(emptyList<Long>(), feed(11_000) { page() })
    assertTrue(detector.stalled)
    // A new page in view is tried again.
    now += 200
    assertEquals(listOf(12_200L), feed(15_000) { page(dx = 30f) })
    assertFalse(detector.stalled)
  }

  @Test
  fun failureThatMayPassIsTriedTwiceThenStops() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    detector.captureFailed(automatic = true, mayPass = true)
    now += 200
    assertEquals(listOf(3_000L), feed(3_000) { page() })
    detector.captureFailed(automatic = true, mayPass = true)
    now += 200
    assertEquals(emptyList<Long>(), feed(13_000) { page() })
    assertTrue(detector.stalled)
  }

  @Test
  fun storedPhotoOrShutterStartsCountingAgain() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    detector.captureFailed(automatic = true, mayPass = true)
    now += 200
    assertEquals(listOf(3_000L), feed(3_000) { page() })
    detector.captureStored()
    now += 200
    // The next page fails once and is tried again, as the count started over.
    assertEquals(listOf(5_000L), feed(5_000) { page(dx = 30f) })
    detector.captureFailed(automatic = true, mayPass = true)
    now += 200
    assertEquals(listOf(7_000L), feed(7_000) { page(dx = 30f) })
    detector.captureFailed(automatic = true, mayPass = true)
    now += 200
    assertTrue(feed(9_000) { page(dx = 30f) }.isEmpty())
    assertTrue(detector.stalled)
    // The shutter's photo fails with a passing error: the page is given back to automatic capture.
    detector.userShot()
    detector.captureFailed(automatic = false, mayPass = true)
    assertFalse(detector.stalled)
    now += 200
    assertEquals(listOf(11_000L), feed(12_000) { page(dx = 30f) })
  }

  @Test
  fun firstPageSeenAfterResumeCountsAsTaken() {
    detector.spendFirstPage()
    assertEquals(emptyList<Long>(), feed(5_000) { page() })
    assertTrue(detector.pageSpent)
    // Out of view for 600 ms, then a page comes back: it is a new one.
    now += 200
    feed(5_800) { page(source = QuadSource.FALLBACK) }
    now += 200
    assertEquals(listOf(7_000L), feed(8_000) { page() })
  }

  @Test
  fun resumeWithNoPageInViewTakesTheFirstPageLaidDown() {
    detector.spendFirstPage()
    feed(1_000) { page(source = QuadSource.FALLBACK) }
    now += 200
    assertEquals(listOf(2_200L), feed(3_000) { page() })
  }
}
