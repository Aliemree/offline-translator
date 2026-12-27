package dev.davidv.translator.library.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationInputTest {
  @Test
  fun hebrewPointsAndCantillationAreRemovedForTheEngine() {
    // "תַּכֵּף" with patah, dagesh and tsere, and a stray point that the PDF set apart from its word.
    assertEquals("תכף עמד", TranslationInput.forEngine("תַּכֵּף ֵּ עמד", "he"))
    assertEquals("שם", TranslationInput.forEngine("שֵׁם", "iw"))
  }

  @Test
  fun hebrewPunctuationMarksStay() {
    // Maqaf (U+05BE) joins words and sof pasuq (U+05C3) ends a verse.
    assertEquals("בית־ספר׃", TranslationInput.forEngine("בֵּית־סֵפֶר׃", "he"))
  }

  @Test
  fun otherLanguagesKeepTheirMarks() {
    // Yiddish spells vowels with the same points.
    assertEquals("אַ ביסל", TranslationInput.forEngine("אַ ביסל", "yi"))
    assertEquals("çalış", TranslationInput.forEngine("çalış", "he"))
  }

  @Test
  fun cacheTextChangesOnlyWhenTheEngineInputDoes() {
    assertEquals("Plain text.", TranslationInput.cacheText("Plain text.", "en"))
    assertEquals("עמד", TranslationInput.cacheText("עמד", "he"))
    assertNotEquals("שֵׁם", TranslationInput.cacheText("שֵׁם", "he"))
  }

  @Test
  fun oldJapaneseSpellingGoesToTheEngineInModernSpelling() {
    assertEquals("気が早いな。", TranslationInput.forEngine("氣が早いな。", "ja"))
    assertEquals("行って来た", TranslationInput.forEngine("行つて來た", "ja_JP"))
  }

  @Test
  fun modernJapaneseAndOtherLanguagesKeepTheirKanji() {
    assertEquals("今日は気分がいい。", TranslationInput.forEngine("今日は気分がいい。", "ja"))
    // Traditional Chinese keeps its forms; only Japanese input is modernized.
    assertEquals("來學", TranslationInput.forEngine("來學", "zh_hant"))
  }

  @Test
  fun oldJapaneseSpellingChangesTheCacheKeyAndModernJapaneseKeepsIt() {
    assertEquals("今日は気分がいい。", TranslationInput.cacheText("今日は気分がいい。", "ja"))
    assertNotEquals("氣が早いな。", TranslationInput.cacheText("氣が早いな。", "ja"))
  }

  @Test
  fun capitalizedHeadingsGoToTheEngineWithWordCapitalsAndComeBackInCapitals() {
    assertEquals("Story Of The Door", TranslationInput.forEngine("STORY OF THE DOOR", "en"))
    assertEquals("Search For Mr. Hyde", TranslationInput.forEngine("SEARCH FOR MR. HYDE", "en"))
    assertEquals("Erstes Buch", TranslationInput.forEngine("ERSTES BUCH", "de"))
    assertEquals("KAPININ HİKAYESİ", TranslationInput.fromEngine("STORY OF THE DOOR", "Kapının Hikayesi"))
    assertEquals("Kapının hikayesi", TranslationInput.fromEngine("Story of the door", "Kapının hikayesi"))
  }

  @Test
  fun romanNumeralsInitialsAndNamesKeepTheirCapitals() {
    assertEquals("Chapter IV", TranslationInput.forEngine("CHAPTER IV", "en"))
    assertEquals("Book I", TranslationInput.forEngine("BOOK I", "en"))
    assertEquals("Part II.", TranslationInput.forEngine("PART II.", "en"))
    assertEquals("Louis XIV Et Moi", TranslationInput.forEngine("LOUIS XIV ET MOI", "fr"))
    assertEquals("XXXVII Dans Lequel Phileas Fogg", TranslationInput.forEngine("XXXVII DANS LEQUEL PHILEAS FOGG", "fr"))
    assertEquals("Βιβλιοπωλειον Γεωργιου I. Βασιλειου", TranslationInput.forEngine("ΒΙΒΛΙΟΠΩΛΕΙΟΝ ΓΕΩΡΓΙΟΥ I. ΒΑΣΙΛΕΙΟΥ", "el"))
    // A two-letter word with L, C, D or M is a word, not a numeral.
    assertEquals("Storia Di Un Burattino", TranslationInput.forEngine("STORIA DI UN BURATTINO", "it"))
    assertEquals("BÖLÜM IV", TranslationInput.fromEngine("CHAPTER IV", "Bölüm IV"))
    assertEquals("BÖLÜM IV", TranslationInput.fromEngine("CHAPTER IV", "Bölüm iv"))
    assertEquals("LOUIS XIV VE BEN", TranslationInput.fromEngine("LOUIS XIV ET MOI", "Louis XIV ve ben"))
    assertEquals("BAYAN WILLIAMS'IN", TranslationInput.fromEngine("MRS. WILLIAMS", "Bayan Williams'ın"))
  }

  @Test
  fun turkishSuffixesAndWordsTakeTurkishCapitalsEvenWhenTheSourceHasTheSameLetters() {
    assertEquals(
      "DR. JEKYLL'İN EVİNDE BİR GECE",
      TranslationInput.fromEngine("A NIGHT IN DR. JEKYLL'S HOUSE", "Dr. Jekyll'in evinde bir gece"),
    )
    assertEquals("NEDEN SMITH'İ ÖLDÜRDÜM", TranslationInput.fromEngine("WHY I KILLED SMITH", "Neden Smith'i öldürdüm"))
    assertEquals("FİLM", TranslationInput.fromEngine("THE FILM", "Film"))
    assertEquals("YENİ BİR FİLM", TranslationInput.fromEngine("A NEW FILM", "Yeni bir film"))
    assertEquals("PHILEAS FOGG'UN İÇİNDE OLDUĞU", TranslationInput.fromEngine("IN WHICH PHILEAS FOGG IS", "Phileas Fogg'un içinde olduğu"))
    assertEquals("SMITH'İ KİM ÖLDÜRDÜ", TranslationInput.fromEngine("WHO KILLED SMITH", "Smith'i kim öldürdü"))
    // The engine often answers a heading in word capitals; a capital there marks no name.
    assertEquals("RADYO VE FİLM", TranslationInput.fromEngine("THE RADIO AND THE FILM", "Radyo Ve Film"))
    assertEquals("MR. SMITH'İN FİLMİ", TranslationInput.fromEngine("THE FILM OF MR. SMITH", "Mr. Smith'in Filmi"))
    assertEquals(
      "DR. JEKYLL'İN EVİNDE BİR GECE",
      TranslationInput.fromEngine("A NIGHT IN DR. JEKYLL'S HOUSE", "Dr. Jekyll'in Evinde Bir Gece"),
    )
  }

  @Test
  fun namesCopiedFromTheSourceKeepTheirCapitalsAtAnyPosition() {
    assertEquals("BAYAN WILLIAMS", TranslationInput.fromEngine("MRS. WILLIAMS", "Bayan Williams"))
    assertEquals("BAYAN WILLIAMS VE BEN", TranslationInput.fromEngine("MRS. WILLIAMS AND I", "Bayan Williams Ve Ben"))
    assertEquals("BEN VE DAVID", TranslationInput.fromEngine("I AND DAVID", "Ben Ve David"))
    assertEquals("DAVID İLE BULUŞMAK", TranslationInput.fromEngine("MEETING DAVID", "David ile buluşmak"))
    assertEquals("DAVID NE GÖRDÜK", TranslationInput.fromEngine("WHAT DAVID SAW", "David Ne Gördük"))
    assertEquals("DAVID İLE PARIS'TE", TranslationInput.fromEngine("MIT DAVID IN PARIS", "David Ile Paris'te"))
    assertEquals("MONTE-CRISTO KONTU", TranslationInput.fromEngine("LE COMTE DE MONTE-CRISTO", "Monte-Cristo Kontu"))
  }

  @Test
  fun turkishWordsSpelledLikeASourceWordTakeTurkishCapitalsEvenFirst() {
    assertEquals("FİLM VE RADYO", TranslationInput.fromEngine("FILM AND RADIO", "Film Ve Radyo"))
    assertEquals("FİLM SANATTIR", TranslationInput.fromEngine("FILM IS ART", "Film Sanattır"))
  }

  @Test
  fun wordCapitalWithADotlessIIsReadAsTheDottedTurkishCapital() {
    assertEquals(
      "HENRY JEKYLL'İN DAVAYLA İLK İFADESİ",
      TranslationInput.fromEngine("HENRY JEKYLL'S FULL STATEMENT OF THE CASE", "Henry Jekyll'in Davayla Ilk Ifadesi"),
    )
    assertEquals("ILIK IRMAK IŞIĞI", TranslationInput.fromEngine("THE WARM RIVER LIGHT", "Ilık Irmak Işığı"))
  }

  @Test
  fun arabicVowelSignsAndTatweelAreRemovedForTheEngine() {
    assertEquals("ذهب الولد إلى المدرسة صباحا.", TranslationInput.forEngine("ذَهَبَ الوَلَدُ إِلَى المَدْرَسَةِ صَبَاحًا.", "ar"))
    assertEquals("کتاب خود را به مدرسه بردم.", TranslationInput.forEngine("کِتابِ خود را به مَدرِسه بُردَم.", "fa"))
    assertEquals("ولكن شتان ما بيننا", TranslationInput.forEngine("ولكن شتـان مـا بـينـنـا", "ar"))
    // Hamza above may spell a letter and stays.
    assertEquals("\u0647\u0654", TranslationInput.forEngine("\u0647\u0654", "fa"))
    assertNotEquals("صَبَاحًا", TranslationInput.cacheText("صَبَاحًا", "ar"))
  }

  @Test
  fun capitalsNeedThreeLettersAndNoLowercase() {
    assertTrue(TranslationInput.isCapitalized("HYDE"))
    assertFalse(TranslationInput.isCapitalized("OK"))
    assertFalse(TranslationInput.isCapitalized("NASA said so."))
    assertFalse(TranslationInput.isCapitalized("XIV"))
    assertFalse(TranslationInput.isCapitalized("(#6D, #6K)"))
    assertEquals("VIII", TranslationInput.forEngine("VIII", "pt"))
  }

  @Test
  fun numbersArePlaceholdersAndComeBackWithFittedSuffixes() {
    val protected = TranslationInput.protectNumbers("Am 4. Mai 1771")
    assertEquals("Am [1]. Mai [2]", protected.text)
    assertEquals(listOf("4", "1771"), protected.numbers)
    assertEquals("4'te. Mayıs 1771", TranslationInput.restoreNumbers("[1]'de. Mayıs [2]", protected))
    assertEquals("1771 Mayıs 4", TranslationInput.restoreNumbers("[2] Mayıs [1]", protected))
  }

  @Test
  fun restoredNumbersMustAllComeBackOnceWithoutNewDigits() {
    val protected = TranslationInput.protectNumbers("Am 4. Mai 1771")
    assertNull(TranslationInput.restoreNumbers("[1]'de Mayıs", protected))
    assertNull(TranslationInput.restoreNumbers("[1] [1] Mayıs [2]", protected))
    assertNull(TranslationInput.restoreNumbers("[1] Mayıs [2] 17", protected))
    assertNull(TranslationInput.restoreNumbers("[1] Mayıs [3]", protected))
  }

  @Test
  fun numbersWithSeparatorsAreOnePlaceholder() {
    assertEquals(listOf("1,000", "12:30", "١٩٧٥"), TranslationInput.protectNumbers("1,000 at 12:30 in ١٩٧٥.").numbers)
  }

  @Test
  fun turkishSuffixesFollowTheNumberReading() {
    val cases =
      listOf(
        Triple("4", "de", "te"),
        Triple("1771", "te", "de"),
        Triple("5", "a", "e"),
        Triple("2", "a", "ye"),
        Triple("6", "in", "nın"),
        Triple("4", "nın", "ün"),
        Triple("2", "ünde", "sinde"),
        Triple("4", "inci", "üncü"),
        Triple("2", "inci", "nci"),
        Triple("10", "dan", "dan"),
        Triple("40", "de", "ta"),
        Triple("100", "deki", "deki"),
        Triple("3", "ten", "ten"),
        Triple("1000", "lerde", "lerde"),
        Triple("90", "lı", "lı"),
      )
    for ((number, suffix, expected) in cases) {
      assertEquals("$number'$suffix", expected, TurkishNumberSuffix.fitted(number, suffix))
    }
  }

  @Test
  fun cacheTextChangesForCapitalsButNotForNumbers() {
    assertEquals("In 1975.", TranslationInput.cacheText("In 1975.", "en"))
    assertNotEquals("THE END", TranslationInput.cacheText("THE END", "en"))
  }

  @Test
  fun suffixAfterAThousandsGroupFollowsBinOrMilyon() {
    val cases =
      listOf(
        Triple("2.000", "e", "e"),
        Triple("10,000", "de", "de"),
        Triple("10.000", "da", "de"),
        Triple("1.000.000", "i", "u"),
        Triple("2.500", "de", "de"),
        Triple("1.234", "e", "e"),
        Triple("12:30", "da", "da"),
        Triple("3,14", "e", "e"),
      )
    for ((number, suffix, expected) in cases) {
      assertEquals("$number'$suffix", expected, TurkishNumberSuffix.fitted(number, suffix))
    }
  }

  @Test
  fun restoredNumbersComeBackInAsciiDigits() {
    val protected = TranslationInput.protectNumbers("في سنة ١٢٣٤ وأقمنا بها ٣ أيام و١٬٢٣٤٫٥ درهم")
    assertEquals(listOf("١٢٣٤", "٣", "١٬٢٣٤٫٥"), protected.numbers)
    assertEquals("1234 yılında 3 gün ve 1.234,5 dirhem", TranslationInput.restoreNumbers("[1] yılında [2] gün ve [3] dirhem", protected))
  }

  @Test
  fun numbersWrittenAsTurkishWordsAreRecognized() {
    assertTrue(TranslationInput.missingNumbersAreWords("وأقمنا بها ٣ أيام", "ve orada üç gün kaldık."))
    assertTrue(TranslationInput.missingNumbersAreWords("Am 10. Mai", "Mayısın onuncu günü"))
    assertTrue(TranslationInput.missingNumbersAreWords("He was 1975 years", "Bin dokuz yüz yetmiş beş yaşındaydı"))
    assertFalse(TranslationInput.missingNumbersAreWords("Am 4. Mai 1771", "17 Mayıs 2017'de"))
    assertFalse(TranslationInput.missingNumbersAreWords("Took 10 of them", "Onları aldı."))
    assertFalse(TranslationInput.missingNumbersAreWords("In 1975.", "1975'te."))
  }

  @Test
  fun numberWordsThatAreAlsoOrdinaryWordsAreNoProofTheNumberSurvived() {
    assertFalse(TranslationInput.missingNumbersAreWords("Chapter 1: A Strange Man", "Bölüm: Garip Bir Adam"))
    assertFalse(TranslationInput.missingNumbersAreWords("On 7 May he ate the bread.", "Mayıs ayında ekmeği yedi."))
    assertFalse(TranslationInput.missingNumbersAreWords("He paid 1000 francs and rode away.", "Frank ödedi ve atına bin dedi."))
    assertFalse(TranslationInput.missingNumbersAreWords("He saw 100 faces.", "Yüz yüz gördü."))
    assertFalse(TranslationInput.missingNumbersAreWords("Took 10 of them", "On tanesini aldı."))
    assertTrue(TranslationInput.missingNumbersAreWords("Chapter 1", "Birinci bölüm"))
    assertTrue(TranslationInput.missingNumbersAreWords("Day 7", "Yedinci gün"))
    assertTrue(TranslationInput.missingNumbersAreWords("He was 12.", "On iki yaşındaydı."))
  }

  @Test
  fun germanDayOrdinalBeforeAMonthIsGivenAsAPlainDay() {
    // The models read the ordinal dot of "4. Mai" as a sentence end ("4 Üzerinde. Mayıs 1771").
    assertEquals("Am 4 Mai 1771", TranslationInput.forEngine("Am 4. Mai 1771", "de"))
    assertEquals("Wahlheim, den 30 November", TranslationInput.forEngine("Wahlheim, den 30. November", "de"))
    assertEquals("Es war der 1 Januar.", TranslationInput.forEngine("Es war der 1. Januar.", "de"))
    assertEquals("Am 3 März 1800", TranslationInput.forEngine("Am 3. März 1800", "de"))
  }

  @Test
  fun germanOldMonthNamesAfterADayAreGivenInModernSpelling() {
    assertEquals("Am 16 Juni 1771", TranslationInput.forEngine("Am 16. Junius 1771", "de"))
    assertEquals("Am 1 Juli", TranslationInput.forEngine("Am 1. Julius", "de"))
  }

  @Test
  fun germanTextWithoutADateIsLeftAlone() {
    val text = "Er hieß Julius. Im Mai kam er, 4. Kapitel."
    assertEquals(text, TranslationInput.forEngine(text, "de"))
    // A section number before a capitalized word that is no month stays.
    assertEquals("Am 4. Tag", TranslationInput.forEngine("Am 4. Tag", "de"))
  }

  @Test
  fun dateFormsOfOtherLanguagesAreLeftAlone() {
    // French, Spanish and Italian dates already come out right ("4 Mayıs 1771'de").
    assertEquals("Le 1er juillet 1771", TranslationInput.forEngine("Le 1er juillet 1771", "fr"))
    assertEquals("El 4 de mayo de 1771", TranslationInput.forEngine("El 4 de mayo de 1771", "es"))
    assertEquals("Il 4. maggio 1771", TranslationInput.forEngine("Il 4. maggio 1771", "it"))
  }

  @Test
  fun aLoneAngleMarkThatOpensOrClosesASegmentIsLeftOut() {
    // A printed ornament before a title, extracted as "<", came out as "<Bin ve bir gece".
    assertEquals("ألف ليلة وليلة", TranslationInput.forEngine("<ألف ليلة وليلة", "ar"))
    assertEquals("Chapitre premier", TranslationInput.forEngine("‹ Chapitre premier", "fr"))
    assertEquals("The end", TranslationInput.forEngine("The end ›", "en"))
    // Paired marks and comparisons stay.
    assertEquals("‹Oui›, dit-il", TranslationInput.forEngine("‹Oui›, dit-il", "fr"))
    assertEquals("x < 3", TranslationInput.forEngine("x < 3", "en"))
  }

  @Test
  fun aSegmentThatIsOnlyARomanNumeralKeepsItsText() {
    // "I." alone, a chapter number, came out as the pronoun ("Ben.").
    assertEquals("I.", TranslationInput.fromEngine("I.", "Ben."))
    assertEquals("XIV", TranslationInput.fromEngine("XIV", "On dört"))
    assertEquals("IV.", TranslationInput.fromEngine("IV.", "- IV."))
    assertEquals("Bölüm I", TranslationInput.fromEngine("Capitolo I", "Bölüm I"))
    assertEquals("Ben.", TranslationInput.fromEngine("Io.", "Ben."))
  }
}
