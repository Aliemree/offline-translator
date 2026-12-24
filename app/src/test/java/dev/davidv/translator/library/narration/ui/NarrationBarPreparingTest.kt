package dev.davidv.translator.library.narration.ui

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * While play waits for the voice (PREPARING or BUFFERING) the bar shows it: a ring around the play
 * button that lies outside the filled button, a line that says the voice is getting ready and is
 * announced by TalkBack, and the same words as the play button's state.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NarrationBarPreparingTest {
  @get:Rule
  val rule = createComposeRule()

  private val preparing: String =
    ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.narration_preparing)

  private fun show(status: NarrationStatus) {
    rule.setContent {
      NarrationBar(
        state = NarrationUiState(bookId = "b", snapshot = NarrationSnapshot(status = status)),
        chip = null,
        canReadFromSelection = false,
        chaptersAvailable = false,
        autoPageTurn = false,
        onAutoPageTurn = {},
        onPlayPause = {},
        onPreviousSentence = {},
        onNextSentence = {},
        onPreviousPage = {},
        onNextPage = {},
        onSpeed = {},
        onVoiceMenu = {},
        onSleep = {},
        onChip = {},
        onReadFromSelection = {},
      )
    }
  }

  private fun assertPreparingShown() {
    rule
      .onNodeWithTag("narration-preparing", useUnmergedTree = true)
      .assertIsDisplayed()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    rule.onNodeWithTag("narration-play").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, preparing))
    val ring = rule.onNodeWithTag("narration-play-progress", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
    val button = rule.onNodeWithTag("narration-play").getUnclippedBoundsInRoot()
    assertTrue("ring ${ring.width} must be at least 48 dp", ring.width >= 48.dp && ring.height >= 48.dp)
    assertTrue("ring $ring must surround the play button $button", ring.left <= button.left && ring.top <= button.top)
  }

  @Test
  fun bufferingShowsPreparingVoice() {
    show(NarrationStatus.BUFFERING)
    assertPreparingShown()
  }

  @Test
  fun preparingShowsPreparingVoice() {
    show(NarrationStatus.PREPARING)
    assertPreparingShown()
  }

  private fun assertPreparingHidden() {
    rule.onNodeWithTag("narration-preparing", useUnmergedTree = true).assertDoesNotExist()
    rule.onNodeWithTag("narration-play-progress", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun playingShowsNoPreparingState() {
    show(NarrationStatus.PLAYING)
    assertPreparingHidden()
  }

  @Test
  fun pausedShowsNoPreparingState() {
    show(NarrationStatus.PAUSED)
    assertPreparingHidden()
  }
}
