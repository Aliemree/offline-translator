package dev.davidv.translator.library.text

import java.text.Normalizer

/** How the end of one line meets the start of the next when lines are joined into running text. */
enum class LineJoin {
  /** Remove the trailing hyphen and join without a space: a word was split across lines. */
  DROP_HYPHEN,

  /** Keep the trailing hyphen and join without a space: a compound or a number range. */
  KEEP_HYPHEN,

  /** Join with one space. */
  SPACE,
}

/**
 * Text cleanup for extracted PDF and OCR lines. Every step keeps `charX0[i]`/`charX1[i]` attached
 * to the UTF-16 unit `text[i]`, so highlight boxes still match the cleaned text.
 */
object TextNormalizer {
  private const val SOFT_HYPHEN = '\u00AD'
  private const val REPLACEMENT_CHARACTER = '\uFFFD'

  /** Glyphs that broken Turkish font encodings emit in place of İ, ş and Ş. */
  private val turkishGlyphRepair = mapOf('Ġ' to 'İ', 'ġ' to 'ş', 'Ģ' to 'Ş')

  /** Typographic quotes folded to ASCII; guillemets are kept because they mark speech in Turkish. */
  private val quoteFolding =
    mapOf(
      '‘' to '\'',
      '’' to '\'',
      '‚' to '\'',
      '‛' to '\'',
      '′' to '\'',
      '“' to '"',
      '”' to '"',
      '„' to '"',
      '‟' to '"',
      '″' to '"',
    )

  private data class Glyph(
    val char: Char,
    val x0: Float,
    val x1: Float,
  )

  /**
   * Returns the cleaned line, or null when nothing but whitespace or unreadable glyphs remains.
   * The line rectangle is kept as extracted; only the text and its per-unit edges change.
   */
  fun normalizeLine(
    line: RawLine,
    bookLanguage: String?,
  ): RawLine? {
    require(line.charX0.size == line.text.length && line.charX1.size == line.text.length) {
      "char edges must have one entry per UTF-16 unit"
    }
    var units = line.text.indices.map { Glyph(line.text[it], line.charX0[it], line.charX1[it]) }
    units = toLogicalOrder(units)
    units = dropInvisible(units)
    val repairTurkish = bookLanguage == "tr"
    units =
      units.map { unit ->
        val repaired = if (repairTurkish) turkishGlyphRepair[unit.char] ?: unit.char else unit.char
        unit.copy(char = quoteFolding[repaired] ?: repaired)
      }
    units = composeNfc(units)
    units = units.dropWhile { it.char.isWhitespace() }.dropLastWhile { it.char.isWhitespace() }
    if (units.isEmpty()) return null
    return line.copy(
      text = String(CharArray(units.size) { units[it].char }),
      charX0 = units.map { it.x0 },
      charX1 = units.map { it.x1 },
    )
  }

  /**
   * Decides how [previous] continues into [next]. A hyphen before a lowercase letter splits a
   * word; a hyphen before an uppercase letter or digit belongs to a compound ("Uta-Napiştim") or a
   * range ("1914-1918"); a hyphen after a space is a dash and never joins.
   */
  fun joinKind(
    previous: String,
    next: String,
  ): LineJoin {
    val prev = previous.trimEnd()
    val following = next.trimStart()
    if (prev.endsWith(SOFT_HYPHEN)) return LineJoin.DROP_HYPHEN
    if (prev.length < 2 || prev.last() != '-' || following.isEmpty()) return LineJoin.SPACE
    val beforeHyphen = prev.codePointBefore(prev.length - 1)
    val first = following.codePointAt(0)
    return when {
      Character.isLetter(beforeHyphen) && Character.isLowerCase(first) -> LineJoin.DROP_HYPHEN
      Character.isLetterOrDigit(beforeHyphen) &&
        (Character.isUpperCase(first) || Character.isDigit(first)) -> LineJoin.KEEP_HYPHEN
      else -> LineJoin.SPACE
    }
  }

  /** True when at least half of the strongly directional characters are right-to-left. */
  fun isRtl(text: String): Boolean {
    var strong = 0
    var rightToLeft = 0
    var i = 0
    while (i < text.length) {
      val codePoint = text.codePointAt(i)
      when (Character.getDirectionality(codePoint)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> {
          strong++
          rightToLeft++
        }
        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> strong++
      }
      i += Character.charCount(codePoint)
    }
    return strong > 0 && rightToLeft * 2 >= strong
  }

  /**
   * A right-to-left line whose glyph edges never move left is stored in visual order. Reversing it
   * by cluster gives logical order; each left-to-right or numeric run, with the neutrals inside
   * it, is then reversed back so it reads in its own direction.
   */
  private fun toLogicalOrder(units: List<Glyph>): List<Glyph> {
    val text = String(CharArray(units.size) { units[it].char })
    if (!isRtl(text)) return units
    if (units.zipWithNext().any { (a, b) -> b.x0 < a.x0 }) return units
    val clusters = clusters(units).asReversed().toMutableList()
    var i = 0
    while (i < clusters.size) {
      if (!isLeftToRightOrDigit(clusters[i])) {
        i++
        continue
      }
      var runEnd = i
      var j = i + 1
      while (j < clusters.size && !isRightToLeft(clusters[j])) {
        if (isLeftToRightOrDigit(clusters[j])) runEnd = j
        j++
      }
      clusters.subList(i, runEnd + 1).reverse()
      i = j
    }
    return clusters.flatten()
  }

  /**
   * Drops U+FFFD and every soft hyphen except one that ends the line, which [joinKind] needs to
   * see.
   */
  private fun dropInvisible(units: List<Glyph>): List<Glyph> {
    val visible = units.filter { it.char != REPLACEMENT_CHARACTER }
    val lastContent = visible.indexOfLast { !it.char.isWhitespace() }
    return visible.filterIndexed { index, unit -> unit.char != SOFT_HYPHEN || index == lastContent }
  }

  /**
   * Applies NFC per cluster. When composition changes the unit count, every resulting unit spans
   * the whole cluster: the leftmost x0 and the rightmost x1.
   */
  private fun composeNfc(units: List<Glyph>): List<Glyph> =
    clusters(units).flatMap { cluster ->
      val source = String(CharArray(cluster.size) { cluster[it].char })
      val composed = Normalizer.normalize(source, Normalizer.Form.NFC)
      when {
        composed == source -> cluster
        composed.length == cluster.size -> composed.mapIndexed { i, c -> cluster[i].copy(char = c) }
        else -> {
          val x0 = cluster.minOf { it.x0 }
          val x1 = cluster.maxOf { it.x1 }
          composed.map { Glyph(it, x0, x1) }
        }
      }
    }

  /** Splits units into clusters of one code point plus its following combining marks. */
  private fun clusters(units: List<Glyph>): List<List<Glyph>> {
    val result = mutableListOf<List<Glyph>>()
    var i = 0
    while (i < units.size) {
      var end = i + codePointLength(units, i)
      while (end < units.size && isCombiningMark(codePointAt(units, end))) {
        end += codePointLength(units, end)
      }
      result.add(units.subList(i, end))
      i = end
    }
    return result
  }

  private fun codePointLength(
    units: List<Glyph>,
    index: Int,
  ): Int = if (units[index].char.isHighSurrogate() && index + 1 < units.size && units[index + 1].char.isLowSurrogate()) 2 else 1

  private fun codePointAt(
    units: List<Glyph>,
    index: Int,
  ): Int =
    if (codePointLength(units, index) == 2) {
      Character.toCodePoint(units[index].char, units[index + 1].char)
    } else {
      units[index].char.code
    }

  private fun isCombiningMark(codePoint: Int): Boolean =
    when (Character.getType(codePoint).toByte()) {
      Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
      else -> false
    }

  private fun clusterDirectionality(cluster: List<Glyph>): Byte = Character.getDirectionality(codePointAt(cluster, 0))

  private fun isRightToLeft(cluster: List<Glyph>): Boolean =
    when (clusterDirectionality(cluster)) {
      Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
      else -> false
    }

  private fun isLeftToRightOrDigit(cluster: List<Glyph>): Boolean =
    when (clusterDirectionality(cluster)) {
      Character.DIRECTIONALITY_LEFT_TO_RIGHT,
      Character.DIRECTIONALITY_EUROPEAN_NUMBER,
      Character.DIRECTIONALITY_ARABIC_NUMBER,
      -> true
      else -> false
    }
}
