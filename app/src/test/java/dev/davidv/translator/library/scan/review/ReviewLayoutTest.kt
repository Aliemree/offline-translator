package dev.davidv.translator.library.scan.review

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.scan.lexicon.Suggestion
import dev.davidv.translator.library.scan.lexicon.SuggestionSource
import dev.davidv.translator.library.scan.session.ReviewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/**
 * The review keeps a written correction when "Correct" is tapped, and on a short window (a phone
 * held sideways, large font) its header and "Update PDF" share one row, so the page and its text
 * keep most of the height.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReviewLayoutTest {
  @get:Rule
  val compose = createComposeRule()

  private fun rect(
    left: Float,
    right: Float,
  ) = DocumentQuad(DocumentPoint(left, 200f), DocumentPoint(right, 200f), DocumentPoint(right, 280f), DocumentPoint(left, 280f))

  private val state =
    ReviewUiState(
      loaded = true,
      page = 1,
      pageCount = 4,
      hasRecognition = true,
      width = 1000,
      height = 1400,
      lines =
        listOf(
          RecognizedLine(
            listOf(
              RecognizedWord("Bugün", rect(100f, 300f), 0.9f, WordLevel.OK),
              RecognizedWord("okla", rect(340f, 520f), 0.6f, WordLevel.CHECK),
            ),
            TextDirection.LTR,
            "latin",
            0.6f,
            rect(100f, 520f),
          ),
        ),
      selected = WordRef(0, 1),
      suggestions = listOf(Suggestion("okula", SuggestionSource.WORD_LIST)),
      flags = 7,
      totalFlags = 9,
      reviewState = ReviewState.PARTIAL,
      hasBook = true,
    )

  private val calls = mutableListOf<String>()

  private fun show(fontScale: Float = 1f) {
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        ReviewContent(
          state = state,
          onBack = {},
          onSelectWord = { _, _ -> },
          onSelectBox = { _, _ -> },
          onCorrect = { calls += "correct" },
          onAddToDictionary = { calls += "dictionary" },
          onPick = { calls += "pick:${it.text}" },
          onEditLine = { _, _ -> },
          onNextFlag = {},
          onGoToPage = {},
          onReplaceWord = { calls += "replace:$it" },
          // Robolectric reports the soft keyboard as shown; these tests look at the screen without it.
          typing = false,
        )
      }
    }
  }

  @Test
  fun correctAfterWritingAWordKeepsTheWrittenWord() {
    show()
    compose.onNodeWithTag("review-word-field").performScrollTo().performTextReplacement("okul")
    compose.onNodeWithTag("review-correct").performScrollTo().performClick()
    assertEquals(listOf("replace:okul"), calls)
  }

  @Test
  fun correctOnTheUnchangedWordConfirmsIt() {
    show()
    compose.onNodeWithTag("review-correct").performScrollTo().performClick()
    assertEquals(listOf("correct"), calls)
  }

  @Test
  fun correctIgnoresSpacesOnlyChanges() {
    show()
    compose.onNodeWithTag("review-word-field").performScrollTo().performTextReplacement(" okla ")
    compose.onNodeWithTag("review-correct").performScrollTo().performClick()
    assertEquals(listOf("correct"), calls)
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeAtLargeFontKeepsMostHeightForThePage() {
    show(fontScale = 1.3f)
    compose.onNodeWithTag("review-next-flag").assertIsDisplayed()
    compose.onNodeWithTag("review-update-pdf").assertIsDisplayed()
    compose.onNodeWithTag("review-prev").assertIsDisplayed()
    val root = compose.onRoot().getBoundsInRoot()
    val panes = compose.onNodeWithTag("review-side-by-side").getBoundsInRoot()
    val rootHeight = (root.bottom - root.top).value
    val panesHeight = (panes.bottom - panes.top).value
    assertTrue("panes $panesHeight dp of $rootHeight dp", panesHeight >= rootHeight * 0.55f)
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeStatusStaysReadable() {
    show(fontScale = 1.3f)
    compose.onNodeWithTag("review-status").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w800dp-h1280dp-port")
  fun tallWindowKeepsTheFullHeader() {
    show()
    compose.onNodeWithTag("review-page-state").assertIsDisplayed()
    compose.onNodeWithTag("review-scan-only-note").assertIsDisplayed()
    compose.onNodeWithTag("review-update-pdf").assertIsDisplayed()
  }
}
