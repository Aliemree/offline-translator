package dev.davidv.translator.library.ottoman

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.LexEntryView
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.Origin
import uniffi.bindings.OtaCandidate
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.OtaToken
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry
import uniffi.bindings.WordLevel

/**
 * The card's lookup over a lexicon shaped as the engine returns it: a candidate's stem is Latin
 * text and only its lexicon id leads to the record its reading used.
 */
class OttomanLookupTest {
  private val book =
    LexEntryView(listOf("kitâb"), listOf("kitap"), Origin.AR, "Yazılı kâğıtların bir araya getirilmesi.", listOf("Vikisözlük"), false)
  private val world = LexEntryView(listOf("deryâ"), listOf("deniz"), Origin.FA, "", listOf("Vikisözlük"), false)

  private class Records(
    private val headwords: Map<String, List<LexEntryView>>,
    private val byId: Map<UInt, LexEntryView>,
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
      return headwords[form].orEmpty()
    }

    override fun lookupRecord(lexId: UInt): LexEntryView? = byId[lexId]
  }

  private fun token(
    form: String,
    vararg candidates: OtaCandidate,
  ) = OtaToken(0u, 0u, form.length.toUInt(), form, candidates.toList(), 0u, OtaSource.LEXICON, OtaLevel.OK, WordLevel.OK)

  private val engine = Records(mapOf("کتاب" to listOf(book)), mapOf(3u to book, 9u to world))

  @Test
  fun wordAsWrittenComesFirst() {
    val got = engine.meaningOf(token("کتاب", OtaCandidate("kitâb", 1f, "kitâb", emptyList(), 3u)), packInstalled = true)
    assertEquals(OtaMeaning.Found(listOf(book), readAs = null), got)
    assertEquals(listOf("کتاب"), engine.asked)
  }

  @Test
  fun suffixedWordShowsTheRecordItsReadingUsed() {
    // The engine's stem is Latin text ("kitâb"), never the written stem: the id finds the record.
    val word = token("کتابلری", OtaCandidate("kitâbları", 1f, "kitâb", listOf("ları"), 3u))
    assertEquals(OtaMeaning.Found(listOf(book), readAs = "kitâb"), engine.meaningOf(word, packInstalled = true))
    assertEquals(listOf("کتابلری"), engine.asked)
  }

  @Test
  fun izafetWordShowsTheRecordItsReadingUsed() {
    val word = token("دریای", OtaCandidate("deryâ-yı", 1f, "deryâ", listOf("yı"), 9u))
    assertEquals(OtaMeaning.Found(listOf(world), readAs = "deryâ"), engine.meaningOf(word, packInstalled = true))
  }

  @Test
  fun readingByTheRulesIsNotFound() {
    val word = token("قلملر", OtaCandidate("kalemler", 0.4f, null, emptyList(), null))
    assertEquals(OtaMeaning.NotFound(packMissing = false), engine.meaningOf(word, packInstalled = true))
    // Without the pack the card must say the dictionary is missing, not the word.
    assertEquals(OtaMeaning.NotFound(packMissing = true), engine.meaningOf(word, packInstalled = false))
    // An unreadable word has no candidate.
    assertEquals(OtaMeaning.NotFound(packMissing = true), engine.meaningOf(token("ـــ"), packInstalled = false))
    // An id the lexicon does not have finds nothing.
    val stale = token("قلم", OtaCandidate("kalem", 1f, "kalem", emptyList(), 77u))
    assertEquals(OtaMeaning.NotFound(packMissing = false), engine.meaningOf(stale, packInstalled = true))
  }
}
