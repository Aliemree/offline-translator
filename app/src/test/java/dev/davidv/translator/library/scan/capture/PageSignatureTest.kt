package dev.davidv.translator.library.scan.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import kotlin.random.Random

class PageSignatureTest {
  private val width = 640
  private val height = 480

  /** The outline of a 300 × 400 px page whose top left corner is at ([x], [y]). */
  private fun quad(
    x: Float,
    y: Float,
  ) = DocumentQuad(
    DocumentPoint(x, y),
    DocumentPoint(x + 300f, y),
    DocumentPoint(x + 300f, y + 400f),
    DocumentPoint(x, y + 400f),
  )

  /**
   * A grey RGBA camera frame of a printed page laid on a dark table: the page at ([x], [y]), lines
   * of text whose lengths and paragraph breaks come from [seed], lit [light] times as bright and
   * with sensor noise of up to [noise] grey levels.
   */
  private fun frame(
    seed: Int,
    x: Int = 170,
    y: Int = 40,
    light: Float = 1f,
    noise: Int = 0,
    text: Boolean = true,
  ): ByteArray {
    val grey = IntArray(width * height) { 40 }
    for (py in y until y + 400) for (px in x until x + 300) grey[py * width + px] = 210
    if (text) {
      val r = Random(seed)
      var line = y + 24
      while (line < y + 380) {
        if (r.nextInt(6) == 0) {
          line += 14
          continue
        }
        val indent = if (r.nextInt(5) == 0) 30 else 0
        val end = x + 20 + indent + r.nextInt(120, 260 - indent)
        var px = x + 20 + indent
        while (px < end) {
          val word = r.nextInt(12, 40)
          for (wx in px until minOf(px + word, end)) for (wy in line until line + 7) grey[wy * width + wx] = 50
          px += word + 6
        }
        line += 14
      }
    }
    val n = Random(seed * 31 + x + y)
    val out = ByteArray(width * height * 4)
    for (i in grey.indices) {
      val v = (grey[i] * light + if (noise > 0) n.nextInt(-noise, noise + 1) else 0).toInt().coerceIn(0, 255)
      out[i * 4] = v.toByte()
      out[i * 4 + 1] = v.toByte()
      out[i * 4 + 2] = v.toByte()
      out[i * 4 + 3] = -1
    }
    return out
  }

  private fun sign(
    rgba: ByteArray,
    q: DocumentQuad,
  ) = checkNotNull(PageSignature.of(rgba, width, height, q)) { "the page has a signature" }

  @Test
  fun samePageUnderHandTremorAndOtherLightIsTheSamePage() {
    val taken = sign(frame(seed = 5), quad(170f, 40f))
    for (shift in listOf(2, 5, 8)) {
      // The hand moved the tablet by a few pixels, the outline moved with the page (with one
      // pixel of detector error), the light changed and the sensor adds noise.
      val seen = sign(frame(seed = 5, x = 170 + shift, y = 40 + shift / 2, light = 0.85f, noise = 12), quad(171f + shift, 39f + shift / 2))
      val d = taken.distance(seen)
      assertTrue("shift $shift: distance $d", d < PageSignature.SAME_PAGE)
    }
  }

  @Test
  fun nextPageInTheSamePlaceIsANewPage() {
    val taken = sign(frame(seed = 5), quad(170f, 40f))
    for (next in 6..15) {
      val seen = sign(frame(seed = next, noise = 12), quad(170f, 40f))
      val d = taken.distance(seen)
      assertTrue("page $next: distance $d", d > PageSignature.NEW_PAGE)
    }
  }

  @Test
  fun blankPageHasNoSignature() {
    // A page without content cannot be told apart from the next blank page.
    assertNull(PageSignature.of(frame(seed = 1, text = false, noise = 3), width, height, quad(170f, 40f)))
  }

  @Test
  fun encodedSignatureReadsBackTheSame() {
    val taken = sign(frame(seed = 9), quad(170f, 40f))
    val back = checkNotNull(PageSignature.decode(taken.encode()))
    assertEquals(0f, taken.distance(back), 1e-4f)
    assertNull(PageSignature.decode("not a signature"))
    assertNull(PageSignature.decode(""))
  }

  @Test
  fun outlineReachingOutOfTheFrameIsStillSigned() {
    val partly = DocumentQuad(DocumentPoint(-40f, -20f), DocumentPoint(400f, -20f), DocumentPoint(400f, 600f), DocumentPoint(-40f, 600f))
    // Points outside the frame read the nearest edge pixel; nothing throws.
    PageSignature.of(frame(seed = 3), width, height, partly)
  }
}
