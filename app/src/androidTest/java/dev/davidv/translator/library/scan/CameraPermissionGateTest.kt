package dev.davidv.translator.library.scan

import android.Manifest
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.CameraPermissionGate
import dev.davidv.translator.ui.components.CameraPermissionGateContent
import dev.davidv.translator.ui.components.CameraPermissionUi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rendering of the camera gate on a device. Denied states are rendered from the stateless body,
 * because revoking a runtime permission kills the app process; the denial flow itself is covered
 * by the Robolectric `CameraPermissionFlowTest`.
 */
@RunWith(AndroidJUnit4::class)
class CameraPermissionGateTest {
  @get:Rule
  val compose = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val rationale = context.getString(R.string.scan_camera_permission_rationale)
  private val allow = context.getString(R.string.camera_permission_allow)
  private val settings = context.getString(R.string.camera_open_settings)
  private val gallery = context.getString(R.string.scan_pick_from_gallery)

  @Test
  fun deniedShowsRationaleAndSettings() {
    var ui by mutableStateOf(CameraPermissionUi.RATIONALE)
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        MaterialTheme {
          CameraPermissionGateContent(ui, rationale, onAllow = {}, onOpenSettings = {}, onGallery = null) {
            Box(Modifier.testTag("camera"))
          }
        }
      }
    }

    compose.onNodeWithText(rationale).performScrollTo().assertIsDisplayed()
    compose.onNodeWithText(allow).performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
    compose.onNodeWithText(settings).performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
    compose.onNodeWithTag("camera").assertDoesNotExist()

    ui = CameraPermissionUi.SETTINGS_ONLY
    compose.waitForIdle()

    compose.onNodeWithText(rationale).performScrollTo().assertIsDisplayed()
    compose.onNodeWithText(allow).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    compose.onNodeWithText(settings).performScrollTo().assertIsDisplayed()

    ui = CameraPermissionUi.REQUEST
    compose.waitForIdle()

    compose.onNodeWithText(allow).performScrollTo().assertIsDisplayed()
    compose.onNodeWithText(settings).assertDoesNotExist()
    compose.onNodeWithTag("camera").assertDoesNotExist()
  }

  @Test
  fun galleryStaysAvailableWhenDenied() {
    var ui by mutableStateOf(CameraPermissionUi.REQUEST)
    var picks = 0
    compose.setContent {
      MaterialTheme {
        CameraPermissionGateContent(ui, rationale, onAllow = {}, onOpenSettings = {}, onGallery = { picks++ }) {
          Box(Modifier.testTag("camera"))
        }
      }
    }

    for ((index, state) in listOf(CameraPermissionUi.REQUEST, CameraPermissionUi.RATIONALE, CameraPermissionUi.SETTINGS_ONLY).withIndex()) {
      ui = state
      compose.waitForIdle()
      compose
        .onNodeWithText(gallery)
        .performScrollTo()
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .performClick()
      compose.waitForIdle()
      assertEquals("gallery clicks in $state", index + 1, picks)
    }
  }

  @Test
  fun grantedShowsContent() {
    // Granting does not restart the process, unlike revoking.
    InstrumentationRegistry
      .getInstrumentation()
      .uiAutomation
      .grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)

    compose.setContent {
      MaterialTheme {
        CameraPermissionGate(rationale = rationale, onGallery = {}) {
          Text("camera content", Modifier.testTag("camera"))
        }
      }
    }

    compose.onNodeWithTag("camera").assertIsDisplayed()
    compose.onNodeWithText(rationale).assertDoesNotExist()
    compose.onNodeWithText(settings).assertDoesNotExist()
  }
}
