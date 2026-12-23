package dev.davidv.translator.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationExitChoice
import dev.davidv.translator.library.narration.NarrationPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Settings row that chooses what leaving a book being narrated does. */
@RunWith(AndroidJUnit4::class)
class NarrationExitSettingTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Before
  fun setUp() {
    NarrationPreferences(context).exitChoice = NarrationExitChoice.ASK
  }

  @After
  fun tearDown() {
    NarrationPreferences(context).exitChoice = NarrationExitChoice.ASK
  }

  @Test
  fun chosenAnswerIsStoredAndShownAgain() {
    rule.setContent { ExitSetting() }
    rule.onNodeWithTag("settings-narration-exit").assertTextEquals(context.getString(R.string.settings_narration_exit_ask))

    rule.onNodeWithTag("settings-narration-exit").performClick()
    rule.onNodeWithTag("settings-narration-exit-STOP").performClick()

    assertEquals(NarrationExitChoice.STOP, NarrationPreferences(context).exitChoice)
    rule.onNodeWithTag("settings-narration-exit").assertTextEquals(context.getString(R.string.settings_narration_exit_stop))

    // A new screen reads the stored answer.
    rule.activityRule.scenario.recreate()
    rule.activityRule.scenario.onActivity { it.setContent { ExitSetting() } }
    rule.onNodeWithTag("settings-narration-exit").assertTextEquals(context.getString(R.string.settings_narration_exit_stop))

    rule.onNodeWithTag("settings-narration-exit").performClick()
    rule.onNodeWithTag("settings-narration-exit-CONTINUE").performClick()
    assertEquals(NarrationExitChoice.CONTINUE, NarrationPreferences(context).exitChoice)
  }

  @androidx.compose.runtime.Composable
  private fun ExitSetting() {
    MaterialTheme { Column { NarrationExitSetting() } }
  }
}
