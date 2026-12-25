package dev.davidv.translator.library.text

import dev.davidv.translator.library.pdf.PdfPageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageGeometryTest {
  private val a4 = PdfPageSize(595f, 842f)

  @Test
  fun identityWithinTolerance() {
    assertEquals(PageTransform(1f, 1f), PageGeometry.reconcile(595f, 842f, PdfPageSize(595.5f, 842f)))
  }

  @Test
  fun scaledWhenSizesDiffer() {
    val transform = PageGeometry.reconcile(500f, 700f, a4)
    assertNotNull(transform)
    assertEquals(1.19f, transform!!.scaleX, 0.001f)
    assertEquals(1.2029f, transform.scaleY, 0.001f)
  }

  @Test
  fun swappedOrientationUntrusted() {
    assertNull(PageGeometry.reconcile(842f, 595f, a4))
  }

  @Test
  fun squarePageIsNeverSwapped() {
    assertEquals(PageTransform(2f, 2f), PageGeometry.reconcile(300f, 300f, PdfPageSize(600f, 600f)))
  }

  @Test
  fun invalidSizeUntrusted() {
    assertNull(PageGeometry.reconcile(0f, 842f, a4))
    assertNull(PageGeometry.reconcile(Float.NaN, 842f, a4))
  }

  @Test
  fun ocrRenderSizeUsesNativeResolutionCapped() {
    assertEquals(PixelSize(1837, 2600), PageGeometry.ocrRenderSize(a4, 300f / 72f))
  }

  @Test
  fun ocrRenderSizeHasMinimumDpi() {
    assertEquals(PixelSize(1653, 2339), PageGeometry.ocrRenderSize(a4, 100f / 72f))
  }

  @Test
  fun ocrRenderSizeKeepsNativeResolutionBelowCap() {
    // 240 dpi on an A5 page: 420 x 595 pt -> 1400 x 1983 px, under the cap.
    assertEquals(PixelSize(1400, 1983), PageGeometry.ocrRenderSize(PdfPageSize(420f, 595f), 240f / 72f))
  }

  @Test
  fun ocrRenderSizeCapsLandscapeWidth() {
    val size = PageGeometry.ocrRenderSize(PdfPageSize(1684f, 1190f), 300f / 72f)
    assertEquals(2600, size.width)
    assertTrue(size.height < 2600)
  }

  @Test
  fun ocrRenderSizeIgnoresUnknownResolution() {
    assertEquals(PixelSize(1653, 2339), PageGeometry.ocrRenderSize(a4, Float.NaN))
    assertEquals(PixelSize(1653, 2339), PageGeometry.ocrRenderSize(a4, 0f))
  }

  @Test
  fun ottomanOcrRenderSizeIsTheMeasuredResolution() {
    // A4 (595 x 842 pt) at 150 dpi, whatever the scan's own resolution.
    assertEquals(PixelSize(1240, 1754), PageGeometry.ottomanOcrRenderSize(a4))
  }

  @Test
  fun ottomanOcrRenderSizeCapsTheLongEdge() {
    // A two-page spread of 1300 x 900 pt is 2708 px wide at 150 dpi.
    assertEquals(PixelSize(2600, 1800), PageGeometry.ottomanOcrRenderSize(PdfPageSize(1300f, 900f)))
  }
}
