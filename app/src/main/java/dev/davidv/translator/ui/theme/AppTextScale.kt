package dev.davidv.translator.ui.theme

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The app-wide text size chosen in Settings. Every screen draws text through [TranslatorTheme],
 * which multiplies the system font scale by the chosen step. The product is capped at
 * [MAX_FONT_SCALE], the largest system size the layouts are built and tested for; a larger
 * system size is kept as it is.
 */
object AppTextScale {
  val STEPS: List<Float> = listOf(1.0f, 1.15f, 1.3f, 1.5f, 1.75f, 2.0f)
  const val MAX_FONT_SCALE: Float = 2.0f

  /** The step nearest to a saved value; values saved by the older 1–3 range land on a step. */
  fun snap(value: Float): Float = STEPS.minBy { abs(it - value) }

  fun larger(value: Float): Float = STEPS.getOrNull(STEPS.indexOf(snap(value)) + 1) ?: STEPS.last()

  fun smaller(value: Float): Float = STEPS.getOrNull(STEPS.indexOf(snap(value)) - 1) ?: STEPS.first()

  fun percent(value: Float): Int = (snap(value) * 100).roundToInt()

  fun effectiveFontScale(
    systemFontScale: Float,
    appScale: Float,
  ): Float = maxOf(systemFontScale, minOf(systemFontScale * snap(appScale), MAX_FONT_SCALE))
}
