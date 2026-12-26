package dev.davidv.translator.library.narration.ui

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationItem
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * While narration speaks an Ottoman reading made without the lexicon pack, the bar says the
 * readings are estimates, in a polite live region so TalkBack reads it once; a reading made with
 * the pack, or no sentence at all, shows no such note.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NarrationBarGuessedReadingTest {
  @get:Rule
  val rule = createComposeRule()

  private val note: String =
    ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.narration_note_guessed_readings)

  private fun item(guessed: Boolean) = NarrationItem("p0:s0", 0, 0, "Bu kitab güzeldir.", "tr", emptyList(), guessedReading = guessed)

  private fun show(snapshot: NarrationSnapshot) {
    rule.setContent {
      NarrationBar(
        state = NarrationUiState(bookId = "b", snapshot = snapshot),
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

  @Test
  fun guessedReadingShowsAndAnnouncesTheNote() {
    show(NarrationSnapshot(status = NarrationStatus.PLAYING, active = item(guessed = true)))

    rule
      .onNodeWithTag("narration-guessed-note", useUnmergedTree = true)
      .assertIsDisplayed()
      .assert(hasText(note))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
  }

  @Test
  fun sentencePreparedAfterAJumpDecidesTheNote() {
    show(NarrationSnapshot(status = NarrationStatus.BUFFERING, active = item(guessed = false), seekTarget = item(guessed = true)))

    rule.onNodeWithTag("narration-guessed-note", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun readingWithThePackShowsNoNote() {
    show(NarrationSnapshot(status = NarrationStatus.PLAYING, active = item(guessed = false)))
    rule.onNodeWithTag("narration-guessed-note", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun idleBarShowsNoNote() {
    show(NarrationSnapshot())
    rule.onNodeWithTag("narration-guessed-note", useUnmergedTree = true).assertDoesNotExist()
  }
}
