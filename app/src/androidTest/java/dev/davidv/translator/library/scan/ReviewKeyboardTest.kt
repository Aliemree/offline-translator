package dev.davidv.translator.library.scan

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.hostLikeTheApp
import dev.davidv.translator.library.scan.lexicon.Suggestion
import dev.davidv.translator.library.scan.lexicon.SuggestionSource
import dev.davidv.translator.library.scan.review.ReviewContent
import dev.davidv.translator.library.scan.review.ReviewUiState
import dev.davidv.translator.library.scan.review.WordRef
import dev.davidv.translator.library.scan.session.ReviewState
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/**
 * Every action on the selected word, taken while the reader is typing in the word field, closes the
 * soft keyboard, so the review header's "Next mark" and the "Update PDF" bar, both hidden while the
 * keyboard is up, are shown again. Runs with the device's soft keyboard: each test first checks that
 * the keyboard really opened and hid the two controls.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReviewKeyboardTest {
  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  @Before
  fun setUp() {
    compose.hostLikeTheApp()
  }

  private fun rect(
    left: Float,
    right: Float,
  ) = DocumentQuad(DocumentPoint(left, 200f), DocumentPoint(right, 200f), DocumentPoint(right, 280f), DocumentPoint(left, 280f))

  private val state =
    ReviewUiState(
      loaded = true,
      page = 0,
      pageCount = 1,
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
      flags = 1,
      totalFlags = 3,
      reviewState = ReviewState.PARTIAL,
      hasBook = true,
    )

  private val calls = mutableListOf<String>()

  private fun imeVisible(): Boolean {
    var visible = false
    compose.activityRule.scenario.onActivity {
      visible = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }
    return visible
  }

  private fun updateBarShown() = compose.onAllNodesWithTag("review-update-pdf").fetchSemanticsNodes().isNotEmpty()

  /** Opens the review, types [typed] into the word field with the soft keyboard up, then runs [action]. */
  private fun typeThen(
    typed: String,
    action: () -> Unit,
  ) {
    compose.setContent {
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
        onAddWordToDictionary = { calls += "dictionary:$it" },
      )
    }
    compose.onNodeWithTag("review-word-field").performScrollTo().performClick()
    compose.onNodeWithTag("review-word-field").performTextReplacement(typed)
    // The keyboard is up and the header has given up its controls for it.
    compose.waitUntil(KEYBOARD_TIMEOUT_MS) { imeVisible() && !updateBarShown() }
    action()
    compose.waitUntil(KEYBOARD_TIMEOUT_MS) { !imeVisible() && updateBarShown() }
    compose.onNodeWithTag("review-next-flag").assertIsDisplayed()
    compose.onNodeWithTag("review-update-pdf").assertIsDisplayed()
  }

  @Test
  fun suggestionPickedWhileTypingClosesTheKeyboard() {
    typeThen("okl") { compose.onNodeWithTag("review-suggestion-okula").performScrollTo().performClick() }
    assertEquals(listOf("pick:okula"), calls)
  }

  @Test
  fun correctTappedWhileTypingStoresTheWrittenWordAndClosesTheKeyboard() {
    typeThen("okl") { compose.onNodeWithTag("review-correct").performScrollTo().performClick() }
    assertEquals(listOf("replace:okl"), calls)
  }

  @Test
  fun closeKeyboardInTheHeaderKeepsTheWordUnchanged() {
    typeThen("okl") { compose.onNodeWithTag("review-close-keyboard").performClick() }
    assertEquals(emptyList<String>(), calls)
  }

  @Test
  fun addToDictionaryTappedWhileTypingAddsTheWrittenWordAndClosesTheKeyboard() {
    typeThen("okl") { compose.onNodeWithTag("review-add-to-dictionary").performScrollTo().performClick() }
    assertEquals(listOf("dictionary:okl"), calls)
  }

  @Test
  fun addToDictionaryWithTheUnchangedWordAddsTheRecognizedWord() {
    typeThen("okla") { compose.onNodeWithTag("review-add-to-dictionary").performScrollTo().performClick() }
    assertEquals(listOf("dictionary"), calls)
  }

  @Test
  fun applyClosesTheKeyboard() {
    typeThen("okul") { compose.onNodeWithTag("review-word-apply").performScrollTo().performClick() }
    assertEquals(listOf("replace:okul"), calls)
  }

  @Test
  fun keyboardDoneAppliesTheWrittenWordAndClosesTheKeyboard() {
    typeThen("okul") { compose.onNodeWithTag("review-word-field").performImeAction() }
    assertEquals(listOf("replace:okul"), calls)
  }

  @Test
  fun spacesAroundTheWrittenWordAreNotSent() {
    typeThen(" okul ") { compose.onNodeWithTag("review-word-apply").performScrollTo().performClick() }
    assertEquals(listOf("replace:okul"), calls)
  }

  @Test
  fun keyboardDoneOnTheUnchangedWordOnlyClosesTheKeyboard() {
    typeThen("okla") { compose.onNodeWithTag("review-word-field").performImeAction() }
    assertEquals(emptyList<String>(), calls)
  }

  private companion object {
    const val KEYBOARD_TIMEOUT_MS = 10_000L
  }
}
