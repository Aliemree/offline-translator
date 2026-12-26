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

    override fun hitRate(words: List<String>): Float = 0f
  }

  private fun token(
    form: String,
    vararg candidates: OtaCandidate,
  ) = OtaToken(0u, 0u, form.length.toUInt(), form, candidates.toList(), 0u, OtaSource.LEXICON, OtaLevel.OK, WordLevel.OK)

  private val building = LexEntryView(listOf("binâ"), listOf("bina", "yapı ustası"), Origin.AR, "building", listOf("Vikisözlük"), false)
  private val therefore =
    LexEntryView(listOf("binâ'en aleyh"), listOf("dolayısıyla"), Origin.AR, "", listOf("Vikisözlük"), false)
  private val east = LexEntryView(listOf("Aksâ -yı şark"), emptyList(), Origin.AR, "", listOf("Vikisözlük"), false)
  private val de = LexEntryView(listOf("de"), listOf("de"), Origin.TR, "", listOf("OkumaHane closed-class list"), false)
  private val village = LexEntryView(listOf("deh"), listOf("köy"), Origin.FA, "", listOf("Vikisözlük"), false)

  private val engine =
    Records(
      mapOf("کتاب" to listOf(book), "بناء" to listOf(building), "ده" to listOf(village, de)),
      mapOf(3u to book, 9u to world, 20u to building, 21u to therefore, 22u to east, 30u to de, 31u to village),
    )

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

  @Test
  fun phraseWordShowsThePhraseRecordNotItsOwnHeadword() {
    // بناء is a headword on its own (bina), but in بناء علیه the Latin layer read it by the phrase.
    val word = token("بناء", OtaCandidate("Binâ'en", 1f, null, emptyList(), 21u))
    assertEquals(OtaMeaning.Found(listOf(therefore), readAs = "binâ'en aleyh", phrase = true), engine.meaningOf(word, packInstalled = true))
    // A phrase part joined by a hyphen is shown joined.
    val east = token("اقصای", OtaCandidate("Aksâ-yı", 1f, null, emptyList(), 22u))
    assertEquals("Aksâ-yı şark", (engine.meaningOf(east, packInstalled = true) as OtaMeaning.Found).readAs)
    // The same word read on its own shows its own record.
    val alone = token("بناء", OtaCandidate("binâ", 1f, "binâ", emptyList(), 20u))
    assertEquals(OtaMeaning.Found(listOf(building), readAs = null), engine.meaningOf(alone, packInstalled = true))
  }

  @Test
  fun homographListsTheRecordItWasReadAsFirst() {
    val word = token("ده", OtaCandidate("de", 1f, "de", emptyList(), 30u), OtaCandidate("deh", 0f, "deh", emptyList(), 31u))
    assertEquals(OtaMeaning.Found(listOf(de, village), readAs = null), engine.meaningOf(word, packInstalled = true))
  }

  @Test
  fun idOfAnotherLexiconIsNotLookedUp() {
    // The sentence was read without the pack; the id names a record of the built-in list, and the
    // pack now open holds another word at that index.
    val suffixed = token("کتابلری", OtaCandidate("kitâbları", 1f, "kitâb", listOf("ları"), 3u))
    assertEquals(OtaMeaning.Failed, engine.meaningOf(suffixed, packInstalled = true, readWith = ""))
    assertEquals(OtaMeaning.Found(listOf(book), readAs = "kitâb"), engine.meaningOf(suffixed, packInstalled = true, readWith = "test"))
  }
}
