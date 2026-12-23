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
  fun `a stored default target survives the turkish default`() {
    SettingsManager(context).update { it.copy(defaultTargetLanguageCode = "en") }

    assertEquals("en", SettingsManager(context).settings.value.defaultTargetLanguageCode)
  }
}
