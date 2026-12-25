package dev.davidv.translator.library.reader

import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
