package dev.davidv.translator.library.scan.capture

import uniffi.translator_align.DocumentQuad
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a page's own text looks like inside its outline: where the words and the gaps between them
 * fall, without what every page of a book shares. The page is sampled through the outline (so the
 * grid follows the page when the camera moves) on a [GRID] × [GRID] grid, then
 * - the local mean over [LOCAL_RADIUS] cells around each cell is taken off, which removes the
 *   light across the page and the large layout (margins, a picture's frame);
 * - each row's and each column's mean is taken off, which removes the text lines and the line
 *   ends that the pages of a book have at the same places;
 * - what is left (the word layout of this page) is smoothed over one cell to bear sensor noise,
 *   clipped at [CLIP] robust standard deviations so a hand or a folded corner does not outweigh
 *   the text, and scaled to a standard deviation of [SCALE] units.
 *
 * Two signatures are compared with [distance]: one minus the best correlation over a shift of up
 * to [MAX_SHIFT] cells each way, so an outline found a few pixels off still matches. Below
 * [SAME_PAGE] the page is the same, above [NEW_PAGE] it is another page, and between the two it is
 * not known.
 *
 * The limits come from 180 consecutive pages of two printed Ottoman books (scanned PDFs, ~23 and
 * ~15 full-width lines a page) and synthetic justified pages of 8 to 26 px line spacing, each put
 * into a 640 × 480 camera frame: the same page shot again with another position, angle (up to
 * 6°), light, blur and 3 px of outline error stays at or below 0.39 (hand tremor at or below
 * 0.23), and the next or the second next page at or above 0.63. On the synthetic scan set (200
 * scenes with tables, hands and folded corners, whose pages share a small set of sentences) other
 * pages stay at or above 0.52.
 */
class PageSignature(
  internal val values: ByteArray,
) {
  init {
    require(values.size == CELLS) { "A signature has $CELLS cells" }
  }

  /**
   * One minus the best correlation of the two grids over shifts of up to [MAX_SHIFT] cells: 0 for
   * the same page, about 1 for unrelated pages.
   */
  fun distance(other: PageSignature): Float {
    var best = -1.0
    for (dy in -MAX_SHIFT..MAX_SHIFT) {
      for (dx in -MAX_SHIFT..MAX_SHIFT) {
        val c = correlation(other, dx, dy)
        if (c > best) best = c
      }
    }
    return (1.0 - best).toFloat()
  }

  /** The correlation of this grid with [other] moved by ([dx], [dy]) cells, over the part both cover. */
  private fun correlation(
    other: PageSignature,
    dx: Int,
    dy: Int,
  ): Double {
    val r0 = maxOf(0, dy)
    val r1 = GRID + minOf(0, dy)
    val c0 = maxOf(0, dx)
    val c1 = GRID + minOf(0, dx)
    val n = (r1 - r0) * (c1 - c0)
    if (n <= 0) return -1.0
    var sa = 0L
    var sb = 0L
    var ab = 0L
    var aa = 0L
    var bb = 0L
    for (r in r0 until r1) {
      val ra = r * GRID
      val rb = (r - dy) * GRID - dx
      for (c in c0 until c1) {
        val a = values[ra + c].toLong()
        val b = other.values[rb + c].toLong()
        sa += a
        sb += b
        ab += a * b
        aa += a * a
        bb += b * b
      }
    }
    val cov = ab - sa.toDouble() * sb / n
    val va = aa - sa.toDouble() * sa / n
    val vb = bb - sb.toDouble() * sb / n
    if (va <= 0.0 || vb <= 0.0) return -1.0
    return cov / sqrt(va * vb)
  }

  /** The signature as text, for storing next to a scan; [decode] reads it back. */
  fun encode(): String = values.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

  companion object {
    /** Cells along each side of the grid. */
    const val GRID = 64

    /** Cells in a signature. */
    const val CELLS = GRID * GRID

    /** Distance below which two signatures show the same page. */
    const val SAME_PAGE = 0.45f

    /** Distance above which two signatures show different pages. */
    const val NEW_PAGE = 0.6f

    /** Cells a compared grid may be moved each way, about 3 % of the page's side. */
    const val MAX_SHIFT = 2

    /** Points sampled along each side of one cell. */
    private const val SAMPLES = 3

    /** Share of each side left out at the page's edges, where the outline may cut the table. */
    private const val INSET = 0.04f

    /** Cells each way over which the local mean is taken off. */
    private const val LOCAL_RADIUS = 6

    /**
     * Grey levels the word layout must vary by (standard deviation) for a signature. A blank page
     * under strong sensor noise stays below it; a printed page in dim light stays above it.
     */
    private const val MIN_CONTRAST = 1.0

    /** Robust standard deviations (from the median absolute value) at which the word layout is clipped. */
    private const val CLIP = 1.5

    /** The standard deviation of normal noise per unit of its median absolute value. */
    private const val MAD_TO_SD = 1.4826

    /** Stored units per standard deviation. */
    private const val SCALE = 32.0

    /**
     * The signature of the page inside [quad] in a grey RGBA frame of [width] × [height] (each
     * pixel's first byte is its brightness), or null when the page has too little text to be told
     * apart from another one (a blank page, a page in the dark).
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
      val local = boxMean(cells, LOCAL_RADIUS)
      for (i in 0 until CELLS) cells[i] -= local[i]
      removeRowsAndColumns(cells)
      val words = boxMean(cells, 1)
      if (rms(words) < MIN_CONTRAST) return null
      // A hand, a folded corner or a shadow is far darker than text: held to the level of text, it
      // weighs by its area only, so the same thumb on two pages does not make them look alike.
      val magnitudes = DoubleArray(CELLS) { abs(words[it]) }
      magnitudes.sort()
      val limit = CLIP * MAD_TO_SD * (magnitudes[CELLS / 2 - 1] + magnitudes[CELLS / 2]) / 2
      for (i in 0 until CELLS) words[i] = words[i].coerceIn(-limit, limit)
      val sd = rms(words)
      if (sd <= 0.0) return null
      return PageSignature(ByteArray(CELLS) { (words[it] / sd * SCALE).roundToInt().coerceIn(-127, 127).toByte() })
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

    private fun rms(values: DoubleArray): Double {
      var sq = 0.0
      for (v in values) sq += v * v
      return sqrt(sq / values.size)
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
     * The mean of [cells] over the (2·[radius] + 1)² cells around each cell; a cell beyond the
     * grid's edge counts as the nearest edge cell.
     */
    private fun boxMean(
      cells: DoubleArray,
      radius: Int,
    ): DoubleArray {
      val n = 2 * radius + 1
      val across = DoubleArray(CELLS)
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          var s = 0.0
          for (k in -radius..radius) s += cells[r * GRID + (c + k).coerceIn(0, GRID - 1)]
          across[r * GRID + c] = s / n
        }
      }
      val out = DoubleArray(CELLS)
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          var s = 0.0
          for (k in -radius..radius) s += across[(r + k).coerceIn(0, GRID - 1) * GRID + c]
          out[r * GRID + c] = s / n
        }
      }
      return out
    }

    /** Takes each row's and each column's mean off [cells] (the grand mean is counted once). */
    private fun removeRowsAndColumns(cells: DoubleArray) {
      val rowMean = DoubleArray(GRID)
      val colMean = DoubleArray(GRID)
      var all = 0.0
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          val v = cells[r * GRID + c]
          rowMean[r] += v
          colMean[c] += v
          all += v
        }
      }
      for (i in 0 until GRID) {
        rowMean[i] /= GRID
        colMean[i] /= GRID
      }
      all /= CELLS
      for (r in 0 until GRID) {
        for (c in 0 until GRID) cells[r * GRID + c] -= rowMean[r] + colMean[c] - all
      }
    }
  }
}
