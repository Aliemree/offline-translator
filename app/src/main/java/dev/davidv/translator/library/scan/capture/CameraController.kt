package dev.davidv.translator.library.scan.capture

import android.content.Context
import android.util.Log
import android.util.Size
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The scanner's camera: a preview and a full-quality still capture of at most [MAX_PIXELS] pixels
 * from the back camera. The photo is written by CameraX straight to the file the caller names, so
 * no bitmap of it is ever held in memory.
 *
 * [bind] opens the camera for [LifecycleOwner] and [release] closes it again; the screen releases
 * it whenever it pauses, so the camera is never held by a screen the user does not see. All
 * methods except [captureTo] are called on the main thread.
 */
class CameraController(
  private val context: Context,
) {
  private val mainExecutor = ContextCompat.getMainExecutor(context)
  private val captureExecutor = Executors.newSingleThreadExecutor()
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

  /** Closes the camera; a bind still in progress is dropped. */
  fun release() {
    generation++
    stateObserver?.let { observer -> camera?.cameraInfo?.cameraState?.removeObserver(observer) }
    stateObserver = null
    camera = null
    provider?.unbindAll()
  }

  /** Rotation of the display, so the photo's orientation tag matches what the user sees. */
  fun setTargetRotation(rotation: Int) {
    imageCapture.targetRotation = rotation
  }

  /**
   * Takes a photo into [target] and returns when the file is complete. Blocks, so it runs off the
   * main thread. Throws [IOException] when the capture fails or takes longer than [timeoutMs].
   */
  fun captureTo(
    target: File,
    timeoutMs: Long = CAPTURE_TIMEOUT_MS,
  ) {
    val done = CountDownLatch(1)
    var failure: ImageCaptureException? = null
    val options = ImageCapture.OutputFileOptions.Builder(target).build()
    imageCapture.takePicture(
      options,
      captureExecutor,
      object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) = done.countDown()

        override fun onError(exception: ImageCaptureException) {
          failure = exception
          done.countDown()
        }
      },
    )
    if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("Camera capture timed out")
    failure?.let { throw IOException("Camera capture failed (${it.imageCaptureError})", it) }
  }

  /** Releases the capture thread; the controller is not used afterwards. */
  fun close() {
    release()
    captureExecutor.shutdown()
  }

  companion object {
    private const val TAG = "CameraController"
    private const val CAPTURE_TIMEOUT_MS = 15_000L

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
