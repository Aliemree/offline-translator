package dev.davidv.translator

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.davidv.translator.storage.CAMERA_CAPTURE_PREFIX
import dev.davidv.translator.storage.deleteTranslatorScratch
import dev.davidv.translator.storage.scratchDir
import dev.davidv.translator.storage.scratchUri
import dev.davidv.translator.ui.components.AppCropActivity
import dev.davidv.translator.ui.components.CameraPermissionGateContent
import dev.davidv.translator.ui.components.CameraPermissionUi
import dev.davidv.translator.ui.components.DocAlignActivity
import dev.davidv.translator.ui.screens.CAMERA_CAPTURE_TAG
import dev.davidv.translator.ui.screens.CameraBottomControls
import dev.davidv.translator.ui.screens.newCameraCaptureFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The live camera's permission, capture and scratch-file flow on a device. Denied states are
 * rendered from the gate's stateless body with the live camera's own texts, because revoking a
 * runtime permission kills the app process; the denial decisions themselves are covered by the
 * Robolectric `CameraPermissionFlowTest`. Capture tests grant the permission, which never kills.
 */
@RunWith(AndroidJUnit4::class)
class CameraFlowInstrumentedTest {
  // Empty rule: gate states are set on a plain activity and app screens run in MainActivity; the
  // camera preview never idles for UiAutomator's tree dump, so the Compose tree is queried instead.
  @get:Rule
  val compose = createEmptyComposeRule()

  private val scenarios = mutableListOf<ActivityScenario<*>>()

  @After
  fun closeScenarios() {
    scenarios.forEach { it.close() }
  }

  private fun setContent(content: @Composable () -> Unit) {
    val scenario = ActivityScenario.launch(ComponentActivity::class.java).also { scenarios += it }
    scenario.onActivity { it.setContent(content = content) }
    compose.waitForIdle()
  }

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context = instrumentation.targetContext
  private val device = UiDevice.getInstance(instrumentation)
  private val rationale = context.getString(R.string.camera_permission_rationale)
  private val allow = context.getString(R.string.camera_permission_allow)
  private val settings = context.getString(R.string.camera_open_settings)
  private val gallery = context.getString(R.string.scan_pick_from_gallery)
  private val freeze = context.getString(R.string.camera_freeze_translate)

  private fun showGate(
    ui: CameraPermissionUi,
    onAllow: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onGallery: (() -> Unit)? = {},
  ) {
    setContent {
      MaterialTheme {
        CameraPermissionGateContent(ui, rationale, onAllow = onAllow, onOpenSettings = onOpenSettings, onGallery = onGallery) {
          Box(Modifier.testTag("camera"))
        }
      }
    }
  }

  @Test
  fun deniedPermissionShowsRationaleAndSettings() {
    var settingsOpened = false
    showGate(CameraPermissionUi.RATIONALE, onOpenSettings = { settingsOpened = true })

    compose.onNodeWithText(rationale).performScrollTo().assertIsDisplayed()
    compose.onNodeWithText(allow).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    compose.onNodeWithText(settings).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
    compose.onNodeWithTag("camera").assertDoesNotExist()
    assertTrue(settingsOpened)
  }

  @Test
  fun permanentDenialShowsOnlySettings() {
    // Android reports a permanent denial and a dismissed dialog the same way; "Allow" then asks
    // again and goes on to Settings only when the system answers without a dialog.
    var settingsOpened = false
    showGate(CameraPermissionUi.SETTINGS_ONLY, onOpenSettings = { settingsOpened = true })

    compose.onNodeWithText(rationale).performScrollTo().assertIsDisplayed()
    compose.onNodeWithText(settings).performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
    compose.onNodeWithTag("camera").assertDoesNotExist()
    assertTrue(settingsOpened)
  }

  @Test
  fun galleryAvailableWhenDenied() {
    var state by mutableStateOf(CameraPermissionUi.REQUEST)
    var picks = 0
    setContent {
      MaterialTheme {
        CameraPermissionGateContent(state, rationale, onAllow = {}, onOpenSettings = {}, onGallery = { picks++ }) {
          Box(Modifier.testTag("camera"))
        }
      }
    }
    for ((index, denied) in listOf(
      CameraPermissionUi.REQUEST,
      CameraPermissionUi.RATIONALE,
      CameraPermissionUi.SETTINGS_ONLY,
    ).withIndex()) {
      state = denied
      compose.waitForIdle()
      compose.onNodeWithText(gallery).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
      assertEquals("gallery offered in $denied", index + 1, picks)
    }
  }

  @Test
  fun noPermissionRequestedAtAppStart() {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ActivityScenario.launch<MainActivity>(launch).use {
      device.waitForIdle()
      val dialog = device.wait(Until.findObject(By.pkg(PERMISSION_CONTROLLER)), 3_000)
      assertEquals("no system permission dialog at start", null, dialog)
    }
  }

  @Test
  fun captureButtonLabelledFreezeAndTranslate() {
    // The controls are checked on their own: the live preview keeps the camera screen from ever
    // idling, so neither Compose tests nor UiAutomator can read it while it runs.
    var captures = 0
    setContent {
      MaterialTheme {
        CameraBottomControls(
          torchOn = false,
          hasFlashUnit = false,
          onTorchToggle = {},
          liveOverlayOn = false,
          liveOverlayAvailable = true,
          onLiveOverlayToggle = {},
          isCapturing = false,
          onCapture = { captures++ },
        )
      }
    }

    // The label is part of the button: one clickable node of at least 48 dp carries it.
    compose
      .onNodeWithTag(CAMERA_CAPTURE_TAG)
      .assertIsDisplayed()
      .assertHasClickAction()
      .assertHeightIsAtLeast(48.dp)
      .assert(hasText(freeze))
      .performClick()
    assertEquals(1, captures)
    // Without a flash unit no light button is offered.
    compose.onNodeWithContentDescription(context.getString(R.string.a11y_torch_off)).assertDoesNotExist()
  }

  @Test
  fun captureFileDeletedAfterLeavingResult() {
    // The translator screen needs one installed pair. Copying the test models again would make
    // the app optimize them first, so a device that already has a pair keeps it.
    val dataDir = FilePathManager(context, SettingsManager(context).settings).getDataDir()
    if (dataDir.listFiles().orEmpty().none { it.name.startsWith("model.") }) TestUtils.setupLanguagesForApp()
    deleteTranslatorScratch(context)
    // A photo as "Freeze and translate" leaves it: an app scratch file shared through the provider.
    val capture = newCameraCaptureFile(context)
    instrumentation.context.assets.open("example.png").use { input -> capture.outputStream().use { input.copyTo(it) } }
    val uri: Uri = scratchUri(context, capture)
    assertTrue(capture.name.startsWith(CAMERA_CAPTURE_PREFIX))

    // The capture reaches the translator the way a shared image does: through the crop.
    val send =
      Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ActivityScenario.launch<MainActivity>(send).use {
      // The crop screen opens on the photo; leaving it either way ends the photo's use.
      awaitResumed(AppCropActivity::class.java, DocAlignActivity::class.java)
      device.pressBack()
      device.waitForIdle()
      val deadline = System.currentTimeMillis() + 10_000
      while (capture.exists() && System.currentTimeMillis() < deadline) Thread.sleep(200)
      assertFalse("camera photo deleted after its crop and result", capture.exists())
      assertTrue(scratchDir(context).listFiles().orEmpty().none { it.name.startsWith(CAMERA_CAPTURE_PREFIX) })
    }
  }

  // Generous: freshly copied test models are optimized before the translator opens, which takes
  // minutes on a loaded emulator.
  private fun awaitResumed(vararg activities: Class<*>) {
    val deadline = System.currentTimeMillis() + 300_000
    while (System.currentTimeMillis() < deadline) {
      var resumed = false
      instrumentation.runOnMainSync {
        resumed =
          ActivityLifecycleMonitorRegistry
            .getInstance()
            .getActivitiesInStage(Stage.RESUMED)
            .any { resumedActivity -> activities.any { it.isInstance(resumedActivity) } }
      }
      if (resumed) return
      Thread.sleep(200)
    }
    throw AssertionError("none of ${activities.map { it.simpleName }} opened")
  }

  private companion object {
    const val PERMISSION_CONTROLLER = "com.google.android.permissioncontroller"
  }
}
