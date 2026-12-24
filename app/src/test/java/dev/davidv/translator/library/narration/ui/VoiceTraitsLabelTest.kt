package dev.davidv.translator.library.narration.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class VoiceTraitsLabelTest {
  @Test
  fun `quality comes from the pack id suffix`() {
    assertEquals(VoiceQuality.MEDIUM, VoiceTraits.quality("tts-piper-tr-tr-dfki-medium"))
    assertEquals(VoiceQuality.LOW, VoiceTraits.quality("tts-piper-en-us-amy-x_low"))
    assertEquals(VoiceQuality.HIGH, VoiceTraits.quality("tts-piper-de-de-thorsten-high"))
    assertNull(VoiceTraits.quality("tts-supertonic-tr"))
  }

  @Test
  fun `short speaker names are shown as acronyms`() {
    assertEquals("DFKI", VoiceTraits.speakerName("Dfki"))
    assertEquals("Thorsten", VoiceTraits.speakerName("Thorsten"))
    assertEquals("en_US 2", VoiceTraits.speakerName("en_US 2"))
  }

  @Test
  fun `voice language is named in the UI language`() {
    assertEquals("Türkçe", VoiceTraits.languageName("tr", Locale.forLanguageTag("tr")))
    assertEquals("Turkish", VoiceTraits.languageName("tr", Locale.ENGLISH))
    assertEquals("İngilizce", VoiceTraits.languageName("en", Locale.forLanguageTag("tr")))
  }
}
