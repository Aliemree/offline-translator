package dev.davidv.translator.library.narration

import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OtaSpoken
import dev.davidv.translator.library.ottoman.OttomanNarrationText
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageSpan
import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TranslationFailedException
import dev.davidv.translator.library.translate.BookLanguage
import dev.davidv.translator.library.translate.BookTextAccess
import dev.davidv.translator.library.translate.PageSegments
import dev.davidv.translator.library.translate.TranslatedSegment
import dev.davidv.translator.library.translate.TranslationStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationScriptTest {
  private class FakeAccess(
    private val segments: Map<Int, List<Segment>>,
    private val untrustedPages: Set<Int> = emptySet(),
    private val translate: (Segment) -> TranslatedSegment = { TranslatedSegment("çeviri ${it.id}", TranslationStatus.TRANSLATED) },
  ) : BookTextAccess {
    val pageCalls = mutableListOf<Triple<Int, String, Int>>()
    val translationCalls = mutableListOf<Pair<List<String>, String>>()

    override suspend fun pageSegments(
      pageIndex: Int,
      languageCode: String,
      priority: Int,
      onStage: (PageStage) -> Unit,
    ): PageSegments {
      pageCalls += Triple(pageIndex, languageCode, priority)
      val window =
        (maxOf(0, pageIndex - 2)..pageIndex + 1).map {
          PageText(it, PageOrigin.TEXT, emptyList(), emptyList(), geometryTrusted = it !in untrustedPages)
        }
      val pageSegments = segments[pageIndex].orEmpty()
      val origin = if (pageSegments.isEmpty()) PageOrigin.EMPTY else PageOrigin.TEXT
      return PageSegments(pageIndex, origin, pageSegments, window)
    }

    override suspend fun translatedPageSegments(
      segments: List<Segment>,
      languageCode: String,
      priority: Int,
      onCached: (List<TranslatedSegment?>) -> Unit,
    ): List<TranslatedSegment> {
      translationCalls += segments.map { it.id } to languageCode
      return segments.map(translate)
    }

    override suspend fun language(): BookLanguage = error("not used")

    override suspend fun setLanguage(
      code: String,
      translate: Boolean,
    ) = error("not used")
  }

  private fun rect(page: Int) = PdfRect(10f * page, 10f, 10f * page + 5f, 20f)

  private fun segment(
    page: Int,
    index: Int,
    text: String,
    spanPages: List<Int> = listOf(page),
    paragraph: Int = 0,
  ) = Segment("p$page:s$index", page, index, text, paragraph, spanPages.map { PageSpan(it, listOf(rect(it))) })

  private fun items(script: PageScript): PageScript.Items {
    assertTrue("expected Items, got $script", script is PageScript.Items)
    return script as PageScript.Items
  }

  private val turkish = NarrationSourceResolver.resolve(BookLanguage("tr", false), ReadMode.TRANSLATION)!!
  private val englishTranslated = NarrationSourceResolver.resolve(BookLanguage("en", true), ReadMode.TRANSLATION)!!
  private val englishOriginal = NarrationSourceResolver.resolve(BookLanguage("en", true), ReadMode.ORIGINAL)!!

  @Test
  fun turkishBookReadsSourceNormalizedWithoutTranslation() =
    runBlocking {
      val access = FakeAccess(mapOf(0 to listOf(segment(0, 0, "1923'te geldi."))))
      val script = NarrationScript(access, pageCount = 3, source = turkish)

      val item = items(script.page(0, priority = 7)).items.single()

      assertEquals("bin dokuz yüz yirmi üçte geldi.", item.spokenText)
      assertEquals("tr", item.language)
      assertEquals("p0:s0", item.segmentId)
      assertEquals(0, item.pageIndex)
      assertEquals(0, item.index)
      assertEquals(listOf(Triple(0, "tr", 7)), access.pageCalls)
      assertEquals(0, access.translationCalls.size)
      assertEquals(3, script.pageCount)
    }

  @Test
  fun lastSentenceOfAParagraphIsMarked() =
    runBlocking {
      val access =
        FakeAccess(
          mapOf(
            0 to
              listOf(
                segment(0, 0, "Bir.", paragraph = 0),
                segment(0, 1, "İki.", paragraph = 0),
                segment(0, 2, "Üç.", paragraph = 1),
                segment(0, 3, "Dört.", paragraph = 1),
              ),
          ),
        )

      val items = items(NarrationScript(access, pageCount = 1, source = turkish).page(0, priority = 0)).items

      // The window's last sentence may go on into a paragraph past the window, so it is not marked.
      assertEquals(listOf(false, true, false, false), items.map { it.endsParagraph })
    }

  @Test
  fun foreignTranslationModeReadsTurkishTranslation() =
    runBlocking {
      val access =
        FakeAccess(
          mapOf(4 to listOf(segment(3, 7, "Before.", listOf(3, 4)), segment(4, 0, "It is 14:30."))),
          translate = { TranslatedSegment("Saat 14:30.", TranslationStatus.TRANSLATED) },
        )
      val script = NarrationScript(access, pageCount = 9, source = englishTranslated)

      val item = items(script.page(4, priority = 2)).items.single()

      assertEquals("Saat on dört otuz.", item.spokenText)
      assertEquals("tr", item.language)
      assertEquals(listOf(listOf("p4:s0") to "en"), access.translationCalls)
    }

  @Test
  fun foreignOriginalModeReadsSourceWithSourceVoice() =
    runBlocking {
      val access = FakeAccess(mapOf(1 to listOf(segment(1, 0, "It is 14:30."))))
      val script = NarrationScript(access, pageCount = 3, source = englishOriginal)

      val item = items(script.page(1, priority = 0)).items.single()

      assertEquals("It is 14:30.", item.spokenText)
      assertEquals("en", item.language)
      assertEquals(0, access.translationCalls.size)
    }

  @Test
  fun crossPageSentenceBelongsToStartPage() =
    runBlocking {
      val access = FakeAccess(mapOf(4 to listOf(segment(3, 7, "Begins on three.", listOf(3, 4)), segment(4, 0, "Own sentence."))))
      val script = NarrationScript(access, pageCount = 9, source = englishOriginal)

      val page = items(script.page(4, priority = 0))

      assertEquals(listOf("p4:s0"), page.items.map { it.segmentId })
      assertTrue(page.skipped.isEmpty())
    }

  @Test
  fun continuationOnlyPageIsEmptyItemsNotNoText() =
    runBlocking {
      val access = FakeAccess(mapOf(4 to listOf(segment(3, 7, "Begins on three.", listOf(3, 4)))))
      val script = NarrationScript(access, pageCount = 9, source = englishTranslated)

      assertEquals(PageScript.Items(4, emptyList(), emptyList()), script.page(4, priority = 0))
      assertEquals(0, access.translationCalls.size)
    }

  @Test
  fun emptyPageIsNoText() =
    runBlocking {
      val script = NarrationScript(FakeAccess(emptyMap()), pageCount = 9, source = englishTranslated)

      assertEquals(PageScript.NoText(2), script.page(2, priority = 0))
    }

  @Test
  fun failedTranslationIsSkippedSuspectIsRead() =
    runBlocking {
      val access =
        FakeAccess(
          mapOf(5 to listOf(segment(5, 0, "First."), segment(5, 1, "Second."))),
          translate = {
            if (it.index == 0) {
              TranslatedSegment("First.", TranslationStatus.FAILED)
            } else {
              TranslatedSegment("İkinci.", TranslationStatus.SUSPECT)
            }
          },
        )
      val script = NarrationScript(access, pageCount = 9, source = englishTranslated)

      val page = items(script.page(5, priority = 0))

      assertEquals(listOf("p5:s1"), page.items.map { it.segmentId })
      assertEquals("İkinci.", page.items.single().spokenText)
      assertEquals(listOf(SkippedSegment("p5:s0", 5, SkipReason.TRANSLATION)), page.skipped)
    }

  @Test
  fun punctuationOnlySegmentDropped() =
    runBlocking {
      val access = FakeAccess(mapOf(0 to listOf(segment(0, 0, "* * *"), segment(0, 1, "Bir."))))
      val script = NarrationScript(access, pageCount = 1, source = turkish)

      val page = items(script.page(0, priority = 0))

      assertEquals(listOf("p0:s1"), page.items.map { it.segmentId })
      assertTrue(page.skipped.isEmpty())
    }

  @Test
  fun untrustedGeometrySpansDropped() =
    runBlocking {
      val access =
        FakeAccess(
          mapOf(4 to listOf(segment(4, 0, "Crosses into five.", listOf(4, 5)))),
          untrustedPages = setOf(5),
        )
      val script = NarrationScript(access, pageCount = 9, source = englishOriginal)

      val item = items(script.page(4, priority = 0)).items.single()

      assertEquals(listOf(PageSpan(4, listOf(rect(4)))), item.spans)
    }

  @Test
  fun resolverTable() {
    val tr = NarrationSourceResolver.resolve(BookLanguage("tr", false), ReadMode.ORIGINAL)
    assertEquals(NarrationSource("tr", "tr", translate = false, normalize = true), tr)
    assertEquals(tr, NarrationSourceResolver.resolve(BookLanguage("tr", false), ReadMode.TRANSLATION))

    assertEquals(
      NarrationSource("en", "tr", translate = true, normalize = true),
      NarrationSourceResolver.resolve(BookLanguage("en", true), ReadMode.TRANSLATION),
    )
    assertEquals(
      NarrationSource("he", "he", translate = false, normalize = false),
      NarrationSourceResolver.resolve(BookLanguage("he", true), ReadMode.ORIGINAL),
    )

    val untranslated = NarrationSourceResolver.resolve(BookLanguage("en", false), ReadMode.TRANSLATION)!!
    assertFalse(untranslated.translate)
    assertEquals("en", untranslated.voiceLanguage)
    assertFalse(untranslated.normalize)
  }

  @Test
  fun unknownLanguageResolvesToNull() {
    assertNull(NarrationSourceResolver.resolve(BookLanguage(null, false), ReadMode.TRANSLATION))
    assertNull(NarrationSourceResolver.resolve(BookLanguage(null, true), ReadMode.ORIGINAL))
  }

  @Test
  fun turkishBookIsNeverTranslated() =
    runBlocking {
      // A Turkish/Azerbaijani vote is stored as "tr"; even a stale translate flag or a regional tag
      // must not send a Turkish book to the translator.
      for (language in listOf(BookLanguage("tr", true), BookLanguage("tr_tr", true), BookLanguage("tr", false))) {
        for (mode in ReadMode.values()) {
          val source = NarrationSourceResolver.resolve(language, mode)!!
          assertFalse("$language $mode", source.translate)
          assertEquals("tr", source.voiceLanguage)
          val access = FakeAccess(mapOf(0 to listOf(segment(0, 0, "Bir cümle."))))
          items(NarrationScript(access, pageCount = 1, source = source).page(0, priority = 0))
          assertEquals(0, access.translationCalls.size)
        }
      }
    }

  @Test
  fun everyTranslationFailingSkipsEverySentence() =
    runBlocking {
      val access =
        FakeAccess(
          mapOf(2 to listOf(segment(2, 0, "One."), segment(2, 1, "Two."))),
          translate = { TranslatedSegment(it.text, TranslationStatus.FAILED) },
        )
      val page = items(NarrationScript(access, pageCount = 9, source = englishTranslated).page(2, priority = 0))

      assertTrue(page.items.isEmpty())
      assertEquals(
        listOf(SkippedSegment("p2:s0", 2, SkipReason.TRANSLATION), SkippedSegment("p2:s1", 2, SkipReason.TRANSLATION)),
        page.skipped,
      )
    }

  @Test
  fun unspeakableTranslationOfSpeakableSourceIsSkipped() =
    runBlocking {
      val access =
        FakeAccess(
          mapOf(2 to listOf(segment(2, 0, "Words here."), segment(2, 1, "More words."), segment(2, 2, "* * *"))),
          translate = {
            when (it.index) {
              0 -> TranslatedSegment("  ", TranslationStatus.TRANSLATED)
              1 -> TranslatedSegment("...", TranslationStatus.TRANSLATED)
              else -> TranslatedSegment("* * *", TranslationStatus.TRANSLATED)
            }
          },
        )
      val page = items(NarrationScript(access, pageCount = 9, source = englishTranslated).page(2, priority = 0))

      assertTrue(page.items.isEmpty())
      assertEquals(
        listOf(SkippedSegment("p2:s0", 2, SkipReason.TRANSLATION), SkippedSegment("p2:s1", 2, SkipReason.TRANSLATION)),
        page.skipped,
      )
    }

  @Test(expected = TranslationFailedException::class)
  fun translationCountMismatchIsTranslationFailure() {
    runBlocking {
      val access =
        object : BookTextAccess by FakeAccess(mapOf(2 to listOf(segment(2, 0, "One."), segment(2, 1, "Two.")))) {
          override suspend fun translatedPageSegments(
            segments: List<Segment>,
            languageCode: String,
            priority: Int,
            onCached: (List<TranslatedSegment?>) -> Unit,
          ): List<TranslatedSegment> = listOf(TranslatedSegment("Bir.", TranslationStatus.TRANSLATED))
        }
      NarrationScript(access, pageCount = 9, source = englishTranslated).page(2, priority = 0)
    }
  }

  @Test
  fun untrustedStartPageGeometryGivesNoSpans() =
    runBlocking {
      val access = FakeAccess(mapOf(4 to listOf(segment(4, 0, "Only on four."))), untrustedPages = setOf(4))
      val item = items(NarrationScript(access, pageCount = 9, source = englishOriginal).page(4, priority = 0)).items.single()

      assertTrue(item.spans.isEmpty())
      assertEquals("Only on four.", item.spokenText)
    }

  @Test
  fun segmentPageParses() {
    assertEquals(12, segmentPage("p12:s3"))
    assertEquals(0, segmentPage("p0:s0"))
    assertNull(segmentPage("x"))
    assertNull(segmentPage("p:s1"))
    assertNull(segmentPage("p3:s"))
    assertNull(segmentPage("p-1:s0"))
    assertNull(segmentPage("p1:s2:s3"))
  }

  // ---- Ottoman Turkish ----------------------------------------------------------------------

  private val ottomanModern = NarrationSourceResolver.resolve(BookLanguage("ota", false), ReadMode.TRANSLATION)!!
  private val ottomanLatin = NarrationSourceResolver.resolve(BookLanguage("ota", false), ReadMode.ORIGINAL)!!

  /** A fake reader: [answer] gives each segment's spoken form in the asked layer; it records the layers asked. */
  private class FakeOttoman(
    private val answer: (Segment, OtaLayer) -> OtaSpoken?,
  ) : OttomanNarrationText {
    val layers = mutableListOf<OtaLayer>()
    var unavailable = false

    override suspend fun sentences(
      segments: List<Segment>,
      window: List<PageText>,
      layer: OtaLayer,
    ): List<OtaSpoken?>? {
      layers += layer
      return if (unavailable) null else segments.map { answer(it, layer) }
    }
  }

  private val ottomanPage =
    mapOf(
      0 to
        listOf(
          segment(0, 0, "بو کتاب گوزلدر."),
          segment(0, 1, "لا ضرر و لا ضرار."),
          segment(0, 2, "سنه ۱۳۲۶ [؟] قیش."),
        ),
    )

  private val ottomanAnswers: (Segment, OtaLayer) -> OtaSpoken? = { segment, layer ->
    when (segment.index) {
      0 -> OtaSpoken.Text(if (layer == OtaLayer.LATN) "Bu kitâb güzeldir." else "Bu kitap güzeldir.")
      1 -> OtaSpoken.Quote
      // The engine's placeholder for an unreadable word was cut by OttomanSpeech already.
      else -> OtaSpoken.Text(if (layer == OtaLayer.LATN) "Sene 1326 kış." else "Yıl 1326 kış.")
    }
  }

  @Test
  fun ottomanItemsCarrySourceSpansAndSameIds() =
    runBlocking {
      val access = FakeAccess(ottomanPage)
      val modern = items(NarrationScript(access, 3, ottomanModern, ottoman = FakeOttoman(ottomanAnswers)).page(0, priority = 0))
      val latin = items(NarrationScript(access, 3, ottomanLatin, ottoman = FakeOttoman(ottomanAnswers)).page(0, priority = 0))

      assertEquals(listOf("p0:s0", "p0:s2"), modern.items.map { it.segmentId })
      assertEquals(modern.items.map { it.segmentId }, latin.items.map { it.segmentId })
      val source = ottomanPage.getValue(0)
      assertEquals(source[0].pageSpans, modern.items[0].spans)
      assertEquals(source[0].pageSpans, latin.items[0].spans)
      assertEquals("Bu kitap güzeldir.", modern.items[0].spokenText)
      assertEquals("Bu kitab güzeldir.", latin.items[0].spokenText)
      assertTrue(modern.items.all { it.language == "tr" })
    }

  @Test
  fun quoteSentenceSkippedAsQuote() =
    runBlocking {
      val page = items(NarrationScript(FakeAccess(ottomanPage), 3, ottomanModern, ottoman = FakeOttoman(ottomanAnswers)).page(0, 0))

      assertEquals(listOf(SkippedSegment("p0:s1", 0, SkipReason.QUOTE)), page.skipped)
      assertTrue(page.items.none { it.segmentId == "p0:s1" })
    }

  @Test
  fun quotationInsideASpokenSentenceIsReportedAsQuote() =
    runBlocking {
      // The Turkish words are read; the Arabic-script part left out of them is counted as a quotation.
      val answers: (Segment, OtaLayer) -> OtaSpoken? = { _, _ -> OtaSpoken.Text("Hadis-i şerifte buyrulmuştur.", droppedQuote = true) }
      val page = items(NarrationScript(FakeAccess(ottomanPage), 3, ottomanModern, ottoman = FakeOttoman(answers)).page(0, 0))

      assertEquals(3, page.items.size)
      assertEquals(List(3) { SkipReason.QUOTE }, page.skipped.map { it.reason })
      val silent: (Segment, OtaLayer) -> OtaSpoken? = { _, _ -> OtaSpoken.Text("", droppedQuote = true) }
      val empty = items(NarrationScript(FakeAccess(ottomanPage), 3, ottomanModern, ottoman = FakeOttoman(silent)).page(0, 0))
      assertTrue(empty.items.isEmpty())
      assertEquals(List(3) { SkipReason.QUOTE }, empty.skipped.map { it.reason })
    }

  @Test
  fun unreadablePlaceholderNotSpoken() =
    runBlocking {
      // Every word of the sentence was unreadable: nothing is left to say, and it is reported.
      val answers: (Segment, OtaLayer) -> OtaSpoken? = { _, _ -> OtaSpoken.Text("") }
      val page = items(NarrationScript(FakeAccess(ottomanPage), 3, ottomanLatin, ottoman = FakeOttoman(answers)).page(0, 0))

      assertTrue(page.items.isEmpty())
      assertEquals(List(3) { SkipReason.TRANSLATION }, page.skipped.map { it.reason })
      val spoken = items(NarrationScript(FakeAccess(ottomanPage), 3, ottomanLatin, ottoman = FakeOttoman(ottomanAnswers)).page(0, 0))
      assertTrue(spoken.items.none { "okunamad" in it.spokenText || "[" in it.spokenText })
      assertEquals("Sene bin üç yüz yirmi altı kış.", spoken.items[1].spokenText)
    }

  @Test
  fun missingLexiconStillReadsRuleReadings() =
    runBlocking {
      // Without the lexicon pack the engine reads by its spelling rules; narration reads those
      // readings and marks each one as guessed, so the bar can say the readings are estimates.
      val rulesOnly: (Segment, OtaLayer) -> OtaSpoken? = { _, _ -> OtaSpoken.Text("Bu kitab güzeldir.", guessed = true) }
      val page = items(NarrationScript(FakeAccess(ottomanPage), 3, ottomanModern, ottoman = FakeOttoman(rulesOnly)).page(0, 0))

      assertEquals(3, page.items.size)
      assertTrue(page.items.all { it.guessedReading })
      assertTrue(page.skipped.isEmpty())
      val withPack = items(NarrationScript(FakeAccess(ottomanPage), 3, ottomanModern, ottoman = FakeOttoman(ottomanAnswers)).page(0, 0))
      assertTrue(withPack.items.none { it.guessedReading })
    }

  @Test
  fun ottomanEngineUnavailableFailsThePageWithoutArabic() {
    val reader = FakeOttoman(ottomanAnswers).apply { unavailable = true }
    for (ottoman in listOf(reader, null)) {
      assertThrowsOttomanReadingFailed {
        NarrationScript(FakeAccess(ottomanPage), 3, ottomanModern, ottoman = ottoman).page(0, 0)
      }
    }
  }

  @Test
  fun bergamotNeverCalledForOttoman() =
    runBlocking {
      val access = FakeAccess(ottomanPage)
      val reader = FakeOttoman(ottomanAnswers)
      NarrationScript(access, 3, ottomanModern, ottoman = reader).page(0, 0)
      NarrationScript(access, 3, ottomanLatin, ottoman = reader).page(0, 0)

      assertEquals(0, access.translationCalls.size)
      assertEquals(listOf(OtaLayer.MODERN, OtaLayer.LATN), reader.layers)
      assertEquals(listOf(Triple(0, "ota", 0), Triple(0, "ota", 0)), access.pageCalls)
    }

  @Test
  fun ottomanSentenceWithoutOriginalLosesArabicScriptAndReportsIt() =
    runBlocking {
      // A mostly Latin sentence has no Ottoman reading; its Arabic-script words are not spoken,
      // and the listener is told a part was left out.
      val access = FakeAccess(mapOf(0 to listOf(segment(0, 0, "Paris'de بو basıldı."), segment(0, 1, "Paris'de basıldı."))))
      val reader = FakeOttoman { _, _ -> null }
      val page = items(NarrationScript(access, 3, ottomanLatin, ottoman = reader).page(0, 0))

      assertEquals(listOf("Paris'de basıldı.", "Paris'de basıldı."), page.items.map { it.spokenText })
      assertEquals(listOf(SkippedSegment("p0:s0", 0, SkipReason.QUOTE)), page.skipped)
    }

  private fun assertThrowsOttomanReadingFailed(block: suspend () -> Unit) {
    try {
      runBlocking { block() }
    } catch (e: OttomanReadingFailedException) {
      return
    }
    throw AssertionError("expected OttomanReadingFailedException")
  }
}
