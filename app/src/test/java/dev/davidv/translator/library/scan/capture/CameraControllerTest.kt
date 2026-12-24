package dev.davidv.translator.library.scan.capture

import androidx.camera.core.ImageCapture
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CameraControllerTest {
  @get:Rule
  val tmp = TemporaryFolder()

  @Test
  fun aCameraClosedOrUnboundDuringTheCaptureIsAnInterruption() {
    assertTrue(CameraController.isInterruption(ImageCapture.ERROR_CAMERA_CLOSED, releasedSinceStart = false))
    assertTrue(CameraController.isInterruption(ImageCapture.ERROR_INVALID_CAMERA, releasedSinceStart = false))
    assertTrue(CameraController.isInterruption(ImageCapture.ERROR_CAPTURE_FAILED, releasedSinceStart = true))
    assertFalse(CameraController.isInterruption(ImageCapture.ERROR_CAPTURE_FAILED, releasedSinceStart = false))
    assertFalse(CameraController.isInterruption(ImageCapture.ERROR_FILE_IO, releasedSinceStart = false))
  }

  @Test
  fun aCaptureOnAClosedControllerIsInterruptedWithoutTouchingTheCamera() {
    val controller = CameraController(ApplicationProvider.getApplicationContext())
    controller.close()
    val target = tmp.newFile("cap.part")

    try {
      controller.captureTo(target, timeoutMs = 50)
      fail("a closed controller cannot take a photo")
    } catch (_: CaptureInterruptedException) {
    }
  }

  @Test
  fun openWatchFailsOnlyACameraThatStaysUnopened() {
    val scheduled = mutableListOf<() -> Unit>()
    var cancelled = 0
    var timeouts = 0
    val watch =
      OpenWatch(
        schedule = { action ->
          scheduled += action
          { cancelled++ }
        },
        onTimeout = { timeouts++ },
      )

    watch.update(open = false)
    watch.update(open = false)
    assertEquals("one timer while the camera is opening", 1, scheduled.size)
    watch.update(open = true)
    assertEquals(1, cancelled)

    // The camera is taken by another app and does not come back.
    watch.update(open = false)
    assertEquals(2, scheduled.size)
    scheduled.last().invoke()
    assertEquals(1, timeouts)

    watch.update(open = false)
    assertEquals("a new wait starts after a timeout", 3, scheduled.size)
    watch.stop()
    assertEquals(2, cancelled)
  }
}
