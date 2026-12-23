package dev.davidv.translator.library.narration.text

/** Spells numbers as Turkish words for speech synthesis. */
object TurkishNumberSpeller {
  const val MAX: Long = 1_000_000_000_000_000L

  private const val MAX_DIGITS = 16
  private const val MAX_FRACTION_CARDINAL_DIGITS = 3

  private val ones = listOf("", "bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz")
  private val tens = listOf("", "on", "yirmi", "otuz", "kırk", "elli", "altmış", "yetmiş", "seksen", "doksan")
  private val digitWords = listOf("sıfır") + ones.drop(1)

  private val scales =
    listOf(
      1_000_000_000_000_000L to "katrilyon",
      1_000_000_000_000L to "trilyon",
      1_000_000_000L to "milyar",
      1_000_000L to "milyon",
    )

  private val ordinals =
    mapOf(
      "bir" to "birinci", "iki" to "ikinci", "üç" to "üçüncü", "dört" to "dördüncü",
      "beş" to "beşinci", "altı" to "altıncı", "yedi" to "yedinci", "sekiz" to "sekizinci",
      "dokuz" to "dokuzuncu", "on" to "onuncu", "yirmi" to "yirminci", "otuz" to "otuzuncu",
      "kırk" to "kırkıncı", "elli" to "ellinci", "altmış" to "altmışıncı", "yetmiş" to "yetmişinci",
      "seksen" to "sekseninci", "doksan" to "doksanıncı", "yüz" to "yüzüncü", "bin" to "bininci",
      "milyon" to "milyonuncu", "milyar" to "milyarıncı", "trilyon" to "trilyonuncu",
      "katrilyon" to "katrilyonuncu", "sıfır" to "sıfırıncı",
    )

  private val ablatives =
    mapOf(
      "sıfır" to "sıfırdan", "bir" to "birden", "iki" to "ikiden", "üç" to "üçten",
      "dört" to "dörtten", "beş" to "beşten", "altı" to "altıdan", "yedi" to "yediden",
      "sekiz" to "sekizden", "dokuz" to "dokuzdan", "on" to "ondan", "yirmi" to "yirmiden",
      "otuz" to "otuzdan", "kırk" to "kırktan", "elli" to "elliden", "altmış" to "altmıştan",
      "yetmiş" to "yetmişten", "seksen" to "seksenden", "doksan" to "doksandan", "yüz" to "yüzden",
      "bin" to "binden", "milyon" to "milyondan", "milyar" to "milyardan", "trilyon" to "trilyondan",
      "katrilyon" to "katrilyondan",
    )

  private val datives =
    mapOf(
      "sıfır" to "sıfıra", "bir" to "bire", "iki" to "ikiye", "üç" to "üçe",
      "dört" to "dörde", "beş" to "beşe", "altı" to "altıya", "yedi" to "yediye",
      "sekiz" to "sekize", "dokuz" to "dokuza", "on" to "ona", "yirmi" to "yirmiye",
      "otuz" to "otuza", "kırk" to "kırka", "elli" to "elliye", "altmış" to "altmışa",
      "yetmiş" to "yetmişe", "seksen" to "seksene", "doksan" to "doksana", "yüz" to "yüze",
      "bin" to "bine", "milyon" to "milyona", "milyar" to "milyara", "trilyon" to "trilyona",
      "katrilyon" to "katrilyona",
    )

  private const val VOWELS = "aeıioöuü"

  private val grouped = Regex("""\d{1,3}(\.\d{3})+""")
  private val groupedWithFraction = Regex("""(\d{1,3}(?:\.\d{3})+),(\d+)""")
  private val commaDecimal = Regex("""(\d+),(\d+)""")
  private val dotDecimal = Regex("""(\d+)\.(\d+)""")
  private val plainDigits = Regex("""\d+""")

  fun cardinal(n: Long): String {
    require(n in 0..MAX) { "number out of range: $n" }
    if (n == 0L) return digitWords[0]
    val words = ArrayList<String>()
    var rest = n
    for ((value, name) in scales) {
      val group = (rest / value).toInt()
      rest %= value
      if (group > 0) {
        words.add(below1000(group))
        words.add(name)
      }
    }
    val thousands = (rest / 1000).toInt()
    rest %= 1000
    if (thousands > 0) {
      if (thousands != 1) words.add(below1000(thousands))
      words.add("bin")
    }
    if (rest > 0) words.add(below1000(rest.toInt()))
    return words.joinToString(" ")
  }

  fun ordinal(n: Long): String {
    val words = cardinal(n).split(' ')
    val last = words.last()
    return (words.dropLast(1) + ordinals.getValue(last)).joinToString(" ")
  }

  fun decimal(
    integerDigits: String,
    fractionDigits: String,
    separatorWord: String = "virgül",
  ): String {
    require(integerDigits.isNotEmpty() && integerDigits.all { it in '0'..'9' }) { "not a digit string: $integerDigits" }
    require(fractionDigits.isNotEmpty() && fractionDigits.all { it in '0'..'9' }) { "not a digit string: $fractionDigits" }
    val integer = integerPart(integerDigits)
    val trimmed = fractionDigits.trimStart('0')
    val zeros = fractionDigits.length - trimmed.length
    val fraction = ArrayList<String>()
    repeat(zeros) { fraction.add(digitWords[0]) }
    if (trimmed.isNotEmpty()) {
      fraction.add(
        if (trimmed.length <= MAX_FRACTION_CARDINAL_DIGITS) cardinal(trimmed.toLong()) else digits(trimmed),
      )
    }
    return listOf(integer, separatorWord).plus(fraction).joinToString(" ")
  }

  fun digits(s: String): String {
    require(s.all { it in '0'..'9' }) { "not a digit string: $s" }
    return s.map { digitWords[it - '0'] }.joinToString(" ")
  }

  fun numeral(token: String): String? {
    if (plainDigits.matches(token)) return integerPart(token)
    if (grouped.matches(token) && token[0] != '0') return integerPart(token.replace(".", ""))
    groupedWithFraction.matchEntire(token)?.let { m ->
      if (m.groupValues[1][0] != '0') {
        return decimal(m.groupValues[1].replace(".", ""), m.groupValues[2], "virgül")
      }
    }
    commaDecimal.matchEntire(token)?.let { return decimal(it.groupValues[1], it.groupValues[2], "virgül") }
    dotDecimal.matchEntire(token)?.let { return decimal(it.groupValues[1], it.groupValues[2], "nokta") }
    return null
  }

  fun withSuffix(
    spoken: String,
    suffix: String,
  ): String {
    val splitAt = spoken.lastIndexOf(' ') + 1
    val head = spoken.substring(0, splitAt)
    val last = spoken.substring(splitAt)
    val stem = if (last == "dört" && suffix.isNotEmpty() && suffix[0] in VOWELS) "dörd" else last
    return head + stem + suffix
  }

  fun ablative(spoken: String): String = declined(spoken, ablatives)

  fun dative(spoken: String): String = declined(spoken, datives)

  private fun declined(
    spoken: String,
    table: Map<String, String>,
  ): String {
    val splitAt = spoken.lastIndexOf(' ') + 1
    val last = spoken.substring(splitAt)
    val form = requireNotNull(table[last]) { "not a number word: $last" }
    return spoken.substring(0, splitAt) + form
  }

  private fun integerPart(digitString: String): String {
    val leadingZero = digitString.length > 1 && digitString[0] == '0'
    if (leadingZero || digitString.length > MAX_DIGITS) return digits(digitString)
    val value = digitString.toLong()
    return if (value > MAX) digits(digitString) else cardinal(value)
  }

  private fun below1000(n: Int): String {
    val hundreds = n / 100
    val head =
      when (hundreds) {
        0 -> ""
        1 -> "yüz"
        else -> ones[hundreds] + " yüz"
      }
    val tail = listOf(tens[n % 100 / 10], ones[n % 10]).filter { it.isNotEmpty() }.joinToString(" ")
    return listOf(head, tail).filter { it.isNotEmpty() }.joinToString(" ")
  }
}
