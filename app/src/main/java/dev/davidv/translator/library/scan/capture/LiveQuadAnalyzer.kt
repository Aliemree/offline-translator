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
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.nio.ByteBuffer

/**
 * One live outline: [detection] in pixels of a [frameWidth] × [frameHeight] camera frame that
 * must be turned clockwise by [rotationDegrees] to be upright as the screen shows it.
 */
data class LiveQuad(
  val detection: QuadDetection,
  val frameWidth: Int,
  val frameHeight: Int,
  val rotationDegrees: Int,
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
 * from [useCase]: 640 × 480 RGBA, keeping only the latest frame, so a slow engine drops frames
 * instead of queueing them. Rows are packed tight before the engine sees them, since the camera's
 * row stride may be wider than the frame. [onQuad] receives every outline on the analysis thread.
 *
 * The scanner sets this analyzer only while its preview is visible, and the camera unbinds the use
 * case whenever the screen pauses.
 */
class LiveQuadAnalyzer(
  private val engine: (ByteArray, Int, Int) -> QuadDetection,
  maxFps: Int = 5,
  private val clock: () -> Long = SystemClock::elapsedRealtime,
  private val onQuad: (LiveQuad) -> Unit = {},
) : ImageAnalysis.Analyzer {
  private val gate = FrameGate(1_000L / maxFps.coerceAtLeast(1))
  private var packed: ByteArray? = null

  override fun analyze(image: ImageProxy) {
    image.use { frame ->
      if (!gate.admit(clock())) return
      val plane = frame.planes.firstOrNull() ?: return
      val width = frame.width
      val height = frame.height
      val rgba = pack(plane.buffer, plane.rowStride, width, height, packed)
      packed = rgba
      val detection =
        try {
          engine(rgba, width, height)
        } catch (e: Exception) {
          Log.w(TAG, "Live outline failed: ${e.javaClass.simpleName}")
          return
        }
      onQuad(LiveQuad(detection, width, height, frame.imageInfo.rotationDegrees))
    }
  }

  /** Lets a frame through when at least [intervalMs] passed since the last one let through. */
  internal class FrameGate(
    private val intervalMs: Long,
  ) {
    private var last = Long.MIN_VALUE

    fun admit(now: Long): Boolean {
      if (last != Long.MIN_VALUE && now - last < intervalMs) return false
      last = now
      return true
    }
  }

  companion object {
    private const val TAG = "LiveQuad"

    /** Size of the analysed frames. */
    val FRAME_SIZE = Size(640, 480)

    /** The analysis use case of the live outline: 640 × 480 RGBA, only the latest frame kept. */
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
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
        .build()

    /**
     * The [width] × [height] RGBA pixels of [source], whose rows start [rowStride] bytes apart,
     * as one tight array; [reuse] is filled when it has the right size.
     */
    internal fun pack(
      source: ByteBuffer,
      rowStride: Int,
      width: Int,
      height: Int,
      reuse: ByteArray?,
    ): ByteArray {
      val rowBytes = width * 4
      val out = reuse?.takeIf { it.size == rowBytes * height } ?: ByteArray(rowBytes * height)
      val buffer = source.duplicate()
      if (rowStride == rowBytes) {
        buffer.position(0)
        buffer.get(out, 0, out.size)
      } else {
        for (row in 0 until height) {
          buffer.position(row * rowStride)
          buffer.get(out, row * rowBytes, rowBytes)
        }
      }
      return out
    }
  }
}
