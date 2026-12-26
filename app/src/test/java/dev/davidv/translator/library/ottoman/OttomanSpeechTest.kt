package dev.davidv.translator.library.ottoman

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.OtaCandidate
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.OtaToken
import uniffi.bindings.QuoteKind
import uniffi.bindings.TextRange
import uniffi.bindings.WordLevel

class OttomanSpeechTest {
  private fun token(
    index: Int,
    form: String,
    reading: String?,
    source: OtaSource = OtaSource.RULE,
    ocr: WordLevel = WordLevel.OK,
  ) = OtaToken(
    index.toUInt(),
    0u,
    0u,
    form,
    listOfNotNull(reading?.let { OtaCandidate(it, 1f, null, emptyList(), null) }),
    0u,
    source,
    OtaLevel.CHECK,
    ocr,
  )

  /** A sentence whose layer text joins [shown] with spaces, one range per token. */
  private fun sentence(
    tokens: List<OtaToken>,
    shown: List<String>,
    modern: List<String> = shown,
    quote: QuoteKind = QuoteKind.NONE,
  ): OtaSentence {
    fun layer(texts: List<String>): Pair<String, List<TextRange>> {
      val ranges = ArrayList<TextRange>()
      val out = StringBuilder()
      texts.forEachIndexed { i, t ->
        if (i > 0) out.append(' ')
        ranges += TextRange(i.toUInt(), out.length.toUInt(), (out.length + t.length).toUInt())
        out.append(t)
      }
      return out.toString() to ranges
    }
    val (latin, latinRanges) = layer(shown)
    val (modernText, modernRanges) = layer(modern)
    return OtaSentence(tokens, latin, latinRanges, modernText, modernRanges, emptyList(), quote)
  }

  @Test
  fun latinAndModernLayersAreSpokenAsShown() {
    val s =
      sentence(
        listOf(token(0, "بو", "bu"), token(1, "کتاب", "kitâb")),
        shown = listOf("Bu", "kitâb"),
        modern = listOf("Bu", "kitap"),
      )

    assertEquals(OtaSpoken.Text("Bu kitâb"), OttomanSpeech.spoken(s, OtaLayer.LATN))
    assertEquals(OtaSpoken.Text("Bu kitap"), OttomanSpeech.spoken(s, OtaLayer.MODERN))
  }

  @Test
  fun unreadablePlaceholderIsNotSpoken() {
    val s =
      sentence(
        listOf(token(0, "بو", "bu"), token(1, "", null, ocr = WordLevel.UNREADABLE), token(2, "کتاب", "kitâb")),
        shown = listOf("Bu", "[okunamadı]", "kitâb"),
      )

    assertEquals(OtaSpoken.Text("Bu kitâb"), OttomanSpeech.spoken(s, OtaLayer.LATN))
    assertEquals(OtaSpoken.Text("Bu kitâb"), OttomanSpeech.spoken(s, OtaLayer.MODERN))
  }

  @Test
  fun copiedQuotationIsAQuote() {
    val s =
      sentence(
        listOf(token(0, "لا", "لا", OtaSource.QUOTE), token(1, "ضرر", "ضرر", OtaSource.QUOTE)),
        shown = listOf("لا", "ضرر"),
        quote = QuoteKind.ARABIC,
      )

    assertEquals(OtaSpoken.Quote, OttomanSpeech.spoken(s, OtaLayer.MODERN))
  }

  @Test
  fun quotationReadAtTheUsersRequestIsSpoken() {
    // The user turned the quotation off: the words are transliterated though the class stays Arabic.
    val s = sentence(listOf(token(0, "لا", "lâ"), token(1, "ضرر", "darar")), shown = listOf("Lâ", "darar"), quote = QuoteKind.ARABIC)

    assertEquals(OtaSpoken.Text("Lâ darar"), OttomanSpeech.spoken(s, OtaLayer.LATN))
  }

  @Test
  fun arabicScriptLeftInTheLayerIsNeverSpoken() {
    val s =
      sentence(
        listOf(token(0, "بو", "bu"), token(1, "پاریس", "پاریس", OtaSource.QUOTE), token(2, ".", ".", OtaSource.PUNCT)),
        shown = listOf("Bu", "پاریس", "."),
      )

    assertEquals(OtaSpoken.Text("Bu.", droppedQuote = true), OttomanSpeech.spoken(s, OtaLayer.LATN))
  }

  @Test
  fun joinersAndEmptyStraightQuotesAreNotLeftBehind() {
    // U+200C (ZWNJ) is common in Ottoman print and is not a space; nothing of it reaches the voice.
    assertEquals("Bu kitap", OttomanSpeech.withoutArabicScript("Bu \u200C kitap"))
    assertEquals("Bu kitap", OttomanSpeech.withoutArabicScript("Bu قاعده\u200C kitap"))
    assertEquals("Bu kitap", OttomanSpeech.withoutArabicScript("Bu \"قاعده\u200D\" kitap"))
    assertEquals("Bu \"kitap\" der.", OttomanSpeech.withoutArabicScript("Bu \"kitap\" der."))
    assertEquals("\"Bir\" \"iki\"", OttomanSpeech.withoutArabicScript("\"Bir\" \"iki\""))
  }

  @Test
  fun quotationInsideASentenceIsLeftOutAndMarked() {
    val s =
      sentence(
        listOf(
          token(0, "حدیث", "Hadîs-i"),
          token(1, "شریفده", "şerîfte"),
          token(2, "«", "«", OtaSource.PUNCT),
          token(3, "انما", "انما", OtaSource.QUOTE),
          token(4, "الاعمال", "الاعمال", OtaSource.QUOTE),
          token(5, "»", "»", OtaSource.PUNCT),
          token(6, "بیورلمشدر", "buyrulmuştur"),
          token(7, ".", ".", OtaSource.PUNCT),
        ),
        shown = listOf("Hadîs-i", "şerîfte", "«", "انما", "الاعمال", "»", "buyrulmuştur", "."),
      )

    assertEquals(OtaSpoken.Text("Hadîs-i şerîfte buyrulmuştur.", droppedQuote = true), OttomanSpeech.spoken(s, OtaLayer.LATN))
  }

  @Test
  fun arabicPunctuationAloneIsNotAQuotation() {
    val s = sentence(listOf(token(0, "بو", "bu"), token(1, "،", "،", OtaSource.PUNCT)), shown = listOf("Bu", "،"))

    assertEquals(OtaSpoken.Text("Bu", droppedQuote = false), OttomanSpeech.spoken(s, OtaLayer.LATN))
  }

  @Test(expected = IllegalArgumentException::class)
  fun originalLayerIsNeverSpoken() {
    OttomanSpeech.spoken(sentence(listOf(token(0, "بو", "bu")), listOf("Bu")), OtaLayer.ORIG)
  }
}
