package dev.davidv.translator.library.scan.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

class PageSignatureTest {
  private val width = 640
  private val height = 480
  private val pageWidth = 300
  private val pageHeight = 400

  /**
   * A 300 × 400 px printed page (paper 210, ink 50). [lineSpacing] > 0 gives a book page: a running
   * head, then full-width justified lines [lineSpacing] px apart with a paragraph end or an indent
   * now and then, so every page of the book has the same margins and line rows and only the words
   * differ. [lineSpacing] 0 gives lines of random length with random paragraph breaks.
   */
  private fun page(
    seed: Int,
    lineSpacing: Int = 0,
    text: Boolean = true,
  ): IntArray {
    val p = IntArray(pageWidth * pageHeight) { 210 }
    if (!text) return p
    val r = Random(seed)

    fun ink(
      x0: Int,
      x1: Int,
      y0: Int,
      y1: Int,
    ) {
      for (y in y0 until y1) for (x in x0 until x1) p[y * pageWidth + x] = 50
    }
    if (lineSpacing > 0) {
      ink(100, 200, 10, 16)
      val inkHeight = minOf(7, lineSpacing - 2)
      var line = 24
      while (line < pageHeight - 30) {
        val end = if (r.nextInt(12) == 0) 20 + r.nextInt(60, 240) else pageWidth - 20
        var x = 20 + if (r.nextInt(12) == 0) 30 else 0
        while (x < end) {
          val word = r.nextInt(12, 40)
          ink(x, minOf(x + word, end), line, line + inkHeight)
          x += word + 6
        }
        line += lineSpacing
      }
    } else {
      var line = 24
      while (line < 380) {
        if (r.nextInt(6) == 0) {
          line += 14
          continue
        }
        val indent = if (r.nextInt(5) == 0) 30 else 0
        val end = 20 + indent + r.nextInt(120, 260 - indent)
        var x = 20 + indent
        while (x < end) {
          val word = r.nextInt(12, 40)
          ink(x, minOf(x + word, end), line, line + 7)
          x += word + 6
        }
        line += 14
      }
    }
    return p
  }

  /**
   * A 300 × 400 px page of faint print (paper 205, ink 130 to 160): full-width justified lines
   * [lineSpacing] px apart, each word drawn as 2 px strokes and dots as in a worn naskh book, so
   * the text is far fainter than a hand over the page.
   */
  private fun faintPage(
    seed: Int,
    lineSpacing: Int,
  ): IntArray {
    val p = IntArray(pageWidth * pageHeight) { 205 }
    val r = Random(seed)

    fun dot(
      x: Int,
      y: Int,
      ink: Int,
    ) {
      for (yy in y..y + 1) {
        for (xx in x..x + 1) {
          if (xx in 0 until pageWidth && yy in 0 until pageHeight) p[yy * pageWidth + xx] = minOf(p[yy * pageWidth + xx], ink)
        }
      }
    }
    var line = 24
    while (line < pageHeight - 30) {
      val end = if (r.nextInt(10) == 0) 20 + r.nextInt(60, 240) else pageWidth - 20
      var x = 20 + if (r.nextInt(10) == 0) 30 else 0
      while (x < end) {
        val word = minOf(r.nextInt(14, 44), end - x)
        val ink = r.nextInt(130, 161)
        // The baseline stroke of the word, then its upright strokes and the dots above or below it.
        for (k in 0 until word) if (r.nextInt(4) != 0) dot(x + k, line + 6, ink)
        repeat(word / 4) {
          val sx = x + r.nextInt(word)
          val top = line + r.nextInt(0, 4)
          for (y in top..line + 6) dot(sx, y, ink)
        }
        repeat(word / 8) { dot(x + r.nextInt(word), line + if (r.nextBoolean()) 1 else 9, ink) }
        x += word + r.nextInt(5, 9)
      }
      line += lineSpacing
    }
    return p
  }

  /**
   * [rgba] with a thumb laid over it in the frame (an ellipse of 90 × 70 px around ([x], [y]) at
   * grey [grey] with a little noise), as a reader's thumb that holds the book open.
   */
  private fun withThumb(
    rgba: ByteArray,
    x: Int = 455,
    y: Int = 260,
    grey: Int = 95,
    seed: Int = 0,
  ): ByteArray {
    val out = rgba.copyOf()
    val n = Random(seed)
    for (fy in 0 until height) {
      for (fx in 0 until width) {
        val ex = (fx - x) / 45.0
        val ey = (fy - y) / 35.0
        if (ex * ex + ey * ey < 1) {
          val v = (grey + n.nextInt(-6, 7)).coerceIn(0, 255).toByte()
          val i = (fy * width + fx) * 4
          out[i] = v
          out[i + 1] = v
          out[i + 2] = v
        }
      }
    }
    return out
  }

  /** [rgba] with a lamp's glare of [amplitude] grey levels around ([x], [y]) with a spread of [radius] px. */
  private fun withGlare(
    rgba: ByteArray,
    amplitude: Int = 90,
    x: Int = 380,
    y: Int = 200,
    radius: Double = 50.0,
  ): ByteArray {
    val out = rgba.copyOf()
    for (fy in 0 until height) {
      for (fx in 0 until width) {
        val d2 = ((fx - x) * (fx - x) + (fy - y) * (fy - y)) / (2 * radius * radius)
        val i = (fy * width + fx) * 4
        val v = ((out[i].toInt() and 0xFF) + amplitude * exp(-d2)).toInt().coerceIn(0, 255).toByte()
        out[i] = v
        out[i + 1] = v
        out[i + 2] = v
      }
    }
    return out
  }

  /** [rgba] blurred by a 3 × 3 box [times] times, as a frame a little out of focus. */
  private fun blurred(
    rgba: ByteArray,
    times: Int = 1,
  ): ByteArray {
    var g = IntArray(width * height) { rgba[it * 4].toInt() and 0xFF }
    repeat(times) {
      val next = IntArray(width * height)
      for (fy in 0 until height) {
        for (fx in 0 until width) {
          var s = 0
          for (dy in -1..1) for (dx in -1..1) s += g[(fy + dy).coerceIn(0, height - 1) * width + (fx + dx).coerceIn(0, width - 1)]
          next[fy * width + fx] = s / 9
        }
      }
      g = next
    }
    val out = rgba.copyOf()
    for (i in g.indices) {
      out[i * 4] = g[i].toByte()
      out[i * 4 + 1] = g[i].toByte()
      out[i * 4 + 2] = g[i].toByte()
    }
    return out
  }

  /** Where [page] lies in a camera frame: its centre, its turn in degrees and its scale. */
  private data class Pose(
    val cx: Float = 320f,
    val cy: Float = 240f,
    val degrees: Float = 0f,
    val scale: Float = 1f,
  ) {
    /** The frame point of page point ([px], [py]). */
    fun toFrame(
      px: Float,
      py: Float,
    ): DocumentPoint {
      val a = Math.toRadians(degrees.toDouble())
      val x = (px - 150f) * scale
      val y = (py - 200f) * scale
      return DocumentPoint((cx + x * cos(a) - y * sin(a)).toFloat(), (cy + x * sin(a) + y * cos(a)).toFloat())
    }
  }

  /**
   * A grey RGBA camera frame of [page] laid at [pose] on a dark table, lit [light] times as bright
   * with [gradient] more light on the right than on the left, and sensor noise of up to [noise].
   */
  private fun shoot(
    page: IntArray,
    pose: Pose = Pose(),
    light: Float = 1f,
    gradient: Float = 0f,
    noise: Int = 0,
    seed: Int = 0,
  ): ByteArray {
    val a = Math.toRadians(pose.degrees.toDouble())
    val n = Random(seed)
    val out = ByteArray(width * height * 4)
    for (fy in 0 until height) {
      for (fx in 0 until width) {
        val dx = fx + 0.5 - pose.cx
        val dy = fy + 0.5 - pose.cy
        val px = ((dx * cos(a) + dy * sin(a)) / pose.scale + 150).toInt()
        val py = ((-dx * sin(a) + dy * cos(a)) / pose.scale + 200).toInt()
        val base = if (px in 0 until pageWidth && py in 0 until pageHeight) page[py * pageWidth + px] else 40
        val lit = base * light * (1 + gradient * (fx.toFloat() / width - 0.5f))
        val v = (lit + if (noise > 0) n.nextInt(-noise, noise + 1) else 0).toInt().coerceIn(0, 255)
        val i = (fy * width + fx) * 4
        out[i] = v.toByte()
        out[i + 1] = v.toByte()
        out[i + 2] = v.toByte()
        out[i + 3] = -1
      }
    }
    return out
  }

  /** The outline a detector finds for a page at [pose], each corner off by up to [error] px. */
  private fun outline(
    pose: Pose = Pose(),
    error: Float = 0f,
    seed: Int = 0,
  ): DocumentQuad {
    val r = Random(seed + 1)

    fun off(p: DocumentPoint) = DocumentPoint(p.x + r.nextFloat() * 2 * error - error, p.y + r.nextFloat() * 2 * error - error)
    return DocumentQuad(
      off(pose.toFrame(0f, 0f)),
      off(pose.toFrame(pageWidth.toFloat(), 0f)),
      off(pose.toFrame(pageWidth.toFloat(), pageHeight.toFloat())),
      off(pose.toFrame(0f, pageHeight.toFloat())),
    )
  }

  private fun sign(
    rgba: ByteArray,
    q: DocumentQuad,
  ) = checkNotNull(PageSignature.of(rgba, width, height, q)) { "the page has a signature" }

  @Test
  fun consecutivePagesOfABookWithFullWidthLinesAreNewPages() {
    // Every page has the same margins and line rows; only the words tell two pages apart. A page
    // turned on a stand lies where the last one lay, with a pixel of outline error.
    for (spacing in listOf(10, 14, 16, 18, 20, 24)) {
      for (n in 0 until 8) {
        val seed = spacing * 100 + n
        val taken = sign(shoot(page(seed, spacing), noise = 6, seed = 1), outline(error = 1f, seed = 1))
        val next = sign(shoot(page(seed + 1, spacing), light = 0.95f, noise = 6, seed = 2), outline(error = 1f, seed = 2))
        val d = taken.distance(next)
        assertTrue("line spacing $spacing, page $n: distance $d", d > PageSignature.NEW_PAGE)
      }
    }
  }

  @Test
  fun thumbHoldingTheBookOpenDoesNotMakeTwoPagesAlike() {
    // The same dark thumb lies over the outer edge of every page while the reader turns them.
    fun withThumb(p: IntArray): IntArray {
      for (y in 220 until 300) for (x in 250 until pageWidth) if ((x - 300) * (x - 300) / 2500.0 + (y - 260) * (y - 260) / 1600.0 < 1) p[y * pageWidth + x] = 90
      return p
    }
    for (n in 0 until 6) {
      val seed = 900 + n
      val taken = sign(shoot(withThumb(page(seed, 18)), noise = 6, seed = 1), outline(error = 1f, seed = 1))
      val next = sign(shoot(withThumb(page(seed + 1, 18)), noise = 6, seed = 2), outline(error = 1f, seed = 2))
      val d = taken.distance(next)
      assertTrue("page $n: distance $d", d > PageSignature.NEW_PAGE)
    }
  }

  @Test
  fun fixedThumbOverFaintPrintDoesNotMakeConsecutivePagesAlike() {
    // A tablet on a stand: the reader's thumb holds the book open at the same place on every page.
    for (spacing in listOf(18, 20, 24)) {
      for (n in 0 until 5) {
        val seed = 3_000 + spacing * 10 + n
        val taken = sign(withThumb(shoot(faintPage(seed, spacing), noise = 6, seed = 1), seed = 1), outline(error = 1f, seed = 1))
        val next = sign(withThumb(shoot(faintPage(seed + 1, spacing), noise = 6, seed = 2), seed = 2), outline(error = 1f, seed = 2))
        val d = taken.distance(next)
        assertTrue("line spacing $spacing, page $n: distance $d", d > PageSignature.NEW_PAGE)
      }
    }
  }

  @Test
  fun thumbGlareAndBlurOverFaintPrintNeverMakeConsecutivePagesTheSame() {
    // A lighter thumb that moves a little, a lamp's glare at one place and a frame out of focus.
    for (n in 0 until 6) {
      val seed = 4_000 + n

      fun frame(
        s: Int,
        k: Int,
      ) = withGlare(
        blurred(
          withThumb(shoot(faintPage(s, 20), noise = 6, seed = k), x = 455 + (k % 3) * 4, y = 260 + (k % 5) * 3, grey = 125, seed = k),
        ),
      )
      val taken = sign(frame(seed, 2 * n), outline(error = 1.5f, seed = 2 * n))
      val next = sign(frame(seed + 1, 2 * n + 1), outline(error = 1.5f, seed = 2 * n + 1))
      val d = taken.distance(next)
      assertTrue("page $n: distance $d", d >= PageSignature.SAME_PAGE)
      val blurredTaken = sign(blurred(withThumb(shoot(faintPage(seed, 20), noise = 6, seed = 3)), 2), outline(error = 1f, seed = 3))
      val blurredNext = sign(blurred(withThumb(shoot(faintPage(seed + 1, 20), noise = 6, seed = 4)), 2), outline(error = 1f, seed = 4))
      val db = blurredTaken.distance(blurredNext)
      assertTrue("blurred page $n: distance $db", db > PageSignature.NEW_PAGE)
    }
  }

  @Test
  fun thumbLaidOnTheSamePageKeepsItTheSamePage() {
    for (n in 0 until 4) {
      val book = faintPage(5_000 + n, 20)
      val taken = sign(shoot(book, noise = 6, seed = 1), outline(error = 1f, seed = 1))
      val held = sign(withThumb(shoot(book, noise = 6, seed = 2), seed = 2), outline(error = 1f, seed = 2))
      val d = taken.distance(held)
      assertTrue("page $n: distance $d", d < PageSignature.SAME_PAGE)
    }
  }

  @Test
  fun handOverAQuarterOfTwoPagesDoesNotMakeThemAlike() {
    // A flat hand holds the lower outer quarter of every page down while the pages are turned.
    fun withHand(rgba: ByteArray): ByteArray {
      for (fy in 240 until 460) {
        for (fx in 150 until 320) {
          val i = (fy * width + fx) * 4
          rgba[i] = 100.toByte()
          rgba[i + 1] = 100.toByte()
          rgba[i + 2] = 100.toByte()
        }
      }
      return rgba
    }
    for (n in 0 until 4) {
      val seed = 6_000 + n
      val taken = sign(withHand(shoot(faintPage(seed, 20), noise = 6, seed = 1)), outline(error = 1f, seed = 1))
      val next = sign(withHand(shoot(faintPage(seed + 1, 20), noise = 6, seed = 2)), outline(error = 1f, seed = 2))
      assertTrue(taken.values.count { it == PageSignature.LEFT_OUT } > PageSignature.CELLS / 5)
      val d = taken.distance(next)
      assertTrue("page $n: distance $d", d > PageSignature.NEW_PAGE)
    }
  }

  @Test
  fun signaturesWithoutEnoughCommonCellsHaveNoKnownDistance() {
    // Each signature leaves out the half the other one keeps: there is nothing to compare.
    val top = ByteArray(PageSignature.CELLS) { if (it < PageSignature.CELLS / 2) (it % 7 * 10 - 30).toByte() else PageSignature.LEFT_OUT }
    val bottom =
      ByteArray(PageSignature.CELLS) { if (it >= PageSignature.CELLS / 2) (it % 5 * 10 - 20).toByte() else PageSignature.LEFT_OUT }
    assertTrue(PageSignature(top).distance(PageSignature(bottom)).isNaN())
  }

  @Test
  fun leftOutCellsReadBackFromTheStoredText() {
    val taken = sign(withThumb(shoot(faintPage(7_000, 20), noise = 6, seed = 1), seed = 1), outline())
    assertTrue(taken.values.any { it == PageSignature.LEFT_OUT })
    val back = checkNotNull(PageSignature.decode(taken.encode()))
    assertTrue(taken.values.contentEquals(back.values))
  }

  @Test
  fun samePageOfABookShotAgainIsTheSamePage() {
    // A reopened scan: the page lies elsewhere in the frame, turned by a few degrees, nearer or
    // farther, in other light with a lamp on one side, and the outline is found 2 px off.
    val poses =
      listOf(
        Pose(cx = 300f, cy = 250f, degrees = 3f, scale = 0.95f),
        Pose(cx = 345f, cy = 228f, degrees = -4f, scale = 1.05f),
        Pose(cx = 310f, cy = 236f, degrees = 1.5f, scale = 0.9f),
      )
    for (spacing in listOf(8, 10, 14, 18, 24)) {
      val book = page(spacing * 7, spacing)
      val taken = sign(shoot(book, noise = 6, seed = 1), outline(error = 1f, seed = 1))
      poses.forEachIndexed { i, pose ->
        val frame = shoot(book, pose, light = 0.7f, gradient = 0.3f, noise = 10, seed = 10 + i)
        val again = sign(frame, outline(pose, error = 2f, seed = 10 + i))
        val d = taken.distance(again)
        assertTrue("line spacing $spacing, pose $i: distance $d", d < PageSignature.SAME_PAGE)
      }
    }
  }

  @Test
  fun handTremorOfABookPageIsTheSamePage() {
    // Small lines close together are the hardest: a few pixels of hand movement cover a line.
    for (spacing in listOf(8, 10, 12, 14)) {
      val book = page(spacing * 11, spacing)
      val taken = sign(shoot(book, noise = 6, seed = 1), outline(error = 1f, seed = 1))
      for (shift in listOf(2, 5, 8)) {
        val pose = Pose(cx = 320f + shift, cy = 240f + shift / 2f)
        val seen = sign(shoot(book, pose, light = 0.9f, noise = 8, seed = shift), outline(pose, error = 1f, seed = shift))
        val d = taken.distance(seen)
        assertTrue("line spacing $spacing, shift $shift: distance $d", d < PageSignature.SAME_PAGE)
      }
    }
  }

  @Test
  fun samePageUnderHandTremorAndOtherLightIsTheSamePage() {
    val taken = sign(shoot(page(5)), outline())
    for (shift in listOf(2, 5, 8)) {
      // The hand moved the tablet by a few pixels, the outline moved with the page (with one
      // pixel of detector error), the light changed and the sensor adds noise.
      val pose = Pose(cx = 320f + shift, cy = 240f + shift / 2)
      val seen = sign(shoot(page(5), pose, light = 0.85f, noise = 12, seed = shift), outline(pose, error = 1f, seed = shift))
      val d = taken.distance(seen)
      assertTrue("shift $shift: distance $d", d < PageSignature.SAME_PAGE)
    }
  }

  @Test
  fun nextPageInTheSamePlaceIsANewPage() {
    val taken = sign(shoot(page(5)), outline())
    for (next in 6..15) {
      val seen = sign(shoot(page(next), noise = 12, seed = next), outline())
      val d = taken.distance(seen)
      assertTrue("page $next: distance $d", d > PageSignature.NEW_PAGE)
    }
  }

  @Test
  fun blankPageHasNoSignature() {
    // A page without content cannot be told apart from the next blank page, also with a lamp on one side.
    assertNull(PageSignature.of(shoot(page(1, text = false), noise = 3), width, height, outline()))
    assertNull(PageSignature.of(shoot(page(1, text = false), light = 0.7f, gradient = 0.4f, noise = 8, seed = 4), width, height, outline()))
  }

  @Test
  fun encodedSignatureReadsBackTheSame() {
    val taken = sign(shoot(page(9, 16)), outline())
    val back = checkNotNull(PageSignature.decode(taken.encode()))
    assertEquals(0f, taken.distance(back), 1e-4f)
    assertNull(PageSignature.decode("not a signature"))
    assertNull(PageSignature.decode(""))
  }

  @Test
  fun signatureOfTheEarlierSizeIsNotRead() {
    // A signature stored by a build with a 32 × 32 grid is not a signature of this one.
    assertNull(PageSignature.decode("00".repeat(32 * 32)))
  }

  @Test
  fun outlineReachingOutOfTheFrameIsStillSigned() {
    val partly = DocumentQuad(DocumentPoint(-40f, -20f), DocumentPoint(400f, -20f), DocumentPoint(400f, 600f), DocumentPoint(-40f, 600f))
    // Points outside the frame read the nearest edge pixel; nothing throws.
    PageSignature.of(shoot(page(3)), width, height, partly)
  }
}
