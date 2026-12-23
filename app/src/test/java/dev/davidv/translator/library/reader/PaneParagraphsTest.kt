package dev.davidv.translator.library.reader

import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.TranslationStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class PaneParagraphsTest {
  private fun segment(
    index: Int,
    paragraph: Int,
    translation: String? = null,
    status: TranslationStatus? = null,
    source: String = "Cümle $index.",
  ) = PaneSegment("p0:s$index", source, translation, paragraph, emptyList(), status)

  @Test
  fun untranslatedParagraphsFlowAsOneItemEach() {
    val items = paneItems(listOf(segment(0, 0), segment(1, 0), segment(2, 0), segment(3, 1)), translating = false, pairs = true)

    assertEquals(listOf(listOf("p0:s0", "p0:s1", "p0:s2"), listOf("p0:s3")), items.map { item -> item.segments.map { it.id } })
    assertEquals(listOf(true, true), items.map { it.flowing })
    assertEquals(listOf(true, true), items.map { it.startsParagraph })
  }

  @Test
  fun translatedParagraphKeepsOneRowPerSentence() {
    val items =
      paneItems(
        listOf(segment(0, 0, "Bir."), segment(1, 0, "İki."), segment(2, 1, "Üç.")),
        translating = false,
        pairs = true,
      )

    assertEquals(listOf("p0:s0", "p0:s1", "p0:s2"), items.map { it.key })
    assertEquals(listOf(false, false, false), items.map { it.flowing })
    assertEquals(listOf(true, false, true), items.map { it.startsParagraph })
  }

  @Test
  fun paragraphWithOneTranslationIsDrawnAsRows() {
    val items =
      paneItems(
        listOf(segment(0, 0, "Bir.", TranslationStatus.SUSPECT), segment(1, 0, status = TranslationStatus.FAILED)),
        translating = false,
        pairs = true,
      )

    assertEquals(listOf(false, false), items.map { it.flowing })
  }

  @Test
  fun pendingSentencesStayRowsSoTheirTranslationsFillInPlace() {
    val items = paneItems(listOf(segment(0, 0), segment(1, 0)), translating = true, pairs = true)

    assertEquals(listOf(false, false), items.map { it.flowing })
  }

  @Test
  fun failedParagraphFlows() {
    val items = paneItems(listOf(segment(0, 0, status = TranslationStatus.FAILED)), translating = false, pairs = true)

    assertEquals(listOf(true), items.map { it.flowing })
  }

  @Test
  fun flowTextJoinsSentencesWithASpaceAndKeepsTheirRanges() {
    val segments = listOf(segment(0, 0, source = "Böyle dedi."), segment(1, 0, source = "Sonra gitti."))
    val flow = flowText(segments)

    assertEquals("Böyle dedi. Sonra gitti.", flow.text)
    assertEquals(listOf("Böyle dedi.", "Sonra gitti."), flow.ranges.map { flow.text.substring(it) })
    assertEquals(1, flow.segmentAt(flow.text.indexOf("Sonra")))
    assertEquals(0, flow.segmentAt(0))
    // The joining space belongs to the sentence before it.
    assertEquals(0, flow.segmentAt(flow.text.indexOf(' ', startIndex = 6)))
    assertEquals(1, flow.segmentAt(flow.text.length))
  }

  @Test
  fun indexOfSegmentFindsTheItemThatHoldsIt() {
    val items = paneItems(listOf(segment(0, 0), segment(1, 0), segment(2, 1, "Üç.")), translating = false, pairs = true)

    assertEquals(0, items.indexOfSegment("p0:s1"))
    assertEquals(1, items.indexOfSegment("p0:s2"))
    assertEquals(-1, items.indexOfSegment("p9:s0"))
  }

  @Test
  fun withoutPairsEveryParagraphFlowsEvenWhileTranslating() {
    val segments =
      listOf(
        segment(0, 0, "Bir."),
        segment(1, 0),
        segment(2, 0, status = TranslationStatus.FAILED),
        segment(3, 1, "Dört."),
      )
    val items = paneItems(segments, translating = true, pairs = false)

    assertEquals(listOf(listOf("p0:s0", "p0:s1", "p0:s2"), listOf("p0:s3")), items.map { item -> item.segments.map { it.id } })
    assertEquals(listOf(true, true), items.map { it.flowing })
  }

  @Test
  fun flowTextShowsTheTranslationAndFallsBackToTheSource() {
    val flow = flowText(listOf(segment(0, 0, "Merhaba.", source = "Hello."), segment(1, 0, source = "World.")))

    assertEquals("Merhaba. World.", flow.text)
  }
}
