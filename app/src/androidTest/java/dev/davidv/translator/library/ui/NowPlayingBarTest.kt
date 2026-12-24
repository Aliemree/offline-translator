package dev.davidv.translator.library.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NowPlayingBarTest {
  @get:Rule val rule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  private fun narrating(status: NarrationStatus) =
    NarrationUiState(bookId = "book-1", bookTitle = "Dr. Jekyll ve Mr. Hyde", snapshot = NarrationSnapshot(status = status))

  @Test
  fun barNamesTheBookAndTogglesAndOpensIt() {
    var state by mutableStateOf<NarrationUiState?>(narrating(NarrationStatus.PLAYING))
    var toggles = 0
    val opened = mutableListOf<String>()
    rule.setContent { NowPlayingBar(state, onPlayPause = { toggles++ }, onOpen = { opened += it }) }

    rule.onNodeWithTag("library-now-playing").assertIsDisplayed()
    rule.onNodeWithTag("library-now-playing-title", useUnmergedTree = true).assertTextEquals("Dr. Jekyll ve Mr. Hyde")
    rule
      .onNodeWithContentDescription(context.getString(R.string.narration_pause))
      .assertWidthIsAtLeast(48.dp)
      .assertHeightIsAtLeast(48.dp)
      .performClick()
    rule.onNodeWithTag("library-now-playing-open").assertHeightIsAtLeast(48.dp).performClick()
    rule.runOnIdle {
      assertEquals(1, toggles)
      assertEquals(listOf("book-1"), opened)
    }

    state = narrating(NarrationStatus.PAUSED)
    rule.onNodeWithContentDescription(context.getString(R.string.library_now_playing_resume)).assertIsDisplayed()
  }

  @Test
  fun barIsHiddenWithoutABookBeingRead() {
    var state by mutableStateOf<NarrationUiState?>(null)
    rule.setContent { NowPlayingBar(state, onPlayPause = {}, onOpen = {}) }
    rule.onNodeWithTag("library-now-playing").assertDoesNotExist()

    state = narrating(NarrationStatus.ENDED)
    rule.onNodeWithTag("library-now-playing").assertDoesNotExist()

    state = NarrationUiState(snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING))
    rule.onNodeWithTag("library-now-playing").assertDoesNotExist()
  }
}
