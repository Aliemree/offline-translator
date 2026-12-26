package dev.davidv.translator

import android.os.Build
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Start-up runs no disk or network access on the main thread beyond the reads
 * [MainThreadPolicy.allowStartupReads] lists. The debug build's [MainThreadPolicy] records every
 * violation raised by app code; the process start (every violation with the application's onCreate
 * on its stack) and the activity's start up to the idle home screen, covers drawn, must record
 * none.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
class StartupMainThreadTest {
  @get:Rule val composeRule = createEmptyComposeRule()

  @Test
  fun noDiskOrNetworkOnMainAtColdStart() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    (instrumentation.targetContext.applicationContext as TranslatorApplication).ensureServicesInitialized()
    // Violations are reported once the main thread is idle again.
    instrumentation.waitForIdleSync()
    val startViolations = MainThreadPolicy.appViolations().filter { APPLICATION_START in it }
    assertEquals("violations while the application started", emptyList<String>(), startViolations)

    val before = MainThreadPolicy.appViolations().size
    ActivityScenario.launch(MainActivity::class.java).use {
      composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag("home").fetchSemanticsNodes().isNotEmpty() }
      composeRule.waitForIdle()
      // Covers and the continue card load after the first frame; their work is part of the start.
      Thread.sleep(SETTLE_MS)
      composeRule.waitForIdle()
      assertEquals("violations while the home screen opened", emptyList<String>(), MainThreadPolicy.appViolations().drop(before))
    }
  }

  private companion object {
    const val APPLICATION_START = "TranslatorApplication.onCreate"
    const val TIMEOUT_MS = 15_000L
    const val SETTLE_MS = 2_000L
  }
}
