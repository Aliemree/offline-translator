package dev.davidv.translator.library.scan.capture

import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import kotlin.math.hypot

/**
 * Decides when automatic capture takes the photo: once the live page outline has stayed within
 * [maxMovePercentOfDiagonal] percent of its diagonal for [windowMs], measured against the first
 * outline of the still run, so a slow drift also starts the wait again. When frames carry a
 * [PageSignature], content that clearly changes ([PageSignature.NEW_PAGE]) also starts it again,
 * so a page still being turned under a still outline is not taken.
 *
 * Every outline is offered, also while no photo can be taken (`armed` false): such outlines only
 * keep track of the page, so a page turned while a photo is saved or checked is seen. A run that
 * becomes armed starts its wait again, so the photo never follows a tap on the screen at once.
 *
 * A [QuadSource.FALLBACK] outline (no page in view) or a [QuadQuality.BAD] one never counts and
 * ends the run. A page that triggered, or that was in view when [reset] was called, is spent. A
 * spent page is new again only when one of these shows a different page:
 * - it has been out of view for at least [leaveMs], so one blurred or covered frame does not count;
 * - its content differs clearly from the photo's ([PageSignature.NEW_PAGE]) in [changedFrames]
 *   frames in a row, so a shadow or a finger in one frame does not count;
 * - its outline moved by more than [newPageMovePercentOfDiagonal] percent of the diagonal while
 *   the content does not show the same page. This limit is far above hand tremor: a tablet held by
 *   hand drifts by a few percent, which only restarts the still wait.
 * While the content shows the same page ([PageSignature.SAME_PAGE]) the spent outline follows it,
 * so a slow drift never adds up to a new page. Every trigger and
 * every [reset] also start a wait of [cooldownMs] in which nothing triggers, which gives the user
 * time to turn to the next page. A gap of more than [windowMs] between two outlines (the scanner
 * was paused or rebuilt) starts the run again but keeps the spent page, so it is not taken twice.
 *
 * A photo that is not stored gives the page back only when the failure may pass on its own and it
 * is not the second automatic failure in a row; otherwise the page stays spent and [stalled] is
 * true until the page changes or the user takes a photo, so a lasting failure (full storage, a
 * full scan) is tried once and not again every few seconds. [spendFirstPageIfSame] treats the
 * first page seen as taken only when its content matches the last photo of a continued scan, so a
 * page turned while the scanner was away is never claimed as taken.
 *
 * [clock] gives milliseconds of a monotonic clock. Not thread-safe: one caller offers outlines in order.
 */
class StableQuadDetector(
  private val windowMs: Long = 1_000,
  private val maxMovePercentOfDiagonal: Float = 1.5f,
  private val clock: () -> Long,
  private val cooldownMs: Long = 2_000,
  private val leaveMs: Long = 500,
  private val newPageMovePercentOfDiagonal: Float = 12f,
  private val changedFrames: Int = 2,
) {
  private var anchor: DocumentQuad? = null
  private var since = 0L
  private var last = Long.MIN_VALUE
  private var anchorSignature: PageSignature? = null
  private var spent: DocumentQuad? = null
  private var spentContent: PageSignature? = null
  private var changedRun = 0
  private var expected: PageSignature? = null
  private var seen: DocumentQuad? = null
  private var seenContent: PageSignature? = null
  private var seenAt = Long.MIN_VALUE
  private var quietUntil = Long.MIN_VALUE
  private var missingSince: Long? = null
  private var wasArmed = false
  private var autoFailures = 0
  private var stalledOnPage = false

  /** True while the page in view is one already taken; automatic capture waits for the next page. */
  val pageSpent: Boolean
    get() = spent != null && missingSince == null

  /** The content of the page last spent, when it was known; stored with a photo to compare after a reopen. */
  val spentSignature: PageSignature?
    get() = if (spent != null) spentContent else null

  /** True while automatic capture gave up on the page in view after a photo that was not stored. */
  val stalled: Boolean
    get() = stalledOnPage && pageSpent

  /**
   * Takes the next live outline; true when the photo is to be taken now. While [armed] is false
   * the outline is only tracked and nothing triggers. [signature] is the content of the page
   * inside the outline, or null when it is not known.
   */
  fun offer(
    q: QuadDetection,
    armed: Boolean = true,
    signature: PageSignature? = null,
  ): Boolean {
    val now = clock()
    val gap = last != Long.MIN_VALUE && now - last > windowMs
    last = now
    val arming = armed && !wasArmed
    wasArmed = armed
    if (q.source == QuadSource.FALLBACK || q.quality == QuadQuality.BAD) {
      anchor = null
      anchorSignature = null
      seen = null
      changedRun = 0
      val missing = missingSince ?: now.also { missingSince = it }
      if (now - missing >= leaveMs) release()
      return false
    }
    missingSince = null
    val quad = q.quad
    seen = quad
    seenContent = signature
    seenAt = now
    expected?.let {
      expected = null
      compareWithLastPhoto(it, quad, signature)
    }
    if (spent != null && stillSpent(quad, signature) == false) {
      // The new page's still wait starts with this frame, the first one known to show it.
      anchor = quad
      anchorSignature = signature
      since = now
      return false
    }
    val current = anchor
    val contentChanged = signature != null && anchorSignature?.let { it.distance(signature) >= PageSignature.NEW_PAGE } == true
    if (current == null || gap || arming || moved(current, quad, maxMovePercentOfDiagonal) || contentChanged) {
      anchor = quad
      anchorSignature = signature
      since = now
      return false
    }
    if (anchorSignature == null) anchorSignature = signature
    if (!armed || spent != null || now - since < windowMs || now < quietUntil) return false
    spend(now)
    return true
  }

  /** A photo was just taken (automatically or by the user): the page in view is not taken again. */
  fun reset() {
    spend(clock())
  }

  /** The user took a photo with the shutter: automatic capture starts counting its failures again. */
  fun userShot() {
    autoFailures = 0
    stalledOnPage = false
    reset()
  }

  /** The photo last taken was stored. */
  fun captureStored() {
    autoFailures = 0
    stalledOnPage = false
  }

  /**
   * The photo last taken was not stored. When [mayPass] (the failure may not come again) and it is
   * not the second [automatic] failure in a row, the page in view may be taken again once the wait
   * is over; otherwise it stays spent and automatic capture is [stalled] on it.
   */
  fun captureFailed(
    automatic: Boolean,
    mayPass: Boolean,
  ) {
    if (automatic) autoFailures++
    if (mayPass && autoFailures < 2) {
      release()
    } else {
      stalledOnPage = true
    }
  }

  /**
   * A continued scan's last photo showed [lastPhoto]: the page in view (or, when none is, the
   * first page seen) counts as taken when its content is the same page. A page whose content is
   * not known, or differs, is not claimed as taken.
   */
  fun spendFirstPageIfSame(lastPhoto: PageSignature) {
    val inView = seen
    if (inView != null && missingSince == null && clock() - seenAt <= windowMs) {
      compareWithLastPhoto(lastPhoto, inView, seenContent)
    } else {
      expected = lastPhoto
    }
  }

  private fun compareWithLastPhoto(
    lastPhoto: PageSignature,
    quad: DocumentQuad,
    signature: PageSignature?,
  ) {
    if (spent == null && signature != null && lastPhoto.distance(signature) < PageSignature.SAME_PAGE) {
      spent = quad
      spentContent = signature
      changedRun = 0
    }
  }

  /**
   * Updates the spent page with a frame showing [quad] and [signature]: false when the frame shows
   * that a new page is in view (the page is released), true otherwise.
   */
  private fun stillSpent(
    quad: DocumentQuad,
    signature: PageSignature?,
  ): Boolean {
    val taken = spent ?: return false
    val d = spentContent?.let { c -> signature?.let { c.distance(it) } }
    if (d != null && d >= PageSignature.NEW_PAGE) {
      if (++changedRun < changedFrames) return true
      release()
      return false
    }
    changedRun = 0
    if (d != null && d < PageSignature.SAME_PAGE) {
      // The same page drifting under the camera: the spent outline follows it.
      spent = quad
      return true
    }
    if (moved(taken, quad, newPageMovePercentOfDiagonal)) {
      release()
      return false
    }
    return true
  }

  private fun release() {
    spent = null
    spentContent = null
    changedRun = 0
    stalledOnPage = false
  }

  private fun spend(now: Long) {
    if (missingSince == null && seen != null) {
      spent = anchor ?: seen
      spentContent = seenContent ?: anchorSignature
      changedRun = 0
    }
    anchor = null
    anchorSignature = null
    quietUntil = now + cooldownMs
  }

  private fun moved(
    from: DocumentQuad,
    to: DocumentQuad,
    percentOfDiagonal: Float,
  ): Boolean {
    val diagonal = maxOf(distance(from.topLeft, from.bottomRight), distance(from.topRight, from.bottomLeft))
    if (diagonal <= 0f) return true
    val limit = diagonal * percentOfDiagonal / 100f
    return distance(from.topLeft, to.topLeft) > limit ||
      distance(from.topRight, to.topRight) > limit ||
      distance(from.bottomRight, to.bottomRight) > limit ||
      distance(from.bottomLeft, to.bottomLeft) > limit
  }

  private fun distance(
    a: DocumentPoint,
    b: DocumentPoint,
  ): Float = hypot(a.x - b.x, a.y - b.y)
}
