package dev.davidv.translator.storage

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import org.robolectric.annotation.GraphicsMode

/** The Storage screen never spins forever: sizes that could not be read are said, with a way to try again. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StorageContentTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun aFailedReadShowsTheErrorAndARetryButton() {
    var retries = 0
    rule.setContent {
      TranslatorTheme {
        StorageContent(
          state = StorageUiState(loadFailed = true),
          onBack = {},
          onManagePacks = {},
          onRequestClear = {},
          onConfirmClear = {},
          onDismissClear = {},
          onRetry = { retries++ },
        )
      }
    }

    rule.onNodeWithText(context.getString(R.string.storage_load_failed)).assertIsDisplayed()
    rule.onNodeWithTag(STORAGE_RETRY_TAG).performClick()
    rule.runOnIdle { assertEquals(1, retries) }
  }
}
