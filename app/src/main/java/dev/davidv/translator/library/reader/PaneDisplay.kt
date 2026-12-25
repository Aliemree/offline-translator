package dev.davidv.translator.library.reader

/**
 * Text size of the translation pane, as a factor on the system font size, and the share of the
 * reader the page takes beside or above the pane. Both are the reader's own choice and outlive
 * the session ([ReaderPreferences]).
 */
object PaneDisplay {
  /** The sizes the pane offers, smallest first; 1 is the system size. */
  val TEXT_SCALES = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.75f, 2f)

  const val DEFAULT_TEXT_SCALE = 1f

  /** The page never gets less than this share or more than [MAX_SHARE], so both panels stay usable. */
  const val MIN_SHARE = 0.25f
  const val MAX_SHARE = 0.75f

  /** Default share of the width the page takes beside the pane. */
  const val DEFAULT_ROW_SHARE = 0.5f

  /** Default share of the height the page takes above the pane. */
  const val DEFAULT_COLUMN_SHARE = 0.55f

  /** The offered size nearest to [scale]; a stored value from another version reads as an offered one. */
  fun nearestScale(scale: Float): Float = TEXT_SCALES.minBy { kotlin.math.abs(it - scale) }

  /** The next larger offered size, or the largest. */
  fun larger(scale: Float): Float = TEXT_SCALES.firstOrNull { it > nearestScale(scale) } ?: TEXT_SCALES.last()

  /** The next smaller offered size, or the smallest. */
  fun smaller(scale: Float): Float = TEXT_SCALES.lastOrNull { it < nearestScale(scale) } ?: TEXT_SCALES.first()

  /** [share] kept between [MIN_SHARE] and [MAX_SHARE]; a value that is not a number reads as [fallback]. */
  fun clampShare(
    share: Float,
    fallback: Float,
  ): Float = if (share.isNaN()) fallback else share.coerceIn(MIN_SHARE, MAX_SHARE)
}
