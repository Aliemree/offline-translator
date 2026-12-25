package dev.davidv.translator.licenses

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.ui.theme.TranslatorTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.FileNotFoundException

/**
 * A missing license index never leaves the reader with an empty, silent screen: the screen
 * shows its error line and no list.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LicensesScreenLoadTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun missingIndexShowsErrorLine() {
    val empty = AssetManager::class.java.getDeclaredConstructor().newInstance()
    // Precondition: the asset manager really lacks the index, so the screen takes its error path.
    assertEquals(
      FileNotFoundException::class.java,
      runCatching { empty.open("licenses/index.json") }.exceptionOrNull()?.javaClass,
    )
    val withoutIndex =
      object : ContextWrapper(context) {
        override fun getAssets(): AssetManager = empty
      }
    rule.setContent {
      CompositionLocalProvider(LocalContext provides withoutIndex) {
        TranslatorTheme { LicensesScreen(onBack = {}) }
      }
    }
    rule.onNodeWithTag(LICENSES_ERROR_TAG).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.licenses_load_failed)).assertIsDisplayed()
    assertEquals(0, rule.onAllNodesWithTag(LICENSES_LIST_TAG).fetchSemanticsNodes().size)
  }
}
