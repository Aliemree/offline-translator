package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Test

class UnicodeScriptsTest {
  @Test
  fun rangeFallbackAgreesWithTheScriptAcrossTheBasicMultilingualPlane() {
    val mismatches = mutableListOf<String>()
    for (codePoint in 0..0xFFFF) {
      val script = UnicodeScripts.fromScript(codePoint)
      val ranges = UnicodeScripts.fromRanges(codePoint)
      if (script != ranges) mismatches += "U+%04X %s/%s".format(codePoint, script, ranges)
    }
    assertEquals(emptyList<String>(), mismatches.take(40))
  }

  @Test
  fun rangeFallbackReadsSupplementaryHanAndKana() {
    // CJK Extension B ideograph, a historic hiragana and a historic katakana letter.
    assertEquals(UnicodeScripts.Script.HAN, UnicodeScripts.fromRanges(0x20000))
    assertEquals(UnicodeScripts.Script.HIRAGANA, UnicodeScripts.fromRanges(0x1B001))
    assertEquals(UnicodeScripts.Script.KATAKANA, UnicodeScripts.fromRanges(0x1B000))
  }
}
