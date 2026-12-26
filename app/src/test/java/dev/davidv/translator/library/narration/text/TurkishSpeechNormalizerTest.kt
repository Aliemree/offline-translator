package dev.davidv.translator.library.narration.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

class TurkishSpeechNormalizerTest {
  private val abbreviationCases =
    listOf(
      "Dr. Ayşe geldi." to "Doktor Ayşe geldi.",
      "Prof. Dr. Ali Yılmaz konuştu." to "Profesör Doktor Ali Yılmaz konuştu.",
      "Kalem, defter vb. aldık." to "Kalem, defter ve benzeri aldık.",
      "Elma, armut vs." to "Elma, armut vesaire.",
      "Örn. şu cümle." to "Örneğin şu cümle.",
      "T.C. Anayasası" to "Türkiye Cumhuriyeti Anayasası",
      "M.Ö. 500 yılında" to "milattan önce beş yüz yılında",
      "Hz. Ömer" to "Hazreti Ömer",
      "bkz. s. 45" to "bakınız sayfa kırk beş",
      "No. 7" to "numara yedi",
      "Dr.'a sordum." to "Doktora sordum.",
      "Ali s. dedi." to "Ali s. dedi.",
      "No. bir" to "No. bir",
      "s harfi" to "s harfi",
      "Doç. Dr. Can Er" to "Doçent Doktor Can Er",
      "Prof.Dr. Ali" to "Profesör Doktor Ali",
      "örn. elma" to "örneğin elma",
      "Bkz. ek." to "Bakınız ek.",
      "M.S. 330 yılında" to "milattan sonra üç yüz otuz yılında",
      "M.S. Lewis geldi." to "M.S. Lewis geldi.",
      "s.45" to "sayfa kırk beş",
      "Galatasaray vs. Fenerbahçe" to "Galatasaray vs. Fenerbahçe",
      "Dr. geldi." to "Dr. geldi.",
      "yy. sonları" to "yüzyıl sonları",
      "T.C.'nin sınırları" to "Türkiye Cumhuriyetinin sınırları",
      "Kalem vb." to "Kalem ve benzeri.",
      "Mr. Smith" to "Mr. Smith",
      "vb.ler" to "vb.ler",
    )

  private val romanCases =
    listOf(
      "II. Abdülhamit tahta çıktı." to "İkinci Abdülhamit tahta çıktı.",
      "Sultan V. Mehmet" to "Sultan Beşinci Mehmet",
      "XIX. yüzyıl" to "on dokuzuncu yüzyıl",
      "XIX. yy. sonları" to "on dokuzuncu yüzyıl sonları",
      "Bölüm IV" to "Bölüm dört",
      "IV. bölüm" to "dördüncü bölüm",
      "II. kitabın" to "ikinci kitabın",
      "I am here." to "I am here.",
      "V harfi" to "V harfi",
      "CD çalar" to "CD çalar",
      "MIX kaydı" to "MIX kaydı",
      "IIII. kat" to "IIII. kat",
      "M. Kemal geldi." to "M. Kemal geldi.",
      "C. S. Lewis" to "C. S. Lewis",
      "D. H. Lawrence" to "D. H. Lawrence",
      "V. Hugo" to "V. Hugo",
      "XIV. Louis" to "On dördüncü Louis",
      "Cilt III" to "Cilt üç",
      "Kısım XII" to "Kısım on iki",
      "XX. yüzyılda" to "yirminci yüzyılda",
      "XX yüzyıl" to "yirminci yüzyıl",
      "Kral X. Charles" to "Kral Onuncu Charles",
      "V. yüzyıl" to "beşinci yüzyıl",
      "Bölüm IV'te" to "Bölüm dörtte",
      "III. cilt" to "üçüncü cilt",
      "L. Tolstoy" to "L. Tolstoy",
      "Bölüm C" to "Bölüm C",
      "I. ve II. Dünya Savaşları" to "Birinci ve İkinci Dünya Savaşları",
      "I. Dünya Savaşı başladı." to "Birinci Dünya Savaşı başladı.",
      "I. Meşrutiyet" to "Birinci Meşrutiyet",
      "V. Ordu" to "Beşinci Ordu",
      "X. Kolordu" to "Onuncu Kolordu",
      "I. Kitap" to "Birinci Kitap",
      "I. Perde" to "Birinci Perde",
      "V. sınıf" to "beşinci sınıf",
      "I. derece" to "birinci derece",
      "I. Haçlı Seferi" to "Birinci Haçlı Seferi",
      "I., II. ve III. Ordu" to "Birinci, İkinci ve Üçüncü Ordu",
      "V. Dünya" to "V. Dünya",
      "I. Ali" to "I. Ali",
      "XIX. 12" to "XIX. on iki",
      "II. Birlik" to "İkinci Birlik",
      "II. Binbaşı" to "İkinci Binbaşı",
      "II. Yüzbaşı Ali" to "İkinci Yüzbaşı Ali",
      "II. Onur" to "İkinci Onur",
    )

  private val dateTimeCases =
    listOf(
      "29.10.1923" to "yirmi dokuz Ekim bin dokuz yüz yirmi üç",
      "29/10/1923" to "yirmi dokuz Ekim bin dokuz yüz yirmi üç",
      "1.1.2000" to "bir Ocak iki bin",
      "29.10.1923'te" to "yirmi dokuz Ekim bin dokuz yüz yirmi üçte",
      "14:30" to "on dört otuz",
      "09:05" to "dokuz sıfır beş",
      "saat 14.30'da" to "saat on dört otuzda",
      "32.10.1923" to "32.10.1923",
      "12.13.2000" to "12.13.2000",
      "25:70" to "25:70",
      "15.07.2016 gecesi" to "on beş Temmuz iki bin on altı gecesi",
      "Toplantı 10:00'da başladı." to "Toplantı onda başladı.",
      "Saat 23:59" to "Saat yirmi üç elli dokuz",
      "14.30 sularında" to "on dört nokta otuz sularında",
      "1/2/2003" to "bir Şubat iki bin üç",
      "29.10/1923" to "29.10/1923",
      "24:00" to "24:00",
      "31.12.1999'da" to "otuz bir Aralık bin dokuz yüz doksan dokuzda",
      "12:30:15" to "12:30:15",
      "32/10/1923'te" to "32/10/1923'te",
    )

  private val currencyPercentUnitCases =
    listOf(
      "50 TL" to "elli lira",
      "₺50" to "elli lira",
      "$20" to "yirmi dolar",
      "€15" to "on beş avro",
      "£3" to "üç sterlin",
      "12,50 TL" to "on iki lira elli kuruş",
      "1.250 TL" to "bin iki yüz elli lira",
      "50 TL'ye" to "elli TL'ye",
      "%25" to "yüzde yirmi beş",
      "% 25" to "yüzde yirmi beş",
      "%25'i" to "yüzde yirmi beşi",
      "%3,5" to "yüzde üç virgül beş",
      "5 km" to "beş kilometre",
      "3,5 kg" to "üç virgül beş kilogram",
      "20 °C" to "yirmi santigrat derece",
      "90°" to "doksan derece",
      "15 dk" to "on beş dakika",
      "5 km'lik" to "beş kilometrelik",
      "m harfi" to "m harfi",
      "km yol" to "km yol",
      "20 $" to "yirmi dolar",
      "50₺" to "elli lira",
      "10,00 TL" to "on lira",
      "5-10 km" to "beşten ona kilometre",
      "2 sa 15 dk" to "iki saat on beş dakika",
      "100 g un" to "yüz gram un",
      "5 m. uzakta" to "beş metre uzakta",
      "5G ağı" to "5G ağı",
      "1.250,75 TL" to "bin iki yüz elli lira yetmiş beş kuruş",
      "TL kuru" to "TL kuru",
      "1° Kanije ordugâhı" to "bir° Kanije ordugâhı",
      "açı 108°." to "açı yüz sekiz derece.",
      "25% indirim" to "yüzde yirmi beş indirim",
      "12,5%" to "yüzde on iki virgül beş",
      "25%'i" to "yüzde yirmi beşi",
      "-5 derece" to "eksi beş derece",
      "-5 °C" to "eksi beş santigrat derece",
    )

  private val suffixedCases =
    listOf(
      "1923'te" to "bin dokuz yüz yirmi üçte",
      "3'ü" to "üçü",
      "4'e" to "dörde",
      "1990'larda" to "bin dokuz yüz doksanlarda",
      "5'inci" to "beşinci",
      "2'nci" to "ikinci",
      "4'üncü" to "dördüncü",
      "100'ün" to "yüzün",
      "1.000'den" to "binden",
      "6'ncı" to "altıncı",
      "2000'li yıllar" to "iki binli yıllar",
      "1'den" to "birden",
      "40'ı" to "kırkı",
      "COVID-19'a" to "COVID-19'a",
      "60'ta" to "altmışta",
      "9’u" to "dokuzu",
    )

  private val ordinalCases =
    listOf(
      "1. Dünya Savaşı başladı." to "Birinci Dünya Savaşı başladı.",
      "19. yüzyıl" to "on dokuzuncu yüzyıl",
      "3. bölümde" to "üçüncü bölümde",
      "1923. yıl" to "bin dokuz yüz yirmi üçüncü yıl",
      "Cumhuriyet 1923." to "Cumhuriyet bin dokuz yüz yirmi üç.",
      "2. kat" to "ikinci kat",
      "10. Yıl Marşı" to "Onuncu Yıl Marşı",
      "21. yüzyılda" to "yirmi birinci yüzyılda",
      "4. maddeye" to "dördüncü maddeye",
      "100. yıl" to "yüzüncü yıl",
      "1. sınıf" to "birinci sınıf",
      "Olay 1923. Sonra" to "Olay bin dokuz yüz yirmi üç. Sonra",
      "Toplam 5." to "Toplam beş.",
      "1., 2. ve 3. maddeler" to "birinci, ikinci ve üçüncü maddeler",
      "1. ve 2. Dünya Savaşları" to "Birinci ve İkinci Dünya Savaşları",
    )

  private val rangeCases =
    listOf(
      "1914-1918 yılları arasında" to "bin dokuz yüz on dört ile bin dokuz yüz on sekiz yılları arasında",
      "1914–1918 arası" to "bin dokuz yüz on dört ile bin dokuz yüz on sekiz arası",
      "45-50 sayfa" to "kırk beşten elliye sayfa",
      "s. 12-14" to "sayfa on ikiden on dörde",
      "1-2 gün" to "birden ikiye gün",
      "3-1 yendi" to "üç-bir yendi",
      "10–20 arasında" to "on ile yirmi arasında",
      "1950-1960 yıllarında" to "bin dokuz yüz elli ile bin dokuz yüz altmış yıllarında",
      "05-10" to "sıfır beş-on",
      "1-2-3" to "bir-iki-üç",
      "100-200 kişi" to "yüzden iki yüze kişi",
      "1914-1918'de" to "bin dokuz yüz on dört-bin dokuz yüz on sekizde",
      "2-3 kez" to "ikiden üçe kez",
      "1.000-2.000 kişi" to "binden iki bine kişi",
      "1914 -1918" to "bin dokuz yüz on dörtten bin dokuz yüz on sekize",
      "1914 -1918 yılları" to "bin dokuz yüz on dört ile bin dokuz yüz on sekiz yılları",
      "Skor 3 -1" to "Skor üç -bir",
    )

  private val remainingCases =
    listOf(
      "1.250.000 kişi" to "bir milyon iki yüz elli bin kişi",
      "1.5 kat" to "bir nokta beş kat",
      "0532 123 45 67" to "sıfır beş üç iki yüz yirmi üç kırk beş altmış yedi",
      "A4 kâğıt" to "A4 kâğıt",
      "COVID-19 salgını" to "COVID-19 salgını",
      "H2O" to "H2O",
      "0" to "sıfır",
      "1234567" to "bir milyon iki yüz otuz dört bin beş yüz altmış yedi",
      "3,14" to "üç virgül on dört",
      "42 kişi" to "kırk iki kişi",
      "Sayı: 7" to "Sayı: yedi",
      "5km" to "5km",
      "v2.0" to "v2.0",
      "2+2=4" to "iki+iki=dört",
      "1.000.000" to "bir milyon",
      "007" to "sıfır sıfır yedi",
      "22/11-115" to "22/11-115",
      "Luka 24:36-43" to "Luka 24:36-43",
      "ISBN 9789750719387" to "ISBN dokuz yedi sekiz dokuz yedi beş sıfır yedi bir dokuz üç sekiz yedi",
      "ISBN: 3-89423-097-5" to "ISBN: üç-sekiz dokuz dört iki üç-sıfır dokuz yedi-beş",
      "ISBN-13: 978-975-07-1938-7" to "ISBN-13: dokuz yedi sekiz-dokuz yedi beş-sıfır yedi-bir dokuz üç sekiz-yedi",
      "ISBN 0-306-40615-X" to "ISBN sıfır-üç sıfır altı-dört sıfır altı bir beş-X",
      "(-3,5)" to "(eksi üç virgül beş)",
      "Ali -5 aldı" to "Ali eksi beş aldı",
      "5 - 3" to "beş - üç",
      "a-5" to "a-5",
      "No.  5" to "numara beş",
      "s.  45" to "sayfa kırk beş",
    )

  private val compositeCases =
    listOf(
      "Dr. Ayşe, 29 Ekim 1923'te II. kitabın %75'ini okudu." to
        "Doktor Ayşe, yirmi dokuz Ekim bin dokuz yüz yirmi üçte ikinci kitabın yüzde yetmiş beşini okudu.",
      "Prof. Dr. Ali, 1.1.2000'de %10 kazandı." to "Profesör Doktor Ali, bir Ocak iki binde yüzde on kazandı.",
      "XIX. yüzyılda 3. bölüm 45-50 sayfa." to "on dokuzuncu yüzyılda üçüncü bölüm kırk beşten elliye sayfa.",
      "Saat 14:30'da 50 TL ödedi." to "Saat on dört otuzda elli lira ödedi.",
      "Bkz. s. 12-14 ve 1923'teki olaylar." to "Bakınız sayfa on ikiden on dörde ve bin dokuz yüz yirmi üçteki olaylar.",
      "Sultan V. Mehmet 1909'da tahta çıktı." to "Sultan Beşinci Mehmet bin dokuz yüz dokuzda tahta çıktı.",
      "M.Ö. 5. yüzyılda yaşadı." to "milattan önce beşinci yüzyılda yaşadı.",
      "Hz. Ömer 634-644 yılları arasında halifeydi." to
        "Hazreti Ömer altı yüz otuz dört ile altı yüz kırk dört yılları arasında halifeydi.",
      "Ev 5 km uzakta, fiyatı ₺1.250." to "Ev beş kilometre uzakta, fiyatı bin iki yüz elli lira.",
      "Bölüm IV: 1914–1918 arası." to "Bölüm dört: bin dokuz yüz on dört ile bin dokuz yüz on sekiz arası.",
      "Dr. Can, 20 °C'de 2 sa bekledi." to "Doktor Can, yirmi santigrat derecede iki saat bekledi.",
      "T.C. 29.10.1923'te kuruldu." to "Türkiye Cumhuriyeti yirmi dokuz Ekim bin dokuz yüz yirmi üçte kuruldu.",
      "1. Dünya Savaşı 1914'te başladı." to "Birinci Dünya Savaşı bin dokuz yüz on dörtte başladı.",
      "Nüfusun %3,5'i 0532 123 45 67 numarasını aradı." to
        "Nüfusun yüzde üç virgül beşi sıfır beş üç iki yüz yirmi üç kırk beş altmış yedi numarasını aradı.",
      "" to "",
      "Ali  ve   Veli" to "Ali ve Veli",
    )

  private val symbolCases =
    listOf(
      "3×4" to "üç çarpı dört",
      "8 ÷ 2" to "sekiz bölü iki",
      "5±1" to "beş artı eksi bir",
      "3<5 ve 7 > 2" to "üç küçüktür beş ve yedi büyüktür iki",
      "a<b>c" to "a b c",
      "Dedi ki: “evet” — sonra «hayır»." to "Dedi ki: evet, sonra hayır.",
      "— Evet, dedi." to "Evet, dedi.",
      "Ankara–İstanbul yolu" to "Ankara–İstanbul yolu",
      "Ankara – İstanbul yolu" to "Ankara, İstanbul yolu",
      "Madde • bir [not]" to "Madde bir not",
      "§ 12 ve ¶ 3" to "madde on iki ve paragraf üç",
      "bu § ile" to "bu madde ile",
      "§a" to "a",
      "Not™ ve Marka® ©" to "Not ve Marka",
      "↑ yukarı → sağ" to "yukarı sağ",
      "‘evet’ dedi, Ankara’da kaldı." to "evet dedi, Ankara’da kaldı.",
      "Straße ve Æsir" to "Strasse ve Aesir",
      "Øresund, Łódź, Đoković, Œuvre" to "Öresund, Lódź, Doković, Oeuvre",
      "Sayfa\u00A045" to "Sayfa kırk beş",
      "1914–1918 savaşı" to "bin dokuz yüz on dörtten bin dokuz yüz on sekize savaşı",
      "20 °C ölçüldü." to "yirmi santigrat derece ölçüldü.",
      "“1923’te” dedi" to "bin dokuz yüz yirmi üçte dedi",
      "Bkz. «s. 45»" to "Bakınız sayfa kırk beş",
      "1914 – 1918 savaşı" to "bin dokuz yüz on dörtten bin dokuz yüz on sekize savaşı",
      "s. 12 – 15" to "sayfa on ikiden on beşe",
      "12—15" to "on ikiden on beşe",
      "5 ≤ 7 ve 9≥2" to "beş küçük eşit yedi ve dokuz büyük eşit iki",
      "a ≤ b" to "a b",
      "≈ 5 km" to "yaklaşık beş kilometre",
      "1½ saat ve ½ ekmek" to "bir buçuk saat ve yarım ekmek",
      "2¼ yıl ve ¼ ekmek" to "iki tam dörtte bir yıl ve çeyrek ekmek",
      "3¾ ve ¾ saat" to "üç tam dörtte üç ve üç çeyrek saat",
      "2¼ km yürüdü" to "iki tam dörtte bir kilometre yürüdü",
      "1½ kg un ve 3¾m ip" to "bir buçuk kilogram un ve üç tam dörtte üç metre ip",
      "2½ saat" to "iki buçuk saat",
      "√9" to "karekök dokuz",
      "bitti[1] ve sonra" to "bitti ve sonra",
      "bitti[1][2] ve" to "bitti ve",
      "Böyle dedi.[2]" to "Böyle dedi.",
      "Böyle dedi [3]." to "Böyle dedi.",
      "[1] Kaynak kitap" to "bir Kaynak kitap",
    )

  private val allCases =
    abbreviationCases + romanCases + dateTimeCases + currencyPercentUnitCases + suffixedCases +
      ordinalCases + rangeCases + remainingCases + compositeCases + symbolCases

  /** Inputs whose first pass once left a rewritable token behind. */
  private val idempotenceProbes =
    listOf(
      "I °C0 12 II. ₺ 3,5", "1 XIX. 3,5 yüzyıl \$I ", "Ekim  'de XIX. 05", "0 XIX. 2 1", "X s.  0Ali'üV: ",
      "Sultan No.    1.250M.Ö.Bölüm ", "XIX. %5", "II. -5 kişi", "XIX. ISBN 975-08", "I. ve 5. Ordu",
      "XIX. 5'te", "XIX. 5. madde", "XIX. 1990'larda", "XIX. 2'nci", "II. -5", "Skor 3 -1 oldu",
      "Skor 3 – 1 oldu", "12 —", "¶ 4. madde", "22/11 – 115", "1918 – 1914", "dedi—12 kişi",
    )

  /** Letter runs a table expansion may replace: abbreviation pieces, units, currency codes. */
  private val expandedRuns =
    setOf(
      "Dr", "Prof", "Doç", "Hz", "vb", "Vb", "vs", "Vs", "bkz", "Bkz", "örn", "Örn", "yy", "Yy",
      "T", "C", "M", "Ö", "S", "s", "No",
      "km", "m", "cm", "mm", "kg", "g", "lt", "sn", "dk", "sa", "TL",
    )

  private val strictRoman = Regex("M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")

  private fun check(cases: List<Pair<String, String>>) {
    assertTrue("at least 12 cases per category", cases.size >= 12)
    val failures =
      cases.mapNotNull { (input, expected) ->
        val actual = TurkishSpeechNormalizer.normalize(input)
        if (actual == expected) null else "\"$input\" -> \"$actual\" (expected \"$expected\")"
      }
    if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
  }

  /** Letters outside Turkish that the normalizer spells with their closest Latin letters. */
  private val foreignLetters =
    mapOf(
      'ß' to "ss", 'Æ' to "Ae", 'æ' to "ae", 'Ø' to "Ö", 'ø' to "ö", 'Œ' to "Oe", 'œ' to "oe",
      'Ł' to "L", 'ł' to "l", 'Đ' to "D", 'đ' to "d",
    )

  private fun transliterated(s: String): String = buildString { for (c in s) append(foreignLetters[c] ?: c) }

  private fun letterRuns(s: String): List<String> = Regex("""\p{L}+""").findAll(s).map { it.value }.toList()

  private fun isExpandable(run: String): Boolean = run in expandedRuns || (run.isNotEmpty() && strictRoman.matches(run))

  /**
   * Returns null when every non-table letter run of [input], with foreign letters spelled as the
   * normalizer spells them, appears in [output] in the same order.
   */
  private fun lostRun(
    input: String,
    output: String,
  ): String? {
    var from = 0
    for (run in letterRuns(transliterated(input))) {
      if (isExpandable(run)) continue
      val at = output.indexOf(run, from)
      if (at < 0) return run
      from = at + run.length
    }
    return null
  }

  @Test
  fun tableHasAtLeast150Cases() {
    assertTrue("cases: ${allCases.size}", allCases.size >= 150)
  }

  @Test
  fun abbreviations() = check(abbreviationCases)

  @Test
  fun romanNumerals() = check(romanCases)

  @Test
  fun datesAndTimes() = check(dateTimeCases)

  @Test
  fun currencyPercentUnits() = check(currencyPercentUnitCases)

  @Test
  fun suffixedNumbers() = check(suffixedCases)

  @Test
  fun ordinals() = check(ordinalCases)

  @Test
  fun ranges() = check(rangeCases)

  @Test
  fun remainingNumbers() = check(remainingCases)

  @Test
  fun composite() = check(compositeCases)

  @Test
  fun symbolsAndForeignLetters() = check(symbolCases)

  @Test
  fun idempotentOnAllCases() {
    val failures =
      (allCases.map { it.first } + idempotenceProbes).mapNotNull { input ->
        val once = TurkishSpeechNormalizer.normalize(input)
        val twice = TurkishSpeechNormalizer.normalize(once)
        if (once == twice) null else "\"$input\": \"$once\" -> \"$twice\""
      }
    if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
  }

  @Test
  fun noLetterWordLost() {
    val failures =
      (allCases.map { it.first } + idempotenceProbes).mapNotNull { input ->
        val output = TurkishSpeechNormalizer.normalize(input)
        lostRun(input, output)?.let { "\"$input\" -> \"$output\" lost \"$it\"" }
      }
    if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
  }

  @Test
  fun stepsKeepOrderAndEachStepIsTotal() {
    val steps: List<(String) -> String> =
      listOf(
        TurkishSpeechNormalizer::operators,
        TurkishSpeechNormalizer::symbols,
        TurkishSpeechNormalizer::abbreviations,
        TurkishSpeechNormalizer::romanNumerals,
        TurkishSpeechNormalizer::codesAndSigns,
        TurkishSpeechNormalizer::datesAndTimes,
        TurkishSpeechNormalizer::currencyPercentUnits,
        TurkishSpeechNormalizer::suffixedNumbers,
        TurkishSpeechNormalizer::ordinals,
        TurkishSpeechNormalizer::ranges,
        TurkishSpeechNormalizer::remainingNumbers,
      )
    for ((input, expected) in allCases) {
      val chained = steps.fold(Regex("[ \t]{2,}").replace(input, " ")) { text, step -> step(text) }
      assertEquals(input, expected, Regex("""\s{2,}""").replace(chained, " "))
    }
  }

  @Test
  fun neverThrows() {
    val alphabet =
      "0123456789012345678901234567890123456789...,,,%₺$€£''--––//::      " +
        "aeıioöuüçğşAEIİOÖUÜÇĞŞTLCDMVXkmsgdbyNrv°" +
        "×÷<>±“”«»‘’—–•§¶©[]ßØŁĐÆŒ≤≥≈½¼¾√\u00A0"
    val steps: List<(String) -> String> =
      listOf(
        TurkishSpeechNormalizer::operators,
        TurkishSpeechNormalizer::symbols,
        TurkishSpeechNormalizer::abbreviations,
        TurkishSpeechNormalizer::romanNumerals,
        TurkishSpeechNormalizer::codesAndSigns,
        TurkishSpeechNormalizer::datesAndTimes,
        TurkishSpeechNormalizer::currencyPercentUnits,
        TurkishSpeechNormalizer::suffixedNumbers,
        TurkishSpeechNormalizer::ordinals,
        TurkishSpeechNormalizer::ranges,
        TurkishSpeechNormalizer::remainingNumbers,
      )
    val random = Random(20261223L)
    repeat(5000) {
      val length = random.nextInt(40)
      val input = buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
      try {
        // Every step but symbols (index 1) keeps some text; symbols may empty a text of marks alone.
        for ((index, step) in steps.withIndex()) {
          val output = step(input)
          if (index != 1) assertTrue(input.isEmpty() || output.isNotEmpty())
        }
        val output = TurkishSpeechNormalizer.normalize(input)
        lostRun(input, output)?.let { fail("\"$input\" -> \"$output\" lost \"$it\"") }
      } catch (e: RuntimeException) {
        throw AssertionError("\"$input\" threw $e", e)
      }
    }
  }

  @Test
  fun circumflexFoldedForSpeechOnly() {
    assertEquals("kitab, ilim ve Hulasa; İman Usul", TurkishSpeechNormalizer.foldCircumflex("kitâb, ilîm ve Hulâsa; Îmân Usûl"))
    assertEquals("Adet İMAN Ummet", TurkishSpeechNormalizer.foldCircumflex("Âdet ÎMAN Ûmmet"))
    // The general Turkish rules keep the mark: only Ottoman narration folds it.
    assertEquals("kâğıt", TurkishSpeechNormalizer.normalize("kâğıt"))
    val plain = "Bu kitap"
    assertSame(plain, TurkishSpeechNormalizer.foldCircumflex(plain))
  }
}
