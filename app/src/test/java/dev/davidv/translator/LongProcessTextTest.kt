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

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.ui.components.OUTPUT_CHUNKS_TAG
import dev.davidv.translator.ui.components.OUTPUT_CHUNK_CHARS
import dev.davidv.translator.ui.components.StyledTextField
import dev.davidv.translator.ui.components.TranslationField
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
   * The input field keeps the whole 50 000-character text in one EditText, which lays it out in
   * full. A recomposition that changes nothing the field shows (here a new tap callback, as when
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

  private fun outputTextViews(): List<TextView> {
    val found = mutableListOf<TextView>()

    fun walk(view: View) {
      if (view is TextView && view.tag == "output_textview_tag") found += view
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
