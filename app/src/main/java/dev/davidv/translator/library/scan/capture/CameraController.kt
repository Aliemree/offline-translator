package dev.davidv.translator.library.scan.capture

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionFilter
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A photo was not taken because the camera was closed while it was being taken; nothing is wrong with the camera. */
class CaptureInterruptedException(
  message: String = "Camera capture interrupted",
) : IOException(message)

/**
 * One photo being written to [target]. Exactly one of saved, failed and abort settles it; when the
 * waiter gave up first (abort or timeout), a photo the camera still writes later is deleted, so no
 * file is left behind that nobody owns.
 */
internal class CaptureSlot(
  private val target: File,
) {
  private val state = AtomicInteger(PENDING)
  private val done = CountDownLatch(1)

  @Volatile private var error: Exception? = null

  @Volatile private var interrupted = false

  /** The camera wrote the photo. */
  fun saved() {
    if (state.compareAndSet(PENDING, SAVED)) done.countDown() else target.delete()
  }

  /** The camera could not take the photo; [interrupted] when that was because the camera was closed. */
  fun failed(
    exception: Exception,
    interrupted: Boolean,
  ) {
    error = exception
    this.interrupted = interrupted
    if (state.compareAndSet(PENDING, FAILED)) done.countDown() else target.delete()
  }

  /** Gives the photo up because the camera is being closed; false when it had already finished. */
  fun abort(): Boolean {
    if (!state.compareAndSet(PENDING, ABORTED)) return false
    done.countDown()
    return true
  }

  /**
   * Waits until the photo is settled. Throws [CaptureInterruptedException] when it was given up or
   * the camera closed during it, and [IOException] when it failed or took longer than [timeoutMs].
   */
  fun await(timeoutMs: Long) {
    if (!done.await(timeoutMs, TimeUnit.MILLISECONDS) && state.compareAndSet(PENDING, ABORTED)) {
      throw IOException("Camera capture timed out")
    }
    when (state.get()) {
      SAVED -> Unit
      ABORTED -> throw CaptureInterruptedException()
      else ->
        if (interrupted) {
          throw CaptureInterruptedException()
        } else {
          throw IOException("Camera capture failed", error)
        }
    }
  }

  private companion object {
    const val PENDING = 0
    const val SAVED = 1
    const val FAILED = 2
    const val ABORTED = 3
  }
}

/**
 * Fails a camera that does not reach the open state: [update] starts one wait of the timeout
 * [schedule] applies while the camera is not open and ends it when it opens, so a camera that stays
 * pending or keeps reporting a recoverable error (another app holds it) ends in [onTimeout].
 * [schedule] returns the action that cancels the wait. Used on one thread only.
 */
internal class OpenWatch(
  private val schedule: (action: () -> Unit) -> (() -> Unit),
  private val onTimeout: () -> Unit,
) {
  private var cancel: (() -> Unit)? = null

  fun update(open: Boolean) {
    if (open) {
      stop()
    } else if (cancel == null) {
      cancel =
        schedule {
          cancel = null
          onTimeout()
        }
    }
  }

  fun stop() {
    cancel?.invoke()
    cancel = null
  }
}

/**
 * The scanner's camera: a preview and a full-quality still capture of at most [MAX_PIXELS] pixels
 * from the back camera. The photo is written by CameraX straight to the file the caller names, so
 * no bitmap of it is ever held in memory.
 *
 * [bind] opens the camera for [LifecycleOwner] and [release] closes it again; the screen releases
 * it whenever it pauses, so the camera is never held by a screen the user does not see. A photo
 * being taken when the camera is released is given up at once ([CaptureInterruptedException]),
 * and so is one asked for after [close]. A camera that is not open [OPEN_TIMEOUT_MS] after [bind],
 * or after it stopped being open, is reported as failed. All methods except [captureTo] are called
 * on the main thread.
 *
 * The live outline analysis ([setAnalyzer]) is bound together with the preview and unbound with it,
 * so frames are only analysed while the scanner is resumed. A camera that cannot run the analysis
 * next to the preview and the still capture is bound without it; the scanner then shows no live
 * outline.
 */
class CameraController(
  private val context: Context,
) {
  private val mainExecutor = ContextCompat.getMainExecutor(context)

  private val mainHandler = Handler(Looper.getMainLooper())

  @Volatile private var inFlight: CaptureSlot? = null

  @Volatile private var closed = false

  /** Changes with every bind and release, so a capture can tell that the camera went away under it. */
  @Volatile private var generation = 0
  private var provider: ProcessCameraProvider? = null
  private var camera: Camera? = null
  private var stateObserver: Observer<CameraState>? = null
  private var openWatch: OpenWatch? = null
  private val analysis: ImageAnalysis = LiveQuadAnalyzer.useCase()
  private var analysisExecutor: ExecutorService? = null
  private var analyzer: ImageAnalysis.Analyzer? = null

  /**
   * True while the live outline analysis is bound next to preview and capture. Set before the
   * camera reports itself open, so the scanner reads it when the camera is ready to tell whether
   * automatic capture can run on this device.
   */
  @Volatile var analysisBound: Boolean = false
    private set

  val preview: Preview =
    Preview
      .Builder()
      .setResolutionSelector(
        ResolutionSelector
          .Builder()
          .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
          .build(),
      ).build()

  private val imageCapture: ImageCapture =
    ImageCapture
      .Builder()
      .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
      .setResolutionSelector(
        ResolutionSelector
          .Builder()
          .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
          .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
          .setResolutionFilter(CAP_FILTER)
          .build(),
      ).build()

  /**
   * Opens the back camera for [owner]. [onReady] tells whether the camera is open and can take a
   * photo now; a photo requested before that would be lost. [onFailure] is called when there is no
   * usable camera, binding fails, the camera reports an error it cannot recover from, or it is not
   * open within [OPEN_TIMEOUT_MS] (still opening, or held by another app). Both are called on the
   * main thread.
   */
  fun bind(
    owner: LifecycleOwner,
    onReady: (Boolean) -> Unit,
    onFailure: () -> Unit,
  ) {
    if (closed) return
    val bindGeneration = ++generation
    openWatch?.stop()
    val watch =
      OpenWatch(
        schedule = { action ->
          val runnable = Runnable { action() }
          mainHandler.postDelayed(runnable, OPEN_TIMEOUT_MS)
          val cancel: () -> Unit = { mainHandler.removeCallbacks(runnable) }
          cancel
        },
        onTimeout = {
          if (bindGeneration == generation) {
            Log.w(TAG, "Camera not open after $OPEN_TIMEOUT_MS ms")
            onReady(false)
            onFailure()
          }
        },
      )
    openWatch = watch
    watch.update(open = false)
    val future = ProcessCameraProvider.getInstance(context)
    future.addListener({
      if (bindGeneration != generation) return@addListener
      try {
        val cameraProvider = future.get()
        provider = cameraProvider
        if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
          watch.stop()
          onFailure()
          return@addListener
        }
        cameraProvider.unbindAll()
        val bound =
          try {
            cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis).also {
              analysisBound = true
            }
          } catch (e: IllegalArgumentException) {
            // The camera cannot stream three outputs at once; photos matter more than the live outline.
            Log.w(TAG, "Live outline not supported next to preview and capture")
            analysisBound = false
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
          }
        camera = bound
        val observer =
          Observer<CameraState> { state ->
            if (state.error?.type == CameraState.ErrorType.CRITICAL) {
              watch.stop()
              onReady(false)
              onFailure()
            } else {
              val open = state.type == CameraState.Type.OPEN
              watch.update(open)
              onReady(open)
            }
          }
        stateObserver = observer
        bound.cameraInfo.cameraState.observe(owner, observer)
      } catch (e: Exception) {
        Log.w(TAG, "Camera bind failed: ${e.javaClass.simpleName}")
        watch.stop()
        onFailure()
      }
    }, mainExecutor)
  }

  /** Closes the camera; a bind still in progress is dropped and a photo being taken is given up. */
  fun release() {
    generation++
    openWatch?.stop()
    openWatch = null
    inFlight?.abort()
    stateObserver?.let { observer -> camera?.cameraInfo?.cameraState?.removeObserver(observer) }
    stateObserver = null
    camera = null
    analysisBound = false
    provider?.unbindAll()
  }

  /**
   * Analyses preview frames with [analyzer] on a thread of its own, or stops the analysis when it
   * is null. Frames only arrive while the camera is bound.
   */
  fun setAnalyzer(analyzer: ImageAnalysis.Analyzer?) {
    if (closed || this.analyzer === analyzer) return
    this.analyzer = analyzer
    if (analyzer == null) {
      analysis.clearAnalyzer()
      return
    }
    val executor = analysisExecutor ?: Executors.newSingleThreadExecutor().also { analysisExecutor = it }
    analysis.setAnalyzer(executor, analyzer)
  }

  /** The display rotation the live frames are turned to, so their outline lines up with the preview. */
  fun setDisplayRotation(rotation: Int) {
    analysis.targetRotation = rotation
  }

  /**
   * The [Surface] rotation the photo is taken in, so its orientation tag makes the page upright as
   * the device is held: from [surfaceRotation] while the orientation sensor works, else from the
   * display.
   */
  fun setTargetRotation(rotation: Int) {
    imageCapture.targetRotation = rotation
  }

  /**
   * Takes a photo into [target] and returns when the file is complete. Blocks, so it runs off the
   * main thread. Throws [CaptureInterruptedException] when the controller is closed, or the camera
   * is released or closed during the capture (also before the capture reached the camera), and
   * [IOException] when the capture fails or takes longer than [timeoutMs].
   */
  fun captureTo(
    target: File,
    timeoutMs: Long = CAPTURE_TIMEOUT_MS,
  ) {
    if (closed) throw CaptureInterruptedException()
    val started = generation
    val slot = CaptureSlot(target)
    inFlight = slot
    try {
      val options = ImageCapture.OutputFileOptions.Builder(target).build()
      // The callbacks only settle the slot, so they run on the camera's own thread: no executor
      // of this controller can be shut down under a capture that is still running.
      imageCapture.takePicture(
        options,
        DIRECT,
        object : ImageCapture.OnImageSavedCallback {
          override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) = slot.saved()

          override fun onError(exception: ImageCaptureException) =
            slot.failed(exception, interrupted = isInterruption(exception.imageCaptureError, generation != started))
        },
      )
      slot.await(timeoutMs)
    } finally {
      if (inFlight === slot) inFlight = null
    }
  }

  /** Releases the camera; the controller is not used afterwards, and a photo asked of it is interrupted. */
  fun close() {
    closed = true
    release()
    analysis.clearAnalyzer()
    analyzer = null
    analysisExecutor?.shutdown()
    analysisExecutor = null
  }

  companion object {
    private const val TAG = "CameraController"
    private const val CAPTURE_TIMEOUT_MS = 15_000L

    /** How long the camera may take to open before the scanner offers the camera app instead. */
    const val OPEN_TIMEOUT_MS = 10_000L
    private val DIRECT = Executor { it.run() }

    /**
     * Whether a capture that failed with [error] (an `ImageCapture.ERROR_*` code) was cut off by
     * the camera going away rather than failing on its own: the camera closed, the use case was no
     * longer bound to a camera, or the controller was released after the capture started.
     */
    internal fun isInterruption(
      error: Int,
      releasedSinceStart: Boolean,
    ): Boolean = releasedSinceStart || error == ImageCapture.ERROR_CAMERA_CLOSED || error == ImageCapture.ERROR_INVALID_CAMERA

    /**
     * The capture rotation for a device held at [degrees] clockwise from its natural orientation
     * (as [OrientationEventListener] reports it); null when the device lies flat and the
     * orientation is unknown, so the last rotation stays.
     */
    fun surfaceRotation(degrees: Int): Int? =
      when {
        degrees == OrientationEventListener.ORIENTATION_UNKNOWN || degrees < 0 -> null
        degrees % 360 in 45 until 135 -> Surface.ROTATION_270
        degrees % 360 in 135 until 225 -> Surface.ROTATION_180
        degrees % 360 in 225 until 315 -> Surface.ROTATION_90
        else -> Surface.ROTATION_0
      }

    /** 12 MP: enough for an A4 page at 300 dpi, small enough for 4 GB devices. */
    const val MAX_PIXELS = 12_000_000L

    /** Sizes up to [MAX_PIXELS], largest first; the smallest size when every size is larger. */
    internal val CAP_FILTER =
      ResolutionFilter { sizes, _ ->
        val allowed = sizes.filter { it.pixels() <= MAX_PIXELS }.sortedByDescending { it.pixels() }
        allowed.ifEmpty { listOfNotNull(sizes.minByOrNull { it.pixels() }) }
      }

    private fun Size.pixels(): Long = width.toLong() * height
  }
}
