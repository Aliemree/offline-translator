package dev.davidv.translator.library.scan.capture

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import kotlin.concurrent.thread

class CaptureSlotTest {
  @get:Rule
  val tmp = TemporaryFolder()

  @Test
  fun savedPhotoIsKept() {
    val target = tmp.newFile("cap.part")
    val slot = CaptureSlot(target)

    thread { slot.saved() }
    slot.await(5_000)

    assertTrue(target.exists())
  }

  @Test
  fun abortWakesTheWaiterAndTheLateFileIsDeleted() {
    val target = tmp.newFile("cap.part")
    val slot = CaptureSlot(target)
    val waiter =
      thread {
        try {
          slot.await(60_000)
          fail("an aborted capture must not return normally")
        } catch (_: CaptureInterruptedException) {
        }
      }

    assertTrue(slot.abort())
    waiter.join(5_000)
    assertFalse("the waiter returns at once", waiter.isAlive)

    // The camera finishes writing after the capture was given up.
    target.writeBytes(byteArrayOf(1, 2, 3))
    slot.saved()
    assertFalse("a photo that nobody waits for is deleted", target.exists())
  }

  @Test
  fun timeoutAbandonsTheTarget() {
    val target = tmp.newFile("cap.part")
    val slot = CaptureSlot(target)

    try {
      slot.await(50)
      fail("expected a timeout")
    } catch (e: CaptureInterruptedException) {
      fail("a timeout is a camera failure, not an interruption")
    } catch (_: IOException) {
    }

    slot.failed(RuntimeException("late"), interrupted = false)
    assertFalse(target.exists())
  }

  @Test
  fun cameraClosedDuringCaptureIsAnInterruption() {
    val slot = CaptureSlot(tmp.newFile("cap.part"))
    slot.failed(RuntimeException("closed"), interrupted = true)
    try {
      slot.await(1_000)
      fail("expected an interruption")
    } catch (_: CaptureInterruptedException) {
    }
  }

  @Test
  fun otherCaptureErrorsAreCameraFailures() {
    val slot = CaptureSlot(tmp.newFile("cap.part"))
    slot.failed(RuntimeException("sensor"), interrupted = false)
    try {
      slot.await(1_000)
      fail("expected a failure")
    } catch (e: CaptureInterruptedException) {
      fail("not an interruption")
    } catch (_: IOException) {
    }
  }

  @Test
  fun abortAfterCompletionChangesNothing() {
    val target = tmp.newFile("cap.part")
    val slot = CaptureSlot(target)
    slot.saved()

    assertFalse(slot.abort())
    slot.await(1_000)
    assertTrue(target.exists())
  }

  @Test
  fun deviceOrientationMapsToCaptureRotation() {
    assertNull("flat or unknown keeps the last rotation", CameraController.surfaceRotation(-1))
    assertEquals(Surface.ROTATION_0, CameraController.surfaceRotation(0))
    assertEquals(Surface.ROTATION_0, CameraController.surfaceRotation(30))
    assertEquals(Surface.ROTATION_0, CameraController.surfaceRotation(330))
    assertEquals(Surface.ROTATION_270, CameraController.surfaceRotation(90))
    assertEquals(Surface.ROTATION_180, CameraController.surfaceRotation(180))
    assertEquals(Surface.ROTATION_90, CameraController.surfaceRotation(270))
  }
}
