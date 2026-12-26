package dev.davidv.translator.library.text

/**
 * The pages read to tell a scanned book's language: the page on screen first (clamped to the
 * book), then pages from the body (a third and half way in), where scanned books hold prose
 * rather than a cover or a title page, then the pages after and before the visible one. At most
 * [max] distinct pages are returned, so working out the language costs at most [max] OCR runs.
 */
fun samplePages(
  pageCount: Int,
  visible: Int,
  max: Int = 3,
): List<Int> {
  if (pageCount <= 0 || max <= 0) return emptyList()
  val first = visible.coerceIn(0, pageCount - 1)
  val candidates =
    sequenceOf(first, pageCount / 3, pageCount / 2, pageCount / 5) +
      (first + 1 until pageCount).asSequence() +
      (first - 1 downTo 0).asSequence()
  return candidates.distinct().take(max).toList()
}
