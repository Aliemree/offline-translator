package dev.davidv.translator.library.ottoman

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.OtaLabel

class OttomanDetectorTest {
  private val calls = mutableListOf<String>()

  private fun detector(label: OtaLabel) =
    OttomanDetector { text ->
      calls += text
      label
    }

  @Test
  fun cldPersianWithOttomanHintsBecomesOta() =
    runTest {
      val detect = detector(OtaLabel.OTTOMAN).wrap { "fa" }

      assertEquals(AppLanguages.OTTOMAN, detect(OTTOMAN_TEXT))
      assertEquals(listOf(OTTOMAN_TEXT), calls)
    }

  @Test
  fun cldArabicArabicTextStaysArabic() =
    runTest {
      val detect = detector(OtaLabel.ARABIC).wrap { "ar" }

      assertEquals("ar", detect(ARABIC_TEXT))
      assertEquals(1, calls.size)
    }

  @Test
  fun persianAndUrduLabelsGiveTheirCodes() =
    runTest {
      assertEquals("fa", detector(OtaLabel.PERSIAN).wrap { "ar" }(OTTOMAN_TEXT))
      assertEquals("ur", detector(OtaLabel.URDU).wrap { "fa" }(OTTOMAN_TEXT))
    }

  @Test
  fun undecidedArabicScriptPageAbstains() =
    runTest {
      // CLD2 names Ottoman pages Persian or Arabic, so its answer is not kept for an undecided page.
      assertEquals(null, detector(OtaLabel.UNDECIDED).wrap { "fa" }(OTTOMAN_TEXT))
      assertEquals(null, detector(OtaLabel.UNDECIDED).wrap { "ar" }(ARABIC_TEXT))
      assertEquals(null, detector(OtaLabel.UNDECIDED).wrap { null }(OTTOMAN_TEXT))
    }

  @Test
  fun otherArabicScriptLanguageIsReplacedOnlyByOttoman() =
    runTest {
      assertEquals("ps", detector(OtaLabel.PERSIAN).wrap { "ps" }(PASHTO_TEXT))
      assertEquals("ps", detector(OtaLabel.UNDECIDED).wrap { "ps" }(PASHTO_TEXT))
      assertEquals("ckb", detector(OtaLabel.ARABIC).wrap { "ckb" }(SORANI_TEXT))
      assertEquals("ckb", detector(OtaLabel.UNDECIDED).wrap { "ckb" }(SORANI_TEXT))
      assertEquals(AppLanguages.OTTOMAN, detector(OtaLabel.OTTOMAN).wrap { "ckb" }(OTTOMAN_TEXT))
    }

  @Test
  fun arabicScriptTextIsCheckedWhateverCldSays() =
    runTest {
      // CLD2 can name another language or none for short or noisy Arabic-script text.
      assertEquals(AppLanguages.OTTOMAN, detector(OtaLabel.OTTOMAN).wrap { null }(OTTOMAN_TEXT))
      assertEquals(AppLanguages.OTTOMAN, detector(OtaLabel.OTTOMAN).wrap { "ps" }(OTTOMAN_TEXT))
    }

  @Test
  fun cldTagWithRegionIsRecognised() =
    runTest {
      assertEquals(AppLanguages.OTTOMAN, detector(OtaLabel.OTTOMAN).wrap { "fa-IR" }(OTTOMAN_TEXT))
    }

  @Test
  fun latinTextNeverAsksOttomanDetector() =
    runTest {
      val detect = detector(OtaLabel.OTTOMAN).wrap { "en" }

      assertEquals("en", detect("The book was printed in Istanbul in the year 1326."))
      assertEquals(0, calls.size)
    }

  @Test
  fun hebrewTextNeverAsksOttomanDetector() =
    runTest {
      val detect = detector(OtaLabel.OTTOMAN).wrap { "he" }

      assertEquals("he", detect("הספר הודפס באיסטנבול"))
      assertEquals(0, calls.size)
    }

  @Test
  fun notArabicScriptKeepsCldResult() =
    runTest {
      assertEquals("fa", detector(OtaLabel.NOT_ARABIC_SCRIPT).wrap { "fa" }("Latin text"))
    }

  @Test
  fun ottomanCodeIsRecognised() {
    assertTrue(AppLanguages.isOttoman("ota"))
    assertTrue(AppLanguages.isOttoman("OTA"))
    assertFalse(AppLanguages.isOttoman("tr"))
    assertFalse(AppLanguages.isOttoman(null))
    assertEquals(setOf("ota"), AppLanguages.ALL)
  }

  private companion object {
    // Opening words of the Kanun-ı Esasi (1876), public domain.
    const val OTTOMAN_TEXT = "دولت عثمانیه هر نه صورتله اولور ایسه اولسون هیچ بر وقتده تفریقی قابل اولمیان ممالک"

    const val ARABIC_TEXT = "الحمد لله الذي هدانا لهذا وما كنا لنهتدي لولا أن هدانا الله"

    // Common Pashto and Sorani Kurdish sentences, written for this test.
    const val PASHTO_TEXT = "زه په کابل کې اوسېږم او هره ورځ ښوونځي ته ځم"
    const val SORANI_TEXT = "من لە هەولێر دەژیم و هەموو ڕۆژێک دەچمە قوتابخانە"
  }
}
