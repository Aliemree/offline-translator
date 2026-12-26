package dev.davidv.translator.library.scan.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import org.robolectric.annotation.GraphicsMode
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/**
 * The review keeps a written correction when "Correct" or "Add to dictionary" is tapped. On a short
 * window (a phone held sideways, large font) its header and "Update PDF" share one row, so the page
 * and its text keep most of the height, and while typing there the word field, Apply and "Close
 * keyboard" stay in view above the keyboard.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
// Real text measurement, so widths at large font sizes are the ones a device lays out.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

  /** Height the soft keyboard takes from the window, in dp; while set, the screen is typing. */
  private var keyboardHeight by mutableStateOf<Int?>(null)

  /** Shows the review at [fontScale], with the window height less [keyboardHeight] while that is set. */
  private fun show(
    fontScale: Float = 1f,
    shown: ReviewUiState = state,
  ) {
    compose.setContent {
      val density = LocalDensity.current
      val window = LocalConfiguration.current.screenHeightDp
      val keyboard = keyboardHeight
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        Box((if (keyboard == null) Modifier else Modifier.fillMaxWidth().height((window - keyboard).dp)).testTag(WINDOW)) {
          Content(shown, typing = keyboard != null)
        }
      }
    }
  }

  /** Taps the word field, as the reader does, then leaves the review [height] dp less of the window. */
  private fun startTyping(height: Int) {
    compose.onNodeWithTag("review-word-field").performScrollTo().performClick()
    keyboardHeight = height
    compose.waitForIdle()
  }

  /**
   * Opens the editor of line [index] with its pencil, taps its field, as the reader does, then
   * leaves the review [height] dp less of the window.
   */
  private fun startLineEditing(
    height: Int,
    index: Int = 0,
  ) {
    compose.onNodeWithTag("review-edit-$index").performScrollTo().performClick()
    compose.onNodeWithTag("review-line-field-$index").performScrollTo().performClick()
    keyboardHeight = height
    compose.waitForIdle()
  }

  @Composable
  private fun Content(
    shown: ReviewUiState,
    typing: Boolean,
  ) {
    ReviewContent(
      state = shown,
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
      // Robolectric reports the soft keyboard as shown; the tests say themselves whether it is.
      typing = typing,
      onAddWordToDictionary = { calls += "dictionary:$it" },
      onTypePage = { calls += "type:$it" },
    )
  }

  /**
   * Asserts that the node tagged [tag] lies wholly inside the part of the window the review has.
   * Its own position and size are compared, not its bounds clipped by a parent, so a control cut
   * off at the edge of a scrolling row or pane fails.
   */
  private fun assertWhollyShown(tag: String) {
    val window = compose.onNodeWithTag(WINDOW).fetchSemanticsNode()
    val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
    val left = node.positionInRoot.x - window.positionInRoot.x
    val top = node.positionInRoot.y - window.positionInRoot.y
    val right = left + node.size.width
    val bottom = top + node.size.height
    assertTrue(
      "$tag at ($left, $top, $right, $bottom) px, window ${window.size}",
      left >= 0f && top >= 0f && right <= window.size.width && bottom <= window.size.height,
    )
  }

  @Test
  fun correctAfterWritingAWordKeepsTheWrittenWord() {
    show()
    compose.onNodeWithTag("review-word-field").performScrollTo().performTextReplacement("okul")
    compose.onNodeWithTag("review-correct").performScrollTo().performClick()
    assertEquals(listOf("replace:okul"), calls)
  }

  @Test
  fun correctSaysItSavesTheWrittenWord() {
    show()
    compose.onNodeWithTag("review-word-field").performScrollTo().performTextReplacement("okul")
    compose.onNodeWithTag("review-correct").assertTextEquals("Save what I wrote")
  }

  @Test
  fun addToDictionaryAfterWritingAWordAddsTheWrittenWord() {
    show()
    compose.onNodeWithTag("review-word-field").performScrollTo().performTextReplacement("okul")
    val button = compose.onNodeWithTag("review-add-to-dictionary").performScrollTo()
    assertEquals(
      listOf("Add “okul” to dictionary"),
      button.fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
    )
    button.performClick()
    assertEquals(listOf("dictionary:okul"), calls)
  }

  @Test
  fun addToDictionaryOnTheUnchangedWordAddsIt() {
    show()
    compose.onNodeWithTag("review-add-to-dictionary").performScrollTo().performClick()
    assertEquals(listOf("dictionary"), calls)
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

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeTypingKeepsTheWordFieldAboveTheKeyboard() {
    show(fontScale = 1.3f)
    startTyping(KEYBOARD + STATUS_BAR)
    assertWhollyShown("review-word-field")
    assertWhollyShown("review-word-apply")
    assertWhollyShown("review-close-keyboard")
    // The top bar and the page image give way while typing on the short window.
    assertTrue(compose.onAllNodesWithTag("review-back").fetchSemanticsNodes().isEmpty())
  }

  @Test
  @Config(qualifiers = "w780dp-h360dp-land")
  fun smallPhoneLandscapeTypingKeepsTheWordFieldAboveTheKeyboard() {
    show(fontScale = 1.3f)
    startTyping(KEYBOARD + STATUS_BAR)
    assertWhollyShown("review-word-field")
    assertWhollyShown("review-word-apply")
    assertWhollyShown("review-close-keyboard")
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeTypingAtTheLargestFontKeepsTheWordFieldAboveTheKeyboard() {
    show(fontScale = 2f)
    startTyping(KEYBOARD + STATUS_BAR)
    assertWhollyShown("review-word-field")
    assertWhollyShown("review-word-apply")
    assertWhollyShown("review-close-keyboard")
  }

  /** The line editor on a short window: its field, Apply, Cancel and "Close keyboard" above the keyboard. */
  private fun assertLineEditorShown(index: Int = 0) {
    // The compact row keeps the same field, so the reader's focus and keyboard stay with it.
    compose.onNodeWithTag("review-line-field-$index").assertIsFocused()
    assertWhollyShown("review-line-field-$index")
    assertWhollyShown("review-line-apply-$index")
    assertWhollyShown("review-line-cancel-$index")
    assertWhollyShown("review-line-close-keyboard-$index")
    val close = compose.onNodeWithTag("review-line-close-keyboard-$index").fetchSemanticsNode()
    val minTouch = with(compose.density) { 48.dp.roundToPx() }
    assertTrue("close keyboard ${close.size}", close.size.height >= minTouch && close.size.width >= minTouch)
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeLineEditingKeepsTheEditorAndCloseKeyboardAboveTheKeyboard() {
    show(fontScale = 1.3f, shown = state.copy(selected = null, suggestions = emptyList()))
    startLineEditing(KEYBOARD + STATUS_BAR)
    assertLineEditorShown()
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeLineEditingUnderASelectedWordKeepsTheEditorAboveTheKeyboard() {
    show(fontScale = 1.3f)
    startLineEditing(KEYBOARD + STATUS_BAR)
    assertLineEditorShown()
  }

  @Test
  @Config(qualifiers = "w780dp-h360dp-land")
  fun smallPhoneLandscapeLineEditingKeepsTheEditorAndCloseKeyboardAboveTheKeyboard() {
    show(fontScale = 1.3f, shown = state.copy(selected = null, suggestions = emptyList()))
    startLineEditing(KEYBOARD + STATUS_BAR)
    assertLineEditorShown()
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeLineEditingAtTheLargestFontKeepsTheEditorAboveTheKeyboard() {
    show(fontScale = 2f, shown = state.copy(selected = null, suggestions = emptyList()))
    startLineEditing(KEYBOARD + STATUS_BAR)
    assertLineEditorShown()
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun phoneLandscapeLineEditingALongLineAtTheLargestFontKeepsTheFieldOnOneRow() {
    val words = "haykırışlar, işte simsiyah adama benzedin, dedi yaşlı kadın".split(" ")
    val long =
      RecognizedLine(
        words.mapIndexed { i, w -> RecognizedWord(w, rect(10f + i * 90f, 90f + i * 90f), 0.9f, WordLevel.OK) },
        TextDirection.LTR,
        "latin",
        0.9f,
        rect(10f, 900f),
      )
    show(fontScale = 2f, shown = state.copy(lines = listOf(long), selected = null, suggestions = emptyList()))
    startLineEditing(KEYBOARD + STATUS_BAR)
    assertLineEditorShown()
  }

  @Test
  @Config(qualifiers = "w872dp-h392dp-land")
  fun lineEditorCloseKeyboardKeepsTheEditorOpen() {
    show(fontScale = 1.3f, shown = state.copy(selected = null, suggestions = emptyList()))
    startLineEditing(KEYBOARD + STATUS_BAR)
    compose.onNodeWithTag("review-line-close-keyboard-0").performClick()
    compose.onNodeWithTag("review-line-field-0").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "w640dp-h360dp-land")
  fun shortWindowKeepsTheRewriteProgressOnOneLineAtTheLargestFont() {
    show(fontScale = 2f, shown = state.copy(rewrite = RewriteState.RUNNING, rewriteStoppable = true))
    val progress = compose.onNodeWithTag("review-rewriting").assertIsDisplayed().fetchSemanticsNode()
    val cancel = compose.onNodeWithTag("review-rewrite-cancel").assertIsDisplayed().fetchSemanticsNode()
    // One line of text is no taller than the Cancel button next to it.
    assertTrue("progress ${progress.size}, cancel ${cancel.size}", progress.size.height <= cancel.size.height)
    assertWhollyShown("review-rewrite-cancel")
  }

  @Test
  @Config(qualifiers = "w640dp-h360dp-land")
  fun shortWindowKeepsUpdatePdfInViewAtLargeFont() {
    show(fontScale = 1.3f)
    assertWhollyShown("review-update-pdf")
    assertWhollyShown("review-status")
  }

  @Test
  @Config(qualifiers = "w640dp-h360dp-land")
  fun shortWindowKeepsUpdatePdfInViewAtTheLargestFont() {
    show(fontScale = 2f)
    assertWhollyShown("review-update-pdf")
  }

  @Test
  @Config(qualifiers = "w640dp-h360dp-land")
  fun shortWindowShowsThePageStateAndReadsWhereCorrectionsGo() {
    show(fontScale = 1.3f)
    val label = compose.onNodeWithTag("review-page-state").assertIsDisplayed()
    val description = label.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
    assertTrue(description, description.startsWith("Partly reviewed"))
    assertTrue(description, description.contains("Update PDF"))
  }

  /** An Ottoman handwriting page no recognizer read, its image 1000 x 1400 px. */
  private val typable =
    ReviewUiState(loaded = true, page = 0, pageCount = 2, width = 1000, height = 1400, rtl = true, typable = true)

  @Test
  @Config(qualifiers = "w360dp-h640dp-port")
  fun ottomanHandwritingPageWithoutTextOffersRightToLeftTypingAtTheLargestFont() {
    show(fontScale = 2f, shown = typable)
    compose.onNodeWithTag("review-no-text").assertDoesNotExist()
    compose.onNodeWithTag("review-type-note").assertIsDisplayed()
    val save = compose.onNodeWithTag("review-type-save")
    save.performScrollTo().assertIsNotEnabled()
    val text = "\u0628\u0631 \u0627\u06CC\u06A9\u06CC\n\u0633\u0637\u0631"
    compose.onNodeWithTag("review-type-field").performScrollTo().performTextReplacement(text)
    save.performScrollTo().assertIsEnabled()
    assertWhollyShown("review-type-save")
    save.performClick()
    assertEquals(listOf("type:$text"), calls)
  }

  @Test
  fun typingWaitsForThePageImage() {
    show(shown = typable.copy(width = 0, height = 0))
    compose.onNodeWithTag("review-type-field").performScrollTo().performTextReplacement("\u0628\u0631")
    compose.onNodeWithTag("review-type-save").performScrollTo().assertIsNotEnabled()
  }

  private companion object {
    const val WINDOW = "test-window"

    /** Height of the soft keyboard (Gboard) on a phone held sideways, measured on the emulator, in dp. */
    const val KEYBOARD = 250

    /** Height of the status bar on a phone held sideways, in dp; the window size includes it. */
    const val STATUS_BAR = 35
  }
}
