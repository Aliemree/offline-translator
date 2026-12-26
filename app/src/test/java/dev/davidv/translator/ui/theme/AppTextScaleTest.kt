package dev.davidv.translator.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

/** The app-wide text size setting: its steps, how a saved value maps onto them and the cap it keeps. */
class AppTextScaleTest {
  @Test
  fun stepsRunFromNormalToDouble() {
    assertEquals(listOf(1.0f, 1.15f, 1.3f, 1.5f, 1.75f, 2.0f), AppTextScale.STEPS)
  }

  @Test
  fun savedValueSnapsToTheNearestStepAndOlderLargerValuesBecomeTheLargest() {
    assertEquals(1.0f, AppTextScale.snap(0.5f))
    assertEquals(1.3f, AppTextScale.snap(1.32f))
    assertEquals(2.0f, AppTextScale.snap(3.0f))
    assertEquals(1.5f, AppTextScale.snap(1.5f))
  }

  @Test
  fun largerAndSmallerMoveOneStepAndStopAtTheEnds() {
    assertEquals(1.15f, AppTextScale.larger(1.0f))
    assertEquals(2.0f, AppTextScale.larger(2.0f))
    assertEquals(1.3f, AppTextScale.smaller(1.5f))
    assertEquals(1.0f, AppTextScale.smaller(1.0f))
  }

  @Test
  fun percentLabelIsRounded() {
    assertEquals(100, AppTextScale.percent(1.0f))
    assertEquals(115, AppTextScale.percent(1.15f))
    assertEquals(175, AppTextScale.percent(1.75f))
  }

  @Test
  fun appScaleMultipliesTheSystemScaleUpToDoubleButNeverShrinksIt() {
    assertEquals(1.0f, AppTextScale.effectiveFontScale(systemFontScale = 1.0f, appScale = 1.0f), 0.001f)
    assertEquals(1.5f, AppTextScale.effectiveFontScale(systemFontScale = 1.0f, appScale = 1.5f), 0.001f)
    assertEquals(1.69f, AppTextScale.effectiveFontScale(systemFontScale = 1.3f, appScale = 1.3f), 0.001f)
    // The product is capped at 2.0 so layouts built for the largest system size still fit.
    assertEquals(2.0f, AppTextScale.effectiveFontScale(systemFontScale = 1.3f, appScale = 2.0f), 0.001f)
    // A system size above the cap is kept as it is.
    assertEquals(2.0f, AppTextScale.effectiveFontScale(systemFontScale = 2.0f, appScale = 1.5f), 0.001f)
  }
}
