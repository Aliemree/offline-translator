package dev.davidv.translator.ui.screens

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.Surface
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
 * The camera holds the screen in the display's natural orientation while it is shown: portrait on
 * a phone, landscape on a tablet. The camera picture is drawn for that orientation, and a tablet
 * held as usual is not turned into a letterboxed portrait window, so leaving the camera recreates
 * nothing. A recreation keeps the lock; leaving the camera gives the orientation back.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CameraOrientationLockTest {
  @Test
  fun naturalOrientationFollowsRotationAndCurrentOrientation() {
    val portrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    val landscape = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    // A tablet held as usual.
    assertEquals(landscape, naturalOrientationLock(Surface.ROTATION_0, Configuration.ORIENTATION_LANDSCAPE))
    // A tablet held upright.
    assertEquals(landscape, naturalOrientationLock(Surface.ROTATION_90, Configuration.ORIENTATION_PORTRAIT))
    assertEquals(landscape, naturalOrientationLock(Surface.ROTATION_270, Configuration.ORIENTATION_PORTRAIT))
    // A phone held upright, upside down and sideways.
    assertEquals(portrait, naturalOrientationLock(Surface.ROTATION_0, Configuration.ORIENTATION_PORTRAIT))
    assertEquals(portrait, naturalOrientationLock(Surface.ROTATION_180, Configuration.ORIENTATION_PORTRAIT))
    assertEquals(portrait, naturalOrientationLock(Surface.ROTATION_90, Configuration.ORIENTATION_LANDSCAPE))
  }

  @Test
  fun phoneLocksPortraitAndRecreationKeepsTheLock() {
    val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    val first = controller.get()
    first.setContent { LockNaturalOrientationWhileShown() }
    assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, first.requestedOrientation)

    controller.recreate()

    assertEquals("recreation keeps the lock", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, first.requestedOrientation)
  }

  @Test
  @Config(qualifiers = "w1340dp-h800dp-land")
  fun tabletLocksLandscape() {
    // A tablet's natural orientation is landscape: rotation 0 with a landscape configuration.
    org.robolectric.shadows.ShadowDisplay.getDefaultDisplay().let { org.robolectric.Shadows.shadowOf(it).setRotation(Surface.ROTATION_0) }
    val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    activity.setContent { LockNaturalOrientationWhileShown() }
    assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, activity.requestedOrientation)
  }

  @Test
  fun leavingCameraReleasesLock() {
    val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    var shown by mutableStateOf(true)
    activity.setContent { if (shown) LockNaturalOrientationWhileShown() }
    assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)

    shown = false
    org.robolectric.shadows.ShadowLooper.idleMainLooper()

    assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
  }
}
