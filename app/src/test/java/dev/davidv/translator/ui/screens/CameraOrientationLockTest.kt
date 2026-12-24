package dev.davidv.translator.ui.screens

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * The camera holds the screen in portrait while it is shown. A recreation caused by that very
 * lock (a landscape-only display letterboxes the app) must keep the lock, or the app would unlock,
 * recreate, lock and recreate again without end; leaving the camera gives the orientation back.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CameraOrientationLockTest {
  @Test
  fun recreationKeepsPortraitLock() {
    val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    val first = controller.get()
    first.setContent { LockPortraitWhileShown() }
    assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, first.requestedOrientation)

    controller.recreate()

    assertEquals("recreation keeps the lock", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, first.requestedOrientation)
  }

  @Test
  fun leavingCameraReleasesLock() {
    val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    var shown by mutableStateOf(true)
    activity.setContent { if (shown) LockPortraitWhileShown() }
    assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)

    shown = false
    org.robolectric.shadows.ShadowLooper.idleMainLooper()

    assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
  }
}
