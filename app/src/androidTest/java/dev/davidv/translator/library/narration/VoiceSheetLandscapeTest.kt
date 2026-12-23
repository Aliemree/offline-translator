package dev.davidv.translator.library.narration

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.inspector.WindowInspector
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
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The voice settings sheet in a landscape window: every control can be scrolled into view, and
 * the sheet and its controls stay inside the window and clear of the system bars.
 *
 * The sheet is a window of its own that takes its size and density from the display, not from the
 * composition that opens it, so neither a density override such as `ForcedSize` nor a smaller host
 * can model another device. The activity is turned to landscape on the display at hand, and the
 * checks are made against that display's own window and insets. A phone-sized or tablet-sized
 * landscape window runs its named case; a display that gives neither skips it.
 */
@RunWith(AndroidJUnit4::class)
class VoiceSheetLandscapeTest {
  @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

  @After
  fun restoreOrientation() {
    composeRule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
  }

  @Test
  fun landscapeWindowKeepsEveryControlReachable() {
    turnToLandscape()
    assertReachable()
  }

  /** A tablet in landscape, such as a Galaxy Tab A9: 1340 × 800 px at 213 dpi, about 601 dp tall. */
  @Test
  fun tabletLandscapeKeepsEveryControlReachable() {
    val heightDp = turnToLandscape()
    assumeTrue("landscape window is $heightDp dp tall, not tablet-sized", heightDp in TABLET_HEIGHT_DP)
    assertReachable()
  }

  /** A phone in landscape: about 411 dp tall, as on a 1080 × 1920 px display at 420 dpi. */
  @Test
  fun phoneLandscapeKeepsEveryControlReachable() {
    val heightDp = turnToLandscape()
    assumeTrue("landscape window is $heightDp dp tall, not phone-sized", heightDp <= PHONE_MAX_HEIGHT_DP)
    assertReachable()
  }

  /**
   * Requests landscape and waits until the activity has been recreated for it and stays the same
   * instance, so the content set next is not lost to a later configuration change. Returns the
   * window height in dp.
   */
  private fun turnToLandscape(): Float {
    composeRule.activityRule.scenario.onActivity {
      it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    val deadline = SystemClock.uptimeMillis() + ORIENTATION_TIMEOUT_MS
    var stable = 0
    var last: ComponentActivity? = null
    while (stable < STABLE_POLLS && SystemClock.uptimeMillis() < deadline) {
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      SystemClock.sleep(POLL_MS)
      val current = landscapeActivity()
      stable = if (current != null && current === last) stable + 1 else 0
      last = current
    }
    assertTrue("window did not settle in landscape: ${windowSize()}", stable >= STABLE_POLLS)
    var heightDp = 0f
    composeRule.activityRule.scenario.onActivity { heightDp = it.window.decorView.height / it.resources.displayMetrics.density }
    return heightDp
  }

  private fun landscapeActivity(): ComponentActivity? {
    var activity: ComponentActivity? = null
    composeRule.activityRule.scenario.onActivity {
      val decor = it.window.decorView
      val landscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
      if (landscape && decor.width > decor.height && decor.isAttachedToWindow) activity = it
    }
    return activity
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
    println("VoiceSheetLandscapeTest root=$root bars=$bars sheet=$sheet last=$last windows=${windowInsetsReport()}")
    assertTrue("sheet window $root is not landscape", root.width > root.height)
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

  // Every window of the app with its screen position and status bar inset, for a failure report.
  private fun windowInsetsReport(): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "n/a"
    var report = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      report =
        WindowInspector.getGlobalWindowViews().joinToString { view ->
          val location = IntArray(2).also(view::getLocationOnScreen)
          val top = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.statusBars())?.top
          "${view.javaClass.simpleName}@${location[0]},${location[1]} ${view.width}x${view.height} statusTop=$top"
        }
    }
    return report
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
    const val ORIENTATION_TIMEOUT_MS = 15_000L
    const val STABLE_POLLS = 3
    val TABLET_HEIGHT_DP = 560f..720f
    const val PHONE_MAX_HEIGHT_DP = 480f
    const val POLL_MS = 100L
  }
}
