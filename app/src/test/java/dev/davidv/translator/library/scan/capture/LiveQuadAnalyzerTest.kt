package dev.davidv.translator.library.scan.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.nio.ByteBuffer

class LiveQuadAnalyzerTest {
  @Test
  fun packDropsRowPadding() {
    // 2 × 2 RGBA with 3 padding bytes after each 8-byte row.
    val source = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 9, 10, 11, 12, 13, 14, 15, 16))
    val packed = LiveQuadAnalyzer.pack(source, rowStride = 11, width = 2, height = 2, reuse = null)
    assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16), packed)
  }

  @Test
  fun packReusesBufferOfRightSize() {
    val reuse = ByteArray(8)
    val packed = LiveQuadAnalyzer.pack(ByteBuffer.wrap(ByteArray(8) { it.toByte() }), 8, 2, 1, reuse)
    assertSame(reuse, packed)
    assertEquals(7.toByte(), packed[7])
  }

  @Test
  fun gateAdmitsAtMostFivePerSecond() {
    val gate = LiveQuadAnalyzer.FrameGate(200)
    // Frames every 33 ms (30 fps) for one second.
    val admitted = (0 until 1_000 step 33).count { gate.admit(it.toLong()) }
    assertEquals(5, admitted)
    assertFalse(gate.admit(990))
    assertTrue(gate.admit(1_124))
  }

  @Test
  fun quadMapsThroughRotationAndFit() {
    // A 640 × 480 frame turned by 90°: upright 480 × 640, fitted into a 960 × 640 view at scale 1,
    // centred with 240 px on each side.
    val frameBottomLeft = DocumentPoint(0f, 480f) // the frame's bottom left shows at the upright top left
    val q =
      QuadDetection(DocumentQuad(frameBottomLeft, frameBottomLeft, frameBottomLeft, frameBottomLeft), QuadSource.CLASSIC, QuadQuality.GOOD)
    val view = LiveQuad(q, 640, 480, 90).inView(960f, 640f)
    assertEquals(240f, view.topLeft.x, 0.01f)
    assertEquals(0f, view.topLeft.y, 0.01f)

    val corner = DocumentPoint(640f, 480f)
    val q2 = QuadDetection(DocumentQuad(corner, corner, corner, corner), QuadSource.CLASSIC, QuadQuality.GOOD)
    // Unturned and fitted into 320 × 480: scale 0.5, 120 px above and below.
    val view2 = LiveQuad(q2, 640, 480, 0).inView(320f, 480f)
    assertEquals(320f, view2.topLeft.x, 0.01f)
    assertEquals(360f, view2.topLeft.y, 0.01f)
  }
}
