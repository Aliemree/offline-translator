package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.RawLine
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.text.TextNormalizer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OttomanTextGateTest {
  private val words = listOf("بو", "کتاب", "عثمانلی", "لسانیله", "یازلمشدر", "مملکتک", "احوالنی", "بیان", "ایدر")

  private fun line(text: String): TextLine {
    val x0 = text.indices.map { 1000f - (it + 1) * 10f }
    return TextLine(text, PdfRect(1000f - text.length * 10f, 0f, 1000f, 12f), 12f, 10f, 0, x0, x0.map { it + 10f })
  }

  private fun page(vararg lines: String): PageText = PageText(0, PageOrigin.TEXT, lines.map { line(it) }, emptyList())

  /** Exactly [letters] Arabic letters in words of five letters. */
  private fun arabicLetters(letters: Int): String =
    (0 until letters).map { "بکتاب"[it % 5] }.chunked(5).joinToString(" ") { it.joinToString("") }

  @Test
  fun cleanOttomanPagePasses() {
    val result = OttomanTextGate.check(page(words.joinToString(" "), words.reversed().joinToString(" ")), false, null)
    assertEquals(1f, result.arabicShare, 0f)
    assertEquals(0f, result.badShare, 0f)
    assertNull(result.lexiconHit)
    assertTrue(result.passed)
    // The result is stored with the page text, so it round-trips through JSON.
    assertEquals(result, Json.decodeFromString(GateResult.serializer(), Json.encodeToString(GateResult.serializer(), result)))
  }

  @Test
  fun nonFiniteLexiconShareFailsAndStillSerializes() {
    // A lexicon callback dividing its hits by a word count of zero returns NaN on a page of digits.
    val digitsOnly = OttomanTextGate.check(page("١٢٣ ٤٥"), false) { found -> 0f / found.count { w -> w.any { it.isLetter() } } }
    assertEquals(0f, digitsOnly.lexiconHit!!, 0f)
    assertFalse(digitsOnly.passed)
    val stored = Json { ignoreUnknownKeys = true }
    assertEquals(digitsOnly, stored.decodeFromString(GateResult.serializer(), stored.encodeToString(GateResult.serializer(), digitsOnly)))
    // A share outside 0..1 is clamped, so a faulty callback cannot pass a page on its own.
    val text = words.joinToString(" ")
    assertEquals(1f, OttomanTextGate.check(page(text), false) { Float.POSITIVE_INFINITY }.lexiconHit!!, 0f)
    assertEquals(0f, OttomanTextGate.check(page(text), false) { -2f }.lexiconHit!!, 0f)
    assertFalse(OttomanTextGate.check(page(text), false) { Float.NaN }.passed)
  }

  @Test
  fun privateUseAreaPageFails() {
    // 97 letters and 3 private use glyphs, as a broken font map leaves them: 3 % of the characters.
    val text = arabicLetters(97) + "\uE001\uE002\uF8FF"
    val result = OttomanTextGate.check(page(text), false, null)
    assertEquals(0.03f, result.badShare, 1e-6f)
    assertFalse(result.passed)
    // U+FFFD counts the same way; one of it and one private use glyph, 2 %, still pass.
    val two = OttomanTextGate.check(page(arabicLetters(98) + "\uFFFD\uE000"), false, null)
    assertEquals(0.02f, two.badShare, 1e-6f)
    assertTrue(two.passed)
  }

  @Test
  fun latinPageFailsArabicShare() {
    // A text layer in Latin letters on a page of an Ottoman book, such as a transliterated edition
    // or a hidden OCR layer read with a Latin model.
    val result = OttomanTextGate.check(page("Bu kitab Osmanli lisaniyla yazilmistir", "ve memleketin ahvalini beyan eder"), false, null)
    assertEquals(0f, result.arabicShare, 0f)
    assertFalse(result.passed)
    // 69 Arabic letters out of 100 is below the 70 % share; 70 passes.
    assertFalse(OttomanTextGate.check(page(arabicLetters(69) + " " + "a".repeat(31)), false, null).passed)
    assertTrue(OttomanTextGate.check(page(arabicLetters(70) + " " + "a".repeat(30)), false, null).passed)
    // A page without letters has nothing to trust.
    assertFalse(OttomanTextGate.check(page(), false, null).passed)
  }

  @Test
  fun lexiconMissIsIgnoredWithoutPack() {
    val text = page(words.joinToString(" "))
    val withoutPack = OttomanTextGate.check(text, false, null)
    assertNull(withoutPack.lexiconHit)
    assertTrue(withoutPack.passed)
    // With a pack the words reach the lookup without punctuation and without empty tokens.
    var asked: List<String>? = null
    val withPack =
      OttomanTextGate.check(page("بو کتاب، عثمانلی؟ ( ١٣٢٦ )"), false) {
        asked = it
        1f
      }
    assertEquals(listOf("بو", "کتاب", "عثمانلی", "١٣٢٦"), asked)
    assertEquals(1f, withPack.lexiconHit!!, 0f)
    assertTrue(withPack.passed)
  }

  @Test
  fun lowLexiconHitFails() {
    val text = page(words.joinToString(" "))
    val low = OttomanTextGate.check(text, false) { 0.30f }
    assertEquals(0.30f, low.lexiconHit!!, 0f)
    assertFalse(low.passed)
    assertTrue(OttomanTextGate.check(text, false) { 0.40f }.passed)
  }

  @Test
  fun damagedRawLayerFailsAfterCleanup() {
    // A broken font map leaves U+FFFD in the raw layer. Line cleanup drops it, so the cleaned
    // text alone looks sound; the page keeps the raw verdict, as PageTextSource sets it.
    val raw = List(12) { "\u0628\u06A9\u062A\u0627\u0628\uFFFD\u06A9\u062A\u0627\u0628" }.joinToString(" ")
    val rawLine = RawLine(raw, 0f, 0f, raw.length * 10f, 12f, 12f, 10f, raw.indices.map { it * 10f }, raw.indices.map { it * 10f + 10f })
    val cleaned = TextNormalizer.normalizeLine(rawLine, "ota", rightToLeftPage = true)!!
    assertFalse(cleaned.text.contains('\uFFFD'))
    val damaged = TextNormalizer.hasDamagedGlyphs(listOf(raw))
    assertTrue(damaged)
    val text = PageText(0, PageOrigin.TEXT, listOf(line(cleaned.text)), emptyList(), textDamaged = damaged)
    val result = OttomanTextGate.check(text, false, null)
    assertEquals(0f, result.badShare, 0f)
    assertTrue(result.textDamaged)
    assertFalse(result.passed)
  }

  @Test
  fun layerOverPageImageFails() {
    // Old OCR of Arabic script yields valid letters in wrong words ("حوحوق یکرهی"), which the
    // letter shares cannot tell from typeset text; a layer over a page scan is read again.
    val text = page(words.joinToString(" "), words.reversed().joinToString(" "))
    val result = OttomanTextGate.check(text, true, null)
    assertEquals(1f, result.arabicShare, 0f)
    assertTrue(result.overPageImage)
    assertFalse(result.passed)
  }

  @Test
  fun arabicScriptFragmentsFail() {
    // 27 words and one lone letter, as an earlier OCR splits words apart ("او لندقده", "ی"):
    // 1 of 28 words is 3.6 %, above the 3 % limit.
    val clean = List(3) { words.joinToString(" ") }
    val broken = OttomanTextGate.check(page(*(clean + "\u06CC").toTypedArray()), false, null)
    assertEquals(1f / 28, broken.fragmentShare, 1e-6f)
    assertFalse(broken.passed)
    // The conjunction "و" is a word of one letter in typeset text and does not count.
    val conjunction = OttomanTextGate.check(page(*(clean + "\u0648").toTypedArray()), false, null)
    assertEquals(0f, conjunction.fragmentShare, 0f)
    assertTrue(conjunction.passed)
    // A vowelled conjunction ("وَ", waw and fatha) is still one letter and does not count.
    val vowelled = OttomanTextGate.check(page(*(clean + "\u0648\u064E").toTypedArray()), false, null)
    assertEquals(0f, vowelled.fragmentShare, 0f)
    assertTrue(vowelled.passed)
    // Under 20 Arabic-script words (a title page, "ج ١") the share decides nothing.
    assertTrue(OttomanTextGate.check(page(words.joinToString(" ") + " \u062C \u0661"), false, null).passed)
  }

  @Test
  fun wordsSplitAtEverySpaceCharacter() {
    // "بو کتاب عثمانلی ایدر" joined by a no-break space, a thin space and a narrow no-break space.
    val text = "\u0628\u0648\u00A0\u06A9\u062A\u0627\u0628\u2009\u0639\u062B\u0645\u0627\u0646\u0644\u06CC\u202F\u0627\u06CC\u062F\u0631"
    var asked: List<String>? = null
    OttomanTextGate.check(page(text), false) {
      asked = it
      1f
    }
    assertEquals(listOf("بو", "کتاب", "عثمانلی", "ایدر"), asked)
  }

  @Test
  fun typesetLatinPageIsALatinLayer() {
    val preface =
      page(
        "Bu kitap Namık Kemal'in İntibâh romanının 1876 baskısından",
        "harf harf aktarılmıştır; dipnotlar yayıncıya aittir.",
      )
    assertTrue(OttomanTextGate.isLatinLayer(preface, overPageImage = false))
    // The same words as an earlier OCR over a page image are not trusted as text.
    assertFalse(OttomanTextGate.isLatinLayer(preface, overPageImage = true))
    // A font map that lost glyphs makes no Latin layer.
    assertFalse(OttomanTextGate.isLatinLayer(preface.copy(textDamaged = true), overPageImage = false))
  }

  @Test
  fun arabicScriptPageIsNoLatinLayer() {
    assertFalse(OttomanTextGate.isLatinLayer(page("دولت عثمانیه هر نه صورتله اولور ایسه اولسون"), overPageImage = false))
    // Latin letters under half of all letters (a short Latin note on an Ottoman page) are not enough.
    val mixed = page("دولت عثمانیه هر نه صورتله اولور ایسه اولسون", "bkz. s. 12")
    assertFalse(OttomanTextGate.isLatinLayer(mixed, overPageImage = false))
    // Unreadable glyphs above the gate's limit make no Latin layer either.
    assertFalse(OttomanTextGate.isLatinLayer(page("Bu sayfa \uE001\uE002 okunur"), overPageImage = false))
  }

  @Test
  fun arabicTextInALegacyFontIsNoLatinLayer() {
    // Arabic-script text typeset with a pre-Unicode Arabic font: its cp1256 bytes read as cp1252
    // give letters of the Latin-1 block ("Çíáå", "ÇäÓÇä") that Unicode counts as Latin script.
    val ottoman =
      listOf(
        "و بو سبب ايله انسان اولمديغندن ايچون بو كتابده بيان اولنان احوالى",
        "مملكتك هر طرفنده اولان اهاليسنه بيلدرمك ايچون يازلمشدر",
      )
    val legacy = ottoman.map { String(it.toByteArray(charset("windows-1256")), charset("windows-1252")) }
    assertTrue(legacy.all { line -> line.none { it in '\u0600'..'\u06FF' } })
    assertFalse(OttomanTextGate.isLatinLayer(page(*legacy.toTypedArray()), overPageImage = false))
    // Turkish and scholarly letters still count as Latin.
    assertTrue(OttomanTextGate.isLatinLayer(page("Âsâr-ı Atîka; Şeyh Gâlib, ḥüsn ü ʿaşḳ, Ömer Ziyâ"), overPageImage = false))
  }

  @Test
  fun asciiCodesOfALegacyArabicFontAreNoLatinLayer() {
    // An Ottoman font that keys its glyphs on ASCII codes extracts as ASCII letters without
    // vowels or with stray capitals inside words: every letter is Latin, none of it is Latin text.
    val pseudoArabic = page(*Array(6) { "lAn lwlmdgndn sbb wjwdy" })
    assertFalse(OttomanTextGate.isLatinLayer(pseudoArabic, overPageImage = false))
    val keyed = page("bw ktAbdh byAn Awlnn AHwAly", "mmlktk hr Trfndh AwlAn AhAlysnh byldrmk", "ycwn yAzlmSdr")
    assertFalse(OttomanTextGate.isLatinLayer(keyed, overPageImage = false))
    // MacArabic codes read as MacRoman: Latin-1 letters between symbols, no word of Latin text.
    val macRoman = page("«Ã«†«ËÊ ŸÂ·Ê Ë«œ« Â†‚«ÊË—", "Ê«”„†«” Ÿ«‰ »—Õ œ— Á†«Ê ‰Á†Ÿ‰†Ë«Ã»", "Âan Âlo Âre bu da")
    assertFalse(OttomanTextGate.isLatinLayer(macRoman, overPageImage = false))
  }

  @Test
  fun dottedAsciiCodesOfALegacyArabicFontAreNoLatinLayer() {
    // A legacy font may key a glyph on '.', so its codes hold dots inside words. Such words are
    // left out of the measures as possible abbreviations; the remaining codes still fail them, and
    // a page of dotted codes only is measured on all its words.
    val someDotted = "lA.n lwlmdgndn sb.b wjwdy byAn kt.Ab"
    assertFalse(OttomanTextGate.isLatinText(List(6) { someDotted.split(" ") }.flatten()))
    assertFalse(OttomanTextGate.isLatinLayer(page(*Array(6) { someDotted }), overPageImage = false))
    val allDotted = "lA.n lwl.mdgndn sb.b wj.wdy by.An"
    assertFalse(OttomanTextGate.isLatinText(List(6) { allDotted.split(" ") }.flatten()))
    assertFalse(OttomanTextGate.isLatinLayer(page(*Array(6) { allDotted }), overPageImage = false))
  }

  @Test
  fun latinTextOfSeveralLanguagesIsALatinLayer() {
    val pages =
      listOf(
        page("It was the best of times, it was the worst of times, it was the age of wisdom."),
        page("Als Gregor Samsa eines Morgens aus unruhigen Träumen erwachte, fand er sich verwandelt."),
        page("Dans le château de monsieur le baron, il y avait un jeune garçon."),
        page("Osmanlı Devleti'nin son devrinde muallimler, mekteplerde çocukları okuturdu."),
        page("Mecelle-i Ahkâm-ı Adliyye, madde 1: İlm-i fıkıh mesâil-i şer'iyye-i ameliyyeyi bilmektir."),
        page("BİRİNCİ KİTAP"),
      )
    for (latin in pages) assertTrue(latin.lines.single().text, OttomanTextGate.isLatinLayer(latin, overPageImage = false))
  }

  @Test
  fun abbreviationsAndLongCompoundsStayALatinLayer() {
    val pages =
      listOf(
        // A bibliography of an Ottoman book: most tokens are short abbreviations without a vowel.
        page(
          "Bkz. TDV İA, c. 12, s. 45 vd.; Hz. Ömer, nr. 3, vb. krş. a.g.e. s. 112;",
          "Pakalın, Osmanlı Tarih Deyimleri, İst. 1946, c. II, s. 87 vd.; bkz. TTK, nr. 14.",
        ),
        // German prose with long compounds that hold five or more consonants in a row.
        page(
          "Die Rechtsschutzversicherung der Nachtschichtarbeiter und der Hochschulpflichtbeitrag wurden",
          "im deutschsprachigen Raum lange besprochen, sagte der Vorsitzende. Angstschweiss stand ihm auf der Stirn.",
        ),
      )
    for (latin in pages) assertTrue(latin.lines.first().text, OttomanTextGate.isLatinLayer(latin, overPageImage = false))
  }

  @Test
  fun unmappedLayerNeedsManyUnmappedGlyphsAndNoLetter() {
    val unmapped = "\uE001\uE002\uE003 \uE004\uE005\uE006\uE007 \uE008\uE009\uE00A"
    assertTrue(OttomanTextGate.isUnmappedLayer(listOf(unmapped, "- ١٢ -")))
    // One letter shows the font map works for some glyphs: the gate judges the layer.
    assertFalse(OttomanTextGate.isUnmappedLayer(listOf(unmapped + " و")))
    // A few ornaments beside page numbers and rules are not a lost font map.
    assertFalse(OttomanTextGate.isUnmappedLayer(listOf("\uE001 \uE002 * * * 12", "")))
    // Unmapped glyphs that are fewer than half of the visible characters are not a lost font map.
    val ornaments = "\uE001\uE002\uE003\uE004\uE005\uE006\uE007\uE008\uE009\uE00A"
    assertFalse(OttomanTextGate.isUnmappedLayer(listOf(ornaments, "1 2 3 4 5 6 7 8 9 10 11 12")))
    assertFalse(OttomanTextGate.isUnmappedLayer(emptyList()))
  }

  @Test
  fun unmappedLayerNeedsGlyphsOfSeveralKinds() {
    // A short title in a font without a map: few glyphs, each a different letter form.
    assertTrue(OttomanTextGate.isUnmappedLayer(listOf("\uE001\uE002\uE003 \uE004\uE005")))
    // A frame of two repeated ornament glyphs is no text, however many glyphs it has.
    assertFalse(OttomanTextGate.isUnmappedLayer(List(4) { "\uE0A0\uE0A1".repeat(10) }))
  }

  @Test
  fun replacementCharactersCountAsManyKindsByTheirSourceGlyphs() {
    // An Arabic font without a ToUnicode map: 22 glyphs written as U+FFFD, of 15 source glyphs.
    val body = listOf("\uFFFD".repeat(8) + " " + "\uFFFD".repeat(6), "\uFFFD".repeat(8))
    assertTrue(OttomanTextGate.isUnmappedLayer(body, unmappedGlyphIds = (1..15).toList()))
    // Without source glyph ids U+FFFD is a single kind.
    assertFalse(OttomanTextGate.isUnmappedLayer(body))
    // A frame of two ornament glyphs stays one of two kinds, however many U+FFFD it shows.
    assertFalse(OttomanTextGate.isUnmappedLayer(List(4) { "\uFFFD".repeat(20) }, unmappedGlyphIds = listOf(3, 4, 3, 4)))
  }

  @Test
  fun unmappedGateResultCannotBeTrustedIntoText() {
    val gate = OttomanTextGate.unmapped(overPageImage = false)
    assertFalse(gate.passed)
    assertTrue(gate.emptyLayer)
    // Stored rows written before the field existed read as a layer with letters.
    val old = Json.decodeFromString(GateResult.serializer(), """{"arabicShare":0.9,"badShare":0.0,"lexiconHit":null,"passed":true}""")
    assertFalse(old.emptyLayer)
  }
}
