package dev.davidv.translator.library.scan.lexicon

import org.junit.Assert.assertEquals
import org.junit.Test

class TurkishDottedITest {
  private val list =
    setOf(
      "sabahın", "erken", "saatlerinde", "taşları", "topladık", "ılık", "bir", "rüzgâr", "esti", "kitabı", "kitabi",
      "çocuklar", "ırmağın", "kıyısında", "ışık", "istanbul", "iki", "kız", "kış", "kırmızı", "isim",
    ).mapTo(HashSet()) { TurkishText.fold(it) }

  private val known: (String) -> Boolean = { TurkishText.fold(it) in list }

  @Test
  fun aWordReadWithTheWrongDotIsPutRight() {
    assertEquals("sabahın", TurkishDottedI.fixWord("sabahin", known))
    assertEquals("taşları", TurkishDottedI.fixWord("taşlari", known))
    assertEquals("topladık", TurkishDottedI.fixWord("topladik", known))
    assertEquals("ırmağın", TurkishDottedI.fixWord("irmağin", known))
  }

  @Test
  fun aCapitalKeepsItsCaseAndGetsItsDot() {
    assertEquals("Işık", TurkishDottedI.fixWord("Işik", known))
    assertEquals("İstanbul", TurkishDottedI.fixWord("Istanbul", known))
  }

  @Test
  fun aListedWordIsNeverChanged() {
    assertEquals("kitabi", TurkishDottedI.fixWord("kitabi", known))
    assertEquals("iki", TurkishDottedI.fixWord("iki", known))
  }

  @Test
  fun twoReadingsWithAsFewSwapsLeaveTheWordAsRead() {
    val both = setOf("kıli", "kilı").mapTo(HashSet()) { TurkishText.fold(it) }
    assertEquals("kili", TurkishDottedI.fixWord("kili", { TurkishText.fold(it) in both }))
    // "kis" can be "kış" only through ş, which this fix does not touch.
    assertEquals("kis", TurkishDottedI.fixWord("kis", known))
  }

  @Test
  fun unknownWordsCapitalsAndNamesWithSuffixesStay() {
    assertEquals("xyzi", TurkishDottedI.fixWord("xyzi", known))
    assertEquals("TBMM", TurkishDottedI.fixWord("TBMM", known))
    assertEquals("Ali'nin", TurkishDottedI.fixWord("Ali'nin", known))
    assertEquals("i", TurkishDottedI.fixWord("i", known))
  }

  @Test
  fun aLineKeepsItsSpacesPunctuationAndLength() {
    val read = "Sabahin erken saatlerinde, taşlari topladik; ilik bir rüzgâr esti."
    val fixed = TurkishDottedI.fixText(read, known)
    assertEquals("Sabahın erken saatlerinde, taşları topladık; ılık bir rüzgâr esti.", fixed)
    assertEquals(read.length, fixed.length)
  }

  /**
   * A measured sample: the words of a printed Turkish passage as the default recognizer read them
   * (dotless ı read as i), against the passage. Every misread word in the list is put right and no
   * correctly read word changes.
   */
  @Test
  fun measuredSampleFixesEveryListedMisreadAndBreaksNothing() {
    val truth = "Çocuklar ırmağın kıyısında taşları topladık kırmızı bir ışık iki kız"
    val read = "Çocuklar irmağin kiyisinda taşlari topladik kirmizi bir işik iki kiz"
    val before = truth.split(' ').zip(read.split(' ')).count { (a, b) -> a != b }
    val fixed = TurkishDottedI.fixText(read, known)
    val after = truth.split(' ').zip(fixed.split(' ')).count { (a, b) -> a != b }
    assertEquals(7, before)
    assertEquals(0, after)
  }
}
