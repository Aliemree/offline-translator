package dev.davidv.translator.ui.screens

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.ui.theme.TranslatorTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The how-to screen opens with the OkumaHane reading section, and that section stays
 * self-contained: it names the reading tasks and points to no web address, so it works offline.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class HowToUseScreenTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  private val readingTips =
    listOf(
      R.string.howto_book_add_title to R.string.howto_book_add_body,
      R.string.howto_book_read_title to R.string.howto_book_read_body,
      R.string.howto_book_translation_title to R.string.howto_book_translation_body,
      R.string.howto_book_listen_title to R.string.howto_book_listen_body,
      R.string.howto_book_scan_title to R.string.howto_book_scan_body,
    )

  @Test
  fun readingSectionShowsEveryTip() {
    rule.setContent { TranslatorTheme { HowToUseScreen(onBack = {}) } }
    val section = context.getString(R.string.howto_section_reading)
    rule.onNodeWithTag("export-section:$section").assertIsDisplayed()
    readingTips.forEach { (title, body) ->
      rule.onNodeWithText(context.getString(title)).performScrollTo().assertIsDisplayed()
      rule.onNodeWithText(context.getString(body)).performScrollTo().assertIsDisplayed()
    }
  }

  @Test
  fun readingSectionHasNoWebAddress() {
    (readingTips.flatMap { listOf(it.first, it.second) } + R.string.howto_section_reading).forEach { id ->
      val text = context.getString(id)
      assertFalse(text, Regex("https?://|www\\.", RegexOption.IGNORE_CASE).containsMatchIn(text))
    }
  }
}
