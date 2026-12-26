package dev.davidv.translator.library.ottoman.ui

import dev.davidv.translator.R
import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.library.ottoman.OtaWordMark
import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.LexEntryView
import uniffi.bindings.Origin
import uniffi.bindings.WordLevel

class OttomanCardTextTest {
  private fun entry(origin: Origin) = LexEntryView(listOf("x"), emptyList(), origin, "", emptyList(), false)

  @Test
  fun aDamagedPackIsNamedOnlyWhileItCanBeDownloadedAgain() {
    assertEquals(R.string.ota_pack_corrupt, packCardMessage(LexiconState.CORRUPT, released = true))
    assertEquals(R.string.ota_lexicon_missing_note, packCardMessage(LexiconState.CORRUPT, released = false))
    assertEquals(R.string.ota_need_lexicon, packCardMessage(LexiconState.MISSING, released = true))
    assertEquals(R.string.ota_lexicon_missing_note, packCardMessage(LexiconState.MISSING, released = false))
    assertEquals(R.string.ota_pack_unsupported, packCardMessage(LexiconState.UNSUPPORTED, released = false))
  }

  @Test
  fun mixedOriginIsNamedOnlyWithoutASingleLanguage() {
    assertEquals(listOf(R.string.ota_origin_ar), cardOrigins(listOf(entry(Origin.AR), entry(Origin.MIX))))
    assertEquals(listOf(R.string.ota_origin_ar, R.string.ota_origin_fa), cardOrigins(listOf(entry(Origin.AR), entry(Origin.FA))))
    assertEquals(listOf(R.string.ota_origin_mix), cardOrigins(listOf(entry(Origin.MIX), entry(Origin.UNKNOWN))))
    assertEquals(emptyList<Int>(), cardOrigins(listOf(entry(Origin.UNKNOWN))))
  }

  @Test
  fun highlightCoversTheBadgeOfAWordEndingInsideIt() {
    // "ab cd ef": "ab" and "cd" are marked; each badge follows its word.
    val text = "ab cd ef"
    val marks = listOf(OtaWordMark(0, 2, WordLevel.CHECK), OtaWordMark(3, 5, WordLevel.CHECK))
    val shown = markedText(text, marks, ::markSymbol)
    assertEquals("ab? cd? ef", shown.text)
    // "cd ef" in the original: the badge of "ab" moves it, the badge of "cd" lies inside it.
    val range = shownRange(shown, marks, 3..7)!!
    assertEquals("cd? ef", shown.text.substring(range.first, range.last + 1))
    // A range ending with a marked word stops before that word's badge.
    val word = shownRange(shown, marks, 3..4)!!
    assertEquals("cd", shown.text.substring(word.first, word.last + 1))
  }
}
