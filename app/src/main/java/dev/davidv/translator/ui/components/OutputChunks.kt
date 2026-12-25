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

private val SENTENCE_END = charArrayOf('.', '!', '?', '…', '。', '！', '？', ';', ':')

/**
 * Consecutive ranges that together cover [text] exactly; one range when the text is at most
 * [LONG_OUTPUT_CHARS] long. Each range holds at most [maxChars] characters and ends, by
 * preference, after a line break, after a sentence end and its following space, or after a
 * space, so no word is split; a run with none of those is cut at [maxChars].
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
  val lineBreak = text.lastIndexOf('\n', limit - 1)
  if (lineBreak >= start) return lineBreak + 1
  var sentenceEnd = -1
  var space = -1
  for (i in limit - 1 downTo start + 1) {
    if (!text[i].isWhitespace()) continue
    if (space < 0) space = i
    if (text[i - 1] in SENTENCE_END) {
      sentenceEnd = i
      break
    }
  }
  return when {
    sentenceEnd >= 0 -> sentenceEnd + 1
    space >= 0 -> space + 1
    else -> limit
  }
}

/** The part of this range that lies in [chunk], relative to the chunk's start; null when they do not overlap. */
internal fun IntRange.shiftedInto(chunk: IntRange): IntRange? {
  val first = maxOf(first, chunk.first)
  val last = minOf(last, chunk.last)
  return if (first > last) null else (first - chunk.first)..(last - chunk.first)
}
