package dev.davidv.translator.library.ottoman

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.LexEntryView
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.Origin
import uniffi.bindings.OtaSentence
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry

class OttomanLookupTest {
  private val book =
    LexEntryView(listOf("kitâb"), listOf("kitap"), Origin.AR, "Yazılı kâğıtların bir araya getirilmesi.", listOf("Vikisözlük"), false)

  private class Records(
    private val records: Map<String, List<LexEntryView>>,
  ) : OtaSentences {
    val asked = ArrayList<String>()

    override fun sentence(
      text: String,
      ocr: List<OcrWordSpan>,
      overrides: List<TokenOverride>,
      quoteOff: Boolean,
    ): OtaSentence = throw UnsupportedOperationException()

    override fun setUserLexicon(entries: List<UserLexEntry>) = Unit

    override val lexiconVersion: String = "test"

    override fun lookup(form: String): List<LexEntryView> {
      asked += form
      return records[form].orEmpty()
    }
  }

  @Test
  fun wordAsWrittenComesFirst() {
    val engine = Records(mapOf("کتاب" to listOf(book)))
    assertEquals(listOf(book), engine.lookupWord("کتاب", "کت"))
    assertEquals(listOf("کتاب"), engine.asked)
  }

  @Test
  fun suffixedWordFallsBackToItsStem() {
    val engine = Records(mapOf("کتاب" to listOf(book)))
    assertEquals(listOf(book), engine.lookupWord("کتابلر", "کتاب"))
    assertEquals(listOf("کتابلر", "کتاب"), engine.asked)
  }

  @Test
  fun missingWordAndStemIsEmpty() {
    val engine = Records(emptyMap())
    assertTrue(engine.lookupWord("قلملر", "قلم").isEmpty())
    assertTrue(engine.lookupWord("قلم", null).isEmpty())
    // The same form is not asked twice.
    assertTrue(engine.lookupWord("قلم", "قلم").isEmpty())
    assertEquals(listOf("قلملر", "قلم", "قلم", "قلم"), engine.asked)
  }
}
