package dev.davidv.translator

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdvancedComponentsTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

  @Before
  fun clearPrefs() {
    prefs.edit().clear().commit()
  }

  private fun state(className: String) = context.packageManager.getComponentEnabledSetting(ComponentName(context.packageName, className))

  @Test
  fun freshInstallHasEveryExtraOff() {
    val settings = SettingsManager(context).settings.value
    assertFalse(settings.registerAsBrowser)
    assertFalse(settings.liveScreenTileEnabled)
    assertFalse(settings.assistantEnabled)
    assertFalse(settings.httpServerEnabled)
    AdvancedComponents.sync(context, settings)
    AdvancedFeature.entries.forEach { assertFalse("$it is on after a fresh install", AdvancedComponents.isEnabled(context, it)) }
  }

  @Test
  fun syncEnablesOnlyChosenFeatures() {
    AdvancedComponents.sync(context, AppSettings(liveScreenTileEnabled = true))

    assertTrue(AdvancedComponents.isEnabled(context, AdvancedFeature.SCREEN_TILE))
    assertFalse(AdvancedComponents.isEnabled(context, AdvancedFeature.BROWSER))
    assertFalse(AdvancedComponents.isEnabled(context, AdvancedFeature.ASSISTANT))

    AdvancedComponents.sync(context, AppSettings(registerAsBrowser = true, assistantEnabled = true))

    assertFalse(AdvancedComponents.isEnabled(context, AdvancedFeature.SCREEN_TILE))
    assertTrue(AdvancedComponents.isEnabled(context, AdvancedFeature.BROWSER))
    assertTrue(AdvancedComponents.isEnabled(context, AdvancedFeature.ASSISTANT))
  }

  @Test
  fun assistantSwitchCoversEverySystemBoundAssistantComponent() {
    AdvancedComponents.sync(context, AppSettings(assistantEnabled = true))
    AdvancedFeature.ASSISTANT.classNames.forEach {
      assertEquals(it, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state(it))
    }
    assertEquals(3, AdvancedFeature.ASSISTANT.classNames.size)

    AdvancedComponents.sync(context, AppSettings(assistantEnabled = false))
    AdvancedFeature.ASSISTANT.classNames.forEach {
      assertEquals(it, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state(it))
    }
  }

  @Test
  fun upgradeKeepsUserChoicesButAidlClosed() {
    // Settings file of an install that switched the browser handler and the server on.
    prefs
      .edit()
      .putBoolean("register_as_browser", true)
      .putBoolean("http_server_enabled", true)
      .commit()

    val settings = SettingsManager(context).settings.value
    assertTrue(settings.registerAsBrowser)
    assertTrue(settings.httpServerEnabled)
    assertFalse(settings.liveScreenTileEnabled)
    assertFalse(settings.assistantEnabled)

    AdvancedComponents.sync(context, settings)
    assertTrue(AdvancedComponents.isEnabled(context, AdvancedFeature.BROWSER))
    assertFalse(AdvancedComponents.isEnabled(context, AdvancedFeature.SCREEN_TILE))
    val aidl =
      context.packageManager.getServiceInfo(
        ComponentName(context.packageName, "dev.davidv.translator.AidlTranslationService"),
        PackageManager.MATCH_DISABLED_COMPONENTS,
      )
    assertFalse("the translation API is reachable from other apps", aidl.exported)
  }

  @Test
  fun tileAndAssistantChoicesSurviveARestart() {
    SettingsManager(context).update { it.copy(liveScreenTileEnabled = true, assistantEnabled = true) }

    val settings = SettingsManager(context).settings.value
    assertTrue(settings.liveScreenTileEnabled)
    assertTrue(settings.assistantEnabled)
  }
}
