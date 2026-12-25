package dev.davidv.translator.library.scan.capture

import android.graphics.ImageFormat
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

/** Runs under Robolectric because the analyzer logs engine failures. */
@RunWith(AndroidJUnit4::class)
class LiveQuadAnalyzerTest {
  @Test
  fun greyRgbaDropsRowPaddingAndRepeatsBrightness() {
    // 2 × 2 brightness plane with 3 padding bytes after each 2-byte row.
    val source = ByteBuffer.wrap(byteArrayOf(10, 20, 0, 0, 0, 30, 40))
    val grey = LiveQuadAnalyzer.greyRgba(source, rowStride = 5, width = 2, height = 2, reuse = null)
    assertArrayEquals(byteArrayOf(10, 10, 10, -1, 20, 20, 20, -1, 30, 30, 30, -1, 40, 40, 40, -1), grey)
  }

  @Test
  fun greyRgbaReusesBufferOfRightSize() {
    val reuse = ByteArray(8)
    val grey = LiveQuadAnalyzer.greyRgba(ByteBuffer.wrap(byteArrayOf(5, 6)), 2, 2, 1, reuse)
    assertSame(reuse, grey)
    assertEquals(6.toByte(), grey[4])
  }

  @Test
  fun troubleToldAfterThreeFailuresInARowAndWhenItWorksAgain() {
    var now = 0L
    var failing = true
    val told = ArrayList<Boolean>()
    val quads = ArrayList<LiveQuad>()
    val corner = DocumentPoint(1f, 1f)
    val good = QuadDetection(DocumentQuad(corner, corner, corner, corner), QuadSource.CLASSIC, QuadQuality.GOOD)
    val analyzer =
      LiveQuadAnalyzer(
        engine = { _, _, _ -> if (failing) throw IllegalStateException("native") else good },
        clock = { now },
        onQuad = { quads += it },
        onTrouble = { told += it },
      )
    repeat(4) {
      analyzer.analyze(frame())
      now += 200
    }
    assertEquals(listOf(true), told)
    failing = false
    analyzer.analyze(frame())
    now += 200
    analyzer.analyze(frame())
    assertEquals(listOf(true, false), told)
    assertEquals(2, quads.size)
  }

  /** A 2 × 2 YUV frame as the camera delivers it; only the brightness plane is filled. */
  private fun frame(): ImageProxy {
    val plane =
      proxy<ImageProxy.PlaneProxy> { name ->
        when (name) {
          "getBuffer" -> ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4))
          "getRowStride" -> 2
          "getPixelStride" -> 1
          else -> null
        }
      }
    val info =
      proxy<ImageInfo> { name ->
        when (name) {
          "getRotationDegrees" -> 0
          "getTimestamp" -> 0L
          else -> null
        }
      }
    return proxy { name ->
      when (name) {
        "getPlanes" -> arrayOf(plane)
        "getWidth", "getHeight" -> 2
        "getImageInfo" -> info
        "getFormat" -> ImageFormat.YUV_420_888
        else -> null
      }
    }
  }

  private inline fun <reified T> proxy(crossinline answer: (String) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T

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
