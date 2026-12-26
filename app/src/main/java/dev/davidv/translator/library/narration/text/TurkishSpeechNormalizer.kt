package dev.davidv.translator.library.narration.text

import java.util.Locale

/**
 * Rewrites one Turkish sentence so a speech voice reads abbreviations, Roman numerals, dates,
 * times, currency, percentages, units and numbers as words, and never names a typographic mark or
 * a foreign letter in English.
 *
 * Every rule fires only in an unambiguous context; text no rule is sure about is returned as it
 * was. Letter words are never removed: only digits, symbols and table entries (abbreviations,
 * units, currency codes, Roman numerals) are replaced, and letters outside Turkish become their
 * closest Latin spelling. The output contains no rewritable token, so normalising twice gives the
 * same text.
 */
object TurkishSpeechNormalizer {
  private val tr = Locale("tr")

  // A number token is a maximal run of digits with inner '.' or ',' groups. It is not a number to
  // speak when it touches a letter ("A4", "5G", "COVID-19") or belongs to a "/" or ":" group that
  // the date and time rules rejected ("32/10/1923", "25:70").
  private const val NUM = """\d+(?:[.,]\d+)*"""
  private const val BEFORE = """(?<![\p{L}\p{N}]|\p{N}[.,:/]|\p{L}[-–/.])"""
  private const val BEFORE_NOT_RANGE = """(?<![\p{L}\p{N}]|\p{N}[.,:/\-–]|\p{L}[-–/.])"""
  private const val AFTER = """(?![\p{L}\p{N}]|[.,:/]\p{N})"""
  private const val AFTER_NOT_RANGE = """(?![\p{L}\p{N}]|[.,:/\-–]\p{N})"""
  private const val SUFFIX = """(?:['’](\p{L}+))?"""
  private const val AMOUNT = """$BEFORE_NOT_RANGE($NUM)(?:[-–]($NUM))?$AFTER_NOT_RANGE"""

  private val multiSpace = Regex("""\s{2,}""")

  // Context rules look one space ahead ("s. 45"); collapsing first keeps the second pass equal.
  private val horizontalSpace = Regex("""[ \t]{2,}""")
  private val plainDigits = Regex("""\d+""")
  private val groupedDigits = Regex("""\d{1,3}(?:\.\d{3})+""")
  private val liraWithKurus = Regex("""(\d{1,3}(?:\.\d{3})+|\d+),(\d{2})""")
  private val closers = ")]\"”»’'"

  private val steps: List<(String) -> String> =
    listOf(
      ::operators,
      ::symbols,
      ::abbreviations,
      ::romanNumerals,
      ::codesAndSigns,
      ::datesAndTimes,
      ::currencyPercentUnits,
      ::suffixedNumbers,
      ::ordinals,
      ::ranges,
      ::remainingNumbers,
    )

  private val circumflex = mapOf('â' to 'a', 'î' to 'i', 'û' to 'u', 'Â' to 'A', 'Î' to 'İ', 'Û' to 'U')

  /**
   * [text] with â, î and û (and their capitals) written as a, i and u. The Latin-letter reading of
   * an Ottoman book marks long vowels this way; a Turkish voice may read the marked letter as
   * another sound, so the folding is for speech only and the page keeps its spelling. Î is the
   * capital of î, so it becomes the dotted İ ("Îmân" → "İman").
   */
  fun foldCircumflex(text: String): String {
    if (text.none { it in circumflex }) return text
    return buildString(text.length) { for (c in text) append(circumflex[c] ?: c) }
  }

  fun normalize(sentence: String): String {
    if (sentence.isEmpty()) return sentence
    var text = horizontalSpace.replace(sentence, " ")
    for (step in steps) {
      // A rule that fails on unexpected input leaves the text as the previous rule produced it.
      text =
        try {
          step(text)
        } catch (e: RuntimeException) {
          text
        }
    }
    return multiSpace.replace(text, " ")
  }

  // ---- Abbreviations --------------------------------------------------------------------------

  private enum class Context { TITLE, ALWAYS, NOT_BEFORE_CAPITAL, BEFORE_NUMBER }

  private class Abbreviation(
    val expansion: String,
    val context: Context,
  )

  /**
   * Each entry carries its own output case. A lowercase key written with a capital first letter
   * ("Örn.") gives the expansion with a capital first letter.
   */
  private val abbreviationTable =
    mapOf(
      "Dr." to Abbreviation("Doktor", Context.TITLE),
      "Prof." to Abbreviation("Profesör", Context.TITLE),
      "Doç." to Abbreviation("Doçent", Context.TITLE),
      "Hz." to Abbreviation("Hazreti", Context.TITLE),
      "vb." to Abbreviation("ve benzeri", Context.ALWAYS),
      "vs." to Abbreviation("vesaire", Context.NOT_BEFORE_CAPITAL),
      "bkz." to Abbreviation("bakınız", Context.ALWAYS),
      "örn." to Abbreviation("örneğin", Context.ALWAYS),
      "yy." to Abbreviation("yüzyıl", Context.ALWAYS),
      "T.C." to Abbreviation("Türkiye Cumhuriyeti", Context.ALWAYS),
      "M.Ö." to Abbreviation("milattan önce", Context.ALWAYS),
      "M.S." to Abbreviation("milattan sonra", Context.BEFORE_NUMBER),
      "s." to Abbreviation("sayfa", Context.BEFORE_NUMBER),
      "No." to Abbreviation("numara", Context.BEFORE_NUMBER),
    )

  private val abbreviationChunk = Regex("""(?<![\p{L}\p{N}.'’])((?:\p{L}+\.)+)$SUFFIX""")
  private val chunkPiece = Regex("""\p{L}+\.""")
  private val capitalWordAhead = Regex("""\s+\p{Lu}""")
  private val numberAhead = Regex("""\s?\d""")

  internal fun abbreviations(s: String): String =
    rewrite(s, abbreviationChunk) { m -> expandChunk(s, m)?.let { Edit(m.range.last + 1, it) } }

  private fun expandChunk(
    s: String,
    m: MatchResult,
  ): String? {
    val chunk = m.groupValues[1]
    val chunkEnd = m.range.first + chunk.length
    val suffix = m.groups[2]?.value
    val pieces = chunkPiece.findAll(chunk).map { it.value }.toList()
    val parts = ArrayList<Pair<String, Abbreviation>>()
    var i = 0
    while (i < pieces.size) {
      val pair = if (i + 1 < pieces.size) lookupAbbreviation(pieces[i] + pieces[i + 1]) else null
      if (pair != null) {
        parts.add(pair)
        i += 2
      } else {
        parts.add(lookupAbbreviation(pieces[i]) ?: return null)
        i += 1
      }
    }
    val next = s.getOrNull(chunkEnd)
    if (suffix == null && next != null && next.isLetter()) return null
    val digitNext = suffix == null && next != null && next.isDigit()
    for ((index, part) in parts.withIndex()) {
      val last = index == parts.lastIndex
      val ok =
        when (part.second.context) {
          Context.TITLE -> !last || suffix != null || capitalWordAhead.matchesAt(s, chunkEnd)
          Context.ALWAYS -> !digitNext || !last
          Context.NOT_BEFORE_CAPITAL -> last && !digitNext && !capitalWordAhead.matchesAt(s, chunkEnd)
          Context.BEFORE_NUMBER -> last && suffix == null && numberAhead.matchesAt(s, chunkEnd)
        }
      if (!ok) return null
    }
    val spoken = parts.joinToString(" ") { it.first }
    return when {
      suffix != null -> spoken + suffix
      digitNext -> "$spoken "
      s.substring(chunkEnd).all { it.isWhitespace() || it in closers } -> "$spoken."
      else -> spoken
    }
  }

  private fun lookupAbbreviation(piece: String): Pair<String, Abbreviation>? {
    abbreviationTable[piece]?.let { return it.expansion to it }
    if (!piece[0].isUpperCase()) return null
    val entry = abbreviationTable[piece.substring(0, 1).lowercase(tr) + piece.substring(1)] ?: return null
    return capitalize(entry.expansion) to entry
  }

  // ---- Roman numerals -------------------------------------------------------------------------

  private val romanToken = Regex("""(?<![\p{L}\p{N}.'’\-–])[IVXLCDM]+(?![\p{L}\p{N}])""")
  private val strictRoman = Regex("M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")
  private val romanDigits = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)

  /** Words after a numeral that make it an ordinal: century, chapter, volume (any inflection). */
  private val ordinalContextWords = listOf("yüzyıl", "bölüm", "cilt", "cild")

  /** Words before a numeral that make it a cardinal label ("Bölüm IV" = chapter four). */
  private val divisionWords = setOf("bölüm", "cilt", "kısım")

  /**
   * Titles that precede a ruler's regnal number. Only after one of these is a single letter
   * ("Sultan V. Mehmet") a numeral; otherwise "V. Hugo" or "M. Kemal" are name initials.
   */
  private val rulerTitles =
    setOf(
      "sultan", "kral", "kraliçe", "papa", "şah", "han", "imparator", "imparatoriçe", "çar",
      "çariçe", "halife", "prens", "prenses", "dük", "kont", "louis", "henry",
    )

  /**
   * Generic phrases that make a single I, V or X followed by "." an ordinal ("I. Dünya Savaşı",
   * "V. Ordu"). Each entry lists word prefixes that must start the following words, so that
   * inflected forms ("Savaşları", "Kitabı") match.
   */
  private val ordinalPhrases =
    listOf(
      listOf("dünya", "savaş"), listOf("meşrutiyet"), listOf("ordu"), listOf("kolordu"), listOf("tümen"),
      listOf("dönem"), listOf("kısım"), listOf("kısm"), listOf("kitap"), listOf("kitab"), listOf("cilt"),
      listOf("cild"), listOf("bölüm"), listOf("perde"), listOf("sınıf"), listOf("derece"), listOf("haçlı"),
    )

  /**
   * Words the later number rules produce: a number word ("on", "eksi") alone or with a case,
   * plural or ordinal ending ("beşte", "onu", "ikinci", "doksanlarda"). A numeral followed by such
   * a word is not converted, because the same numeral before the digits ("XIX. 12") is not
   * converted either. Other words that merely start like a number ("Birlik", "Onur") still count.
   */
  private val numberWords =
    setOf(
      "sıfır", "bir", "iki", "üç", "dört", "dörd", "beş", "altı", "yedi", "sekiz", "dokuz", "on",
      "yirmi", "otuz", "kırk", "elli", "altmış", "yetmiş", "seksen", "doksan", "yüz", "bin",
      "milyon", "milyar", "trilyon", "katrilyon",
    )
  private val numberWordEnding =
    Regex(
      "(?:y?[ıiuü]|y?[ae]|n?[ıiuü]n|[dt][ae]|[dt][ae]n|[dt][ae]ki|n[ae]|n[dt][ae]|n[dt][ae]n|" +
        "s[ıiuü]|s[ıiuü]n[ae]|y?l[ae]|l[ıiuü]|n?[ıiuü]?nc[ıiuü]|" +
        "l[ae]r(?:[ıiuü]|[ıiuü]n|[dt][ae]|[dt][ae]n|[dt][ae]ki|[ae])?)?",
    )

  private fun isNumberWord(lower: String): Boolean =
    lower == "eksi" ||
      numberWords.any { lower.startsWith(it) && numberWordEnding.matches(lower.substring(it.length)) }

  /** A list separator (", ", " ve ", " ile ", ", ve ") followed by the next numeral of the list. */
  private val romanListNext = Regex("""(?:,\s*(?:(?:ve|ile)\s+)?|\s+(?:ve|ile)\s+)([IVXLCDM]+)(?![\p{L}\p{N}])""")
  private val digitListNext = Regex("""(?:,\s*(?:(?:ve|ile)\s+)?|\s+(?:ve|ile)\s+)(\d+(?:\.\d{3})*)\.(?=,?\s)""")
  private const val MAX_LIST_ITEMS = 12

  internal fun romanNumerals(s: String): String = rewrite(s, romanToken) { m -> romanEdit(s, m) }

  private fun romanEdit(
    s: String,
    m: MatchResult,
  ): Edit? {
    val token = m.value
    val end = m.range.last + 1
    val value = romanValue(token) ?: return null
    if (token.length == 1 && token[0] !in "IVX") return null
    val previous = previousWord(s, m.range.first)?.lowercase(tr)
    if (previous in divisionWords) {
      val spoken = TurkishNumberSpeller.cardinal(value.toLong())
      val suffix = suffixAt(s, end) ?: return Edit(end, spoken)
      return Edit(suffix.range.last + 1, TurkishNumberSpeller.withSuffix(spoken, suffix.groupValues[1]))
    }
    val capital = romanOrdinalCase(s, token, end, previous, 0) ?: return null
    val spoken = TurkishNumberSpeller.ordinal(value.toLong())
    return Edit(if (s.getOrNull(end) == '.') end + 1 else end, if (capital) capitalize(spoken) else spoken)
  }

  /**
   * Null when the numeral [token] ending at [end] is not an ordinal; otherwise whether its ordinal
   * starts with a capital. A numeral followed by a list separator and another numeral ("I. ve II.
   * Dünya Savaşları") takes the decision of the last numeral in the list.
   */
  private fun romanOrdinalCase(
    s: String,
    token: String,
    end: Int,
    previous: String?,
    depth: Int,
  ): Boolean? {
    if (token.length == 1 && token[0] !in "IVX") return null
    val dot = s.getOrNull(end) == '.'
    if (dot && depth < MAX_LIST_ITEMS && end + 1 < s.length) {
      val next = romanListNext.matchAt(s, end + 1)
      if (next != null && romanValue(next.groupValues[1]) != null) {
        val nextEnd = next.groups[1]!!.range.last + 1
        return romanOrdinalCase(s, next.groupValues[1], nextEnd, null, depth + 1)
      }
    }
    var p = if (dot) end + 1 else end
    val spaceStart = p
    while (p < s.length && s[p].isWhitespace()) p++
    if (p == spaceStart) return null
    val wordStart = p
    while (p < s.length && s[p].isLetter()) p++
    if (p == wordStart) return null
    val word = s.substring(wordStart, p)
    val lower = word.lowercase(tr)
    val ordinal =
      when {
        ordinalContextWords.any { lower.startsWith(it) } -> true
        lower == "yy" && s.getOrNull(p) == '.' -> true
        !dot -> false
        isNumberWord(lower) -> false
        token.length > 1 -> true
        followsPhrase(s, wordStart) -> true
        else -> previous in rulerTitles && word[0].isUpperCase()
      }
    return if (ordinal) word[0].isUpperCase() else null
  }

  private fun followsPhrase(
    s: String,
    index: Int,
  ): Boolean {
    val words = ArrayList<String>()
    var p = index
    while (words.size < 2) {
      val word = nextWord(s, p) ?: break
      words.add(word.lowercase(tr))
      p = s.indexOf(word, p) + word.length
    }
    return ordinalPhrases.any { phrase ->
      phrase.size <= words.size && phrase.indices.all { words[it].startsWith(phrase[it]) }
    }
  }

  private fun romanValue(token: String): Int? {
    if (token.isEmpty() || !strictRoman.matches(token)) return null
    var total = 0
    for (i in token.indices) {
      val v = romanDigits.getValue(token[i])
      val next = if (i + 1 < token.length) romanDigits.getValue(token[i + 1]) else 0
      total += if (v < next) -v else v
    }
    return total
  }

  // ---- Dates and times ------------------------------------------------------------------------

  private val months =
    listOf(
      "Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran",
      "Temmuz", "Ağustos", "Eylül", "Ekim", "Kasım", "Aralık",
    )

  private const val TOKEN_START = """(?<![\p{L}\p{N}.,/:])"""
  private const val TOKEN_END = """(?![\p{L}\p{N}]|[.,/:]\p{N})"""
  private val date = Regex("""$TOKEN_START(\d{1,2})([./])(\d{1,2})\2(\d{4})$SUFFIX$TOKEN_END""")
  private val clock = Regex("""$TOKEN_START(\d{1,2}):(\d{2})$SUFFIX$TOKEN_END""")
  private val dottedClock = Regex("""(?<!\p{L})((?i:saat)\s+)(\d{1,2})\.(\d{2})$SUFFIX$TOKEN_END""")

  private val isbn = Regex("""(?<![\p{L}\p{N}])(ISBN(?:-1[03])?:?\s*)(\d(?:-?[\dX])*)(?![\p{L}\p{N}]|-[\p{L}\p{N}])""")
  private val minusSign = Regex("""(?<![^\s(\[])(?<!\d\s)[-−](?=\d)""")
  private val signedNumber = Regex("""($NUM)$AFTER_NOT_RANGE""")
  private const val ISBN_MIN_DIGITS = 10
  private const val ISBN_MAX_DIGITS = 13

  /**
   * Reads ISBN digits one by one (hyphens kept) and a leading minus sign as "eksi". A minus counts
   * as a sign only at the start of the text or after a space or opening bracket that does not
   * follow a digit, so ranges ("1914-1918", "1914 -1918"), scores ("3 -1") and codes keep their dash.
   */
  internal fun codesAndSigns(s: String): String {
    val withIsbn =
      rewrite(s, isbn) { m ->
        val code = m.groupValues[2]
        if (code.count { it.isDigit() || it == 'X' } !in ISBN_MIN_DIGITS..ISBN_MAX_DIGITS) return@rewrite null
        val spoken =
          code.split('-').joinToString("-") { group ->
            group.map { if (it == 'X') "X" else TurkishNumberSpeller.digits(it.toString()) }.joinToString(" ")
          }
        Edit(m.range.last + 1, m.groupValues[1] + spoken)
      }
    return rewrite(withIsbn, minusSign) { m ->
      val number = signedNumber.matchAt(withIsbn, m.range.last + 1) ?: return@rewrite null
      if (TurkishNumberSpeller.numeral(number.groupValues[1]) == null || inRejectedGroup(withIsbn, number)) {
        return@rewrite null
      }
      Edit(m.range.last + 1, "eksi ")
    }
  }

  internal fun datesAndTimes(s: String): String {
    val withDates =
      rewrite(s, date) { m ->
        val day = m.groupValues[1].toInt()
        val month = m.groupValues[3].toInt()
        if (day !in 1..31 || month !in 1..12) return@rewrite null
        val year = TurkishNumberSpeller.cardinal(m.groupValues[4].toLong())
        val spoken = TurkishNumberSpeller.cardinal(day.toLong()) + " " + months[month - 1] + " " + year
        Edit(m.range.last + 1, withOptionalSuffix(spoken, m.groups[5]?.value))
      }
    val withClock =
      rewrite(withDates, clock) { m ->
        clockWords(m.groupValues[1], m.groupValues[2], m.groups[3]?.value)?.let { Edit(m.range.last + 1, it) }
      }
    return rewrite(withClock, dottedClock) { m ->
      clockWords(m.groupValues[2], m.groupValues[3], m.groups[4]?.value)?.let {
        Edit(m.range.last + 1, m.groupValues[1] + it)
      }
    }
  }

  private fun clockWords(
    hourDigits: String,
    minuteDigits: String,
    suffix: String?,
  ): String? {
    val hour = hourDigits.toInt()
    val minute = minuteDigits.toInt()
    if (hour !in 0..23 || minute !in 0..59) return null
    val h = TurkishNumberSpeller.cardinal(hour.toLong())
    // "14.00'te" is read as the hour alone; the writer's suffix follows the hour word.
    if (minute == 0) return if (suffix != null) TurkishNumberSpeller.withSuffix(h, suffix) else "$h sıfır sıfır"
    val m = TurkishNumberSpeller.cardinal(minute.toLong())
    val spoken = if (minute < 10) "$h sıfır $m" else "$h $m"
    return withOptionalSuffix(spoken, suffix)
  }

  // ---- Currency, percent, units ---------------------------------------------------------------

  private val currencyWords = mapOf("TL" to "lira", "₺" to "lira", "$" to "dolar", "€" to "avro", "£" to "sterlin")
  private val currencyBefore = Regex("""(?<![\p{L}\p{N}])([₺\x24€£])\s?$AMOUNT$SUFFIX""")
  private val currencyAfter = Regex("""$AMOUNT(\s?)(TL|[₺\x24€£])(?![\p{L}\p{N}])$SUFFIX""")
  private val percent = Regex("""(?<!\p{N})%\s?$AMOUNT$SUFFIX""")
  private val percentAfter = Regex("""$AMOUNT%(?!\p{N})$SUFFIX""")
  private val unitWords =
    linkedMapOf(
      "°C" to "santigrat derece", "°" to "derece", "km" to "kilometre", "cm" to "santimetre",
      "mm" to "milimetre", "kg" to "kilogram", "lt" to "litre", "sn" to "saniye", "dk" to "dakika",
      "sa" to "saat", "m" to "metre", "g" to "gram",
    )
  private val unit =
    Regex(
      AMOUNT + """(\s?)(""" + unitWords.keys.joinToString("|") { Regex.escape(it) } +
        """)(?![\p{L}\p{N}])""" + SUFFIX,
    )
  private val lowercaseWordAhead = Regex("""\s+\p{Ll}""")

  internal fun currencyPercentUnits(s: String): String {
    val prefixed =
      rewrite(s, currencyBefore) { m ->
        if (m.groups[4] != null || inRejectedGroup(s, m)) return@rewrite null
        val name = currencyWords.getValue(m.groupValues[1])
        amountWords(s, m.groupValues[2], m.groups[3]?.value, m.range.last + 1, name)?.let { Edit(m.range.last + 1, it) }
      }
    val postfixed =
      rewrite(prefixed, currencyAfter) { m ->
        if (inRejectedGroup(prefixed, m)) return@rewrite null
        val symbol = m.groupValues[4]
        val amountEnd = m.groups[2]?.range?.last?.plus(1) ?: (m.groups[1]!!.range.last + 1)
        if (m.groups[5] != null) {
          // The suffix was written for the code or symbol, so only the amount is spoken.
          val amount = amountWords(prefixed, m.groupValues[1], m.groups[2]?.value, m.range.last + 1, null)
          return@rewrite amount?.let { Edit(amountEnd, it) }
        }
        val amount = amountWords(prefixed, m.groupValues[1], m.groups[2]?.value, m.range.last + 1, currencyWords.getValue(symbol))
        amount?.let { Edit(m.range.last + 1, it) }
      }
    val percents =
      rewrite(postfixed, percent) { m ->
        val suffix = m.groups[3]?.value
        if ((suffix != null && m.groups[2] != null) || inRejectedGroup(postfixed, m)) return@rewrite null
        val amount = amountWords(postfixed, m.groupValues[1], m.groups[2]?.value, m.range.last + 1, null)
        amount?.let { Edit(m.range.last + 1, "yüzde " + withOptionalSuffix(it, suffix)) }
      }
    val percentsAfter =
      rewrite(percents, percentAfter) { m ->
        val suffix = m.groups[3]?.value
        if ((suffix != null && m.groups[2] != null) || inRejectedGroup(percents, m)) return@rewrite null
        val amount = amountWords(percents, m.groupValues[1], m.groups[2]?.value, m.range.last + 1, null)
        amount?.let { Edit(m.range.last + 1, "yüzde " + withOptionalSuffix(it, suffix)) }
      }
    return rewrite(percentsAfter, unit) { m ->
      val key = m.groupValues[4]
      if (key[0].isLetter() && m.groupValues[3].isEmpty()) return@rewrite null
      if (inRejectedGroup(percentsAfter, m)) return@rewrite null
      // "1° Kanije" is a list marker (primo), not an angle: a bare degree sign before a
      // capitalised word is left as written.
      if (key == "°" && m.groups[5] == null && capitalWordAhead.matchesAt(percentsAfter, m.range.last + 1)) return@rewrite null
      var end = m.range.last + 1
      val suffix = m.groups[5]?.value
      val amount = amountWords(percentsAfter, m.groupValues[1], m.groups[2]?.value, end, null) ?: return@rewrite null
      val name = unitWords.getValue(key)
      // A dot after a unit that the sentence continues past in lowercase is the unit's own dot.
      if (suffix == null && percentsAfter.getOrNull(end) == '.' && lowercaseWordAhead.matchesAt(percentsAfter, end + 1)) end++
      Edit(end, amount + " " + (if (suffix != null) name + suffix else name))
    }
  }

  /**
   * Speaks an amount (one number or a range "a-b") followed by [currency] when given. Lira amounts
   * with exactly two decimals are read with kuruş. Returns null when the amount is not certain.
   */
  private fun amountWords(
    s: String,
    first: String,
    second: String?,
    end: Int,
    currency: String?,
  ): String? {
    val tail = if (currency == null) "" else " $currency"
    if (second != null) return rangeWords(first, second, nextWord(s, end))?.plus(tail)
    if (currency == "lira") {
      liraWithKurus.matchEntire(first)?.let { k ->
        val whole = TurkishNumberSpeller.numeral(k.groupValues[1]) ?: return null
        val kurus = k.groupValues[2].toInt()
        if (kurus == 0) return "$whole lira"
        return "$whole lira " + TurkishNumberSpeller.cardinal(kurus.toLong()) + " kuruş"
      }
    }
    return TurkishNumberSpeller.numeral(first)?.plus(tail)
  }

  // ---- Suffixed numbers, ordinals, ranges, remaining numbers ----------------------------------

  private val suffixedNumber = Regex("""$BEFORE_NOT_RANGE($NUM)$AFTER['’](\p{L}+)""")
  private val ordinalNumber = Regex("""$BEFORE($NUM)\.(?=,?\s)""")

  // "1914 -1918": a dash written with a space before it but not after still joins two numbers.
  private val rangePattern = Regex("""$BEFORE_NOT_RANGE($NUM) ?[-–]($NUM)$AFTER_NOT_RANGE$SUFFIX""")
  private val number = Regex("""$BEFORE($NUM)$AFTER$SUFFIX""")
  private val rangeJoinWords = setOf("arası", "arasında", "yılları", "yıllarında")

  internal fun suffixedNumbers(s: String): String =
    rewrite(s, suffixedNumber) { m ->
      if (inRejectedGroup(s, m)) return@rewrite null
      TurkishNumberSpeller.numeral(m.groupValues[1])?.let {
        Edit(m.range.last + 1, TurkishNumberSpeller.withSuffix(it, m.groupValues[2]))
      }
    }

  internal fun ordinals(s: String): String =
    rewrite(s, ordinalNumber) { m ->
      if (inRejectedGroup(s, m)) return@rewrite null
      val value = integerValue(m.groupValues[1]) ?: return@rewrite null
      val capital = digitOrdinalCase(s, m.groupValues[1], m.range.last + 1, 0) ?: return@rewrite null
      val spoken = TurkishNumberSpeller.ordinal(value)
      Edit(m.range.last + 1, if (capital) capitalize(spoken) else spoken)
    }

  /**
   * Null when "N." ending at [dotEnd] is not an ordinal; otherwise whether it starts with a capital.
   * In a list ("1., 2. ve 3. maddeler") every item takes the decision of the last one.
   */
  private fun digitOrdinalCase(
    s: String,
    token: String,
    dotEnd: Int,
    depth: Int,
  ): Boolean? {
    if (integerValue(token) == null) return null
    if (depth < MAX_LIST_ITEMS && dotEnd < s.length) {
      digitListNext.matchAt(s, dotEnd)?.let { next ->
        return digitOrdinalCase(s, next.groupValues[1], next.range.last + 1, depth + 1)
      }
    }
    if (s.getOrNull(dotEnd)?.isWhitespace() != true) return null
    val next = nextWord(s, dotEnd) ?: return null
    val capital = next[0].isUpperCase()
    // A long number before a capitalised word is more likely a year ending the previous clause.
    if (token.count { it.isDigit() } >= 3 && capital) return null
    return capital
  }

  internal fun ranges(s: String): String =
    rewrite(s, rangePattern) { m ->
      if (m.groups[3] != null || inRejectedGroup(s, m)) return@rewrite null
      rangeWords(m.groupValues[1], m.groupValues[2], nextWord(s, m.range.last + 1))?.let { Edit(m.range.last + 1, it) }
    }

  internal fun remainingNumbers(s: String): String =
    rewrite(s, number) { m ->
      if (inRejectedGroup(s, m)) return@rewrite null
      TurkishNumberSpeller.numeral(m.groupValues[1])?.let { Edit(m.range.last + 1, withOptionalSuffix(it, m.groups[2]?.value)) }
    }

  /**
   * "a ile b" before arası/yılları, otherwise "a'dan b'ye". Only increasing whole numbers without a
   * leading zero form a range; "3-1" (a score) and "05-10" (a code) are not ranges.
   */
  private fun rangeWords(
    first: String,
    second: String,
    next: String?,
  ): String? {
    val a = integerValue(first) ?: return null
    val b = integerValue(second) ?: return null
    if (a >= b) return null
    val x = TurkishNumberSpeller.cardinal(a)
    val y = TurkishNumberSpeller.cardinal(b)
    return if (next?.lowercase(tr) in rangeJoinWords) {
      "$x ile $y"
    } else {
      TurkishNumberSpeller.ablative(x) + " " + TurkishNumberSpeller.dative(y)
    }
  }

  private fun integerValue(token: String): Long? {
    if (token.length > 1 && token[0] == '0') return null
    val plain =
      when {
        plainDigits.matches(token) -> token
        groupedDigits.matches(token) -> token.replace(".", "")
        else -> return null
      }
    if (plain.length > 16) return null
    return plain.toLongOrNull()?.takeIf { it <= TurkishNumberSpeller.MAX }
  }

  // ---- Operators and symbols ------------------------------------------------------------------

  private val operatorBetweenNumbers = Regex("""(?<=\d)\s?([×÷<>≤≥])\s?(?=\d)""")
  private val operatorWords =
    mapOf(
      '×' to "çarpı",
      '÷' to "bölü",
      '<' to "küçüktür",
      '>' to "büyüktür",
      '≤' to "küçük eşit",
      '≥' to "büyük eşit",
    )
  private val plusMinus = Regex("""\s?±\s?""")
  private val approximately = Regex("""\s?≈\s?""")
  private val halfAfterNumber = Regex("""(?<=\d)½""")
  private val half = Regex("""\s?½\s?""")
  private val quarterAfterNumber = Regex("""(?<=\d)([¼¾])""")
  private val quarter = Regex("""\s?([¼¾])\s?""")

  // A unit right after a fraction ("2¼ km") would be left as letters once the fraction became
  // words, since the unit rule needs a number before the unit; it is read here with the fraction.
  private val fractionUnit =
    Regex("""(?<=\d)([½¼¾])\s?(""" + unitWords.keys.joinToString("|") { Regex.escape(it) } + """)(?![\p{L}\p{N}])""")
  private val fractionWords = mapOf("½" to " buçuk", "¼" to " tam dörtte bir", "¾" to " tam dörtte üç")
  private val rootBeforeNumber = Regex("""√\s?(?=\d)""")

  // § and ¶ are read before a number ("§ 12") or as a word of their own; elsewhere symbols drops them.
  private val sectionSign = Regex("""(?:(?<=^|\s)[§¶](?=\s|$)|[§¶]\s?(?=\d))""")
  private val sectionWords = mapOf('§' to "madde", '¶' to "paragraf")

  /**
   * Reads mathematical signs and the section and paragraph signs as Turkish words where their
   * meaning is certain: ×, ÷, <, >, ≤ and ≥ between two numbers; ± ("artı eksi") and ≈
   * ("yaklaşık") anywhere; ½ as "buçuk" after a number and "yarım" elsewhere; ¼ and ¾ as "tam
   * dörtte bir/üç" after a number and "çeyrek"/"üç çeyrek" elsewhere; √ before a number
   * ("karekök"); § ("madde") and ¶ ("paragraf") before a number or standing alone. eSpeak-ng's
   * Turkish dictionary has no name for most of these, so it says nothing or reads them in
   * English. Runs before the number rules so the digits are still visible.
   */
  internal fun operators(s: String): String {
    var text = operatorBetweenNumbers.replace(s) { " " + operatorWords.getValue(it.groupValues[1][0]) + " " }
    text = plusMinus.replace(text, " artı eksi ")
    text = approximately.replace(text, " yaklaşık ")
    text = fractionUnit.replace(text) { fractionWords.getValue(it.groupValues[1]) + " " + unitWords.getValue(it.groupValues[2]) }
    text = halfAfterNumber.replace(text, " buçuk")
    text = half.replace(text, " yarım ")
    text = quarterAfterNumber.replace(text) { if (it.value == "¼") " tam dörtte bir" else " tam dörtte üç" }
    text = quarter.replace(text) { if (it.groupValues[1] == "¼") " çeyrek " else " üç çeyrek " }
    text = rootBeforeNumber.replace(text, "karekök ")
    text = sectionSign.replace(text) { sectionWords.getValue(it.value[0]) + " " }
    return if (text == s) s else text.trim()
  }

  /** Letters outside the Turkish alphabet that eSpeak-ng names letter by letter in English. */
  private val foreignLetters =
    mapOf(
      'ß' to "ss", 'Æ' to "Ae", 'æ' to "ae", 'Ø' to "Ö", 'ø' to "ö", 'Œ' to "Oe", 'œ' to "oe",
      'Ł' to "L", 'ł' to "l", 'Đ' to "D", 'đ' to "d",
    )

  /**
   * Marks a Turkish voice cannot read: quotes, guillemets, brackets, bullets, trademark signs,
   * arrows, and the operator, section and paragraph signs [operators] did not read. eSpeak-ng
   * either stays silent on them or names them in English.
   */
  private val silentMarks = Regex("""[“”„‟«»‹›‘\[\]{}•·‣◦▪§¶©®™←→↑↓↔⇐⇒⇑⇓×÷<>≤≥]""")

  /**
   * A footnote mark: "[1]" written directly after a word, number, punctuation or another mark, or after a space
   * at the end of the sentence. A bracketed number that starts a line ("[1] Kaynak") is a list
   * label and is left to the other rules.
   */
  private val footnote = Regex("""(?<=[\p{L}\p{N}.,;:!?)\]"”’»])\[\d{1,3}]|\s+\[\d{1,3}](?=[.,;:!?…]*\s*$)""")

  /** A closing ’ that is not an apostrophe before a suffix ("Ankara’da" and "1923’te" keep theirs). */
  private val strayRightQuote = Regex("""’(?!\p{L})|(?<![\p{L}\p{N}])’""")
  private val unusualSpace = Regex("""[\u00A0\u2007\u202F\u2000-\u200A]""")

  // A dash between two numbers is written as an en dash without spaces, which the range rule reads.
  private val dashBetweenNumbers = Regex("""(?<=\d)\s*[–—―]\s*(?=\d)""")

  // An em dash anywhere, or an en dash with a space beside it, is a pause. An en dash between two
  // words without spaces joins them like a hyphen and is left as written.
  private val dash = Regex("""\s*[—―]\s*|\s+–\s*|–\s+""")
  private const val PAUSE_NEIGHBOURS = ",.;:!?…()"

  /**
   * Removes footnote marks and the marks in [silentMarks], writes a dash between two numbers as a
   * range, turns other dashes into a comma pause and writes foreign letters with their closest
   * Latin spelling, so a Turkish voice never says an English symbol or letter name. A dash at
   * either end of the text or next to other punctuation becomes a space, so no comma doubles an
   * existing pause. Runs right after [operators] and before every other rule, so
   * those rules see the text without the marks and one pass reaches the final form.
   */
  internal fun symbols(s: String): String {
    val letters = buildString(s.length) { for (c in s) append(foreignLetters[c] ?: c) }
    val spaced = unusualSpace.replace(letters, " ")
    val ranged = dashBetweenNumbers.replace(footnote.replace(spaced, ""), "–")
    val marked = silentMarks.replace(strayRightQuote.replace(ranged, " "), " ")
    val text =
      dash.replace(marked) { m ->
        val before = marked.substring(0, m.range.first).trimEnd().lastOrNull()
        val after = marked.substring(m.range.last + 1).trimStart().firstOrNull()
        if (before == null || after == null || before in PAUSE_NEIGHBOURS || after in PAUSE_NEIGHBOURS) " " else ", "
      }
    if (text == spaced) return text
    // A removed mark leaves a space; it must not stand before punctuation or at either end.
    return spaceBeforePunctuation.replace(text, "").trim()
  }

  private val spaceBeforePunctuation = Regex("""\s+(?=[,.;:!?…])""")

  // ---- Shared helpers -------------------------------------------------------------------------

  private const val GROUP_CHARS = ".,:/-–"
  private val slashOrColonGroup = Regex("""\d[:/]\d""")

  /**
   * True when the match sits in a digit group joined by "/" or ":" ("22/11-115", "24:36-43"). The
   * date and time rules have already read every valid such group, so what is left is a reference
   * or code whose parts must not be read one by one.
   */
  private fun inRejectedGroup(
    s: String,
    m: MatchResult,
  ): Boolean {
    var start = m.range.first
    while (start > 0 && (s[start - 1].isDigit() || s[start - 1] in GROUP_CHARS)) start--
    var end = m.range.last + 1
    while (end < s.length && (s[end].isDigit() || s[end] in GROUP_CHARS)) end++
    return slashOrColonGroup.containsMatchIn(s.substring(start, end))
  }

  /** Replaces the text from a match start up to [end] with [text]. */
  private class Edit(
    val end: Int,
    val text: String,
  )

  /** Applies [edit] to each non-overlapping match of [regex] in [s]; a null edit keeps the match. */
  private fun rewrite(
    s: String,
    regex: Regex,
    edit: (MatchResult) -> Edit?,
  ): String {
    val out = StringBuilder()
    var copied = 0
    for (m in regex.findAll(s)) {
      if (m.range.first < copied) continue
      val e = edit(m) ?: continue
      out.append(s, copied, m.range.first).append(e.text)
      copied = e.end
    }
    if (copied == 0) return s
    return out.append(s, copied, s.length).toString()
  }

  private val apostropheSuffix = Regex("""['’](\p{L}+)""")

  private fun suffixAt(
    s: String,
    index: Int,
  ): MatchResult? = if (index < s.length) apostropheSuffix.matchAt(s, index) else null

  private fun withOptionalSuffix(
    spoken: String,
    suffix: String?,
  ): String = if (suffix == null) spoken else TurkishNumberSpeller.withSuffix(spoken, suffix)

  /** The letter word after optional whitespace at [index], or null. */
  private fun nextWord(
    s: String,
    index: Int,
  ): String? {
    var p = index
    while (p < s.length && s[p].isWhitespace()) p++
    val start = p
    while (p < s.length && s[p].isLetter()) p++
    return if (p > start) s.substring(start, p) else null
  }

  /** The letter word separated by whitespace before [index], or null. */
  private fun previousWord(
    s: String,
    index: Int,
  ): String? {
    var p = index
    while (p > 0 && s[p - 1].isWhitespace()) p--
    if (p == index) return null
    val end = p
    while (p > 0 && s[p - 1].isLetter()) p--
    return if (p < end) s.substring(p, end) else null
  }

  private fun capitalize(word: String): String = if (word.isEmpty()) word else word.substring(0, 1).uppercase(tr) + word.substring(1)
}
