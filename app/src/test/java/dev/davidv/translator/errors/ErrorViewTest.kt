package dev.davidv.translator.errors

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.ui.components.CameraPermissionGateContent
import dev.davidv.translator.ui.components.CameraPermissionUi
import dev.davidv.translator.ui.screens.DownloadFailureNote
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [ErrorView] shows one message and a 48 dp button per action that reports that action; the
 * denied camera gate says plainly that the permission was not given.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ErrorViewTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun everyActionIsALabelledButtonThatReportsItself() {
    val pressed = mutableListOf<ErrorAction>()
    rule.setContent { MaterialTheme { ErrorView(UserError.CRASH_LOOP_BOOK, emptyList(), onAction = { pressed += it }) } }
    rule.onAllNodesWithText(context.getString(UserError.CRASH_LOOP_BOOK.message)).assertCountEquals(1)
    for (action in UserError.CRASH_LOOP_BOOK.actions) {
      rule
        .onNodeWithTag("error-action-${action.name}")
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .performClick()
      rule.onNodeWithText(context.getString(action.label)).assertIsDisplayed()
    }
    assertEquals(UserError.CRASH_LOOP_BOOK.actions, pressed)
  }

  @Test
  fun formatArgumentsFillTheMessage() {
    rule.setContent { MaterialTheme { ErrorView(UserError.PACK_MISSING, listOf("51 MB"), onAction = {}) } }
    rule.onNodeWithText(context.getString(UserError.PACK_MISSING.message, "51 MB")).assertIsDisplayed()
  }

  @Test
  fun deniedCameraSaysThePermissionWasNotGiven() {
    val denied = context.getString(UserError.CAMERA_DENIED.message)
    rule.setContent {
      MaterialTheme {
        CameraPermissionGateContent(CameraPermissionUi.SETTINGS_ONLY, "rationale", onAllow = {}, onOpenSettings = {}, onGallery = null) {
          Box(Modifier.testTag("camera"))
        }
      }
    }
    rule.onNodeWithText(denied).assertIsDisplayed()
  }

  @Test
  fun aFailedLanguageDownloadKeepsItsWholeReasonOnTheRow() {
    val reason = downloadFailureText(context, "Afrikaans indirilemedi", java.net.UnknownHostException("host"))
    rule.setContent {
      MaterialTheme { DownloadFailureNote(listOf(null, DownloadStatus.Running(0, 10), DownloadStatus.Failed(reason))) }
    }
    rule.onNodeWithTag("language-download-failed").assertTextEquals(reason)
  }

  @Test
  fun noFailureShowsNoNote() {
    rule.setContent { MaterialTheme { DownloadFailureNote(listOf(null, DownloadStatus.Running(0, 10))) } }
    rule.onAllNodesWithTag("language-download-failed").assertCountEquals(0)
  }

  @Test
  fun aFirstRequestDoesNotSayDenied() {
    val denied = context.getString(UserError.CAMERA_DENIED.message)
    rule.setContent {
      MaterialTheme {
        CameraPermissionGateContent(CameraPermissionUi.REQUEST, "rationale", onAllow = {}, onOpenSettings = {}, onGallery = null) {
          Box(Modifier.testTag("camera"))
        }
      }
    }
    rule.onAllNodesWithText(denied).assertCountEquals(0)
  }
}
