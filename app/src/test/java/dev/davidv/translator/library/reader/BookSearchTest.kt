package dev.davidv.translator.library.reader

import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.translate.LoadingStage
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

class BookSearchTest {
  private val pages =
    mapOf(
      0 to listOf("İSTANBUL'DA BİR SABAH"),
      3 to listOf("Kitapçının önünde dur-", "duk ve vitrine baktık."),
      9 to listOf("Çocuklar kitap okuyor."),
      12 to listOf("Akşam oldu; Istanbul ışıkları yandı."),
    )
  private val calls = mutableListOf<List<Int>>()

  private fun search(pageCount: Int = 20) =
    BookSearch(pageCount) { indices ->
      calls += indices
      indices.map { pages[it].orEmpty() }
    }

  @Test
  fun findsPagesInReadingOrderIgnoringCaseDottedIAndDiacritics() =
    runTest {
      val result = search().search("istanbul").last()

      assertEquals(listOf(0, 12), result.hits.map { it.page })
      assertTrue(result.done)
      assertEquals(20, result.searched)
      assertTrue(result.hits[1].snippet.contains("Istanbul ışıkları"))
    }

  @Test
  fun aWordHyphenatedAtALineEndIsFound() =
    runTest {
      assertEquals(listOf(3), search().search("durduk").last().hits.map { it.page })
    }

  @Test
  fun progressIsReportedPerBatchAndPagesAreReadInBatches() =
    runTest {
      val steps = search(pageCount = 20).search("kitap").toList()

      assertEquals(listOf(8, 16, 20), steps.map { it.searched })
      assertEquals(listOf(listOf(3, 9)), steps.takeLast(1).map { s -> s.hits.map { it.page } })
      assertEquals(listOf((0..7).toList(), (8..15).toList(), (16..19).toList()), calls)
    }

  @Test
  fun aBlankQueryReadsNoPage() =
    runTest {
      val result = search().search("   ").last()

      assertTrue(result.done)
      assertTrue(result.hits.isEmpty())
      assertTrue(calls.isEmpty())
    }

  @Test
  fun aSearchStopsAtTheHitLimit() =
    runTest {
      val many = BookSearch(BookSearch.MAX_HITS + 50) { indices -> indices.map { listOf("söz") } }

      val result = many.search("soz").last()

      assertEquals(BookSearch.MAX_HITS, result.hits.size)
      assertTrue(result.truncated)
      assertTrue(result.done)
    }

  @Test
  fun snippetCutsLongTextAroundTheMatch() {
    val text = "a".repeat(100) + " hedef " + "b".repeat(100)

    val snippet = BookSearch.snippet(text, "hedef")!!

    assertTrue(snippet.startsWith("…"))
    assertTrue(snippet.endsWith("…"))
    assertTrue(snippet.contains("hedef"))
    assertNull(BookSearch.snippet(text, "yok"))
  }

  @Test
  fun matchesUsesTheSameFolding() {
    assertTrue(BookSearch.matches("Çocuklar KİTAP okuyor.", "kitap"))
    assertFalse(BookSearch.matches("Çocuklar okuyor.", "kitap"))
    assertFalse(BookSearch.matches("Çocuklar okuyor.", " "))
  }

  @Test
  fun repeatedSpacesInTheQueryStillMatch() =
    runTest {
      assertEquals(listOf(3), search().search("  kitapçının   önünde ").last().hits.map { it.page })
    }

  @Test
  fun aPageThatCannotBeReadIsSkippedAndTheOtherHitsAreKept() =
    runTest {
      val broken =
        BookSearch(20) { indices ->
          if (5 in indices) throw PageExtractionException("page 5 timed out")
          indices.map { pages[it].orEmpty() }
        }

      val result = broken.search("kitap").last()

      assertTrue(result.done)
      assertEquals(1, result.skipped)
      assertEquals(listOf(3, 9), result.hits.map { it.page })
    }

  @Test
  fun pagesAreReadAndComparedOnTheSearchDispatcherNotTheCaller() =
    runTest {
      val executor = Executors.newSingleThreadExecutor { Thread(it, "search-worker") }
      val threads = mutableSetOf<String>()
      try {
        val off =
          BookSearch(10, executor.asCoroutineDispatcher()) { indices ->
            // Coroutine debug mode appends " @coroutine#n" to the thread name.
            threads += Thread.currentThread().name.substringBefore(" @")
            indices.map { pages[it].orEmpty() }
          }
        off.search("kitap").last()
      } finally {
        executor.shutdown()
      }

      assertEquals(setOf("search-worker"), threads)
    }

  @Test
  fun aHugePageIsCutToTheSearchLimit() {
    val text = BookSearch.pageText(List(5_000) { "x".repeat(100) })

    assertTrue(text.length <= BookSearch.MAX_PAGE_CHARS)
  }

  @Test(timeout = 5_000)
  fun aPageOfManyOneCharacterLinesIsJoinedInLinearTime() {
    val text = BookSearch.pageText(List(50_000) { "x" })

    assertEquals(99_999, text.length)
  }

  @Test
  fun aSoftHyphenOrUnicodeHyphenAtALineEndJoinsTheWord() {
    assertEquals("kitapçı", BookSearch.pageText(listOf("kitap\u00AD", "çı")))
    assertEquals("kitapçı", BookSearch.pageText(listOf("kitap\u2010", "çı")))
    assertEquals("kitap çı", BookSearch.pageText(listOf("kitap", "çı")))
  }

  @Test
  fun theFoundSentenceIsTheFirstOnTheResultPageThatHoldsTheWords() {
    fun seg(
      id: String,
      source: String,
    ) = PaneSegment(id, source, null, 0, emptyList())
    val pane =
      PaneState.Ready(
        4,
        listOf(seg("a", "Bir başlangıç."), seg("b", "Eski  KÜTÜPHANE açıldı."), seg("c", "Kütüphane yine.")),
        false,
        false,
      )

    assertEquals("b", BookSearch.foundSegmentId(pane, SearchMark("kutuphane", 4)))
    assertNull("another page is not marked", BookSearch.foundSegmentId(pane, SearchMark("kutuphane", 5)))
    assertNull(BookSearch.foundSegmentId(pane, null))
    assertNull(BookSearch.foundSegmentId(PaneState.Loading(4, LoadingStage.PAGE_TEXT), SearchMark("kutuphane", 4)))
    assertNull(BookSearch.foundSegmentId(pane, SearchMark("yok", 4)))
  }

  @Test
  fun aWordWithAFinalSigmaIsFoundWithItsSnippetWhicheverSigmaIsTyped() =
    runTest {
      val greek = BookSearch(2) { indices -> indices.map { if (it == 1) listOf("ΟΔΟΣ ΚΑΙ ΠΟΛΗ") else emptyList() } }

      for (query in listOf("οδος", "οδοσ", "ΟΔΟΣ")) {
        val hits = greek.search(query).last().hits
        assertEquals(query, listOf(1), hits.map { it.page })
        assertTrue(query, hits.single().snippet.contains("ΟΔΟΣ"))
      }
    }

  @Test(expected = SearchBookGoneException::class)
  fun aBookThatLeftTheLibraryEndsTheSearchInsteadOfSkippingItsPages() =
    runTest {
      BookSearch(20) { throw SearchBookGoneException("book is not in the library") }.search("kitap").last()
    }
}
