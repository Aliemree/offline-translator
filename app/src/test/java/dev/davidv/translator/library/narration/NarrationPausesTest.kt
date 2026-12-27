package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import org.junit.Assert.assertEquals
import org.junit.Test

class NarrationPausesTest {
  @Test
  fun splitsAfterClausePunctuationFollowedBySpace() {
    assertEquals(
      listOf("Doktor Ahmet Bey,", "on beş yıl çalıştı;", "sonra emekli oldu:", "Ankara'da."),
      NarrationPauses.clauses("Doktor Ahmet Bey, on beş yıl çalıştı; sonra emekli oldu: Ankara'da."),
    )
  }

  @Test
  fun keepsNumbersTimesAndTextWithoutClauses() {
    assertEquals(listOf("3,5 milyon kişi saat 15:30'da geldi."), NarrationPauses.clauses("3,5 milyon kişi saat 15:30'da geldi."))
    assertEquals(listOf("Merhaba"), NarrationPauses.clauses("  Merhaba  "))
    assertEquals(emptyList<String>(), NarrationPauses.clauses("   "))
  }

  @Test
  fun punctuationWithoutWordsStaysWithTheClauseBeforeIt() {
    // A piece with no letter or digit would be spoken as nothing, so it is not a clause of its own.
    assertEquals(listOf("Evet, -"), NarrationPauses.clauses("Evet, -"))
    assertEquals(listOf("Evet,", "- dedi."), NarrationPauses.clauses("Evet, - dedi."))
    assertEquals(listOf("Peki, …"), NarrationPauses.clauses("Peki, …"))
  }

  @Test
  fun splitsAtArabicAndFullWidthCommas() {
    assertEquals(listOf("بلی،", "خیر"), NarrationPauses.clauses("بلی، خیر"))
    assertEquals(listOf("你好，", "世界"), NarrationPauses.clauses("你好， 世界"))
  }

  @Test
  fun trailingSilenceCountsQuietSamplesAtTheEnd() {
    val loud = ShortArray(441) { 8000 }
    val quiet = ShortArray(1103) { if (it % 2 == 0) 40 else -40 }
    assertEquals(50, NarrationPauses.trailingSilenceMs(PcmAudio(22050, loud + quiet)))
    assertEquals(0, NarrationPauses.trailingSilenceMs(PcmAudio(22050, loud)))
    assertEquals(0, NarrationPauses.trailingSilenceMs(PcmAudio(22050, ShortArray(0))))
  }

  @Test
  fun topUpFillsThePauseTheModelLeftShort() {
    val loud = ShortArray(441) { 8000 }
    val quiet = ShortArray(2205)
    val audio = PcmAudio(22050, loud + quiet)
    assertEquals(NarrationPauses.CLAUSE_MS - 100, NarrationPauses.topUpMs(NarrationPauses.CLAUSE_MS, audio))
    assertEquals(NarrationPauses.SENTENCE_MS - 100, NarrationPauses.topUpMs(NarrationPauses.SENTENCE_MS, audio))
    // A model pause already as long as the target gets nothing added.
    assertEquals(0, NarrationPauses.topUpMs(80, audio))
  }
}
