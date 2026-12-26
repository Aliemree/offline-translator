package dev.davidv.translator.library.narration

import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.translate.BookLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NarrationSourceResolverTest {
  @Test
  fun ottomanTranslationModeReadsModernInTurkish() {
    val source = NarrationSourceResolver.resolve(BookLanguage("ota", translate = false), ReadMode.TRANSLATION)

    assertEquals(NarrationSource("ota", "tr", translate = false, normalize = true, otaLayer = OtaLayer.MODERN), source)
  }

  @Test
  fun ottomanOriginalModeReadsLatinInTurkish() {
    val source = NarrationSourceResolver.resolve(BookLanguage("ota", translate = true), ReadMode.ORIGINAL)

    assertEquals(NarrationSource("ota", "tr", translate = false, normalize = true, otaLayer = OtaLayer.LATN), source)
  }

  @Test
  fun ottomanNeverTranslates() {
    for (translate in listOf(true, false)) {
      for (mode in ReadMode.entries) {
        val source = NarrationSourceResolver.resolve(BookLanguage("ota", translate), mode)!!
        assertFalse("translate=$translate mode=$mode", source.translate)
        assertEquals("tr", source.voiceLanguage)
        // No voice reads Arabic script, so no mode reads the original letters.
        assertFalse(source.otaLayer == OtaLayer.ORIG || source.otaLayer == null)
      }
    }
  }

  @Test
  fun otherBooksHaveNoOttomanLayer() {
    for (code in listOf("tr", "en", "ar", "fa")) {
      for (mode in ReadMode.entries) {
        assertNull(NarrationSourceResolver.resolve(BookLanguage(code, true), mode)!!.otaLayer)
      }
    }
  }
}
