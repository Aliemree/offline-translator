package dev.davidv.translator.ui.screens

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.ui.theme.TranslatorTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Deleting an installed language pack asks first: the dialog names the language and the space
 * the files take, and only the delete button removes them.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DeletePackDialogTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun dialogNamesTheLanguageAndSizeAndDeletesOnlyOnConfirm() {
    var deleted = 0
    var dismissed = 0
    rule.setContent {
      TranslatorTheme {
        DeletePackDialog(
          languageName = "Italian",
          sizeBytes = 77L * 1024 * 1024,
          onConfirm = { deleted++ },
          onDismiss = { dismissed++ },
        )
      }
    }
    rule.onNodeWithText(context.getString(R.string.langmgr_delete_confirm_title, "Italian")).assertIsDisplayed()
    rule.onNodeWithText("77", substring = true).assertIsDisplayed()

    rule.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
    assertEquals(0, deleted)
    assertEquals(1, dismissed)

    rule.onNodeWithText(context.getString(R.string.langmgr_delete_confirm_button)).performClick()
    assertEquals(1, deleted)
  }

  @Test
  fun aFeatureDeleteNamesTheFeature() {
    rule.setContent {
      TranslatorTheme {
        DeletePackDialog(languageName = "German", featureName = "Dictionary", sizeBytes = 29L * 1024 * 1024, onConfirm = {}, onDismiss = {})
      }
    }
    rule.onNodeWithText(context.getString(R.string.langmgr_delete_feature_confirm_title, "German", "Dictionary")).assertIsDisplayed()
  }

  @Test
  fun buttonLabelsCarryTheLanguageName() {
    assertEquals(
      context.getString(R.string.a11y_language_action, "Italian", context.getString(R.string.a11y_delete)),
      languageActionLabel(context, "Italian", R.string.a11y_delete),
    )
  }

  @Test
  fun ottomanFilterIsRecognisedForTheHint() {
    listOf("osman", "Osmanlıca", "OSMANLICA TÜRKÇESİ", "ottoman").forEach { assertEquals(it, true, isOttomanQuery(it)) }
    listOf("os", "arap", "türk").forEach { assertEquals(it, false, isOttomanQuery(it)) }
  }
}
