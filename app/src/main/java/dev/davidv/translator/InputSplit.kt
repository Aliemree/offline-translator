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

@JvmInline
value class InputSplit(
  val fraction: Float,
) {
  init {
    require(fraction in MIN..MAX) { "input split $fraction out of range" }
  }

  fun dragged(deltaFraction: Float): InputSplit = InputSplit((fraction + deltaFraction).coerceIn(MIN, MAX))

  /**
   * The input's share while the keyboard is open: at most half, so a split dragged towards the
   * input still leaves the translation a readable share of the short screen above the keyboard.
   */
  fun whileTyping(): Float = minOf(fraction, TYPING_MAX)

  companion object {
    const val MIN = 0.25f
    const val MAX = 0.75f
    const val TYPING_MAX = 0.5f
    val DEFAULT = InputSplit(0.5f)

    fun parse(fraction: Float): InputSplit? = if (fraction in MIN..MAX) InputSplit(fraction) else null
  }
}
