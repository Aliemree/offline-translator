package dev.davidv.translator.library.scan.capture

import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.nio.ByteBuffer

/**
 * One live outline: [detection] in pixels of a [frameWidth] × [frameHeight] camera frame that
 * must be turned clockwise by [rotationDegrees] to be upright as the screen shows it. [signature]
 * is the content of the page inside a page outline, or null when there is no page or it is too even.
 */
data class LiveQuad(
  val detection: QuadDetection,
  val frameWidth: Int,
  val frameHeight: Int,
  val rotationDegrees: Int,
  val signature: PageSignature? = null,
) {
  /**
   * The outline in the coordinates of a view of [viewWidth] × [viewHeight] that shows the upright
   * frame fitted whole and centred (the preview's FIT_CENTER).
   */
  fun inView(
    viewWidth: Float,
    viewHeight: Float,
  ): DocumentQuad {
    val turned = rotationDegrees % 180 != 0
    val uprightW = if (turned) frameHeight else frameWidth
    val uprightH = if (turned) frameWidth else frameHeight
    val scale = minOf(viewWidth / uprightW, viewHeight / uprightH)
    val dx = (viewWidth - uprightW * scale) / 2f
    val dy = (viewHeight - uprightH * scale) / 2f

    fun map(p: DocumentPoint): DocumentPoint {
      val (x, y) =
        when ((rotationDegrees % 360 + 360) % 360) {
          90 -> frameHeight - p.y to p.x
          180 -> frameWidth - p.x to frameHeight - p.y
          270 -> p.y to frameWidth - p.x
          else -> p.x to p.y
        }
      return DocumentPoint(dx + x * scale, dy + y * scale)
    }
    val q = detection.quad
    return DocumentQuad(map(q.topLeft), map(q.topRight), map(q.bottomRight), map(q.bottomLeft))
  }
}

/**
 * Finds the page outline in camera frames for the live preview: at most [maxFps] frames a second
 * are passed to [engine] (RGBA bytes, width, height), the others are closed at once. Frames come
 * from [useCase]: 640 × 480 YUV, keeping only the latest frame, so a slow engine drops frames
 * instead of queueing them. The camera delivers YUV without converting it; only an admitted
 * frame's brightness plane is turned into grey RGBA, which is all the classic detector reads.
 * [onQuad] receives every outline, with the content signature of a page outline, on the analysis thread.
 *
 * [onTrouble] is told on the analysis thread when [engine] has failed [FAILURES_TO_REPORT] frames
 * in a row (true) and when it works again after that (false).
 *
 * The scanner sets this analyzer only while its preview is visible, and the camera unbinds the use
 * case whenever the screen pauses.
 */
class LiveQuadAnalyzer(
  private val engine: (ByteArray, Int, Int) -> QuadDetection,
  maxFps: Int = 5,
  private val clock: () -> Long = SystemClock::elapsedRealtime,
  private val onQuad: (LiveQuad) -> Unit = {},
  private val onTrouble: (Boolean) -> Unit = {},
) : ImageAnalysis.Analyzer {
  private val gate = FrameGate(1_000L / maxFps.coerceAtLeast(1))
  private var packed: ByteArray? = null
  private var failures = 0

  override fun analyze(image: ImageProxy) {
    image.use { frame ->
      if (!gate.isOpen(clock())) return
      val plane = frame.planes.firstOrNull() ?: return
      val width = frame.width
      val height = frame.height
      val rgba = greyRgba(plane.buffer, plane.rowStride, width, height, packed)
      packed = rgba
      // The interval counts from the start of each engine call, so a slow conversion cannot bring
      // two calls closer together than the cap allows.
      gate.markStarted(clock())
      val detection =
        try {
          engine(rgba, width, height)
        } catch (e: Exception) {
          Log.w(TAG, "Live outline failed: ${e.javaClass.simpleName}")
          if (++failures == FAILURES_TO_REPORT) onTrouble(true)
          return
        }
      if (failures >= FAILURES_TO_REPORT) onTrouble(false)
      failures = 0
      val page = detection.source != QuadSource.FALLBACK && detection.quality != QuadQuality.BAD
      val signature = if (page) PageSignature.of(rgba, width, height, detection.quad) else null
      onQuad(LiveQuad(detection, width, height, frame.imageInfo.rotationDegrees, signature))
    }
  }

  /** Lets a frame through when at least [intervalMs] passed since the last one started. */
  internal class FrameGate(
    private val intervalMs: Long,
  ) {
    private var last = Long.MIN_VALUE

    /** True when a frame seen at [now] may be analysed. */
    fun isOpen(now: Long): Boolean = last == Long.MIN_VALUE || now - last >= intervalMs

    /** Records that an analysis started at [now]; the next one may start [intervalMs] later. */
    fun markStarted(now: Long) {
      last = now
    }

    /** [isOpen] and, when it is, [markStarted] at the same time. */
    fun admit(now: Long): Boolean {
      if (!isOpen(now)) return false
      markStarted(now)
      return true
    }
  }

  companion object {
    private const val TAG = "LiveQuad"

    /** Engine failures in a row after which the live outline counts as not working. */
    const val FAILURES_TO_REPORT = 3

    /** Size of the analysed frames. */
    val FRAME_SIZE = Size(640, 480)

    /** The analysis use case of the live outline: 640 × 480 YUV, only the latest frame kept. */
    fun useCase(): ImageAnalysis =
      ImageAnalysis
        .Builder()
        .setResolutionSelector(
          ResolutionSelector
            .Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(FRAME_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build(),
        ).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
        .build()

    /**
     * The [width] × [height] brightness plane [source], whose rows start [rowStride] bytes apart
     * and whose pixels are one byte each (YUV_420_888's Y plane), as tight grey RGBA; [reuse] is
     * filled when it has the right size. The detector's grey value of such a pixel is its brightness.
     */
    internal fun greyRgba(
      source: ByteBuffer,
      rowStride: Int,
      width: Int,
      height: Int,
      reuse: ByteArray?,
    ): ByteArray {
      val out = reuse?.takeIf { it.size == width * height * 4 } ?: ByteArray(width * height * 4)
      // Absolute reads leave the plane's position alone and need no row buffer.
      var o = 0
      for (y in 0 until height) {
        val start = y * rowStride
        for (x in 0 until width) {
          val v = source.get(start + x)
          out[o] = v
          out[o + 1] = v
          out[o + 2] = v
          out[o + 3] = -1
          o += 4
        }
      }
      return out
    }
  }
}
