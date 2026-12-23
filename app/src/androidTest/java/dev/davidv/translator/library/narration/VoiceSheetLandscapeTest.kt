package dev.davidv.translator.library.narration

import android.content.pm.ActivityInfo
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.IntSize
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.ui.PreviewNote
import dev.davidv.translator.library.narration.ui.VoiceDownloadOffer
import dev.davidv.translator.library.narration.ui.VoiceGender
import dev.davidv.translator.library.narration.ui.VoiceOptionUi
import dev.davidv.translator.library.narration.ui.VoicePackDownload
import dev.davidv.translator.library.narration.ui.VoiceSettingsSheet
import dev.davidv.translator.library.narration.ui.VoiceSheetState
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The voice settings sheet in landscape windows: every control can be scrolled into view, and the
 * sheet and its controls stay inside the window and clear of the system bars.
 *
 * The sheet is a window of its own that takes its size and density from the display, not from the
 * composition that opens it, so a density override such as `ForcedSize` cannot model another
 * device here. Each test sets the display itself to the device being modelled and resets it after.
 */
@RunWith(AndroidJUnit4::class)
class VoiceSheetLandscapeTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  @After
  fun resetDisplay() {
    composeRule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    shell("wm size reset")
    shell("wm density reset")
  }

  /** A Galaxy Tab A9 in landscape: 1340 × 800 px at 213 dpi, about 1006 × 601 dp. */
  @Test
  fun tabletLandscapeKeepsEveryControlReachable() {
    useLandscapeDisplay(widthPx = 1340, heightPx = 800, dpi = 213)
    assertReachable()
  }

  /** A phone in landscape: 2400 × 1080 px at 420 dpi, about 914 × 411 dp. */
  @Test
  fun phoneLandscapeKeepsEveryControlReachable() {
    useLandscapeDisplay(widthPx = 2400, heightPx = 1080, dpi = 420)
    assertReachable()
  }

  private fun useLandscapeDisplay(
    widthPx: Int,
    heightPx: Int,
    dpi: Int,
  ) {
    shell("wm size ${widthPx}x$heightPx")
    shell("wm density $dpi")
    composeRule.activityRule.scenario.onActivity {
      it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    val deadline = SystemClock.uptimeMillis() + DISPLAY_TIMEOUT_MS
    while (!displayIs(widthPx, dpi) && SystemClock.uptimeMillis() < deadline) {
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      SystemClock.sleep(POLL_MS)
    }
    assertTrue("display is not ${widthPx}x$heightPx at $dpi dpi in landscape: ${windowSize()}", displayIs(widthPx, dpi))
  }

  private fun displayIs(
    widthPx: Int,
    dpi: Int,
  ): Boolean {
    var matches = false
    composeRule.activityRule.scenario.onActivity {
      val decor = it.window.decorView
      matches = it.resources.displayMetrics.densityDpi == dpi && decor.width == widthPx && decor.width > decor.height
    }
    return matches
  }

  private fun assertReachable() {
    composeRule.setContent {
      VoiceSettingsSheet(
        state = longState(),
        onSelect = {},
        onSpeed = {},
        onBookOnly = {},
        onReadMode = {},
        onPreview = {},
        onDownloadSourceVoice = {},
        onDismiss = {},
      )
    }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("voice-sheet").assertIsDisplayed()
    composeRule.onNodeWithTag("voice-book-only").performScrollTo().assertIsDisplayed()
    composeRule.waitForIdle()
    val root = rootSize("voice-sheet")
    val bars = systemBars()
    val sheet = boundsOf("voice-sheet")
    val last = boundsOf("voice-book-only")
    println("VoiceSheetLandscapeTest root=$root bars=$bars sheet=$sheet last=$last")
    assertTrue("sheet $sheet runs under the status bar ($bars)", sheet.top >= bars.top - 1f)
    assertTrue("sheet $sheet leaves window $root", sheet.bottom <= root.height + 1f)
    assertTrue("last control $last is under the navigation bar ($bars, window $root)", last.bottom <= root.height - bars.bottom + 1f)
    assertTrue("last control $last is not fully visible", last.height >= ROW_DP * composeRule.density.density - 1f)

    composeRule.onNodeWithTag("voice-choose-language").performScrollTo().assertIsDisplayed()
    val first = boundsOf("voice-choose-language")
    assertTrue("first control $first is under the status bar ($bars)", first.top >= bars.top)
  }

  private fun boundsOf(tag: String): Rect =
    composeRule
      .onNodeWithTag(tag)
      .fetchSemanticsNode()
      .layoutInfo.coordinates
      .boundsInRoot()

  private fun rootSize(tag: String): IntSize =
    composeRule
      .onNodeWithTag(tag)
      .fetchSemanticsNode()
      .layoutInfo.coordinates
      .findRootCoordinates()
      .size

  // Reads the output to the end, so the command has finished when this returns.
  private fun shell(command: String) {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
  }

  private fun windowSize(): IntSize {
    var size = IntSize.Zero
    composeRule.activityRule.scenario.onActivity {
      val decor = it.window.decorView
      size = IntSize(decor.width, decor.height)
    }
    return size
  }

  private fun systemBars(): android.graphics.Rect {
    var bars = android.graphics.Rect()
    composeRule.activityRule.scenario.onActivity {
      val insets = ViewCompat.getRootWindowInsets(it.window.decorView)?.getInsets(WindowInsetsCompat.Type.systemBars())
      if (insets != null) bars = android.graphics.Rect(insets.left, insets.top, insets.right, insets.bottom)
    }
    return bars
  }

  private fun longState(): VoiceSheetState {
    val voices =
      (1..VOICE_COUNT).map { n ->
        VoiceOptionUi(
          "pack$n",
          "voice$n",
          "Voice $n",
          gender = if (n % 2 == 0) VoiceGender.MALE else VoiceGender.FEMALE,
          licenseRes = R.string.voice_license_dfki,
        )
      }
    val offer = VoiceDownloadOffer("en", "English", "en-pack", sizeBytes = 17_000_000, licenseRes = null)
    return VoiceSheetState(
      bookId = "b1",
      voices = voices,
      selected = voices.first(),
      speed = 1.0f,
      bookOnly = false,
      readMode = ReadMode.TRANSLATION,
      originalAvailable = false,
      sourceLanguage = "en",
      previewing = false,
      translationAvailable = false,
      languageUnknown = true,
      spokenVoiceDownload = offer.copy(download = VoicePackDownload.Running(40)),
      originalVoiceDownload = offer.copy(download = VoicePackDownload.Failed),
      previewNote = PreviewNote.FAILED,
    )
  }

  private companion object {
    const val VOICE_COUNT = 4
    const val ROW_DP = 56f
    const val DISPLAY_TIMEOUT_MS = 10_000L
    const val POLL_MS = 100L
  }
}
