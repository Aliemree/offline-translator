package dev.davidv.translator.library

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule

/**
 * Sets the test's host activity up the way the app's activities are: edge to edge and resized by
 * the keyboard ([dev.davidv.translator.MainActivity]).
 *
 * Screens that follow the keyboard through `WindowInsets.ime` need it. A plain [ComponentActivity]
 * lets its decor view fit the system windows; Android 15 forces edge to edge on the app's target
 * SDK, but up to Android 14 the decor view takes the insets, and the keyboard insets Compose sees
 * no longer follow the keyboard (they can stay "visible" with no keyboard on screen).
 */
fun AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>.hostLikeTheApp() {
  activityRule.scenario.onActivity { activity ->
    activity.enableEdgeToEdge()
    @Suppress("DEPRECATION")
    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
  }
}
