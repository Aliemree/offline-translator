package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.LayoutBlock
import uniffi.bindings.LayoutLine
import uniffi.bindings.PageLayout

class NativeBookEngineMappingTest {
  @Test
  fun scalarPositionsExpandedForSurrogatePairs() {
    assertEquals(listOf(1f, 2f, 2f, 3f), expandScalarPositions("a😀b", listOf(1f, 2f, 3f)))
  }

  @Test
  fun scalarPositionsUnchangedForBmpText() {
    assertEquals(listOf(1f, 2f, 3f), expandScalarPositions("Işı", listOf(1f, 2f, 3f)))
  }

  @Test(expected = IllegalArgumentException::class)
  fun scalarPositionsRejectCountMismatch() {
    expandScalarPositions("ab", listOf(1f))
  }

  @Test
  fun layoutMappedToRawWithAlignedArrays() {
    val layout =
      PageLayout(
        pageIndex = 7u,
        widthPt = 420f,
        heightPt = 595f,
        imageCoverage = 0.25f,
        imagePxPerPt = 2.5f,
        blocks =
          listOf(
            LayoutBlock(
              lines =
                listOf(
                  LayoutLine(
                    text = "Ağ😀",
                    x0 = 10f,
                    y0 = 20f,
                    x1 = 40f,
                    y1 = 32f,
                    fontSize = 11f,
                    baseline = 30f,
                    charX0 = listOf(10f, 20f, 30f),
                    charX1 = listOf(20f, 30f, 40f),
                    charSize = listOf(11f, 11f, 6f),
                    charBaseline = listOf(30f, 30f, 26f),
                    unmappedGlyphs = emptyList(),
                  ),
                ),
            ),
            LayoutBlock(
              lines =
                listOf(
                  LayoutLine(
                    text = "Son",
                    x0 = 10f,
                    y0 = 40f,
                    x1 = 30f,
                    y1 = 52f,
                    fontSize = 10f,
                    baseline = 50f,
                    charX0 = listOf(10f, 17f, 24f),
                    charX1 = listOf(17f, 24f, 30f),
                    charSize = listOf(10f, 10f, 10f),
                    charBaseline = listOf(50f, 50f, 50f),
                    unmappedGlyphs = listOf(65u, 4097u),
                  ),
                ),
            ),
          ),
      )

    val raw = layout.toRaw()

    assertEquals(7, raw.pageIndex)
    assertEquals(420f, raw.widthPt)
    assertEquals(595f, raw.heightPt)
    assertEquals(0.25f, raw.imageCoverage)
    assertEquals(2.5f, raw.imagePxPerPt)
    assertEquals(2, raw.blocks.size)
    val first = raw.blocks[0].lines.single()
    assertEquals(
      RawLine(
        text = "Ağ😀",
        x0 = 10f,
        y0 = 20f,
        x1 = 40f,
        y1 = 32f,
        fontSize = 11f,
        baseline = 30f,
        charX0 = listOf(10f, 20f, 30f, 30f),
        charX1 = listOf(20f, 30f, 40f, 40f),
        charSize = listOf(11f, 11f, 6f, 6f),
        charBaseline = listOf(30f, 30f, 26f, 26f),
      ),
      first,
    )
    for (line in raw.blocks.flatMap { it.lines }) {
      assertEquals(line.text.length, line.charX0.size)
      assertEquals(line.text.length, line.charX1.size)
      assertEquals(line.text.length, line.charSize.size)
      assertEquals(line.text.length, line.charBaseline.size)
    }
    assertEquals("Son", raw.blocks[1].lines.single().text)
    assertEquals(listOf(10f, 17f, 24f), raw.blocks[1].lines.single().charX0)
    assertEquals(listOf(65, 4097), raw.blocks[1].lines.single().unmappedGlyphs)
  }
}
