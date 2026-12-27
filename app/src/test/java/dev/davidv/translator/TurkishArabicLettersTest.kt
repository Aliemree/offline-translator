package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Test

class TurkishArabicLettersTest {
  @Test
  fun academicRomanizationIsWrittenInTurkishLetters() {
    // ICU's Arabic-Latin output for "الطقس اليوم لطيف للغاية." and single words.
    assertEquals("el-tks el-yvm ltyf llğaye.", TurkishArabicLetters.fromRomanization("ạlṭqs ạlywm lṭyf llgẖạyẗ."))
    assertEquals("şkra", TurkishArabicLetters.fromRomanization("sẖkrạ"))
    assertEquals("mrhba", TurkishArabicLetters.fromRomanization("mrḥbạ"))
    assertEquals("mdrse", TurkishArabicLetters.fromRomanization("mdrsẗ"))
    assertEquals("hyr", TurkishArabicLetters.fromRomanization("kẖyr"))
    assertEquals("el-slam 'lykm", TurkishArabicLetters.fromRomanization("ạlslạm ʿlykm"))
    assertEquals("zhb el-vld ila el-mdrse", TurkishArabicLetters.fromRomanization("dẖhb ạlwld ạ̹ly̱ ạlmdrsẗ"))
  }

  @Test
  fun everyLetterLeavesOnlyTurkishLetters() {
    val icu = "ạ b t tẖ j ḥ kẖ d dẖ r z s sẖ ṣ ḍ ṭ ẓ ʿ gẖ f q k l m n h w y y̱ ẗ ʾ ạ̉ ạ̹ ậ ỷ w̉ p cẖ zẖ g ḵ y̰"
    val turkish = "abcçdefgğhıijklmnoöprsştuüvyzâ' "
    val out = TurkishArabicLetters.fromRomanization(icu)
    assertEquals(out, "", out.filterNot { it in turkish })
  }

  @Test
  fun textWithoutArabicRomanizationIsUnchanged() {
    assertEquals("Privet mir", TurkishArabicLetters.fromRomanization("Privet mir"))
  }

  @Test
  fun onlyArabicScriptTextIsRewritten() {
    assertEquals(true, TurkishArabicLetters.isArabicScript("مرحبا"))
    assertEquals(true, TurkishArabicLetters.isArabicScript("کتاب"))
    assertEquals(false, TurkishArabicLetters.isArabicScript("שלום"))
    assertEquals(false, TurkishArabicLetters.isArabicScript("Hello"))
  }
}
