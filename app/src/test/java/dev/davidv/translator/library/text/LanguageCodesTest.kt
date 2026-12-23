package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageCodesTest {
  private val catalog = setOf("tr", "en", "he", "pt", "zh", "zh_hant", "id", "yi", "tl", "az")

  @Test
  fun scriptVariantIsKept() {
    assertEquals("zh_hant", LanguageCodes.toCatalog("zh_hant", catalog))
    assertEquals("zh_hant", LanguageCodes.toCatalog("zh-Hant", catalog))
    assertEquals("zh_hant", LanguageCodes.toCatalog("zh-TW", catalog))
    assertEquals("zh_hant", LanguageCodes.toCatalog("zh-Hant-TW", catalog))
    assertEquals("zh", LanguageCodes.toCatalog("zh-Hans", catalog))
  }

  @Test
  fun retiredCodesAreRenamed() {
    assertEquals("he", LanguageCodes.toCatalog("iw", catalog))
    assertEquals("he", LanguageCodes.toCatalog("iw-IL", catalog))
    assertEquals("yi", LanguageCodes.toCatalog("ji", catalog))
    assertEquals("id", LanguageCodes.toCatalog("in", catalog))
    assertEquals("tl", LanguageCodes.toCatalog("fil", catalog))
  }

  @Test
  fun regionFallsBackToPrimaryLanguage() {
    assertEquals("pt", LanguageCodes.toCatalog("pt-BR", catalog))
    assertEquals("tr", LanguageCodes.toCatalog("tr_TR", catalog))
    assertEquals("tr", LanguageCodes.toCatalog(" TR ", catalog))
  }

  @Test
  fun unknownOrBlankIsNull() {
    assertNull(LanguageCodes.toCatalog("xx", catalog))
    assertNull(LanguageCodes.toCatalog("de", catalog))
    assertNull(LanguageCodes.toCatalog("", catalog))
    assertNull(LanguageCodes.toCatalog(null, catalog))
    assertNull(LanguageCodes.canonical("-"))
  }

  @Test
  fun canonicalDoesNotNeedACatalog() {
    assertEquals("zh_hant", LanguageCodes.canonical("zh-Hant"))
    assertEquals("tr_tr", LanguageCodes.canonical("tr-TR"))
    assertEquals("he", LanguageCodes.canonical("IW"))
  }
}
