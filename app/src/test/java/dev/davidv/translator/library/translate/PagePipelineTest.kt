package dev.davidv.translator.library.translate

import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageStage
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TextLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PagePipelineTest {
  private val pages = HashMap<Int, PageText>()
  private val reads = mutableListOf<Int>()
  private val stages = mutableListOf<Pair<Int, PageStage>>()
  private val failing = HashSet<Int>()
  private val cache = HashMap<String, TranslatedSegment>()
  private val translated = mutableListOf<List<String>>()

  private val pipeline =
    PagePipeline(
      pageCount = PAGES,
      pageText = { page, _, _, onStage ->
        reads += page
        if (page in failing) throw PageExtractionException("unreadable")
        onStage(PageStage.OCR)
        pages[page] ?: PageText(page, PageOrigin.EMPTY, emptyList(), emptyList())
      },
      cachedTranslations = { segments, _ -> segments.map { cache[it.text] } },
      translations = { segments, _, _ ->
        translated += segments.map { it.text }
        segments.map { TranslatedSegment("tr:${it.text}", TranslationStatus.TRANSLATED) }
      },
      computeDispatcher = Dispatchers.Unconfined,
    )

  private fun page(
    index: Int,
    text: String,
  ): PageText {
    val x0 = text.indices.map { 72f + it * 6f }
    val line = TextLine(text, PdfRect(72f, 72f, 72f + text.length * 6f, 84f), 10f, 82f, 0, x0, x0.map { it + 6f })
    return PageText(index, PageOrigin.TEXT, listOf(line), emptyList())
  }

  @Test
  fun windowIsReadPageFirstAndOnlyThePageReportsStages() =
    runBlocking {
      for (i in 0 until PAGES) pages[i] = page(i, "Page $i.")
      val result = pipeline.pageSegments(5, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { stages += 5 to it }

      assertEquals(listOf(5, 6, 4, 3), reads)
      assertEquals(listOf(5 to PageStage.OCR), stages)
      assertEquals(listOf(3, 4, 5, 6), result.window.map { it.pageIndex })
      assertEquals(listOf("p5:s0"), result.segments.map { it.id })
      assertEquals(PageOrigin.TEXT, result.origin)
    }

  @Test
  fun unreadableNeighbourCountsAsEmptyAndCrossPageSentenceKeepsItsId() =
    runBlocking {
      pages[0] = page(0, "Start here. The story goes on")
      pages[1] = page(1, "and ends here.")
      failing += 2

      val onZero = pipeline.pageSegments(0, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
      val onOne = pipeline.pageSegments(1, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)

      assertEquals(listOf("p0:s0", "p0:s1"), onZero.segments.map { it.id })
      assertEquals(PageOrigin.EMPTY, onOne.window.single { it.pageIndex == 2 }.origin)
      assertEquals(onZero.segments.last().copy(paragraphIndex = 0), onOne.segments.single().copy(paragraphIndex = 0))
    }

  @Test
  fun emptyPageHasNoSegments() =
    runBlocking {
      pages[1] = page(1, "Next page.")
      val result = pipeline.pageSegments(0, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)

      assertEquals(PageOrigin.EMPTY, result.origin)
      assertTrue(result.segments.isEmpty())
    }

  @Test
  fun cachedTranslationsComeFirstAndOnlyTheRestIsTranslated() =
    runBlocking {
      val segments = listOf(segment(0, "Old one."), segment(1, "New one."))
      cache["Old one."] = TranslatedSegment("tr:old", TranslationStatus.TRANSLATED)
      val partial = mutableListOf<List<TranslatedSegment?>>()

      val result = pipeline.translatedPageSegments(segments, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { partial += it }

      assertEquals(listOf(listOf(cache["Old one."], null)), partial)
      assertEquals(listOf(listOf("Old one.", "New one.")), translated)
      assertEquals(listOf("tr:Old one.", "tr:New one."), result.map { it.text })
    }

  @Test
  fun fullyCachedPageNeverReachesTheTranslator() =
    runBlocking {
      val segments = listOf(segment(0, "Old one."))
      cache["Old one."] = TranslatedSegment("tr:old", TranslationStatus.TRANSLATED)
      var partialCalls = 0

      val result = pipeline.translatedPageSegments(segments, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { partialCalls++ }

      assertEquals(listOf("tr:old"), result.map { it.text })
      assertEquals(0, partialCalls)
      assertTrue(translated.isEmpty())
    }

  private fun segment(
    index: Int,
    text: String,
  ) = Segment("p0:s$index", 0, index, text, 0, emptyList())

  private companion object {
    const val PAGES = 10
  }
}
