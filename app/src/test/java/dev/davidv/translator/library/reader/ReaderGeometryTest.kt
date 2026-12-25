package dev.davidv.translator.library.reader

import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfPageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class ReaderGeometryTest {
  private val a4 = PdfPageSize(595f, 842f)

  @Test
  fun clampZoomBounds() {
    assertEquals(1f, clampZoom(0.5f), 0.0001f)
    assertEquals(2f, clampZoom(2f), 0.0001f)
    assertEquals(3f, clampZoom(5f), 0.0001f)
  }

  @Test
  fun clampZoomWithCustomMaximum() {
    assertEquals(7f, clampZoom(10f, 7f), 0.0001f)
    assertEquals(5f, clampZoom(5f, 7f), 0.0001f)
    assertEquals(1f, clampZoom(2f, 0.5f), 0.0001f)
  }

  @Test
  fun fitWidthUsesViewportWidth() {
    assertEquals(1340, fitWidthPx(FitMode.Width, a4, 1340, 800))
  }

  @Test
  fun fitPageShowsWholePortraitPageInLandscapeViewport() {
    val width = fitWidthPx(FitMode.Page, a4, 1340, 800)
    assertEquals(565, width)
    assertTrue(pageHeightPx(a4, width.toFloat()).roundToInt() <= 800)
  }

  @Test
  fun fitPageNeverWiderThanViewport() {
    val landscape = PdfPageSize(842f, 595f)
    assertEquals(800, fitWidthPx(FitMode.Page, landscape, 800, 1340))
  }

  @Test
  fun fitPageHeightNeverExceedsViewport() {
    val sizes = listOf(a4, PdfPageSize(842f, 595f), PdfPageSize(612f, 792f), PdfPageSize(300f, 1000f))
    for (size in sizes) {
      for (viewportH in 200..1600) {
        val width = fitWidthPx(FitMode.Page, size, 2000, viewportH)
        val height = pageHeightPx(size, width.toFloat()).roundToInt()
        assertTrue("$size at viewport height $viewportH gives $width x $height", height <= viewportH)
      }
    }
  }

  @Test
  fun maxZoomKeepsWidestPageWithinThreeViewportWidths() {
    assertEquals(3f, maxZoomFor(1340, 1340), 0.0001f)
    assertEquals(3f * 1340f / 565f, maxZoomFor(565, 1340), 0.0001f)
    assertEquals(3f, maxZoomFor(0, 1340), 0.0001f)
    assertEquals(1f, maxZoomFor(5000, 1000), 0.0001f)
    // A 2800 px landscape viewport stops at the layout width cap instead of three viewport widths.
    assertEquals(MAX_LAYOUT_WIDTH_PX / 2800f, maxZoomFor(2800, 2800), 0.0001f)
  }

  @Test
  fun documentWidthNeverBelowViewport() {
    assertEquals(1340, documentWidthPx(565, 1f, 1340))
    assertEquals(1695, documentWidthPx(565, 3f, 1340))
    assertEquals(2680, documentWidthPx(1340, 2f, 1340))
  }

  @Test
  fun centeredLeftMatchesComposeRounding() {
    assertEquals(388, centeredLeftPx(1340, 565))
    assertEquals(0, centeredLeftPx(1340, 1340))
    assertEquals(0, centeredLeftPx(500, 600))
  }

  @Test
  fun pageHeightKeepsAspectRatio() {
    assertEquals(1684f, pageHeightPx(a4, 1190f), 0.5f)
  }

  @Test
  fun pdfRectMapsWithUniformScale() {
    val rect = pdfRectToPagePx(PdfRect(59.5f, 84.2f, 297.5f, 168.4f), a4, 1190f)
    assertEquals(119f, rect.left, 0.5f)
    assertEquals(168.4f, rect.top, 0.5f)
    assertEquals(595f, rect.right, 0.5f)
    assertEquals(336.8f, rect.bottom, 0.5f)
  }

  @Test
  fun visibleRegionPartiallyVisible() {
    val region: PageRegion? = visibleRegion(-500f, 2000f, 3000f, 1000f, 800f, 1000f)
    assertNotNull(region)
    assertEquals(1f / 3f, region!!.left, 0.001f)
    assertEquals(0.25f, region.top, 0.001f)
    assertEquals(2f / 3f, region.right, 0.001f)
    assertEquals(0.65f, region.bottom, 0.001f)
  }

  @Test
  fun visibleRegionNullWhenOffscreen() {
    assertNull(visibleRegion(900f, 2000f, 1000f, 1000f, 800f, 0f))
  }

  @Test
  fun offsetFractionRoundTrip() {
    val height = 1684f
    val px = scrollOffsetFor(0.37f, height)
    assertEquals(0.37f, pageOffsetFraction(px, height), 0.005f)
    assertEquals(0f, pageOffsetFraction(-50, height), 0f)
    assertEquals(1f, pageOffsetFraction(5000, height), 0f)
    assertEquals(0, scrollOffsetFor(-0.5f, height))
    assertEquals(1684, scrollOffsetFor(2f, height))
  }

  @Test
  fun zoomAnchorKeepsFocusFixed() {
    val (x, y) = zoomAnchoredScroll(1f, 2f, 500f, 400f, 0f, 1000f)
    assertEquals(500f, x, 0.001f)
    assertEquals(2400f, y, 0.001f)
  }

  @Test
  fun centredZoomMatchesUniformAnchorForFitWidth() {
    val x = centredZoomScrollX(0f, 500f, 1000, 1000, 2000, 2000, 1000)
    val (expected, _) = zoomAnchoredScroll(1f, 2f, 500f, 400f, 0f, 0f)
    assertEquals(expected, x, 0.5f)
  }

  @Test
  fun centredZoomCannotScrollWhileDocumentFitsViewport() {
    // Fit-page A4 in 1340x800 is 565 px wide at left 388; at 2x it is 1130 px, still inside the viewport.
    assertEquals(0f, centredZoomScrollX(0f, 500f, 1340, 565, 1340, 1130, 1340), 0.5f)
  }

  @Test
  fun centredZoomKeepsPageCentreUnderFocus() {
    val focusX = 388f + 565f / 2f
    val x = centredZoomScrollX(0f, focusX, 1340, 565, 1695, 1695, 1340)
    assertEquals(177f, x, 2f)
    val focusOnScreen = centeredLeftPx(1695, 1695) + (focusX - 388f) * 3f - x
    assertEquals(focusX, focusOnScreen, 2f)
  }

  @Test
  fun centredZoomKeepsOffCentreFocusFixed() {
    // 1x to 3x around x = 700, which is 312 px into the page; the focus stays at screen x 700.
    val x = centredZoomScrollX(0f, 700f, 1340, 565, 1695, 1695, 1340)
    assertEquals(236f, x, 2f)
    assertEquals(700f, 312f * 3f - x, 2f)
  }

  @Test
  fun centredZoomFromTwoToThree() {
    // At 2x the page is 1130 px wide at left 105; x = 600 is 495 px into it, 742.5 px at 3x.
    val x = centredZoomScrollX(0f, 600f, 1340, 1130, 1695, 1695, 1340)
    assertEquals(142.5f, x, 2f)
  }

  @Test
  fun cacheBudgetBounds() {
    val mib = 1024 * 1024
    assertEquals(16 * mib, pageCacheBudgetBytes(64))
    assertEquals(44_739_242, pageCacheBudgetBytes(256))
    assertEquals(64 * mib, pageCacheBudgetBytes(1024))
  }

  @Test
  fun focusScrollCentersRect() {
    // 4 px per point: the rect top sits a third down the viewport and its middle at the centre.
    val scroll = focusScroll(PdfRect(297.5f, 421f, 397.5f, 441f), a4, 2380f, 1190f, 800f)
    assertEquals(FocusScroll(1417, 795), scroll)
  }

  @Test
  fun focusScrollClampsAtPageStart() {
    val scroll = focusScroll(PdfRect(5f, 10f, 40f, 20f), a4, 2380f, 1190f, 800f)
    assertEquals(0, scroll.itemOffsetPx)
    assertTrue("horizontal ${scroll.horizontalPx}", scroll.horizontalPx >= 0)
  }

  @Test
  fun focusScrollClampsAtPageRightEdge() {
    val scroll = focusScroll(PdfRect(560f, 400f, 590f, 420f), a4, 2380f, 1190f, 800f)
    assertEquals(1190, scroll.horizontalPx)
  }

  @Test
  fun focusScrollNeverScrollsSidewaysAtFitWidth() {
    val scroll = focusScroll(PdfRect(400f, 400f, 590f, 420f), a4, 1190f, 1190f, 800f)
    assertEquals(0, scroll.horizontalPx)
  }

  @Test
  fun rectInViewportNeedsTheWholeRect() {
    // 2 px per point; the page top is 100 px above the viewport and its left edge at 0.
    val rect = PdfRect(10f, 100f, 100f, 120f)
    assertTrue(rectInViewport(rect, a4, 1190f, -100f, 0f, 1190f, 800f))
    assertFalse(rectInViewport(rect, a4, 1190f, -250f, 0f, 1190f, 800f))
    assertFalse(rectInViewport(rect, a4, 1190f, 600f, 0f, 1190f, 800f))
    assertFalse(rectInViewport(rect, a4, 1190f, -100f, -100f, 1190f, 800f))
  }

  @Test
  fun sideBySideFromWideOrLandscapeViewports() {
    assertTrue(splitsSideBySide(1005f, 628f))
    assertTrue(splitsSideBySide(840f, 1200f))
    assertFalse(splitsSideBySide(600f, 960f))
    assertFalse(splitsSideBySide(839f, 1000f))
    assertFalse(splitsSideBySide(700f, 700f))
  }

  @Test
  fun focusTargetPrefersThePanePage() {
    val before = PdfRect(50f, 780f, 300f, 800f)
    val after = PdfRect(50f, 60f, 200f, 80f)
    assertEquals(FocusTarget(4, after), focusTarget(mapOf(3 to listOf(before), 4 to listOf(after)), panePage = 4))
  }

  @Test
  fun focusTargetFallsBackToTheEarliestPage() {
    val first = PdfRect(50f, 780f, 300f, 800f)
    val second = PdfRect(50f, 60f, 200f, 80f)
    assertEquals(FocusTarget(3, first), focusTarget(mapOf(4 to listOf(second), 3 to listOf(first)), panePage = 7))
    assertEquals(FocusTarget(3, first), focusTarget(mapOf(3 to listOf(first), 4 to emptyList()), panePage = 4))
  }

  @Test
  fun focusTargetIsNullWithoutBoxes() {
    assertNull(focusTarget(emptyMap(), panePage = 0))
    assertNull(focusTarget(mapOf(2 to emptyList()), panePage = 2))
  }
}
