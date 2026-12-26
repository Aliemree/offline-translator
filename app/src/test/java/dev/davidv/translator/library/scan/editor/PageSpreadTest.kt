package dev.davidv.translator.library.scan.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

class PageSpreadTest {
  private fun quad(
    w: Float,
    h: Float,
  ) = DocumentQuad(DocumentPoint(0f, 0f), DocumentPoint(w, 0f), DocumentPoint(w, h), DocumentPoint(0f, h))

  @Test
  fun anUprightBookPageIsNotASpread() {
    assertFalse(PageSpread.looksLikeSpread(quad(700f, 1000f), 0))
    assertFalse(PageSpread.looksLikeSpread(quad(1000f, 1000f), 0))
  }

  @Test
  fun twoFacingPagesAreASpread() {
    assertTrue(PageSpread.looksLikeSpread(quad(1400f, 1000f), 0))
    assertTrue(PageSpread.looksLikeSpread(quad(1400f, 1000f), 2))
  }

  @Test
  fun aTurnDecidesTheShownShape() {
    // A spread photographed sideways is upright only once it is turned a quarter.
    assertTrue(PageSpread.looksLikeSpread(quad(1000f, 1400f), 1))
    assertFalse(PageSpread.looksLikeSpread(quad(1400f, 1000f), 3))
  }

  @Test
  fun splitGivesTheLeftAndRightHalves() {
    val (left, right) = PageSpread.split(quad(1400f, 1000f), 0)
    assertEquals(quad(700f, 1000f), left)
    assertEquals(
      DocumentQuad(DocumentPoint(700f, 0f), DocumentPoint(1400f, 0f), DocumentPoint(1400f, 1000f), DocumentPoint(700f, 1000f)),
      right,
    )
  }

  @Test
  fun splitOfATurnedPhotoFollowsTheShownSides() {
    // Turned a quarter clockwise, the stored top becomes the shown right: the shown left page is
    // the stored bottom half, the shown right page the stored top half.
    val (left, right) = PageSpread.split(quad(1000f, 1400f), 1)
    assertEquals(
      DocumentQuad(DocumentPoint(0f, 700f), DocumentPoint(1000f, 700f), DocumentPoint(1000f, 1400f), DocumentPoint(0f, 1400f)),
      left,
    )
    assertEquals(quad(1000f, 700f), right)
    assertFalse(PageSpread.looksLikeSpread(left, 1))
    assertFalse(PageSpread.looksLikeSpread(right, 1))
  }

  @Test
  fun wholeCoversTheOriginal() {
    assertEquals(quad(60f, 80f), PageSpread.whole(60, 80))
  }
}
