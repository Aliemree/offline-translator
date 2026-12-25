package dev.davidv.translator.library.scan.lexicon

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalAccuracyTest {
  @Test
  fun knownValues() {
    assertEquals(CerWer(0.0, 0.0), LocalAccuracy.compute("bir iki üç", "bir iki üç"))
    // One substituted letter of 10 characters ("bir iki üç"); one word of three wrong.
    val one = LocalAccuracy.compute("bir ikı üç", "bir iki üç")
    assertEquals(0.1, one.cer, 1e-9)
    assertEquals(1.0 / 3, one.wer, 1e-9)
    // A missing word: 4 characters ("iki" and a space) of 10, one word of three.
    val missing = LocalAccuracy.compute("bir üç", "bir iki üç")
    assertEquals(0.4, missing.cer, 1e-9)
    assertEquals(1.0 / 3, missing.wer, 1e-9)
    // Extra recognized text counts against the corrected length and can pass 100 %.
    val extra = LocalAccuracy.compute("ab cd ef", "ab")
    assertEquals(3.0, extra.cer, 1e-9)
    assertEquals(2.0, extra.wer, 1e-9)
    // Line breaks and repeated spaces are word separators, not characters to correct.
    assertEquals(CerWer(0.0, 0.0), LocalAccuracy.compute("bir\niki   üç", "bir iki\nüç"))
    // Nothing left after correction: every recognized character was wrong.
    assertEquals(CerWer(1.0, 1.0), LocalAccuracy.compute("xyz", ""))
    assertEquals(CerWer(0.0, 0.0), LocalAccuracy.compute("", ""))
  }

  @Test
  fun dotlessAndDottedIAreDifferentLetters() {
    val result = LocalAccuracy.compute("ISIK", "IŞIK")
    assertEquals(0.25, result.cer, 1e-9)
    assertEquals(1.0, result.wer, 1e-9)
  }
}
