package dev.davidv.translator.library.ottoman.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.reader.NarrationActiveKey
import dev.davidv.translator.library.translate.PaneSegment
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The stacked view shows which sentence narration reads, as the sentence list does: the narrated
 * sentence carries the narration mark (heard or still preparing) and is brought into view while
 * the reader follows narration; a drag of the user is reported so following can stop.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StackedLayersNarrationTest {
  @get:Rule
  val rule = createComposeRule()

  private val segments =
    (0 until 40).map {
      PaneSegment(
        id = "s$it",
        source = "Cümle $it, sayfanın uzun bir satırı.",
        translation = null,
        paragraphIndex = it,
        pageSpans = emptyList(),
      )
    }

  private fun active(value: Boolean) = SemanticsMatcher.expectValue(NarrationActiveKey, value)

  @Test
  fun followedNarratedSentenceIsBroughtIntoViewAndMarkedHeard() {
    rule.setContent {
      MaterialTheme { StackedLayersView(segments, onWordTap = { _, _ -> }, narratedId = "s35", followId = "s35") }
    }
    rule.onNodeWithTag("ota-stacked-s35").assertIsDisplayed().assert(active(true))
  }

  @Test
  fun preparingSentenceIsMarkedNotYetHeard() {
    rule.setContent {
      MaterialTheme {
        StackedLayersView(segments, onWordTap = { _, _ -> }, narratedId = "s1", narrationPreparing = true, followId = "s1")
      }
    }
    rule.onNodeWithTag("ota-stacked-s1").assert(active(false))
  }

  @Test
  fun narratedSentenceIsNotFollowedWhileTheReaderDoesNotFollow() {
    rule.setContent {
      MaterialTheme { StackedLayersView(segments, onWordTap = { _, _ -> }, narratedId = "s35", followId = null) }
    }
    rule.onNodeWithTag("ota-stacked-s35").assertDoesNotExist()
    rule.onNodeWithTag("ota-stacked-s0").assertIsDisplayed()
  }

  @Test
  fun eachNewFollowedSentenceIsBroughtIntoView() {
    var follow by mutableStateOf("s20")
    rule.setContent {
      MaterialTheme { StackedLayersView(segments, onWordTap = { _, _ -> }, narratedId = follow, followId = follow) }
    }
    rule.onNodeWithTag("ota-stacked-s20").assertIsDisplayed()
    follow = "s39"
    rule.onNodeWithTag("ota-stacked-s39").assertIsDisplayed().assert(active(true))
  }

  @Test
  fun userDragIsReported() {
    var drags = 0
    rule.setContent {
      MaterialTheme { StackedLayersView(segments, onWordTap = { _, _ -> }, onUserScroll = { drags++ }) }
    }
    rule.onNodeWithTag("ota-stacked").performTouchInput { swipeUp() }
    rule.waitForIdle()
    assertEquals(1, drags)
  }
}
