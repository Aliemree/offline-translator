package dev.davidv.translator.library.text

import java.text.Bidi
import java.text.Normalizer
import kotlin.math.abs

/** How the end of one line meets the start of the next when lines are joined into running text. */
enum class LineJoin {
  /** Remove the trailing hyphen and join without a space: a word was split across lines. */
  DROP_HYPHEN,

  /** Keep the trailing hyphen and join without a space: a compound or a number range. */
  KEEP_HYPHEN,

  /** Join with one space. */
  SPACE,

  /** Join without a space: both sides are in a script written without spaces between words. */
  NONE,
}

/**
 * Text cleanup for extracted PDF and OCR lines. Every step keeps `charX0[i]`/`charX1[i]` (and the
 * per-glyph size and baseline, when the line has them) attached to the UTF-16 unit `text[i]`, so
 * highlight boxes still match the cleaned text.
 */
object TextNormalizer {
  private const val SOFT_HYPHEN = '\u00AD'
  private const val REPLACEMENT_CHARACTER = '\uFFFD'

  /** Smallest gap, in font sizes, between two right-to-left clusters that stands for a missing space. */
  private const val MISSING_SPACE_EM = 0.15f

  /** Punctuation written directly after the preceding word, without a space. */
  private const val ATTACHED_PUNCTUATION = ".,;:!?…،؛؟"

  private const val HYPHENS = "-‐‑־"

  /** Hyphens that may end a line before a word or a compound continues on the next one. */
  private const val LINE_END_HYPHENS = "-\u2010\u2011"

  private const val BRACKETS = "()[]{}"

  /** The Basic Multilingual Plane's private use area. */
  private val PRIVATE_USE = 0xE000..0xF8FF

  /** Largest width, in font sizes, of a glyph that counts as drawn with zero width. */
  private const val ZERO_WIDTH_EM = 0.02f

  private const val DAMAGED_MIN_GLYPHS = 10

  private const val DAMAGED_MIN_SHARE = 0.01f

  /** Isolated and medial harakat forms (fathatan to sukun). */
  private val ISOLATED_HARAKAT = 0xFE70..0xFE7F

  /** CJK symbols and punctuation, such as 。 、 「 」. */
  private val CJK_PUNCTUATION = 0x3000..0x303F

  /** Full-width and half-width forms, such as ！ ？ （ ）. */
  private val FULL_WIDTH_FORMS = 0xFF00..0xFFEF

  /** The katakana-hiragana prolonged sound mark ー, which Unicode assigns to no single script. */
  private const val PROLONGED_SOUND_MARK = 0x30FC

  /**
   * Glyphs that broken Turkish font encodings emit in place of İ, ş and Ş. The mapped letter is
   * right, but its case is not: fonts differ in which glyph stands for the capital, so the case is
   * decided from the text around it (see [repairTurkishGlyphs]) and the glyph's own case is only a
   * fallback.
   */
  private val turkishGlyphRepair = mapOf('Ġ' to 'İ', 'ġ' to 'ş', 'Ģ' to 'Ş')

  /** Punctuation that ends a sentence, so the word after it starts with a capital. */
  private const val SENTENCE_ENDS = ".!?…"

  /** Opening quotes, brackets, dashes and colons, after which either case may follow. */
  private const val CASE_OPENERS = "\"'«‹“‘„‚([{-‐‑–—:"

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

  /** Typographic ligatures and the letters they stand for, so translation and speech see words. */
  private val ligatures =
    mapOf(
      '\uFB00' to "ff",
      '\uFB01' to "fi",
      '\uFB02' to "fl",
      '\uFB03' to "ffi",
      '\uFB04' to "ffl",
      '\uFB05' to "st",
      '\uFB06' to "st",
    )

  private data class Glyph(
    val char: Char,
    val x0: Float,
    val x1: Float,
    val size: Float,
    val baseline: Float,
  )

  /**
   * Returns the cleaned line, or null when nothing but whitespace or unreadable glyphs remains.
   * The line rectangle is kept as extracted; only the text and its per-unit edges change.
   *
   * [rightToLeftPage] is the paragraph direction of the page the line is on (see [isRtl] over the
   * page's lines). Every line holding a right-to-left character is put into logical order under
   * that direction, so a Hebrew word in a Latin-heavy line of a Hebrew page and a Hebrew word quoted
   * on an English page both read correctly. Without it the line's own majority decides.
   *
   * [turkishGlyphCases] is the page's evidence for broken Turkish glyphs (see
   * [turkishGlyphCases]); [continuesWord] is true when the line before ends in a word split by a
   * hyphen, so the first word of this line is the rest of that word.
   */
  fun normalizeLine(
    line: RawLine,
    bookLanguage: String?,
    rightToLeftPage: Boolean? = null,
    turkishGlyphCases: Map<Char, Boolean> = emptyMap(),
    continuesWord: Boolean = false,
  ): RawLine? {
    require(line.charX0.size == line.text.length && line.charX1.size == line.text.length) {
      "char edges must have one entry per UTF-16 unit"
    }
    val metrics = line.charSize.isNotEmpty() || line.charBaseline.isNotEmpty()
    require(!metrics || (line.charSize.size == line.text.length && line.charBaseline.size == line.text.length)) {
      "glyph sizes and baselines must have one entry per UTF-16 unit"
    }
    var units =
      line.text.indices.map {
        Glyph(
          char = line.text[it],
          x0 = line.charX0[it],
          x1 = line.charX1[it],
          size = if (metrics) line.charSize[it] else line.fontSize,
          baseline = if (metrics) line.charBaseline[it] else line.baseline,
        )
      }
    units = isolatedMarksToCombining(units)
    units = toLogicalOrder(units, line, rightToLeftPage)
    units = dropInvisible(units)
    units = expandLigatures(units)
    if (bookLanguage == "tr") units = repairTurkishGlyphs(units, turkishGlyphCases, continuesWord)
    units = units.map { unit -> unit.copy(char = quoteFolding[unit.char] ?: unit.char) }
    units = composeNfc(units)
    units = units.dropWhile { it.char.isWhitespace() }.dropLastWhile { it.char.isWhitespace() }
    if (units.isEmpty()) return null
    return line.copy(
      text = String(CharArray(units.size) { units[it].char }),
      charX0 = units.map { it.x0 },
      charX1 = units.map { it.x1 },
      charSize = if (metrics) units.map { it.size } else emptyList(),
      charBaseline = if (metrics) units.map { it.baseline } else emptyList(),
    )
  }

  /**
   * Replaces every broken Turkish glyph by its letter. Its case is decided, in this order, by:
   * 1. its word: the other cased letters (leaving out other broken glyphs and, for a glyph inside a
   *    word, the word's first letter) all uppercase give a capital ("ġAN" is "ŞAN"); all lowercase
   *    give a small letter inside a word ("anlaĢılıyor" is "anlaşılıyor"). The first word of a
   *    line that [continuesWord] counts as the inside of a word.
   * 2. for ş/Ş starting a word, the line before it: a sentence end gives a capital, an earlier
   *    word without one gives a small letter ("bir Ģimdi" is "bir şimdi"); a quote, dash or the
   *    start of the line decides nothing. İ is not decided this way, because a font needs a
   *    broken glyph only for the capital (the small letter is the ASCII "i").
   * 3. the page: [cases] says in which case the page uses each glyph (see [turkishGlyphCases]).
   * 4. the glyph's own case.
   */
  private fun repairTurkishGlyphs(
    units: List<Glyph>,
    cases: Map<Char, Boolean>,
    continuesWord: Boolean,
  ): List<Glyph> {
    if (units.none { it.char in turkishGlyphRepair }) return units
    val text = String(CharArray(units.size) { units[it].char })
    val firstContent = text.indexOfFirst { !it.isWhitespace() }
    return units.mapIndexed { i, unit ->
      val letter = turkishGlyphRepair[unit.char] ?: return@mapIndexed unit
      val start = wordStart(text, i)
      val continued = continuesWord && start == firstContent
      val upper =
        caseFromWord(text, i, continued)
          ?: (if (i == start && !continued && letter != 'İ') caseFromLine(text, start) else null)
          ?: cases[unit.char]
      val char =
        when (upper) {
          true -> letter.uppercaseChar()
          false -> letter.lowercaseChar()
          null -> letter
        }
      unit.copy(char = char)
    }
  }

  /**
   * In which case the lines of one page use each broken Turkish glyph, from the glyphs whose word
   * decides it (step 1 of [repairTurkishGlyphs]): true for capitals, false for small letters. A
   * glyph seen in both cases, or in none, is left out.
   */
  fun turkishGlyphCases(texts: List<String>): Map<Char, Boolean> {
    val upper = HashMap<Char, Int>()
    val lower = HashMap<Char, Int>()
    for (text in texts) {
      for (i in text.indices) {
        val glyph = text[i]
        if (glyph !in turkishGlyphRepair) continue
        when (caseFromWord(text, i, continued = false)) {
          true -> upper[glyph] = (upper[glyph] ?: 0) + 1
          false -> lower[glyph] = (lower[glyph] ?: 0) + 1
          null -> Unit
        }
      }
    }
    val cases = HashMap<Char, Boolean>()
    for (glyph in turkishGlyphRepair.keys) {
      val capitals = upper[glyph] ?: 0
      val smalls = lower[glyph] ?: 0
      if (capitals > 0 && smalls == 0) cases[glyph] = true
      if (smalls > 0 && capitals == 0) cases[glyph] = false
    }
    return cases
  }

  /** True when [text] ends in a letter followed by a hyphen that splits a word across lines. */
  fun endsWithWordHyphen(text: String): Boolean {
    val trimmed = text.trimEnd()
    if (trimmed.length < 2 || (trimmed.last() !in LINE_END_HYPHENS && trimmed.last() != SOFT_HYPHEN)) return false
    return Character.isLetter(trimmed.codePointBefore(trimmed.length - 1))
  }

  private fun wordStart(
    text: String,
    index: Int,
  ): Int {
    var start = index
    while (start > 0 && isWordUnit(text[start - 1])) start--
    return start
  }

  /** Case of the glyph at [index] from the other letters of its word, or null when they do not decide. */
  private fun caseFromWord(
    text: String,
    index: Int,
    continued: Boolean,
  ): Boolean? {
    val start = wordStart(text, index)
    var end = index + 1
    while (end < text.length && isWordUnit(text[end])) end++
    val initial = index == start && !continued
    val deciding =
      (start until end)
        .filter { it != index && (initial || continued || it != start) && text[it] !in turkishGlyphRepair }
        .map { text[it] }
        .filter { it.isUpperCase() || it.isLowerCase() }
    return when {
      deciding.isEmpty() -> null
      deciding.all { it.isUpperCase() } -> true
      !initial && deciding.all { it.isLowerCase() } -> false
      else -> null
    }
  }

  /**
   * Case of a word starting at [start] from what comes before it on the line: a capital after a
   * sentence end, a small letter after an earlier word, nothing after a quote or dash or at the
   * start of the line.
   */
  private fun caseFromLine(
    text: String,
    start: Int,
  ): Boolean? {
    var k = start - 1
    var sentenceEnd = false
    var opener = false
    while (k >= 0 && !text[k].isLetterOrDigit()) {
      if (text[k] in SENTENCE_ENDS) sentenceEnd = true
      if (text[k] in CASE_OPENERS) opener = true
      k--
    }
    return when {
      k < 0 -> null
      sentenceEnd -> true
      opener -> null
      else -> false
    }
  }

  /** A letter or a combining mark, so a decomposed letter does not end its word. */
  private fun isWordUnit(char: Char): Boolean = char.isLetter() || isCombiningMark(char.code)

  /**
   * Replaces each ligature glyph ("ﬁ") and each Arabic presentation form (see
   * [ArabicPresentationForms]) by its letters ("fi", lam-alef "لا"), dividing the glyph's width
   * evenly among them in reading order, so every letter keeps a box of its own: from the left for
   * Latin ligatures, from the right for right-to-left letters.
   */
  private fun expandLigatures(units: List<Glyph>): List<Glyph> {
    if (units.none { lettersOf(it.char) != null }) return units
    return units.flatMap { unit ->
      val letters = lettersOf(unit.char) ?: return@flatMap listOf(unit)
      if (letters.length == 1) return@flatMap listOf(unit.copy(char = letters[0]))
      val step = (unit.x1 - unit.x0) / letters.length
      val fromRight = isRtlCodePoint(unit.char.code)
      letters.mapIndexed { i, letter ->
        val slot = if (fromRight) letters.lastIndex - i else i
        unit.copy(char = letter, x0 = unit.x0 + slot * step, x1 = if (slot == letters.lastIndex) unit.x1 else unit.x0 + (slot + 1) * step)
      }
    }
  }

  /**
   * Replaces each presentation form that stands for one combining mark (the isolated and medial
   * harakat in U+FE70-U+FE7F, such as fatha or shadda) by that mark before the line is reordered.
   * Unicode classes these forms as letters, so left in place each would be ordered by its own box
   * and could land before its letter or beside a space; as marks they stay with their letter.
   */
  private fun isolatedMarksToCombining(units: List<Glyph>): List<Glyph> {
    if (units.none { it.char.code in ISOLATED_HARAKAT }) return units
    return units.map { unit ->
      val letters = if (unit.char.code in ISOLATED_HARAKAT) ArabicPresentationForms.letters(unit.char) else null
      if (letters != null && letters.length == 1 && isCombiningMark(letters[0].code)) unit.copy(char = letters[0]) else unit
    }
  }

  private fun lettersOf(char: Char): String? = ligatures[char] ?: ArabicPresentationForms.letters(char)

  /**
   * Replaces every Arabic presentation form in [text] by the letters it stands for, with the same
   * table [normalizeLine] uses, so shaped glyphs compare equal to logical text.
   */
  fun foldPresentationForms(text: String): String {
    if (text.none { ArabicPresentationForms.letters(it) != null }) return text
    val out = StringBuilder(text.length)
    for (c in text) out.append(ArabicPresentationForms.letters(c) ?: c)
    return out.toString()
  }

  /**
   * Decides how [previous] continues into [next]. A hyphen (ASCII, U+2010 or U+2011) before a
   * lowercase letter splits a word; a hyphen before an uppercase letter or digit belongs to a compound ("Uta-Napiştim") or a
   * range ("1914-1918"); a hyphen after a space is a dash and never joins. A line that ends and a
   * line that starts in a script written without spaces (Chinese, Japanese, Thai and the like, or
   * their full-width punctuation) join without a space, since a space there is not in the text.
   */
  fun joinKind(
    previous: String,
    next: String,
  ): LineJoin {
    val prev = previous.trimEnd()
    val following = next.trimStart()
    if (prev.endsWith(SOFT_HYPHEN)) return LineJoin.DROP_HYPHEN
    if (prev.isNotEmpty() && following.isNotEmpty() && isSpaceless(prev.codePointBefore(prev.length)) && isSpaceless(following.codePointAt(0))) {
      return LineJoin.NONE
    }
    if (prev.length < 2 || prev.last() !in LINE_END_HYPHENS || following.isEmpty()) return LineJoin.SPACE
    val beforeHyphen = prev.codePointBefore(prev.length - 1)
    val first = following.codePointAt(0)
    return when {
      Character.isLetter(beforeHyphen) && Character.isLowerCase(first) -> LineJoin.DROP_HYPHEN
      Character.isLetterOrDigit(beforeHyphen) &&
        (Character.isUpperCase(first) || Character.isDigit(first)) -> LineJoin.KEEP_HYPHEN
      else -> LineJoin.SPACE
    }
  }

  /**
   * True for a character of a script written without spaces between words, or for the ideographic
   * and full-width punctuation used with them. Hangul is left out: Korean puts spaces between words.
   */
  fun isSpaceless(codePoint: Int): Boolean {
    if (codePoint in CJK_PUNCTUATION || codePoint in FULL_WIDTH_FORMS || codePoint == PROLONGED_SOUND_MARK) return true
    return when (Character.UnicodeScript.of(codePoint)) {
      Character.UnicodeScript.HAN,
      Character.UnicodeScript.HIRAGANA,
      Character.UnicodeScript.KATAKANA,
      Character.UnicodeScript.BOPOMOFO,
      Character.UnicodeScript.THAI,
      Character.UnicodeScript.LAO,
      Character.UnicodeScript.KHMER,
      Character.UnicodeScript.MYANMAR,
      -> true
      else -> false
    }
  }

  /**
   * True when the raw extracted [texts] of a page hold at least [DAMAGED_MIN_GLYPHS] glyphs that
   * the PDF's font maps to no letter, and these make up at least [DAMAGED_MIN_SHARE] of the
   * letters. Such a glyph is U+FFFD, or a private use character inside a word (beside a letter),
   * where broken font maps put letters such as small capitals and ligatures. Such a page silently
   * loses letters and spaces ("skończone�uroczystości"), while a single unmapped ornament, or
   * Symbol and Wingdings bullets that stand apart from the words, do not count.
   */
  fun hasDamagedGlyphs(texts: List<String>): Boolean {
    var damaged = 0
    var letters = 0
    for (text in texts) {
      text.forEachIndexed { i, c ->
        val inWord = text.getOrNull(i - 1)?.isLetter() == true || text.getOrNull(i + 1)?.isLetter() == true
        when {
          c == REPLACEMENT_CHARACTER || (c.code in PRIVATE_USE && inWord) -> damaged++
          c.isLetter() -> letters++
        }
      }
    }
    return damaged >= DAMAGED_MIN_GLYPHS && damaged >= DAMAGED_MIN_SHARE * letters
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
   * Puts a line holding right-to-left characters into logical order from its glyph positions, so
   * the result does not depend on the order the PDF stores the glyphs in: visual order, logical
   * order, or bidi runs that are each logical but stored from left to right. A line without a
   * right-to-left character is left as it is. Clusters are first laid out as seen on the
   * page (a stable sort by centre, so clusters at the same place keep their stored order). Two
   * clusters that are neighbours on the page, with no whitespace between them and at least
   * [MISSING_SPACE_EM] font sizes apart, get a space that covers the gap, because writers that store
   * bidi runs separately often leave out the space glyph at a run boundary.
   *
   * On a left-to-right page a space is only added next to a right-to-left cluster, so Latin text
   * with loose letter spacing keeps its words.
   *
   * The embedding levels of the page order come from [Bidi] with the page's paragraph direction
   * ([rightToLeftPage], else the line's majority), so numbers and left-to-right words are grouped
   * as the Unicode bidi algorithm groups them: "1,000" and "12:30" are one number, "Windows 10,
   * 11" is one left-to-right run, while "12, 14" between right-to-left words are two numbers in
   * right-to-left order. Undoing the display reordering (reversing every run at level k or higher,
   * for k from 1 up) then gives the logical order.
   */
  private fun toLogicalOrder(
    units: List<Glyph>,
    line: RawLine,
    rightToLeftPage: Boolean?,
  ): List<Glyph> {
    val text = String(CharArray(units.size) { units[it].char })
    if (!hasRtl(text)) return units
    val paragraphRtl = rightToLeftPage ?: isRtl(text)
    val ordered = clusters(marksToTheirLetters(zeroWidthLettersAfterTheirPartner(units)))
    val rightToLeft = ordered.sortedByDescending { cluster -> (cluster.minOf { it.x0 } + cluster.maxOf { it.x1 }) / 2 }
    val visual = withMissingSpaces(rightToLeft, line, anywhere = paragraphRtl).asReversed()
    val visualText = StringBuilder()
    val starts = IntArray(visual.size)
    visual.forEachIndexed { i, cluster ->
      starts[i] = visualText.length
      cluster.forEach { visualText.append(it.char) }
    }
    val bidi = Bidi(visualText.toString(), if (paragraphRtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
    val clusters = visual.toMutableList()
    val levels = MutableList(visual.size) { bidi.getLevelAt(starts[it]) }
    val maxLevel = levels.maxOrNull() ?: return clusters.flatten()
    for (level in 1..maxLevel) {
      var i = 0
      while (i < clusters.size) {
        if (levels[i] < level) {
          i++
          continue
        }
        var end = i + 1
        while (end < clusters.size && levels[end] >= level) end++
        clusters.subList(i, end).reverse()
        levels.subList(i, end).reverse()
        i = end
      }
    }
    return clusters.flatten()
  }

  /**
   * Moves each run of combining marks that the PDF stores before its letter to after that letter.
   * Some writers store a Hebrew or Arabic mark first, give it the advance width and draw the
   * letter with zero width inside it; grouped in stored order, the marks would join the unit
   * before them, often a space, and leak into the next word. A run moves only when the letter
   * after it lies inside the run's horizontal span and the unit before it does not, so marks
   * stored after their letter stay where they are.
   */
  private fun marksToTheirLetters(units: List<Glyph>): List<Glyph> {
    if (units.none { isCombiningMark(it.char.code) }) return units
    val result = ArrayList<Glyph>(units.size)
    var i = 0
    while (i < units.size) {
      if (!isCombiningMark(units[i].char.code)) {
        result.add(units[i])
        i++
        continue
      }
      var end = i
      while (end < units.size && isCombiningMark(units[end].char.code)) end++
      val run = units.subList(i, end)
      val spanLeft = run.minOf { it.x0 }
      val spanRight = run.maxOf { it.x1 }
      val inside = { glyph: Glyph -> (glyph.x0 + glyph.x1) / 2f in spanLeft..spanRight }
      val before = result.lastOrNull()
      if (end < units.size && Character.isLetter(codePointAt(units, end)) && inside(units[end]) && (before == null || !inside(before))) {
        val letterEnd = end + codePointLength(units, end)
        result.addAll(units.subList(end, letterEnd))
        result.addAll(run)
        i = letterEnd
      } else {
        result.addAll(run)
        i = end
      }
    }
    return result
  }

  /**
   * Moves each run of zero-width right-to-left letters that the PDF stores before the letter it
   * forms a ligature with to after that letter. Some writers store the second letter of a
   * ligature (the alef of لا, the meem of لم) first, with zero width at the start-side edge (the
   * right edge) of the first letter, which carries the glyph; ordered by position it would come
   * out first ("ال" for "لا", "إال" for "إلا"). A run moves only when the letter after it is a
   * right-to-left letter with a width of its own whose right edge is where the run sits. The run
   * then takes that letter's left edge as its position, so it follows the letter on the page too.
   */
  private fun zeroWidthLettersAfterTheirPartner(units: List<Glyph>): List<Glyph> {
    val zeroWidth = { glyph: Glyph -> glyph.x1 - glyph.x0 <= ZERO_WIDTH_EM * glyph.size }
    val rtlLetter = { glyph: Glyph -> Character.isLetter(glyph.char) && isRtlCodePoint(glyph.char.code) }
    val result = ArrayList<Glyph>(units.size)
    var i = 0
    while (i < units.size) {
      if (!rtlLetter(units[i]) || !zeroWidth(units[i])) {
        result.add(units[i])
        i++
        continue
      }
      var end = i
      while (end < units.size && rtlLetter(units[end]) && zeroWidth(units[end]) && abs(units[end].x0 - units[i].x0) <= ZERO_WIDTH_EM * units[i].size) end++
      val partner = units.getOrNull(end)
      if (partner != null && rtlLetter(partner) && !zeroWidth(partner) && abs(partner.x1 - units[i].x0) <= ZERO_WIDTH_EM * partner.size) {
        result.add(partner)
        units.subList(i, end).forEach { result.add(it.copy(x0 = partner.x0, x1 = partner.x0)) }
        i = end + 1
      } else {
        result.addAll(units.subList(i, end))
        i = end
      }
    }
    return result
  }

  /** [anywhere] false limits added spaces to gaps beside a right-to-left cluster. */
  private fun withMissingSpaces(
    clusters: List<List<Glyph>>,
    line: RawLine,
    anywhere: Boolean,
  ): List<List<Glyph>> {
    val fontSize = line.fontSize
    if (fontSize <= 0f) return clusters
    val result = ArrayList<List<Glyph>>(clusters.size)
    for (cluster in clusters) {
      val previous = result.lastOrNull()
      val beside = anywhere || (previous != null && (isRtlCluster(previous) || isRtlCluster(cluster)))
      if (previous != null && beside && mayMissSpace(result, cluster)) {
        val gapStart = minOf(previous.maxOf { it.x1 }, cluster.maxOf { it.x1 })
        val gapEnd = maxOf(previous.minOf { it.x0 }, cluster.minOf { it.x0 })
        if (gapEnd - gapStart >= MISSING_SPACE_EM * fontSize) result.add(listOf(Glyph(' ', gapStart, gapEnd, fontSize, line.baseline)))
      }
      result.add(cluster)
    }
    return result
  }

  /**
   * A space may be missing before [next], the cluster to the left of the last one in [result],
   * unless either side is whitespace, a bracket or a detached combining mark, [next] is
   * punctuation that attaches to the word before it, or the last cluster is a hyphen attached to
   * the word before it ("ב-25" stays as it is; "סעיף 1 - כינון" gets a space on both sides).
   */
  private fun mayMissSpace(
    result: List<List<Glyph>>,
    next: List<Glyph>,
  ): Boolean {
    val previous = result.last().first().char
    val following = next.first().char
    if (previous.isWhitespace() || following.isWhitespace() || following in ATTACHED_PUNCTUATION) return false
    // Brackets may be stored mirrored in right-to-left text, so neither side of one gets a space.
    if (previous in BRACKETS || following in BRACKETS) return false
    // A mark the PDF stores apart from its letter forms a cluster of its own; it is never a word.
    if (isCombiningMark(codePointAt(result.last(), 0)) || isCombiningMark(codePointAt(next, 0))) return false
    if (previous in HYPHENS) return result.size >= 2 && result[result.size - 2].first().char.isWhitespace()
    return true
  }

  private fun isRtlCluster(cluster: List<Glyph>): Boolean = isRtlCodePoint(codePointAt(cluster, 0))

  private fun isRtlCodePoint(codePoint: Int): Boolean =
    when (Character.getDirectionality(codePoint)) {
      Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
      else -> false
    }

  /** True when [text] holds at least one strongly right-to-left character. */
  private fun hasRtl(text: String): Boolean {
    var i = 0
    while (i < text.length) {
      val codePoint = text.codePointAt(i)
      if (isRtlCodePoint(codePoint)) return true
      i += Character.charCount(codePoint)
    }
    return false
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
          composed.map { Glyph(it, x0, x1, cluster[0].size, cluster[0].baseline) }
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
}
