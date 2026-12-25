package dev.davidv.translator

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.ui.screens.SETTINGS_ADVANCED_HEADER_TAG
import dev.davidv.translator.ui.screens.SETTINGS_LICENSES_ROW_TAG
import dev.davidv.translator.ui.screens.SETTINGS_SCREEN_TILE_SWITCH_TAG
import dev.davidv.translator.ui.screens.SETTINGS_UPSTREAM_EXTRAS_TAG
import dev.davidv.translator.ui.screens.SettingsScreen
import dev.davidv.translator.ui.theme.TranslatorTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Settings shows the upstream extras (web translator, assistant, screen tile, HTTP server) only
 * inside the collapsed "Gelişmiş" card, keeps OkumaHane's own rows at the top level, and its tile
 * switch turns the system tile component on and off.
 */
@RunWith(AndroidJUnit4::class)
class SettingsAdvancedInstrumentedTest {
  @get:Rule
  val compose = createComposeRule()

  private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TranslatorApplication
  private lateinit var saved: AppSettings

  @Before
  fun setUp() {
    app.ensureServicesInitialized()
    saved = app.settingsManager.settings.value
    app.settingsManager.update {
      it.copy(registerAsBrowser = false, liveScreenTileEnabled = false, assistantEnabled = false, httpServerEnabled = false)
    }
  }

  @After
  fun tearDown() {
    app.settingsManager.update { saved }
  }

  /** Keeps the activity as the base context (activity-result owners are found through it) with Turkish resources. */
  private fun turkish(base: Context): Context {
    val config = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag("tr-TR")) }
    val resources = base.createConfigurationContext(config).resources
    return object : ContextWrapper(base) {
      override fun getResources(): Resources = resources
    }
  }

  private fun showSettings() {
    val catalog = app.catalogRepository.catalog.value
    compose.setContent {
      val base = LocalContext.current
      val context = remember(base) { turkish(base) }
      val settings by app.settingsManager.settings.collectAsState()
      CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
        TranslatorTheme {
          SettingsScreen(
            settings = settings,
            sourceLanguages = emptyList(),
            targetLanguages = emptyList(),
            catalog = catalog,
            adblockDownload = null,
            adblockInstalled = false,
            onSettingsChange = { app.settingsManager.update(it) },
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
    compose.waitForIdle()
  }

  private fun textCount(text: String) =
    compose.onAllNodesWithText(
      text,
      substring = true,
      useUnmergedTree = true,
    ).fetchSemanticsNodes().size

  @Test
  fun upstreamExtrasOnlyUnderAdvanced() {
    showSettings()

    // The closed header names its contents in a subtitle; the controls themselves stay hidden.
    assertTrue(textCount("Web çevirmeni, ekran çevirisi, asistan, sunucu") == 1)
    listOf("HTTP", "Asistan olarak kullan", "Ekran çevirisi kutucuğu", "Tarayıcı olarak kaydet").forEach { text ->
      assertTrue("'$text' is visible while Gelişmiş is closed", textCount(text) == 0)
    }
    assertTrue(compose.onAllNodesWithTag(SETTINGS_UPSTREAM_EXTRAS_TAG).fetchSemanticsNodes().isEmpty())

    compose.onNodeWithTag(SETTINGS_ADVANCED_HEADER_TAG).performScrollTo().performClick()
    compose.waitForIdle()

    compose.onNodeWithTag(SETTINGS_UPSTREAM_EXTRAS_TAG).performScrollTo()
    listOf("HTTP", "Asistan olarak kullan", "Web çevirmeni", "Ekran çevirisi kutucuğu", "Tarayıcı olarak kaydet").forEach { text ->
      assertTrue("'$text' is missing under Gelişmiş", textCount(text) > 0)
    }
  }

  @Test
  fun handwritingDataAndLicensesStayVisibleOutsideAdvanced() {
    showSettings()

    // Gelişmiş stays closed: OkumaHane's own data rows are reachable without opening it.
    compose.onNodeWithTag("settings-handwriting-data").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(SETTINGS_LICENSES_ROW_TAG).performScrollTo().assertIsDisplayed()
    assertTrue(compose.onAllNodesWithTag(SETTINGS_UPSTREAM_EXTRAS_TAG).fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun togglingTileEnablesComponent() {
    showSettings()
    assertFalse(AdvancedComponents.isEnabled(app, AdvancedFeature.SCREEN_TILE))

    compose.onNodeWithTag(SETTINGS_ADVANCED_HEADER_TAG).performScrollTo().performClick()
    compose.onNodeWithTag(SETTINGS_SCREEN_TILE_SWITCH_TAG).performScrollTo().performClick()
    compose.waitUntil(5_000) { AdvancedComponents.isEnabled(app, AdvancedFeature.SCREEN_TILE) }
    assertTrue(app.settingsManager.settings.value.liveScreenTileEnabled)

    compose.onNodeWithTag(SETTINGS_SCREEN_TILE_SWITCH_TAG).performScrollTo().performClick()
    compose.waitUntil(5_000) { !AdvancedComponents.isEnabled(app, AdvancedFeature.SCREEN_TILE) }
    assertFalse(app.settingsManager.settings.value.liveScreenTileEnabled)
  }
}
