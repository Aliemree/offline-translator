package dev.davidv.translator.library.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The page highlight, drawn on a real bitmap: a line of "text" whose i-dot touches the top edge of
 * its tight line box. The highlight must tint the paper only, leave every glyph pixel as it was,
 * draw no outline, and reach above the line box to the ascent.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextHighlightDrawTest {
  private val width = 200
  private val height = 120

  /** A tight line box 20 px tall; the i-dot sits on its top edge, as in a pdfium glyph union. */
  private val line = Rect(20f, 40f, 180f, 60f)
  private val stem = Rect(50f, 46f, 54f, 60f)
  private val dot = Rect(50f, 40f, 54f, 43f)

  private fun render(
    paper: Color,
    ink: Color,
    night: Boolean,
    lines: List<Rect> = listOf(line),
  ): android.graphics.Bitmap {
    val image = ImageBitmap(width, height)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(width.toFloat(), height.toFloat())) {
      drawRect(paper)
      fill(stem, ink)
      fill(dot, ink)
      drawTextHighlight(lines, NARRATION_HIGHLIGHT, night)
    }
    return image.asAndroidBitmap()
  }

  private fun DrawScope.fill(
    r: Rect,
    color: Color,
  ) = drawRect(color, Offset(r.left, r.top), Size(r.width, r.height))

  private fun android.graphics.Bitmap.at(
    x: Int,
    y: Int,
  ) = getPixel(x, y)

  @Test
  fun dayHighlightKeepsGlyphsAndDotsBlackWithoutOutline() {
    val bmp = render(Color.White, Color.Black, night = false)
    val tint = NARRATION_HIGHLIGHT.day.toArgb()

    assertEquals("i-dot on the box's top edge stays black", Color.Black.toArgb(), bmp.at(52, 40))
    assertEquals("i-dot stays black", Color.Black.toArgb(), bmp.at(52, 41))
    assertEquals("stem stays black", Color.Black.toArgb(), bmp.at(52, 55))

    // One uniform tint from the band's top row through the box edge to the interior: no stroke.
    val bandTop = (line.top - line.height * HIGHLIGHT_ASCENT_FRACTION).toInt()
    for (y in listOf(bandTop + 1, 39, 40, 41, 50, 59, 60, 62)) {
      assertEquals("paper at y=$y is the plain tint", tint, bmp.at(100, y))
    }
    assertEquals("paper at the box's left edge is the plain tint", tint, bmp.at(20, 50))
    assertEquals("paper far above the line stays white", Color.White.toArgb(), bmp.at(100, 10))
    assertEquals("paper left of the line stays white", Color.White.toArgb(), bmp.at(5, 50))
  }

  @Test
  fun bandCoversTheLineAscentAndDescent() {
    val band = highlightBand(line)
    assertTrue("band $band must start above the line box", band.top <= line.top - 0.3f * line.height)
    assertTrue("band $band must end below the line box", band.bottom >= line.bottom + 0.15f * line.height)
    assertEquals(line.left, band.left, 0f)
    assertEquals(line.right, band.right, 0f)
  }

  @Test
  fun nightHighlightKeepsLightGlyphsLight() {
    val bmp = render(Color.Black, Color.White, night = true)
    assertEquals("dot stays white", Color.White.toArgb(), bmp.at(52, 41))
    assertEquals("stem stays white", Color.White.toArgb(), bmp.at(52, 55))
    assertEquals("dark paper takes the night tint", NARRATION_HIGHLIGHT.night.toArgb(), bmp.at(100, 38))
    assertEquals("dark paper outside stays black", Color.Black.toArgb(), bmp.at(100, 10))
  }

  @Test
  fun overlappingBandsOfNeighbouringLinesAreTintedOnce() {
    val next = Rect(20f, 64f, 180f, 84f)
    val bmp = render(Color.White, Color.Black, night = false, lines = listOf(line, next))
    // Row 62 lies in the first band's descent and the second band's ascent.
    assertEquals(NARRATION_HIGHLIGHT.day.toArgb(), bmp.at(100, 62))
  }

  @Test
  fun narrationTintMeetsContrastWithPaperAndText() {
    fun contrast(
      a: Color,
      b: Color,
    ): Float {
      val hi = maxOf(a.luminance(), b.luminance())
      val lo = minOf(a.luminance(), b.luminance())
      return (hi + 0.05f) / (lo + 0.05f)
    }
    assertTrue(contrast(NARRATION_HIGHLIGHT.day, Color.White) >= 3f)
    assertTrue(contrast(NARRATION_HIGHLIGHT.day, Color.Black) >= 4.5f)
    assertTrue(contrast(NARRATION_HIGHLIGHT.night, Color.Black) >= 3f)
    assertTrue(contrast(NARRATION_HIGHLIGHT.night, Color.White) >= 4.5f)
  }
}
