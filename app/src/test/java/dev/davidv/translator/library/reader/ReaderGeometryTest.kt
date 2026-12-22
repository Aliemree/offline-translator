package dev.davidv.translator.library.reader

import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfPageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderGeometryTest {
  private val a4 = PdfPageSize(595f, 842f)

  @Test
  fun clampZoomBounds() {
    assertEquals(1f, clampZoom(0.5f), 0.0001f)
    assertEquals(2f, clampZoom(2f), 0.0001f)
    assertEquals(3f, clampZoom(5f), 0.0001f)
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
  fun cacheBudgetBounds() {
    val mib = 1024 * 1024
    assertEquals(16 * mib, pageCacheBudgetBytes(64))
    assertEquals(44_739_242, pageCacheBudgetBytes(256))
    assertEquals(64 * mib, pageCacheBudgetBytes(1024))
  }
}
