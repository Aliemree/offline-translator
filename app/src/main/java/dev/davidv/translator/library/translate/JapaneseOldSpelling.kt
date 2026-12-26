package dev.davidv.translator.library.translate

/**
 * Japanese written in the pre-1946 orthography, as most public-domain novels are, turned into
 * modern spelling for the translation engine. The models are trained on modern text: old kanji
 * forms (氣, 來, 學) come out untranslated and old kana spellings (行つて, 云ふ, ゐる) as
 * nonsense. Text already in modern spelling comes back unchanged.
 *
 * Steps, in order:
 * 1. Iteration marks are written out: ゝゞヽヾ repeat the kana before them (ゞヾ voiced), 〻 the
 *    character before it, and 〳〵 / 〴〵 the two characters before them (the first one voiced).
 * 2. Obsolete kana ゐゑヰヱ become いえイエ.
 * 3. Old kana spellings with a single modern reading: 云ふ/云は/云ひ/云へ (言う, 言わ, 言い, 言え),
 *    a verb ending ふ after a known verb kanji (思ふ → 思う), といふ-type いふ, しまふ, やう ([yau]), さう, ませう,
 *    でせう, だらう. A full-size つ before て or た is the small っ after a verb stem (行つて, なつた),
 *    but not where modern words spell it so (かつて, 勝つため, つたえる, 一つたりとも, いつたべる,
 *    あいつたち, みっつ, まつたけ).
 * 4. Old kanji forms become the modern ones ([TABLE], OpenCC's kyujitai table). Forms that modern
 *    text still uses in names ([NAME_FORMS]: 九龍, 胡錦濤, 渡邊) change only when the segment shows
 *    other old spelling.
 */
internal object JapaneseOldSpelling {
  private const val TABLE = "okumahane/ja_shinjitai.tsv"

  /** Old forms kept in modern names, changed only beside other old spelling. */
  private const val NAME_FORMS = "龍濤澤邊齋齊廣櫻濱瀨惠眞德彌曉"

  /** Kana with a voiced form one code point later (か → が). */
  private const val VOICEABLE = "かきくけこさしすせそたちつてとはひふへほカキクケコサシスセソタチツテトハヒフヘホ"

  private const val REPEAT_KANA = 'ゝ'
  private const val REPEAT_KANA_VOICED = 'ゞ'
  private const val REPEAT_KATAKANA = 'ヽ'
  private const val REPEAT_KATAKANA_VOICED = 'ヾ'
  private const val REPEAT_KANJI = '〻'
  private const val REPEAT_TWO = '〳'
  private const val REPEAT_TWO_VOICED = '〴'
  private const val REPEAT_TWO_END = '〵'

  /** Marks that [expandedMarks] writes out. */
  private const val MARKS = "ゝゞヽヾ〻〳〴"

  private val sayForms = Regex("云([ふはひへつ])")
  private val sayEndings = mapOf('ふ' to "う", 'は' to "わ", 'ひ' to "い", 'へ' to "え", 'つ' to "つ")

  /**
   * Kanji of verbs whose dictionary form is the kanji and う (思う, 会う), in modern and old forms.
   * After any other kanji ふ may start a word (朝ふと, "suddenly in the morning").
   */
  private const val FU_VERBS =
    "言思合会會逢違買使遣笑歌洗拾払拂従從失誘争爭願負追舞迷吸食喰酔醉縫結問請乞沿添叶揃貰囲圍伺嫌救狂" +
      "祝疑匂培繕補奪漂雇養誓弔慕憩装裝賄這構通向戦戰扱敵習倣傚謳"

  /** Verb ending ふ after one of [FU_VERBS], unless a word goes on (思ふく is not a verb form). */
  private val kanjiFu = Regex("(?<=[$FU_VERBS])ふ(?![くりぶ])")

  /** いふ of といふ, どういふ; not さいふ (wallet) or いふく (clothes). */
  private val iFu = Regex("(?<!さ)いふ(?![くぶ])")

  /**
   * Full-size つ before て or た that a verb stem ends in: after a kanji or a hiragana. Left out
   * where modern words spell it so, because the rule runs on modern text too:
   * - つ that ends a counter or a pronoun: after a kanji numeral (一つ, 幾つ), after っ (みっつ),
   *   in ひとつ, ふたつ, いくつ, ななつ, ここのつ, and in いつ, あいつ, こいつ, そいつ, どいつ. いつ
   *   after と or う (といつた, さういつて: 言った, 言って) still changes.
   * - つため (勝つため), つたえ, つたう, つたい, つたわる (伝える, 伝う, 伝わる), つたない (拙い),
   *   つたち (やつたち) and まつたけ (松茸; しまつたけれど still changes).
   */
  private val smallTsu =
    Regex(
      "(?<=[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF\\u3041-\\u3043\\u3045-\\u3062\\u3064-\\u3096]|[とう]い)" +
        "(?<![一二三四五六七八九十百千幾])(?<!ひと|ふた|いく|なな|ここの)" +
        "つ(?=て|た(?![めえういち]|わ[らりるれっ]|な[いくさ]))(?!(?<=まつ)たけ(?!れ))",
    )

  /**
   * The word かつて ("once, formerly"): at the start, after punctuation or after a particle
   * (彼はかつて, 未だかつて). After any other kana or a kanji it is a verb (ちらかつて, 掛かつて).
   */
  private val formerly = Regex("(?<![\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF\\u3041-\\u3096\\u30A1-\\u30FA])かつて|(?<=[はもがをにだとでへや])かつて")

  /**
   * やう of 様 (のやうに, 来やうとは): not in あやうい (危うい) and only before a word that follows
   * よう, so that the particle や before a word starting with う (パンやうどん) stays.
   */
  private val yau = Regex("(?<!あ)やう(?=[になとだかでがもやのけ、。」！？…]|$)")

  private val spellings =
    listOf(
      "しまふ" to "しまう",
      "ちまふ" to "ちまう",
      "ませう" to "ましょう",
      "でせう" to "でしょう",
      "だらう" to "だろう",
      "さう" to "そう",
    )

  private val table: Map<Int, Int> by lazy { loadTable() }

  /** [text] in modern spelling; see the class comment. */
  fun modernized(text: String): String {
    val kana = modernKana(expandedMarks(text))
    val codePoints = codePointsOf(kana)
    if (codePoints.none { it in table }) return kana
    val convertNames = kana != text || codePoints.any { it in table && !isNameForm(it) }
    val out = StringBuilder(kana.length)
    for (codePoint in codePoints) {
      val modern = table[codePoint]
      out.appendCodePoint(if (modern != null && (convertNames || !isNameForm(codePoint))) modern else codePoint)
    }
    return out.toString()
  }

  // String.codePoints() needs API 24; the app runs on API 23.
  private fun codePointsOf(text: String): IntArray {
    val result = IntArray(text.codePointCount(0, text.length))
    var offset = 0
    for (i in result.indices) {
      val codePoint = text.codePointAt(offset)
      result[i] = codePoint
      offset += Character.charCount(codePoint)
    }
    return result
  }

  private fun isNameForm(codePoint: Int): Boolean = codePoint <= Char.MAX_VALUE.code && codePoint.toChar() in NAME_FORMS

  private fun expandedMarks(text: String): String {
    if (text.none { it in MARKS }) return text
    val out = StringBuilder(text.length + 8)
    var i = 0
    while (i < text.length) {
      val c = text[i]
      val last = out.lastOrNull()
      when {
        (c == REPEAT_KANA || c == REPEAT_KATAKANA || c == REPEAT_KANJI) && last != null -> out.append(last)
        (c == REPEAT_KANA_VOICED || c == REPEAT_KATAKANA_VOICED) && last != null -> out.append(voiced(last))
        (c == REPEAT_TWO || c == REPEAT_TWO_VOICED) && i + 1 < text.length && text[i + 1] == REPEAT_TWO_END && out.length >= 2 -> {
          val first = out[out.length - 2]
          val second = out[out.length - 1]
          out.append(if (c == REPEAT_TWO_VOICED) voiced(first) else first).append(second)
          i++
        }
        else -> out.append(c)
      }
      i++
    }
    return out.toString()
  }

  private fun voiced(c: Char): Char = if (c in VOICEABLE) c + 1 else c

  private fun modernKana(text: String): String {
    var s = text
    if (s.any { it in "ゐゑヰヱ" }) s = s.replace('ゐ', 'い').replace('ゑ', 'え').replace('ヰ', 'イ').replace('ヱ', 'エ')
    if ('云' in s) s = sayForms.replace(s) { "言" + sayEndings.getValue(it.groupValues[1][0]) }
    for ((old, new) in spellings) s = s.replace(old, new)
    if ("やう" in s) s = yau.replace(s, "よう")
    if ('ふ' in s) {
      s = kanjiFu.replace(s, "う")
      s = iFu.replace(s, "いう")
    }
    if ('つ' in s) s = smallTsuOutsideFormerly(s)
    return s
  }

  /** [smallTsu] applied to [text], except inside a standalone かつて ([formerly]). */
  private fun smallTsuOutsideFormerly(text: String): String {
    val kept = formerly.findAll(text).map { it.range.first + 1 }.toHashSet()
    return smallTsu.replace(text) { if (it.range.first in kept) it.value else "っ" }
  }

  private fun loadTable(): Map<Int, Int> {
    val stream = JapaneseOldSpelling::class.java.classLoader?.getResourceAsStream(TABLE) ?: error("missing resource $TABLE")
    val map = HashMap<Int, Int>(2048)
    stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
      for (line in lines) {
        if (line.isEmpty() || line.startsWith("#")) continue
        val tab = line.indexOf('\t')
        map[line.codePointAt(0)] = line.codePointAt(tab + 1)
      }
    }
    return map
  }
}
