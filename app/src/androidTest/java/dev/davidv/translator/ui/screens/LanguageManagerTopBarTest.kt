package dev.davidv.translator.ui.screens

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The language manager names itself and can be left with a back arrow of full touch size. */
@RunWith(AndroidJUnit4::class)
class LanguageManagerTopBarTest {
  @get:Rule val composeRule = createComposeRule()
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun titleAndBackArrowAreShownAndBackLeaves() {
    var backs = 0
    composeRule.setContent { LanguageManagerTopBar(onBack = { backs++ }) }

    composeRule.onNodeWithText(context.getString(R.string.settings_language_packs)).assertIsDisplayed()
    composeRule
      .onNodeWithContentDescription(context.getString(R.string.a11y_back))
      .assertWidthIsAtLeast(48.dp)
      .assertHeightIsAtLeast(48.dp)
    composeRule.onNodeWithTag("language-manager-back").performClick()
    composeRule.runOnIdle { assertEquals(1, backs) }
  }
}
