package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText

/**
 * Positions in a page's body text, the page's lines joined in order with `\n`. User corrections
 * are stored at these offsets (`ota_fixes.charStart`), so they name a place on the page whatever
 * sentence the segmenter later cuts around it.
 */
object OttomanAnchors {
  /** The UTF-16 offset of character [char] of line [line] of [page] in the page's body text. */
  fun pageOffset(
    page: PageText,
    line: Int,
    char: Int,
  ): Int {
    require(line in page.lines.indices) { "line $line is not on page ${page.pageIndex}" }
    var offset = 0
    for (i in 0 until line) offset += page.lines[i].text.length + 1
    return offset + char
  }

  /**
   * The line and character at body text [offset] of [page]; the end of a line (where its `\n`
   * stands) counts as that line. Null when [offset] is outside the text.
   */
  fun locate(
    page: PageText,
    offset: Int,
  ): Pair<Int, Int>? {
    if (offset < 0) return null
    var start = 0
    page.lines.forEachIndexed { index, line ->
      val end = start + line.text.length
      if (offset <= end) return index to (offset - start)
      start = end + 1
    }
    return null
  }
}
