package dev.davidv.translator.library.translate

private val CLOSERS = "”’»)]}"
private val OPENERS = "“‘«(["
private val SEPARATORS = ".,;:!?"

private fun isGap(c: Char): Boolean = c == ' ' || c == '\t' || c == ' '

/**
 * Removes the stray spaces the engine leaves around quotes, brackets and punctuation in
 * translated text: before a closing mark, before a separator, and after an opening mark. Only
 * spaces, tabs and no-break spaces on one line are touched. A separator is joined to a preceding
 * letter or closing mark only, so numbers ("3 : 4", "5 .50") and ellipses stay as they are.
 * Apply to translation output only, never to source text.
 */
internal fun tidyTranslation(text: String): String {
  if (text.none(::isGap)) return text
  val out = StringBuilder(text.length)
  var i = 0
  while (i < text.length) {
    val c = text[i]
    if (!isGap(c)) {
      out.append(c)
      i++
      continue
    }
    var end = i
    while (end < text.length && isGap(text[end])) end++
    val prev = out.lastOrNull()
    val next = text.getOrNull(end)
    if (prev != null && next != null && dropsGap(prev, next, text.getOrNull(end + 1))) {
      i = end
    } else {
      out.append(text, i, end)
      i = end
    }
  }
  return out.toString()
}

private fun dropsGap(
  prev: Char,
  next: Char,
  afterNext: Char?,
): Boolean {
  if (prev in OPENERS && !isGap(next) && next != '\n') return true
  val closes = prev.isLetter() || prev.isDigit() || prev in CLOSERS || prev in SEPARATORS || prev == '…'
  if (next in CLOSERS) return closes
  if (next in SEPARATORS) {
    if (afterNext == next) return false
    return prev.isLetter() || prev in CLOSERS
  }
  return false
}
