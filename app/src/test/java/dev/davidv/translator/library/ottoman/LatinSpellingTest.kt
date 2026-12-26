package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.TextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatinSpellingTest {
  private fun line(text: String): TextLine {
    val x0 = text.indices.map { it * 10f }
    return TextLine(text, PdfRect(0f, 0f, text.length * 10f, 12f), 12f, 10f, 0, x0, x0.map { it + 10f })
  }

  private fun page(vararg lines: String): PageText = PageText(0, PageOrigin.TEXT, lines.map { line(it) }, emptyList())

  private fun words(vararg lines: String): List<String> = lines.flatMap { it.split(' ') }.filter { it.isNotBlank() }

  // Mecelle, articles 1 to 5, through a legacy font that keys ا, و, ه and ی on Latin vowels and the
  // other letters on Turkish consonants: the words have Latin vowels in Latin proportions, but
  // the short vowels the script leaves out turn into clusters no Latin-script word holds.
  private val phoneticMecelle =
    arrayOf(
      "bazisi mnfrda ahz aulndkde baz mstsniati bulnur aise de",
      "ikdikrini thsis utkiid aitdklrndn mnhis almcmua klit",
      "( mkale sanie )",
      "( kuaad fkeie bianndedr )",
      "br aişdn mksd ne aise hkm aka kuredr",
      "iani br aiş auzrine trtb aideck hkm aul aişdn mksd ne aise",
      "akudde aatbar mkasd umaani iedr alfaz umbani ie",
      "bna' ali zlk ( bia balufa ) de ren hkmi crian aidr",
    )

  // İntibâh, page 20, through the same kind of font with و keyed on "o".
  private val phoneticIntibah =
    arrayOf(
      "aolmdigndn çocok ikrmi iaşne kirr kirmz sbb",
      "ocodi mrby afkari aolan pdri ahrte",
      "antkal aitmkle ali bkk halnde br brini mtaakb",
      "anoaa tgiir. anoaa blaia zeor aitmke",
      "drokt coani zmhbt çe hcabst",
      "bs tor acb lazm aiam şbabst",
      "çocogk ftrt tasirati galb aolmgle brabr aldigi",
      "trbie ocdanndeki hsiate dea kot oirdikndn",
    )

  @Test
  fun phoneticLegacyFontCodesAreNoLatinLayer() {
    assertFalse(OttomanTextGate.isLatinLayer(page(*phoneticMecelle), overPageImage = false))
    assertFalse(OttomanTextGate.isLatinLayer(page(*phoneticIntibah), overPageImage = false))
    // Capitals at the start of each word do not make the clusters Latin.
    val capitalised = phoneticMecelle.map { line -> line.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) } }
    assertFalse(OttomanTextGate.isLatinLayer(page(*capitalised.toTypedArray()), overPageImage = false))
  }

  @Test
  fun phoneticLegacyFontCodesHaveManyImplausibleWords() {
    assertFalse(LatinSpelling.isPlausible(words(*phoneticMecelle)))
    assertTrue(LatinSpelling.implausibleShare(words(*phoneticMecelle)) > LatinSpelling.MAX_IMPLAUSIBLE_SHARE)
    assertFalse(LatinSpelling.isPlausible(words(*phoneticIntibah)))
  }

  @Test
  fun latinProseIsPlausible() {
    val pages =
      listOf(
        words("Yalı denilen bu ev, Boğaziçi'nde eski zamanlardan kalma bir binaydı; sahipleri kışın şehre taşınırdı."),
        words("Mr. Utterson the lawyer was a man of a rugged countenance that was never lighted by a smile."),
        words("Phileas Fogg demeurait en 1872 dans la maison portant le numéro 7 de Saville-row, Burlington Gardens."),
        words("Wie froh bin ich, dass ich weg bin! Bester Freund, was ist das Herz des Menschen! Angst und Furcht."),
        words("Mecelle-i Ahkâm-ı Adliyye, mâdde 2: Bir işten maksad ne ise hükm ona göredir. Şekk ile yakîn zâil olmaz."),
        words("Âsâr-ı Atîka; Şeyh Gâlib, ḥüsn ü ʿaşḳ, Ömer Ziyâ; ʿilm-i fıḳh ve naḳl ile ʿaḳl."),
        words("Gregor Samsa erwachte; er lag auf seinem panzerartig harten Rücken und sah seinen gewölbten Bauch."),
      )
    for (words in pages) assertTrue(words.joinToString(" "), LatinSpelling.isPlausible(words))
  }

  @Test
  fun acronymsAndRomanNumeralsAreNotJudged() {
    // Acronyms in capitals among small-letter prose are no spelling of the language.
    assertTrue(LatinSpelling.isPlausible(words("The CNRS, UNESCO and the NYPL hold papers of the TBMM and the BOA archive.")))
    assertTrue(LatinSpelling.isPlausible(words("Chapitre XVII. Chapitre XXIV. Chapitre XXVII. Chapitre XVIII.")))
  }

  @Test
  fun oneOddWordIsTolerated() {
    // A heading or a short page with a single foreign or broken word stays plausible.
    assertTrue(LatinSpelling.isPlausible(words("WOLFF", "Die Verwandlung")))
    assertTrue(LatinSpelling.isPlausible(words("Derrz kitap")))
    assertEquals(0f, LatinSpelling.implausibleShare(emptyList()), 0f)
  }

  @Test
  fun implausibleWordsAreFoundByTheirEdgeClusters() {
    // A word-initial cluster no Latin-script language starts a word with.
    assertTrue(LatinSpelling.isImplausible("mstsniati"))
    assertTrue(LatinSpelling.isImplausible("hsbile"))
    // A word-final cluster no Latin-script language ends a word with.
    assertTrue(LatinSpelling.isImplausible("kuredr"))
    assertTrue(LatinSpelling.isImplausible("balikcilr"))
    // Clusters inside a word are not judged; edges that Latin languages allow pass.
    assertFalse(LatinSpelling.isImplausible("Rechtsschutzversicherung"))
    assertFalse(LatinSpelling.isImplausible("strength"))
    assertFalse(LatinSpelling.isImplausible("Schwester"))
    assertFalse(LatinSpelling.isImplausible("Türkçe"))
  }
}
