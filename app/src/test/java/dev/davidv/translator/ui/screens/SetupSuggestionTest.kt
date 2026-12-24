package dev.davidv.translator.ui.screens

import dev.davidv.translator.Language
import dev.davidv.translator.Script
import dev.davidv.translator.singleScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupSuggestionTest {
  private fun lang(code: String) = Language(code, code, code, Script.LATIN, singleScript(Script.LATIN), code)

  private val catalog = listOf(lang("en"), lang("de"), lang("tr"))

  @Test
  fun `Turkish UI is offered the Turkish pack until a translation pack is installed`() {
    assertEquals("tr", setupSuggestion("tr", catalog, hasLanguages = false)?.code)
    assertNull(setupSuggestion("tr", catalog, hasLanguages = true))
  }

  @Test
  fun `English UI is offered nothing because English is built in`() {
    assertNull(setupSuggestion("en", catalog, hasLanguages = false))
  }

  @Test
  fun `UI language missing from the catalog is offered nothing`() {
    assertNull(setupSuggestion("ja", catalog, hasLanguages = false))
  }
}
