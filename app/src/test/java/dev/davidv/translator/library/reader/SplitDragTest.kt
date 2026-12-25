package dev.davidv.translator.library.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class SplitDragTest {
  @Test
  fun movementsWithinOneFrameAllCount() {
    val drag = SplitDrag()
    drag.start(0.5f)

    // Two movements before the screen draws the new share: both move the line.
    drag.move(-100f, 1000f)
    val share = drag.move(-100f, 1000f)

    assertEquals(0.3f, share, 1e-4f)
  }

  @Test
  fun theShareIsMeasuredOverThePanelsWithoutTheStrip() {
    val drag = SplitDrag()
    drag.start(0.5f)

    assertEquals(0.6f, drag.move(98.4f, 984f), 1e-4f)
  }

  @Test
  fun theShareStaysWithinTheLimitsAndTurnsBackAtOnce() {
    val drag = SplitDrag()
    drag.start(0.5f)

    assertEquals(PaneDisplay.MAX_SHARE, drag.move(5_000f, 1000f), 0f)
    assertEquals(PaneDisplay.MAX_SHARE - 0.05f, drag.move(-50f, 1000f), 1e-4f)
  }

  @Test
  fun aNewDragStartsFromTheShareOnScreen() {
    val drag = SplitDrag()
    drag.start(0.5f)
    drag.move(200f, 1000f)

    drag.start(0.4f)

    assertEquals(0.45f, drag.move(50f, 1000f), 1e-4f)
  }
}
