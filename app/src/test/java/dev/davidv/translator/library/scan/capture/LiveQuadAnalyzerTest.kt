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

  @Test
  fun pageOutlineCarriesTheContentOfThePage() {
    // A 64 × 64 frame, all of it the page, printed with dark and light blocks of 4 × 4 px.
    val size = 64
    val blocks = kotlin.random.Random(3).let { r -> BooleanArray(16 * 16) { r.nextBoolean() } }
    val bright = ByteArray(size * size) { i -> if (blocks[(i / size / 4) * 16 + i % size / 4]) 30 else 200.toByte() }
    val whole = DocumentQuad(DocumentPoint(0f, 0f), DocumentPoint(64f, 0f), DocumentPoint(64f, 64f), DocumentPoint(0f, 64f))
    var detection = QuadDetection(whole, QuadSource.CLASSIC, QuadQuality.GOOD)
    val quads = ArrayList<LiveQuad>()
    var now = 0L
    val analyzer = LiveQuadAnalyzer(engine = { _, _, _ -> detection }, clock = { now }, onQuad = { quads += it })

    analyzer.analyze(frame(size, bright))
    detection = QuadDetection(whole, QuadSource.FALLBACK, QuadQuality.BAD)
    now += 200
    analyzer.analyze(frame(size, bright))

    val page = checkNotNull(quads[0].signature) { "a page outline carries its content" }
    assertEquals(0f, page.distance(checkNotNull(PageSignature.of(rgbaOf(bright), size, size, whole))), 1e-4f)
    assertEquals("no page in view, no content", null, quads[1].signature)
  }

  private fun rgbaOf(grey: ByteArray) = ByteArray(grey.size * 4) { i -> if (i % 4 == 3) -1 else grey[i / 4] }

  /** A [size] × [size] YUV frame as the camera delivers it; only the brightness plane is filled. */
  private fun frame(
    size: Int = 2,
    brightness: ByteArray = byteArrayOf(1, 2, 3, 4),
  ): ImageProxy {
    val plane =
      proxy<ImageProxy.PlaneProxy> { name ->
        when (name) {
          "getBuffer" -> ByteBuffer.wrap(brightness)
          "getRowStride" -> size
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
        "getWidth", "getHeight" -> size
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
  fun engineCallsStayAnIntervalApartWhenTheConversionIsSlow() {
    // Each frame reads the clock twice: on arrival and when its engine call starts. The first
    // conversion takes 150 ms; a frame arriving 200 ms after the first one is then too early.
    val readings = ArrayDeque(listOf(0L, 150L, 200L, 350L, 360L))
    val starts = ArrayList<Long>()
    var lastReading = 0L
    val corner = DocumentPoint(0f, 0f)
    val none = QuadDetection(DocumentQuad(corner, corner, corner, corner), QuadSource.FALLBACK, QuadQuality.BAD)
    val analyzer =
      LiveQuadAnalyzer(
        engine = { _, _, _ ->
          starts += lastReading
          none
        },
        clock = { readings.removeFirst().also { lastReading = it } },
      )
    repeat(3) { analyzer.analyze(frame()) }

    assertEquals(listOf(150L, 360L), starts)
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
