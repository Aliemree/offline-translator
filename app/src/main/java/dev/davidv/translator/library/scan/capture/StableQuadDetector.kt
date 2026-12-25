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
 * outline of the still run, so a slow drift also starts the wait again.
 *
 * Every outline is offered, also while no photo can be taken (`armed` false): such outlines only
 * keep track of the page, so a page turned while a photo is saved or checked is seen. A run that
 * becomes armed starts its wait again, so the photo never follows a tap on the screen at once.
 *
 * A [QuadSource.FALLBACK] outline (no page in view) or a [QuadQuality.BAD] one never counts and
 * ends the run. A page that triggered, or that was in view when [reset] was called, is spent: it
 * triggers again only after it moves by more than the limit or has been out of view for at least
 * [leaveMs], so one blurred or covered frame does not make the same page new. Every trigger and
 * every [reset] also start a wait of [cooldownMs] in which nothing triggers, which gives the user
 * time to turn to the next page. A gap of more than [windowMs] between two outlines (the scanner
 * was paused or rebuilt) starts the run again but keeps the spent page, so it is not taken twice.
 *
 * A photo that is not stored gives the page back only when the failure may pass on its own and it
 * is not the second automatic failure in a row; otherwise the page stays spent and [stalled] is
 * true until the page changes or the user takes a photo, so a lasting failure (full storage, a
 * full scan) is tried once and not again every few seconds. [spendFirstPage] treats the first
 * page seen as taken, for a scanner that continues a scan whose last page may still be in view.
 *
 * [clock] gives milliseconds of a monotonic clock. Not thread-safe: one caller offers outlines in order.
 */
class StableQuadDetector(
  private val windowMs: Long = 1_000,
  private val maxMovePercentOfDiagonal: Float = 1.5f,
  private val clock: () -> Long,
  private val cooldownMs: Long = 2_000,
  private val leaveMs: Long = 500,
) {
  private var anchor: DocumentQuad? = null
  private var since = 0L
  private var last = Long.MIN_VALUE
  private var spent: DocumentQuad? = null
  private var quietUntil = Long.MIN_VALUE
  private var missingSince: Long? = null
  private var wasArmed = false
  private var autoFailures = 0
  private var stalledOnPage = false
  private var spendNext = false

  /** True while the page in view is one already taken; automatic capture waits for the next page. */
  val pageSpent: Boolean
    get() = spent != null && missingSince == null

  /** True while automatic capture gave up on the page in view after a photo that was not stored. */
  val stalled: Boolean
    get() = stalledOnPage && pageSpent

  /**
   * Takes the next live outline; true when the photo is to be taken now. While [armed] is false
   * the outline is only tracked and nothing triggers.
   */
  fun offer(
    q: QuadDetection,
    armed: Boolean = true,
  ): Boolean {
    val now = clock()
    val gap = last != Long.MIN_VALUE && now - last > windowMs
    last = now
    val arming = armed && !wasArmed
    wasArmed = armed
    if (q.source == QuadSource.FALLBACK || q.quality == QuadQuality.BAD) {
      anchor = null
      val missing = missingSince ?: now.also { missingSince = it }
      if (now - missing >= leaveMs) {
        release()
        spendNext = false
      }
      return false
    }
    missingSince = null
    val quad = q.quad
    if (spendNext) {
      spendNext = false
      spent = quad
    }
    spent?.let { if (moved(it, quad)) release() }
    val current = anchor
    if (current == null || gap || arming || moved(current, quad)) {
      anchor = quad
      since = now
      return false
    }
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

  /** The first page seen from now on counts as taken, until it moves or leaves the view. */
  fun spendFirstPage() {
    spendNext = true
  }

  private fun release() {
    spent = null
    stalledOnPage = false
  }

  private fun spend(now: Long) {
    spent = anchor ?: spent
    anchor = null
    quietUntil = now + cooldownMs
  }

  private fun moved(
    from: DocumentQuad,
    to: DocumentQuad,
  ): Boolean {
    val diagonal = maxOf(distance(from.topLeft, from.bottomRight), distance(from.topRight, from.bottomLeft))
    if (diagonal <= 0f) return true
    val limit = diagonal * maxMovePercentOfDiagonal / 100f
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
