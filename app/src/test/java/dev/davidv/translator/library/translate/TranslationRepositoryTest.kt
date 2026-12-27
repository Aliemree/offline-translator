package dev.davidv.translator.library.translate

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.SegmentTranslationDao
import dev.davidv.translator.library.data.SegmentTranslationEntity
import dev.davidv.translator.library.text.FakeBookEngine
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TranslationFailedException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TranslationRepositoryTest {
  private lateinit var db: OkumaHaneDatabase
  private lateinit var dao: SegmentTranslationDao
  private lateinit var engine: FakeBookEngine
  private lateinit var queue: HeavyWorkQueue
  private lateinit var repository: TranslationRepository

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    dao = db.segmentTranslationDao()
    engine = FakeBookEngine().apply { pairs = setOf("en" to "tr") }
    queue = HeavyWorkQueue(Dispatchers.IO)
    repository = TranslationRepository(dao, engine, queue, Dispatchers.IO)
    runBlocking { db.bookDao().insert(BookEntity(BOOK, "Title", "$BOOK.pdf", "sha-$BOOK", 1024, 10, 0, null, null)) }
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun segment(
    index: Int,
    text: String,
    page: Int = 0,
  ) = Segment("p$page:s$index", page, index, text, 0, emptyList())

  private fun segments(vararg texts: String): List<Segment> = texts.mapIndexed { index, text -> segment(index, text) }

  private suspend fun translate(
    segments: List<Segment>,
    source: String = "en",
    priority: Int = HeavyWorkQueue.PRIORITY_VISIBLE_PAGE,
  ): List<TranslatedSegment> = repository.translations(BOOK, segments, source, priority)

  private fun List<TranslatedSegment>.texts() = map { it.text }

  private suspend fun rows(page: Int = 0): List<SegmentTranslationEntity> = dao.find(BOOK, page, "en>tr", engine.version)

  private suspend fun waitUntil(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(5) }
  }

  @Test
  fun translatesInOrderAndCaches() =
    runBlocking {
      val input = segments("One.", "Two.", "Three.")
      val first = translate(input)
      assertEquals(listOf("tr:One.", "tr:Two.", "tr:Three."), first.texts())
      assertTrue(first.all { it.status == TranslationStatus.TRANSLATED })
      assertEquals(1, engine.translateCalls.size)

      val second = translate(input)
      assertEquals(first, second)
      assertEquals(1, engine.translateCalls.size)
      assertEquals(3, rows().size)
    }

  @Test
  fun duplicateSentencesKeepOrderAndCount() =
    runBlocking {
      val result = translate(segments("Yes.", "No.", "Yes."))
      assertEquals(3, result.size)
      assertEquals(result[0], result[2])
      assertEquals("tr:No.", result[1].text)
      assertEquals(listOf("Yes.", "No.", "Yes."), engine.translateCalls.single())
    }

  @Test
  fun onlyMissingSegmentsSentToEngine() =
    runBlocking {
      translate(listOf(segment(1, "Two.")))
      engine.translateCalls.clear()

      val result = translate(segments("One.", "Two.", "Three."))
      assertEquals(listOf("tr:One.", "tr:Two.", "tr:Three."), result.texts())
      assertEquals(listOf("One.", "Three."), engine.translateCalls.single())
    }

  @Test
  fun changedSourceTextInvalidatesEntry() =
    runBlocking {
      translate(listOf(segment(0, "Old text.")))
      val result = translate(listOf(segment(0, "New text.")))
      assertEquals("tr:New text.", result.single().text)
      assertEquals(2, engine.translateCalls.size)
      // The row of the old text is removed when the segment is translated again.
      assertEquals(listOf(sourceHash("New text.")), rows().map { it.sourceHash })
    }

  @Test
  fun modelVersionChangeInvalidatesCache() =
    runBlocking {
      translate(segments("One."))
      engine.version = "v2"
      engine.translate = { "new:$it" }
      assertEquals("new:One.", translate(segments("One.")).single().text)
      assertEquals(2, engine.translateCalls.size)
      assertTrue(dao.find(BOOK, 0, "en>tr", "v1").isEmpty())
    }

  @Test
  fun unrelatedPackChangeKeepsCache() =
    runBlocking {
      translate(segments("One."))
      engine.versions["de" to "tr"] = "de-v2"
      engine.versions["fr" to "en"] = "fr-v2"
      translate(segments("One."))
      assertEquals(1, engine.translateCalls.size)

      engine.versions["en" to "tr"] = "en-v2"
      translate(segments("One."))
      assertEquals(2, engine.translateCalls.size)
    }

  @Test
  fun retranslatingAPageDropsRowsOfAnotherPairAndOfRemovedSentences() =
    runBlocking {
      engine.pairs = setOf("en" to "tr", "de" to "tr")
      translate(segments("Hallo.", "Welt."), source = "de")
      translate(segments("One.", "Two.", "Three."))
      // The page now ends after two sentences, and the second one changed.
      translate(segments("One.", "Second."))
      assertEquals(listOf(0, 1), rows().map { it.segmentIndex })
      assertTrue(dao.find(BOOK, 0, "de>tr", engine.version).isEmpty())
    }

  @Test
  fun cacheIsKeyedByPageAndSegmentIndex() =
    runBlocking {
      val input = listOf(segment(4, "Same.", page = 1), segment(0, "Same.", page = 2))
      translate(input)
      engine.translateCalls.clear()
      assertEquals(listOf("tr:Same.", "tr:Same."), translate(input).texts())
      assertTrue(engine.translateCalls.isEmpty())
      assertEquals(4, rows(page = 1).single().segmentIndex)
      assertEquals(0, rows(page = 2).single().segmentIndex)
    }

  @Test
  fun missingPairThrowsWithoutCallingEngine() =
    runBlocking {
      try {
        translate(segments("Hallo."), source = "de")
        fail("expected MissingPackException")
      } catch (e: MissingPackException) {
        assertEquals(MissingPackKind.TRANSLATION, e.kind)
        assertEquals("de", e.sourceLanguage)
      }
      assertTrue(engine.translateCalls.isEmpty())
    }

  @Test
  fun turkishSourceIsRejectedWithoutCallingEngine() =
    runBlocking {
      for (source in listOf("tr", "tr-TR")) {
        try {
          translate(segments("Merhaba."), source = source)
          fail("expected IllegalArgumentException for $source")
        } catch (e: IllegalArgumentException) {
          // A Turkish book is shown as it is.
        }
      }
      assertTrue(engine.translateCalls.isEmpty())
    }

  @Test
  fun lengthMismatchFails() =
    runBlocking {
      engine.transformTranslations = { it.dropLast(1) }
      try {
        translate(segments("One.", "Two.", "Three."))
        fail("expected TranslationFailedException")
      } catch (e: TranslationFailedException) {
        // No sentence could be paired with its translation.
      }
      assertTrue(rows().isEmpty())
    }

  @Test
  fun engineErrorPropagates() =
    runBlocking {
      engine.failTranslationWith = TranslationFailedException("x")
      try {
        translate(segments("One.", "Two."))
        fail("expected TranslationFailedException")
      } catch (e: TranslationFailedException) {
        assertEquals("x", e.message)
      }
    }

  @Test
  fun failingSegmentIsMarkedAndTheOthersAreTranslated() =
    runBlocking {
      engine.translate = { if (it == "Bad.") throw TranslationFailedException("unroutable") else "tr:$it" }
      val result = translate(segments("One.", "Bad.", "Three."))
      assertEquals(listOf("tr:One.", "Bad.", "tr:Three."), result.texts())
      assertEquals(
        listOf(TranslationStatus.TRANSLATED, TranslationStatus.FAILED, TranslationStatus.TRANSLATED),
        result.map { it.status },
      )
      // A failed segment is not cached, so it is tried again next time.
      assertEquals(listOf(0, 2), rows().map { it.segmentIndex })
    }

  @Test
  fun failingBatchIsSplitInHalves() =
    runBlocking {
      engine.translate = { if (it == "Bad 5.") throw TranslationFailedException("unroutable") else "tr:$it" }
      val input = (0 until 16).map { segment(it, if (it == 5) "Bad 5." else "Good $it.") }
      val result = translate(input)
      assertEquals(TranslationStatus.FAILED, result[5].status)
      assertEquals(15, result.count { it.status == TranslationStatus.TRANSLATED })
      // 16 -> 8 -> 4 -> 2 -> 1: one call for the batch and two per halving.
      assertEquals(9, engine.translateCalls.size)
    }

  @Test
  fun blankSegmentsDoNotCountAsTranslated() =
    runBlocking {
      engine.failTranslationWith = TranslationFailedException("x")
      try {
        translate(segments("One.", " "))
        fail("expected TranslationFailedException")
      } catch (e: TranslationFailedException) {
        assertEquals("x", e.message)
      }
    }

  @Test
  fun missingPackDuringTranslationPropagates() =
    runBlocking {
      engine.failTranslationWith = MissingPackException(MissingPackKind.TRANSLATION, "en")
      try {
        translate(segments("One."))
        fail("expected MissingPackException")
      } catch (e: MissingPackException) {
        assertEquals(1, engine.translateCalls.size)
      }
    }

  @Test
  fun addedLeadingDashIsRemoved() =
    runBlocking {
      engine.translate = { "- tr:$it" }
      val result = translate(segments("Yes.", "- No.", "— Maybe.", "\u2015 Who?", "\u2212 Minus."))
      assertEquals(listOf("tr:Yes.", "- tr:- No.", "- tr:— Maybe.", "- tr:\u2015 Who?", "- tr:\u2212 Minus."), result.texts())
    }

  @Test
  fun straySpacesAroundQuotesAreRemovedFromFreshAndCachedTranslations() =
    runBlocking {
      engine.translate = { "“ tr:$it ”" }
      val fresh = translate(segments("Yes ."))
      assertEquals(listOf("“tr:Yes.”"), fresh.texts())
      assertEquals(listOf("“tr:Yes.”"), rows().map { it.text })
      // A row stored by an earlier version still holds the spaces; it is cleaned when read.
      val old = rows().single()
      dao.replaceSegments(BOOK, 0, "en>tr", 0, listOf(old.copy(text = "açılacak. ”")))
      assertEquals(listOf("açılacak.”"), translate(segments("Yes .")).texts())
      assertEquals(1, engine.translateCalls.size)
    }

  @Test
  fun aChapterNumeralKeepsItsTextAlsoWhenACachedRowTranslatedIt() =
    runBlocking {
      engine.translate = { if (it == "I.") "Ben." else "tr:$it" }
      assertEquals(listOf("I."), translate(segments("I.")).texts())
      // A row stored by an earlier version holds the pronoun.
      val old = rows().single()
      dao.replaceSegments(BOOK, 0, "en>tr", 0, listOf(old.copy(text = "Ben.")))
      assertEquals(listOf("I."), translate(segments("I.")).texts())
    }

  @Test
  fun lostNumbersAreFlaggedNotDropped() =
    runBlocking {
      // The number is lost again on the second try, where it is the placeholder "[1]".
      engine.translate = { it.replace("1975", "").replace("(2a)", "").replace("[1]", "") }
      val result = translate(segments("In 1975 it ended.", "See note (2a).", "Book II° (1) is short.", "No numbers."))
      assertEquals(
        listOf(TranslationStatus.SUSPECT, TranslationStatus.SUSPECT, TranslationStatus.TRANSLATED, TranslationStatus.TRANSLATED),
        result.map { it.status },
      )
      assertEquals("In  it ended.", result[0].text)
      assertEquals(listOf("In [1] it ended.", "See note ([1]a)."), engine.translateCalls[1])
      // The flag is worked out again for a cached row.
      assertEquals(result, translate(segments("In 1975 it ended.", "See note (2a).", "Book II° (1) is short.", "No numbers.")))
      assertEquals(2, engine.translateCalls.size)
    }

  @Test
  fun changedNumbersAreTranslatedAgainBehindPlaceholders() =
    runBlocking {
      engine.pairs = setOf("de" to "tr")
      // The first try garbles the date; the second sees placeholders and keeps them. The engine
      // gets the date with a plain day ("4 Mai").
      engine.translate = { text ->
        when (text) {
          "Am 4 Mai 1771" -> "4'te 17 Mayıs 2017"
          "Am [1] Mai [2]" -> "[1] Mayıs [2]'te"
          else -> "tr:$text"
        }
      }
      val result = translate(segments("Am 4. Mai 1771", "Ohne Zahl."), source = "de")
      assertEquals(listOf("4 Mayıs 1771'de", "tr:Ohne Zahl."), result.texts())
      assertEquals(listOf(TranslationStatus.TRANSLATED, TranslationStatus.TRANSLATED), result.map { it.status })
      assertEquals(listOf(listOf("Am 4 Mai 1771", "Ohne Zahl."), listOf("Am [1] Mai [2]")), engine.translateCalls)
    }

  @Test
  fun capitalizedHeadingIsTranslatedWithWordCapitalsAndShownInCapitals() =
    runBlocking {
      engine.translate = { if (it == "Story Of The Door") "Kapının Hikayesi" else "tr:$it" }
      val result = translate(segments("STORY OF THE DOOR"))
      assertEquals(listOf("KAPININ HİKAYESİ"), result.texts())
      assertEquals(listOf(listOf("Story Of The Door")), engine.translateCalls)
    }

  @Test
  fun numberWrittenAsATurkishWordKeepsTheFirstTranslation() =
    runBlocking {
      engine.pairs = setOf("ar" to "tr")
      val source = "وصلنا إلى مدينة البصرة في سنة ١٢٣٤ وأقمنا بها ٣ أيام."
      engine.translate = { if (it == source) "1234 yılında Basra'ya vardık ve üç gün kaldık." else "Bir yıl içinde [1] geldik [2] günler." }
      val result = translate(segments(source), source = "ar")
      assertEquals(listOf("1234 yılında Basra'ya vardık ve üç gün kaldık."), result.texts())
      assertEquals(listOf(TranslationStatus.SUSPECT), result.map { it.status })
      assertEquals(1, engine.translateCalls.size)
    }

  @Test
  fun numberLostBehindAnOrdinaryWordIsTriedAgainBehindAPlaceholder() =
    runBlocking {
      val source = "Chapter 1: A Strange Man"
      engine.translate = { if (it == source) "Bölüm: Garip Bir Adam" else "Bölüm [1]: Garip Bir Adam" }
      val result = translate(segments(source))
      assertEquals(listOf("Bölüm 1: Garip Bir Adam"), result.texts())
      assertEquals(listOf(TranslationStatus.TRANSLATED), result.map { it.status })
      assertEquals(listOf(listOf(source), listOf("Chapter [1]: A Strange Man")), engine.translateCalls)
    }

  @Test
  fun retryThatLosesThePlaceholderKeepsTheFirstTranslation() =
    runBlocking {
      val source = "On 7 May he ate the bread."
      engine.translate = { if (it == source) "Mayıs ayında ekmeği yedi." else "Mayıs ayında ekmek yedi." }
      val result = translate(segments(source))
      assertEquals(listOf("Mayıs ayında ekmeği yedi."), result.texts())
      assertEquals(listOf(TranslationStatus.SUSPECT), result.map { it.status })
      assertEquals(2, engine.translateCalls.size)
    }

  @Test
  fun numbersRestoredAfterARetryAreWrittenInAsciiDigits() =
    runBlocking {
      engine.pairs = setOf("ar" to "tr")
      val source = "وصلنا في سنة ١٢٣٤."
      engine.translate = { if (it == source) "Bir yılda vardık." else "[1] yılında vardık." }
      val result = translate(segments(source), source = "ar")
      assertEquals(listOf("1234 yılında vardık."), result.texts())
      assertEquals(listOf(TranslationStatus.TRANSLATED), result.map { it.status })
    }

  @Test
  fun numbersWrittenWithOtherSeparatorsAreKept() =
    runBlocking {
      val written =
        mapOf(
          "It cost 1,000 coins." to "1.000 altın.",
          "It cost 10000 coins." to "10.000 altın.",
          "At 3:00 they left." to "03.00'te gittiler.",
          "In ١٩٧٥ it ended." to "1975'te bitti.",
          "In 1975 it ended." to "١٩٧٥ yılında bitti.",
        )
      engine.translate = { written.getValue(it) }
      val result = translate(segments(*written.keys.toTypedArray()))
      assertEquals(List(written.size) { TranslationStatus.TRANSLATED }, result.map { it.status })
    }

  @Test
  fun changedNumbersAreFlagged() =
    runBlocking {
      // The second try, behind placeholders, changes the number again.
      engine.translate = { it.replace("10000", "1000").replace("[1] coins", "1000 coins") }
      val result = translate(segments("It cost 10000 coins.", "At 3:00 they left."))
      assertEquals(listOf(TranslationStatus.SUSPECT, TranslationStatus.TRANSLATED), result.map { it.status })
    }

  @Test
  fun blankSegmentsAreNotSent() =
    runBlocking {
      val result = translate(segments("One.", "  "))
      assertEquals(listOf("tr:One.", "  "), result.texts())
      assertEquals(listOf("One."), engine.translateCalls.single())
    }

  @Test
  fun largePagesAreTranslatedInBoundedBatches() =
    runBlocking {
      val many = (0 until 90).map { segment(it, "Sentence $it.") }
      val result = translate(many)
      assertEquals(many.map { "tr:${it.text}" }, result.texts())
      assertTrue(engine.translateCalls.all { it.size <= TranslationRepository.MAX_BATCH_SEGMENTS })
      assertEquals(90, engine.translateCalls.sumOf { it.size })

      engine.translateCalls.clear()
      val long = (0 until 4).map { segment(it, "x".repeat(2_500)) }
      translate(long.map { it.copy(pageIndex = 1) })
      val oversized = engine.translateCalls.filter { it.size > 1 && it.sumOf(String::length) > TranslationRepository.MAX_BATCH_CHARS }
      assertTrue(oversized.isEmpty())
      assertEquals(4, engine.translateCalls.sumOf { it.size })
    }

  @Test
  fun visibleRequestBoostsQueuedPrefetchOfTheSamePage() =
    runBlocking {
      val busy = CompletableDeferred<Unit>()
      val started = CompletableDeferred<Unit>()
      launch(Dispatchers.Default) {
        queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) {
          started.complete(Unit)
          busy.await()
        }
      }
      started.await()
      val page = segments("One.", "Two.")
      val prefetch = async(Dispatchers.Default) { translate(page, priority = HeavyWorkQueue.PRIORITY_PREFETCH) }
      waitUntil { queue.waitingCount() == 1 }
      var translatedBeforeOther = false
      val other =
        launch(Dispatchers.Default) {
          queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { translatedBeforeOther = engine.translateCalls.size == 1 }
        }
      waitUntil { queue.waitingCount() == 2 }
      val visible = async(Dispatchers.Default) { translate(page) }
      waitUntil { queue.waitingCount() == 3 }

      busy.complete(Unit)
      assertEquals(prefetch.await(), visible.await())
      other.join()
      assertTrue(translatedBeforeOther)
      assertEquals(1, engine.translateCalls.size)
    }

  @Test
  fun batchFinishedAfterThePageChangedIsCached() =
    runBlocking {
      val gate = CompletableDeferred<Unit>()
      engine.translationGate = gate
      val input = segments("One.", "Two.")
      val caller = launch(Dispatchers.Default) { translate(input) }
      waitUntil { engine.translateCalls.size == 1 }
      caller.cancel()
      gate.complete(Unit)
      caller.join()
      assertEquals(listOf("tr:One.", "tr:Two."), rows().map { it.text })

      // Coming back to the page finds the batch without another engine call.
      assertEquals(listOf("tr:One.", "tr:Two."), translate(input).texts())
      assertEquals(1, engine.translateCalls.size)
    }

  @Test
  fun cancelledCallerStopsBeforeTheNextBatch() =
    runBlocking {
      val gate = CompletableDeferred<Unit>()
      engine.translationGate = gate
      val many = (0 until TranslationRepository.MAX_BATCH_SEGMENTS + 5).map { segment(it, "Sentence $it.") }
      val caller = launch(Dispatchers.Default) { translate(many) }
      waitUntil { engine.translateCalls.size == 1 }
      caller.cancel()
      gate.complete(Unit)
      caller.join()
      assertEquals(1, engine.translateCalls.size)
      assertEquals(TranslationRepository.MAX_BATCH_SEGMENTS, rows().size)
      assertEquals(0, queue.waitingCount())
    }

  @Test
  fun bookDeletedDuringTranslationDoesNotCrash() =
    runBlocking {
      val gate = CompletableDeferred<Unit>()
      engine.translationGate = gate
      val result = async(Dispatchers.Default) { translate(segments("One.", "Two.")) }
      waitUntil { engine.translateCalls.size == 1 }
      db.bookDao().deleteById(BOOK)
      gate.complete(Unit)
      assertEquals(listOf("tr:One.", "tr:Two."), result.await().texts())
      assertTrue(rows().isEmpty())
    }

  @Test
  fun sourceHashIsSixteenHexCharacters() {
    val hash = sourceHash("Yes.")
    assertEquals(16, hash.length)
    assertTrue(hash.all { it in "0123456789abcdef" })
    assertEquals(hash, sourceHash("Yes."))
    assertFalse(hash == sourceHash("Yes"))
  }

  private companion object {
    const val BOOK = "book-1"
  }

  @Test
  fun hebrewPointsAreNotSentToTheEngine() =
    runBlocking {
      engine.pairs = setOf("he" to "tr")
      val result = translate(segments("שֵׁם", "עמד"), source = "he")
      assertEquals(listOf(listOf("שם", "עמד")), engine.translateCalls)
      assertEquals(listOf("tr:שם", "tr:עמד"), result.texts())
      // Cached under the pointed text, so the next request does not call the engine.
      assertEquals(result, translate(segments("שֵׁם", "עמד"), source = "he"))
      assertEquals(1, engine.translateCalls.size)
    }

  @Test
  fun oldJapaneseSpellingReachesTheEngineInModernSpellingWhileTheSegmentsKeepTheirText() =
    runBlocking {
      engine.pairs = setOf("ja" to "tr")
      val page = segments("氣が早いな。", "行つて來た。", "今日は晴れ。")
      val result = translate(page, source = "ja")
      assertEquals(listOf(listOf("気が早いな。", "行って来た。", "今日は晴れ。")), engine.translateCalls)
      assertEquals(listOf("tr:気が早いな。", "tr:行って来た。", "tr:今日は晴れ。"), result.texts())
      assertEquals(listOf("氣が早いな。", "行つて來た。", "今日は晴れ。"), page.map { it.text })
      assertEquals(result, translate(segments("氣が早いな。", "行つて來た。", "今日は晴れ。"), source = "ja"))
      assertEquals(1, engine.translateCalls.size)
    }
}
