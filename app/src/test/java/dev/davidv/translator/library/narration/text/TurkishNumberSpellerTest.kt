package dev.davidv.translator.library.narration.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class TurkishNumberSpellerTest {
  private val under100 =
    listOf(
      "sıfır", "bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz",
      "on", "on bir", "on iki", "on üç", "on dört", "on beş", "on altı", "on yedi", "on sekiz", "on dokuz",
      "yirmi", "yirmi bir", "yirmi iki", "yirmi üç", "yirmi dört", "yirmi beş", "yirmi altı", "yirmi yedi", "yirmi sekiz", "yirmi dokuz",
      "otuz", "otuz bir", "otuz iki", "otuz üç", "otuz dört", "otuz beş", "otuz altı", "otuz yedi", "otuz sekiz", "otuz dokuz",
      "kırk", "kırk bir", "kırk iki", "kırk üç", "kırk dört", "kırk beş", "kırk altı", "kırk yedi", "kırk sekiz", "kırk dokuz",
      "elli", "elli bir", "elli iki", "elli üç", "elli dört", "elli beş", "elli altı", "elli yedi", "elli sekiz", "elli dokuz",
      "altmış", "altmış bir", "altmış iki", "altmış üç", "altmış dört", "altmış beş", "altmış altı", "altmış yedi", "altmış sekiz", "altmış dokuz",
      "yetmiş", "yetmiş bir", "yetmiş iki", "yetmiş üç", "yetmiş dört", "yetmiş beş", "yetmiş altı", "yetmiş yedi", "yetmiş sekiz", "yetmiş dokuz",
      "seksen", "seksen bir", "seksen iki", "seksen üç", "seksen dört", "seksen beş", "seksen altı", "seksen yedi", "seksen sekiz", "seksen dokuz",
      "doksan", "doksan bir", "doksan iki", "doksan üç", "doksan dört", "doksan beş", "doksan altı", "doksan yedi", "doksan sekiz", "doksan dokuz",
    )

  @Test
  fun cardinalZeroToNinetyNineLiteralTable() {
    assertEquals(100, under100.size)
    for (n in 0..99) assertEquals(under100[n], TurkishNumberSpeller.cardinal(n.toLong()))
  }

  @Test
  fun cardinalHundredsToThousand() {
    for (n in 100..999) {
      val head = if (n / 100 == 1) "yüz" else under100[n / 100] + " yüz"
      val expected = head + (if (n % 100 == 0) "" else " " + under100[n % 100])
      assertEquals(expected, TurkishNumberSpeller.cardinal(n.toLong()))
    }
    assertEquals("bin", TurkishNumberSpeller.cardinal(1000))
  }

  @Test
  fun cardinalSelectedLarge() {
    val c = TurkishNumberSpeller::cardinal
    assertEquals("bin bir", c(1001))
    assertEquals("bin yüz", c(1100))
    assertEquals("bin dokuz yüz yirmi üç", c(1923))
    assertEquals("iki bin", c(2000))
    assertEquals("iki bin yirmi dört", c(2024))
    assertEquals("on bin", c(10_000))
    assertEquals("yüz bir bin", c(101_000))
    assertEquals("bir milyon", c(1_000_000))
    assertEquals("bir milyon iki yüz elli bin", c(1_250_000))
    assertEquals("iki milyar bir", c(2_000_000_001))
    assertEquals("bir trilyon", c(1_000_000_000_000L))
    assertEquals("bir katrilyon", c(TurkishNumberSpeller.MAX))
    expectIae { c(TurkishNumberSpeller.MAX + 1) }
    expectIae { c(-1) }
  }

  @Test
  fun ordinalTable() {
    val o = TurkishNumberSpeller::ordinal
    assertEquals("sıfırıncı", o(0))
    assertEquals("birinci", o(1))
    assertEquals("üçüncü", o(3))
    assertEquals("dördüncü", o(4))
    assertEquals("altıncı", o(6))
    assertEquals("dokuzuncu", o(9))
    assertEquals("onuncu", o(10))
    assertEquals("on dokuzuncu", o(19))
    assertEquals("kırkıncı", o(40))
    assertEquals("altmışıncı", o(60))
    assertEquals("sekseninci", o(80))
    assertEquals("yüzüncü", o(100))
    assertEquals("bininci", o(1000))
    assertEquals("bin dokuz yüz yirmi üçüncü", o(1923))
    assertEquals("bir milyonuncu", o(1_000_000))
    val forms =
      mapOf(
        1L to "birinci", 2L to "ikinci", 3L to "üçüncü", 4L to "dördüncü", 5L to "beşinci", 6L to "altıncı",
        7L to "yedinci", 8L to "sekizinci", 9L to "dokuzuncu", 10L to "onuncu", 20L to "yirminci",
        30L to "otuzuncu", 40L to "kırkıncı", 50L to "ellinci", 60L to "altmışıncı", 70L to "yetmişinci",
        80L to "sekseninci", 90L to "doksanıncı", 100L to "yüzüncü", 1000L to "bininci",
        1_000_000L to "bir milyonuncu", 1_000_000_000L to "bir milyarıncı",
        1_000_000_000_000L to "bir trilyonuncu", TurkishNumberSpeller.MAX to "bir katrilyonuncu", 0L to "sıfırıncı",
      )
    assertEquals(25, forms.size)
    for ((n, expected) in forms) assertEquals(expected, o(n))
    expectIae { o(-1) }
    expectIae { o(TurkishNumberSpeller.MAX + 1) }
  }

  @Test
  fun decimals() {
    val d = TurkishNumberSpeller::decimal
    assertEquals("üç virgül beş", d("3", "5", "virgül"))
    assertEquals("üç virgül sıfır beş", d("3", "05", "virgül"))
    assertEquals("sıfır virgül yirmi beş", d("0", "25", "virgül"))
    assertEquals("on iki virgül bir iki üç dört", d("12", "1234", "virgül"))
    assertEquals("bir nokta beş", d("1", "5", "nokta"))
    assertEquals("üç virgül beş", TurkishNumberSpeller.decimal("3", "5"))
  }

  @Test
  fun numeralTokens() {
    val n = TurkishNumberSpeller::numeral
    assertEquals("bin dokuz yüz yirmi üç", n("1923"))
    assertEquals("bir milyon iki yüz elli bin", n("1.250.000"))
    assertEquals("bin iki yüz elli virgül yetmiş beş", n("1.250,75"))
    assertEquals("üç virgül beş", n("3,5"))
    assertEquals("bir nokta beş", n("1.5"))
    assertEquals("bir nokta yirmi beş", n("1.25"))
    assertEquals("sıfır beş üç iki", n("0532"))
    assertEquals(
      "bir iki üç dört beş altı yedi sekiz dokuz sıfır bir iki üç dört beş altı yedi",
      n("12345678901234567"),
    )
    assertNull(n("12a"))
    assertNull(n("1..2"))
  }

  @Test
  fun numeralBoundaries() {
    val n = TurkishNumberSpeller::numeral
    assertEquals("bir katrilyon", n("1000000000000000"))
    assertEquals(
      "dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz dokuz",
      n("9999999999999999"),
    )
    assertEquals("sıfır", n("0"))
    assertEquals("sıfır nokta üç yüz yirmi beş", n("0.325"))
    assertEquals("bin üç yüz yirmi beş", n("1.325"))
    assertNull(n(""))
    assertNull(n("1.2.3"))
    assertNull(n(",5"))
  }

  @Test
  fun digitsRejectsNonDigits() {
    assertEquals("bir iki üç", TurkishNumberSpeller.digits("123"))
    expectIae { TurkishNumberSpeller.digits("1a") }
    expectIae { TurkishNumberSpeller.decimal("", "5") }
    expectIae { TurkishNumberSpeller.decimal("3", "") }
    expectIae { TurkishNumberSpeller.decimal("3", "5x") }
  }

  @Test
  fun suffixJoin() {
    val w = TurkishNumberSpeller::withSuffix
    assertEquals("bin dokuz yüz yirmi üçte", w("bin dokuz yüz yirmi üç", "te"))
    assertEquals("dörde", w("dört", "e"))
    assertEquals("dördü", w("dört", "ü"))
    assertEquals("dörtte", w("dört", "te"))
    assertEquals("üçü", w("üç", "ü"))
    assertEquals("bin dokuz yüz doksanlarda", w("bin dokuz yüz doksan", "larda"))
    assertEquals("kırka", w("kırk", "a"))
  }

  @Test
  fun ablativeDativeTable() {
    val table =
      mapOf(
        "sıfır" to ("sıfırdan" to "sıfıra"), "bir" to ("birden" to "bire"),
        "iki" to ("ikiden" to "ikiye"), "üç" to ("üçten" to "üçe"),
        "dört" to ("dörtten" to "dörde"), "beş" to ("beşten" to "beşe"),
        "altı" to ("altıdan" to "altıya"), "yedi" to ("yediden" to "yediye"),
        "sekiz" to ("sekizden" to "sekize"), "dokuz" to ("dokuzdan" to "dokuza"),
        "on" to ("ondan" to "ona"), "yirmi" to ("yirmiden" to "yirmiye"),
        "otuz" to ("otuzdan" to "otuza"), "kırk" to ("kırktan" to "kırka"),
        "elli" to ("elliden" to "elliye"), "altmış" to ("altmıştan" to "altmışa"),
        "yetmiş" to ("yetmişten" to "yetmişe"), "seksen" to ("seksenden" to "seksene"),
        "doksan" to ("doksandan" to "doksana"), "yüz" to ("yüzden" to "yüze"),
        "bin" to ("binden" to "bine"), "milyon" to ("milyondan" to "milyona"),
        "milyar" to ("milyardan" to "milyara"), "trilyon" to ("trilyondan" to "trilyona"),
        "katrilyon" to ("katrilyondan" to "katrilyona"),
      )
    assertEquals(25, table.size)
    for ((word, pair) in table) {
      assertEquals(pair.first, TurkishNumberSpeller.ablative(word))
      assertEquals(pair.second, TurkishNumberSpeller.dative(word))
    }
    assertEquals("kırk beşten", TurkishNumberSpeller.ablative("kırk beş"))
    assertEquals("elliye", TurkishNumberSpeller.dative("elli"))
    assertEquals("on dörde", TurkishNumberSpeller.dative("on dört"))
  }

  private fun expectIae(block: () -> Unit) {
    try {
      block()
      fail("expected IllegalArgumentException")
    } catch (_: IllegalArgumentException) {
    }
  }
}
