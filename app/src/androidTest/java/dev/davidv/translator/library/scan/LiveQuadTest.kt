package dev.davidv.translator.library.scan

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.scan.capture.CameraGate
import dev.davidv.translator.library.scan.capture.ScanCaptureScreen
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The scanner's live page outline on a device camera (the emulator's emulated or virtual-scene
 * camera). The outline comes from [FakeScanEngine.detectLiveQuad], so what is tested is when frames
 * are analysed and when the outline is drawn, not what the classic detector finds. Skipped on a
 * device without a back camera or whose camera does not deliver frames within [FIRST_FRAME_MS].
 */
@RunWith(AndroidJUnit4::class)
class LiveQuadTest {
  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val engine = FakeScanEngine()
  private lateinit var draftsBefore: Set<String>

  private val grantedGate: CameraGate = { modifier, _, content -> Box(modifier) { content() } }

  @Before
  fun setUp() {
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
    app.scanEngineOverride = engine
    runBlocking { app.scanRepository.awaitStartupRepair() }
    draftsBefore = drafts().toSet()
  }

  @After
  fun tearDown() {
    app.scanEngineOverride = null
    runBlocking {
      (drafts() - draftsBefore).forEach { app.scanRepository.finishSession(it, bookId = "unused", keepOriginals = false) }
    }
  }

  private fun drafts(): List<String> = runBlocking { app.scanRepository.observeDrafts().first().map { it.id } }

  /**
   * Waits for [condition] through the compose rule, so compositions run meanwhile (the analyzer is
   * set by a recomposition once the camera is open); false when it is not met in [timeoutMs].
   */
  private fun waitUntil(
    timeoutMs: Long,
    condition: () -> Boolean,
  ): Boolean =
    try {
      compose.waitUntil(timeoutMs, condition)
      true
    } catch (e: ComposeTimeoutException) {
      false
    }

  private fun overlayShown(): Boolean = compose.onAllNodesWithTag("scan-live-quad").fetchSemanticsNodes().isNotEmpty()

  /** Shows the scanner (while [visible]) and waits for live frames; skips when the camera gives none. */
  private fun startScanner(visible: () -> Boolean = { true }) {
    assumeTrue("no back camera", context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
    compose.setContent {
      if (visible()) {
        ScanCaptureScreen(
          sessionId = null,
          onOpenEditor = null,
          onBack = {},
          initialKind = ScanKind.DOCUMENT,
          viewModel = viewModel(factory = ScanCaptureViewModel.factory()),
          cameraGate = grantedGate,
        )
      }
    }
    assumeTrue("camera delivered no frames", waitUntil(FIRST_FRAME_MS) { engine.liveCalls.isNotEmpty() })
  }

  @Test
  fun overlayShownOnlyWhileScannerVisible() {
    var visible by mutableStateOf(true)
    startScanner { visible }
    compose.waitUntil(5_000) { overlayShown() }

    compose.runOnIdle { visible = false }
    compose.waitForIdle()
    assertTrue("the outline goes with the scanner", !overlayShown())
    val calls = engine.liveCalls.size
    Thread.sleep(1_500)
    assertTrue("no frame is analysed once the scanner is gone", engine.liveCalls.size <= calls + 1)
  }

  @Test
  fun analysisUnboundOnPause() {
    startScanner()
    compose.waitUntil(5_000) { overlayShown() }

    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    // A frame already being analysed when the screen paused may still finish.
    Thread.sleep(500)
    val paused = engine.liveCalls.size
    Thread.sleep(2_000)
    assertEquals("no frames are analysed while the scanner is paused", paused, engine.liveCalls.size)

    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    assertTrue("analysis starts again on resume", waitUntil(FIRST_FRAME_MS) { engine.liveCalls.size > paused })
  }

  @Test
  fun fpsCappedAtFive() {
    startScanner()
    // Let the camera reach its frame rate, then count the analyses in every one-second window.
    Thread.sleep(3_000)
    val times = engine.liveCalls
    assumeTrue("too few frames to measure", times.size >= 5)
    val busiest = times.maxOf { start -> times.count { it >= start && it < start + 1_000 } }
    assertTrue("at most 5 analyses in one second, saw $busiest", busiest <= 5)
  }

  @Test
  fun autoCaptureTakesOnePageAndNotAgainAfterTheScreenIsRebuilt() {
    assumeTrue("no back camera", context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
    var shown by mutableStateOf(true)
    var model: ScanCaptureViewModel? = null
    compose.setContent {
      val vm: ScanCaptureViewModel = viewModel(factory = ScanCaptureViewModel.factory())
      model = vm
      if (shown) {
        ScanCaptureScreen(
          sessionId = null,
          onOpenEditor = null,
          onBack = {},
          initialKind = ScanKind.DOCUMENT,
          viewModel = vm,
          cameraGate = grantedGate,
        )
      }
    }
    val vm = compose.runOnIdle { checkNotNull(model) }
    val before = vm.state.value
    compose.runOnIdle {
      vm.setOutlineCheck(false)
      vm.setAutoCapture(true)
    }
    try {
      assumeTrue("camera delivered no frames", waitUntil(FIRST_FRAME_MS) { engine.liveCalls.isNotEmpty() })
      // The fake engine finds the same still page in every frame: it is taken once, about 1 s later.
      val takenOnce = waitUntil(8_000) { vm.state.value.pageCount == 1 && !vm.state.value.busy }
      assertTrue("the still page is taken by itself; shown: ${texts()}, frames ${engine.liveCalls.size}", takenOnce)
      Thread.sleep(4_000)
      assertEquals("the same page is not taken twice", 1, vm.state.value.pageCount)
      // Delays inside the composition run on the rule's test clock: the notice of the stored photo
      // ends once that clock passes its time.
      compose.mainClock.advanceTimeBy(3_000)
      // The page taken stays in view past the wait for the next page: the user is told that it
      // looks unchanged (read aloud), and the shutter still takes a photo.
      val unchanged = context.getString(R.string.scan_auto_capture_unchanged)
      assertTrue("the hint says the page looks unchanged; shown: ${texts()}", waitUntil(3_000) { statusShows(unchanged) })
      val status = compose.onAllNodesWithTag("scan-status").fetchSemanticsNodes().single()
      assertEquals("the hint is read aloud", LiveRegionMode.Polite, status.config.getOrNull(SemanticsProperties.LiveRegion))
      val shutter = compose.onAllNodesWithTag("scan-shutter").fetchSemanticsNodes()
      assertTrue("the shutter works", shutter.isNotEmpty() && shutter.all { it.config.getOrNull(SemanticsProperties.Disabled) == null })

      // A rotation rebuilds the screen but keeps the scan: the page in view stays taken.
      compose.runOnIdle { shown = false }
      compose.waitForIdle()
      val calls = engine.liveCalls.size
      compose.runOnIdle { shown = true }
      assertTrue("frames come again", waitUntil(FIRST_FRAME_MS) { engine.liveCalls.size > calls + 5 })
      Thread.sleep(3_000)
      assertEquals("the page is not taken again after the screen is rebuilt", 1, vm.state.value.pageCount)
    } finally {
      compose.runOnIdle {
        vm.setAutoCapture(before.autoCapture)
        vm.setOutlineCheck(before.outlineCheck)
      }
    }
  }

  private fun texts(): List<String> =
    compose
      .onAllNodes(hasText("", substring = true))
      .fetchSemanticsNodes()
      .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

  private fun statusShows(text: String): Boolean = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

  private companion object {
    const val FIRST_FRAME_MS = 15_000L
  }
}
