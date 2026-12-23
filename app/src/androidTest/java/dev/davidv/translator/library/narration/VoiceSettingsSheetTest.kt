package dev.davidv.translator.library.narration

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.PcmAudio
import dev.davidv.translator.R
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.library.narration.ui.BookVoiceSettings
import dev.davidv.translator.library.narration.ui.MissingVoiceDialog
import dev.davidv.translator.library.narration.ui.VoiceDownloadOffer
import dev.davidv.translator.library.narration.ui.VoiceOptionSource
import dev.davidv.translator.library.narration.ui.VoiceOptionUi
import dev.davidv.translator.library.narration.ui.VoicePreviewPlayer
import dev.davidv.translator.library.narration.ui.VoiceSettingsModel
import dev.davidv.translator.library.narration.ui.VoiceSettingsPorts
import dev.davidv.translator.library.narration.ui.VoiceSettingsSheet
import dev.davidv.translator.library.narration.ui.VoiceSheetState
import dev.davidv.translator.library.translate.BookLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

@RunWith(AndroidJUnit4::class)
class VoiceSettingsSheetTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  @After
  fun tearDown() {
    scope.cancel()
  }

  private val dfki = VoiceOptionUi(DFKI_PACK, "dfki", "Dfki", gender = null, licenseRes = R.string.voice_license_dfki)

  private fun state(
    readMode: ReadMode? = ReadMode.TRANSLATION,
    originalAvailable: Boolean = true,
    missingVoice: VoiceDownloadOffer? = null,
  ) = VoiceSheetState(
    bookId = "b1",
    voices = listOf(dfki),
    selected = dfki,
    speed = 1.2f,
    bookOnly = false,
    readMode = readMode,
    originalAvailable = originalAvailable,
    sourceLanguage = "en",
    previewing = false,
    missingVoice = missingVoice,
  )

  private fun showSheet(
    initial: VoiceSheetState,
    fontScale: Float? = null,
    calls: MutableList<String> = mutableListOf(),
  ) {
    composeRule.setContent {
      var state by remember { mutableStateOf(initial) }
      val content = @Composable {
        VoiceSettingsSheet(
          state = state,
          onSelect = { calls += "select ${it.voiceName}" },
          onSpeed = {
            calls += "speed $it"
            state = state.copy(speed = it)
          },
          onBookOnly = {
            calls += "bookOnly $it"
            state = state.copy(bookOnly = it)
          },
          onReadMode = { calls += "mode $it" },
          onPreview = { calls += "preview" },
          onDownloadSourceVoice = { calls += "download" },
          onDismiss = {},
        )
      }
      if (fontScale == null) {
        content()
      } else {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { content() }
      }
    }
  }

  @Test
  fun showsVoicesSpeedAndLicense() {
    val calls = mutableListOf<String>()
    showSheet(state(), calls = calls)

    composeRule.onNodeWithTag("voice-sheet").assertIsDisplayed()
    composeRule.onNodeWithTag("voice-option-dfki").assertIsSelected()
    composeRule
      .onNodeWithTag("voice-license", useUnmergedTree = true)
      .performScrollTo()
      .assertTextContains(context.getString(R.string.voice_license_dfki))
    composeRule.onNodeWithTag("read-mode-TRANSLATION").assertIsSelected()

    composeRule.onNodeWithTag("voice-speed").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(1.5f) }
    composeRule.onNodeWithTag("voice-book-only").performScrollTo().assertIsOff().performClick().assertIsOn()
    composeRule.onNodeWithTag("voice-preview").performScrollTo().performClick()
    composeRule.onNodeWithTag("read-mode-ORIGINAL").performScrollTo().performClick()

    composeRule.runOnIdle {
      val speeds = calls.filter { it.startsWith("speed ") }.map { it.removePrefix("speed ").toFloat() }
      assertTrue(calls.toString(), speeds.any { kotlin.math.abs(it - 1.5f) < 0.01f })
      assertTrue(calls.toString(), "bookOnly true" in calls)
      assertTrue(calls.toString(), "preview" in calls)
      assertTrue(calls.toString(), "mode ORIGINAL" in calls)
    }
  }

  @Test
  fun originalOptionWithoutVoiceOpensDownload() {
    val calls = mutableListOf<String>()
    showSheet(state(originalAvailable = false, missingVoice = OFFER), calls = calls)

    composeRule.onNodeWithTag("voice-download").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("read-mode-ORIGINAL").performScrollTo().assertIsEnabled().performClick()

    composeRule.runOnIdle { assertEquals(listOf("download"), calls) }
  }

  @Test
  fun untranslatedBookDisablesTranslation() {
    showSheet(state(readMode = ReadMode.ORIGINAL).copy(translationAvailable = false))

    composeRule.onNodeWithTag("read-mode-TRANSLATION").assertIsNotEnabled()
    composeRule.onNodeWithTag("voice-translation-off").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun turkishBookShowsNoReadMode() {
    showSheet(state(readMode = null))

    composeRule.onNodeWithTag("voice-option-dfki").assertIsDisplayed()
    assertTrue(composeRule.onAllNodesWithTag("read-mode-ORIGINAL").fetchSemanticsNodes().isEmpty())
    assertTrue(composeRule.onAllNodesWithTag("read-mode-TRANSLATION").fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun largeFontKeepsControlsReachable() {
    showSheet(state(originalAvailable = false, missingVoice = OFFER), fontScale = 2f)

    for (tag in listOf(
      "read-mode-TRANSLATION",
      "read-mode-ORIGINAL",
      "voice-download",
      "voice-option-dfki",
      "voice-preview",
      "voice-book-only",
    )) {
      composeRule
        .onNodeWithTag(tag)
        .performScrollTo()
        .assertIsDisplayed()
        .assertHasClickAction()
        .assertHeightIsAtLeast(48.dp)
    }
    composeRule.onNodeWithTag("voice-speed").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    composeRule.onNodeWithTag("voice-license", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun missingVoiceDialogShowsSizeAndDownloads() {
    var downloads = 0
    composeRule.setContent {
      MissingVoiceDialog(
        languageName = "İngilizce",
        sizeBytes = OFFER.sizeBytes,
        licenseRes = null,
        onDownload = { downloads++ },
        onDismiss = {},
      )
    }
    val size = Formatter.formatShortFileSize(context, OFFER.sizeBytes)

    composeRule
      .onNodeWithTag("missing-voice-body", useUnmergedTree = true)
      .assertTextContains(context.getString(R.string.missing_voice_body, "İngilizce", size))
    composeRule.onNodeWithTag("missing-voice-download").assertHeightIsAtLeast(48.dp).performClick()

    composeRule.runOnIdle { assertEquals(1, downloads) }
  }

  @Test
  fun previewFromTheSheetPausesNarrationBeforeSpeaking() {
    val calls = Collections.synchronizedList(mutableListOf<String>())
    val model =
      VoiceSettingsModel(
        bookId = "b1",
        ports =
          VoiceSettingsPorts(
            bookLanguage = { BookLanguage("tr", translate = false) },
            bookVoice = { BookVoiceSettings(ReadMode.TRANSLATION, voice = null, speed = null) },
            installedVoices = { listOf(VoiceOptionSource(DFKI_PACK, "dfki", "Dfki")) },
            hasVoice = { true },
            resolveVoice = { language, override, speed -> ResolvedVoice(language, override?.packId, override?.voiceName, speed ?: 1f) },
            setVoice = { _, _, _, _, _ -> },
            setReadMode = { _, _ -> },
            pauseNarration = { calls += "pause" },
            synthesize = { _, _, _, _ ->
              calls += "synthesize"
              listOf(PcmAudio(22_050, ShortArray(1)))
            },
            previewText = { "örnek" },
            player =
              object : VoicePreviewPlayer {
                override fun play(
                  audio: List<PcmAudio>,
                  onFinished: () -> Unit,
                ) {
                  calls += "play"
                }

                override fun stop() = Unit
              },
            defaultVoicePack = { null },
            voicePackSize = { 0L },
            languageName = { it },
            downloadVoice = { _, _ -> },
          ),
        scope = scope,
      )
    composeRule.setContent {
      val state by model.state.collectAsState()
      VoiceSettingsSheet(
        state = state,
        onSelect = model::select,
        onSpeed = model::setSpeed,
        onBookOnly = model::setBookOnly,
        onReadMode = model::setReadMode,
        onPreview = model::preview,
        onDownloadSourceVoice = {},
        onDismiss = {},
      )
    }
    composeRule.waitUntil(TIMEOUT_MS) { model.state.value.selected != null }

    composeRule.onNodeWithTag("voice-preview").performScrollTo().performClick()
    composeRule.waitUntil(TIMEOUT_MS) { "play" in calls }

    assertEquals(listOf("pause", "synthesize", "play"), calls.toList())
  }

  private companion object {
    const val DFKI_PACK = "tts-piper-tr-tr-dfki-medium"
    const val TIMEOUT_MS = 5_000L
    val OFFER = VoiceDownloadOffer("en", "English", "tts-piper-en-us-amy-medium", 63_000_000L, null)
  }
}
