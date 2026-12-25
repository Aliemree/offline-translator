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
 * Whether the field's change from [old] to [new] put a long text in at once (a paste from the
 * context menu, a keyboard clipboard chip) rather than typing: the result is longer than
 * [LONG_OUTPUT_CHARS] and more than [LONG_OUTPUT_CHARS] characters of it are new. Such a text is
 * shown as the read-only preview, as a long text from outside the field is.
 */
internal fun isLongInsertion(
  old: String,
  new: String,
): Boolean = new.length > LONG_OUTPUT_CHARS && insertedLength(old, new) > LONG_OUTPUT_CHARS

/** Characters of [new] that lie between the start and the end it shares with [old]. */
private fun insertedLength(
  old: String,
  new: String,
): Int {
  val shared = minOf(old.length, new.length)
  var prefix = 0
  while (prefix < shared && old[prefix] == new[prefix]) prefix++
  var suffix = 0
  while (suffix < shared - prefix && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
  return new.length - prefix - suffix
}

/**
 * A small key for [text], saved across rotation in place of the text itself: a long input in the
 * saved state would make it too large to save.
 */
internal fun textKey(text: String): Long = (text.length.toLong() shl 32) or (text.hashCode().toLong() and 0xFFFF_FFFFL)
