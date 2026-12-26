package dev.davidv.translator.library.ottoman

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OttomanPreferencesTest {
  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().clear().commit()
  }

  private fun prefs() = OttomanPreferences(context.getSharedPreferences(NAME, Context.MODE_PRIVATE))

  @Test
  fun defaultsMatchDecision() {
    val prefs = prefs()
    assertEquals(OtaLayer.LATN, prefs.defaultLayer)
    assertEquals(OtaLayer.MODERN, prefs.narrationLayer)
    assertEquals(1.15f, prefs.fontScale, 0.0001f)
    assertFalse(prefs.stacked)
    // A page's notes start folded into one row, so the sentences keep the pane.
    assertTrue(prefs.notesFolded)
  }

  @Test
  fun valuesSurviveANewInstance() {
    prefs().apply {
      defaultLayer = OtaLayer.ORIG
      narrationLayer = OtaLayer.LATN
      fontScale = 1.4f
      stacked = true
      notesFolded = false
    }
    val again = prefs()
    assertEquals(OtaLayer.ORIG, again.defaultLayer)
    assertEquals(OtaLayer.LATN, again.narrationLayer)
    assertEquals(1.4f, again.fontScale, 0.0001f)
    assertTrue(again.stacked)
    assertFalse(again.notesFolded)
  }

  @Test
  fun fontScaleClamped() {
    val prefs = prefs()
    prefs.fontScale = 3f
    assertEquals(OttomanPreferences.MAX_FONT_SCALE, prefs.fontScale, 0.0001f)
    prefs.fontScale = 0.2f
    assertEquals(OttomanPreferences.MIN_FONT_SCALE, prefs.fontScale, 0.0001f)
    prefs.fontScale = Float.NaN
    assertEquals(OttomanPreferences.DEFAULT_FONT_SCALE, prefs.fontScale, 0.0001f)
    // A value stored out of range by an older build is clamped when read.
    context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putFloat("ota_font_scale", 9f).commit()
    assertEquals(OttomanPreferences.MAX_FONT_SCALE, prefs().fontScale, 0.0001f)
  }

  @Test
  fun originalIsNeverTheNarrationLayer() {
    val prefs = prefs()
    prefs.narrationLayer = OtaLayer.ORIG
    assertEquals(OtaLayer.MODERN, prefs.narrationLayer)
    context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("ota_narration_layer", "ORIG").commit()
    assertEquals(OtaLayer.MODERN, prefs().narrationLayer)
  }

  private companion object {
    const val NAME = "ota_prefs_test"
  }
}
