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
import kotlin.math.sin
import kotlin.random.Random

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

  /**
   * The content signature of printed page [seed] as one frame sees it; [noise] (0..1) adds the
   * change of light, sensor noise and outline error between two frames of the same page.
   */
  private fun content(
    seed: Int,
    noise: Float = 0.15f,
    frame: Long = now,
  ): PageSignature {
    val page = Random(seed)
    val shake = Random(frame * 7919 + seed)
    return PageSignature(
      ByteArray(PageSignature.CELLS) {
        (page.nextInt(-90, 91) * (1 - noise) + shake.nextInt(-90, 91) * noise).toInt().toByte()
      },
    )
  }

  /**
   * A frame that shows printed page [seed] mixed with page [other] at the share [share] of [seed]:
   * at a share of 0.35 the content is neither clearly the same page nor clearly another one.
   */
  private fun blend(
    seed: Int,
    other: Int,
    share: Float,
  ): PageSignature {
    val a = content(seed, noise = 0f).values
    val b = content(other, noise = 0f).values
    return PageSignature(ByteArray(PageSignature.CELLS) { (a[it] * share + b[it] * (1 - share)).toInt().toByte() })
  }

  /** Offers [quad] every 200 ms (5 frames per second) from now until [until] ms, both included; returns the trigger times. */
  private fun feed(
    until: Long,
    armed: (Long) -> Boolean = { true },
    signature: (Long) -> PageSignature? = { null },
    quad: (Long) -> QuadDetection,
  ): List<Long> {
    val fired = ArrayList<Long>()
    while (now <= until) {
      if (detector.offer(quad(now), armed(now), signature(now))) fired += now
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
    assertEquals(listOf(12_200L), feed(15_000) { page(dx = 80f) })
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
    assertEquals(listOf(5_000L), feed(5_000) { page(dx = 80f) })
    detector.captureFailed(automatic = true, mayPass = true)
    now += 200
    assertEquals(listOf(7_000L), feed(7_000) { page(dx = 80f) })
    detector.captureFailed(automatic = true, mayPass = true)
    now += 200
    assertTrue(feed(9_000) { page(dx = 80f) }.isEmpty())
    assertTrue(detector.stalled)
    // The shutter's photo fails with a passing error: the page is given back to automatic capture.
    detector.userShot()
    detector.captureFailed(automatic = false, mayPass = true)
    assertFalse(detector.stalled)
    now += 200
    assertEquals(listOf(11_000L), feed(12_000) { page(dx = 80f) })
  }

  @Test
  fun handTremorAfterCaptureDoesNotTakeThePageAgain() {
    // A hand-held tablet: after the photo the hand drifts back and forth by up to 10 px (2 % of
    // the 500 px diagonal) for 20 s. Without content to compare, only the outline is known.
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    detector.captureStored()
    now += 200
    val fired = feed(21_000) { t -> page(dx = 10f * sin(t / 700.0).toFloat()) }
    assertEquals("the page taken is not taken again", emptyList<Long>(), fired)
    assertTrue(detector.pageSpent)
  }

  @Test
  fun handTremorAfterAFullStorageFailureDoesNotTryAgain() {
    assertEquals(listOf(1_000L), feed(1_000) { page() })
    detector.captureFailed(automatic = true, mayPass = false)
    now += 200
    assertEquals(emptyList<Long>(), feed(21_000) { t -> page(dx = 10f * sin(t / 700.0).toFloat()) })
    assertTrue(detector.stalled)
  }

  @Test
  fun slowDriftOfTheSamePageIsFollowed() {
    // The same printed page drifts 60 px (12 % of the diagonal) over 30 s; its content stays the
    // same, so it stays the page taken.
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    val fired = feed(31_000, signature = { content(5) }) { t -> page(dx = 60f * (t - 1_200) / 30_000f) }
    assertEquals(emptyList<Long>(), fired)
    assertTrue(detector.pageSpent)
  }

  @Test
  fun pageTurnedInPlaceIsTakenOnce() {
    // A tablet on a stand: page 5 is taken, then page 6 lies exactly where page 5 was and the
    // outline never leaves the view.
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    val fired = feed(10_000, signature = { t -> if (t < 4_000) content(5) else content(6) }) { page() }
    // New content from 4 s, seen in two frames in a row (4.2 s), held still for 1 s.
    assertEquals(listOf(5_200L), fired)
  }

  @Test
  fun oneFrameOfOtherContentDoesNotMakeANewPage() {
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    // A shadow or a finger changes one frame at 3 s.
    val fired = feed(10_000, signature = { t -> if (t == 3_000L) content(77) else content(5) }) { page() }
    assertEquals(emptyList<Long>(), fired)
  }

  @Test
  fun pageWhoseContentChangesWhileHeldIsNotTakenMidTurn() {
    // Before the first photo: the outline is still, but the page is being turned (the content of
    // every frame differs); the photo waits until the content is still for 1 s too.
    val fired = feed(4_000, signature = { t -> if (t < 2_000) content(100 + (t / 200).toInt(), noise = 0f) else content(9) }) { page() }
    assertEquals(listOf(3_000L), fired)
  }

  @Test
  fun samePageAfterReopenIsNotTaken() {
    // The scanner continues a scan whose last photo was page 5, and page 5 is still in view.
    detector.draftLoaded(content(5))
    assertEquals(emptyList<Long>(), feed(8_000, signature = { content(5) }) { page() })
    assertTrue(detector.pageSpent)
  }

  @Test
  fun otherPageAfterReopenIsTaken() {
    // Page 5 was the last photo; while the app was away the reader turned to page 6.
    detector.draftLoaded(content(5))
    assertEquals(listOf(1_000L), feed(3_000, signature = { content(6) }) { page() })
  }

  @Test
  fun pageWithoutContentAfterReopenIsNotStatedAsTaken() {
    // Nothing shows that the page in view is the one taken, so it is not claimed as taken.
    detector.draftLoaded(content(5))
    feed(400) { page() }
    assertFalse(detector.pageSpent)
  }

  @Test
  fun pageAlreadyInViewWhenTheDraftLoadsIsCompared() {
    // Frames come before the draft is read; the page then in view is the one compared.
    feed(400, signature = { content(5) }) { page() }
    now += 200
    detector.draftLoaded(content(5))
    assertTrue(detector.pageSpent)
    assertEquals(emptyList<Long>(), feed(6_000, signature = { content(5) }) { page() })
  }

  @Test
  fun samePageAfterReopenLaidDownLaterIsNotTaken() {
    detector.draftLoaded(content(5))
    feed(1_000) { page(source = QuadSource.FALLBACK) }
    now += 200
    assertEquals(emptyList<Long>(), feed(5_000, signature = { content(5) }) { page() })
  }

  @Test
  fun resumeWithNoPageInViewTakesTheFirstPageLaidDown() {
    detector.draftLoaded(content(5))
    feed(1_000) { page(source = QuadSource.FALLBACK) }
    now += 200
    assertEquals(listOf(2_200L), feed(3_000, signature = { content(6) }) { page() })
  }

  @Test
  fun nothingIsTakenWhileTheDraftLoads() {
    // The scanner continues a scan; the draft is slow to read and page 5, its last photo, is held
    // still under the camera meanwhile.
    detector.waitForDraft()
    assertEquals(emptyList<Long>(), feed(3_000, signature = { content(5) }) { page() })
    assertTrue(detector.draftPending)
    now += 200
    detector.draftLoaded(content(5))
    assertFalse(detector.draftPending)
    assertTrue("the page in view is the draft's last photo", detector.pageSpent)
    assertEquals(emptyList<Long>(), feed(8_000, signature = { content(5) }) { page() })
  }

  @Test
  fun otherPageHeldWhileTheDraftLoadsIsTakenAfterAFullWait() {
    detector.waitForDraft()
    assertEquals(emptyList<Long>(), feed(3_000, signature = { content(6) }) { page() })
    now += 200
    detector.draftLoaded(content(5))
    assertFalse(detector.pageSpent)
    // The still wait starts again once the draft is read.
    assertEquals(listOf(4_200L), feed(6_000, signature = { content(6) }) { page() })
  }

  @Test
  fun draftWithoutALastPhotoLetsCaptureGoOn() {
    detector.waitForDraft()
    feed(1_000, signature = { content(6) }) { page() }
    now += 200
    detector.draftLoaded(null)
    assertFalse(detector.pageSpent)
    assertEquals(listOf(2_200L), feed(3_000, signature = { content(6) }) { page() })
  }

  @Test
  fun shutterWithNoPageInViewKeepsNoEarlierContent() {
    // Page 5 is taken; the hand then covers the camera and the user taps the shutter.
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    feed(1_400) { page(source = QuadSource.FALLBACK) }
    detector.userShot()
    assertEquals("the photo does not carry page 5's content", null, detector.spentSignature)
  }

  @Test
  fun spentPageKeepsTheSignatureOfThePhoto() {
    feed(600, signature = { content(5) }) { page() }
    detector.reset()
    assertTrue(checkNotNull(detector.spentSignature).distance(content(5)) < PageSignature.SAME_PAGE)
  }

  @Test
  fun samePageStillAfterThePhotoSaysItLooksUnchanged() {
    // A tablet on a stand: the page taken at 1 s stays in view; after the wait for the next page
    // the user is told the page looks unchanged, so a turn that was not seen is never silent.
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    feed(4_800, signature = { content(5) }) { page() }
    assertTrue(detector.pageSpent)
    assertFalse("not before the wait is over", detector.pageUnchanged)
    now += 200
    feed(5_200, signature = { content(5) }) { page() }
    assertTrue(detector.pageUnchanged)
  }

  @Test
  fun contentNeitherSameNorNewAfterThePhotoSaysItLooksUnchangedAtOnce() {
    // A thumb and glare make the turned page look neither like the page taken nor clearly new:
    // automatic capture does not take it, and the user is told at once after the short wait.
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    val unknown = blend(5, 6, 0.35f)
    assertTrue(unknown.distance(content(5, noise = 0f)) in PageSignature.SAME_PAGE..PageSignature.NEW_PAGE)
    feed(2_800, signature = { content(5) }) { page() }
    assertFalse(detector.pageUnchanged)
    now += 200
    val fired = feed(3_400, signature = { unknown }) { page() }
    assertEquals(emptyList<Long>(), fired)
    assertTrue(detector.pageSpent)
    assertTrue(detector.pageUnchanged)
  }

  @Test
  fun outlineLostForAMomentAfterThePhotoSaysItLooksUnchanged() {
    // A hand passes over the page (the outline is lost for 400 ms, less than the time that frees
    // a page) and the same content comes back: the page may have been turned under the hand.
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    feed(3_000, signature = { content(5) }) { page() }
    now += 200
    feed(3_400) { page(source = QuadSource.FALLBACK) }
    now += 200
    feed(3_800, signature = { content(5) }) { page() }
    assertTrue(detector.pageSpent)
    assertTrue(detector.pageUnchanged)
  }

  @Test
  fun disturbanceDuringTheWaitAfterThePhotoIsNotToldYet() {
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    feed(2_000, signature = { blend(5, 6, 0.35f) }) { page() }
    assertFalse(detector.pageUnchanged)
  }

  @Test
  fun newPageIsNeverToldUnchanged() {
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    feed(5_000, signature = { content(5) }) { page() }
    now += 200
    feed(6_000, signature = { content(6) }) { page() }
    assertFalse(detector.pageSpent)
    assertFalse(detector.pageUnchanged)
  }

  @Test
  fun shutterPhotoStartsTheWaitBeforeUnchangedAgain() {
    assertEquals(listOf(1_000L), feed(1_000, signature = { content(5) }) { page() })
    now += 200
    feed(6_000, signature = { content(5) }) { page() }
    assertTrue(detector.pageUnchanged)
    detector.userShot()
    assertFalse(detector.pageUnchanged)
  }
}
