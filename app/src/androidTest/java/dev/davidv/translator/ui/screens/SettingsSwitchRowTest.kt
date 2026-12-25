package dev.davidv.translator.ui.screens

import android.Manifest
import android.os.Build
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.AppSettings
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.R
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A settings switch row toggles as a whole: a tap on its label, not on the drawn switch, changes
 * the setting, and a row whose setting needs a permission still goes through that permission step.
 */
@RunWith(AndroidJUnit4::class)
class SettingsSwitchRowTest {
  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  private var settings by mutableStateOf(AppSettings())

  @Before
  fun grantNotifications() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val instrumentation = InstrumentationRegistry.getInstrumentation()
      instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  private fun showSettings() {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val catalog = CatalogRepository.open(app, FilePathManager(app, MutableStateFlow(AppSettings()))).catalog.value
    compose.setContent {
      TranslatorTheme {
        SettingsScreen(
          settings = settings,
          sourceLanguages = emptyList(),
          targetLanguages = emptyList(),
          catalog = catalog,
          adblockDownload = null,
          adblockInstalled = false,
          onSettingsChange = { change -> settings = change(settings) },
          onDefaultTargetLanguageSelected = {},
          onManageLanguages = {},
          onDownloadAdblockSupport = {},
          onCancelAdblockDownload = {},
          onDeleteAdblockSupport = {},
          onHowToUse = {},
        )
      }
    }
  }

  private fun string(id: Int): String = compose.activity.getString(id)

  /** Taps the row's label text, which sits away from the drawn switch. */
  private fun tapLabel(id: Int) {
    compose.onNodeWithText(string(id), useUnmergedTree = true).performScrollTo().performClick()
    compose.waitForIdle()
  }

  @Test
  fun labelTapTogglesThePlainSetting() {
    showSettings()
    assertFalse(settings.ttsReadUrlsAndHashtags)
    tapLabel(R.string.settings_tts_read_urls_hashtags)
    assertTrue("label tap turns the setting on", settings.ttsReadUrlsAndHashtags)
    tapLabel(R.string.settings_tts_read_urls_hashtags)
    assertFalse("second label tap turns it off", settings.ttsReadUrlsAndHashtags)
  }

  @Test
  fun labelTapOnTapToTranslateKeepsTheNotificationStep() {
    // With the notification permission granted, the permission step lets the setting through.
    showSettings()
    assertFalse(settings.tapToTranslateEnabled)
    tapLabel(R.string.settings_tap_notification)
    assertTrue("label tap turns tap-to-translate on", settings.tapToTranslateEnabled)
    tapLabel(R.string.settings_tap_notification)
    assertFalse(settings.tapToTranslateEnabled)
  }

  @Test
  fun labelTapOnExternalStorageAsksForThePermissionFirst() {
    assumeFalse(
      "the device already lets the app manage storage",
      Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager(),
    )
    showSettings()
    compose.onNodeWithTag(SETTINGS_ADVANCED_HEADER_TAG).performScrollTo().performClick()
    compose.waitForIdle()
    tapLabel(R.string.settings_external_storage)
    compose.onNodeWithText(string(R.string.settings_external_storage_perm_title)).assertIsDisplayed()
    assertFalse("the setting waits for the permission", settings.useExternalStorage)
  }
}
