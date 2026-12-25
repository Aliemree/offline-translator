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
 * A [QuadSource.FALLBACK] outline (no page in view) or a [QuadQuality.BAD] one never counts and
 * ends the run. A page that triggered, or that was in view when [reset] was called, is spent: it
 * triggers again only after it moves away by more than the limit or leaves the frame, so one page
 * is never taken twice. Every trigger and every [reset] also start a wait of [cooldownMs] in which
 * nothing triggers, which gives the user time to turn to the next page. A gap of more than
 * [windowMs] between two outlines (the scanner was paused) starts the run again.
 *
 * [clock] gives milliseconds of a monotonic clock. Not thread-safe: one caller offers outlines in order.
 */
class StableQuadDetector(
  private val windowMs: Long = 1_000,
  private val maxMovePercentOfDiagonal: Float = 1.5f,
  private val clock: () -> Long,
  private val cooldownMs: Long = 2_000,
) {
  private var anchor: DocumentQuad? = null
  private var since = 0L
  private var last = Long.MIN_VALUE
  private var spent: DocumentQuad? = null
  private var quietUntil = Long.MIN_VALUE

  /** Takes the next live outline; true when the photo is to be taken now. */
  fun offer(q: QuadDetection): Boolean {
    val now = clock()
    val gap = last != Long.MIN_VALUE && now - last > windowMs
    last = now
    if (q.source == QuadSource.FALLBACK || q.quality == QuadQuality.BAD) {
      anchor = null
      spent = null
      return false
    }
    val quad = q.quad
    spent?.let { if (moved(it, quad)) spent = null }
    val current = anchor
    if (current == null || gap || moved(current, quad)) {
      anchor = quad
      since = now
      return false
    }
    if (spent != null || now - since < windowMs || now < quietUntil) return false
    spend(now)
    return true
  }

  /** A photo was just taken (automatically or by the user): the page in view is not taken again. */
  fun reset() {
    spend(clock())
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
