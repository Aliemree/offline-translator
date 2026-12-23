package dev.davidv.translator.library.translate

import org.junit.Assert.assertEquals
import org.junit.Test

class TranslationTidyTest {
  @Test
  fun removesSpaceBeforeClosingQuoteAfterSentenceEnd() {
    assertEquals("açılacak.”", tidyTranslation("açılacak. ”"))
    assertEquals("Dedi ki: “gel”.", tidyTranslation("Dedi ki: “gel ”."))
  }

  @Test
  fun removesSpaceBeforeClosingBracketsAndPunctuation() {
    assertEquals("(bir) [iki] {üç}", tidyTranslation("(bir ) [iki ] {üç }"))
    assertEquals("Evet, hayır; belki: tamam! Gerçekten?", tidyTranslation("Evet , hayır ; belki : tamam ! Gerçekten ?"))
    assertEquals("«selam»", tidyTranslation("«selam »"))
    assertEquals("“bir”, iki", tidyTranslation("“bir” , iki"))
  }

  @Test
  fun removesSpaceAfterOpeningMarks() {
    assertEquals("“merhaba” dedi (evet) [not] ‘x’", tidyTranslation("“ merhaba” dedi ( evet) [ not] ‘ x’"))
    assertEquals("«selam»", tidyTranslation("« selam»"))
  }

  @Test
  fun keepsUncertainText() {
    assertEquals("- . 5 .50", tidyTranslation("- . 5 .50"))
    assertEquals("3 : 4", tidyTranslation("3 : 4"))
    assertEquals("a\n.b", tidyTranslation("a\n.b"))
    assertEquals("Bir ... iki", tidyTranslation("Bir ... iki"))
    assertEquals("bir ( ", tidyTranslation("bir ( "))
  }

  @Test
  fun leavesCleanTextAndEmptyUntouched() {
    assertEquals("", tidyTranslation(""))
    assertEquals("Merhaba dünya.", tidyTranslation("Merhaba dünya."))
    assertEquals("Bir “iki” üç.", tidyTranslation("Bir “iki” üç."))
  }
}
