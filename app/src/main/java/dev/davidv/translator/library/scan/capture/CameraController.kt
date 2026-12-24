package dev.davidv.translator.library.scan.capture

import android.content.Context
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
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
 * The scanner's camera: a preview and a full-quality still capture of at most [MAX_PIXELS] pixels
 * from the back camera. The photo is written by CameraX straight to the file the caller names, so
 * no bitmap of it is ever held in memory.
 *
 * [bind] opens the camera for [LifecycleOwner] and [release] closes it again; the screen releases
 * it whenever it pauses, so the camera is never held by a screen the user does not see. A photo
 * being taken when the camera is released is given up at once ([CaptureInterruptedException]).
 * All methods except [captureTo] are called on the main thread.
 */
class CameraController(
  private val context: Context,
) {
  private val mainExecutor = ContextCompat.getMainExecutor(context)

  @Volatile private var inFlight: CaptureSlot? = null
  private var provider: ProcessCameraProvider? = null
  private var camera: Camera? = null
  private var stateObserver: Observer<CameraState>? = null
  private var generation = 0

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
   * usable camera, binding fails, or the camera reports an error it cannot recover from. Both are
   * called on the main thread.
   */
  fun bind(
    owner: LifecycleOwner,
    onReady: (Boolean) -> Unit,
    onFailure: () -> Unit,
  ) {
    val bindGeneration = ++generation
    val future = ProcessCameraProvider.getInstance(context)
    future.addListener({
      if (bindGeneration != generation) return@addListener
      try {
        val cameraProvider = future.get()
        provider = cameraProvider
        if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
          onFailure()
          return@addListener
        }
        cameraProvider.unbindAll()
        val bound = cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
        camera = bound
        val observer =
          Observer<CameraState> { state ->
            if (state.error?.type == CameraState.ErrorType.CRITICAL) {
              onReady(false)
              onFailure()
            } else {
              onReady(state.type == CameraState.Type.OPEN)
            }
          }
        stateObserver = observer
        bound.cameraInfo.cameraState.observe(owner, observer)
      } catch (e: Exception) {
        Log.w(TAG, "Camera bind failed: ${e.javaClass.simpleName}")
        onFailure()
      }
    }, mainExecutor)
  }

  /** Closes the camera; a bind still in progress is dropped and a photo being taken is given up. */
  fun release() {
    generation++
    inFlight?.abort()
    stateObserver?.let { observer -> camera?.cameraInfo?.cameraState?.removeObserver(observer) }
    stateObserver = null
    camera = null
    provider?.unbindAll()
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
   * main thread. Throws [CaptureInterruptedException] when the camera is released or closed during
   * the capture, and [IOException] when the capture fails or takes longer than [timeoutMs].
   */
  fun captureTo(
    target: File,
    timeoutMs: Long = CAPTURE_TIMEOUT_MS,
  ) {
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
            slot.failed(exception, interrupted = exception.imageCaptureError == ImageCapture.ERROR_CAMERA_CLOSED)
        },
      )
      slot.await(timeoutMs)
    } finally {
      if (inFlight === slot) inFlight = null
    }
  }

  /** Releases the camera; the controller is not used afterwards. */
  fun close() = release()

  companion object {
    private const val TAG = "CameraController"
    private const val CAPTURE_TIMEOUT_MS = 15_000L
    private val DIRECT = Executor { it.run() }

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
