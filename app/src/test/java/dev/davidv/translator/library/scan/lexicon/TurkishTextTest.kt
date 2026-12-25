package dev.davidv.translator.library.scan.lexicon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurkishTextTest {
  @Test
  fun turkishCaseFoldingForLookups() {
    assertEquals("istanbul", TurkishText.fold("İSTANBUL"))
    assertEquals("ışık", TurkishText.fold("IŞIK"))
    assertEquals("ıstanbul", TurkishText.fold("Istanbul"))
    assertEquals("çiğdem", TurkishText.fold("«Çiğdem»,"))
    assertEquals("ali'nin", TurkishText.fold("Ali'nin."))
    for (word in listOf("İSTANBUL", "İzmir", "i̇stanbul", "İİİ")) {
      assertFalse(word, '̇' in TurkishText.fold(word))
    }
    assertEquals("", TurkishText.fold("..."))
    // A capital İ written as I plus U+0307 folds like the single letter İ, never like I.
    assertEquals("istanbul", TurkishText.fold("I\u0307stanbul"))
    assertEquals("istanbul", TurkishText.fold("İstanbul"))
    assertEquals("istanbul", TurkishText.fold("i\u0307stanbul"))
  }

  @Test
  fun togglesCoverAllPairs() {
    assertEquals(setOf("şis", "siş", "şiş", "sıs", "şıs", "sış", "şış"), TurkishText.toggles("sis").toSet())
    assertEquals(7, TurkishText.toggles("sis").size)
    assertFalse("sis" in TurkishText.toggles("sis"))

    val pairs = mapOf('ı' to 'i', 's' to 'ş', 'c' to 'ç', 'g' to 'ğ', 'o' to 'ö', 'u' to 'ü')
    for ((a, b) in pairs) {
      assertEquals(listOf("$b"), TurkishText.toggles("$a"))
      assertEquals(listOf("$a"), TurkishText.toggles("$b"))
      assertEquals(listOf("${b.uppercaseTr()}"), TurkishText.toggles("${a.uppercaseTr()}"))
      assertEquals(listOf("${a.uppercaseTr()}"), TurkishText.toggles("${b.uppercaseTr()}"))
    }
    assertEquals(listOf("İ"), TurkishText.toggles("I"))
    assertEquals(listOf("I"), TurkishText.toggles("İ"))
    assertEquals(emptyList<String>(), TurkishText.toggles("kalem"))
  }

  @Test
  fun togglesListCloserFormsFirstInAStableOrder() {
    val variants = TurkishText.toggles("sis")
    assertEquals(listOf("şis", "sıs", "siş"), variants.take(3))
    assertEquals("şış", variants.last())
    assertEquals(variants, TurkishText.toggles("sis"))
  }

  @Test
  fun togglesCapped() {
    // 12 toggleable letters give 4095 forms; the cap keeps the closest ones.
    val word = "sisisisisisi"
    val capped = TurkishText.toggles(word, maxVariants = 20)
    assertEquals(20, capped.size)
    val changes = capped.map { variant -> variant.indices.count { variant[it] != word[it] } }
    assertEquals(List(12) { 1 } + List(8) { 2 }, changes)
    assertTrue(capped.none { it == word })
    assertEquals(256, TurkishText.toggles(word).size)
    assertEquals(capped.toSet().size, capped.size)
    assertEquals(emptyList<String>(), TurkishText.toggles(word, maxVariants = 0))
  }

  private fun Char.uppercaseTr(): Char = toString().uppercase(TurkishText.TR).single()
}
