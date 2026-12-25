package dev.davidv.translator.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import kotlin.math.pow

/** WCAG 2.x minimum for body text. */
const val AA_TEXT = 4.5

/** WCAG 2.x minimum for large text, icons and the edges of controls. */
const val AA_LARGE = 3.0

/**
 * The WCAG 2.x contrast ratio of [fg] over [bg], from 1 to 21. A translucent [fg] is first laid
 * over [bg]; [bg] must be opaque, as the screen behind it is.
 */
fun contrastRatio(
  fg: Color,
  bg: Color,
): Double {
  require(bg.alpha == 1f) { "background must be opaque: $bg" }
  val shown = if (fg.alpha < 1f) fg.compositeOver(bg) else fg
  val a = relativeLuminance(shown)
  val b = relativeLuminance(bg)
  return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
}

/** WCAG relative luminance of an sRGB color. */
fun relativeLuminance(color: Color): Double {
  fun channel(c: Float): Double {
    val v = c.toDouble()
    return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
  }
  return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
}

/** Per-channel product of two opaque colors: what a multiply blend draws. */
fun multiply(
  a: Color,
  b: Color,
): Color = Color(a.red * b.red, a.green * b.green, a.blue * b.blue)

/** Per-channel screen blend of two opaque colors: 1 - (1 - a)(1 - b). */
fun screen(
  a: Color,
  b: Color,
): Color = Color(1 - (1 - a.red) * (1 - b.red), 1 - (1 - a.green) * (1 - b.green), 1 - (1 - a.blue) * (1 - b.blue))
