package dev.davidv.translator.library.scan.capture

import uniffi.translator_align.DocumentQuad
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a page looks like inside its outline, coarse enough to stay the same while the hand
 * shakes or the light changes and fine enough to tell the next printed page apart: the mean
 * brightness of a [GRID] × [GRID] grid over the page, sampled through the outline (so it follows
 * the page when the camera moves), with the page's overall light slope removed and scaled to a
 * mean of 0 and a standard deviation of [SCALE] grey steps per unit.
 *
 * Two signatures are compared with [distance], one minus their correlation: below [SAME_PAGE] the
 * page is the same, above [NEW_PAGE] it is another page, and between the two it is not known.
 */
class PageSignature(
  internal val values: ByteArray,
) {
  init {
    require(values.size == CELLS) { "A signature has $CELLS cells" }
  }

  /** One minus the correlation of the two grids: 0 for the same page, about 1 for unrelated pages. */
  fun distance(other: PageSignature): Float {
    var sa = 0.0
    var sb = 0.0
    for (i in 0 until CELLS) {
      sa += values[i]
      sb += other.values[i]
    }
    val ma = sa / CELLS
    val mb = sb / CELLS
    var ab = 0.0
    var aa = 0.0
    var bb = 0.0
    for (i in 0 until CELLS) {
      val a = values[i] - ma
      val b = other.values[i] - mb
      ab += a * b
      aa += a * a
      bb += b * b
    }
    if (aa <= 0.0 || bb <= 0.0) return 1f
    return (1.0 - ab / sqrt(aa * bb)).toFloat()
  }

  /** The signature as text, for storing next to a scan; [decode] reads it back. */
  fun encode(): String = values.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

  companion object {
    /** Cells along each side of the grid. */
    const val GRID = 32

    /** Cells in a signature. */
    const val CELLS = GRID * GRID

    /** Distance below which two signatures show the same page. */
    const val SAME_PAGE = 0.35f

    /** Distance above which two signatures show different pages. */
    const val NEW_PAGE = 0.55f

    /** Points sampled along each side of one cell. */
    private const val SAMPLES = 3

    /** Share of each side left out at the page's edges, where the outline may cut the table. */
    private const val INSET = 0.05f

    /** Grey levels a page's cells must vary by (standard deviation) to have a signature. */
    private const val MIN_CONTRAST = 2.5

    /** Stored units per standard deviation. */
    private const val SCALE = 32.0

    /**
     * The signature of the page inside [quad] in a grey RGBA frame of [width] × [height] (each
     * pixel's first byte is its brightness), or null when the page is too even to be told apart
     * from another one (a blank page, a page in the dark).
     */
    fun of(
      rgba: ByteArray,
      width: Int,
      height: Int,
      quad: DocumentQuad,
    ): PageSignature? {
      if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return null
      val cells = DoubleArray(CELLS)
      val span = 1f - 2 * INSET
      for (row in 0 until GRID) {
        for (col in 0 until GRID) {
          var sum = 0
          for (sy in 0 until SAMPLES) {
            val v = INSET + span * (row + (sy + 0.5f) / SAMPLES) / GRID
            for (sx in 0 until SAMPLES) {
              val u = INSET + span * (col + (sx + 0.5f) / SAMPLES) / GRID
              val x = bilinear(quad.topLeft.x, quad.topRight.x, quad.bottomRight.x, quad.bottomLeft.x, u, v)
              val y = bilinear(quad.topLeft.y, quad.topRight.y, quad.bottomRight.y, quad.bottomLeft.y, u, v)
              val px = x.toInt().coerceIn(0, width - 1)
              val py = y.toInt().coerceIn(0, height - 1)
              sum += rgba[(py * width + px) * 4].toInt() and 0xFF
            }
          }
          cells[row * GRID + col] = sum.toDouble() / (SAMPLES * SAMPLES)
        }
      }
      removeSlope(cells)
      var sq = 0.0
      for (c in cells) sq += c * c
      val sd = sqrt(sq / CELLS)
      if (sd < MIN_CONTRAST) return null
      return PageSignature(ByteArray(CELLS) { (cells[it] / sd * SCALE).roundToInt().coerceIn(-127, 127).toByte() })
    }

    /** The signature [encode] wrote, or null when [text] is not one. */
    fun decode(text: String): PageSignature? {
      if (text.length != CELLS * 2) return null
      val bytes = ByteArray(CELLS)
      for (i in 0 until CELLS) {
        val hi = Character.digit(text[2 * i], 16)
        val lo = Character.digit(text[2 * i + 1], 16)
        if (hi < 0 || lo < 0) return null
        bytes[i] = ((hi shl 4) or lo).toByte()
      }
      return PageSignature(bytes)
    }

    private fun bilinear(
      tl: Float,
      tr: Float,
      br: Float,
      bl: Float,
      u: Float,
      v: Float,
    ): Float = (1 - u) * (1 - v) * tl + u * (1 - v) * tr + u * v * br + (1 - u) * v * bl

    /**
     * Takes the best plane a + b·col + c·row off [cells], so an even change of light across the
     * page (a lamp on one side, the page's own curve) is not counted as content.
     */
    private fun removeSlope(cells: DoubleArray) {
      // On a regular grid centred on 0 the three terms are independent least-squares fits.
      val mid = (GRID - 1) / 2.0
      var mean = 0.0
      var sx = 0.0
      var sy = 0.0
      var xx = 0.0
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          val v = cells[r * GRID + c]
          mean += v
          sx += v * (c - mid)
          sy += v * (r - mid)
        }
      }
      for (c in 0 until GRID) xx += (c - mid) * (c - mid)
      xx *= GRID
      mean /= CELLS
      val bx = sx / xx
      val by = sy / xx
      for (r in 0 until GRID) {
        for (c in 0 until GRID) cells[r * GRID + c] -= mean + bx * (c - mid) + by * (r - mid)
      }
    }
  }
}
