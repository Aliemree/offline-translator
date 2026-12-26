package dev.davidv.translator.library.reader

import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.text.PageSpan
import dev.davidv.translator.library.translate.PaneSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageTapTest {
  private val a4 = PdfPageSize(595f, 842f)

  private fun segment(
    id: String,
    vararg spans: PageSpan,
  ) = PaneSegment(id, "source", null, 0, spans.toList())

  @Test
  fun tapOnALineBoxPicksItsSentence() {
    val segments =
      listOf(
        segment("p2:s0", PageSpan(2, listOf(PdfRect(50f, 100f, 500f, 112f)))),
        segment("p2:s1", PageSpan(2, listOf(PdfRect(50f, 114f, 300f, 126f), PdfRect(50f, 128f, 500f, 140f)))),
      )

    assertEquals("p2:s0", sentenceAtPagePoint(segments, 2, 200f, 105f))
    assertEquals("p2:s1", sentenceAtPagePoint(segments, 2, 400f, 133f))
  }

  @Test
  fun tapBetweenLinesPicksTheNearestLineWithinItsHeight() {
    val segments =
      listOf(
        segment("p2:s0", PageSpan(2, listOf(PdfRect(50f, 100f, 500f, 112f)))),
        segment("p2:s1", PageSpan(2, listOf(PdfRect(50f, 120f, 500f, 132f)))),
      )

    assertEquals("p2:s1", sentenceAtPagePoint(segments, 2, 200f, 118f))
    assertNull(sentenceAtPagePoint(segments, 2, 200f, 300f))
  }

  @Test
  fun boxesOfAnotherPageAreIgnored() {
    val segments = listOf(segment("p1:s9", PageSpan(1, listOf(PdfRect(50f, 100f, 500f, 112f)))))

    assertNull(sentenceAtPagePoint(segments, 2, 200f, 105f))
  }

  @Test
  fun viewportTapMapsToPagePointsOnACenteredScrolledPage() {
    // Page 300 px wide centred in a 500 px document, scrolled 40 px sideways; the item starts 20 px down.
    val point =
      pagePointAt(
        tapX = 150f,
        tapY = 170f,
        itemTopPx = 20,
        pageLeftPx = 100,
        horizontalScrollPx = 40,
        pageWidthPx = 300,
        size = a4,
      )

    assertEquals(90f * 595f / 300f, point.first, 0.01f)
    assertEquals(150f * 595f / 300f, point.second, 0.01f)
  }

  @Test
  fun sidewaysSwipeTurnsThePageAndAScrollDoesNot() {
    assertEquals(1, swipePageStep(dx = -200f, dy = 30f, minDistancePx = 160f))
    assertEquals(-1, swipePageStep(dx = 200f, dy = -30f, minDistancePx = 160f))
    assertEquals(0, swipePageStep(dx = -100f, dy = 0f, minDistancePx = 160f))
    assertEquals(0, swipePageStep(dx = -200f, dy = 150f, minDistancePx = 160f))
  }
}
