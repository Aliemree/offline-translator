package dev.davidv.translator.library.translate

import dev.davidv.translator.library.text.LanguageCodes
import java.util.Locale

/**
 * The text the translation engine sees for one segment, and how its output is turned back. The
 * segment's own text stays as the reader shows it; only the engine input is changed.
 */
internal object TranslationInput {
  /** Hebrew points and cantillation marks; maqaf, paseq, sof pasuq and nun hafukha are punctuation and stay. */
  private val HEBREW_MARKS = 0x0591..0x05C7

  /**
   * Arabic-script vowel signs (harakat, tanween, shadda, sukun, superscript alef) and Quranic
   * annotation marks. Hamza above and below (U+0654, U+0655) are left out: they may spell a letter.
   */
  private val ARABIC_MARKS = listOf(0x0610..0x061A, 0x064B..0x0653, 0x0656..0x065F, 0x0670..0x0670, 0x06D6..0x06ED)

  /** Tatweel, the Arabic stretching stroke ("شتـان"), which only lengthens a word on the page. */
  private const val TATWEEL = '\u0640'

  /** Arabic thousands and decimal separators, written as "." and "," in Turkish. */
  private const val ARABIC_THOUSANDS = '\u066C'
  private const val ARABIC_DECIMAL = '\u066B'

  /** Fewest capitals of a segment written in capitals, so "OK" or "I" alone are left as they are. */
  private const val MIN_CAPITALS = 3

  /** Apostrophes that set a Turkish suffix off a name or a number ("Jekyll'in", "4'te"). */
  private const val APOSTROPHES = "'’"

  /** Turkish front vowels; a native word that starts with "ı" has none of them. */
  private const val FRONT_VOWELS = "eiöü"

  /**
   * Readings of a number that are also common Turkish words: "bir" (a), "yedi" (ate), "bin" (get
   * on), "altı" (under it), "yüz" (face, swim), "on" (front), "yetmiş" (reached). Only their
   * ordinal form ("birinci", "yedinci") shows that a number was read.
   */
  private val AMBIGUOUS_READINGS = setOf("bir", "yedi", "bin", "altı", "yüz", "on", "yetmiş")

  /**
   * Turkish words with an "i" that European languages spell the same way. When the engine
   * copies one of them from a heading ("FILM" → "Film"), it is the Turkish word and takes the
   * dotted capital ("FİLM"); every other copied word in capitals is taken for a name.
   */
  private val TURKISH_LOOKALIKES =
    setOf(
      "film", "kilo", "mini", "limit", "pilot", "final", "liberal", "minimal", "nominal", "radikal",
      "kritik", "politik", "klinik", "panik", "mimik", "tenis", "kilim", "vitamin", "dinamit",
      "titan", "virus", "bin", "mit", "tip", "it", "in", "is", "il", "pist", "kit", "bit", "sim",
    )

  /**
   * Starts of Turkish words that begin with a dotless "ı" and have only back vowels after it
   * ("ılık", "ırmak", "ışık", "ıslak", "ısı"). A word capital "I" before any other start is
   * the dotted "İ" ("Ilk" is "İlk").
   */
  private val DOTLESS_STARTS =
    listOf(
      "ılı", "ılg", "ırm", "ırk", "ırak", "ırgat", "ırz", "ışı", "ısl", "ısı", "ısr", "ıss",
      "ıstır", "ıstak", "ızg", "ızd", "ıhla", "ıspanak", "ısparta", "ıtır", "ıkın",
    )

  /**
   * German months, with the older "Junius" and "Julius" that eighteenth- and nineteenth-century
   * print uses, mapped to the modern name the models know.
   */
  private val GERMAN_MONTHS =
    mapOf(
      "Januar" to "Januar", "Jänner" to "Jänner", "Februar" to "Februar", "Feber" to "Feber", "März" to "März",
      "April" to "April", "Mai" to "Mai", "Juni" to "Juni", "Junius" to "Juni", "Juli" to "Juli", "Julius" to "Juli",
      "August" to "August", "September" to "September", "Oktober" to "Oktober", "October" to "Oktober",
      "November" to "November", "Dezember" to "Dezember", "December" to "Dezember",
    )

  /** A German day written as an ordinal ("4.") before a month name. */
  private val germanDate = Regex("(?<!\\p{Nd})(\\d{1,2})\\.\\s+(${GERMAN_MONTHS.keys.joinToString("|")})(?!\\p{L})")

  /** Angle marks that a printed ornament may be extracted as. */
  private const val ANGLE_MARKS = "<>‹›"

  private val spaces = Regex(" {2,}")
  private val romanNumerals = Regex("^[IVXLCDM]+$")
  private val wellFormedRoman = Regex("^(?=[IVXLCDM])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")
  private val letterRun = Regex("\\p{L}+")
  private val turkish = Locale.forLanguageTag("tr")

  /** A number: digits of any script, with inner separators ("1,000", "12:30", "3.14", "١٬٢٣٤٫٥"). */
  private val number = Regex("\\p{Nd}+(?:[.,:'’\\u066B\\u066C]\\p{Nd}+)*")
  private val placeholder = Regex("\\[(\\d+)]")
  private val digit = Regex("\\p{Nd}")

  /**
   * Engine input for [text] in [sourceLanguage] (any tag).
   * - Hebrew loses its vowel points and cantillation marks: the models are trained on unpointed
   *   text, and a point that the PDF stored apart from its letter otherwise reaches the
   *   translation as a stray mark.
   * - Arabic-script text loses its vowel signs ([ARABIC_MARKS]) and tatweel, for the same
   *   reason: vocalized input ("ذَهَبَ الوَلَدُ إِلَى المَدْرَسَةِ") comes out as nonsense.
   * - Japanese in the pre-1946 orthography is given in modern spelling ([JapaneseOldSpelling]):
   *   old kanji forms ("氣", "來") otherwise come out untranslated.
   * - A segment written in capitals (see [isCapitalized]) is given with each word capitalized:
   *   the models read capitals as unknown words ("STORY OF THE DOOR" came out as nonsense), and
   *   word capitals keep names ("PHILEAS FOGG") and German nouns recognizable. Roman numerals stay
   *   in capitals ("CHAPTER IV" is "Chapter IV"). [fromEngine] puts the translation back into
   *   capitals.
   * - A German date with an ordinal day ("Am 4. Mai 1771") is given with a plain day ("Am 4 Mai
   *   1771"), and the old month names "Junius" and "Julius" in their modern form: the models take
   *   the ordinal dot for a sentence end ("4 Üzerinde. Mayıs 1771").
   * - Chinese is given in the script of the model ([ChineseScript]): the traditional model
   *   leaves simplified characters untranslated, and the reverse.
   * - A single angle mark that opens or closes the segment with no partner in it ("<ألف ليلة"),
   *   a printed ornament the extractor read as a character, is left out.
   */
  fun forEngine(
    text: String,
    sourceLanguage: String,
  ): String {
    val code = LanguageCodes.canonical(sourceLanguage) ?: return text
    val language = LanguageCodes.primary(code)
    var input = text
    if (language == HEBREW && input.any(::isHebrewMark)) input = input.filterNot(::isHebrewMark).replace(spaces, " ").trim()
    if (input.any(::isArabicMark)) input = input.filterNot(::isArabicMark).replace(spaces, " ").trim()
    if (language == JAPANESE) input = JapaneseOldSpelling.modernized(input)
    if (language == CHINESE) input = ChineseScript.forModel(input, code)
    if (language == GERMAN) input = input.replace(germanDate) { "${it.groupValues[1]} ${GERMAN_MONTHS.getValue(it.groupValues[2])}" }
    input = withoutLoneAngleMarks(input)
    if (isCapitalized(input)) input = decapitalized(input, language)
    return input
  }

  /**
   * The engine's [translated] text of [text], in capitals when [text] is written in capitals. A
   * word the engine copied from [text] with a capital is put back as it is written there, so
   * "Louis XIV" comes back as "LOUIS XIV" and "Bayan Williams" as "BAYAN WILLIAMS"; every other
   * word follows Turkish rules ("hikayesi" is "HİKAYESİ"). Roman numerals count as copied in any
   * case. A suffix after an apostrophe ("Jekyll'in"), a copied word the engine writes in
   * lowercase, and a Turkish word spelled like a source word ([TURKISH_LOOKALIKES]: "Film")
   * take Turkish capitals ("JEKYLL'İN", "FİLM"). A word capital "I" the engine writes for the
   * dotted "İ" ("Ilk") is read as "İ" (see [dottedCapital]). A segment that is only a Roman
   * numeral, with or without a closing dot ("I.", "XIV"), is a chapter or section number and
   * keeps its text: the models read "I." as the pronoun ("Ben.").
   */
  fun fromEngine(
    text: String,
    translated: String,
  ): String {
    if (isNumeralLabel(text)) return text
    if (!isCapitalized(text)) return translated
    val sourceWords = letterRun.findAll(text).mapTo(HashSet()) { it.value }
    val kept = HashSet<IntRange>()
    for (word in letterRun.findAll(translated)) {
      if (follows(translated, word.range.first)) continue
      val source = word.value.uppercase(Locale.ROOT).takeIf { it in sourceWords } ?: continue
      val name = word.value.first().isUpperCase() && word.value.lowercase(turkish) !in TURKISH_LOOKALIKES
      if (isRomanNumeral(source) || name) kept += word.range
    }
    return letterRun.replace(translated) { match ->
      if (match.range in kept) match.value.uppercase(Locale.ROOT) else dottedCapital(match.value).uppercase(turkish)
    }
  }

  /**
   * True when [text] is only a Roman numeral ([isRomanNumeral]), with or without a closing dot: a
   * chapter or section number that keeps its text, also over a translation cached before.
   */
  fun isNumeralLabel(text: String): Boolean = isRomanNumeral(text.trim().removeSuffix("."))

  /**
   * [text] without an angle mark that opens or closes it, when that mark is the only angle mark
   * of the text: "<ألف ليلة وليلة" is "ألف ليلة وليلة", "‹Oui›" and "x < 3" stay.
   */
  private fun withoutLoneAngleMarks(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length < 2 || trimmed.count { it in ANGLE_MARKS } != 1) return text
    return when {
      trimmed.first() in ANGLE_MARKS -> trimmed.drop(1).trimStart()
      trimmed.last() in ANGLE_MARKS -> trimmed.dropLast(1).trimEnd()
      else -> text
    }.ifBlank { text }
  }

  /** True when the letter at [index] of [text] comes right after an apostrophe, as a Turkish suffix does. */
  private fun follows(
    text: String,
    index: Int,
  ): Boolean = index > 0 && text[index - 1] in APOSTROPHES

  /**
   * [word] with a leading word capital "I" turned into "İ" unless the word reads as one that
   * starts with a dotless "ı": its other vowels are all back vowels and it starts like a word of
   * [DOTLESS_STARTS]. The engine writes word capitals with the ASCII "I" ("Ilk Ifadesi"), which
   * Turkish rules would keep dotless.
   */
  private fun dottedCapital(word: String): String {
    if (word.length < 2 || word[0] != 'I' || !word[1].isLowerCase()) return word
    val dotless = word.lowercase(turkish)
    val frontVowel = dotless.drop(1).any { it in FRONT_VOWELS }
    return if (!frontVowel && DOTLESS_STARTS.any { dotless.startsWith(it) }) word else "İ" + word.substring(1)
  }

  /**
   * The text a cached translation of [text] is keyed by: the text itself when no input rule
   * applies to it, else the text together with [INPUT_REVISION] and the engine input. A change to
   * these rules thus translates the affected segments again instead of serving an old
   * translation, while a segment the rules leave alone keeps its cached translation. A segment
   * with a number keeps its key too: a translation cached before [protectNumbers] stays as it was
   * (flagged when a number was lost), so an update does not translate every numeric segment of
   * every book again.
   */
  fun cacheText(
    text: String,
    sourceLanguage: String,
  ): String {
    val input = forEngine(text, sourceLanguage)
    return if (input == text) text else "$text$KEY_SEPARATOR$INPUT_REVISION$KEY_SEPARATOR$input"
  }

  /**
   * True when every cased letter of [text] is a capital, there are at least [MIN_CAPITALS] of
   * them, letters make up at least half of the visible characters, and the text is not only Roman
   * numerals ("XIV").
   */
  fun isCapitalized(text: String): Boolean {
    var capitals = 0
    var letters = 0
    var visible = 0
    var i = 0
    while (i < text.length) {
      val codePoint = text.codePointAt(i)
      if (Character.isLowerCase(codePoint)) return false
      if (Character.isUpperCase(codePoint)) capitals++
      if (Character.isLetter(codePoint)) letters++
      if (!Character.isWhitespace(codePoint)) visible++
      i += Character.charCount(codePoint)
    }
    if (capitals < MIN_CAPITALS || 2 * letters < visible) return false
    return !text.split(' ').filter { it.isNotBlank() }.all { word -> romanNumerals.matches(word.trim { !it.isLetter() }) }
  }

  /**
   * [text] with each word capitalized and the rest of it in lowercase, except Roman numerals,
   * which stay in capitals (see [isRomanNumeral]).
   */
  private fun decapitalized(
    text: String,
    language: String,
  ): String {
    val locale = Locale.forLanguageTag(language)
    return text.split(' ').joinToString(" ") { word ->
      if (isRomanNumeral(word.trim { !it.isLetter() })) word else capitalizedFirstLetter(word.lowercase(locale), locale)
    }
  }

  /**
   * True for a well-formed Roman numeral made of I, V and X only ("IV", "XIV", "II") or of at
   * least three letters ("XLII", "MCM"). A two-letter word with L, C, D or M ("DI", "MI", "LI")
   * is more often a word than a numeral.
   */
  private fun isRomanNumeral(word: String): Boolean {
    if (!wellFormedRoman.matches(word)) return false
    return word.all { it in "IVX" } || word.length >= MIN_ROMAN_LETTERS
  }

  private fun capitalizedFirstLetter(
    text: String,
    locale: Locale,
  ): String {
    val first = text.indexOfFirst { it.isLetter() }
    if (first < 0) return text
    return text.substring(0, first) + text.substring(first, first + 1).uppercase(locale) + text.substring(first + 1)
  }

  /** Engine input with each number replaced by a placeholder, and the numbers in placeholder order. */
  class ProtectedNumbers(
    val text: String,
    val numbers: List<String>,
  )

  /**
   * Replaces every number of [input] by a placeholder "[1]", "[2]", … for a second try when the
   * engine changed or lost a number: the models copy such placeholders through unchanged far more
   * reliably than some numbers, such as the date in "Am 4. Mai 1771".
   */
  fun protectNumbers(input: String): ProtectedNumbers {
    val numbers = mutableListOf<String>()
    val text =
      number.replace(input) { match ->
        numbers += match.value
        "[${numbers.size}]"
      }
    return ProtectedNumbers(text, numbers)
  }

  /**
   * [translated] with the placeholders of [protected] replaced by their numbers, or null unless
   * every placeholder appears exactly once and no other digit was added. A number comes back in
   * ASCII digits, as the Turkish text around it is written ("١٢٣٤" is "1234", "١٬٢٣٤٫٥" is
   * "1.234,5"). A Turkish suffix written after a restored number ("[1]'de") is fitted to how that
   * number is read ("4'te").
   */
  fun restoreNumbers(
    translated: String,
    protected: ProtectedNumbers,
  ): String? {
    val found = placeholder.findAll(translated).map { it.groupValues[1].toIntOrNull() ?: 0 }.toList()
    if (found.sorted() != (1..protected.numbers.size).toList()) return null
    if (digit.containsMatchIn(placeholder.replace(translated, ""))) return null
    val out = StringBuilder()
    var last = 0
    for (match in placeholder.findAll(translated)) {
      out.append(translated, last, match.range.first)
      val value = inTurkishDigits(protected.numbers[match.groupValues[1].toInt() - 1])
      out.append(value)
      last = match.range.last + 1
      val suffix = suffixAfter(translated, last)
      if (suffix != null) {
        out.append(translated[last]).append(TurkishNumberSuffix.fitted(value, suffix))
        last += 1 + suffix.length
      }
    }
    out.append(translated, last, translated.length)
    return out.toString()
  }

  /** [number] in ASCII digits, with Arabic separators as Turkish writes them. */
  private fun inTurkishDigits(number: String): String =
    buildString {
      for (c in number) {
        append(
          when {
            c == ARABIC_THOUSANDS -> '.'
            c == ARABIC_DECIMAL -> ','
            c.isDigit() -> '0' + c.digitToInt()
            else -> c
          },
        )
      }
    }

  /**
   * True when every number of [text] that [translated] lacks in digits is written there as a
   * Turkish number word ("3" as "üç gün", "10" as "onuncu"): the engine read the number right,
   * and a second try behind placeholders would only make the sentence worse. A reading that is
   * also an ordinary word ([AMBIGUOUS_READINGS]: "bir adam", "ekmeği yedi") counts only in its
   * ordinal form, since the plain word does not show that the number survived.
   */
  fun missingNumbersAreWords(
    text: String,
    translated: String,
  ): Boolean {
    val written = number.findAll(translated).mapTo(HashSet()) { inTurkishDigits(it.value) }
    val missing = number.findAll(text).map { it.value }.filter { inTurkishDigits(it) !in written }.toList()
    if (missing.isEmpty()) return false
    val words = translated.lowercase(turkish)
    return missing.all { value ->
      val spoken = numericValue(value)?.let(TurkishNumberSuffix::spoken) ?: return@all false
      val ordinal = if (spoken in AMBIGUOUS_READINGS) "[ıiuü]?nc[ıiuü]" else "(?:[ıiuü]?nc[ıiuü])?"
      Regex("(?<!\\p{L})${Regex.escape(spoken)}$ordinal(?!\\p{L})").containsMatchIn(words)
    }
  }

  /** The value of a plain number of up to [MAX_WORD_NUMBER_DIGITS] digits in any script, or null for any other number. */
  private fun numericValue(number: String): Long? {
    if (number.length > MAX_WORD_NUMBER_DIGITS || !number.all { it.isDigit() }) return null
    return number.fold(0L) { acc, c -> acc * 10 + c.digitToInt() }
  }

  /** The lowercase letters of a suffix written after an apostrophe at [from], or null. */
  private fun suffixAfter(
    text: String,
    from: Int,
  ): String? {
    if (from >= text.length || (text[from] != '\'' && text[from] != '’')) return null
    var end = from + 1
    while (end < text.length && text[end].isLowerCase()) end++
    return if (end > from + 1) text.substring(from + 1, end) else null
  }

  private fun isHebrewMark(c: Char): Boolean = c.code in HEBREW_MARKS && Character.getType(c) == Character.NON_SPACING_MARK.toInt()

  private fun isArabicMark(c: Char): Boolean = c == TATWEEL || ARABIC_MARKS.any { c.code in it }

  private const val HEBREW = "he"
  private const val JAPANESE = "ja"
  private const val GERMAN = "de"
  private const val CHINESE = "zh"
  private const val KEY_SEPARATOR = '\u0000'
  private const val MIN_ROMAN_LETTERS = 3

  /** Longest number, in digits, that a translation may write out in words. */
  private const val MAX_WORD_NUMBER_DIGITS = 6

  /** Revision of the input rules above; part of [cacheText]. */
  private const val INPUT_REVISION = 3
}

/**
 * Turkish suffixes after a number written in digits follow how the number is read: its last
 * word decides vowel harmony, d/t and c/ç, and the buffer letter ("4'te", "5'e", "2'ye",
 * "6'nın", "4'üncü").
 */
internal object TurkishNumberSuffix {
  private val units = listOf("", "bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz")
  private val tens = listOf("", "on", "yirmi", "otuz", "kırk", "elli", "altmış", "yetmiş", "seksen", "doksan")
  private const val VOWELS = "aeıioöuü"
  private const val BACK_VOWELS = "aıou"
  private const val ROUNDED_VOWELS = "oöuü"
  private const val NARROW_VOWELS = "ıiuü"
  private const val VOICELESS = "fstkçşhp"

  /** Most digits of a number whose reading is worked out; a longer one keeps its suffix as written. */
  private const val MAX_DIGITS = 18

  /** [suffix] (lowercase letters, without the apostrophe) fitted to the reading of [number]. */
  fun fitted(
    number: String,
    suffix: String,
  ): String {
    val word = lastWord(number) ?: return suffix
    val rest = withBuffer(suffix, word.last() in VOWELS)
    val out = StringBuilder()
    var lastVowel = word.last { it in VOWELS }
    rest.forEachIndexed { i, c ->
      val fittedChar =
        when {
          i == 0 && (c == 'd' || c == 't') -> if (word.last() in VOICELESS) 't' else 'd'
          i == 0 && (c == 'c' || c == 'ç') -> if (word.last() in VOICELESS) 'ç' else 'c'
          // "ki" after a locative ("'teki", "'daki") does not follow harmony.
          c == 'i' && i == rest.lastIndex && i >= 1 && rest[i - 1] == 'k' -> 'i'
          c == 'a' || c == 'e' -> if (lastVowel in BACK_VOWELS) 'a' else 'e'
          c in NARROW_VOWELS ->
            when {
              lastVowel in BACK_VOWELS && lastVowel in ROUNDED_VOWELS -> 'u'
              lastVowel in BACK_VOWELS -> 'ı'
              lastVowel in ROUNDED_VOWELS -> 'ü'
              else -> 'i'
            }
          else -> c
        }
      if (fittedChar in VOWELS) lastVowel = fittedChar
      out.append(fittedChar)
    }
    return out.toString()
  }

  /**
   * [suffix] with the buffer letter the reading needs. After a vowel: the ordinal drops its first
   * vowel ("2'nci"), the genitive takes n ("6'nın"), a possessive before a case ending takes s
   * ("2'sinde") and any other suffix starting with a vowel takes y ("2'ye"). After a consonant
   * these buffers are dropped again ("4'ün", "4'e") and the ordinal gets its vowel ("4'üncü").
   */
  private fun withBuffer(
    suffix: String,
    endsInVowel: Boolean,
  ): String {
    val narrow = { i: Int -> i < suffix.length && suffix[i] in NARROW_VOWELS }
    val vowel = { i: Int -> i < suffix.length && suffix[i] in VOWELS }
    val ordinal = (narrow(0) && suffix.startsWith("nc", 1) && narrow(3)) || (suffix.startsWith("nc") && narrow(2))
    if (ordinal) {
      return when {
        endsInVowel -> suffix.trimStart { it in NARROW_VOWELS }
        suffix[0] == 'n' -> "i$suffix"
        else -> suffix
      }
    }
    if (endsInVowel && vowel(0)) {
      val buffer =
        when {
          narrow(0) && suffix.length == 2 && suffix[1] == 'n' -> 'n'
          narrow(0) && suffix.length > 2 && suffix[1] == 'n' -> 's'
          else -> 'y'
        }
      return buffer + suffix
    }
    if (!endsInVowel && suffix.length >= 2 && vowel(1)) {
      val buffered = suffix[0] == 'y' || (suffix[0] == 'n' && narrow(1) && suffix.length == 3 && suffix[2] == 'n') || (suffix[0] == 's' && narrow(1))
      if (buffered) return suffix.substring(1)
    }
    return suffix
  }

  /**
   * The last word of [number] read in Turkish, or null when it cannot be worked out. Groups of
   * exactly three digits after ".", "," or an apostrophe are thousands ("2.000" is "iki bin",
   * "1.000.000" is "bir milyon"). A time ("12:30") and a decimal part of another length ("3,14")
   * end in the reading of their last group that is not zero.
   */
  private fun lastWord(number: String): String? {
    if (':' !in number && number.contains(thousandsGrouped)) {
      val digits = number.filter { it.isDigit() }
      if (digits.length > MAX_DIGITS) return null
      return lastWordOf(digits.fold(0L) { acc, c -> acc * 10 + c.digitToInt() })
    }
    val groups = number.split('.', ',', ':', '\'', '’').filter { it.isNotEmpty() }
    val group = groups.lastOrNull { group -> group.any { it.digitToInt() != 0 } } ?: return if (groups.isEmpty()) null else "sıfır"
    if (group.length > MAX_DIGITS) return null
    return lastWordOf(group.fold(0L) { acc, c -> acc * 10 + c.digitToInt() })
  }

  /** A number whose groups after the first are all exactly three digits long ("2.000", "10,000", "1'234'567"). */
  private val thousandsGrouped = Regex("^\\d{1,3}(?:[.,'’]\\d{3})+$")

  private fun lastWordOf(value: Long): String =
    when {
      value == 0L -> "sıfır"
      value % 10 != 0L -> units[(value % 10).toInt()]
      value % 100 != 0L -> tens[((value / 10) % 10).toInt()]
      value % 1_000 != 0L -> "yüz"
      value % 1_000_000 != 0L -> "bin"
      value % 1_000_000_000 != 0L -> "milyon"
      else -> "milyar"
    }

  /**
   * [value] (0 to 999 999) read in Turkish, in lowercase words: 3 is "üç", 1975 is "bin dokuz yüz
   * yetmiş beş", 2000 is "iki bin".
   */
  fun spoken(value: Long): String? {
    if (value !in 0 until 1_000_000) return null
    if (value == 0L) return "sıfır"
    val words = mutableListOf<String>()
    val thousands = (value / 1_000).toInt()
    if (thousands > 1) words += belowThousand(thousands)
    if (thousands >= 1) words += "bin"
    words += belowThousand((value % 1_000).toInt())
    return words.joinToString(" ")
  }

  private fun belowThousand(value: Int): List<String> {
    val words = mutableListOf<String>()
    val hundreds = value / 100
    if (hundreds > 1) words += units[hundreds]
    if (hundreds >= 1) words += "yüz"
    if ((value / 10) % 10 > 0) words += tens[(value / 10) % 10]
    if (value % 10 > 0) words += units[value % 10]
    return words
  }
}
