package dev.davidv.translator.library.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The password dialog: hidden by default with a named show/hide toggle, a wrong-password message, 48 dp targets and cancel. */
@RunWith(AndroidJUnit4::class)
class PasswordDialogTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val submitted = mutableListOf<String>()
  private var cancelled = 0

  private fun show(
    wrong: Boolean = false,
    checking: Boolean = false,
  ) {
    composeRule.setContent {
      PasswordDialog(wrongPassword = wrong, checking = checking, onSubmit = { submitted += it }, onCancel = { cancelled++ })
    }
  }

  @Test
  fun thePasswordIsHiddenUntilShownAndTheToggleIsNamed() {
    show()
    composeRule.onNodeWithTag("password-field").performTextInput("gizli")
    composeRule.onNodeWithText("•••••", substring = true, useUnmergedTree = true).assertIsDisplayed()

    composeRule.onNodeWithContentDescription(context.getString(R.string.password_show)).performClick()

    composeRule.onNodeWithText("gizli", useUnmergedTree = true).assertIsDisplayed()
    composeRule.onNodeWithContentDescription(context.getString(R.string.password_hide)).assertIsDisplayed()
  }

  @Test
  fun openSendsTheTypedPasswordAndIsOffWhileEmpty() {
    show()
    composeRule.onNodeWithTag("password-open").assertIsNotEnabled()

    composeRule.onNodeWithTag("password-field").performTextInput("okuma123")
    composeRule.onNodeWithTag("password-open").assertIsEnabled().performClick()

    assertEquals(listOf("okuma123"), submitted)
  }

  @Test
  fun aWrongPasswordIsSaidUntilThePasswordIsEdited() {
    var wrong by mutableStateOf(false)
    composeRule.setContent {
      PasswordDialog(wrongPassword = wrong, checking = false, onSubmit = {
        submitted += it
        wrong = true
      }, onCancel = {})
    }
    composeRule.onNodeWithTag("password-field").performTextInput("yanlış")
    composeRule.onNodeWithTag("password-open").performClick()

    composeRule.onNodeWithText(context.getString(R.string.password_wrong)).assertIsDisplayed()
    composeRule
      .onNodeWithTag("password-field")
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))

    composeRule.onNodeWithTag("password-field").performTextInput("x")
    composeRule.onNodeWithTag("password-wrong").assertDoesNotExist()
  }

  @Test
  fun cancelEndsTheDialog() {
    show()
    composeRule.onNodeWithTag("password-cancel").performClick()
    assertEquals(1, cancelled)
  }

  @Test
  fun whileCheckingTheButtonsWaitAndProgressIsNamed() {
    show(checking = true)
    composeRule.onNodeWithTag("password-open").assertIsNotEnabled()
    composeRule.onNodeWithTag("password-cancel").assertIsNotEnabled()
    composeRule.onNodeWithContentDescription(context.getString(R.string.password_checking)).assertIsDisplayed()
  }

  @Test
  fun everyTargetIsAtLeast48Dp() {
    show()
    composeRule.onNodeWithTag("password-open").assertHeightIsAtLeast(48.dp)
    composeRule.onNodeWithTag("password-cancel").assertHeightIsAtLeast(48.dp)
    composeRule.onNodeWithTag("password-visibility").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    assertTrue(submitted.isEmpty())
  }
}
