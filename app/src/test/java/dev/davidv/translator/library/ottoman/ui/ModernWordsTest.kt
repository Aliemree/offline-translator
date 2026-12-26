package dev.davidv.translator.library.ottoman.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.OtaToken
import uniffi.bindings.QuoteKind
import uniffi.bindings.TextRange
import uniffi.bindings.WordLevel

class ModernWordsTest {
  private fun token(
    index: Int,
    level: OtaLevel,
  ) = OtaToken(index.toUInt(), 0u, 1u, "ب", emptyList(), 0u, OtaSource.RULE, level, WordLevel.OK)

  @Test
  fun aGuessedReadingStaysMarkedInThePresentDayLayer() {
    // "maksad kitap": the first word is a reading guess, the second a dictionary reading.
    val sentence =
      OtaSentence(
        listOf(token(0, OtaLevel.GUESS), token(1, OtaLevel.OK)),
        "makasad kitab",
        listOf(TextRange(0u, 0u, 7u), TextRange(1u, 8u, 13u)),
        "maksad kitap",
        listOf(TextRange(0u, 0u, 6u), TextRange(1u, 7u, 12u)),
        emptyList(),
        QuoteKind.NONE,
      )

    val words = modernWords(sentence)

    assertEquals(listOf(true, false), words.map { it.guess })
  }
}
