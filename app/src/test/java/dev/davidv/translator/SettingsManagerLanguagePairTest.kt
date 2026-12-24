package dev.davidv.translator

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsManagerLanguagePairTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  @Before
  fun clearPrefs() {
    context.getSharedPreferences("app_settings", Context.MODE_PRIVATE).edit().clear().commit()
  }

  @Test
  fun `a fresh install has no remembered pair and targets turkish`() {
    val settings = SettingsManager(context).settings.value
    assertNull(settings.lastMainPair)
    assertEquals("tr", settings.defaultTargetLanguageCode)
  }

  @Test
  fun `the last picked pair survives a restart`() {
    SettingsManager(context).update { it.copy(lastMainPair = LanguagePairMemory("en", "tr")) }

    assertEquals(LanguagePairMemory("en", "tr"), SettingsManager(context).settings.value.lastMainPair)
  }

  @Test
  fun `whether the remembered targets were chosen survives a restart`() {
    SettingsManager(context).update {
      it.copy(
        lastMainPair = LanguagePairMemory("es", "en", targetChosen = false),
        overlayLanguages = OverlayLanguageMemory(StoredSource.Auto, "en", targetChosen = false),
      )
    }

    val settings = SettingsManager(context).settings.value
    assertEquals(LanguagePairMemory("es", "en", targetChosen = false), settings.lastMainPair)
    assertEquals(OverlayLanguageMemory(StoredSource.Auto, "en", targetChosen = false), settings.overlayLanguages)
  }

  @Test
  fun `a remembered pair stored without the chosen flag counts as chosen`() {
    context
      .getSharedPreferences("app_settings", Context.MODE_PRIVATE)
      .edit()
      .putString("main_source_language", "en")
      .putString("main_target_language", "es")
      .commit()

    assertEquals(LanguagePairMemory("en", "es", targetChosen = true), SettingsManager(context).settings.value.lastMainPair)
  }

  @Test
  fun `an english target stored without the chosen flag is automatic while no default target was chosen`() {
    context
      .getSharedPreferences("app_settings", Context.MODE_PRIVATE)
      .edit()
      .putString("default_target_language", "en")
      .putBoolean("default_target_chosen", false)
      .putString("main_source_language", "es")
      .putString("main_target_language", "en")
      .putString("overlay_source_language", "auto")
      .putString("overlay_target_language", "en")
      .commit()

    val settings = SettingsManager(context).settings.value
    assertEquals(LanguagePairMemory("es", "en", targetChosen = false), settings.lastMainPair)
    assertEquals(false, settings.overlayLanguages?.targetChosen)
  }

  @Test
  fun `an english target stored without the chosen flag stays chosen when the default target was chosen`() {
    context
      .getSharedPreferences("app_settings", Context.MODE_PRIVATE)
      .edit()
      .putString("default_target_language", "en")
      .putString("main_source_language", "es")
      .putString("main_target_language", "en")
      .commit()

    assertEquals(LanguagePairMemory("es", "en", targetChosen = true), SettingsManager(context).settings.value.lastMainPair)
  }

  @Test
  fun `whether the default target was chosen survives a restart`() {
    SettingsManager(context).update { it.copy(defaultTargetLanguageCode = "en", defaultTargetChosen = false) }
    assertEquals(false, SettingsManager(context).settings.value.defaultTargetChosen)

    SettingsManager(context).update { it.copy(defaultTargetLanguageCode = "es", defaultTargetChosen = true) }
    assertEquals(true, SettingsManager(context).settings.value.defaultTargetChosen)
  }

  @Test
  fun `a stored target without the chosen flag counts as chosen`() {
    context.getSharedPreferences("app_settings", Context.MODE_PRIVATE).edit().putString("default_target_language", "en").commit()

    val settings = SettingsManager(context).settings.value
    assertEquals("en", settings.defaultTargetLanguageCode)
    assertEquals(true, settings.defaultTargetChosen)
  }

  @Test
  fun `a stored default target survives the turkish default`() {
    SettingsManager(context).update { it.copy(defaultTargetLanguageCode = "en") }

    assertEquals("en", SettingsManager(context).settings.value.defaultTargetLanguageCode)
  }
}
