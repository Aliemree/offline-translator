package dev.davidv.translator.library.home

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeTwoPaneTest {
  @Test
  fun openKeyboardKeepsTheTabletLandscapeLayout() {
    // Tab A9 landscape: 528 dp tall without the keyboard, 280 dp left above a 248 dp keyboard.
    assertEquals(false, homeTwoPane(926f, 280f))
    assertEquals(true, homeTwoPane(926f, 280f, keyboardDp = 248f))
  }

  @Test
  fun keyboardNeverTurnsAPhoneIntoTwoPanes() {
    assertEquals(false, homeTwoPane(360f, 300f, keyboardDp = 268f))
  }
}
