package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.UnicodeScripts
import java.text.Normalizer
import java.util.Locale

/**
 * Tells words spelt in a Latin-script language from Latin letters that only stand for the letters
 * of another script. A legacy Arabic font may key ا, و, ه and ی on the Latin vowels and the other
 * letters on Turkish consonants ("aitdklrndn mnhis"): such words hold vowels in Latin proportions,
 * but the short vowels the Arabic script leaves out turn into consonant clusters at the edges of
 * words that Turkish, the scholarly transcription of Ottoman and the western European languages
 * never write. A word is implausible when it starts with a consonant cluster not in [ONSETS] or
 * ends with one not in [CODAS]; clusters inside a word are not judged, as compounds join any two.
 *
 * Measured on pages split in two halves: the thresholds come from the first half (Turkish,
 * transcribed Ottoman, English, French and German books against the phonetic codes of 15 typeset
 * Ottoman pages) and hold on the second (other books of these languages, Spanish, Italian,
 * Portuguese and Dutch, and 15 Ottoman pages of other books). Polish and other languages with
 * richer clusters read as implausible.
 */
object LatinSpelling {
  /** Most implausible words, as a share of the judged words, of a page of Latin-script text. */
  const val MAX_IMPLAUSIBLE_SHARE = 0.10f

  /** Implausible words a page may hold whatever its length: a foreign name or a broken word. */
  const val TOLERATED_IMPLAUSIBLE = 1

  /** Fewest letters of a judged word; shorter words may be abbreviations. */
  const val MIN_LETTERS = 4

  /**
   * True when [words] are spelt as Latin-script text: at most [TOLERATED_IMPLAUSIBLE] or at most
   * [MAX_IMPLAUSIBLE_SHARE] of the judged words ([judged]) are implausible ([isImplausible]).
   */
  fun isPlausible(words: List<String>): Boolean {
    val judged = judged(words)
    val implausible = judged.count(::isImplausible)
    return implausible <= TOLERATED_IMPLAUSIBLE || implausible <= MAX_IMPLAUSIBLE_SHARE * judged.size
  }

  /** Share of the judged words ([judged]) of [words] that are implausible; 0 without a judged word. */
  fun implausibleShare(words: List<String>): Float {
    val judged = judged(words)
    return if (judged.isEmpty()) 0f else judged.count(::isImplausible).toFloat() / judged.size
  }

  /**
   * The words whose spelling tells the language: [MIN_LETTERS] or more letters, all of the Latin
   * script or modifier letters ("ʿ"), no dot inside ("a.g.e") and not a Roman numeral. On a page
   * with small letters, words in capitals only are acronyms ("TBMM") or headings and are left out.
   */
  private fun judged(words: List<String>): List<String> {
    val candidates =
      words.filter { word ->
        val letters = letterCodePoints(word)
        letters.size >= MIN_LETTERS &&
          '.' !in word &&
          letters.all { isLatinScript(it) || Character.getType(it) == Character.MODIFIER_LETTER.toInt() } &&
          !letters.all { it in ROMAN_NUMERALS }
      }
    val mixedCase = candidates.filter { word -> word.any(Char::isLowerCase) }
    return mixedCase.ifEmpty { candidates }
  }

  /**
   * True when [word] starts with two or more consonants not in [ONSETS] or ends with two or more
   * consonants not in [CODAS]. Letters are compared in small letters without diacritics ("ḥ" as
   * "h", "ş" as "s", "ı" as "i"); "y" is a vowel except as the first letter.
   */
  internal fun isImplausible(word: String): Boolean {
    val letters = folded(word)
    val n = letters.length

    fun isVowel(i: Int): Boolean = letters[i] in VOWELS || (letters[i] == 'y' && i > 0)
    var i = 0
    while (i < n) {
      if (isVowel(i)) {
        i++
        continue
      }
      var j = i
      while (j < n && !isVowel(j)) j++
      if (j - i >= 2) {
        val cluster = letters.substring(i, j)
        if (i == 0 && cluster !in ONSETS) return true
        if (i > 0 && j == n && cluster !in CODAS) return true
      }
      i = j
    }
    return false
  }

  /** The letters of [word] in small letters, without diacritics and modifier letters. */
  private fun folded(word: String): String {
    val lower =
      word.lowercase(Locale.ROOT)
        .replace("ß", "ss")
        .replace("œ", "oe")
        .replace("æ", "ae")
        .replace('ø', 'o')
        .replace('ı', 'i')
    val decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD)
    val result = StringBuilder(decomposed.length)
    var i = 0
    while (i < decomposed.length) {
      val codePoint = decomposed.codePointAt(i)
      i += Character.charCount(codePoint)
      if (Character.isLetter(codePoint) && Character.getType(codePoint) != Character.MODIFIER_LETTER.toInt()) {
        result.appendCodePoint(codePoint)
      }
    }
    return result.toString()
  }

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

  private fun isLatinScript(codePoint: Int): Boolean = UnicodeScripts.of(codePoint) == UnicodeScripts.Script.LATIN

  private const val VOWELS = "aeiou"

  private val ROMAN_NUMERALS: Set<Int> = "IVXLCDM".map { it.code }.toSet()

  /**
   * Consonant clusters that start words of English, French, German, Dutch, Italian or Spanish, of
   * Turkish loanwords ("tren", "spor") and of transcription ("kh", "dh", "gh").
   */
  val ONSETS: Set<String> =
    (
      "bl br ch chl chr cl cr dh dr dw fl fr gh gl gn gr kh kl kn kr kw ph phl phr pl pr ps pn pf pfl pfr qu " +
        "sb sc sch schl schm schn schr schw scr sd sf sg sh shr sk sl sm sn sp sph spl spr sq st str sv sw sz " +
        "th thr tr ts tsch tw vl vr wh wr zw"
    ).split(' ').toSet()

  /**
   * Consonant clusters that end words of English, French, German or Turkish ("strength", "Angst",
   * "Türk"), and the two-consonant ends of Arabic loanwords in Turkish and in the transcription of
   * Ottoman ("ilm", "hükm", "nakl", "şerh"). The Turkish suffix shapes that the Arabic script
   * writes without their vowel ("-dr" of "-dır", "-lr" of "-lar", "-dn" of "-dan", "-mk" of "-mek")
   * are left out.
   */
  val CODAS: Set<String> =
    (
      "bst bt bz ch chs chst cht chts ck cks ckt ct cts dd ds dt ff fs ft fth gd gg gh ght ghts gn gs gst gt " +
        "hl hls hlst hlt hm hn hnt hr hrt hs hst ht kk ks kt lb lbst lc lch ld lds lf lgt lk lks ll lls llst llt " +
        "lm lms ln lp lph lps ls lst lt lts lv mb mbs mm mmt mn mp mpf mpft mph mps mpt ms nc nch ncs nct nd nds " +
        "nft ng ngs ngst ngt ngth ngts nk nks nkst nkt nn nns nnst nnt ns nsch nst nt nth nths nts nx nz nzt pf " +
        "pfs pft ph pps ps pt pths rb rbs rbt rc rch rchs rcht rd rds rf rg rgs rh rk rks rl rld rm rms rmth rn " +
        "rns rp rps rr rrn rrt rs rsch rsh rst rt rth rts rv rz rzt sch sh sk sks sm sp ss sst st sts tch th ts " +
        "tsch tt tts tz tzt wd wl wn ws wth xt dnt ldnt snt " +
        "bd bh br bs cr dk dl fk fl fr fz gv hd hz kd kh kl km kr lh lz md ml mr mt mz nf rz sb sd sf sl sn sr " +
        "tf tk tm vc vk vl vm vr zb zf zl zm zr"
    ).split(' ').toSet()
}
