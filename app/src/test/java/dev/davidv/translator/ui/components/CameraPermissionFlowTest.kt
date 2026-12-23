package dev.davidv.translator.ui.components

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CameraPermissionFlowTest {
  private lateinit var app: Application
  private lateinit var activity: ComponentActivity

  @Before
  fun setUp() {
    app = ApplicationProvider.getApplicationContext()
    app.getSharedPreferences(CAMERA_PERMISSION_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
  }

  private fun deny(rationale: Boolean) {
    shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
    shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, rationale)
  }

  @Test
  fun firstUseAsksTheSystem() {
    deny(rationale = false)

    assertEquals(CameraPermissionUi.REQUEST, readCameraPermissionUi(activity))
  }

  @Test
  fun deniedOnceShowsRationale() {
    deny(rationale = true)
    markCameraPermissionAsked(activity)

    assertEquals(CameraPermissionUi.RATIONALE, readCameraPermissionUi(activity))
  }

  @Test
  fun deniedForeverLeavesOnlySettings() {
    deny(rationale = false)
    markCameraPermissionAsked(activity)

    assertEquals(CameraPermissionUi.SETTINGS_ONLY, readCameraPermissionUi(activity))
  }

  @Test
  fun grantedShowsContentWhateverWasAskedBefore() {
    markCameraPermissionAsked(activity)
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

    assertEquals(CameraPermissionUi.GRANTED, readCameraPermissionUi(activity))
  }

  @Test
  fun askedFlagSurvivesANewActivity() {
    deny(rationale = false)
    markCameraPermissionAsked(activity)
    val next = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    assertEquals(CameraPermissionUi.SETTINGS_ONLY, readCameraPermissionUi(next))
  }

  @Test
  fun settingsIntentOpensThisAppsDetails() {
    val intent = appSettingsIntent(activity)

    assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
    assertEquals("package:${activity.packageName}", intent.data.toString())
    assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
  }

  @Test
  fun nonActivityContextNeverClaimsRationale() {
    deny(rationale = true)

    assertFalse(readCameraPermissionUi(app) == CameraPermissionUi.RATIONALE)
  }

  @Test
  fun oneTimeGrantThenRevokedAsksAgain() {
    deny(rationale = false)
    markCameraPermissionAsked(activity)
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
    assertEquals(CameraPermissionUi.GRANTED, readCameraPermissionUi(activity))

    // "Only this time" lapses: the system can ask again and reports no rationale.
    deny(rationale = false)

    assertEquals(CameraPermissionUi.REQUEST, readCameraPermissionUi(activity))
  }

  @Test
  fun dismissedDialogKeepsRequestAvailableAndDoesNotJumpToSettings() {
    deny(rationale = false)

    val toSettings = cameraPermissionResult(activity, granted = false, elapsedMs = 2_000, fromUserTap = true)

    assertFalse(toSettings)
    val ui = readCameraPermissionUi(activity)
    assertEquals(CameraPermissionUi.SETTINGS_ONLY, ui)
    assertTrue(CameraGateAction.ALLOW in cameraGateActions(ui))
  }

  @Test
  fun immediateDenialAfterTapOpensSettings() {
    deny(rationale = false)
    markCameraPermissionAsked(activity)

    assertTrue(cameraPermissionResult(activity, granted = false, elapsedMs = 40, fromUserTap = true))
  }

  @Test
  fun immediateDenialOfTheAutomaticRequestStaysOnScreen() {
    deny(rationale = false)

    assertFalse(cameraPermissionResult(activity, granted = false, elapsedMs = 40, fromUserTap = false))
    assertEquals(CameraPermissionUi.SETTINGS_ONLY, readCameraPermissionUi(activity))
  }

  @Test
  fun denialWhileTheSystemStillAsksNeverOpensSettings() {
    deny(rationale = true)

    assertFalse(cameraPermissionResult(activity, granted = false, elapsedMs = 40, fromUserTap = true))
    assertEquals(CameraPermissionUi.RATIONALE, readCameraPermissionUi(activity))
  }

  @Test
  fun grantResultShowsContent() {
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

    assertFalse(cameraPermissionResult(activity, granted = true, elapsedMs = 40, fromUserTap = true))
    assertEquals(CameraPermissionUi.GRANTED, readCameraPermissionUi(activity))
  }
}
