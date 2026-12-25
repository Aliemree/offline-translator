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

  /** True while the page in view is one already taken; automatic capture waits for the next page. */
  val pageSpent: Boolean
    get() = spent != null && missingSince == null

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
      if (now - missing >= leaveMs) spent = null
      return false
    }
    missingSince = null
    val quad = q.quad
    spent?.let { if (moved(it, quad)) spent = null }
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

  /** The photo last taken was not stored: the page in view may be taken again once the wait is over. */
  fun captureFailed() {
    spent = null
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
