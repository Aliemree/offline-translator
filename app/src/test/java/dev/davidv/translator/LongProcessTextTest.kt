/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import android.text.Selection
import android.text.Spannable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.ui.components.INPUT_PREVIEW_EDIT_TAG
import dev.davidv.translator.ui.components.INPUT_PREVIEW_EDIT_TOOL_TAG
import dev.davidv.translator.ui.components.INPUT_PREVIEW_TAG
import dev.davidv.translator.ui.components.INPUT_PREVIEW_TEXTVIEW_TAG
import dev.davidv.translator.ui.components.ImageSourceActions
import dev.davidv.translator.ui.components.InputSection
import dev.davidv.translator.ui.components.LONG_OUTPUT_CHARS
import dev.davidv.translator.ui.components.LongInputPreview
import dev.davidv.translator.ui.components.OUTPUT_CHUNKS_TAG
import dev.davidv.translator.ui.components.OUTPUT_CHUNK_CHARS
import dev.davidv.translator.ui.components.OUTPUT_TEXTVIEW_TAG
import dev.davidv.translator.ui.components.PieceSelection
import dev.davidv.translator.ui.components.StyledTextField
import dev.davidv.translator.ui.components.StyledTextFieldFocusController
import dev.davidv.translator.ui.components.TranslationField
import dev.davidv.translator.ui.components.isLongInsertion
import dev.davidv.translator.ui.components.outputChunks
import dev.davidv.translator.ui.components.shiftedInto
import dev.davidv.translator.ui.theme.TranslatorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A very long text from PROCESS_TEXT (50 000 characters) must not freeze the translator. Laying
 * out a selectable TextView measures every character on the main thread in one pass, so a long
 * translation is shown as consecutive pieces of at most [OUTPUT_CHUNK_CHARS] characters in a lazy
 * list: only the pieces on screen are laid out, and together the pieces hold the whole text.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LongProcessTextTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun fiftyThousandCharsSplitWithoutBlockingMain() {
    val translated = numberedText(50_000)
    rule.setContent {
      TranslatorTheme {
        Box(Modifier.size(width = 400.dp, height = 600.dp)) {
          TranslationField(text = TranslatedText(translated, null))
        }
      }
    }
    rule.waitForIdle()

    val chunks = outputChunks(translated)
    val shown = outputTextViews()
    assertTrue("some output is on screen", shown.isNotEmpty())
    assertTrue(
      "no view lays out more than $OUTPUT_CHUNK_CHARS chars: ${shown.map { it.length() }}",
      shown.all {
        it.length() <= OUTPUT_CHUNK_CHARS
      },
    )
    assertTrue("only pieces near the screen are laid out (${shown.size} of ${chunks.size})", shown.size * 2 <= chunks.size)
    assertTrue("the first piece starts the text", translated.startsWith(shown.first().text.toString()))

    rule.onNodeWithTag(OUTPUT_CHUNKS_TAG).performScrollToIndex(chunks.lastIndex)
    rule.waitForIdle()
    assertTrue("the last piece ends the text", outputTextViews().any { translated.endsWith(it.text.toString()) })
  }

  /**
   * Once the reader edits a long input, the field keeps the whole text in one EditText, which lays
   * it out in full. A recomposition that changes nothing the field shows (here a new tap callback, as when
   * the card above it relabels itself) must reuse that layout instead of building it again.
   */
  @Test
  fun inputFieldKeepsItsLayoutWhenNothingShownChanges() {
    val input = numberedText(50_000)
    var tick by mutableStateOf(0)
    rule.setContent {
      TranslatorTheme {
        Box(Modifier.size(width = 400.dp, height = 600.dp)) {
          val seen = tick
          StyledTextField(
            text = input,
            onValueChange = {},
            onDictionaryLookup = {},
            placeholder = "Metin gir",
            onWordTap = { seen },
          )
        }
      }
    }
    rule.waitForIdle()
    val field = editTexts().single()
    val layout = field.layout
    assertTrue("the field shows the whole text", field.text.length == input.length && layout != null)

    tick++
    rule.waitForIdle()

    assertSame("an unchanged field is not laid out again", layout, field.layout)
  }

  @Test
  fun chunksCoverTheTextExactlyAndCutAfterSentences() {
    val text = numberedText(50_000)
    val chunks = outputChunks(text)

    assertEquals(text, chunks.joinToString("") { text.substring(it) })
    assertTrue(chunks.all { it.count() in 1..OUTPUT_CHUNK_CHARS })
    // Every piece but the last ends with a sentence, so no word or sentence is split in two.
    assertTrue(chunks.dropLast(1).all { text.substring(it).endsWith(". ") })
  }

  @Test
  fun shortTextStaysOnePiece() {
    val text = numberedText(3_000)
    assertEquals(listOf(text.indices), outputChunks(text))
  }

  @Test
  fun textWithoutBreaksIsCutAtTheLimit() {
    val text = "x".repeat(OUTPUT_CHUNK_CHARS * 3)
    val chunks = outputChunks(text)
    assertEquals(text, chunks.joinToString("") { text.substring(it) })
    assertTrue(chunks.all { it.count() <= OUTPUT_CHUNK_CHARS })
  }

  @Test
  fun cutsKeepSurrogatePairsAndCombiningMarksWhole() {
    val emoji = "\uD83D\uDE00"
    val withEmoji = "x".repeat(OUTPUT_CHUNK_CHARS - 1) + emoji + "x".repeat(OUTPUT_CHUNK_CHARS * 2)
    // The leading letter puts every piece limit on a mark, never on the letter it belongs to.
    val marked = "x" + "\u0628\u064E".repeat(OUTPUT_CHUNK_CHARS * 2)
    for (text in listOf(withEmoji, marked)) {
      val chunks = outputChunks(text)
      assertEquals(text, chunks.joinToString("") { text.substring(it) })
      assertTrue(chunks.all { it.count() in 1..OUTPUT_CHUNK_CHARS })
      for (chunk in chunks.drop(1)) {
        val first = text[chunk.first]
        assertTrue("piece at ${chunk.first} starts inside a surrogate pair", !Character.isLowSurrogate(first))
        assertTrue("piece at ${chunk.first} starts with a combining mark", Character.getType(first) != Character.NON_SPACING_MARK.toInt())
      }
    }
  }

  /**
   * An emoji joined by zero-width joiners (a family) and a flag (two regional indicators) are
   * single characters on screen; a cut inside either would show two or more glyphs.
   */
  @Test
  fun cutsKeepJoinedEmojiAndFlagsWhole() {
    val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
    val flag = "\uD83C\uDDF9\uD83C\uDDF7"
    val skinTone = "\uD83D\uDC4D\uD83C\uDFFD"
    // Each prefix moves the piece limits off the sequence boundaries.
    for ((prefix, unit) in listOf("xxx" to family, "xx" to flag, "x" to skinTone)) {
      val text = prefix + unit.repeat(OUTPUT_CHUNK_CHARS)
      val chunks = outputChunks(text)
      assertEquals(text, chunks.joinToString("") { text.substring(it) })
      assertTrue(chunks.all { it.count() in 1..OUTPUT_CHUNK_CHARS })
      for (chunk in chunks.drop(1)) {
        assertEquals("piece at ${chunk.first} starts inside a sequence", 0, (chunk.first - prefix.length) % unit.length)
      }
    }
  }

  /** A paste or a clipboard chip inserts a long text at once; typing changes a few characters. */
  @Test
  fun aLongInsertionIsTextFromOutside() {
    val long = numberedText(5_000)
    assertTrue(isLongInsertion("", long))
    assertTrue("pasted into the middle", isLongInsertion("abc def", "abc " + long + "def"))
    assertTrue("pasted over a selection", isLongInsertion("x".repeat(3_000), long))
    assertTrue("typed at the end", !isLongInsertion(long, long + "x"))
    assertTrue("typed in the middle", !isLongInsertion(long, long.substring(0, 100) + "x" + long.substring(100)))
    assertTrue("deleted", !isLongInsertion(long, long.substring(1)))
    assertTrue("short paste", !isLongInsertion("", numberedText(3_000)))
  }

  /**
   * A long text pasted into the field (context menu, clipboard chip) is shown as the read-only
   * preview, so no editable field keeps it and a later rotation lays out only the visible pieces.
   */
  @Test
  fun aLongPasteIntoTheFieldTurnsIntoThePreview() {
    val input = mutableStateOf("")
    setInputSection(input)
    rule.runOnUiThread { editTexts().single().setText(numberedText(50_000)) }
    rule.waitForIdle()

    assertTrue(input.value.length >= 50_000)
    val lengths = editTexts().map { it.length() }
    assertTrue("no editable field holds the long text: $lengths", lengths.none { it > LONG_OUTPUT_CHARS })
    assertTrue("the preview shows the text", taggedTextViews(INPUT_PREVIEW_TEXTVIEW_TAG).isNotEmpty())
  }

  /** Text that grows past the limit by typing stays in the field the reader is typing in. */
  @Test
  fun typingPastTheLimitStaysInTheField() {
    val input = mutableStateOf("")
    setInputSection(input)
    rule.runOnUiThread { editTexts().single().setText(numberedText(LONG_OUTPUT_CHARS).take(3_990)) }
    rule.waitForIdle()
    repeat(20) {
      rule.runOnUiThread { editTexts().single().append("y") }
      rule.waitForIdle()
    }

    assertEquals(input.value.length, editTexts().single().length())
    assertTrue(input.value.length > LONG_OUTPUT_CHARS)
    assertTrue(taggedTextViews(INPUT_PREVIEW_TEXTVIEW_TAG).isEmpty())
  }

  /** A long text that replaces what the reader typed, without the field, is shown as the preview. */
  @Test
  fun aLongTextReplacingTypedTextIsShownAsThePreview() {
    val input = mutableStateOf("")
    setInputSection(input)
    rule.runOnUiThread { editTexts().single().setText("Merhaba") }
    rule.waitForIdle()

    input.value = numberedText(50_000)
    rule.waitForIdle()

    assertTrue("no editable field holds the long text", editTexts().none { it.length() > LONG_OUTPUT_CHARS })
    assertTrue(taggedTextViews(INPUT_PREVIEW_TEXTVIEW_TAG).isNotEmpty())
  }

  /** "Edit text" opens the editable field with the input focus, so the keyboard can open. */
  @Test
  fun editingFocusesTheField() {
    val input = mutableStateOf(numberedText(50_000))
    setInputSection(input)

    rule.onNodeWithTag(INPUT_PREVIEW_EDIT_TAG).performClick()
    rule.waitForIdle()
    rule.mainClock.advanceTimeByFrame()
    rule.waitForIdle()

    val field = editTexts().single()
    assertEquals(input.value.length, field.length())
    assertTrue("the field has the input focus", field.isFocused)
  }

  /**
   * While the field opens, the header keeps one tool in the edit icon's slot: a disabled wait
   * indicator named "opening". The speaker and dictionary buttons beside it stay where they were,
   * so a second tap cannot land on a button that moved under the finger.
   */
  @Test
  fun openingKeepsTheHeaderToolsInPlace() {
    val input = mutableStateOf(numberedText(50_000))
    setInputSection(input, canSpeakInput = true, canInputDict = true)
    val opening = rule.activity.getString(R.string.long_input_opening)
    val speaker = rule.onNodeWithContentDescription(rule.activity.getString(R.string.a11y_speak_input))
    val dictionary = rule.onNodeWithContentDescription(rule.activity.getString(R.string.a11y_dictionary_mode_off))
    val speakerBefore = speaker.getUnclippedBoundsInRoot()
    val dictionaryBefore = dictionary.getUnclippedBoundsInRoot()
    val toolsBefore = headerToolCount()

    rule.mainClock.autoAdvance = false
    rule.onNodeWithTag(INPUT_PREVIEW_EDIT_TOOL_TAG).performClick()
    rule.mainClock.advanceTimeByFrame()

    rule
      .onNodeWithContentDescription(opening)
      .assertIsDisplayed()
      .assertIsNotEnabled()
      .assertWidthIsAtLeast(48.dp)
      .assertHeightIsAtLeast(48.dp)
    assertEquals("the header keeps its tool count", toolsBefore, headerToolCount())
    assertEquals(speakerBefore, speaker.getUnclippedBoundsInRoot())
    assertEquals(dictionaryBefore, dictionary.getUnclippedBoundsInRoot())
    rule.mainClock.autoAdvance = true
  }

  /** The wait note is brought into view when the reader opens the field from further down the text. */
  @Test
  fun openingScrollsThePreviewToTheWaitNote() {
    val input = mutableStateOf(numberedText(50_000))
    setInputSection(input)
    rule.onNodeWithTag(INPUT_PREVIEW_TAG).performScrollToIndex(6)
    rule.waitForIdle()

    rule.mainClock.autoAdvance = false
    rule.onNodeWithTag(INPUT_PREVIEW_EDIT_TOOL_TAG).performClick()
    rule.mainClock.advanceTimeByFrame()

    rule.onNodeWithText(rule.activity.getString(R.string.long_input_opening)).assertIsDisplayed()
    rule.mainClock.autoAdvance = true
  }

  // Header tools of the input card: the clickable or progress nodes above the card body.
  private fun headerToolCount(): Int {
    val bodyTop = rule.onNodeWithTag(INPUT_PREVIEW_TAG).fetchSemanticsNode().boundsInRoot.top
    return rule
      .onAllNodes(hasClickAction() or hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
      .fetchSemanticsNodes()
      .count { it.boundsInRoot.bottom <= bodyTop }
  }

  /** The preview keeps the input transliteration as its last item, as the editable field shows it. */
  @Test
  fun previewShowsTheTransliteration() {
    val input = mutableStateOf(numberedText(50_000))
    setInputSection(input, transliteration = "transliteration of the input")

    rule.onNodeWithTag(INPUT_PREVIEW_TAG).performScrollToIndex(outputChunks(input.value).size + 1)
    rule.waitForIdle()

    assertTrue(textViews().any { it.text.toString() == "transliteration of the input" })
  }

  /**
   * A recomposition around the preview (the translation arriving, a new callback) must keep the
   * selection the reader made in a piece, so the copy menu stays open.
   */
  @Test
  fun aSelectionInAPieceSurvivesARecomposition() {
    val input = numberedText(50_000)
    var tick by mutableStateOf(0)
    rule.setContent {
      TranslatorTheme {
        Box(Modifier.size(width = 400.dp, height = 600.dp)) {
          val seen = tick
          LongInputPreview(
            text = input,
            textStyle = MaterialTheme.typography.bodyLarge,
            wordTapMode = false,
            onWordTap = { seen },
            onDictionaryLookup = { seen },
            onEdit = {},
          )
        }
      }
    }
    rule.waitForIdle()
    val piece = taggedTextViews(INPUT_PREVIEW_TEXTVIEW_TAG).first()
    rule.runOnUiThread { Selection.setSelection(piece.text as Spannable, 0, 8) }

    tick++
    rule.waitForIdle()

    assertEquals(0 to 8, piece.selectionStart to piece.selectionEnd)
  }

  @Test
  fun unspacedSentenceEndsAreCutPoints() {
    // Eleven characters a sentence, so the piece limit never falls on a sentence end by chance.
    val text = "\u4ECA\u732B\u304C\u5BB6\u3067\u5BDD\u3066\u3044\u307E\u3059\u3002".repeat(1_000)
    val chunks = outputChunks(text)
    assertEquals(text, chunks.joinToString("") { text.substring(it) })
    assertTrue(chunks.dropLast(1).all { text.substring(it).endsWith("\u3002") })
  }

  @Test
  fun aLineBreakNearThePieceStartLeavesNoTinyPiece() {
    val text = "Title\n" + numberedText(10_000)
    val chunks = outputChunks(text)
    assertEquals(text, chunks.joinToString("") { text.substring(it) })
    assertTrue("pieces: ${chunks.map { it.count() }}", chunks.dropLast(1).all { it.count() > OUTPUT_CHUNK_CHARS / 2 })
  }

  /**
   * A screen reader speaks a view's description instead of its text, so the pieces of a long
   * translation carry none and are read by their own words; a short translation keeps its label.
   */
  @Test
  fun piecesAreReadByTheirOwnText() {
    var translated by mutableStateOf(numberedText(50_000))
    rule.setContent {
      TranslatorTheme {
        Box(Modifier.size(width = 400.dp, height = 600.dp)) {
          TranslationField(text = TranslatedText(translated, null))
        }
      }
    }
    rule.waitForIdle()
    assertTrue(outputTextViews().size > 1)
    assertTrue("pieces have no description", outputTextViews().all { it.contentDescription == null })

    translated = numberedText(300)
    rule.waitForIdle()
    assertEquals(rule.activity.getString(R.string.a11y_output_textview), outputTextViews().single().contentDescription)
  }

  @Test
  fun aNewSelectionInOnePieceClearsTheOtherPiece() {
    val first =
      TextView(rule.activity).apply {
        setTextIsSelectable(true)
        text = "first piece of text"
      }
    val second =
      TextView(rule.activity).apply {
        setTextIsSelectable(true)
        text = "second piece of text"
      }
    val selection = PieceSelection()
    Selection.setSelection(first.text as Spannable, 0, 5)
    selection.onSelectionStart(first)
    Selection.setSelection(second.text as Spannable, 0, 6)
    selection.onSelectionStart(second)

    assertEquals(-1, first.selectionStart)
    assertEquals(0 to 6, second.selectionStart to second.selectionEnd)
  }

  /**
   * A 50 000-character input arriving from outside is shown read-only in pieces: no editable field
   * lays out the whole text, only pieces near the screen are built, and the edit button asks for
   * the editable field.
   */
  @Test
  fun longInputIsShownInPiecesUntilTheReaderEdits() {
    val input = numberedText(50_000)
    var edits = 0
    rule.setContent {
      TranslatorTheme {
        Box(Modifier.size(width = 400.dp, height = 600.dp)) {
          LongInputPreview(
            text = input,
            textStyle = MaterialTheme.typography.bodyLarge,
            wordTapMode = false,
            onWordTap = null,
            onDictionaryLookup = {},
            onEdit = { edits++ },
          )
        }
      }
    }
    rule.waitForIdle()

    assertTrue("no editable field", editTexts().isEmpty())
    val pieces = taggedTextViews(INPUT_PREVIEW_TEXTVIEW_TAG)
    assertTrue("some input is on screen", pieces.isNotEmpty())
    assertTrue(pieces.all { it.length() <= OUTPUT_CHUNK_CHARS && it.contentDescription == null })
    assertTrue("only pieces near the screen", pieces.size * 2 <= outputChunks(input).size)
    assertTrue(input.startsWith(pieces.first().text.toString()))

    rule.onNodeWithTag(INPUT_PREVIEW_EDIT_TAG).assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(1, edits)
  }

  @Test
  fun rangesAreShiftedIntoTheirPiece() {
    val chunk = 100..199
    assertEquals(0..4, (100..104).shiftedInto(chunk))
    assertEquals(95..99, (195..210).shiftedInto(chunk))
    assertEquals(0..99, (50..300).shiftedInto(chunk))
    assertNull((10..20).shiftedInto(chunk))
    assertNull((200..210).shiftedInto(chunk))
  }

  private fun editTexts(): List<EditText> {
    val found = mutableListOf<EditText>()

    fun walk(view: View) {
      if (view is EditText) found += view
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(rule.activity.window.decorView)
    return found
  }

  private fun outputTextViews(): List<TextView> = taggedTextViews(OUTPUT_TEXTVIEW_TAG)

  private fun textViews(): List<TextView> {
    val found = mutableListOf<TextView>()

    fun walk(view: View) {
      if (view is TextView) found += view
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(rule.activity.window.decorView)
    return found
  }

  /** The main screen's input card; text the field reports is written back to [input], as the view model does. */
  private fun setInputSection(
    input: MutableState<String>,
    transliteration: String? = null,
    canSpeakInput: Boolean = false,
    canInputDict: Boolean = false,
  ) {
    val language = Language("es", "es", "es", Script.LATIN, singleScript(Script.LATIN), "es")
    val focusController = StyledTextFieldFocusController()
    rule.setContent {
      TranslatorTheme {
        Box(Modifier.size(width = 400.dp, height = 600.dp)) {
          InputSection(
            input = input.value,
            inputTransliteration = transliteration,
            from = language,
            onMessage = { message -> if (message is TranslatorMessage.TextInput) input.value = message.text },
            focusController = focusController,
            fontFactor = 1f,
            showTransliteration = true,
            canInputDict = canInputDict,
            inputDictMode = false,
            onToggleInputDict = {},
            canSpeakInput = canSpeakInput,
            isInputAudioPlaying = false,
            isInputAudioLoading = false,
            sourceTtsPlaybackSpeed = 1f,
            selectedSourceTtsVoiceName = null,
            availableSourceTtsVoices = emptyList(),
            onSourceTtsPlaybackSpeedChange = {},
            onSourceTtsVoiceSelected = { _, _ -> },
            onSpeakInput = { _, _ -> },
            onStopAudio = {},
            showSourceRow = false,
            sourceActions = ImageSourceActions({}, {}, {}),
            onCameraClick = {},
            screenTranslateEnabled = false,
            isAutoSource = false,
          )
        }
      }
    }
    rule.waitForIdle()
  }

  private fun taggedTextViews(tag: String): List<TextView> {
    val found = mutableListOf<TextView>()

    fun walk(view: View) {
      if (view is TextView && view.tag == tag) found += view
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(rule.activity.window.decorView)
    return found.sortedBy { IntArray(2).also(it::getLocationInWindow)[1] }
  }

  private companion object {
    fun numberedText(chars: Int): String {
      val text = StringBuilder()
      var number = 0
      while (text.length < chars) text.append("Sentence ${++number} is about a cat that sleeps in the house. ")
      return text.toString()
    }
  }
}
