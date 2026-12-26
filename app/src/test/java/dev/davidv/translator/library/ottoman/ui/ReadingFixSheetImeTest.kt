package dev.davidv.translator.library.ottoman.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The keyboard's own action saves the reading, so Save is at hand while the keyboard covers it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingFixSheetImeTest {
  @get:Rule
  val rule = createComposeRule()

  @Test
  fun keyboardDoneSavesTheTypedReading() {
    val saved = mutableListOf<ReadingFix>()
    rule.setContent {
      MaterialTheme {
        ReadingFixSheet(original = "حكم", current = "hekem", options = listOf("hekem", "hikim"), onSave = { saved += it }, onDismiss = {})
      }
    }

    rule.onNodeWithTag("ota-fix-field").performTextReplacement("hüküm ")
    rule.onNodeWithTag("ota-fix-field").performImeAction()

    assertEquals(listOf(ReadingFix("hüküm", everywhere = false)), saved)
  }

  @Test
  fun keyboardDoneOnABlankFieldSavesNothing() {
    val saved = mutableListOf<ReadingFix>()
    rule.setContent {
      MaterialTheme {
        ReadingFixSheet(original = "حكم", current = "hekem", options = emptyList(), onSave = { saved += it }, onDismiss = {})
      }
    }

    rule.onNodeWithTag("ota-fix-field").performTextReplacement("  ")
    rule.onNodeWithTag("ota-fix-field").performImeAction()

    assertEquals(emptyList<ReadingFix>(), saved)
  }
}
