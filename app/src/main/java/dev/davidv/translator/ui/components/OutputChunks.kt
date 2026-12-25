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

package dev.davidv.translator.ui.components

import android.text.Selection
import android.text.Spannable
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * Up to this length a translation is one selectable text view, so a selection can span all of it.
 * A selectable TextView lays out its whole text on the main thread in one pass; beyond this length
 * that pass is long enough to freeze the screen, so the text is shown in pieces instead.
 */
const val LONG_OUTPUT_CHARS = 4_000

/** Most characters one piece of a long translation holds. */
const val OUTPUT_CHUNK_CHARS = 2_000

/** Test tag of the lazy list that shows a long translation piece by piece. */
const val OUTPUT_CHUNKS_TAG = "output-chunks"

/** View tag of every text view that shows the translation or a piece of it. */
const val OUTPUT_TEXTVIEW_TAG = "output_textview_tag"

/** Test tag of the lazy list that shows a long input piece by piece until the reader edits it. */
const val INPUT_PREVIEW_TAG = "input-preview"

/** View tag of every text view that shows a piece of a long input. */
const val INPUT_PREVIEW_TEXTVIEW_TAG = "input_preview_textview"

private val SENTENCE_END = charArrayOf('.', '!', '?', '…', '。', '！', '？', ';', ':')

/** Sentence ends of scripts written without spaces; a piece may end right after one. */
private val UNSPACED_SENTENCE_END = charArrayOf('。', '！', '？')

/**
 * Consecutive ranges that together cover [text] exactly; one range when the text is at most
 * [LONG_OUTPUT_CHARS] long. Each range holds at most [maxChars] characters and ends, by
 * preference, after a line break in the second half of the piece, after a sentence end (with its
 * following space, or directly after a full-width sentence end), or after a space, so no word is
 * split. A run with none of those is cut at [maxChars], moved back so that a surrogate pair, a
 * letter and its combining marks, an emoji sequence joined by zero-width joiners or a flag stays
 * in one piece.
 */
internal fun outputChunks(
  text: String,
  maxChars: Int = OUTPUT_CHUNK_CHARS,
): List<IntRange> {
  if (text.length <= LONG_OUTPUT_CHARS) return listOf(text.indices)
  val chunks = mutableListOf<IntRange>()
  var start = 0
  while (start < text.length) {
    val limit = minOf(start + maxChars, text.length)
    val end = if (limit == text.length) limit else cutPoint(text, start, limit)
    chunks += start until end
    start = end
  }
  return chunks
}

/** The best end, after [start] and at most [limit], for a piece that starts at [start]. */
private fun cutPoint(
  text: String,
  start: Int,
  limit: Int,
): Int {
  // A line break near the start would leave a tiny piece; one in the second half is a good end.
  val lineBreak = text.lastIndexOf('\n', limit - 1)
  if (lineBreak >= start + (limit - start) / 2) return lineBreak + 1
  var space = -1
  for (i in limit - 1 downTo start + 1) {
    val c = text[i]
    if (c.isWhitespace()) {
      if (space < 0) space = i
      if (text[i - 1] in SENTENCE_END) return i + 1
    } else if (text[i - 1] in UNSPACED_SENTENCE_END) {
      return i
    }
  }
  if (space >= 0) return space + 1
  var cut = limit
  while (cut > start + 1 && startsInsideCharacter(text, cut)) cut--
  return if (cut > start + 1) cut else limit
}

/**
 * Whether index [at] is inside one character on screen: the low half of a surrogate pair, a
 * combining mark, a skin-tone modifier or a tag character, either side of a zero-width joiner,
 * or the second regional indicator of a flag.
 */
private fun startsInsideCharacter(
  text: String,
  at: Int,
): Boolean {
  val c = text[at]
  if (Character.isLowSurrogate(c) && Character.isHighSurrogate(text[at - 1])) return true
  if (c == ZERO_WIDTH_JOINER || text[at - 1] == ZERO_WIDTH_JOINER) return true
  val codePoint = text.codePointAt(at)
  if (codePoint in EMOJI_MODIFIERS || codePoint in TAG_CHARACTERS) return true
  if (codePoint in REGIONAL_INDICATORS) {
    // Regional indicators pair up from the start of their run; an odd count before [at] means
    // [at] completes a flag.
    var before = 0
    var i = at
    while (i >= 2 && text.codePointBefore(i) in REGIONAL_INDICATORS) {
      before++
      i -= 2
    }
    if (before % 2 == 1) return true
  }
  return when (Character.getType(codePoint).toByte()) {
    Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
    else -> false
  }
}

private const val ZERO_WIDTH_JOINER = '\u200D'
private val EMOJI_MODIFIERS = 0x1F3FB..0x1F3FF
private val TAG_CHARACTERS = 0xE0020..0xE007F
private val REGIONAL_INDICATORS = 0x1F1E6..0x1F1FF

/** The part of this range that lies in [chunk], relative to the chunk's start; null when they do not overlap. */
internal fun IntRange.shiftedInto(chunk: IntRange): IntRange? {
  val first = maxOf(first, chunk.first)
  val last = minOf(last, chunk.last)
  return if (first > last) null else (first - chunk.first)..(last - chunk.first)
}

/**
 * Keeps at most one selection among the text views that show the pieces of one long text: when a
 * selection starts in one piece, the selection left in the previous piece is removed, so the copy
 * and dictionary actions always act on the one highlighted selection.
 */
internal class PieceSelection {
  private var active: WeakReference<TextView>? = null

  fun onSelectionStart(view: TextView) {
    val previous = active?.get()
    if (previous != null && previous !== view) {
      (previous.text as? Spannable)?.let { Selection.removeSelection(it) }
    }
    active = WeakReference(view)
  }
}
