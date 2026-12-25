package dev.davidv.translator.library.reader

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PaneDisplayTest {
  @Test
  fun textSizeStepsUpAndDownWithinTheOfferedSizes() {
    assertEquals(1.15f, PaneDisplay.larger(1f))
    assertEquals(0.85f, PaneDisplay.smaller(1f))
    assertEquals(2f, PaneDisplay.larger(2f))
    assertEquals(0.85f, PaneDisplay.smaller(0.85f))
    assertEquals(1.3f, PaneDisplay.nearestScale(1.27f))
  }

  @Test
  fun splitShareStaysUsableForBothPanels() {
    assertEquals(0.25f, PaneDisplay.clampShare(0.05f, 0.5f))
    assertEquals(0.75f, PaneDisplay.clampShare(0.99f, 0.5f))
    assertEquals(0.5f, PaneDisplay.clampShare(Float.NaN, 0.5f))
  }

  @Test
  fun preferencesKeepTheChoicesAndReadDefaultsFirst() {
    val prefs = ReaderPreferences(ApplicationProvider.getApplicationContext())
    assertEquals(1f, prefs.paneTextScale)
    assertEquals(0.5f, prefs.rowShare)
    assertEquals(0.55f, prefs.columnShare)

    prefs.paneTextScale = 1.5f
    prefs.rowShare = 0.9f
    prefs.columnShare = 0.4f

    val again = ReaderPreferences(ApplicationProvider.getApplicationContext())
    assertEquals(1.5f, again.paneTextScale)
    assertEquals(0.75f, again.rowShare)
    assertEquals(0.4f, again.columnShare)
  }
}
