package dev.davidv.translator.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.CameraPermissionGateContent
import dev.davidv.translator.ui.components.CameraPermissionUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.IOException

/**
 * The live camera never strands or silently fails its user: a denied permission still offers a
 * labelled way back, a photo that cannot be saved says so, and the bottom row keeps every button
 * usable on a narrow phone at the largest font size.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveCameraControlsTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val back = context.getString(R.string.a11y_back)
  private val captureFailed = context.getString(R.string.camera_capture_failed)
  private val takeFailed = context.getString(R.string.camera_take_failed)

  @Test
  fun deniedGateOffersALabelledBackButton() {
    var state by mutableStateOf(CameraPermissionUi.REQUEST)
    var backs = 0
    rule.setContent {
      MaterialTheme {
        CameraPermissionGateContent(state, "rationale", onAllow = {}, onOpenSettings = {}, onGallery = {}, onBack = { backs++ }) {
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
      rule.waitForIdle()
      rule.onNodeWithText(back).assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
      assertEquals("back offered in $denied", index + 1, backs)
    }
  }

  @Test
  fun backStaysTappableWhenTheExplanationFillsAShortWindowAtDoubleFont() {
    var backs = 0
    val longRationale = List(12) { "The camera reads printed text so it can be translated offline." }.joinToString(" ")
    rule.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        MaterialTheme {
          Box(Modifier.width(360.dp).height(600.dp)) {
            CameraPermissionGateContent(
              CameraPermissionUi.SETTINGS_ONLY,
              longRationale,
              onAllow = {},
              onOpenSettings = {},
              onGallery = {},
              onBack = { backs++ },
            ) {
              Box(Modifier.testTag("camera"))
            }
          }
        }
      }
    }

    rule.onNodeWithText(back).assertIsDisplayed().performTouchInput { click(center) }
    assertEquals(1, backs)
  }

  @Test
  fun grantedGateShowsOnlyTheCamera() {
    rule.setContent {
      MaterialTheme {
        CameraPermissionGateContent(
          CameraPermissionUi.GRANTED,
          "rationale",
          onAllow = {},
          onOpenSettings = {},
          onGallery = {},
          onBack = {},
        ) {
          Box(Modifier.testTag("camera"))
        }
      }
    }

    rule.onNodeWithTag("camera").assertExists()
    rule.onNodeWithText(back).assertDoesNotExist()
  }

  @Test
  fun fullStorageSaysThePhotoWasNotSaved() {
    var failed = 0
    var captured: File? = null

    runCameraCapture(
      context = context,
      newFile = { throw IOException("No space left on device") },
      takePicture = { _, _, _ -> error("no picture without a file") },
      onCaptured = { captured = it },
      onFailed = { failed++ },
    )

    assertEquals(1, failed)
    assertNull(captured)
    assertEquals(captureFailed, ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun cameraSaveErrorDeletesThePartialPhotoAndAsksToTryAgain() {
    val partial = File(context.cacheDir, "camera_capture_partial.jpg").apply { writeText("partial") }
    var failed = 0

    runCameraCapture(
      context = context,
      newFile = { partial },
      takePicture = { _, _, onFailed -> onFailed(IllegalStateException("camera closed")) },
      onCaptured = { error("not captured") },
      onFailed = { failed++ },
    )

    assertEquals(1, failed)
    assertFalse(partial.exists())
    assertEquals(takeFailed, ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun nonStorageErrorMakingTheFileAsksToTryAgainAndReenablesTheButton() {
    var failed = 0

    runCameraCapture(
      context = context,
      newFile = { throw SecurityException("scratch directory not writable") },
      takePicture = { _, _, _ -> error("no picture without a file") },
      onCaptured = { error("not captured") },
      onFailed = { failed++ },
    )

    assertEquals(1, failed)
    assertEquals(takeFailed, ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun savedPhotoGoesOnWithoutAMessage() {
    val photo = File(context.cacheDir, "camera_capture_ok.jpg").apply { writeText("jpeg") }
    var captured: File? = null

    runCameraCapture(
      context = context,
      newFile = { photo },
      takePicture = { _, onSaved, _ -> onSaved() },
      onCaptured = { captured = it },
      onFailed = { error("not failed") },
    )

    assertEquals(photo, captured)
    assertTrue(photo.exists())
    assertNull(ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun narrowPhoneAtDoubleFontKeepsEveryButtonUsable() {
    rule.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        MaterialTheme {
          Box(Modifier.width(360.dp)) {
            CameraBottomControls(
              torchOn = false,
              hasFlashUnit = true,
              onTorchToggle = {},
              liveOverlayOn = false,
              liveOverlayAvailable = true,
              onLiveOverlayToggle = {},
              isCapturing = false,
              onCapture = {},
              modifier = Modifier.width(360.dp),
            )
          }
        }
      }
    }

    val overlay = rule.onNodeWithContentDescription(context.getString(R.string.a11y_live_overlay_off))
    overlay.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    rule.onNodeWithContentDescription(context.getString(R.string.a11y_torch_off)).assertWidthIsAtLeast(48.dp)
    rule.onNodeWithTag(CAMERA_CAPTURE_TAG).assertIsDisplayed().assertHasClickAction()
    val right = overlay.getBoundsInRoot().right
    assertTrue("live-overlay button inside the 360 dp row, right edge at $right", right <= 360.dp)
  }
}
