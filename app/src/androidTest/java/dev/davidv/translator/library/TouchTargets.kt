package dev.davidv.translator.library

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue

/**
 * Asserts that the node is at least [min] high and wide, measured at the density it was laid out
 * with.
 *
 * Compose rounds every size to whole pixels, so a [min] size comes out up to half a pixel smaller.
 * The allowance is half a pixel at the node's own density and never less than the 0.5 dp of
 * Compose's own size assertions. At a density of 1 or more that is the same 0.5 dp; a test that
 * scales a large window down onto a small display (below 1 px per dp) gets the larger allowance its
 * coarser pixels need, so the check still holds the layout to [min] and not to the display's pixel
 * grid.
 */
fun SemanticsNodeInteraction.assertTouchTargetAtLeast(min: Dp = 48.dp): SemanticsNodeInteraction {
  val node = fetchSemanticsNode()
  val density = node.layoutInfo.density.density
  val tolerance = maxOf(0.5f, 0.5f / density)
  val height = node.size.height / density
  val width = node.size.width / density
  assertTrue("height $height dp, expected at least $min (tolerance $tolerance dp)", height >= min.value - tolerance)
  assertTrue("width $width dp, expected at least $min (tolerance $tolerance dp)", width >= min.value - tolerance)
  return this
}
