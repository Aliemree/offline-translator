package dev.davidv.translator.library.scan.capture

import uniffi.translator_align.DocumentQuad
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a page's own text looks like inside its outline: where the words and the gaps between them
 * fall, without what every page of a book shares. The page is sampled through the outline (so the
 * grid follows the page when the camera moves) on a [GRID] × [GRID] grid, then
 * - cells that are not text are left out: a band of [MARGIN] cells along the outline (where the
 *   table or the hand holding the page shows when the outline is a little off) and every dark
 *   blob too large to be print (a thumb, a hand, a shadow; see [blobs]). A left-out cell holds
 *   [LEFT_OUT], counts in no statistic below and is skipped when two signatures are compared, so
 *   the same thumb at the same place on two pages does not make them look alike;
 * - the local mean over [LOCAL_RADIUS] cells around each cell is taken off, which removes the
 *   light across the page and the large layout (margins, a picture's frame);
 * - what is left is divided by its local contrast over [CONTRAST_RADIUS] cells, so glare or a
 *   shadow that fades the print in one part does not leave the text lines' pattern behind;
 * - the mean along each row and each column over [LINE_RADIUS] cells each way is taken off, and
 *   then each whole row's and column's mean, which removes the text lines and the line ends that
 *   the pages of a book have at the same places, also where glare fades part of a line (the
 *   text-line layout is the same on every page of a book, so it tells nothing about which page is
 *   in view);
 * - what is left (the word layout of this page, with its paragraph ends and indents) is smoothed
 *   over one cell to bear sensor noise, clipped at [CLIP] robust standard deviations so a folded
 *   corner does not outweigh the text, and scaled to a standard deviation of [SCALE] units.
 *
 * Two signatures are compared with [distance]: one minus the best correlation over a shift of up
 * to [MAX_SHIFT] cells each way, over the cells both keep, so an outline found a few pixels off
 * still matches. Below [SAME_PAGE] the page is the same, above [NEW_PAGE] it is another page, and
 * between the two (or when too few cells are kept by both) it is not known.
 *
 * The limits come from 180 consecutive pages of two printed Ottoman books (scanned PDFs, ~23 and
 * ~15 full-width lines a page, one of them in faint print) and synthetic justified pages of 8 to
 * 26 px line spacing, each put into a 640 × 480 camera frame. The same page shot again with
 * another position, angle (up to 10°), keystone, light, blur, a thumb or glare and 5 px of
 * outline error stays at or below 0.42; strong page curvature reaches 0.57, which is not known,
 * never another page. The next page stays at or above 0.82, also with a thumb held at the same
 * place on every page, and at or above 0.72 with a moving thumb, blur and a lamp's glare at one
 * place. Glare that burns out a third of the page together with blur, a gutter shadow and a thumb
 * can still make two pages look the same; the screen then says that the page looks unchanged.
 */
class PageSignature(
  internal val values: ByteArray,
) {
  init {
    require(values.size == CELLS) { "A signature has $CELLS cells" }
  }

  /**
   * One minus the best correlation of the two grids over shifts of up to [MAX_SHIFT] cells: 0 for
   * the same page, about 1 for unrelated pages, and NaN (neither the same nor another page) when
   * the two keep too few cells in common to tell.
   */
  fun distance(other: PageSignature): Float {
    var best = Double.NaN
    for (dy in -MAX_SHIFT..MAX_SHIFT) {
      for (dx in -MAX_SHIFT..MAX_SHIFT) {
        val c = correlation(other, dx, dy)
        if (!c.isNaN() && (best.isNaN() || c > best)) best = c
      }
    }
    return (1.0 - best).toFloat()
  }

  /**
   * The correlation of this grid with [other] moved by ([dx], [dy]) cells, over the cells both
   * keep where they overlap; NaN when fewer than [MIN_COMMON] cells are kept by both.
   */
  private fun correlation(
    other: PageSignature,
    dx: Int,
    dy: Int,
  ): Double {
    val r0 = maxOf(0, dy)
    val r1 = GRID + minOf(0, dy)
    val c0 = maxOf(0, dx)
    val c1 = GRID + minOf(0, dx)
    var n = 0
    var sa = 0L
    var sb = 0L
    var ab = 0L
    var aa = 0L
    var bb = 0L
    for (r in r0 until r1) {
      val ra = r * GRID
      val rb = (r - dy) * GRID - dx
      for (c in c0 until c1) {
        val va = values[ra + c]
        val vb = other.values[rb + c]
        if (va == LEFT_OUT || vb == LEFT_OUT) continue
        val a = va.toLong()
        val b = vb.toLong()
        n++
        sa += a
        sb += b
        ab += a * b
        aa += a * a
        bb += b * b
      }
    }
    if (n < MIN_COMMON) return Double.NaN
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

    /** The value of a cell left out of the signature: not text, or not seen. */
    const val LEFT_OUT: Byte = -128

    /** Share of each side left out at the page's edges, where the outline may cut the table. */
    private const val INSET = 0.04f

    /** Cells along each side of the grid left out, where the table or a hand shows when the outline is a little off. */
    private const val MARGIN = 2

    /** Cells two signatures must both keep to be compared; fewer leave the distance unknown. */
    private const val MIN_COMMON = CELLS / 4

    /** Kept cells a signature needs; a page hidden more than this is not signed. */
    private const val MIN_KEPT = CELLS / 2

    /** Cells each way along a line (and a column) over which the text lines' pattern is taken off. */
    private const val LINE_RADIUS = 12

    /** Cells each way over which the local contrast is measured. */
    private const val CONTRAST_RADIUS = 3

    /** Cells each way over which the paper's brightness around a cell is taken (its brightest cell). */
    private const val PAPER_RADIUS = 10

    /** A cell darker than this share of the paper around it may belong to a hand or a shadow. */
    private const val DARK_SHARE = 0.8

    /** A cell darker than this share of the page's paper may belong to a hand, also inside a large one. */
    private const val DEEP_SHARE = 0.6

    /** Percentile of the cells taken as the page's paper. */
    private const val PAPER_PERCENTILE = 0.9

    /** Cells each way that must all be dark for a blob's core: a line of print is never this tall. */
    private const val CORE_RADIUS = 2

    /** Cells each way a blob's core grows back, which also covers its rim and its shadow. */
    private const val GROW_RADIUS = 3

    /** Share of the grid above which dark blobs are taken as dense print, not as a hand, and kept. */
    private const val MAX_BLOB_SHARE = 0.3

    /** Cells each way over which the local mean is taken off. */
    private const val LOCAL_RADIUS = 6

    /**
     * Grey levels the word layout must vary by (standard deviation) for a signature. A blank page
     * under strong sensor noise stays below it; a printed page in dim light stays above it.
     */
    private const val MIN_CONTRAST = 0.6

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
      val keep = kept(cells)
      var keptCount = 0
      for (k in keep) if (k) keptCount++
      if (keptCount < MIN_KEPT) return null
      val local = keptMean(cells, keep, LOCAL_RADIUS)
      for (i in 0 until CELLS) cells[i] = if (keep[i]) cells[i] - local[i] else 0.0
      // Divided by the local contrast and scaled back to the page's own, so faded print weighs as much as clear print.
      val level = rms(cells, keep)
      val squares = DoubleArray(CELLS) { cells[it] * cells[it] }
      val contrast = keptMean(squares, keep, CONTRAST_RADIUS)
      for (i in 0 until CELLS) if (keep[i]) cells[i] = cells[i] / (sqrt(contrast[i]) + 1.0) * level
      // The text lines' pattern left where glare or a shadow changes the print's contrast along a
      // line, taken off line by line and column by column over a stretch of cells.
      val alongRows = keptMean(cells, keep, LINE_RADIUS, 0)
      for (i in 0 until CELLS) if (keep[i]) cells[i] -= alongRows[i]
      val alongColumns = keptMean(cells, keep, 0, LINE_RADIUS)
      for (i in 0 until CELLS) if (keep[i]) cells[i] -= alongColumns[i]
      removeRowsAndColumns(cells, keep)
      val words = keptMean(cells, keep, 1)
      for (i in 0 until CELLS) if (!keep[i]) words[i] = 0.0
      if (rms(words, keep) < MIN_CONTRAST) return null
      // A folded corner or a shadow left in is far darker than text: held to the level of text, it
      // weighs by its area only.
      val magnitudes = DoubleArray(keptCount)
      var m = 0
      for (i in 0 until CELLS) if (keep[i]) magnitudes[m++] = abs(words[i])
      magnitudes.sort()
      val limit = CLIP * MAD_TO_SD * (magnitudes[(keptCount - 1) / 2] + magnitudes[keptCount / 2]) / 2
      for (i in 0 until CELLS) words[i] = words[i].coerceIn(-limit, limit)
      val sd = rms(words, keep)
      if (sd <= 0.0) return null
      return PageSignature(
        ByteArray(CELLS) {
          if (keep[it]) (words[it] / sd * SCALE).roundToInt().coerceIn(-127, 127).toByte() else LEFT_OUT
        },
      )
    }

    /**
     * Which cells of [cells] (mean brightness) are kept as text: all but the [MARGIN] band and the
     * dark [blobs].
     */
    private fun kept(cells: DoubleArray): BooleanArray {
      val keep = BooleanArray(CELLS) { true }
      val blob = blobs(cells)
      var blobCount = 0
      for (b in blob) if (b) blobCount++
      if (blobCount <= MAX_BLOB_SHARE * CELLS) for (i in 0 until CELLS) keep[i] = !blob[i]
      val inner = MARGIN until GRID - MARGIN
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          if (r !in inner || c !in inner) keep[r * GRID + c] = false
        }
      }
      return keep
    }

    /**
     * The dark blobs of [cells] too large to be print: a cell is dark when it is below
     * [DARK_SHARE] of the brightest cell within [PAPER_RADIUS] (the paper around it, which follows
     * glare and shadow) or below [DEEP_SHARE] of the page's paper. A blob's core is a cell whose
     * (2·[CORE_RADIUS] + 1)² neighbourhood is all dark, which a line of print with gaps between
     * the lines never fills; the core then grows by [GROW_RADIUS] cells to cover the blob's rim.
     */
    private fun blobs(cells: DoubleArray): BooleanArray {
      val sorted = cells.copyOf()
      sorted.sort()
      val at = PAPER_PERCENTILE * (CELLS - 1)
      val lo = at.toInt()
      val paper = sorted[lo] + (sorted[minOf(lo + 1, CELLS - 1)] - sorted[lo]) * (at - lo)
      val around = boxMax(cells, PAPER_RADIUS)
      val dark = BooleanArray(CELLS) { cells[it] < around[it] * DARK_SHARE || cells[it] < paper * DEEP_SHARE }
      val core = BooleanArray(CELLS) { allDark(dark, it / GRID, it % GRID) }
      val blob = BooleanArray(CELLS)
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          if (!core[r * GRID + c]) continue
          for (rr in maxOf(0, r - GROW_RADIUS)..minOf(GRID - 1, r + GROW_RADIUS)) {
            for (cc in maxOf(0, c - GROW_RADIUS)..minOf(GRID - 1, c + GROW_RADIUS)) blob[rr * GRID + cc] = true
          }
        }
      }
      return blob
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

    /**
     * True when every cell within [CORE_RADIUS] of ([row], [col]) is [dark]; beyond the grid counts
     * as dark, so a hand reaching over the page's edge is found.
     */
    private fun allDark(
      dark: BooleanArray,
      row: Int,
      col: Int,
    ): Boolean {
      for (r in maxOf(0, row - CORE_RADIUS)..minOf(GRID - 1, row + CORE_RADIUS)) {
        for (c in maxOf(0, col - CORE_RADIUS)..minOf(GRID - 1, col + CORE_RADIUS)) if (!dark[r * GRID + c]) return false
      }
      return true
    }

    /** The root mean square of [values] over the [keep] cells. */
    private fun rms(
      values: DoubleArray,
      keep: BooleanArray,
    ): Double {
      var sq = 0.0
      var n = 0
      for (i in values.indices) {
        if (keep[i]) {
          sq += values[i] * values[i]
          n++
        }
      }
      return if (n == 0) 0.0 else sqrt(sq / n)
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
     * The mean of the [keep] cells of [cells] over the (2·[radius] + 1)² cells around each cell
     * (0 where none is kept); a cell beyond the grid's edge counts as the nearest edge cell.
     */
    private fun keptMean(
      cells: DoubleArray,
      keep: BooleanArray,
      radius: Int,
    ): DoubleArray = keptMean(cells, keep, radius, radius)

    /**
     * The mean of the [keep] cells of [cells] over [across] cells each way along a row and [down]
     * cells each way along a column around each cell (0 where none is kept); a cell beyond the
     * grid's edge counts as the nearest edge cell.
     */
    private fun keptMean(
      cells: DoubleArray,
      keep: BooleanArray,
      across: Int,
      down: Int,
    ): DoubleArray {
      val sums = DoubleArray(CELLS)
      val counts = DoubleArray(CELLS)
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          var s = 0.0
          var k = 0.0
          for (d in -across..across) {
            val i = r * GRID + (c + d).coerceIn(0, GRID - 1)
            if (keep[i]) {
              s += cells[i]
              k++
            }
          }
          sums[r * GRID + c] = s
          counts[r * GRID + c] = k
        }
      }
      val out = DoubleArray(CELLS)
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          var s = 0.0
          var k = 0.0
          for (d in -down..down) {
            val i = (r + d).coerceIn(0, GRID - 1) * GRID + c
            s += sums[i]
            k += counts[i]
          }
          out[r * GRID + c] = if (k > 0) s / k else 0.0
        }
      }
      return out
    }

    /** The largest of [cells] over the (2·[radius] + 1)² cells around each cell, within the grid. */
    private fun boxMax(
      cells: DoubleArray,
      radius: Int,
    ): DoubleArray {
      val across = DoubleArray(CELLS)
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          var m = Double.NEGATIVE_INFINITY
          for (cc in maxOf(0, c - radius)..minOf(GRID - 1, c + radius)) m = maxOf(m, cells[r * GRID + cc])
          across[r * GRID + c] = m
        }
      }
      val out = DoubleArray(CELLS)
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          var m = Double.NEGATIVE_INFINITY
          for (rr in maxOf(0, r - radius)..minOf(GRID - 1, r + radius)) m = maxOf(m, across[rr * GRID + c])
          out[r * GRID + c] = m
        }
      }
      return out
    }

    /** Takes each row's and each column's mean of the [keep] cells off them (the grand mean is counted once). */
    private fun removeRowsAndColumns(
      cells: DoubleArray,
      keep: BooleanArray,
    ) {
      val rowSum = DoubleArray(GRID)
      val colSum = DoubleArray(GRID)
      val rowCount = IntArray(GRID)
      val colCount = IntArray(GRID)
      var all = 0.0
      var count = 0
      for (r in 0 until GRID) {
        for (c in 0 until GRID) {
          val i = r * GRID + c
          if (!keep[i]) continue
          rowSum[r] += cells[i]
          colSum[c] += cells[i]
          rowCount[r]++
          colCount[c]++
          all += cells[i]
          count++
        }
      }
      if (count == 0) return
      all /= count
      for (r in 0 until GRID) {
        val rowMean = if (rowCount[r] > 0) rowSum[r] / rowCount[r] else 0.0
        for (c in 0 until GRID) {
          val i = r * GRID + c
          if (keep[i]) cells[i] -= rowMean + (if (colCount[c] > 0) colSum[c] / colCount[c] else 0.0) - all
        }
      }
    }
  }
}
