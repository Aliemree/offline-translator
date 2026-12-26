package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.RawLine
import kotlinx.serialization.Serializable

/**
 * Quality of one page's text layer in an Ottoman book. [arabicShare] is the share of letters in the
 * Arabic blocks among all letters; [badShare] the share of private use glyphs and U+FFFD among all
 * visible characters of the cleaned lines; [lexiconHit] the share of words the Ottoman lexicon
 * knows, or null without a lexicon pack. [fragmentShare] is the share of Arabic-script words made
 * of a single letter other than the conjunction "و", the mark of an earlier OCR that broke words
 * apart. [overPageImage] is true when the layer lies over a page image, so it is the output of an
 * earlier OCR rather than typeset text; [textDamaged] is true when the raw layer lost glyphs to its
 * font map (see [PageText.textDamaged]). [emptyLayer] is true when the layer holds glyphs but no
 * letter, all of them unmapped (see [OttomanTextGate.isUnmappedLayer]): such a layer cannot be
 * shown even when the book trusts its layers. [passed] is false when the layer is not to be trusted
 * and the page should be read from its image instead.
 */
@Serializable
data class GateResult(
  val arabicShare: Float,
  val badShare: Float,
  val lexiconHit: Float?,
  val passed: Boolean,
  val fragmentShare: Float = 0f,
  val overPageImage: Boolean = false,
  val textDamaged: Boolean = false,
  val emptyLayer: Boolean = false,
)

/** Decides whether the text layer of a page of an Ottoman book can be trusted. */
object OttomanTextGate {
  /** Fewest letters in the Arabic blocks, as a share of all letters. */
  const val MIN_ARABIC_SHARE = 0.70f

  /** Most private use glyphs and U+FFFD, as a share of all visible characters. */
  const val MAX_BAD_SHARE = 0.02f

  /** Fewest words the lexicon knows, as a share of all words, when a lexicon is installed. */
  const val MIN_LEXICON_HIT = 0.40f

  /** Most single-letter Arabic-script words (other than "و"), as a share of Arabic-script words. */
  const val MAX_FRAGMENT_SHARE = 0.03f

  /** Fewest Arabic-script words before [MAX_FRAGMENT_SHARE] decides, so a title page is not judged by it. */
  const val MIN_FRAGMENT_WORDS = 20

  /** Fewest Latin letters, as a share of all letters, for a layer to count as Latin text. */
  const val MIN_LATIN_SHARE = 0.50f

  private const val REPLACEMENT_CHARACTER = 0xFFFD
  private const val WAW = 0x0648
  private val WORD_SEPARATORS = Regex("[\\s\\u00A0\\u2000-\\u200A\\u202F\\u205F\\u3000]+")

  /**
   * Measures the body and furniture lines of [page]. [overPageImage] is true when the text layer
   * lies over an image covering the page (a scan with a hidden OCR layer); such a layer never
   * passes, because old OCR of Arabic script is mostly valid letters in wrong words, which no
   * letter count can tell from typeset text. [lexiconHitRate] gets the page's words, with
   * punctuation trimmed from both ends, and returns the share it knows; null when no lexicon pack
   * is installed, so the lexicon then decides nothing. A NaN share is taken as 0 and any other share
   * is held to 0..1. A page without letters never passes.
   */
  fun check(
    page: PageText,
    overPageImage: Boolean,
    lexiconHitRate: ((List<String>) -> Float)?,
  ): GateResult {
    var letters = 0
    var arabic = 0
    var visible = 0
    var bad = 0
    val texts = (page.lines + page.furniture).map { it.text }
    for (text in texts) {
      var i = 0
      while (i < text.length) {
        val codePoint = text.codePointAt(i)
        i += Character.charCount(codePoint)
        if (Character.isWhitespace(codePoint)) continue
        visible++
        if (codePoint == REPLACEMENT_CHARACTER || Character.getType(codePoint) == Character.PRIVATE_USE.toInt()) bad++
        if (Character.isLetter(codePoint)) {
          letters++
          if (isArabicBlock(codePoint)) arabic++
        }
      }
    }
    val words = wordsOf(texts)
    val arabicWords = words.filter { word -> letterCodePoints(word).any { isArabicBlock(it) } }
    val fragments = arabicWords.count { word -> letterCodePoints(word).let { it.size == 1 && it[0] != WAW } }
    val arabicShare = if (letters == 0) 0f else arabic.toFloat() / letters
    val badShare = if (visible == 0) 0f else bad.toFloat() / visible
    val fragmentShare = if (arabicWords.isEmpty()) 0f else fragments.toFloat() / arabicWords.size
    // A share is stored with the page text, and JSON cannot hold NaN: NaN counts as no hit, any
    // other value is held to 0..1.
    val lexiconHit = lexiconHitRate?.invoke(words)?.let { if (it.isNaN()) 0f else it.coerceIn(0f, 1f) }
    val passed =
      letters > 0 &&
        !overPageImage &&
        !page.textDamaged &&
        arabicShare >= MIN_ARABIC_SHARE &&
        badShare <= MAX_BAD_SHARE &&
        (arabicWords.size < MIN_FRAGMENT_WORDS || fragmentShare <= MAX_FRAGMENT_SHARE) &&
        (lexiconHit == null || lexiconHit >= MIN_LEXICON_HIT)
    return GateResult(arabicShare, badShare, lexiconHit, passed, fragmentShare, overPageImage, page.textDamaged)
  }

  /** Fewest unmapped glyphs for [isUnmappedLayer], so a stray ornament never makes a page unreadable. */
  const val MIN_UNMAPPED_GLYPHS = 4

  /**
   * Fewest different unmapped glyphs for [isUnmappedLayer]. Lost letters take many forms even in a
   * short title; an ornament frame or rule repeats one or two glyphs.
   */
  const val MIN_UNMAPPED_KINDS = 4

  /**
   * True when the raw text layer [lines] holds no letter but at least [MIN_UNMAPPED_GLYPHS] glyphs
   * of at least [MIN_UNMAPPED_KINDS] kinds that map to no character (private use characters and
   * U+FFFD), and these are at least half of its visible characters: a font map that moved every
   * letter out of Unicode. Text cleanup leaves such a page without letters, so it would otherwise
   * read as an empty page. Every glyph without a Unicode value is U+FFFD in the text; its kinds are
   * the distinct source glyph ids [unmappedGlyphIds] of these lines (see [RawLine.unmappedGlyphs]),
   * or one kind when the extractor gave none.
   */
  fun isUnmappedLayer(
    lines: List<String>,
    unmappedGlyphIds: Collection<Int> = emptyList(),
  ): Boolean {
    var visible = 0
    var bad = 0
    val kinds = HashSet<Int>()
    for (text in lines) {
      var i = 0
      while (i < text.length) {
        val codePoint = text.codePointAt(i)
        i += Character.charCount(codePoint)
        if (Character.isWhitespace(codePoint)) continue
        if (Character.isLetter(codePoint)) return false
        visible++
        if (codePoint == REPLACEMENT_CHARACTER || Character.getType(codePoint) == Character.PRIVATE_USE.toInt()) {
          bad++
          kinds += codePoint
        }
      }
    }
    val glyphKinds =
      if (REPLACEMENT_CHARACTER in kinds && unmappedGlyphIds.isNotEmpty()) {
        kinds.size - 1 + unmappedGlyphIds.toSet().size
      } else {
        kinds.size
      }
    return bad >= MIN_UNMAPPED_GLYPHS && glyphKinds >= MIN_UNMAPPED_KINDS && 2 * bad >= visible
  }

  /** The gate result of a layer for which [isUnmappedLayer] is true. */
  fun unmapped(overPageImage: Boolean): GateResult =
    GateResult(
      arabicShare = 0f,
      badShare = 1f,
      lexiconHit = null,
      passed = false,
      overPageImage = overPageImage,
      textDamaged = true,
      emptyLayer = true,
    )

  /**
   * True when [page] is a typeset Latin-script page of an Ottoman book (a modern preface, a
   * transcription, a page of Latin notes): its layer is not over a page image, its font map lost
   * no glyphs, at least [MIN_LATIN_SHARE] of its letters are Latin, at most [MAX_BAD_SHARE] of its
   * characters are unreadable and its words read as Latin-script text ([isLatinText]) spelt as a
   * Latin-script language spells its words ([LatinSpelling.isPlausible]). Such a layer
   * is the page's own text; the Arabic-script recognizer would only read it as nonsense in Arabic
   * letters. Latin letters are those of [isTextLatin]: the other letters of the Latin-1 block
   * ("Ç í á å Ó") are what Arabic text set in a pre-Unicode Arabic font turns into, so they never
   * make a page Latin.
   */
  fun isLatinLayer(
    page: PageText,
    overPageImage: Boolean,
  ): Boolean {
    if (overPageImage || page.textDamaged) return false
    var letters = 0
    var latin = 0
    var visible = 0
    var bad = 0
    for (text in (page.lines + page.furniture).map { it.text }) {
      var i = 0
      while (i < text.length) {
        val codePoint = text.codePointAt(i)
        i += Character.charCount(codePoint)
        if (Character.isWhitespace(codePoint)) continue
        visible++
        if (codePoint == REPLACEMENT_CHARACTER || Character.getType(codePoint) == Character.PRIVATE_USE.toInt()) bad++
        if (Character.isLetter(codePoint)) {
          letters++
          if (isTextLatin(codePoint)) latin++
        }
      }
    }
    val words = wordsOf((page.lines + page.furniture).map { it.text })
    return letters > 0 &&
      latin >= MIN_LATIN_SHARE * letters &&
      bad <= MAX_BAD_SHARE * visible &&
      isLatinText(words) &&
      LatinSpelling.isPlausible(words)
  }

  /** Fewest Latin words, as a share of the words of two or more letters, for [isLatinText]. */
  const val MIN_LATIN_WORD_SHARE = 0.60f

  /** Fewest vowels, as a share of the letters of the Latin words, for [isLatinText]. */
  const val MIN_VOWEL_SHARE = 0.28f

  /** Most vowels, as a share of the letters of the Latin words, for [isLatinText]. */
  const val MAX_VOWEL_SHARE = 0.62f

  /** Most Latin words without a vowel, as a share of the Latin words. */
  const val MAX_VOWELLESS_SHARE = 0.30f

  /** Most Latin words with a capital after a small letter ("lAn"), as a share of the Latin words. */
  const val MAX_CASE_BREAK_SHARE = 0.10f

  /** Most Latin words with [CONSONANT_RUN] consonants in a row, as a share of the Latin words. */
  const val MAX_CONSONANT_RUN_SHARE = 0.15f

  /** Consonants in a row that a word of Latin-script prose seldom holds. */
  const val CONSONANT_RUN = 5

  /**
   * True when [words] read as text in a Latin-script language rather than as the character codes
   * of an Arabic font without a Unicode map, which extract as Latin letters too ("lAn lwlmdgndn",
   * "Ë«œ«"). A Latin word has two or more letters, all of [isTextLatin] or modifier letters ("ʿ"),
   * and only apostrophes, hyphens, dots and combining marks between them. At least
   * [MIN_LATIN_WORD_SHARE] of the words must be Latin words, and these must hold vowels as
   * Turkish, English, French or German prose does, measured on the words that are no
   * abbreviation ([isAbbreviation]): [MIN_VOWEL_SHARE] to [MAX_VOWEL_SHARE] of their
   * letters, at most [MAX_VOWELLESS_SHARE] of the words without one, at most
   * [MAX_CASE_BREAK_SHARE] with a capital inside and at most [MAX_CONSONANT_RUN_SHARE] with a run
   * of [CONSONANT_RUN] consonants outside a compound ([COMPOUND_LETTERS]). A corpus of Turkish,
   * English, German, French, Dutch, Polish and Italian pages, bibliographies full of abbreviations
   * among them, passes; legacy-font codes of typeset Ottoman pages fail.
   */
  fun isLatinText(words: List<String>): Boolean {
    val candidates = words.filter { word -> letterCodePoints(word).size >= 2 }
    val latin = candidates.filter(::isLatinWord)
    if (latin.isEmpty() || latin.size < MIN_LATIN_WORD_SHARE * candidates.size) return false
    // Abbreviations ("bkz.", "TDV", "nr") are spelt without vowels or in capitals in any Latin
    // text, so only the longer words show whether the page is prose; a page of abbreviations only
    // is measured on all its words.
    val prose = latin.filterNot(::isAbbreviation).ifEmpty { latin }
    val latinWords = prose.map { word -> letterCodePoints(word).filter(::isTextLatin) }
    val letters = latinWords.sumOf { it.size }
    val vowels = latinWords.sumOf { word -> word.count(::isVowel) }
    val vowelless = latinWords.count { word -> word.none(::isVowel) }
    val caseBreaks =
      latinWords.count { word -> word.zipWithNext().any { (a, b) -> Character.isLowerCase(a) && Character.isUpperCase(b) } }
    val consonantRuns =
      latinWords.count { word ->
        if (word.size >= COMPOUND_LETTERS) return@count false
        var run = 0
        word.any { letter ->
          run = if (isVowel(letter)) 0 else run + 1
          run >= CONSONANT_RUN
        }
      }
    val n = latinWords.size.toFloat()
    return vowels >= MIN_VOWEL_SHARE * letters &&
      vowels <= MAX_VOWEL_SHARE * letters &&
      vowelless <= MAX_VOWELLESS_SHARE * n &&
      caseBreaks <= MAX_CASE_BREAK_SHARE * n &&
      consonantRuns <= MAX_CONSONANT_RUN_SHARE * n
  }

  /** Letters at most of a word that [isLatinText] reads as a possible abbreviation. */
  const val ABBREVIATION_LETTERS = 3

  /**
   * True when [word] may be an abbreviation: it holds a dot ("a.g.e"; a dot at the end is cut off
   * with the punctuation) or has at most [ABBREVIATION_LETTERS] letters.
   */
  private fun isAbbreviation(word: String): Boolean = '.' in word || letterCodePoints(word).size <= ABBREVIATION_LETTERS

  /**
   * Letters at least of a word that [isLatinText] reads as a compound ("Angstschweiß"), whose
   * joints may put [CONSONANT_RUN] consonants in a row.
   */
  const val COMPOUND_LETTERS = 12

  /** True when every letter of [word] is Latin or a modifier letter and it holds no other symbol than [LATIN_WORD_JOINERS]. */
  private fun isLatinWord(word: String): Boolean {
    var i = 0
    while (i < word.length) {
      val codePoint = word.codePointAt(i)
      i += Character.charCount(codePoint)
      val type = Character.getType(codePoint)
      val fits =
        when {
          Character.isLetter(codePoint) -> isTextLatin(codePoint) || type == Character.MODIFIER_LETTER.toInt()
          else -> codePoint in LATIN_WORD_JOINERS || type == Character.NON_SPACING_MARK.toInt()
        }
      if (!fits) return false
    }
    return true
  }

  private val LATIN_WORD_JOINERS: Set<Int> = "-'’‘.".map { it.code }.toSet()

  /** Vowels of Turkish, of the transcription of Ottoman and of the western languages of [isTextLatin]. */
  private val VOWELS: Set<Int> = "aeiouAEIOUıİöÖüÜâÂîÎûÛāĀīĪūŪēĒōŌ".map { it.code }.toSet()

  private fun isVowel(codePoint: Int): Boolean = codePoint in VOWELS

  /**
   * True when the letters of [page] are mostly ([MIN_ARABIC_SHARE]) of the Arabic blocks: a layer
   * in the book's own script, such as the Ottoman recognizer's reading of a scan.
   */
  fun isArabicScriptLayer(page: PageText): Boolean {
    var letters = 0
    var arabic = 0
    for (text in (page.lines + page.furniture).map { it.text }) {
      for (codePoint in letterCodePoints(text)) {
        letters++
        if (isArabicBlock(codePoint)) arabic++
      }
    }
    return letters > 0 && arabic >= MIN_ARABIC_SHARE * letters
  }

  /**
   * ASCII letters, the Turkish and transcription letters of the Latin-1 block, Latin Extended-A
   * (ğ ı ş ā ī ū) and Latin Extended Additional (ḥ ṣ ṭ ḳ): the letters of Turkish and of the
   * scholarly transcription of Ottoman.
   */
  private fun isTextLatin(codePoint: Int): Boolean =
    codePoint in 'a'.code..'z'.code ||
      codePoint in 'A'.code..'Z'.code ||
      codePoint in LATIN_1_TEXT_LETTERS ||
      codePoint in 0x0100..0x017F ||
      codePoint in 0x1E00..0x1EFF

  private val LATIN_1_TEXT_LETTERS: Set<Int> = "çöüâîûÇÖÜÂÎÛ".map { it.code }.toSet()

  /** Words split at any space character, without leading or trailing punctuation; empty ones are dropped. */
  private fun wordsOf(texts: List<String>): List<String> =
    texts.flatMap { text -> text.split(WORD_SEPARATORS) }
      .map { word -> word.trim { !Character.isLetterOrDigit(it) && Character.getType(it) != Character.NON_SPACING_MARK.toInt() } }
      .filter { it.isNotEmpty() }

  private fun letterCodePoints(word: String): List<Int> {
    val result = ArrayList<Int>(word.length)
    var i = 0
    while (i < word.length) {
      val codePoint = word.codePointAt(i)
      i += Character.charCount(codePoint)
      if (Character.isLetter(codePoint)) result.add(codePoint)
    }
    return result
  }

  /** Arabic, Arabic Supplement, Arabic Extended-A/B and both presentation form blocks. */
  private fun isArabicBlock(codePoint: Int): Boolean =
    codePoint in 0x0600..0x06FF ||
      codePoint in 0x0750..0x077F ||
      codePoint in 0x0870..0x08FF ||
      codePoint in 0xFB50..0xFDFF ||
      codePoint in 0xFE70..0xFEFF
}
