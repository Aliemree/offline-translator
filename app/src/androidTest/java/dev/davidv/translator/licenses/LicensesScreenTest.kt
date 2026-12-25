package dev.davidv.translator.licenses

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.AppSettings
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.ui.screens.SETTINGS_LICENSES_ROW_TAG
import dev.davidv.translator.ui.screens.SettingsScreen
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The Licenses screen opens from the Settings "About" card, shows Turkish titles in a Turkish
 * locale and reads every license text from APK assets, including with the network switched off.
 */
@RunWith(AndroidJUnit4::class)
class LicensesScreenTest {
  @get:Rule
  val compose = createComposeRule()

  private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext

  /** Keeps the activity as the base context (activity-result owners are found through it) with Turkish resources. */
  private fun turkish(base: Context): Context {
    val config = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag("tr-TR")) }
    val resources = base.createConfigurationContext(config).resources
    return object : ContextWrapper(base) {
      override fun getResources(): Resources = resources
    }
  }

  private fun showSettingsThenLicenses() {
    val catalog = CatalogRepository.open(app, FilePathManager(app, MutableStateFlow(AppSettings()))).catalog.value
    compose.setContent {
      val base = LocalContext.current
      val context = remember(base) { turkish(base) }
      CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
        TranslatorTheme {
          var licenses by remember { mutableStateOf(false) }
          if (licenses) {
            LicensesScreen(onBack = { licenses = false })
          } else {
            SettingsScreen(
              settings = AppSettings(),
              sourceLanguages = emptyList(),
              targetLanguages = emptyList(),
              catalog = catalog,
              adblockDownload = null,
              adblockInstalled = false,
              onSettingsChange = {},
              onDefaultTargetLanguageSelected = {},
              onManageLanguages = {},
              onDownloadAdblockSupport = {},
              onCancelAdblockDownload = {},
              onDeleteAdblockSupport = {},
              onHowToUse = {},
              onLicenses = { licenses = true },
            )
          }
        }
      }
    }
    compose.onNodeWithTag(SETTINGS_LICENSES_ROW_TAG).performScrollTo().performClick()
    compose.waitForIdle()
  }

  /** License text is read off the main thread; waits until the shown pane has its paragraphs. */
  private fun awaitLicenseText() {
    compose.waitUntil(10_000) {
      compose.onAllNodesWithTag(LICENSE_TEXT_TAG).fetchSemanticsNodes().size == 1 &&
        compose.onAllNodesWithTag(LICENSE_TEXT_LOADING_TAG).fetchSemanticsNodes().isEmpty()
    }
  }

  @Test
  fun opensFromSettingsShowsTurkishTitlesAndText() {
    showSettingsThenLicenses()
    compose.onNodeWithText("Lisanslar").assertIsDisplayed()
    compose.onNodeWithTag(LICENSES_LIST_TAG).performScrollToNode(hasTestTag("license-row:mupdf"))
    compose.onNodeWithTag("license-row:mupdf").performClick()
    awaitLicenseText()
    assertTrue(compose.onAllNodesWithText("Lisans: AGPL-3.0").fetchSemanticsNodes().isNotEmpty())
    compose.onNodeWithText("Lisans bileşenin kendi kaynağından okundu.").assertIsDisplayed()
    compose.onNodeWithTag(LICENSE_TEXT_TAG).performScrollToNode(hasText("GNU AFFERO GENERAL PUBLIC LICENSE", substring = true))
  }

  @Test
  fun crateListWithLicenseFilesOpens() {
    showSettingsThenLicenses()
    compose.onNodeWithTag(LICENSES_LIST_TAG).performScrollToNode(hasTestTag("license-row:rust-crates"))
    compose.onNodeWithTag("license-row:rust-crates").performClick()
    // The crate list is the largest text asset; wait for it to load before scrolling it.
    awaitLicenseText()
    compose.onNodeWithText("Rust kütüphaneleri (crate) / Rust crates").assertIsDisplayed()
    compose.onNodeWithTag(LICENSE_TEXT_TAG).performScrollToNode(hasText("Copyright (c) 2018 Carl Lerche", substring = true))
  }

  @Test
  fun worksOffline() {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    automation.executeShellCommand("cmd connectivity airplane-mode enable").close()
    try {
      showSettingsThenLicenses()
      val items = LicenseIndex.load(app.assets)
      items.forEach { item -> check(LicenseIndex.loadText(app.assets, item).isNotBlank()) { item.id } }
      compose.onNodeWithTag(LICENSES_LIST_TAG).performScrollToNode(hasTestTag("license-row:tarkka"))
      compose.onNodeWithTag("license-row:tarkka").performClick()
      awaitLicenseText()
      assertTrue(compose.onAllNodesWithText("Lisans doğrulanamadı").fetchSemanticsNodes().isNotEmpty())
      compose.onNodeWithTag(LICENSE_TEXT_TAG).performScrollToNode(hasText("Tarkka reads the dictionary files", substring = true))
      // An unverified entry names no license; its status line is the only license statement.
      if (compose.onAllNodesWithTag(LICENSES_LIST_TAG).fetchSemanticsNodes().isEmpty()) {
        Espresso.pressBack()
        compose.waitForIdle()
      }
      compose.onNodeWithTag(LICENSES_LIST_TAG).performScrollToNode(hasTestTag("license-row:other-voices"))
      compose.onNodeWithTag("license-row:other-voices").performClick()
      awaitLicenseText()
      // The negative check below only means something once the other-voices pane is shown.
      val otherVoices = items.first { it.id == "other-voices" }
      compose.onNode(hasText(otherVoices.name) and hasAnyAncestor(hasTestTag(LICENSE_TEXT_TAG))).assertIsDisplayed()
      compose.onNode(hasText("Lisans doğrulanamadı") and hasAnyAncestor(hasTestTag(LICENSE_TEXT_TAG))).assertIsDisplayed()
      val detailLicenseLines = compose.onAllNodes(hasText("Lisans:", substring = true) and hasAnyAncestor(hasTestTag(LICENSE_TEXT_TAG)))
      assertTrue(detailLicenseLines.fetchSemanticsNodes().isEmpty())
    } finally {
      automation.executeShellCommand("cmd connectivity airplane-mode disable").close()
    }
  }
}
